package com.edl.flasher.protocol

import com.edl.flasher.protocol.MtkDaXml.MtkPartition
import java.util.zip.CRC32

/**
 * Gate 4 support tables (MTK XML-DA service flow).
 *
 * MtkBcb -- AOSP bootloader_message (BCB) parsing/building for the verified Format flow
 * (BCB -> misc + reboot) and the Gate 4 BCB tab.
 *
 * MtkGptVerify -- Gate 2 read-only GPT sanity verification.
 *
 * (The MDM patch profile table was removed per request; the read->backup->patch->verify
 * mechanism can be re-introduced later from history if needed.)
 */

/**
 * AOSP bootloader_message (BCB) -- the struct written at LBA 0 of the `misc` partition.
 * Layout (Gate 4 spec): magic[8] = "BOOT-\0", command[32], status[32], recovery[768],
 * stage[32], remainder zero-filled; 2048 bytes total. MTK devices with older bootloaders
 * use the legacy variant WITHOUT the magic field (command at offset 0) -- [parse] detects
 * which variant the current block uses and [build] always writes the modern layout.
 */
data class BcbInfo(
    val variant: String,   // "AOSP (magic BOOT-)" or "legacy (command at 0)"
    val command: String,
    val status: String,
    val recovery: String,
    val stage: String
)

object MtkBcb {
    const val SIZE = 2048
    private const val OFF_COMMAND = 8       // modern: after magic[8]
    private const val OFF_STATUS = 40
    private const val OFF_RECOVERY = 72
    private const val OFF_STAGE = 840
    private const val LEN_COMMAND = 32
    private const val LEN_STATUS = 32
    private const val LEN_RECOVERY = 768
    private const val LEN_STAGE = 32
    private val MAGIC = "BOOT-".toByteArray(Charsets.US_ASCII) + ByteArray(3)

    fun build(command: String, recoveryPayload: String = ""): ByteArray {
        val img = ByteArray(SIZE)
        System.arraycopy(MAGIC, 0, img, 0, MAGIC.size)
        put(img, OFF_COMMAND, command, LEN_COMMAND)
        put(img, OFF_RECOVERY, recoveryPayload, LEN_RECOVERY)
        return img
    }

    /** Preset payloads for the Gate 3/4 BCB buttons (command + recovery body). */
    fun presetFactoryReset(): Pair<String, String> =
        "boot-recovery" to "recovery\n--wipe_data\n"
    fun presetFastboot(): Pair<String, String> =
        "boot-fastboot" to "recovery\n"
    fun presetRecovery(): Pair<String, String> =
        "boot-recovery" to "recovery\n"

    /** Parses a raw 2 KB misc block; recognises the modern (magic first) and the legacy
     *  (command at offset 0) layouts. Returns null when the block carries neither. */
    fun parse(block: ByteArray): BcbInfo? {
        if (block.size < SIZE) return null
        val magicOk = block[0] == MAGIC[0] && block[1] == MAGIC[1] &&
            block[2] == MAGIC[2] && block[3] == MAGIC[3] && block[4] == MAGIC[4]
        return if (magicOk) {
            BcbInfo(
                variant = "AOSP (magic BOOT-)",
                command = readStr(block, OFF_COMMAND, LEN_COMMAND),
                status = readStr(block, OFF_STATUS, LEN_STATUS),
                recovery = readStr(block, OFF_RECOVERY, LEN_RECOVERY),
                stage = readStr(block, OFF_STAGE, LEN_STAGE)
            )
        } else {
            val legacy = readStr(block, 0, LEN_COMMAND)
            if (legacy.isEmpty() || !legacy[0].isLetterOrDigit()) null
            else BcbInfo(
                variant = "legacy (command at 0)",
                command = legacy,
                status = readStr(block, LEN_COMMAND, LEN_STATUS),
                recovery = readStr(block, OFF_RECOVERY, LEN_RECOVERY),
                stage = readStr(block, OFF_STAGE, LEN_STAGE)
            )
        }
    }

    private fun put(img: ByteArray, off: Int, s: String, max: Int) {
        val b = s.toByteArray(Charsets.US_ASCII)
        System.arraycopy(b, 0, img, off, minOf(b.size, max))
    }

    private fun readStr(block: ByteArray, off: Int, len: Int): String {
        val end = off + len
        var stop = off
        while (stop < end && block[stop] != 0.toByte()) stop++
        return String(block, off, stop - off, Charsets.US_ASCII).trim()
    }
}

/**
 * Gate 2 -- read-only GPT sanity verification. The DA's READ-PARTITION-TABLE returns the
 * parsed partition list; the verifier re-reads the RAW GPT (primary header + entry array
 * from LBA 0..33 and the backup header + entry array from the last LBAs) and checks:
 *   1) the primary header parses (signature + header CRC32),
 *   2) the backup header parses AND its entry array CRC / count match the primary,
 *   3) every partition extent sits inside the reported user-area size.
 * Zero writes -- everything goes through MtkDaXml.readFlash.
 */
object MtkGptVerify {

    class GptException(message: String) : Exception(message)

    private fun crc32(data: ByteArray, off: Int, len: Int): Int {
        val c = CRC32()
        c.update(data, off, len)
        return c.value.toInt()
    }

    private fun u32(b: ByteArray, off: Int): Int =
        (b[off].toInt() and 0xFF) or ((b[off + 1].toInt() and 0xFF) shl 8) or
            ((b[off + 2].toInt() and 0xFF) shl 16) or ((b[off + 3].toInt() and 0xFF) shl 24)

    private fun u64(b: ByteArray, off: Int): Long {
        var v = 0L
        for (i in 7 downTo 0) v = (v shl 8) or (b[off + i].toInt() and 0xFF).toLong()
        return v
    }

    /** The three checks above; returns the log lines. Throws GptException on a hard FAIL. */
    fun verify(
        rawPrimary: ByteArray,
        rawBackup: ByteArray,
        backupHeaderOffsetInRaw: Long,
        partitions: List<MtkPartition>,
        userSize: Long
    ): List<String> {
        val lines = mutableListOf<String>()
        val LBA = 512

        // --- 1) primary header ---
        if (rawPrimary.size < 3 * LBA) throw GptException("primary GPT read too short (${rawPrimary.size} B)")
        val sig = String(rawPrimary, LBA, 8, Charsets.US_ASCII)
        if (sig != "EFI PART") throw GptException("primary GPT signature missing (found \"${sig.take(8)}\")")
        val hdrSize = u32(rawPrimary, LBA + 12)
        val storedHdrCrc = u32(rawPrimary, LBA + 16)
        val tmp = rawPrimary.copyOf()
        for (i in 0 until 4) tmp[LBA + 16 + i] = 0
        val calcHdrCrc = crc32(tmp, LBA, hdrSize)
        if (calcHdrCrc != storedHdrCrc) throw GptException("primary GPT header CRC mismatch")
        val entryCount = u32(rawPrimary, LBA + 80)
        val entrySize = u32(rawPrimary, LBA + 84)
        val entriesCrc = u32(rawPrimary, LBA + 88)
        val entriesStartLba = u64(rawPrimary, LBA + 72)
        val lastUsable = u64(rawPrimary, LBA + 48)
        lines.add("GPT check: primary header OK [entries=$entryCount x ${entrySize}B]")

        // --- 2) backup header ---
        if (userSize <= 0) {
            lines.add("GPT check: backup header SKIPPED (user-area size not reported)")
        } else {
            val bhOff = backupHeaderOffsetInRaw.toInt()
            if (bhOff < 0 || bhOff + 92 > rawBackup.size) throw GptException("backup header outside the read window")
            val bSig = String(rawBackup, bhOff, 8, Charsets.US_ASCII)
            if (bSig != "EFI PART") throw GptException("backup GPT signature missing")
            val bHdrSize = u32(rawBackup, bhOff + 12)
            val bStoredCrc = u32(rawBackup, bhOff + 16)
            val bTmp = rawBackup.copyOf()
            for (i in 0 until 4) bTmp[bhOff + 16 + i] = 0
            if (crc32(bTmp, bhOff, bHdrSize) != bStoredCrc) throw GptException("backup GPT header CRC mismatch")
            val bEntriesStartLba = u64(rawBackup, bhOff + 72)
            val bEntryCount = u32(rawBackup, bhOff + 80)
            val bEntriesCrc = u32(rawBackup, bhOff + 88)
            val eOff = (bEntriesStartLba * LBA - backupHeaderOffsetInRaw).toInt()
            val eLen = bEntryCount * entrySize
            if (eOff < 0 || eOff + eLen > rawBackup.size) throw GptException("backup entry array outside the read window")
            if (bEntryCount != entryCount) throw GptException("backup entry count $bEntryCount != primary $entryCount")
            val bCalc = crc32(rawBackup, eOff, eLen)
            if (bCalc != bEntriesCrc || bCalc != entriesCrc) throw GptException("backup entry-array CRC does not match the primary")
            lines.add("GPT check: backup header matches primary [OK]")
        }

        // --- 3) extents ---
        if (userSize > 0) {
            val limit = if (lastUsable in 1 until Long.MAX_VALUE / LBA) (lastUsable + 1) * LBA else userSize
            val bad = partitions.filter { it.startByte < 0 || it.endByte > minOf(limit, userSize) }
            if (bad.isEmpty()) {
                lines.add("GPT check: all ${partitions.size} extents inside the user area [OK]")
            } else {
                throw GptException(
                    "extents outside the user area: " +
                        bad.take(5).joinToString { "${it.name} (0x${java.lang.Long.toHexString(it.startByte)}+${it.sizeBytes})" }
                )
            }
        }
        return lines
    }

    /** Offset (in bytes) of the backup GPT header: the last LBA of the user area. */
    fun backupHeaderOffset(userSize: Long): Long = userSize - 512

    /** Byte offset the backup entry array starts at, relative to the 33-LBA window that
     *  ends at the backup header (window start = userSize - 33*512). */
    fun backupWindowStart(userSize: Long): Long = userSize - 33L * 512
}
