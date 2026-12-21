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
    // Standard AOSP bootloader_message (bootionic/bootloader_message.h):
    //   char command[32]; char status[32]; char recovery[768]; char stage[32]; char reserved[1184];
    // There is NO magic prefix in the real struct -- command starts at offset 0. The previous
    // build() here inserted an invented 8-byte "BOOT-" magic and pushed every field 8 bytes
    // later; the preloader/recovery on a plain-AOSP device (X135G / MT6789 included) reads
    // `command` at offset 0, so it never saw "boot-recovery" at all -- Format silently did
    // nothing to the real boot path even though the write+read-back verify passed (it was
    // only verifying against itself, at the wrong offset). Fixed to the real, standard layout.
    private const val OFF_COMMAND = 0
    private const val OFF_STATUS = 32
    private const val OFF_RECOVERY = 64
    private const val OFF_STAGE = 832
    private const val LEN_COMMAND = 32
    private const val LEN_STATUS = 32
    private const val LEN_RECOVERY = 768
    private const val LEN_STAGE = 32
    // Legacy/vendor layout some OEM recoveries (and older versions of this tool) use instead:
    // an 8-byte "BOOT-" magic before the command. Kept for parse()/detection only -- never
    // written by build() -- so Read BCB can still recognise and display a misc block a device
    // or a previous Format run left in that shape.
    private val LEGACY_MAGIC = "BOOT-".toByteArray(Charsets.US_ASCII) + ByteArray(3)
    private const val LEGACY_OFF_COMMAND = 8
    private const val LEGACY_OFF_STATUS = 40
    private const val LEGACY_OFF_RECOVERY = 72
    private const val LEGACY_OFF_STAGE = 840

    /** Builds a STANDARD AOSP bootloader_message (command at offset 0, no magic) -- the
     *  layout the device's own recovery/preloader actually parses. */
    fun build(command: String, recoveryPayload: String = ""): ByteArray {
        val img = ByteArray(SIZE)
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

    /** Parses a raw 2 KB misc block: tries the standard AOSP layout (command at offset 0)
     *  first -- that is what build() now writes and what almost every device's own
     *  recovery reads -- and falls back to the legacy magic-prefixed layout only when
     *  offset 0 is not a plausible command string, so a block left by an older run of
     *  this tool (or a vendor recovery that really does use that layout) still parses.
     *  Returns null when neither layout looks like a real bootloader_message. */
    fun parse(block: ByteArray): BcbInfo? {
        if (block.size < SIZE) return null
        val standard = readStr(block, OFF_COMMAND, LEN_COMMAND)
        if (standard.isNotEmpty() && standard[0].isLetterOrDigit()) {
            return BcbInfo(
                variant = "AOSP standard (command @0)",
                command = standard,
                status = readStr(block, OFF_STATUS, LEN_STATUS),
                recovery = readStr(block, OFF_RECOVERY, LEN_RECOVERY),
                stage = readStr(block, OFF_STAGE, LEN_STAGE)
            )
        }
        val magicOk = block[0] == LEGACY_MAGIC[0] && block[1] == LEGACY_MAGIC[1] &&
            block[2] == LEGACY_MAGIC[2] && block[3] == LEGACY_MAGIC[3] && block[4] == LEGACY_MAGIC[4]
        if (magicOk) {
            return BcbInfo(
                variant = "legacy (magic BOOT- + command @8)",
                command = readStr(block, LEGACY_OFF_COMMAND, LEN_COMMAND),
                status = readStr(block, LEGACY_OFF_STATUS, LEN_STATUS),
                recovery = readStr(block, LEGACY_OFF_RECOVERY, LEN_RECOVERY),
                stage = readStr(block, LEGACY_OFF_STAGE, LEN_STAGE)
            )
        }
        return null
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
 *   2) the backup header parses (signature + header CRC32) -- checked INDEPENDENTLY of (1),
 *      because a dead primary is exactly the case where knowing the backup is alive matters
 *      most (it is what makes a safe "restore primary from backup" possible instead of having
 *      to rebuild the table from a scatter file and an assumed sector size),
 *   3) when both parse, the backup entry array CRC / count must match the primary,
 *   4) every partition extent sits inside the reported user-area size.
 * Zero writes -- everything goes through MtkDaXml.readFlash. Never throws: every check
 * reports its own OK/FAILED line, and the caller decides overall pass/fail by scanning the
 * returned lines for "FAILED" (this is what lets a primary-GPT failure still show the backup
 * result instead of aborting before it is read).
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

    private data class HeaderInfo(
        val entryCount: Int,
        val entrySize: Int,
        val entriesCrc: Int,
        val entriesStartLba: Long,
        val lastUsable: Long
    )

    /** Parses+validates one GPT header (signature + header CRC32) at [off] inside [raw].
     *  Returns the parsed fields on success, or null (with the reason appended to [lines])
     *  on failure -- never throws, so the caller can still run the other, independent check. */
    private fun parseHeader(raw: ByteArray, off: Int, label: String, lines: MutableList<String>): HeaderInfo? {
        if (off < 0 || off + 92 > raw.size) {
            lines.add("GPT check: $label header FAILED -- read window too short for a header at this offset")
            return null
        }
        val sig = String(raw, off, 8, Charsets.US_ASCII)
        if (sig != "EFI PART") {
            lines.add("GPT check: $label header FAILED -- signature missing (found \"${sig.take(8)}\")")
            return null
        }
        val hdrSize = u32(raw, off + 12)
        if (hdrSize < 92 || off + hdrSize > raw.size) {
            lines.add("GPT check: $label header FAILED -- declared header size 0x${hdrSize.toString(16)} out of range")
            return null
        }
        val storedCrc = u32(raw, off + 16)
        val tmp = raw.copyOf()
        for (i in 0 until 4) tmp[off + 16 + i] = 0
        if (crc32(tmp, off, hdrSize) != storedCrc) {
            lines.add("GPT check: $label header FAILED -- header CRC mismatch (signature present, header itself is damaged)")
            return null
        }
        val info = HeaderInfo(
            entryCount = u32(raw, off + 80),
            entrySize = u32(raw, off + 84),
            entriesCrc = u32(raw, off + 88),
            entriesStartLba = u64(raw, off + 72),
            lastUsable = u64(raw, off + 48)
        )
        lines.add("GPT check: $label header OK [entries=${info.entryCount} x ${info.entrySize}B]")
        return info
    }

    /** Runs all checks; never throws. Scan the returned lines for "FAILED" to tell whether
     *  anything is actually wrong -- a FAILED primary with an OK backup means the table is
     *  recoverable by copying the backup back over the primary location; FAILED on both means
     *  the table has to be rebuilt from a matching scatter file (and a confirmed sector size). */
    fun verify(
        rawPrimary: ByteArray,
        rawBackup: ByteArray,
        backupWindowStartAbs: Long,
        partitions: List<MtkPartition>,
        userSize: Long,
        sectorSize: Long = 512L
    ): List<String> {
        val lines = mutableListOf<String>()
        // Everything below that locates bytes inside rawBackup is derived from this one
        // absolute (whole-disk) offset, so every offset stays in the same unit. The
        // previous version took a second, already-window-relative offset as a separate
        // parameter and mixed it with an absolute one (entriesStartLba * LBA) when
        // locating the entry array -- harmless while the backup header never parsed
        // (the old hardcoded 512 LBA), but wrong the moment it did.
        val backupHeaderOffsetInRaw = userSize - sectorSize - backupWindowStartAbs
        // Was hardcoded to 512 -- wrong for every UFS device (JEDEC floors UFS logical
        // blocks at 4096B; this device's own GET-HW-INFO must be asked for the real value,
        // see MtkDaXml.getHwInfo). A wrong LBA here means the primary/backup headers are
        // parsed at the wrong byte offset -- EFI PART sits a few KB away from where this
        // code was looking -- which reads as "signature missing" even when the on-flash
        // GPT is completely healthy.
        val LBA = sectorSize.toInt()

        // --- 1) primary header (independent -- failure here does not block the backup check) ---
        val primary = if (rawPrimary.size < 3 * LBA) {
            lines.add("GPT check: primary header FAILED -- read too short (${rawPrimary.size} B)")
            null
        } else {
            parseHeader(rawPrimary, LBA, "primary", lines)
        }

        // --- 2) backup header (independent -- always attempted, even if primary failed) ---
        val backup = if (userSize <= 0) {
            lines.add("GPT check: backup header SKIPPED (user-area size not reported)")
            null
        } else {
            parseHeader(rawBackup, backupHeaderOffsetInRaw.toInt(), "backup", lines)
        }

        // --- 3) cross-check entry arrays, only when both headers parsed ---
        if (primary != null && backup != null) {
            val eOff = (backup.entriesStartLba * LBA - backupWindowStartAbs).toInt()
            val eLen = backup.entryCount * backup.entrySize
            if (backup.entryCount != primary.entryCount) {
                lines.add("GPT check: backup entry count ${backup.entryCount} != primary ${primary.entryCount} [FAILED]")
            } else if (eOff < 0 || eOff + eLen > rawBackup.size) {
                lines.add("GPT check: backup entry array outside the read window [FAILED]")
            } else {
                val bCalc = crc32(rawBackup, eOff, eLen)
                if (bCalc != backup.entriesCrc || bCalc != primary.entriesCrc) {
                    lines.add("GPT check: backup entry-array CRC does not match the primary [FAILED]")
                } else {
                    lines.add("GPT check: backup header and entries match the primary [OK]")
                }
            }
        } else if (primary == null && backup != null) {
            lines.add(
                "GPT check: primary is dead but the BACKUP is intact [OK] -- recoverable: restore " +
                    "the primary by copying the backup header+entries back to LBA 1 (recompute the " +
                    "primary-specific fields: this/alternate LBA swapped, entries at LBA 2)."
            )
        } else if (primary == null && backup == null) {
            lines.add(
                "GPT check: BOTH primary and backup are gone [FAILED] -- the table can only be rebuilt " +
                    "from a matching scatter file; confirm the real UFS logical sector size first."
            )
        }

        // --- 4) extents (uses whichever header parsed; prefers the primary) ---
        val usable = primary ?: backup
        if (userSize > 0 && usable != null) {
            val limit = if (usable.lastUsable in 1 until Long.MAX_VALUE / LBA) (usable.lastUsable + 1) * LBA else userSize
            val bad = partitions.filter { it.startByte < 0 || it.endByte > minOf(limit, userSize) }
            if (bad.isEmpty()) {
                lines.add("GPT check: all ${partitions.size} extents inside the user area [OK]")
            } else {
                lines.add(
                    "GPT check: extents outside the user area [FAILED] -- " +
                        bad.take(5).joinToString { "${it.name} (0x${java.lang.Long.toHexString(it.startByte)}+${it.sizeBytes})" }
                )
            }
        }
        return lines
    }

    /** Decodes the real partition entry array (name + extent) out of a raw GPT window that
     *  [parseHeader] has already validated (signature + header CRC checked by the caller).
     *  This is what [verify] itself never did -- it only pulled entryCount/entrySize/entriesCrc
     *  out of the header to check the CRC, then threw the bytes away. The entries are right
     *  there in the same buffer, so no extra flash read is needed.
     *
     *  [raw] the buffer containing the header at [headerOffset] (primary: the 0-offset window
     *  read by the caller; backup: the window starting at backupWindowStart).
     *  [rawWindowStartAbs] the absolute (whole-disk) byte offset that raw[0] corresponds to
     *  (0 for the primary window; backupWindowStart(...) for the backup window) -- entries
     *  are addressed by an absolute LBA in the header, so this converts it back into an
     *  index into [raw].
     *  Returns an empty list if the header at [headerOffset] doesn't parse cleanly; callers
     *  should fall back to the DA-reported list (or try the backup window) in that case. */
    fun decodeEntries(
        raw: ByteArray,
        headerOffset: Int,
        rawWindowStartAbs: Long,
        sectorSize: Long
    ): List<MtkPartition> {
        if (headerOffset < 0 || headerOffset + 92 > raw.size) return emptyList()
        if (String(raw, headerOffset, 8, Charsets.US_ASCII) != "EFI PART") return emptyList()

        val entryCount = u32(raw, headerOffset + 80)
        val entrySize = u32(raw, headerOffset + 84)
        val entriesStartLba = u64(raw, headerOffset + 72)
        if (entryCount <= 0 || entryCount > 512 || entrySize < 128) return emptyList()

        val entriesOffset = (entriesStartLba * sectorSize - rawWindowStartAbs).toInt()
        if (entriesOffset < 0) return emptyList()

        val result = mutableListOf<MtkPartition>()
        for (i in 0 until entryCount) {
            val base = entriesOffset + i * entrySize
            if (base + entrySize > raw.size) break

            // Unused entry: type GUID is all-zero (UEFI spec) -- skip, not a real partition.
            val typeGuidLow = u64(raw, base)
            val typeGuidHigh = u64(raw, base + 8)
            if (typeGuidLow == 0L && typeGuidHigh == 0L) continue

            val firstLba = u64(raw, base + 32)
            val lastLba = u64(raw, base + 40)
            if (lastLba < firstLba) continue

            val nameBytes = ByteArray(72)
            System.arraycopy(raw, base + 56, nameBytes, 0, 72)
            val name = String(nameBytes, Charsets.UTF_16LE).substringBefore('\u0000').trim()
            if (name.isEmpty()) continue

            result.add(
                MtkPartition(
                    name = name,
                    startByte = firstLba * sectorSize,
                    sizeBytes = (lastLba - firstLba + 1) * sectorSize
                )
            )
        }
        return result
    }

    /** Offset (in bytes) of the backup GPT header: the last LBA of the user area. */
    fun backupHeaderOffset(userSize: Long, sectorSize: Long = 512L): Long = userSize - sectorSize

    /** Byte offset the backup entry array starts at, relative to the 33-LBA window that
     *  ends at the backup header (window start = userSize - 33*sectorSize). */
    fun backupWindowStart(userSize: Long, sectorSize: Long = 512L): Long = userSize - 33L * sectorSize
}
