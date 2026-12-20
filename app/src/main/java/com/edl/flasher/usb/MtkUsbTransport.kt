package com.edl.flasher.usb

import android.content.Context
import android.hardware.usb.UsbConstants
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbDeviceConnection
import android.hardware.usb.UsbEndpoint
import android.hardware.usb.UsbInterface
import android.hardware.usb.UsbManager
import java.io.Closeable
import java.io.IOException
import kotlin.math.min

/** Thrown when a bulk OUT write stalls: [bytesSent] is how many bytes of THIS call's
 *  buffer the device actually consumed before it stopped reading. The XML DA upload
 *  uses that number to resync the frame dialog (see MtkDaXml.upload) -- a partial
 *  write is diagnostic gold, not a dead connection. */
class MtkUsbWriteException(val bytesSent: Int, message: String, cause: Throwable? = null) :
    IOException(message, cause)

/** USB transport for MediaTek BROM / Preloader ("MTK USB Port") devices.
 *
 *  MediaTek boot-rom exposes VID 0x0E8D PID 0x0003 (BROM) and the preloader exposes
 *  0x2000 / 0x2001 (the same PIDs mtkclient matches). Some vendors' preloader ports use
 *  derived PIDs, so every 0x0E8D device that offers a bulk IN/OUT pair is accepted --
 *  exactly like mtkclient's portconfig scan. EDL (0x9008) and Samsung Download Mode
 *  devices are excluded so this transport never grabs a port the other tabs own.
 *
 *  Wire behavior mirrors mtkclient Library/Connection/usblib.py + Port.py: raw bulk
 *  read/write with packet-size chunking, zero-length packet writes where the protocol
 *  expects them, and one clear-halt + retry recovery pass on a stalled endpoint. */
class MtkUsbTransport(
    private val context: Context,
    /** Shared permission requester: the ViewModel passes EdlUsbTransport.ensurePermission so
     *  exactly ONE permission dialog system-wide is ever in flight, whichever tab needs it. */
    private val requestSharedPermission: suspend (UsbDevice) -> Boolean = { false }
) : Closeable {

    companion object {
        const val MTK_VID = 0x0E8D
        const val BROM_PID = 0x0003
        val PRELOADER_PIDS = listOf(0x2000, 0x2001)
        val DA_PIDS = listOf(0x3000, 0x3001)
        private const val USB_CHUNK_LIMIT = 16384
    }

    private val usbManager = context.getSystemService(Context.USB_SERVICE) as UsbManager
    private var connection: UsbDeviceConnection? = null
    private var usbInterface: UsbInterface? = null
    private var epIn: UsbEndpoint? = null
    private var epOut: UsbEndpoint? = null
    private var device: UsbDevice? = null

    val isConnected: Boolean
        get() {
            val dev = device ?: return false
            if (connection == null || epIn == null || epOut == null) return false
            if (!usbManager.deviceList.containsKey(dev.deviceName)) {
                close()
                return false
            }
            return true
        }

    val pid: Int get() = device?.productId ?: 0
    val maxInPacketSize: Int get() = epIn?.maxPacketSize ?: 512

    /** Every attached MediaTek BROM / preloader / DA port (EDL and Samsung Download excluded). */
    fun findMtkDevices(): List<UsbDevice> {
        return usbManager.deviceList.values.filter { dev ->
            if (dev.vendorId != MTK_VID) return@filter false
            // Never touch the ports the other tabs own.
            if (dev.vendorId == EdlUsbTransport.QCOM_VID && dev.productId == EdlUsbTransport.EDL_PID) return@filter false
            dev.vendorId == MTK_VID
        }
    }

    /** Asks for USB permission once through the shared requester (no-op when already granted). */
    suspend fun ensurePermission(dev: UsbDevice): Boolean {
        if (usbManager.hasPermission(dev)) return true
        return requestSharedPermission(dev)
    }

    fun open(dev: UsbDevice): Boolean {
        close()
        if (!usbManager.hasPermission(dev)) return false
        for (i in 0 until dev.interfaceCount) {
            val intf = dev.getInterface(i)
            var foundIn: UsbEndpoint? = null
            var foundOut: UsbEndpoint? = null
            for (j in 0 until intf.endpointCount) {
                val ep = intf.getEndpoint(j)
                if (ep.type == UsbConstants.USB_ENDPOINT_XFER_BULK) {
                    if (ep.direction == UsbConstants.USB_DIR_IN) foundIn = ep
                    else if (ep.direction == UsbConstants.USB_DIR_OUT) foundOut = ep
                }
            }
            if (foundIn != null && foundOut != null) {
                val conn = usbManager.openDevice(dev) ?: return false
                if (!conn.claimInterface(intf, true)) {
                    conn.close()
                    return false
                }
                connection = conn
                device = dev
                usbInterface = intf
                epIn = foundIn
                epOut = foundOut
                return true
            }
        }
        return false
    }

    private fun isDeviceAttached(): Boolean {
        val dev = device ?: return false
        return usbManager.deviceList.containsKey(dev.deviceName)
    }

    private fun clearHalt(endpoint: UsbEndpoint) {
        val conn = connection ?: return
        runCatching { conn.controlTransfer(0x02, 0x01, 0x00, endpoint.address, null, 0, 1000) }
    }

    @Throws(IOException::class)
    fun write(data: ByteArray, offset: Int = 0, length: Int = data.size - offset, timeoutMs: Int = 10000) {
        val conn = connection ?: throw IOException("MTK USB connection not open")
        val out = epOut ?: throw IOException("MTK bulk OUT endpoint missing")
        // mtkclient usblib.write(): every command/payload goes on the wire as
        // wMaxPacketSize packets (512 B on HS), never as one huge bulkTransfer --
        // exactly the packetization libusb produces on the PC. Each packet gets up
        // to 3 attempts (i == 3 -> fail); a stalled endpoint gets one clear-halt
        // rescue between attempts (superset of mtkclient, needed on Android where
        // a STALL never self-clears). The absolute stream offset is kept in the
        // error so a failed transfer is locatable in the log.
        val pktsize = out.maxPacketSize
        var sent = 0
        while (sent < length) {
            val chunk = min(pktsize, length - sent)
            var n = conn.bulkTransfer(out, data, offset + sent, chunk, timeoutMs)
            var attempts = 1
            val retryTimeout = min(timeoutMs, 2000)
            while (n < 0 && attempts < 3 && isDeviceAttached()) {
                clearHalt(out)
                Thread.sleep(100)
                n = conn.bulkTransfer(out, data, offset + sent, chunk, retryTimeout)
                attempts++
            }
            if (n < 0) {
                if (!isDeviceAttached()) {
                    close()
                    throw IOException("MTK USB device disconnected")
                }
                throw MtkUsbWriteException(
                    offset + sent,
                    "MTK USB write failed at byte ${offset + sent}: the DA stopped accepting data " +
                        "(packet=$chunk, $attempts attempts)"
                )
            }
            sent += n
        }
    }

    /** Zero-length packet: mtkclient sends these between bulk-out bursts and after uploads. */
    fun writeZlp(timeoutMs: Int = 3000) {
        val conn = connection ?: throw IOException("MTK USB connection not open")
        val out = epOut ?: throw IOException("MTK bulk OUT endpoint missing")
        val r = conn.bulkTransfer(out, ByteArray(0), 0, 0, timeoutMs)
        if (r < 0 && !isDeviceAttached()) {
            close()
            throw IOException("MTK USB device disconnected")
        }
    }

    /** One bulk IN transfer: returns up to [maxLength] bytes (may be fewer than requested --
     *  USB bulk reads return one packet at a time). Throws on timeout/disconnect. */
    @Throws(IOException::class)
    fun readOnce(maxLength: Int, timeoutMs: Int = 2000): ByteArray {
        val conn = connection ?: throw IOException("MTK USB connection not open")
        val inp = epIn ?: throw IOException("MTK bulk IN endpoint missing")
        val buffer = ByteArray(min(USB_CHUNK_LIMIT, maxLength))
        var n = conn.bulkTransfer(inp, buffer, buffer.size, timeoutMs)
        if (n < 0 && isDeviceAttached()) {
            // libusb-style stall recovery: the bulk-IN endpoint can halt while the loader
            // hands the USB stack over (preloader -> DA exec). One clear-halt + retry.
            clearHalt(inp)
            n = conn.bulkTransfer(inp, buffer, buffer.size, timeoutMs)
        }
        if (n < 0) {
            if (!isDeviceAttached()) {
                close()
                throw IOException("MTK USB device disconnected")
            }
            throw IOException("MTK USB read timed out")
        }
        return if (n == buffer.size) buffer else buffer.copyOf(n)
    }

    /** Reads EXACTLY [length] bytes across as many bulk packets as needed. */
    @Throws(IOException::class)
    fun readFully(length: Int, timeoutMs: Int = 5000): ByteArray {
        val out = ByteArray(length)
        var total = 0
        while (total < length) {
            val chunk = readOnce(length - total, timeoutMs)
            System.arraycopy(chunk, 0, out, total, chunk.size)
            total += chunk.size
        }
        return out
    }

    /** Best-effort read: returns what arrived within the timeout, possibly zero bytes. */
    fun readAvailable(maxLength: Int, timeoutMs: Int = 200): ByteArray {
        return try {
            readOnce(maxLength, timeoutMs)
        } catch (_: IOException) {
            ByteArray(0)
        }
    }

    override fun close() {
        runCatching {
            usbInterface?.let { connection?.releaseInterface(it) }
            connection?.close()
        }
        connection = null
        usbInterface = null
        epIn = null
        epOut = null
        device = null
    }
}
