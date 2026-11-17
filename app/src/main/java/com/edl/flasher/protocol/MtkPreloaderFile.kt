package com.edl.flasher.protocol

import java.nio.ByteBuffer
import java.nio.ByteOrder

/** Parses a user-supplied MTK preloader file, mtkclient-style (Mtk.preloader parse_preloader,
 *  Library/mtk_class.py -- GPLv3-credited):
 *
 *  - A "container" preloader starts with the little-endian magic 0x014D4D4D ("MMM\\x01").
 *    Its real load address is the sum of the two u32 fields at 0x1C (base) and 0x30
 *    (jump offset), and the code body starts at offset [jump offset].
 *  - Anything else is treated as raw shellcode and uploaded to the generic BROM DA payload
 *    address (0x201000, mtkclient's chipconfig value for modern Helio chips).
 *
 *  Booting the device's own (or a patched) preloader this way -- SEND_DA + JUMP_DA, then
 *  re-connecting to the running preloader -- is the classic SLA/DAA bypass path: the
 *  preloader already authenticated during normal boot, and a preloader with secure-DA
 *  verification disabled accepts the DA without any BROM SLA key (XDA "[MOD][DEV] MediaTek
 *  - Auth Bypass (SLA/DAA)"). */
class MtkPreloaderFile private constructor(
    val loadAddr: Int,
    val payload: ByteArray,
    val isContainer: Boolean
) {
    /** Human-readable one-liner for the console log. */
    fun describe(): String = buildString {
        append("Preloader: ${payload.size} bytes, load 0x${java.lang.Integer.toHexString(loadAddr).uppercase()}")
        append(if (isContainer) " (container header OK, mtkclient-compatible)" else " (raw shellcode fallback)")
    }

    companion object {
        /** mtkclient parse_preloader container magic, read little-endian at offset 0. */
        const val MAGIC = 0x014D4D4D
        /** Fallback load address for magic-less preloader/shellcode files
         *  (mtkclient chipconfig da_payload_addr used for modern MTK chips). */
        const val RAW_SHELLCODE_ADDR = 0x201000

        /** @throws IllegalArgumentException when the file is too small or its container
         *  fields point outside the file, so the caller can show a clean message. */
        fun parse(raw: ByteArray): MtkPreloaderFile {
            if (raw.size < 0x34) throw IllegalArgumentException(
                "Preloader file too small (${raw.size} bytes) -- not a valid MTK preloader."
            )
            val magic = ByteBuffer.wrap(raw, 0, 4).order(ByteOrder.LITTLE_ENDIAN).int
            if (magic != MAGIC) {
                // mtkclient: "Preloader detected as shellcode, might fail to run."
                return MtkPreloaderFile(RAW_SHELLCODE_ADDR, raw.copyOf(), isContainer = false)
            }
            val base = leU32(raw, 0x1C)
            val jumpOffset = leU32(raw, 0x30)
            if (jumpOffset <= 0 || jumpOffset >= raw.size) throw IllegalArgumentException(
                "Preloader container header is invalid (jump offset 0x${jumpOffset.toString(16)} outside the file)."
            )
            val loadAddr = base + jumpOffset
            if (loadAddr <= 0) throw IllegalArgumentException(
                "Preloader container header is invalid (load address 0x${loadAddr.toString(16)})."
            )
            return MtkPreloaderFile(loadAddr, raw.copyOfRange(jumpOffset, raw.size), isContainer = true)
        }

        private fun leU32(raw: ByteArray, off: Int): Int =
            (raw[off].toInt() and 0xFF) or
                ((raw[off + 1].toInt() and 0xFF) shl 8) or
                ((raw[off + 2].toInt() and 0xFF) shl 16) or
                ((raw[off + 3].toInt() and 0xFF) shl 24)
    }
}
