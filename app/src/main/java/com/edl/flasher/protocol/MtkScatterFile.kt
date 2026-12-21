package com.edl.flasher.protocol

import java.io.IOException
import java.io.StringReader
import javax.xml.parsers.DocumentBuilderFactory
import org.w3c.dom.Element
import org.xml.sax.InputSource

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

    /** Entry point: MTK ships scatter data in two unrelated serialisations that carry the
     *  exact same fields (platform / storage_type / partition_index / partition_name /
     *  linear_start_addr / partition_size / region / is_reserved) --
     *   1) the flat "- storage_type:" / "- partition_index:" text form handled below, and
     *   2) a tag-based XML form (<root><storage_type name="UFS"><partition_index name="...">
     *      <partition_name>...</partition_name>...). Sniff the first non-blank character to
     *      pick the right reader; both converge on the same [ParseResult]. */
    @Throws(ScatterException::class)
    fun parse(text: String): ParseResult {
        val sniff = text.trimStart()
        return if (sniff.startsWith("<?xml", ignoreCase = true) || sniff.startsWith("<root", ignoreCase = true)) {
            parseXml(text)
        } else {
            parseFlat(text)
        }
    }

    @Throws(ScatterException::class)
    private fun parseXml(text: String): ParseResult {
        val doc = try {
            val factory = DocumentBuilderFactory.newInstance()
            factory.isNamespaceAware = false
            // Best-effort XXE hardening: Android's bundled DocumentBuilderFactory (unlike
            // desktop Xerces) does not recognise every Apache feature name and throws
            // ParserConfigurationException on an unsupported one -- which must NOT abort
            // parsing a perfectly valid local MTK scatter file. Each feature is therefore
            // set independently and silently skipped if this platform rejects it.
            listOf(
                "http://apache.org/xml/features/nonvalidating/load-external-dtd" to false,
                "http://xml.org/sax/features/external-general-entities" to false,
                "http://xml.org/sax/features/external-parameter-entities" to false
            ).forEach { (feature, value) ->
                try {
                    factory.setFeature(feature, value)
                } catch (_: Exception) {
                    // Unsupported on this platform -- ignore and keep going.
                }
            }
            factory.newDocumentBuilder().parse(InputSource(StringReader(text)))
        } catch (e: Exception) {
            throw ScatterException("Scatter XML could not be parsed: ${e.message}")
        }

        val platform = doc.getElementsByTagName("platform").item(0)?.textContent?.trim().orEmpty()
        val emmc = mutableListOf<ScatterPartition>()
        val ufs = mutableListOf<ScatterPartition>()

        val storageNodes = doc.getElementsByTagName("storage_type")
        for (i in 0 until storageNodes.length) {
            val storageEl = storageNodes.item(i) as? Element ?: continue
            val section = (storageEl.getAttribute("name") ?: "").trim().uppercase()
            if (section != "EMMC" && section != "UFS") continue

            val children = storageEl.childNodes
            for (j in 0 until children.length) {
                val node = children.item(j)
                if (node !is Element || node.tagName != "partition_index") continue

                val name = node.getElementsByTagName("partition_name").item(0)?.textContent?.trim().orEmpty()
                val start = parseHex(node.getElementsByTagName("linear_start_addr").item(0)?.textContent.orEmpty())
                val size = parseHex(node.getElementsByTagName("partition_size").item(0)?.textContent.orEmpty())
                val region = node.getElementsByTagName("region").item(0)?.textContent?.trim().orEmpty()
                val reserved = node.getElementsByTagName("is_reserved").item(0)?.textContent
                    ?.trim()?.equals("true", ignoreCase = true) == true

                if (name.isNotBlank() && start != null && size != null && size > 0 && !reserved) {
                    val entry = ScatterPartition(name, start, size, region)
                    if (section == "EMMC") emmc.add(entry) else ufs.add(entry)
                }
            }
        }

        if (emmc.isEmpty() && ufs.isEmpty()) {
            throw ScatterException(
                "No partitions parsed from the scatter XML -- expected <storage_type name=\"EMMC|UFS\"> " +
                    "blocks each containing <partition_index> entries with partition_name/linear_start_addr/partition_size."
            )
        }
        return ParseResult(platform, emmc, ufs)
    }

    @Throws(ScatterException::class)
    private fun parseFlat(text: String): ParseResult {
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
