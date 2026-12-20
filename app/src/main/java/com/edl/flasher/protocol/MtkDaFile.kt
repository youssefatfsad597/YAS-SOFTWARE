package com.edl.flasher.protocol

import java.io.IOException
import java.nio.BufferUnderflowException
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** Parses an MTK All-In-One Download Agent file ("MTK_DOWNLOAD_AGENT", DA v5/v6) and
 *  extracts the per-chip DA1/DA2 images -- the same container layout mtkclient's
 *  Library/DA/daconfig.py reads:
 *
 *    0x000: magic "MTK_DOWNLOAD_AGENT"
 *    0x020: version string (contains "MTK_DA_v6" for XML-mode agents)
 *    0x068: u32 LE count of chip entries
 *    0x06C: entries, stride 0xD8 (legacy) or 0xDC (new), first u16 of each = 0xDADA
 *
 *  Each entry: magic u16, hw_code u16, hw_sub_code u16, hw_version u16,
 *  [sw_version u16, reserved u16] (new format only), pagesize u16, reserved u16,
 *  entry_region_index u16, entry_region_count u16, then count x 20-byte regions:
 *  m_buf u32 LE, m_len u32 LE, m_start_addr u32 LE, m_start_offset u32 LE, m_sig_len u32 LE.
 *  Region[1] = DA1 (uploaded to SRAM via SEND_DA), region[2] = DA2 (BOOT-TO in DRAM). */
class MtkDaFile private constructor(
    val versionString: String,
    val v6: Boolean,
    val oldLoader: Boolean,
    val entries: List<Entry>
) {

    data class Region(
        val buf: Int,
        val len: Int,
        val startAddr: Int,
        val startOffset: Int,
        val sigLen: Int
    ) {
        /** Size of the DA image WITHOUT the trailing signature block -- what mtkclient
         *  uploads for the XML BOOT-TO stage (daconfig.da2 = da2[:-m_sig_len]). For the
         *  X135G loader: m_len=0x5FE28, sig_len=0x100 -> image 0x5FD28 bytes, exactly
         *  the "Download 2nd DA(5fd28)" size the reference tools put on the wire. */
        val imageLen: Int get() = len - sigLen
    }

    data class Entry(
        val hwCode: Int,
        val hwSubCode: Int,
        val hwVersion: Int,
        val swVersion: Int,
        val pageSize: Int,
        val regions: List<Region>
    )

    val isXmlDa: Boolean get() = v6

    class DaFileException(message: String) : IOException(message)

    /** Picks the entry for a chip: exact HW code match; among matches the first whose
     *  HW/SW version does not exceed the device's (or is zero) -- mtkclient daconfig.setup. */
    fun select(hwCode: Int, hwVer: Int = 0, swVer: Int = 0): Entry {
        val candidates = entries.filter { it.hwCode == hwCode }
        if (candidates.isEmpty()) {
            throw DaFileException(
                "No DA image for HW code 0x${hwCode.toString(16).uppercase()} in this loader file " +
                    "(contains: ${entries.joinToString { e -> "0x" + e.hwCode.toString(16).uppercase() }})"
            )
        }
        return candidates.firstOrNull { (it.hwVersion <= hwVer || hwVer == 0) && (it.swVersion <= swVer || swVer == 0) }
            ?: candidates[0]
    }

    /** Reads DA1 bytes (region[1]) from the raw loader file. */
    fun extractDa1(entry: Entry, raw: ByteArray): ByteArray {
        val r = entry.regions[1]
        val end = r.buf.toLong() + r.len.toLong()
        if (r.buf < 0 || end > raw.size) throw DaFileException("DA1 region out of file bounds")
        return raw.copyOfRange(r.buf, r.buf + r.len)
    }

    /** Reads the FULL DA2 bytes (region[2], including the trailing signature block)
     *  from the raw loader file. Kept for inspection/backup purposes only. */
    fun extractDa2(entry: Entry, raw: ByteArray): ByteArray {
        val r = entry.regions[2]
        val end = r.buf.toLong() + r.len.toLong()
        if (r.buf < 0 || end > raw.size) throw DaFileException("DA2 region out of file bounds")
        return raw.copyOfRange(r.buf, r.buf + r.len)
    }

    /** Reads the DA2 IMAGE (region[2] minus the trailing m_sig_len signature block)
     *  -- the exact payload mtkclient uploads via XML BOOT-TO:
     *      mtkclient/Library/DA/xmlflash/xml_lib.py (upload_da1):
     *          self.daconfig.da2 = da2[:-da2sig_len]
     *  The running DA1 verifies the stage-2 image against its own embedded all-in-one
     *  signature; sending the extra signature block on top makes the size mismatch
     *  the DA1's expectation and the agent halts mid-transfer (the "MTK USB write
     *  failed at offset 0" failure). Reference tools (TSM log) upload the stripped
     *  image: "Download 2nd DA(5fd28)" == m_len(0x5FE28) - sig_len(0x100) == 0x5FD28. */
    fun extractDa2Image(entry: Entry, raw: ByteArray): ByteArray {
        val r = entry.regions[2]
        val end = r.buf.toLong() + r.len.toLong()
        if (r.buf < 0 || end > raw.size) throw DaFileException("DA2 region out of file bounds")
        if (r.sigLen < 0 || r.sigLen > r.len) {
            throw DaFileException("DA2 sig_len out of range (len=0x${r.len.toString(16)}, sig=0x${r.sigLen.toString(16)})")
        }
        return raw.copyOfRange(r.buf, r.buf + r.imageLen)
    }

    companion object {
        private const val HEADER_SIZE = 0x68
        // Fixed entry layout inside each stride: 18 header fields on legacy loaders
        // (22 on the new format) followed by N x 20-byte region descriptors.
        private const val REGION_BYTES = 20
        private const val ENTRY_HEADER_BYTES = 22

        fun parse(raw: ByteArray): MtkDaFile {
            if (raw.size < HEADER_SIZE + 4) throw DaFileException("DA file too small")
            val magicOk = String(raw, 0, 18, Charsets.US_ASCII) == "MTK_DOWNLOAD_AGENT"
            if (!magicOk) throw DaFileException("Not an MTK_DOWNLOAD_AGENT file")
            val version = raw.copyOfRange(0x20, 0x60).toString(Charsets.US_ASCII)
                .substringBefore('\u0000')
            val v6 = version.contains("MTK_DA_v6")

            val count = readU32Le(raw, HEADER_SIZE)
            if (count !in 1..64) throw DaFileException("DA chip count invalid: $count")

            // Old loaders use a 0xD8 stride and every entry starts with 0xDADA.
            val probeAt = HEADER_SIZE + 4 + 0xD8
            val oldLoader = probeAt + 2 <= raw.size &&
                raw[probeAt] == 0xDA.toByte() && raw[probeAt + 1] == 0xDA.toByte()
            val stride = if (oldLoader) 0xD8 else 0xDC

            val entries = ArrayList<Entry>(count)
            for (i in 0 until count) {
                val base = HEADER_SIZE + 4 + i * stride
                if (base + stride > raw.size) break
                try {
                    val buf = ByteBuffer.wrap(raw, base, stride).order(ByteOrder.LITTLE_ENDIAN)
                    val magic = buf.short.toInt() and 0xFFFF
                    if (magic != 0xDADA) continue
                    val hwCode = buf.short.toInt() and 0xFFFF
                    val hwSubCode = buf.short.toInt() and 0xFFFF
                    val hwVersion = buf.short.toInt() and 0xFFFF
                    var swVersion = 0
                    if (!oldLoader) {
                        swVersion = buf.short.toInt() and 0xFFFF
                        buf.short // reserved
                    }
                    val pageSize = buf.short.toInt() and 0xFFFF
                    buf.short // reserved2
                    buf.short // entry_region_index
                    val regionCount = buf.short.toInt() and 0xFFFF
                    if (regionCount !in 1..16) continue
                    // A corrupt region count inside one entry must not escape as a raw
                    // BufferUnderflowException (an app crash) -- the fixed stride can only
                    // hold a bounded number of 20-byte regions after the 18/22-byte header.
                    if (ENTRY_HEADER_BYTES + regionCount * REGION_BYTES > stride) continue
                    val regions = ArrayList<Region>(regionCount)
                    repeat(regionCount) {
                        regions.add(
                            Region(
                                buf = buf.int,
                                len = buf.int,
                                startAddr = buf.int,
                                startOffset = buf.int,
                                sigLen = buf.int
                            )
                        )
                    }
                    entries.add(Entry(hwCode, hwSubCode, hwVersion, swVersion, pageSize, regions))
                } catch (_: BufferUnderflowException) {
                    // Truncated entry inside its stride: skip it, keep parsing the rest.
                    continue
                }
            }
            if (entries.isEmpty()) throw DaFileException("No valid DA chip entries found")
            return MtkDaFile(version, v6, oldLoader, entries)
        }

        private fun readU32Le(raw: ByteArray, off: Int): Int =
            (raw[off].toInt() and 0xFF) or
                ((raw[off + 1].toInt() and 0xFF) shl 8) or
                ((raw[off + 2].toInt() and 0xFF) shl 16) or
                ((raw[off + 3].toInt() and 0xFF) shl 24)
    }
}
