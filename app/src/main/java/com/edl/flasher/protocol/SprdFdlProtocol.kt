package com.edl.flasher.protocol

import com.edl.flasher.usb.EdlUsbTransport
import java.io.IOException

/**
 * Minimal Unisoc / Spreadtrum boot-ROM (BROM) + FDL1/FDL2 downloader, used by the
 * T509 tab.
 *
 * This talks the classic SPRD "BSL" HDLC framing that every public Unisoc flash
 * tool (research-download style) is built on:
 *   - every frame is wrapped in 0x7E ... 0x7E
 *   - inside a frame, any literal 0x7E is sent as 0x7D 0x5E and any literal 0x7D
 *     is sent as 0x7D 0x5D (byte stuffing)
 *   - a frame carries a big-endian 2-byte command/response id, a big-endian 2-byte
 *     payload length, the payload itself, then a 2-byte checksum
 *
 * NOTE: the boot ROM on a freshly-powered-on chip is normally silent until it sees
 * a specific wake pattern on the data lines (what research-download tools send as
 * repeated 0x7E "sync" bytes at a known baud before the handshake). The exact
 * command ids below follow the widely-documented BSL command set, but Unisoc varies
 * small details (ack ids, checksum seed) between SoC generations. If [connect] logs
 * a response that doesn't look like [REP_ACK]/[REP_VER], paste that raw hex back so
 * the ids here can be calibrated against this specific chip -- same iterative process
 * used to tune the Sahara/Firehose byte offsets elsewhere in this app.
 */
class SprdFdlProtocol(
    private val transport: EdlUsbTransport,
    private val log: (String) -> Unit,
    /** Where the boot ROM should place FDL1 / FDL2 in RAM. These are SoC specific (0 is never
     *  valid). Values below come from this device's own address.txt: FDL1 = 0x5500,
     *  FDL2 = 0x9EFFFE00 -- the FDL2 address happened to already match the old generic default,
     *  which is why only FDL1 changed here. If upload still fails at START_DATA, recalibrate
     *  against a fresh address dump for the exact chip in hand. */
    var fdl1LoadAddr: Int = 0x5500,
    var fdl2LoadAddr: Int = 0x9EFFFE00.toInt()
) {
    companion object {
        private const val HDLC_FLAG = 0x7E
        private const val HDLC_ESCAPE = 0x7D
        private const val HDLC_ESCAPE_MASK = 0x20

        // BSL command ids (host -> device)
        private const val CMD_CONNECT = 0x0000
        private const val CMD_START_DATA = 0x0001
        private const val CMD_MIDST_DATA = 0x0002
        private const val CMD_END_DATA = 0x0003
        private const val CMD_EXEC_DATA = 0x0004
        private const val CMD_NORMAL_RESET = 0x0005
        private const val CMD_ERASE_FLASH = 0x000A
        private const val CMD_CHECK_BAUD = 0x007E
        // Read-back verification (see [readPartitionByName]): CMD_READ_START selects the
        // partition and declares how many bytes to read, then one CMD_READ_MIDST per chunk
        // pulls data back the other way, and CMD_READ_END closes the read. These three were
        // originally guessed as 0x0006/0x0007 (reusing END_DATA=0x0003 to close) and a real
        // device rejected that: "unexpected response id for cmd (READ_START 'misc')".
        // Corrected to match the actual values in the reference tool's SprdFdlProtocol.cs
        // (ReadPartitionDataAsync: READ_START=0x10, READ_MIDST=0x11, READ_END=0x12).
        private const val CMD_READ_START = 0x0010
        private const val CMD_READ_MIDST = 0x0011
        private const val CMD_READ_END = 0x0012
        private const val PART_NAME_BYTES = 72 // 36 UTF-16LE chars

        // From docs/T509_ENGINE.md (github.com/SM-T509/Unisoc_T618_Source) -- confirmed
        // real settle times, not a guess: too short a wait here is a likely cause of a
        // "handshake failed" that is actually just the device not finished re-enumerating
        // yet. FDL1_SETTLE_MS: DRAM/clock init + USB re-enumeration after FDL1 starts
        // running. FDL2_SETTLE_MS: FDL1 finalizing the FDL2 image in RAM before EXEC.
        private const val FDL1_SETTLE_MS = 15000L
        private const val FDL2_SETTLE_MS = 5000L

        // BSL response ids (device -> host)
        private const val REP_ACK = 0x0080
        private const val REP_VER = 0x0081
        private const val REP_INVALID_CMD = 0x0082
        private const val REP_UNKNOWN_CMD = 0x0083
        private const val REP_OPERATION_FAILED = 0x0084
        // Was 0x0085 (guessed); the reference tool's WaitAckAsync/ReadPartitionDataAsync
        // (SprdFdlProtocol.cs) uses 0x93 for a read-data chunk, which the real device log
        // above's "unexpected response id" also points at -- corrected to match.
        private const val REP_READ_DATA = 0x0093
        // Fourth id WaitAckAsync (reference SprdFdlProtocol.cs) accepts as an ack; not
        // otherwise documented here, kept as a named constant rather than a bare 0x96 so a
        // future reader doesn't have to go re-derive where it came from.
        private const val REP_ALT_ACK = 0x0096

        // Per-stage MIDST_DATA chunk size. This must match what the running loader on the
        // device actually expects -- it is NOT a free tuning knob. The reference tool's own
        // SPRD BROM client (SprdBromProtocol.cs, ChunkSize) uses 528 bytes while BROM/FDL1 is
        // the active stage and switches to 2112 bytes only once FDL2 is running
        // (_hdlc.SetFdlMode(); _options.ChunkSize = 2112). The previous flat 1024-byte chunk
        // size for every stage, including the FDL1 upload, does not match either of those and
        // is the likely cause of a device that ACKs START_DATA but then never ACKs the first
        // MIDST_DATA chunk (seen as "BROM: no response within 10000ms" right after "uploading
        // FDL1 to..." in the log) -- the firmware is waiting for a 528-byte packet and never
        // gets one.
        private const val FDL1_CHUNK_SIZE = 528
        private const val FDL2_CHUNK_SIZE = 2112
    }

    /** BROM frames carry CRC16-CCITT; once FDL1 is running the frames carry the 16-bit
     *  ones-complement sum instead. */
    @Volatile private var useCrc16 = true

    private val rxPending = java.io.ByteArrayOutputStream()

    private fun crc16(bytes: ByteArray): Int {
        var crc = 0
        for (b in bytes) {
            crc = crc xor ((b.toInt() and 0xFF) shl 8)
            repeat(8) { crc = if (crc and 0x8000 != 0) (crc shl 1) xor 0x1021 else crc shl 1 }
            crc = crc and 0xFFFF
        }
        return crc
    }

    private fun frameCrc(bytes: ByteArray): Int = if (useCrc16) crc16(bytes) else checksum(bytes)

    private fun checksum(bytes: ByteArray): Int {
        var sum = 0
        var i = 0
        while (i + 1 < bytes.size) {
            sum += ((bytes[i].toInt() and 0xFF) shl 8) or (bytes[i + 1].toInt() and 0xFF)
            i += 2
        }
        if (i < bytes.size) sum += (bytes[i].toInt() and 0xFF) shl 8
        while (sum shr 16 != 0) sum = (sum and 0xFFFF) + (sum shr 16)
        return sum.inv() and 0xFFFF
    }

    private fun stuff(raw: ByteArray): ByteArray {
        val out = ArrayList<Byte>(raw.size + 8)
        out.add(HDLC_FLAG.toByte())
        for (b in raw) {
            val v = b.toInt() and 0xFF
            if (v == HDLC_FLAG || v == HDLC_ESCAPE) {
                out.add(HDLC_ESCAPE.toByte())
                out.add((v xor HDLC_ESCAPE_MASK).toByte())
            } else {
                out.add(b)
            }
        }
        out.add(HDLC_FLAG.toByte())
        return out.toByteArray()
    }

    private fun sendFrame(cmdId: Int, payload: ByteArray) {
        val body = ByteArray(4 + payload.size)
        body[0] = (cmdId shr 8).toByte()
        body[1] = cmdId.toByte()
        body[2] = (payload.size shr 8).toByte()
        body[3] = payload.size.toByte()
        payload.copyInto(body, 4)
        val crc = frameCrc(body)
        val full = body + byteArrayOf((crc shr 8).toByte(), crc.toByte())
        transport.write(stuff(full))
    }

    /** Reads one de-stuffed HDLC frame, returning (responseId, payload).
     *  Reads whole USB packets (a 1-byte bulk read overflows the 512-byte packet and loses
     *  data) and keeps any bytes after the closing flag for the next call. */
    private fun recvFrame(timeoutMs: Int = 5000): Pair<Int, ByteArray> {
        val deadline = System.currentTimeMillis() + timeoutMs
        val buf = ByteArray(4096)
        val raw = ArrayList<Byte>(256)
        var started = false
        var done = false

        fun consume(v: Int): Boolean {
            if (!started) { if (v == HDLC_FLAG) started = true; return false }
            if (v == HDLC_FLAG) return raw.isNotEmpty() // empty = back-to-back flags, keep waiting
            raw.add(v.toByte()); return false
        }

        // bytes left over from the previous read first
        val leftover = rxPending.toByteArray(); rxPending.reset()
        var li = 0
        while (li < leftover.size && !done) { done = consume(leftover[li++].toInt() and 0xFF) }
        if (done && li < leftover.size) rxPending.write(leftover, li, leftover.size - li)

        while (!done && System.currentTimeMillis() < deadline) {
            val n = try {
                transport.read(buf, timeoutMs = 500)
            } catch (e: IOException) {
                if (!transport.isConnected) throw e
                continue // plain read timeout: keep waiting until the deadline
            }
            var i = 0
            while (i < n && !done) { done = consume(buf[i++].toInt() and 0xFF) }
            if (done && i < n) rxPending.write(buf, i, n - i)
        }
        if (!done) throw IOException("BROM: no response within ${timeoutMs}ms")

        val unstuffed = ArrayList<Byte>(raw.size)
        var i = 0
        while (i < raw.size) {
            val v = raw[i].toInt() and 0xFF
            if (v == HDLC_ESCAPE && i + 1 < raw.size) {
                unstuffed.add(((raw[i + 1].toInt() and 0xFF) xor HDLC_ESCAPE_MASK).toByte())
                i += 2
            } else {
                unstuffed.add(raw[i]); i += 1
            }
        }
        if (unstuffed.size < 6) throw IOException("BROM: short/garbled response (${unstuffed.size} bytes)")
        val id = ((unstuffed[0].toInt() and 0xFF) shl 8) or (unstuffed[1].toInt() and 0xFF)
        val len = ((unstuffed[2].toInt() and 0xFF) shl 8) or (unstuffed[3].toInt() and 0xFF)
        if (unstuffed.size < 6 + len) throw IOException("BROM: truncated response 0x${id.toString(16)} (len=$len, got ${unstuffed.size - 6})")
        val payload = ByteArray(len) { unstuffed[4 + it] }
        val bodyForCrc = unstuffed.subList(0, 4 + len).toByteArray()
        val gotCrc = ((unstuffed[4 + len].toInt() and 0xFF) shl 8) or (unstuffed[5 + len].toInt() and 0xFF)
        val wantCrc = frameCrc(bodyForCrc)
        if (gotCrc != wantCrc) {
            throw IOException(
                "BROM: checksum mismatch on response 0x${id.toString(16)} " +
                    "(got 0x${gotCrc.toString(16)}, expected 0x${wantCrc.toString(16)}, mode=${if (useCrc16) "CRC16" else "SUM"})"
            )
        }
        return id to payload
    }

    /** [context] is a short human label for what this call was trying to do ("START_DATA
     *  misc", "MIDST_DATA chunk 3/40 splloader", ...) -- every error below includes it, so a
     *  failure says what it was doing instead of only which raw command id failed. Omit it
     *  (default "") for calls where the caller already logs that context right before. */
    private fun expectAck(cmdId: Int, payload: ByteArray = ByteArray(0), timeoutMs: Int = 5000, context: String = ""): ByteArray {
        val label = if (context.isNotEmpty()) " ($context)" else ""
        sendFrame(cmdId, payload)
        val (id, resp) = recvFrame(timeoutMs)
        when (id) {
            // The reference tool's own WaitAckAsync (SprdFdlProtocol.cs) treats 0x80, 0x81,
            // 0x93, and 0x96 all as a successful ack for a START_DATA/MIDST_DATA/END_DATA/
            // ERASE_FLASH exchange, not just 0x80 -- some FDL2 builds reply with one of the
            // others here. Being stricter than that (the previous behavior: REP_ACK only)
            // turned a legitimate ack into a thrown "unexpected response" error.
            REP_ACK, REP_VER, REP_READ_DATA, REP_ALT_ACK -> return resp
            REP_INVALID_CMD -> throw IOException("BROM: device reported INVALID_CMD for 0x${cmdId.toString(16)}$label")
            REP_UNKNOWN_CMD -> throw IOException("BROM: device reported UNKNOWN_CMD for 0x${cmdId.toString(16)}$label")
            REP_OPERATION_FAILED -> throw IOException("BROM: operation failed for 0x${cmdId.toString(16)}$label")
            else -> throw IOException(
                "BROM: unexpected response id 0x${id.toString(16)} (${resp.size} bytes) for cmd 0x${cmdId.toString(16)}$label " +
                    "-- paste this hex back to calibrate: ${resp.joinToString("") { "%02x".format(it) }}"
            )
        }
    }

    /** Sends a command and tolerates a missing reply instead of throwing -- used only for
     *  END_DATA and EXEC_DATA. The reference tool's own BROM client (SprdBromProtocol.cs,
     *  DownloadFdlAsync) does exactly this for both: it logs whatever comes back but does
     *  NOT fail the transfer when nothing does. This matters specifically for EXEC_DATA on
     *  the T509 recovery-stub chain -- the stub's whole point is to hijack control flow
     *  before the normal boot ROM code can send a BSL ACK, so a real device legitimately
     *  gives EXEC_DATA no response at all right when it's working; treating that silence as
     *  a failure (the previous behavior here) aborted a chain that was actually succeeding. */
    private fun sendTolerant(cmdId: Int, payload: ByteArray = ByteArray(0), timeoutMs: Int = 5000): Boolean {
        sendFrame(cmdId, payload)
        return try {
            recvFrame(timeoutMs)
            true
        } catch (e: IOException) {
            // No reply is expected and fine here -- see the comment on this function.
            false
        }
    }

    /** Wakes the boot ROM and performs the initial BSL handshake. Call right after
     *  opening the USB interface on a freshly (re)connected BROM-mode device. */
    @Volatile var isConnected: Boolean = false
        private set

    /** Reads and discards whatever is already sitting in the USB IN buffer, with no
     *  assumptions about its content. A half-finished previous handshake (one sync
     *  byte answered, the rest never read) is the single most common reason a retry
     *  gets an out-of-sync reply -- this clears that leftover state so the next
     *  attempt starts from a clean slate. A read timeout (nothing left to drain)
     *  ends the loop; it is the normal/expected way to detect "buffer is empty". */
    private fun drainStale() {
        val scratch = ByteArray(256)
        repeat(32) {
            try {
                val n = transport.read(scratch, timeoutMs = 150)
                if (n <= 0) return
            } catch (e: IOException) {
                return
            }
        }
    }

    /** Forgets any previous handshake state. Call this before re-opening the USB
     *  interface after a disconnect, same as SaharaProtocol.resetSession(). */
    fun resetSession() {
        isConnected = false
    }

    /** Performs the BSL handshake, retrying up to [maxAttempts] times. Each retry
     *  re-drains the buffer first (see [drainStale]) instead of assuming the previous
     *  attempt left the link in a known state -- this is the actual, verifiable fix
     *  for a handshake that got out of sync, as opposed to any specific byte sequence
     *  this app cannot guarantee for every Unisoc baseband. */
    /** Wakes the ROM/FDL: one 0x7E, answered by a REP_VER frame (version string). */
    private fun syncBaud(timeoutMs: Int = 1500) {
        rxPending.reset()
        transport.write(byteArrayOf(HDLC_FLAG.toByte()))
        val (id, resp) = recvFrame(timeoutMs)
        if (id != REP_VER) throw IOException("BROM: sync got 0x${id.toString(16)} instead of VER (${resp.size} bytes)")
    }

    // One line on success, one line per retry -- the previous version printed four technical
    // lines ("sync attempt...", "sync OK (...)", "handshake (CONNECT)...", "handshake OK.")
    // for every single connect() call, which every T509 button (Force BROM, Fix Handshake,
    // Exit BROM, FRP + MDM) triggers at least once. None of that detail is actionable for the
    // person using the app; only the end result and, on a retry, that a retry happened.
    fun connect(maxAttempts: Int = 3) {
        useCrc16 = true
        drainStale()
        var lastError: Exception? = null
        for (attempt in 1..maxAttempts) {
            try {
                syncBaud()
                expectAck(CMD_CONNECT)
                isConnected = true
                log("Connected to BROM.")
                return
            } catch (e: Exception) {
                lastError = e
                if (attempt < maxAttempts) { log("Connection attempt $attempt/$maxAttempts failed, retrying..."); drainStale() }
            }
        }
        isConnected = false
        throw IOException("BROM handshake failed after $maxAttempts attempt(s): ${lastError?.message}")
    }

    private fun addrLenPayload(loadAddr: Int, length: Int): ByteArray {
        val p = ByteArray(8)
        p[0] = (loadAddr shr 24).toByte(); p[1] = (loadAddr shr 16).toByte()
        p[2] = (loadAddr shr 8).toByte(); p[3] = loadAddr.toByte()
        p[4] = (length shr 24).toByte(); p[5] = (length shr 16).toByte()
        p[6] = (length shr 8).toByte(); p[7] = length.toByte()
        return p
    }

    /** Sends one MIDST_DATA chunk, retrying up to 3 times (matching the reference tool's own
     *  retry loop) before giving up -- a single dropped ACK on an otherwise healthy link
     *  used to fail the whole transfer immediately. */
    private fun sendMidstChunkWithRetry(chunk: ByteArray, attempts: Int = 3) {
        var lastError: Exception? = null
        repeat(attempts) { attempt ->
            try {
                if (attempt > 0) Thread.sleep(100)
                expectAck(CMD_MIDST_DATA, chunk, timeoutMs = 10000)
                return
            } catch (e: Exception) {
                lastError = e
            }
        }
        throw lastError ?: IOException("MIDST_DATA failed for an unknown reason")
    }

    /** Sends START_DATA + MIDST_DATA* to [loadAddr], using [chunkSize] for every MIDST_DATA
     *  packet -- this MUST match what the currently-running loader expects (528 bytes while
     *  BROM/FDL1 is active, 2112 once FDL2 is running; see [FDL1_CHUNK_SIZE]/[FDL2_CHUNK_SIZE]).
     *  Does NOT send END_DATA or EXEC_DATA -- callers that need the normal "load and run" shape
     *  call [sendEnd] then [execLoaded] right after; callers following the T509 recovery-stub
     *  chain (see [uploadFdl1WithRecoveryStub]) call this twice with different end/exec
     *  patterns. */
    private fun sendStartAndData(label: String, bytes: ByteArray, loadAddr: Int, chunkSize: Int = FDL1_CHUNK_SIZE) {
        log("Uploading $label...")
        expectAck(CMD_START_DATA, addrLenPayload(loadAddr, bytes.size))
        var sent = 0
        while (sent < bytes.size) {
            val chunk = bytes.copyOfRange(sent, minOf(sent + chunkSize, bytes.size))
            sendMidstChunkWithRetry(chunk)
            sent += chunk.size
            if (sent % (chunkSize * 256) == 0) log("$label: ${sent / 1024}KB / ${bytes.size / 1024}KB")
        }
    }

    private fun sendEnd(label: String) {
        sendTolerant(CMD_END_DATA)
    }

    private fun execLoaded() {
        sendTolerant(CMD_EXEC_DATA)
    }

    /** Normal "load and run" shape used when BROM accepts the stage directly (a properly
     *  signed FDL1, or FDL2 once FDL1 is already running and trusted): START, MIDST*, END,
     *  EXEC, all for the one stage. This is NOT what T509 needs for its first,
     *  signature-checked FDL1 -- see [uploadFdl1WithRecoveryStub] for that. */
    private fun uploadStage(label: String, bytes: ByteArray, loadAddr: Int, settleMs: Long = 0, chunkSize: Int = FDL1_CHUNK_SIZE) {
        sendStartAndData(label, bytes, loadAddr, chunkSize)
        sendEnd(label)
        if (settleMs > 0) Thread.sleep(settleMs)
        execLoaded()
        log("$label is running.")
    }

    /** T509's actual BROM bring-up chain, captured from a real device trace
     *  (docs/T509_ENGINE.md in github.com/SM-T509/Unisoc_T618_Source's "Memory layout" /
     *  "Startup chain" sections) -- NOT the generic [uploadStage] shape:
     *
     *    1. upload FDL1 to 0x5500: START_DATA, MIDST_DATA*, END_DATA -- no EXEC yet.
     *    2. upload the recovery stub (128 bytes) to 0x3EE8: START_DATA, MIDST_DATA --
     *       deliberately NO END_DATA.
     *    3. EXEC_DATA once. BROM runs the stub, which bypasses the BootROM's signature
     *       check (CVE-2022-38694) and jumps into FDL1 -- this single EXEC_DATA is what
     *       starts FDL1, not step 1.
     *    4. CHECK_BAUD + CONNECT again, now against the running FDL1.
     *
     *  [fdl1Addr] defaults to [fdl1LoadAddr] (0x5500) for the normal flow; pass the same
     *  address with T509_Fix.bin as [fdl1Bytes] instead to repair a desynced handshake --
     *  per the same doc, "the boot SPL capture is preferred for handshake repair".
     *
     *  [reopen] is called once after the EXEC, before the first CONNECT attempt: running
     *  FDL1 usually makes the tablet drop the BROM USB handle and re-enumerate as a new
     *  "FDL1" device, so the caller closes the old handle and opens the new port (see
     *  EdlViewModel.reopenBromDeviceAfterFdl1Exec). Null = keep the current handle. */
    fun uploadFdl1WithRecoveryStub(fdl1Bytes: ByteArray, stubBytes: ByteArray, fdl1Addr: Int = fdl1LoadAddr, stubAddr: Int = 0x3EE8, reopen: (() -> Unit)? = null) {
        require(fdl1Bytes.isNotEmpty()) { "FDL1 file is empty -- refusing to upload nothing." }
        require(stubBytes.size == 128) { "Recovery stub should be exactly 128 bytes (per docs/T509_ENGINE.md); got ${stubBytes.size}. Refusing to run an unexpected payload at 0x${stubAddr.toUInt().toString(16)}." }
        sendStartAndData("FDL1", fdl1Bytes, fdl1Addr)
        sendEnd("FDL1")

        log("Uploading FDL1...")
        expectAck(CMD_START_DATA, addrLenPayload(stubAddr, stubBytes.size))
        // The stub (128 bytes) is well under one FDL1-stage chunk (528 bytes) either way, but
        // go through the same retry helper as every other MIDST_DATA send for consistency.
        sendMidstChunkWithRetry(stubBytes)
        // Deliberately no END_DATA here -- the captured trace shows EXEC_DATA follows the
        // stub's data directly.

        execLoaded()

        Thread.sleep(FDL1_SETTLE_MS)
        reopen?.invoke()
        useCrc16 = false
        drainStale()
        var last: Exception? = null
        repeat(3) {
            try {
                syncBaud(); expectAck(CMD_CONNECT); log("FDL1 is running."); return
            } catch (e: Exception) { last = e; drainStale() }
        }
        throw IOException("FDL1 did not answer after the recovery-stub exec: ${last?.message}")
    }

    /** Uploads FDL1, then re-syncs with it: FDL1 is a new program with its own link state
     *  (checksum framing instead of CRC16) and must be CONNECTed again before FDL2.
     *  [reopen] behaves exactly like the one in [uploadFdl1WithRecoveryStub]: called once
     *  after the EXEC so the caller can re-open the re-enumerated FDL1 USB port. */
    fun uploadFdl1(bytes: ByteArray, reopen: (() -> Unit)? = null) {
        require(bytes.isNotEmpty()) { "FDL1 file is empty -- refusing to upload nothing." }
        uploadStage("FDL1", bytes, fdl1LoadAddr)
        Thread.sleep(FDL1_SETTLE_MS)
        reopen?.invoke()
        useCrc16 = false
        drainStale()
        var last: Exception? = null
        repeat(3) {
            try {
                syncBaud(); expectAck(CMD_CONNECT); log("FDL1 is running."); return
            } catch (e: Exception) { last = e; drainStale() }
        }
        throw IOException("FDL1 did not answer after exec: ${last?.message}")
    }

    fun uploadFdl2(bytes: ByteArray) {
        require(bytes.isNotEmpty()) { "FDL2 file is empty -- refusing to upload nothing." }
        uploadStage("FDL2", bytes, fdl2LoadAddr, settleMs = FDL2_SETTLE_MS, chunkSize = FDL2_CHUNK_SIZE)
    }

    /** Builds the 72-byte UTF-16LE partition-name field FDL2 expects for both erase and
     *  write (it is the same "select partition" packet either way -- only the command id
     *  and whatever follows it differ). */
    private fun partitionNameBytes(name: String): ByteArray {
        val nameBytes = ByteArray(PART_NAME_BYTES)
        name.toByteArray(Charsets.UTF_16LE).copyInto(nameBytes, 0, 0, minOf(PART_NAME_BYTES - 2, name.length * 2))
        return nameBytes
    }

    /** Erases one partition by name once FDL2 is running (FDL2 understands
     *  partition names the same way fastboot/Odin do -- "userdata", "frp", etc). */
    fun erasePartitionByName(name: String, timeoutMs: Int = 60000) {
        log("Erasing '$name'...")
        // "userdata" can be tens of GB on a modern device; 30s was tuned for small
        // partitions like frp/persist and was timing out (false failure, not a real
        // erase failure) on bigger ones. Bumped to 60s here and callers can still pass
        // a larger value explicitly for very large storage.
        expectAck(CMD_ERASE_FLASH, partitionNameBytes(name), timeoutMs = timeoutMs, context = "ERASE_FLASH '$name'")
        log("'$name' erased.")
    }

    private fun lengthPayload(length: Int): ByteArray = byteArrayOf(
        (length shr 24).toByte(), (length shr 16).toByte(),
        (length shr 8).toByte(), length.toByte()
    )

    /** The reference tool's WritePartitionAsync/ReadPartitionDataAsync (SprdFdlProtocol.cs)
     *  build this field with C#'s `BitConverter.GetBytes((uint)length)`, which is
     *  LITTLE-endian on every host .NET actually runs that desktop tool on (x86/x64/ARM64
     *  are all little-endian) -- unlike [addrLenPayload]'s big-endian loader address+length
     *  field used for FDL1/FDL2 upload elsewhere in this file, which is a different command
     *  (START_DATA to a RAM address) handled by different code (BROM/FDL1 itself, not FDL2's
     *  partition layer) and is not necessarily encoded the same way. If START_DATA/READ_START
     *  still comes back INVALID_CMD/UNKNOWN_CMD after this, try [lengthPayload] (big-endian)
     *  instead. */
    private fun littleEndianLengthPayload(length: Int): ByteArray = byteArrayOf(
        length.toByte(), (length shr 8).toByte(),
        (length shr 16).toByte(), (length shr 24).toByte()
    )

    /** Reads back [length] bytes previously written to partition [name] and returns them.
     *  This is the other half of the write -> read-back comparison [writePartitionByName]
     *  now performs on every write -- a write that is never read back can silently corrupt
     *  a partition (bit flip, a USB hiccup mid-transfer) with the app still reporting
     *  success. Mirrors the write path's name-selected START/MIDST/END shape, but the data
     *  direction is reversed: CMD_READ_START selects the partition and declares how much to
     *  read, then each CMD_READ_MIDST request pulls the next chunk back as a REP_READ_DATA
     *  frame instead of acknowledging one we sent. Like [writePartitionByName]'s own
     *  framing, this has not been independently verified against a capture of this exact
     *  FDL2 build -- recalibrate if CMD_READ_START comes back INVALID_CMD/UNKNOWN_CMD. */
    private fun readPartitionByName(name: String, length: Int, timeoutMs: Int = 60000): ByteArray {
        expectAck(CMD_READ_START, partitionNameBytes(name) + littleEndianLengthPayload(length), timeoutMs = timeoutMs, context = "READ_START '$name'")
        val out = java.io.ByteArrayOutputStream(length)
        var remaining = length
        while (remaining > 0) {
            sendFrame(CMD_READ_MIDST, ByteArray(0))
            val (id, payload) = recvFrame(timeoutMs = 10000)
            if (id != REP_READ_DATA) {
                throw IOException(
                    "BROM: expected REP_READ_DATA while reading back '$name', got 0x${id.toString(16)} " +
                        "(${out.size()}/$length bytes read so far)"
                )
            }
            if (payload.isEmpty()) {
                throw IOException("BROM: '$name' read-back ended early (${out.size()}/$length bytes)")
            }
            out.write(payload)
            remaining -= payload.size
            if (out.size() % (FDL2_CHUNK_SIZE * 256) == 0) log("'$name' read-back: ${out.size() / 1024}KB / ${length / 1024}KB")
        }
        expectAck(CMD_READ_END, timeoutMs = timeoutMs, context = "READ_END after reading '$name'")
        return out.toByteArray()
    }

    /** Writes raw partition data by name once FDL2 is running: this is what actually
     *  restores a partition (splloader/misc/persistent/sec_efs) rather than erasing it.
     *  Uses the same START_DATA / MIDST_DATA / END_DATA sequence as [uploadStage], except
     *  the START_DATA payload selects a partition by name (the same 72-byte field
     *  [erasePartitionByName] uses) instead of a RAM address, and there is no EXEC_DATA
     *  afterwards -- nothing runs, it is just a flash write. NOT independently verified
     *  against a capture from this exact FDL2 build; if START_DATA comes back
     *  INVALID_CMD/UNKNOWN_CMD here, this payload shape needs recalibrating against a real
     *  trace before writing anything with it.
     *
     *  Every write is followed by a read-back comparison ([readPartitionByName]): without
     *  it a corrupted write (bit corruption, a momentary USB drop mid-transfer) would be
     *  reported as "written" even though flash actually holds something else. A mismatch
     *  throws instead of returning normally, so a caller that only logs success on normal
     *  return never gets to report it for data that didn't actually verify. */
    fun writePartitionByName(name: String, data: ByteArray, timeoutMs: Int = 60000) {
        log("Writing '$name' (${data.size} bytes)...")
        // The reference tool's WritePartitionAsync (SprdFdlProtocol.cs) sends the partition
        // name AND the data length together in START_DATA -- 76 bytes (72-byte name + 4-byte
        // length), not the name alone.
        expectAck(
            CMD_START_DATA,
            partitionNameBytes(name) + littleEndianLengthPayload(data.size),
            timeoutMs = timeoutMs,
            context = "START_DATA '$name' (selecting partition, size=${data.size})"
        )
        var sent = 0
        while (sent < data.size) {
            val chunk = data.copyOfRange(sent, minOf(sent + FDL2_CHUNK_SIZE, data.size))
            sendMidstChunkWithRetry(chunk)
            sent += chunk.size
            if (sent % (FDL2_CHUNK_SIZE * 256) == 0) log("'$name': ${sent / 1024}KB / ${data.size / 1024}KB")
        }
        expectAck(CMD_END_DATA, timeoutMs = timeoutMs, context = "END_DATA after writing '$name'")

        val readBack = readPartitionByName(name, data.size, timeoutMs)
        if (readBack.size != data.size) {
            throw IOException(
                "'$name' read-back size mismatch (wrote ${data.size} bytes, read back ${readBack.size}) " +
                    "-- write did not verify, partition may be corrupt"
            )
        }
        for (i in data.indices) {
            if (readBack[i] != data[i]) {
                throw IOException(
                    "'$name' read-back mismatch at offset $i -- write did not verify, partition may be corrupt"
                )
            }
        }
        log("'$name' written and verified.")
    }

    fun reset() {
        runCatching { sendFrame(CMD_NORMAL_RESET, ByteArray(0)) }
    }
}
