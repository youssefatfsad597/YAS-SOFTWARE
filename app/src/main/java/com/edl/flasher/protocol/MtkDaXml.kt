package com.edl.flasher.protocol

import com.edl.flasher.usb.MtkUsbTransport
import com.edl.flasher.usb.MtkUsbWriteException
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.OutputStream
import java.math.BigInteger

/** MTK Download Agent v5/v6 XML protocol client (the "xflash"/XML DA used by SP Flash
 *  Tool v5+ and mtkclient's Library/DA/xmlflash -- ported to Kotlin, GPLv3-credited).
 *
 *  Framing: every packet is 12 bytes [magic 0xFEEEEEEF][datatype u32][length u32], all
 *  little-endian, followed by the payload. datatype 1 = protocol flow (XML / binary
 *  payloads), datatype 2 = DA log message (16-byte header: extra u32 priority).
 *  XML commands are <da><version/><command>CMD:...</command><arg>...</arg></da> strings,
 *  null-terminated on the wire. */
class MtkDaXml(
    private val usb: MtkUsbTransport,
    private val log: (String) -> Unit,
    private val onProgress: (done: Long, total: Long) -> Unit = { _, _ -> }
) {

    companion object {
        const val MAGIC = 0xFEEEEEEF.toInt()
        const val DT_PROTOCOL_FLOW = 1
        const val DT_MESSAGE = 2

        // Storage areas the DA exposes (mtkclient Library/DA/storage.py XML strings):
        // eMMC user area / boot1 / boot2 / rpmb, UFS LUN0..LUN3.
        const val PART_EMMC_USER = "EMMC-USER"
        const val PART_EMMC_BOOT1 = "EMMC-BOOT1"
        const val PART_EMMC_BOOT2 = "EMMC-BOOT2"
        const val PART_EMMC_RPMB = "EMMC-RPMB"
        const val PART_UFS_LUA0 = "UFS-LUA0"
        const val PART_UFS_LUA1 = "UFS-LUA1"
        const val PART_UFS_LUA2 = "UFS-LUA2"
        const val PART_UFS_LUA3 = "UFS-LUA3"

        // AOSP bootloader_message (BCB) lives at misc offset 0; modern recovery has NO
        // magic -- the preloader just reads the command field. Layout: command[32],
        // status[32], recovery[768], stage[32], reserved[1184] = 2048 bytes.
        const val BCB_SIZE = 2048
    }

    class DaXmlException(message: String) : IOException(message)

    // ---------------------------------------------------------------------------------
    // Data classes for the command-result objects the DA sends back
    // ---------------------------------------------------------------------------------

    /** DA asks the host to DOWNLOAD (send) a file: "2nd-DA", flash writes... */
    data class DwnFile(val checksum: String, val info: String, val sourceFile: String, val packetLength: Int)

    /** DA offers to UPLOAD (host receives) data: partition table, HW info, read-flash... */
    data class UpFile(val checksum: String, val info: String, val targetFile: String, val packetLength: Int)

    /** FILE-SYS-OPERATION response (key = "FILE-SIZE" before a flash write). */
    data class FileSysOp(val key: String, val filePath: String)

    sealed interface CmdResult
    data class CmdStart(val value: String = "START") : CmdResult
    data class CmdEnd(val result: String, val message: String? = null) : CmdResult
    data class CmdDwn(val file: DwnFile) : CmdResult
    data class CmdUp(val file: UpFile) : CmdResult
    data class CmdFileSys(val op: FileSysOp) : CmdResult
    data class CmdLength(val data: ByteArray) : CmdResult
    data class CmdOther(val command: String, val value: String) : CmdResult

    data class MtkPartition(
        val name: String,
        val startByte: Long,
        val sizeBytes: Long
    ) {
        val endByte: Long get() = startByte + sizeBytes
    }

    data class StorageInfo(
        val type: String,
        val blockSize: Long,
        val boot1Size: Long = 0,
        val boot2Size: Long = 0,
        val rpmbSize: Long = 0,
        val userSize: Long = 0,
        val cid: String = ""
    ) {
        val partType: String get() = if (type.equals("UFS", ignoreCase = true)) PART_UFS_LUA2 else PART_EMMC_USER
        /** Gate 0 "Save EMI preloader from device": boot0 = UFS LUN0 / eMMC BOOT1. */
        val boot1PartType: String get() = if (type.equals("UFS", ignoreCase = true)) PART_UFS_LUA0 else PART_EMMC_BOOT1
    }

    var storage: StorageInfo = StorageInfo(type = "UNKNOWN", blockSize = 512)
        private set
    var devRnd: ByteArray = ByteArray(0)
        private set

    /** Budget for [patientReadFully] per read (mtkclient usbread retry window). */
    private var readDeadlineMs: Long = 10_000L

    // ---------------------------------------------------------------------------------
    // Packet framing
    // ---------------------------------------------------------------------------------

    private fun header(datatype: Int, length: Int): ByteArray {
        val h = ByteArray(12)
        h[0] = 0xEF.toByte(); h[1] = 0xEE.toByte(); h[2] = 0xEE.toByte(); h[3] = 0xFE.toByte()
        h[4] = (datatype and 0xFF).toByte()
        h[5] = ((datatype ushr 8) and 0xFF).toByte()
        h[6] = ((datatype ushr 16) and 0xFF).toByte()
        h[7] = ((datatype ushr 24) and 0xFF).toByte()
        h[8] = (length and 0xFF).toByte()
        h[9] = ((length ushr 8) and 0xFF).toByte()
        h[10] = ((length ushr 16) and 0xFF).toByte()
        h[11] = ((length ushr 24) and 0xFF).toByte()
        return h
    }

    /** Sends an XML command string (null-terminated, length counts the terminator). */
    private fun xsend(data: String) {
        val payload = data.toByteArray(Charsets.UTF_8) + 0
        usb.write(header(DT_PROTOCOL_FLOW, payload.size))
        usb.write(payload)
    }

    private fun xsend(data: ByteArray) {
        usb.write(header(DT_PROTOCOL_FLOW, data.size))
        usb.write(data)
    }

    /** Sends one raw DATA frame (header + payload) for upload(): reports how many PAYLOAD
     *  bytes reached the device when the DA stalls mid-frame (MtkUsbWriteException.bytesSent)
     *  so the caller can resync the frame dialog. Small ack frames keep using plain xsend. */
    private fun xsendData(data: ByteArray) {
        try {
            usb.write(header(DT_PROTOCOL_FLOW, data.size))
        } catch (e: MtkUsbWriteException) {
            throw MtkUsbWriteException(0, "MTK USB write failed on the data-frame header", e)
        }
        usb.write(data)
    }

    /** Reads one protocol-flow packet; DA log messages (DT_MESSAGE) are drained and logged.
     *  [deadlineMs] bounds the whole frame header+payload read (probeResponse uses a short
     *  deadline to distinguish 'DA closed a short frame' from 'DA still mid-frame'). */
    private fun xread(deadlineMs: Long = readDeadlineMs): Int {
        while (true) {
            val hdr = patientReadFully(12, deadlineMs)
            val magic = (hdr[0].toInt() and 0xFF) or ((hdr[1].toInt() and 0xFF) shl 8) or
                ((hdr[2].toInt() and 0xFF) shl 16) or ((hdr[3].toInt() and 0xFF) shl 24)
            if (magic != MAGIC) throw DaXmlException("Wrong packet magic: 0x${magic.toLong().toString(16)}")
            val datatype = (hdr[4].toInt() and 0xFF) or ((hdr[5].toInt() and 0xFF) shl 8) or
                ((hdr[6].toInt() and 0xFF) shl 16) or ((hdr[7].toInt() and 0xFF) shl 24)
            var length = (hdr[8].toInt() and 0xFF) or ((hdr[9].toInt() and 0xFF) shl 8) or
                ((hdr[10].toInt() and 0xFF) shl 16) or ((hdr[11].toInt() and 0xFF) shl 24)
            if (datatype == DT_MESSAGE) {
                // 16-byte header on messages: extra u32 priority, payload = length-4.
                val prio = patientReadFully(4, deadlineMs)
                val msg = patientReadFully(length - 4, deadlineMs)
                val text = String(msg, Charsets.UTF_8).trimEnd('\u0000')
                if (text.isNotBlank()) log("[DA] ${text}")
                continue
            }
            if (datatype == DT_PROTOCOL_FLOW) return length
            throw DaXmlException("Unexpected packet datatype $datatype")
        }
    }

    /**
     * mtkclient usblib.usbread semantics: a short read/timeout does NOT abort the
     * transfer -- the per-attempt timeout GROWS (0, 1, 2, ... up to maxtimeout) and the
     * read is retried until the deadline. That patience is what lets mtkclient read the
     * DA's CMD:START announcement directly after JUMP_DA while the DA is still exec'ing.
     * A device disconnect propagates immediately so the caller can reopen the
     * re-enumerated port (see the JUMP_DA recovery in EdlViewModel).
     */
    private fun patientReadFully(length: Int, deadlineMs: Long = readDeadlineMs): ByteArray {
        val deadline = System.currentTimeMillis() + deadlineMs
        var attemptTimeoutMs = 200L
        while (true) {
            try {
                return usb.readFully(length, attemptTimeoutMs.toInt())
            } catch (e: IOException) {
                if (e.message?.contains("disconnected", ignoreCase = true) == true) throw e
                if (System.currentTimeMillis() >= deadline) {
                    throw IOException(
                        "MTK DA read timed out after ${deadlineMs / 1000} s " +
                            "(patient read exhausted, mtkclient usbread semantics)"
                    )
                }
                attemptTimeoutMs = minOf(attemptTimeoutMs * 2, 2000L)
            }
        }
    }

    private fun getResponse(deadlineMs: Long = readDeadlineMs): String {
        val length = xread(deadlineMs)
        val data = patientReadFully(length, deadlineMs)
        return String(data, Charsets.UTF_8).trimEnd('\u0000')
    }

    /** One short-deadline read of a pending DA flow frame -- the upload stall rescue:
     *  a frame arriving quickly means the DA closed a SHORTER frame than announced and
     *  is waiting for the next ack; silence means it is still mid-frame and wants the
     *  rest of the data. Disconnects propagate (the cable is out, not a dialog issue). */
    private fun probeResponse(deadlineMs: Long = 3000): String? {
        return try {
            getResponse(deadlineMs)
        } catch (e: IOException) {
            if (e.message?.contains("disconnected", ignoreCase = true) == true) throw e
            null
        }
    }

    /** Reads one flow frame, skipping DA log frames (defensive). mtkclient keeps the DA
     *  log on UART (log_channel=UART default) so its XML stream never interleaves log
     *  output; if a build pushes logs over USB anyway, they arrive as extra flow frames
     *  that would otherwise desync the dialog and poison the next command. Protocol
     *  frames always start with OK / ERR! or are XML; anything else is logged and skipped.
     *  Bounded so a genuinely stuck stream still surfaces as a normal timeout. */
    private fun getResponseSkipLogs(maxSkips: Int = 8): String {
        repeat(maxSkips) {
            val data = getResponse()
            val isProtocol = data.startsWith("OK") || data.startsWith("ERR!") ||
                data.startsWith("<?xml") || data.contains("<command>") || data.isEmpty()
            if (isProtocol) return data
            log("[DA][LOG] ${data.take(120)}")
        }
        return getResponse()
    }

    private fun ack() = xsend("OK\u0000")

    /** OK@<value> ack (mtkclient ack_value: f"OK@{hex(value)}\0"). Python hex() always
     *  emits the 0x prefix and the DA's length parser expects it -- a bare OK@5fd28 is
     *  not a hex literal for the agent, which then falls back to its internal defaults
     *  (frame size etc.). This is the FIRST value-carrying ack of the whole session, so
     *  a wrong format here desyncs the stage-2 upload exactly at its start. */
    private fun ackValue(value: Int) =
        xsend("OK@0x" + java.lang.Long.toHexString(value.toLong()) + "\u0000")

    private fun field(data: String, name: String): String {
        val m = Regex("<$name>(.*?)</$name>", RegexOption.DOT_MATCHES_ALL).find(data) ?: return ""
        return m.groupValues[1].trim()
    }

    // ---------------------------------------------------------------------------------
    // Command result parsing (mtkclient get_command_result)
    // ---------------------------------------------------------------------------------

    private fun getCommandResult(): CmdResult {
        var data = getResponseSkipLogs()
        var cmd = field(data, "command")
        if (cmd.isEmpty() && data.contains("OK@")) {
            // A bare "OK@0x..." length answer: read that many bytes inline.
            val length = java.lang.Long.parseLong(data.substringAfter("@").trimEnd('\u0000').removePrefix("0x"), 16).toInt()
            ack()
            val sresp = getResponse()
            if (sresp.contains("OK")) {
                ack()
                val bos = ByteArrayOutputStream(length)
                var remaining = length
                while (remaining > 0) {
                    val chunkLen = xread()
                    var got = 0
                    while (got < chunkLen) {
                        val chunk = usb.readOnce(chunkLen - got, 10000)
                        bos.write(chunk)
                        got += chunk.size
                    }
                    remaining -= chunkLen
                }
                ack()
                return CmdLength(bos.toByteArray())
            }
        }
        if (cmd == "CMD:PROGRESS-REPORT") {
            ack()
            var msg = ""
            // Each getResponse() call is bounded on its own (readDeadlineMs per read), but
            // this loop had NO overall bound: a DA stuck in an error state can keep sending
            // valid, well-formed progress lines forever without ever reaching "OK!EOT" --
            // every individual read succeeds, so the old loop never threw and span forever.
            // From the user's side that is indistinguishable from the whole app freezing
            // (isBusy stays true, no error ever surfaces, Stop is the only way out) exactly
            // when a flash write goes wrong mid-transfer. Bound BOTH the wall-clock time and
            // the iteration count so a stuck PROGRESS-REPORT dialog always ends as a clear,
            // catchable error instead of an infinite hang.
            val progressDeadline = System.currentTimeMillis() + 60_000L
            var progressReads = 0
            while (msg != "OK!EOT") {
                if (System.currentTimeMillis() >= progressDeadline || progressReads >= 2000) {
                    throw DaXmlException(
                        "PROGRESS-REPORT never reached OK!EOT after $progressReads messages -- " +
                            "the DA appears stuck (likely a failed/partial write). Aborting instead of hanging."
                    )
                }
                msg = getResponse()
                ack()
                progressReads++
            }
            data = getResponse()
            cmd = field(data, "command")
        }
        when {
            cmd == "CMD:START" -> {
                ack()
                return CmdStart()
            }
            cmd == "CMD:DOWNLOAD-FILE" -> {
                val f = DwnFile(
                    checksum = field(data, "checksum"),
                    info = field(data, "info"),
                    sourceFile = field(data, "source_file"),
                    packetLength = field(data, "packet_length").removePrefix("0x").toIntOrNull(16) ?: 0x400
                )
                ack()
                return CmdDwn(f)
            }
            cmd == "CMD:UPLOAD-FILE" -> {
                val f = UpFile(
                    checksum = field(data, "checksum"),
                    info = field(data, "info"),
                    targetFile = field(data, "target_file"),
                    packetLength = field(data, "packet_length").removePrefix("0x").toIntOrNull(16) ?: 0x400
                )
                ack()
                return CmdUp(f)
            }
            cmd == "CMD:FILE-SYS-OPERATION" -> {
                val op = FileSysOp(field(data, "key"), field(data, "file_path"))
                ack()
                return CmdFileSys(op)
            }
            cmd == "CMD:END" -> {
                val result = field(data, "result")
                val message = if (data.contains("<message>") && result != "OK") field(data, "message") else null
                return CmdEnd(result, message)
            }
            cmd.isNotEmpty() -> return CmdOther(cmd, field(data, "result").ifEmpty { field(data, "info") })
        }
        return CmdOther(cmd, data)
    }

    /** Sends one XML command and completes the full OK -> CMD:END -> CMD:START handshake.
     *  With noack=true returns right after the DA's first "OK" (caller parses the rest).
     *  Returns the intermediate result object for commands that answer with DwnFile etc. */
    private fun sendCommand(xmldata: String, noack: Boolean = false): Any? {
        val cmdName = Regex("CMD:[A-Z0-9\\-]+").find(xmldata)?.value ?: "XML"
        xsend(xmldata)
        val result = getResponseSkipLogs()
        if (result == "OK") {
            if (noack) return true
            return when (val r = getCommandResult()) {
                is CmdEnd -> {
                    if (r.result != "OK") {
                        log("[DA] $cmdName ended with: ${r.message ?: r.result}")
                        throw DaXmlException(r.message ?: r.result)
                    }
                    ack()
                    when (val s = getCommandResult()) {
                        is CmdStart -> true
                        else -> s
                    }
                }
                else -> r
            }
        }
        if (result == "ERR!UNSUPPORTED") {
            // Drain the aborted sequence so the next command starts clean.
            runCatching { getCommandResult() }
            runCatching { ack() }
            runCatching { getCommandResult() }
            throw DaXmlException("DA does not support: ${xmldata.substringAfter("CMD:").substringBefore('<').substringBefore("</")}")
        }
        if (result.contains("ERR!")) throw DaXmlException(result)
        throw DaXmlException("Unexpected DA response: ${result.take(120)}")
    }

    /**
     * Best-effort drain of bytes the DA pushed while we were not reading (e.g. a late
     * reply to a command that timed out). Returns whatever arrived; logged by the caller
     * because a late reply is diagnostic gold -- it means the DA1 is alive but slow.
     */
    fun drainPending(maxWaitMs: Long = 1500): ByteArray {
        val bos = ByteArrayOutputStream()
        val deadline = System.currentTimeMillis() + maxWaitMs
        while (System.currentTimeMillis() < deadline) {
            val chunk = usb.readAvailable(0x1000, 200)
            if (chunk.isEmpty()) break
            bos.write(chunk)
        }
        return bos.toByteArray()
    }

    // ---------------------------------------------------------------------------------
    // XML command builders (mtkclient xml_cmd.py)
    // ---------------------------------------------------------------------------------

    private fun cmd(name: String, vararg args: String, version: String = "1.0"): String = buildString {
        append("<?xml version=\"1.0\" encoding=\"utf-8\"?><da><version>$version</version><command>CMD:$name</command>")
        if (args.isNotEmpty()) {
            append("<arg>")
            args.forEach { append(it) }
            append("</arg>")
        }
        append("</da>")
    }

    // log_channel MUST be UART (mtkclient default, xml_cmd.py cmd_set_runtime_parameter
    // signature). With USB the DA1 streams its log lines over the SAME USB flow channel
    // right after accepting this command -- the X135G run proved it: SET-RUNTIME-PARAMETER
    // was accepted (initialize_dram=NO) and the very next command timed out because the
    // log flood desynced the XML framing. On UART the logs leave via the device's UART
    // pins and the USB stream stays a clean XML dialog.
    private fun cmdSetRuntimeParameter(initializeDram: Boolean): String = cmd(
        "SET-RUNTIME-PARAMETER",
        "<checksum_level>NONE</checksum_level>",
        "<battery_exist>AUTO-DETECT</battery_exist>",
        "<da_log_level>INFO</da_log_level>",
        "<log_channel>UART</log_channel>",
        "<system_os>LINUX</system_os>",
        version = "1.1"
    ).replace("</da>", "<adv><initialize_dram>${if (initializeDram) "YES" else "NO"}</initialize_dram></adv></da>")

    private fun cmdHostSupportedCommands(): String = cmd(
        "HOST-SUPPORTED-COMMANDS",
        "<host_capability>CMD:DOWNLOAD-FILE^1@CMD:FILE-SYS-OPERATION^1@CMD:PROGRESS-REPORT^1@CMD:UPLOAD-FILE^1@</host_capability>"
    )

    private fun cmdNotifyInitHw() = cmd("NOTIFY-INIT-HW")
    /** mtkclient sends a timestamp ("%Y%m%dT%H%M%S") -- keep the same format for parity. */
    private fun cmdSetHostInfo(info: String) = cmd(
        "SET-HOST-INFO",
        "<info>" + (info.ifEmpty {
            java.text.SimpleDateFormat("yyyyMMdd'T'HHmmss", java.util.Locale.US)
                .format(java.util.Date())
        }) + "</info>"
    )
    /** BOOT-TO (mtkclient xml_cmd.py cmd_boot_to): at/jmp address + the host-side
     *  buffer URI. The DA only parses the LENGTH out of the echoed source_file;
     *  0x7fe83c09a04c is mtkclient's verbatim host-offset placeholder. */
    private fun cmdBootTo(addr: Int, length: Int) = cmd(
        "BOOT-TO",
        "<at_address>0x${java.lang.Long.toHexString(addr.toLong() and 0xFFFFFFFFL)}</at_address>",
        "<jmp_address>0x${java.lang.Long.toHexString(addr.toLong() and 0xFFFFFFFFL)}</jmp_address>",
        "<source_file>MEM://0x7fe83c09a04c:0x${java.lang.Long.toHexString(length.toLong())}</source_file>"
    )
    private fun cmdGetHwInfo() = cmd("GET-HW-INFO", "<target_file>MEM://0x7fe83c138700:0x200000</target_file>")
    private fun cmdGetDevInfo() = cmd("SECURITY-GET-DEV-FW-INFO", "<target_file>MEM://0x8000000:0x100000</target_file>")
    private fun cmdGetSysProperty(key: String) = cmd("GET-SYS-PROPERTY", "<key>$key</key>", "<target_file>MEM://0x7fe83c138700:0x200000</target_file>")
    private fun cmdReadPartitionTable() = cmd("READ-PARTITION-TABLE", "<target_file>MEM://0x7fe83c538720:0x200000</target_file>")
    private fun cmdReadFlash(partType: String, offset: Long, length: Long) = cmd(
        "READ-FLASH",
        "<partition>$partType</partition>",
        "<offset>0x${java.lang.Long.toHexString(offset)}</offset>",
        "<length>0x${java.lang.Long.toHexString(length)}</length>",
        "<target_file>ROM_0</target_file>"
    )
    private fun cmdWriteFlash(partType: String, offset: Long, length: Long) = cmd(
        "WRITE-FLASH",
        "<partition>$partType</partition>",
        "<offset>0x${java.lang.Long.toHexString(offset)}</offset>",
        "<source_file>MEM://0x8000000:0x${java.lang.Long.toHexString(length)}</source_file>"
    )
    private fun cmdErasePartition(name: String) = cmd("ERASE-PARTITION", "<partition>$name</partition>")
    private fun cmdEraseFlash(partType: String, offset: Long, length: Long) = cmd(
        "ERASE-FLASH",
        "<partition>$partType</partition>",
        "<offset>0x${java.lang.Long.toHexString(offset)}</offset>",
        "<length>0x${java.lang.Long.toHexString(length)}</length>"
    )
    private fun cmdReboot() = cmd("REBOOT", "<action>IMMEDIATE</action>")
    private fun cmdSecuritySetFlashPolicy(length: Int) = cmd(
        "SECURITY-SET-FLASH-POLICY",
        "<source_file>MEM://0x8000000:0x${java.lang.Long.toHexString(length.toLong())}</source_file>"
    )

    // ---------------------------------------------------------------------------------
    // DA bring-up
    // ---------------------------------------------------------------------------------

    /** The XML DA announces itself with a bare CMD:START right after JUMP_DA. The DA
     *  needs a moment to exec, so the first read uses an extended patient-read budget
     *  ([deadlineMs], mtkclient waits with growing timeouts the same way). */
    fun expectStart(deadlineMs: Long = 20_000L) {
        readDeadlineMs = deadlineMs
        val started = System.currentTimeMillis()
        val result = runCatching { getCommandResult() }
        readDeadlineMs = 10_000L
        if (result.getOrNull() !is CmdStart) {
            val waited = (System.currentTimeMillis() - started) / 1000
            throw DaXmlException(
                "DA did not announce CMD:START within $waited s " +
                    (result.exceptionOrNull()?.let { "-- ${it.message}" } ?: "-- unexpected response")
            )
        }
        log("[DA] CMD:START received after ${System.currentTimeMillis() - started} ms -- ack sent.")
    }

    /** SET-RUNTIME-PARAMETER: log level / channel + the DRAM-init flag (mtkclient
     *  setup_env sends initialize_dram=YES unconditionally -- correct on a BROM link
     *  where the DA must bring DRAM up from its own EMI table). On a preloader link
     *  DRAM is ALREADY initialized and live: the X135G DA1 (verified from the actual
     *  loader image, which carries the full LPDDR4 init code and the XML node
     *  da/adv/initialize_dram) stalls right here when told to re-initialize live
     *  DRAM, so the flag must be NO there. */
    fun setupEnv(initializeDram: Boolean = true) {
        sendCommand(cmdSetRuntimeParameter(initializeDram))
    }

    /** Host capability + hardware init + host info (mtkclient upload_da1 tail).
     *  Host info uses the mtkclient timestamp format (empty string -> now).
     *
     *  mtkclient calls these three send_commands WITHOUT checking their results
     *  (xml_lib.py upload_da1: "self.setup_env(); self.setup_hw_init();
     *  self.setup_host_info()"), and send_command itself turns dialog-level
     *  rejections (ERR!UNSUPPORTED / CMD:END with result != OK) into a drained
     *  False -- never an exception. So a DA that refuses any of these still ends
     *  up with a working session. Same tolerance here: the rejection was already
     *  drained inside sendCommand (reply read, acked, CMD:START consumed), so the
     *  dialog is clean for the next command; log it and move on. Transport-level
     *  failures (timeouts / disconnects, plain IOException) still propagate --
     *  they mean the DA itself is gone, exactly like in mtkclient. */
    fun setupHost() {
        try {
            sendCommand(cmdHostSupportedCommands())
        } catch (e: DaXmlException) {
            log("[DA] DA1 rejected HOST-SUPPORTED-COMMANDS (${e.message}) -- tolerated, non-fatal (mtkclient upload_da1 ignores this result).")
        }
        try {
            sendCommand(cmdNotifyInitHw())
        } catch (e: DaXmlException) {
            log("[DA] DA1 rejected NOTIFY-INIT-HW (${e.message}) -- tolerated, non-fatal (mtkclient upload_da1 ignores this result).")
        }
        try {
            sendCommand(cmdSetHostInfo(""))
        } catch (e: DaXmlException) {
            log("[DA] DA1 rejected SET-HOST-INFO (${e.message}) -- tolerated, non-fatal (mtkclient upload_da1 ignores this result).")
        }
    }

    /** host capability + hardware init AGAIN once DA2 is running (mtkclient upload_da:
     *  "self.setup_hw_init()" directly after boot_to, result unchecked there too).
     *
     *  THE X135G FIX (2026-12-21 00:41 log): the Samsung v6 agent answers the
     *  post-transfer re-announce with plain-text ERR!UNSUPPORTED -> the tool used to
     *  throw DaXmlException("DA does not support: HOST-SUPPORTED-COMMANDS") and abort
     *  a transfer that had ALREADY completed. mtkclient tolerates exactly this:
     *  send_command returns False on ERR!UNSUPPORTED after draining, and setup_hw_init
     *  never looks at it -- the flash proceeds (speed bump -> SLA -> GET-HW-INFO all
     *  still work). Keep the same contract: reject -> drained -> logged -> next
     *  command; only real transport deaths (timeout/disconnect) stay fatal. */
    fun setupHwInit() {
        try {
            sendCommand(cmdHostSupportedCommands())
        } catch (e: DaXmlException) {
            log("[DA] DA2 rejected HOST-SUPPORTED-COMMANDS (${e.message}) -- tolerated, non-fatal (mtkclient setup_hw_init ignores this result; the stage-2 transfer is already complete).")
        }
        try {
            sendCommand(cmdNotifyInitHw())
        } catch (e: DaXmlException) {
            log("[DA] DA2 rejected NOTIFY-INIT-HW (${e.message}) -- tolerated, non-fatal (mtkclient setup_hw_init ignores this result).")
        }
    }

    /** USB speed bump -- only sent after DA2 is up (mtkclient change_usb_speed). */
    fun bumpUsbSpeed() {
        runCatching { sendCommand(cmdCanHigherUsbSpeed()) }
            .onFailure { log("CAN-HIGHER-USB-SPEED not supported by this DA (non-fatal).") }
    }

    private fun cmdCanHigherUsbSpeed() =
        cmd("CAN-HIGHER-USB-SPEED", "<target_file>MEM://0x7fe8463ed240:0x40</target_file>")

    /** EMMC-CONTROL (mtkclient cmd_emmc_control; used by check_lifecycle). */
    private fun cmdEmmcControl(function: String) = cmd(
        "EMMC-CONTROL",
        "<function>$function</function>",
        "<target_file>MEM://0x7fe83c338710:0x200000</target_file>"
    )

    /** UPLOAD-FILE flow: stream [data] to the DA in 0x400-byte frames
     *  (mtkclient xml_lib.py upload(): ack_value(length) -> OK -> per frame
     *  ack_value(0) -> OK -> raw frame -> OK, then CMD:END OK -> CMD:START).
     *
     *  Frame size 0x400, NOT the packet_length the DA announced: the X135G agent
     *  answers BOOT-TO with packet_length=0x1000 but its data-frame reader stops
     *  draining after exactly 0x400 (1024) payload bytes -- two device runs, two
     *  builds, identical stall point -- then waits ~15 s for the next per-frame ack
     *  and aborts the dialog with ERR while the host is still blocked writing the
     *  rest of the oversized frame. 0x400 is the XML DA's classic chunk size, aligns
     *  1:1 with that reader, and cannot deadlock; the extra round-trips cost ~2 s
     *  for a 392 KB stage 2.
     *
     *  Frame-stall resync (superset of mtkclient, kept as a safety net for a pickier
     *  agent): when a frame write stalls at byte N, probe the IN endpoint for ~3 s.
     *  A quick frame means the DA already closed a N-byte frame and waits for the
     *  next ack -- adopt N as the frame size and continue (the undelivered bytes are
     *  picked up by the following frames; the stream is position-based). Silence
     *  means the DA is still mid-frame and wants the rest of the announced frame --
     *  resume writing it. An ERR answer means the DA already aborted the dialog
     *  (frame-size deadlock) -- reported verbatim. Both rescue paths rejoin the
     *  normal per-frame ack dialog without resending anything the DA already
     *  consumed. */
    private fun upload(file: DwnFile, data: ByteArray, raw: Boolean = false) {
        val length = Regex(":0x([0-9a-fA-F]+)$").find(file.sourceFile)?.groupValues?.get(1)
            ?.toLong(16) ?: data.size.toLong()
        // Guard: the DA's source_file length must match what we actually have; without
        // this check a mismatched length would loop forever sending empty chunks.
        if (length <= 0L || length > data.size) {
            log("Upload length mismatch: DA asked for 0x${java.lang.Long.toHexString(length)}, payload is ${data.size} bytes -- using the payload size.")
        }
        val realLength = length.coerceIn(1L, data.size.toLong())
        // mtkclient streams in the packet_length the DA announced; the X135G agent
        // announces 0x1000 but its reader only takes 0x400 (see the doc above), so the
        // announcement is trusted only inside the proven-safe range and otherwise
        // replaced by 0x400. The resync below adapts to anything smaller.
        val announced = file.packetLength
        val packetLen = if (announced in 64..0x400) announced else 0x400
        log("[DA] Upload: ${data.size} bytes (0x${java.lang.Long.toHexString(data.size.toLong())}) in " +
            "0x${java.lang.Long.toHexString(packetLen.toLong())}-byte packets" +
            (if (packetLen != announced) " (DA announced 0x${java.lang.Long.toHexString(announced.toLong())} -- oversized for its reader)" else ""))
        ackValue(realLength.toInt())
        var resp = getResponse()
        if (resp != "OK") throw DaXmlException("Upload: DA did not accept length ($resp)")
        var pos = 0
        var sentTotal = 0L
        var frameLen = packetLen
        var resyncs = 0
        while (sentTotal < realLength) {
            ackValue(0)
            resp = getResponse()
            if (!resp.contains("OK")) throw DaXmlException("Upload: stage ACK0 failed ($resp)")
            val end = minOf(pos + frameLen, data.size)
            val chunk = data.copyOfRange(pos, end)
            try {
                xsendData(chunk)
            } catch (e: MtkUsbWriteException) {
                val got = e.bytesSent
                if (got <= 0) throw e
                resyncs++
                if (resyncs > 4) {
                    throw IOException(
                        "Upload: the DA kept stalling mid-frame after $resyncs resyncs " +
                            "(last frame 0x${java.lang.Long.toHexString(got.toLong())} bytes) -- aborting"
                    )
                }
                log("[DA] Frame stall at byte $got of a 0x${java.lang.Long.toHexString(frameLen.toLong())} frame -- probing DA state...")
                val pending = probeResponse()
                if (pending != null) {
                    if (!pending.contains("OK")) {
                        log("[DA] DA answered '$pending' to the probe -- it already aborted the dialog " +
                            "(frame-size deadlock: its reader stopped before the announced frame was complete).")
                        throw DaXmlException("Upload: DA aborted the transfer ($pending)")
                    }
                    log("[DA] DA closed a 0x${java.lang.Long.toHexString(got.toLong())}-byte frame (announced " +
                        "0x${java.lang.Long.toHexString(frameLen.toLong())}) -- resyncing to the learned frame size.")
                    frameLen = got
                    pos += got
                    sentTotal += got
                    continue
                }
                log("[DA] No DA answer -- still mid-frame, resuming the remaining ${chunk.size - got} bytes.")
                usb.write(chunk, got, chunk.size - got)
            }
            pos += chunk.size
            sentTotal += chunk.size
            resp = getResponse()
            if (!resp.contains("OK")) throw DaXmlException("Upload: chunk write failed at 0x${java.lang.Long.toHexString(sentTotal - chunk.size)}")
            onProgress(minOf(sentTotal, realLength), realLength)
        }
        if (raw) ack()
        val r = getCommandResult()
        ack()
        when (r) {
            is CmdEnd -> {
                if (r.result != "OK") throw DaXmlException(r.message ?: r.result)
                when (getCommandResult()) {
                    is CmdStart -> return
                    else -> throw DaXmlException("Upload: expected CMD:START after CMD:END")
                }
            }
            else -> throw DaXmlException("Upload: expected CMD:END, got ${r::class.simpleName}")
        }
    }

    /** BOOT-TO: upload + jump into DA2 (the big stage-2 agent living in DRAM).
     *  Verbatim mtkclient boot_to (xml_lib.py): the command is answered with
     *  CMD:DOWNLOAD-FILE whose source_file the DA echoes back verbatim -- including
     *  mtkclient's host-side buffer placeholder 0x7fe83c09a04c. upload() parses the
     *  transfer length out of that echoed URI, so the URI format must round-trip
     *  exactly like mtkclient's: MEM://<host_offset>:<length>. */
    fun bootTo(addr: Int, data: ByteArray) {
        log("[DA] BOOT-TO: at/jmp 0x${java.lang.Long.toHexString(addr.toLong() and 0xFFFFFFFFL)}, " +
            "${data.size} bytes (0x${java.lang.Long.toHexString(data.size.toLong())})")
        val r = sendCommand(cmdBootTo(addr, data.size))
        if (r is CmdDwn) {
            // Full answer fields in the log: packet_length is the single most diagnostic
            // number of the whole stage-2 transfer, so it must stay visible.
            log("[DA] DOWNLOAD-FILE answer: info=${r.file.info} checksum=${r.file.checksum} " +
                "packet_length=0x${java.lang.Long.toHexString(r.file.packetLength.toLong())} " +
                "source_file=${r.file.sourceFile}")
            upload(r.file, data, raw = false)
        } else throw DaXmlException("BOOT-TO: expected DOWNLOAD-FILE response")
    }

    /** EMMC-CONTROL / LIFE-CYCLE-STATUS (mtkclient check_lifecycle, upload_da tail).
     *  Read-only; agents without EMMC-CONTROL (this is a UFS device) answer
     *  ERR!UNSUPPORTED or a plain CMD:END -- both are non-fatal here. */
    fun checkLifecycle(): Boolean {
        return try {
            sendCommand(cmdEmmcControl("LIFE-CYCLE-STATUS"), noack = true)
            val r = getCommandResult()
            if (r !is CmdUp) {
                if (r is CmdEnd) {
                    ack()
                    runCatching { getCommandResult() }
                }
                return false
            }
            val data = download(r.file)
            val end = getCommandResult()
            ack()
            if (end is CmdEnd && end.result == "OK" && getCommandResult() is CmdStart) {
                data.contentEquals(byteArrayOf(0x4F, 0x4B, 0x00)) // "OK\0" == healthy life cycle
            } else false
        } catch (e: Exception) {
            log("[DA] LIFE-CYCLE-STATUS not supported by this agent (non-fatal).")
            false
        }
    }

    // ---------------------------------------------------------------------------------
    // Info commands
    // ---------------------------------------------------------------------------------

    /** GET-HW-INFO: storage type (EMMC/UFS), block size, sizes, CID. */
    fun getHwInfo(): StorageInfo {
        sendCommand(cmdGetHwInfo(), noack = true)
        val r = getCommandResult()
        if (r !is CmdUp) throw DaXmlException("GET-HW-INFO: unexpected response")
        val data = String(download(r.file), Charsets.UTF_8)
        val end = getCommandResult()
        ack()
        val ok = when (end) {
            is CmdEnd -> end.result == "OK"
            else -> false
        }
        if (!ok) throw DaXmlException("GET-HW-INFO: END not OK")
        if (getCommandResult() !is CmdStart) throw DaXmlException("GET-HW-INFO: no START")
        val type = field(data, "storage")
        // Fallback only applies when the DA's own response omits block_size outright.
        // JEDEC UFS (JESD220E, Unit Descriptor bLogicalBlockSize) floors the logical block
        // size at 0x0C -> 2^12 = 4096 bytes; a real UFS device cannot report 512. eMMC has
        // no such floor and is 512 almost universally. A blanket 512 fallback was therefore
        // silently wrong for every UFS device whenever this field was absent.
        val block = field(data, "block_size").removePrefix("0x").toLongOrNull(16)
            ?: if (type.equals("UFS", true)) 4096L else 512L
        val info = if (type.equals("EMMC", true)) {
            StorageInfo(
                type = "EMMC",
                blockSize = block,
                boot1Size = field(data, "boot1_size").removePrefix("0x").toLongOrNull(16) ?: 0,
                boot2Size = field(data, "boot2_size").removePrefix("0x").toLongOrNull(16) ?: 0,
                rpmbSize = field(data, "rpmb_size").removePrefix("0x").toLongOrNull(16) ?: 0,
                userSize = field(data, "user_size").removePrefix("0x").toLongOrNull(16) ?: 0,
                cid = field(data, "id").ifEmpty { field(data, "emmc_cid") }
            )
        } else {
            // UFS: LUA0/1 are the boot LUNs, LUA2 the user area (mtkclient storage.py),
            // LUA3 the RPMB-sized LUN.
            StorageInfo(
                type = "UFS",
                blockSize = block,
                boot1Size = field(data, "lua0_size").removePrefix("0x").toLongOrNull(16) ?: 0,
                boot2Size = field(data, "lua1_size").removePrefix("0x").toLongOrNull(16) ?: 0,
                rpmbSize = field(data, "lua3_size").removePrefix("0x").toLongOrNull(16) ?: 0,
                userSize = field(data, "lua2_size").removePrefix("0x").toLongOrNull(16) ?: 0,
                cid = field(data, "id").ifEmpty { field(data, "ufs_cid") }
            )
        }
        storage = info
        return info
    }

    /** SECURITY-GET-DEV-FW-INFO: rnd / hrid / socid (needed for the DA-stage SLA). */
    fun getDevInfo(): Map<String, ByteArray> {
        val content = HashMap<String, ByteArray>()
        sendCommand(cmdGetDevInfo(), noack = true)
        val r = getCommandResult()
        if (r !is CmdUp) return content
        val data = String(download(r.file), Charsets.UTF_8)
        val end = getCommandResult()
        ack()
        if (end is CmdEnd && end.result == "OK") {
            if (getCommandResult() is CmdStart) {
                content["rnd"] = field(data, "rnd").hexToBytesSafe()
                content["hrid"] = field(data, "hrid").hexToBytesSafe()
                content["socid"] = field(data, "socid").hexToBytesSafe()
                devRnd = content["rnd"] ?: ByteArray(0)
            }
        }
        return content
    }

    /** GET-SYS-PROPERTY DA.SLA -- "DISABLED" means the agent accepts plain commands. */
    fun checkSla(): Boolean {
        val text = getSysProperty("DA.SLA") ?: return false
        if (text.contains("item key=")) {
            val value = text.substringAfter("item key=").substringAfter('>').substringBefore('<')
            return value.uppercase() != "DISABLED"
        }
        return false
    }

    private fun String.hexToBytesSafe(): ByteArray {
        val clean = trim().removePrefix("0x")
        if (clean.isEmpty() || clean.length % 2 != 0) return ByteArray(0)
        return try {
            clean.chunked(2).map { it.toInt(16).toByte() }.toByteArray()
        } catch (_: Exception) {
            ByteArray(0)
        }
    }

    // ---------------------------------------------------------------------------------
    // Data download helpers
    // ---------------------------------------------------------------------------------

    /** Small XML payload download (partition table, HW info): all chunks, then one ack. */
    private fun download(file: UpFile): ByteArray {
        val resp = getResponse()
        if (!resp.contains("OK@")) throw DaXmlException("Download: no OK@ length ($resp)")
        val length = resp.substringAfter("@").trimEnd('\u0000').removePrefix("0x").toLongOrNull(16)?.toInt()
            ?: throw DaXmlException("Download: bad length")
        ack()
        val sresp = getResponse()
        if (!sresp.contains("OK")) throw DaXmlException("Download: DA not ready ($sresp)")
        ack()
        val bos = ByteArrayOutputStream(length)
        var remaining = length
        while (remaining > 0) {
            val chunkLen = xread()
            var got = 0
            while (got < chunkLen) {
                val chunk = usb.readOnce(chunkLen - got, 10000)
                bos.write(chunk)
                got += chunk.size
            }
            remaining -= chunkLen
        }
        ack()
        return bos.toByteArray()
    }

    /** Streaming bulk download (READ-FLASH): chunks are acked one by one. */
    private fun downloadRaw(file: UpFile, out: OutputStream, total: Long) {
        val resp = getResponse()
        if (!resp.contains("OK@")) throw DaXmlException("Download: no OK@ length ($resp)")
        val length = resp.substringAfter("@").trimEnd('\u0000').removePrefix("0x").toLongOrNull(16) ?: total
        ack()
        val sresp = getResponse()
        if (!sresp.contains("OK")) throw DaXmlException("Download: DA not ready ($sresp)")
        ack()
        var remaining = length
        while (remaining > 0) {
            val chunkLen = xread()
            var got = 0
            while (got < chunkLen) {
                val chunk = usb.readOnce(chunkLen - got, 15000)
                out.write(chunk)
                got += chunk.size
            }
            remaining -= chunkLen
            onProgress(length - remaining, length)
            ack()
            val s = getResponse()
            if (!s.contains("OK")) break
            ack()
        }
    }

    // ---------------------------------------------------------------------------------
    // Partition / flash operations
    // ---------------------------------------------------------------------------------

    /** READ-PARTITION-TABLE -> XML <pt><name/><start/><size/></pt> list (byte offsets). */
    fun readPartitionTable(): List<MtkPartition> {
        sendCommand(cmdReadPartitionTable(), noack = true)
        val r = getCommandResult()
        if (r !is CmdUp) throw DaXmlException("READ-PARTITION-TABLE: unexpected response")
        val data = download(r.file)
        val end = getCommandResult()
        ack()
        if (end !is CmdEnd || end.result != "OK") throw DaXmlException("READ-PARTITION-TABLE: END not OK")
        if (getCommandResult() !is CmdStart) throw DaXmlException("READ-PARTITION-TABLE: no START")
        val text = String(data, Charsets.UTF_8)
        val parts = ArrayList<MtkPartition>()
        Regex("<pt>(.*?)</pt>", RegexOption.DOT_MATCHES_ALL).findAll(text).forEach { m ->
            val name = field(m.groupValues[1], "name")
            val start = field(m.groupValues[1], "start").removePrefix("0x").toLongOrNull(16)
            val size = field(m.groupValues[1], "size").removePrefix("0x").toLongOrNull(16)
            if (name.isNotBlank() && start != null && size != null && size > 0) {
                parts.add(MtkPartition(name, start, size))
            }
        }
        return parts
    }

    /** Reads [length] bytes at [offset] from [partType] into memory (bounded callers only). */
    fun readFlash(partType: String, offset: Long, length: Long): ByteArray {
        val bos = ByteArrayOutputStream()
        readFlashTo(partType, offset, length, bos)
        return bos.toByteArray()
    }

    /** Streaming READ-FLASH: writes every chunk straight into [out]. */
    fun readFlashTo(partType: String, offset: Long, length: Long, out: OutputStream) {
        sendCommand(cmdReadFlash(partType, offset, length), noack = true)
        val r = getCommandResult()
        if (r !is CmdUp) throw DaXmlException("READ-FLASH: unexpected response")
        downloadRaw(r.file, out, length)
        // End of transfer: the agent closes with CMD:END (result OK) followed by
        // CMD:START -- but some agents go straight to CMD:START. Accept both orders
        // (the same tolerance GET-HW-INFO / READ-PARTITION-TABLE already have), so a
        // successful read is never reported as a failure.
        when (val end = getCommandResult()) {
            is CmdEnd -> {
                if (end.result != "OK") throw DaXmlException(end.message ?: end.result)
                ack()
                if (getCommandResult() !is CmdStart) throw DaXmlException("READ-FLASH: no START after transfer")
            }
            is CmdStart -> return
            else -> throw DaXmlException("READ-FLASH: unexpected end-of-transfer response")
        }
    }

    /** WRITE-FLASH at a raw offset inside [partType]; pads the tail to 512 bytes. */
    fun writeFlash(partType: String, offset: Long, data: ByteArray) {
        var length = data.size.toLong()
        if (length % 512 != 0L) length += 512 - (length % 512)
        sendCommand(cmdWriteFlash(partType, offset, length), noack = true)
        val r = getCommandResult()
        if (r !is CmdFileSys || r.op.key != "FILE-SIZE") throw DaXmlException("WRITE-FLASH: expected FILE-SIZE")
        ackValue(length.toInt())
        val dwn = getCommandResult()
        if (dwn !is CmdDwn) throw DaXmlException("WRITE-FLASH: expected DOWNLOAD-FILE")
        val padded = if (data.size.toLong() == length) data else data + ByteArray((length - data.size).toInt())
        upload(dwn.file, padded, raw = true)
    }

    /** ERASE-PARTITION by name (the DA resolves name -> offset/size). */
    fun erasePartition(name: String) {
        sendCommand(cmdErasePartition(name))
    }

    /** ERASE-FLASH over a raw offset range. */
    fun eraseFlash(partType: String, offset: Long, length: Long) {
        sendCommand(cmdEraseFlash(partType, offset, length))
    }

    /** REBOOT (IMMEDIATE): device leaves the DA and re-enumerates. */
    fun reboot() {
        sendCommand(cmdReboot())
    }

    /** GET-SYS-PROPERTY for any key ("DA.SLA", "DA.CERT", "DA.RPMB", ...) -- raw XML. */
    fun getSysProperty(key: String): String? {
        return try {
            sendCommand(cmdGetSysProperty(key), noack = true)
            val r = getCommandResult()
            if (r !is CmdUp) return null
            val data = download(r.file)
            val end = getCommandResult()
            ack()
            if (end !is CmdEnd || end.result != "OK") return null
            if (getCommandResult() !is CmdStart) return null
            String(data, Charsets.UTF_8)
        } catch (_: Exception) {
            null
        }
    }

    /** Raw value of the DA.SLA property ("DISABLED" / "ENABLED" / ...), or null when the
     *  agent does not report it. Used for the "SLA PROP" line in the connect readout. */
    fun getSlaPropertyText(): String? {
        val text = getSysProperty("DA.SLA") ?: return null
        if (!text.contains("item key=")) return null
        return text.substringAfter("item key=").substringAfter('>').substringBefore('<').trim()
    }

    // ---------------------------------------------------------------------------------
    // Device info readout (build properties from the flash, reference-tool style)
    // ---------------------------------------------------------------------------------

    /** Detects the filesystem of a partition from its first bytes:
     *  EROFS (magic 0xE0F5E1E2 little-endian at offset 0) or ext4 (0xEF53 at 0x438). */
    fun detectFsMagic(header: ByteArray): String {
        val erofs = byteArrayOf(0xE2.toByte(), 0xE1.toByte(), 0xF5.toByte(), 0xE0.toByte())
        if (header.size >= 4 && header.copyOfRange(0, 4).contentEquals(erofs)) return "EROFS"
        if (header.size >= 0x43A && header[0x438] == 0x53.toByte() && header[0x439] == 0xEF.toByte()) return "EXT4"
        return ""
    }

    /** build.prop keys the reader looks for, mapped to logical field names. Samsung puts
     *  the same key in system/vendor/product scopes (ro.product.model / ro.product.vendor.
     *  model / ...), so the regexes accept the scope prefixes and keep the first hit. */
    private val PROP_KEYS: Map<String, Regex> = linkedMapOf(
        "marketName" to Regex("(?:^|[\n\r])ro[.a-z]*smarket[.a-z]*=(\\S+)"),
        "model" to Regex("(?:^|[\n\r])ro\\.product\\.(?:vendor\\.|system\\.|odm\\.)?model=(\\S+)"),
        "manufacturer" to Regex("(?:^|[\n\r])ro\\.product\\.(?:vendor\\.|system\\.|odm\\.)?manufacturer=(\\S+)"),
        "brand" to Regex("(?:^|[\n\r])ro\\.product\\.(?:vendor\\.|system\\.)?brand=(\\S+)"),
        "device" to Regex("(?:^|[\n\r])ro\\.product\\.(?:vendor\\.|system\\.)?device=(\\S+)"),
        "product" to Regex("(?:^|[\n\r])ro\\.product\\.(?:vendor\\.|system\\.)?name=(\\S+)"),
        "android" to Regex("(?:^|[\n\r])ro\\.build\\.version\\.release=(\\S+)"),
        "sdk" to Regex("(?:^|[\n\r])ro\\.build\\.version\\.sdk=(\\S+)"),
        "securityPatch" to Regex("(?:^|[\n\r])ro\\.build\\.version\\.security_patch=(\\S+)"),
        "oneui" to Regex("(?:^|[\n\r])ro\\.[a-z.]*oneui=(\\S+)"),
        "buildId" to Regex("(?:^|[\n\r])ro\\.build\\.id=(\\S+)"),
        "displayId" to Regex("(?:^|[\n\r])ro\\.build\\.display\\.id=(\\S+)"),
        "buildDate" to Regex("(?:^|[\n\r])ro\\.build\\.date=([^\n\r]+)"),
        "fingerprint" to Regex("(?:^|[\n\r])ro\\.build\\.fingerprint=(\\S+)"),
    )

    /** Reads the Android build properties ("device info") straight from the flash:
     *  scans the first bytes of the vendor / system / product / omr partitions for
     *  build.prop text. build.prop files are small and EROFS stores small files
     *  inline uncompressed, so a bounded plain-text scan finds them without a full
     *  filesystem driver (the same read-only trick the reference tools use).
     *  Returns the found values plus "fs" = filesystem detected on the first scanned
     *  partition (EROFS / EXT4). Read-only; never writes anything. */
    fun readDeviceProps(
        partitions: List<MtkPartition>,
        maxBytesPerPartition: Long = 8L * 1024 * 1024,
        preferredNames: List<String> = listOf("vendor", "system", "product", "omr")
    ): Map<String, String> {
        val found = linkedMapOf<String, String>()
        val targets = partitions.filter { p ->
            preferredNames.any { n -> p.name.equals(n, ignoreCase = true) || p.name.startsWith(n, ignoreCase = true) }
        }
        var fsType = ""
        for (part in targets) {
            if (found.size >= PROP_KEYS.size) break
            val length = minOf(maxBytesPerPartition, part.sizeBytes).coerceAtLeast(0L)
            if (length < 0x440L) continue
            val data = try {
                readFlash(storage.partType, part.startByte, length)
            } catch (e: IOException) {
                log("Device info: could not read '${part.name}' -- ${e.message ?: "read failed"}")
                continue
            }
            if (fsType.isEmpty()) fsType = detectFsMagic(data.copyOfRange(0, minOf(data.size, 0x440)))
            val text = String(data, Charsets.ISO_8859_1)
            for ((key, rx) in PROP_KEYS) {
                if (found.containsKey(key)) continue
                val m = rx.find(text)
                if (m != null) found[key] = m.groupValues[1].trim().trim('\u0000')
            }
        }
        if (fsType.isNotEmpty()) found["fs"] = fsType
        return found
    }

    // ---------------------------------------------------------------------------------
    // Format-via-MISC + FRP
    // ---------------------------------------------------------------------------------

    /** Builds the AOSP bootloader_message image that makes the NEXT boot enter recovery
     *  with a factory reset: command[32] = "boot-recovery", recovery[768] =
     *  "recovery\n--wipe_data\n". 2048 bytes total, matching struct bootloader_message. */
    fun buildWipeMiscImage(): ByteArray {
        val img = ByteArray(BCB_SIZE)
        fun put(off: Int, s: String) {
            val b = s.toByteArray(Charsets.US_ASCII)
            System.arraycopy(b, 0, img, off, minOf(b.size, BCB_SIZE - off))
        }
        put(0, "boot-recovery")
        put(0x40, "recovery\n--wipe_data\n--reason=mtk_misc_wipe\n")
        return img
    }

    /** One-shot factory reset: writes the wipe BCB into misc, then reboots. The device's
     *  own recovery does the format (user data wiped, userdata rebuilt at full size). */
    fun formatViaMisc(partitions: List<MtkPartition>) {
        val misc = partitions.firstOrNull { it.name.equals("misc", ignoreCase = true) }
            ?: throw DaXmlException("misc partition not found in the partition table")
        val img = buildWipeMiscImage()
        if (img.size > misc.sizeBytes) throw DaXmlException("misc partition smaller than BCB")
        writeFlash(storage.partType, misc.startByte, img)
        log("Wipe flag written into misc (0x${java.lang.Long.toHexString(misc.startByte)}). Rebooting...")
        reboot()
    }

    /** Finds a partition by name (case-insensitive). */
    fun findPartition(partitions: List<MtkPartition>, name: String): MtkPartition? =
        partitions.firstOrNull { it.name.equals(name, ignoreCase = true) }

    // ---------------------------------------------------------------------------------
    // DA-stage SLA (RSA-OAEP-SHA256, mtkclient generate_da_sla_signature)
    // ---------------------------------------------------------------------------------

    /** RSA PKCS#1-OAEP encrypt with SHA256/MGF1-SHA256 using the (n, e) pair of a
     *  matched da_sla_keys entry -- exactly what mtkclient sends when the DA's SLA
     *  is enabled. [message] is the device's 16-byte rnd. */
    fun oaepEncrypt(n: BigInteger, e: BigInteger, message: ByteArray): ByteArray {
        val k = (n.bitLength() + 7) / 8
        val hLen = 32
        if (message.size > k - 2 * hLen - 2) throw DaXmlException("rnd too long for OAEP key size")
        val lHash = sha256(ByteArray(0))
        val seed = ByteArray(hLen).also { java.security.SecureRandom().nextBytes(it) }
        // EM = 0x00 || maskedSeed || maskedDB ; DB = lHash || PS(0x00...) || 0x01 || M
        val db = ByteArray(k - hLen - 1)
        System.arraycopy(lHash, 0, db, 0, hLen)
        db[db.size - message.size - 1] = 0x01
        System.arraycopy(message, 0, db, db.size - message.size, message.size)
        // One MGF1 stream over the whole EM body: seed part XORs the seed, rest XORs the DB.
        val t = mgf1Sha256(seed, k - 1)
        val maskedSeed = ByteArray(hLen) { (seed[it].toInt() xor t[it].toInt()).toByte() }
        val maskedDb = ByteArray(db.size) { (db[it].toInt() xor t[hLen + it].toInt()).toByte() }
        val em = ByteArray(k)
        em[0] = 0x00
        System.arraycopy(maskedSeed, 0, em, 1, hLen)
        System.arraycopy(maskedDb, 0, em, 1 + hLen, db.size)
        val c = BigInteger(1, em).modPow(e, n)
        // Right-align the ciphertext into exactly k bytes (like PyCryptodome does).
        val raw = c.toByteArray()
        val srcStart = if (raw.size > k) 1 else 0
        val srcLen = raw.size - srcStart
        val out = ByteArray(k)
        System.arraycopy(raw, srcStart, out, k - srcLen, srcLen)
        return out
    }

    /** MGF1 with SHA-256: exactly [maskLen] bytes of mask for the given seed. */
    private fun mgf1Sha256(seed: ByteArray, maskLen: Int): ByteArray {
        val out = ByteArray(maskLen)
        var pos = 0
        var counter = 0
        while (pos < maskLen) {
            val buf = seed + byteArrayOf(
                ((counter ushr 24) and 0xFF).toByte(),
                ((counter ushr 16) and 0xFF).toByte(),
                ((counter ushr 8) and 0xFF).toByte(),
                (counter and 0xFF).toByte()
            )
            val digest = sha256(buf)
            System.arraycopy(digest, 0, out, pos, minOf(32, maskLen - pos))
            pos += 32
            counter++
        }
        return out
    }

    private fun sha256(data: ByteArray): ByteArray =
        java.security.MessageDigest.getInstance("SHA-256").digest(data)

    /** Fixed SLA signature mtkclient uploads for Transsion (Infinix/Tecno/itel) agents
     *  when no key matches -- embedded from mtkclient xml_lib.py upload_da(). */
    private val TRANSSION_SLA_SIGNATURE: ByteArray = run {
        val hex =
            "46177D7539E98DF6D6FF46C2E5BB459A059F91E5100EA9AE5908804F009E339372BD94D937C366B0320CD58ED905997D2D529E6285E3358EDE178C33BDD067295F4B18E701C39B96A7B6F4C8B8CE3DAC115BAF30254561CC5A64FB9FDCD45A28F7058EBC0A707EC5146C296FF72E7C33C0CC254A2F2A78F6C7BD9D2692B2145C2334A10BEE6D8B9303D8F368E630B49AA2C783A170A5449F7E9DCFF8C8EA8690F05B6F3ED4D3DED5B1FAB30A82E93FBFC91D3B4F03728597AB27E3A4F06600D76FA0D50DE3D8BAD6E0CF45654DBA23121F601130C2AB61B3F4C867E5BC0FD6B25C3F9FEBCD1B3393EF6406AF8C440CE3454C3689AE88405F8A2B875EC0C32A9B"
        hex.chunked(2).map { it.toInt(16).toByte() }.toByteArray()
    }

    /** DA-stage SLA: match a da_sla_keys entry by its modulus embedded in DA2, then
     *  upload the OAEP(rnd) signature via SECURITY-SET-FLASH-POLICY (mtkclient handle_sla:
     *  the DA answers with DOWNLOAD-FILE and the signature is streamed as the payload).
     *  No-match fallback follows mtkclient upload_da: the Transsion fixed signature when
     *  the agent contains "Transsion", otherwise the all-zero signature. */
    fun handleDaSla(da2: ByteArray): Boolean {
        if (!checkSla()) return true // disabled: nothing to do
        log("DA XML SLA is enabled -- looking for a matching key...")
        val info = getDevInfo()
        val rnd = info["rnd"] ?: throw DaXmlException("DA did not report rnd for SLA")
        var matched: MtkSlaKey? = null
        for (key in MtkSlaKeys.usableDaSlaKeys) {
            val nBytes = key.n.toByteArray().let { if (it[0] == 0.toByte()) it.copyOfRange(1, it.size) else it }
            if (indexOfBytes(da2, nBytes) != -1) {
                matched = key
                break
            }
        }
        val signature: ByteArray = if (matched == null) {
            if (String(da2, Charsets.ISO_8859_1).contains("Transsion")) {
                log("No DA SLA key matched -- agent is Transsion (Infinix/Tecno/itel): using the embedded fixed signature.")
                TRANSSION_SLA_SIGNATURE
            } else {
                log("No DA SLA key matched this agent -- trying the zero signature...")
                ByteArray(0x100)
            }
        } else {
            log("DA SLA key matched: ${matched.vendor} / ${matched.name}")
            oaepEncrypt(matched.n, matched.e, rnd)
        }
        val r = sendCommand(cmdSecuritySetFlashPolicy(signature.size))
        if (r !is CmdDwn) throw DaXmlException("SECURITY-SET-FLASH-POLICY: expected DOWNLOAD-FILE")
        upload(r.file, signature, raw = false)
        log("SLA signature accepted.")
        return true
    }

    private fun indexOfBytes(haystack: ByteArray, needle: ByteArray): Int {
        if (needle.isEmpty() || needle.size > haystack.size) return -1
        outer@ for (i in 0..haystack.size - needle.size) {
            for (j in needle.indices) {
                if (haystack[i + j] != needle[j]) continue@outer
            }
            return i
        }
        return -1
    }
}
