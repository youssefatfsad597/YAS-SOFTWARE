package com.edl.flasher.protocol

import java.io.IOException

/**
 * Parses an MTK "Android_scatter" layout file: the human-readable (YAML-flavoured, but
 * hand-rolled here rather than via a real YAML lib -- the format is a fixed, flat shape)
 * file every MTK firmware package ships, describing every partition's name, its offset
 * and size inside the flash, and which physical region (EMMC_USER / UFS_LU0.. UFS_LU3)
 * it lives in. One file covers BOTH the EMMC and UFS layouts for a platform; a given
 * device only ever uses one of the two sections.
 *
 * This is manual-recovery input only (Gate 2 / GPT recovery): when the DA's own
 * READ-PARTITION-TABLE comes back short or MtkGptVerify reports both the primary and
 * backup GPT gone, a scatter file FOR THE EXACT SAME MODEL lets the tool reconstruct the
 * partition layout the device is supposed to have -- but it is layout data only (names +
 * offsets + sizes), never the actual GPT header/entry bytes. It does not by itself make
 * writing a new GPT safe: the real on-flash logical sector size still has to be confirmed
 * before anything is written (see MtkServiceGates.MtkGptVerify's recovery notes).
 *
 * Format (abridged, one storage section looks like this):
 *   - storage_type: UFS
 *     ...
 *     - partition_index: SYS2
 *       partition_name: pgpt
 *       linear_start_addr: 0x0
 *       physical_start_addr: 0x0
 *       partition_size: 0xC000
 *       region: UFS_LU2
 *       is_reserved: false
 *       ...
 */
object MtkScatterFile {

    class ScatterException(message: String) : IOException(message)

    data class ScatterPartition(
        val name: String,
        val startByte: Long,
        val sizeBytes: Long,
        val region: String
    )

    data class ParseResult(
        val platform: String,
        val emmc: List<ScatterPartition>,
        val ufs: List<ScatterPartition>
    ) {
        val totalCount: Int get() = emmc.size + ufs.size

        /** Highest (start + size) across a region's partitions -- the user-area size the
         *  scatter file implies, for the "does this match the connected device?" check. */
        fun impliedSpan(partitions: List<ScatterPartition>): Long =
            partitions.maxOfOrNull { it.startByte + it.sizeBytes } ?: 0L
    }

    private fun parseHex(s: String): Long? {
        val t = s.trim()
        if (t.isEmpty()) return null
        return if (t.startsWith("0x", ignoreCase = true)) {
            t.substring(2).toLongOrNull(16)
        } else {
            t.toLongOrNull()
        }
    }

    @Throws(ScatterException::class)
    fun parse(text: String): ParseResult {
        var platform = ""
        var section = "" // "EMMC" | "UFS" | "" (not inside a storage_type block yet)
        val emmc = mutableListOf<ScatterPartition>()
        val ufs = mutableListOf<ScatterPartition>()

        var name = ""
        var start: Long? = null
        var size: Long? = null
        var region = ""
        var reserved = false
        var inPartition = false

        fun flush() {
            if (inPartition && name.isNotBlank() && start != null && size != null && size!! > 0 && !reserved) {
                val entry = ScatterPartition(name, start!!, size!!, region)
                when (section) {
                    "EMMC" -> emmc.add(entry)
                    "UFS" -> ufs.add(entry)
                }
            }
            inPartition = false
            name = ""
            start = null
            size = null
            region = ""
            reserved = false
        }

        for (rawLine in text.lineSequence()) {
            val line = rawLine.trimEnd('\r')
            val trimmed = line.trim()
            if (trimmed.isEmpty() || trimmed.startsWith("#")) continue

            if (trimmed.startsWith("platform:")) {
                val v = trimmed.substringAfter(":").trim()
                if (v.isNotEmpty()) platform = v
                continue
            }
            if (trimmed.startsWith("- storage_type:")) {
                flush()
                section = trimmed.substringAfter(":").trim().uppercase()
                continue
            }
            if (trimmed.startsWith("- partition_index:")) {
                flush()
                inPartition = true
                continue
            }
            if (!inPartition) continue

            val colon = trimmed.indexOf(':')
            if (colon <= 0) continue
            val key = trimmed.substring(0, colon).trim()
            val value = trimmed.substring(colon + 1).trim()
            when (key) {
                "partition_name" -> name = value
                // linear_start_addr is the one the reference tools (and this file's own
                // READ-FLASH/WRITE-FLASH, per MtkDaXml) address by -- physical_start_addr
                // is informational and normally identical on these layouts.
                "linear_start_addr" -> start = parseHex(value)
                "partition_size" -> size = parseHex(value)
                "region" -> region = value
                "is_reserved" -> reserved = value.equals("true", ignoreCase = true)
            }
        }
        flush()

        if (emmc.isEmpty() && ufs.isEmpty()) {
            throw ScatterException(
                "No partitions parsed -- not an MTK Android_scatter file, or an unrecognized variant " +
                    "(expected \"- storage_type:\" / \"- partition_index:\" blocks)."
            )
        }
        return ParseResult(platform, emmc, ufs)
    }
}
