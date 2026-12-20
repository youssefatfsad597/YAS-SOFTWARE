package com.edl.flasher.protocol

import com.edl.flasher.usb.MtkUsbTransport
import java.io.IOException
import java.math.BigInteger

/** MediaTek Boot ROM / Preloader protocol, ported from mtkclient (Library/Port.py,
 *  Library/mtk_preloader.py, Library/Auth/sla.py -- GPLv3).
 *
 *  Handles everything up to the point where a Download Agent takes over:
 *  handshake, HW code, target config (SBC / SLA / DAA flags), MEID / SOC ID,
 *  SLA challenge-response (with the embedded mtkclient key DB), optional
 *  user-supplied DAA auth file upload, and SEND_DA / JUMP_DA.
 *
 *  Byte order follows mtkclient exactly: command payloads are big-endian
 *  (u32 echo values, lengths, addresses), while the SLA response length and
 *  the MEID / SOC ID status word are the two documented little-endian spots. */
class MtkBromProtocol(
    private val usb: MtkUsbTransport,
    private val log: (String) -> Unit
) {

    companion object {
        // BROM commands (mtkclient Preloader.Cmd)
        const val CMD_READ32 = 0xD1
        const val CMD_WRITE32 = 0xD4
        const val CMD_JUMP_DA = 0xD5
        const val CMD_SEND_DA = 0xD7
        const val CMD_GET_TARGET_CONFIG = 0xD8
        const val CMD_SEND_AUTH = 0xE2
        const val CMD_SLA = 0xE3
        const val CMD_GET_ME_ID = 0xE1
        const val CMD_GET_SOC_ID = 0xE7
        const val CMD_GET_BL_VER = 0xFE
        const val CMD_GET_HW_SW_VER = 0xFC
        const val CMD_GET_HW_CODE = 0xFD
        const val CMD_GET_VERSION = 0xFF

        const val STATUS_SLA_CHALLENGE_DONE = 0x7017 // SLA already unlocked / not required
        const val STATUS_SLA_REQUIRED = 0x1D0D       // returned by SEND_DA when SLA is enforced
        const val STATUS_AUTH_NOT_NEEDED = 0x1D0C

        /** PIDs that speak plain BROM (no lone-0xA0 wake byte before the handshake),
         *  copied from mtkclient run_handshake brom_pids. */
        val BROM_PIDS = listOf(0x0003, 0xF200, 0xD1E9, 0xD1E2, 0xD1EC, 0xD1DD)
    }

    var hwCode: Int = 0
        private set
    var hwVer: Int = 0
        private set
    var hwSubCode: Int = 0
        private set
    var swVer: Int = 0
        private set
    var isBrom: Boolean = false
        private set
    var targetConfig: TargetConfig = TargetConfig()
        private set
    var meId: ByteArray = ByteArray(0)
        private set
    var socId: ByteArray = ByteArray(0)
        private set

    /** Flags reported by GET_TARGET_CONFIG (0xD8). */
    data class TargetConfig(
        val raw: Int = 0,
        val sbc: Boolean = false,
        val sla: Boolean = false,
        val daa: Boolean = false,
        val cert: Boolean = false,
        val memRead: Boolean = false,
        val memWrite: Boolean = false
    ) {
        val secureDescription: String
            get() = buildString {
                if (sbc) append("SBC ")
                if (sla) append("SLA ")
                if (daa) append("DAA ")
                if (cert) append("CERT ")
                if (isEmpty()) append("none")
            }
    }

    class BromException(message: String) : IOException(message)

    // ---------------------------------------------------------------------------------
    // Low-level IO (mtkclient Port.py semantics)
    // ---------------------------------------------------------------------------------

    private fun write(data: ByteArray, offset: Int = 0, length: Int = data.size - offset) =
        usb.write(data, offset, length)

    /** Writes [data] and reads the same number of bytes back; BROM echoes every write. */
    private fun echo(data: ByteArray): Boolean = try {
        write(data)
        val resp = usb.readFully(data.size)
        resp.contentEquals(data)
    } catch (_: IOException) {
        false
    }

    /** echo() for a u32 written big-endian. */
    private fun echoDword(value: Int): Boolean = echo(
        byteArrayOf(
            ((value ushr 24) and 0xFF).toByte(),
            ((value ushr 16) and 0xFF).toByte(),
            ((value ushr 8) and 0xFF).toByte(),
            (value and 0xFF).toByte()
        )
    )

    private fun rbyte(count: Int): ByteArray = usb.readFully(count)

    /** u16 big-endian (mtkclient rword default). */
    private fun rwordBe(): Int {
        val b = rbyte(2)
        return ((b[0].toInt() and 0xFF) shl 8) or (b[1].toInt() and 0xFF)
    }

    /** u16 little-endian (used only for the MEID/SOC status word). */
    private fun rwordLe(): Int {
        val b = rbyte(2)
        return ((b[1].toInt() and 0xFF) shl 8) or (b[0].toInt() and 0xFF)
    }

    /** u32 big-endian (mtkclient rdword default). */
    private fun rdwordBe(): Int {
        val b = rbyte(4)
        return ((b[0].toInt() and 0xFF) shl 24) or ((b[1].toInt() and 0xFF) shl 16) or
            ((b[2].toInt() and 0xFF) shl 8) or (b[3].toInt() and 0xFF)
    }

    // ---------------------------------------------------------------------------------
    // Handshake + info commands
    // ---------------------------------------------------------------------------------

    /** The BROM handshake: each of the four start bytes must be echoed inverted
     *  (mtkclient run_handshake: startcmd A0 0A 50 05, expected 5F F5 AF FA).
     *  Non-BROM PIDs get one extra lone 0xA0 first (preloader ports wake on it) --
     *  mtkclient brom_pids = [0x3, 0xF200, 0xD1E9, 0xD1E2, 0xD1EC, 0xD1DD]. */
    fun handshake(retries: Int = 8): Boolean {
        val startcmd = byteArrayOf(0xA0.toByte(), 0x0A, 0x50, 0x05)
        if (usb.pid !in BROM_PIDS) {
            // mtkclient sends one lone 0xA0 before the sequence on preloader-mode ports.
            runCatching { write(byteArrayOf(0xA0.toByte())) }
            // Drain whatever the lone byte shook loose.
            usb.readAvailable(64, 100)
        }
        repeat(retries) {
            try {
                var ok = true
                for (b in startcmd) {
                    write(byteArrayOf(b))
                    val echo = usb.readFully(1)
                    val expected = (b.toInt().inv() and 0xFF).toByte()
                    if (echo[0] != expected) {
                        ok = false
                        break
                    }
                }
                if (ok) return true
                usb.readAvailable(64, 50)
            } catch (_: IOException) {
                usb.readAvailable(64, 50)
            }
        }
        return false
    }

    /** GET_HW_CODE (0xFD): 4 bytes -> high word = HW code, low word = HW version. */
    fun getHwCode() {
        if (!echo(byteArrayOf(CMD_GET_HW_CODE.toByte()))) throw BromException("GET_HW_CODE: no echo")
        val v = rdwordBe()
        hwCode = (v ushr 16) and 0xFFFF
        hwVer = v and 0xFFFF
    }

    /** GET_BL_VER (0xFE): answering 0xFE back means plain Boot ROM mode. */
    fun detectBromMode() {
        write(byteArrayOf(CMD_GET_BL_VER.toByte()))
        val resp = try {
            usb.readFully(1)[0].toInt() and 0xFF
        } catch (_: IOException) {
            return
        }
        isBrom = resp == CMD_GET_BL_VER
    }

    /** GET_TARGET_CONFIG (0xD8): u32 flags + u16 status. */
    fun getTargetConfig() {
        if (!echo(byteArrayOf(CMD_GET_TARGET_CONFIG.toByte()))) {
            log("Get_Target_Config not supported by this port -- assuming no SBC/SLA/DAA.")
            targetConfig = TargetConfig()
            return
        }
        val b = rbyte(6)
        val cfg = ((b[0].toInt() and 0xFF) shl 24) or ((b[1].toInt() and 0xFF) shl 16) or
            ((b[2].toInt() and 0xFF) shl 8) or (b[3].toInt() and 0xFF)
        val status = ((b[4].toInt() and 0xFF) shl 8) or (b[5].toInt() and 0xFF)
        if (status > 0xFF) throw BromException("Get Target Config error: 0x${status.toString(16)}")
        targetConfig = TargetConfig(
            raw = cfg,
            sbc = cfg and 0x1 != 0,
            sla = cfg and 0x2 != 0,
            daa = cfg and 0x4 != 0,
            cert = cfg and 0x10 != 0,
            memRead = cfg and 0x20 != 0,
            memWrite = cfg and 0x40 != 0
        )
    }

    /** GET_HW_SW_VER (0xFC): four u16 (subcode, hw ver, sw ver, reserved). */
    fun getHwSwVer() {
        if (!echo(byteArrayOf(CMD_GET_HW_SW_VER.toByte()))) return
        val b = rbyte(8)
        fun u16(i: Int) = ((b[i].toInt() and 0xFF) shl 8) or (b[i + 1].toInt() and 0xFF)
        hwSubCode = u16(0)
        hwVer = u16(2)
        swVer = u16(4)
    }

    /** GET_ME_ID (0xE1) -- 16-byte chip ID, unique per device. */
    fun getMeId() {
        if (!echo(byteArrayOf(CMD_GET_ME_ID.toByte()))) return
        val length = rdwordBe()
        if (length <= 0 || length > 256) return
        meId = rbyte(length)
        val status = rwordLe() // mtkclient reads this word little-endian
        if (status != 0) log("ME_ID status error: 0x${status.toString(16)}")
    }

    /** GET_SOC_ID (0xE7) -- available on newer chips. */
    fun getSocId() {
        if (!echo(byteArrayOf(CMD_GET_SOC_ID.toByte()))) return
        val length = rdwordBe()
        if (length <= 0 || length > 512) return
        socId = rbyte(length)
        val status = rwordLe()
        if (status != 0) log("SOC_ID status error: 0x${status.toString(16)}")
    }

    // ---------------------------------------------------------------------------------
    // SLA / DAA authentication
    // ---------------------------------------------------------------------------------

    /** PKCS#1 v1.5 type-01 signature with a raw (n, e) pair -- mtkclient sla.customized_sign.
     *  MTK signs with the "public" exponent of their stored key pair, hence the custom
     *  padding + the byte-pair swaps the challenge flow adds on both sides.
     *  EM layout is byte-exact mtkclient: 00 01 FF..FF 00 || msg -- the FF padding
     *  starts at INDEX 2 (em = b'\x00\x01' + b'\xFF'*(k-len-3) + b'\x00' + msg). */
    private fun customizedSign(modulus: BigInteger, exponent: BigInteger, msg: ByteArray): ByteArray {
        val k = (modulus.bitLength() + 7) / 8
        val em = ByteArray(k)
        em[0] = 0x00
        em[1] = 0x01
        for (i in 2 until k - msg.size - 1) em[i] = 0xFF.toByte()
        System.arraycopy(msg, 0, em, k - msg.size, msg.size)
        val sig = BigInteger(1, em).modPow(exponent, modulus)
        return toUnsignedBytes(sig, k)
    }

    private fun toUnsignedBytes(v: BigInteger, size: Int): ByteArray {
        val src = v.toByteArray()
        val out = ByteArray(size)
        if (src.size == size) return src
        if (src.size > size) {
            // Possible leading zero byte from two's-complement encoding.
            System.arraycopy(src, src.size - size, out, 0, size)
        } else {
            System.arraycopy(src, 0, out, size - src.size, src.size)
        }
        return out
    }

    private fun swapBytePairs(data: ByteArray): ByteArray {
        val out = data.copyOf()
        var i = 0
        while (i + 1 < out.size) {
            val t = out[i]
            out[i] = out[i + 1]
            out[i + 1] = t
            i += 2
        }
        return out
    }

    /** BROM SLA challenge flow (0xE3). Tries every key in mtkclient's brom_sla_keys DB.
     *  A device that already accepts the command (status 0x7017) is simply unlocked.
     *  The SLA command is re-echoed and a fresh challenge is read FOR EVERY KEY, exactly
     *  like mtkclient handle_sla: after a failed key attempt the device expects the next
     *  SLA command, so reusing the stale challenge would desync the USB stream. */
    fun slaChallenge(): Boolean {
        for (key in MtkSlaKeys.usableBromSlaKeys) {
            if (!echo(byteArrayOf(CMD_SLA.toByte()))) return false
            val status = rwordBe()
            if (status == STATUS_SLA_CHALLENGE_DONE) return true
            if (status > 0xFF) {
                log("SLA command error: 0x${status.toString(16)}")
                return false
            }
            val challengeLen = rdwordBe()
            if (challengeLen <= 0 || challengeLen > 0x400) throw BromException("SLA challenge length invalid: $challengeLen")
            val challenge = swapBytePairs(rbyte(challengeLen))
            val response = swapBytePairs(customizedSign(key.n, key.d, challenge))
            // Response length is written LITTLE-endian here (mtkclient quirk), echoed back BE.
            write(
                byteArrayOf(
                    (response.size and 0xFF).toByte(),
                    ((response.size ushr 8) and 0xFF).toByte(),
                    ((response.size ushr 16) and 0xFF).toByte(),
                    ((response.size ushr 24) and 0xFF).toByte()
                )
            )
            val echoLen = rdwordBe()
            if (echoLen != response.size) continue
            val st = rwordBe()
            if (st > 0xFF) {
                log("SLA response length error: 0x${st.toString(16)}")
                return false
            }
            write(response)
            val done = rdwordBe()
            if (done < 0xFF) {
                log("SLA challenge solved with key: ${key.vendor} / ${key.name}")
                return true
            }
            log("SLA key rejected (status 0x${done.toString(16)}) -- trying the next key...")
        }
        log("SLA challenge failed: none of the ${MtkSlaKeys.usableBromSlaKeys.size} known keys matched this device.")
        return false
    }

    /** SEND_AUTH (0xE2) with a user-supplied DAA auth file (e.g. auth_sv5.auth).
     *  BROM-ONLY command: mtkclient uploads the auth file exclusively on a BROM link
     *  (Library/mtk_preloader.py init(): "config.auth is not None and config.is_brom
     *  and target_config.daa"). Preloaders do not implement 0xE2 -- they never answer
     *  it, which used to stall the link for the full USB read timeout and desync the
     *  stream ("The device stopped responding"). In preloader mode the running
     *  preloader verifies the DA signature itself, so the auth file is not needed. */
    fun sendAuth(auth: ByteArray): Boolean {
        if (!isBrom) {
            log("Preloader mode: SEND_AUTH is a BROM-only command -- the auth file is not needed (the running preloader verifies the DA itself). Skipped automatically.")
            return true
        }
        var data = auth
        if (data.size % 2 != 0) data += byteArrayOf(0)
        val checksum = xor16Checksum(data)
        // Short first-answer timeout: a port that does not implement 0xE2 must fail
        // fast with a clear error instead of stalling for the full read timeout.
        write(byteArrayOf(CMD_SEND_AUTH.toByte()))
        val echo = runCatching { usb.readFully(1, 1500) }.getOrNull()
        if (echo == null || echo[0] != CMD_SEND_AUTH.toByte()) {
            throw BromException("SEND_AUTH: the device did not answer the auth command -- this port does not accept auth files (mtkclient only uploads them in BROM mode).")
        }
        write(intToBytesBe(data.size))
        val echoLen = rdwordBe()
        if (echoLen != data.size) throw BromException("SEND_AUTH: length echo mismatch")
        val status = rwordBe()
        if (status > 0xFF) {
            if (status == STATUS_AUTH_NOT_NEEDED) {
                log("No auth needed.")
                return true
            }
            log("Send auth error: 0x${status.toString(16)}")
            return false
        }
        uploadBody(data, checksum, zlpEvery0x2000 = false, settleMs = 35)
        return true
    }

    // ---------------------------------------------------------------------------------
    // DA upload
    // ---------------------------------------------------------------------------------

    /** XOR over 16-bit little-endian words (mtkclient prepare_data). */
    private fun xor16Checksum(data: ByteArray): Int {
        var sum = 0
        var i = 0
        while (i + 1 < data.size) {
            sum = sum xor ((data[i].toInt() and 0xFF) or ((data[i + 1].toInt() and 0xFF) shl 8))
            i += 2
        }
        if (data.size % 2 != 0) sum = sum xor (data[data.size - 1].toInt() and 0xFF)
        return sum and 0xFFFF
    }

    private fun intToBytesBe(value: Int): ByteArray = byteArrayOf(
        ((value ushr 24) and 0xFF).toByte(),
        ((value ushr 16) and 0xFF).toByte(),
        ((value ushr 8) and 0xFF).toByte(),
        (value and 0xFF).toByte()
    )

    /** Bulk-out body writer: chunked writes, optional ZLP every 0x2000 bytes + trailing ZLP,
     *  then the loader answers [checksum, status] (two big-endian u16).
     *  Returns true when the loader accepted the body (mtkclient upload_data semantics). */
    private fun uploadBody(data: ByteArray, expectedChecksum: Int, zlpEvery0x2000: Boolean, settleMs: Long): Boolean {
        val pkt = usb.maxInPacketSize.coerceAtLeast(64)
        var pos = 0
        while (pos < data.size) {
            val size = minOf(pkt, data.size - pos)
            write(data, pos, size)
            pos += size
            if (zlpEvery0x2000 && pos % 0x2000 == 0) usb.writeZlp()
        }
        usb.writeZlp()
        Thread.sleep(settleMs)
        val checksum = rwordBe()
        val status = rwordBe()
        if (status !in 0..0xFF) {
            throw BromException(
                "Upload failed -- the device rejected the image (signature/auth check returned status " +
                    "0x${status.toString(16)})."
            )
        }
        if (checksum != expectedChecksum && checksum != 0) {
            log("Warning: loader checksum echo differs from host checksum (mtkclient treats this as non-fatal).")
        }
        return true
    }

    /** SEND_DA (0xD7): address + length + sig_len, then body = data[without sig] + signature.
     *  The body equals [daData] itself (data+signature concatenated), matching mtkclient's
     *  prepare_data(dadata[:-sig_len], dadata[-sig_len:], size) for a full-size payload. */
    fun sendDa(address: Int, size: Int, sigLen: Int, daData: ByteArray): Boolean {
        require(daData.size == size) { "send_da: data size mismatch" }
        val checksum = xor16Checksum(daData)
        if (!echo(byteArrayOf(CMD_SEND_DA.toByte()))) throw BromException("SEND_DA: no echo")
        if (!echoDword(address)) throw BromException("SEND_DA: address echo failed")
        if (!echoDword(daData.size)) throw BromException("SEND_DA: size echo failed")
        if (!echoDword(sigLen)) throw BromException("SEND_DA: sig_len echo failed")
        val status = rwordBe()
        if (status == STATUS_SLA_REQUIRED) {
            if (isBrom) {
                log("Device requires SLA authentication -- trying known keys...")
                if (!slaChallenge()) return false
                // mtkclient send_da: after a successful SLA challenge the parameters are
                // already accepted -- the upload CONTINUES on the same command (status = 0),
                // it is NOT re-issued from SEND_DA.
                return uploadBody(daData, checksum, zlpEvery0x2000 = true, settleMs = 120)
            }
            // mtkclient send_da calls handle_sla(isbrom=is_brom) and handle_sla is a no-op
            // on a preloader link -- the preloader handles SLA itself, so the upload simply
            // continues (a preloader that rejects the DA fails the upload with a status).
            log("SLA demanded on the preloader link -- continuing the upload (preloader handles SLA itself).")
            return uploadBody(daData, checksum, zlpEvery0x2000 = true, settleMs = 120)
        }
        if (status !in 0..0xFF) {
            log("DA_Send status error: 0x${status.toString(16)}")
            return false
        }
        return uploadBody(daData, checksum, zlpEvery0x2000 = true, settleMs = 120)
    }

    /** JUMP_DA (0xD5): device re-enumerates once the code starts (or starts the XML DA). */
    fun jumpDa(address: Int): Boolean {
        if (!echo(byteArrayOf(CMD_JUMP_DA.toByte()))) throw BromException("JUMP_DA: no echo")
        write(intToBytesBe(address))
        val echoAddr = rdwordBe()
        if (echoAddr != address) throw BromException("JUMP_DA: address echo mismatch")
        val status = rwordBe()
        Thread.sleep(100)
        if (status == 0) return true
        log("JUMP_DA status error: 0x${status.toString(16)}")
        return false
    }

    fun resetState() {
        hwCode = 0
        hwVer = 0
        hwSubCode = 0
        swVer = 0
        meId = ByteArray(0)
        socId = ByteArray(0)
        targetConfig = TargetConfig()
    }

    /** Human-readable identity block for the console / info panel (reference-tool style). */
    fun describe(): String = buildString {
        append("Chipset ID : ${chipName(hwCode) ?: "MTK"}")
        append(" (${hwCode.toString(16).uppercase()}")
        if (hwSubCode != 0) append(" ${hwSubCode.toString(16).uppercase()}")
        if (hwVer != 0) append(" ${hwVer.toString(16).uppercase()}")
        append(") | Mode: ${if (isBrom) "BROM" else "Preloader"}")
        if (meId.isNotEmpty()) append("\nMEID : 0x${meId.toHexString()}")
        if (socId.isNotEmpty()) append("\nSOC ID : 0x${socId.toHexString()}")
    }

    private fun ByteArray.toHexString(): String = joinToString("") { "%02X".format(it) }
}

/** Short name map for the most common hwcodes (subset of mtkclient's brom_config). */
fun chipName(hwCode: Int): String? = when (hwCode) {
    0x0907 -> "MT6983 (Dimensity 9000)"
    0x1066 -> "MT6781 (Helio G96)"
    0x1129 -> "MT6855 (Dimensity 900)"
    0x1172 -> "MT6895 (Dimensity 8200)"
    0x1203 -> "MT6897 (Dimensity 8300 Ultra)"
    0x1208 -> "MT6789/MT8781 (Helio G99)"
    0x1209 -> "MT6835 (Dimensity 6100+)"
    0x1229 -> "MT6886 (Dimensity 7200)"
    0x1236 -> "MT6989 (Dimensity 9300+)"
    0x1296 -> "MT6985 (Dimensity 9200)"
    0x1375 -> "MT6878 (Dimensity 7300)"
    0x0765 -> "MT6580"
    0x0707 -> "MT6765"
    0x0709 -> "MT6768"
    0x0711 -> "MT6761"
    0x0721 -> "MT6762"
    0x0989 -> "MT6853/6873/6883"
    0x0B15 -> "MT6877/6893"
    0x1111 -> "MT6771/6779"
    0x3D07 -> "MT6739"
    0x8167 -> "MT8167/8516"
    0x8168 -> "MT8168"
    else -> null
}
