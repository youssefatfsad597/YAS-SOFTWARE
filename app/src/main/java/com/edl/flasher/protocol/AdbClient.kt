package com.edl.flasher.protocol

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbManager
import android.os.Build
import com.edl.flasher.usb.AdbUsbTransport
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlin.coroutines.coroutineContext
import kotlin.coroutines.resume

/**
 * Thin client over the standard ADB protocol: CONNECT/AUTH handshake, opening
 * a "shell:<cmd>" stream and reading its output, and sending "reboot:<target>".
 * Authorization is exactly what a PC's adb would require -- the very first
 * connection from this app's key still needs the user to tap "Allow" on the
 * target device's own USB-debugging prompt.
 */
class AdbClient(private val context: Context, private val log: (String) -> Unit) {

    companion object {
        private const val ACTION_ADB_USB_PERMISSION = "com.yas.flashedl.ADB_USB_PERMISSION"
    }

    private val transport = AdbUsbTransport(context)
    private var localIdCounter = 1

    var banner: String = ""
        private set

    /** When true, the per-attempt "No USB-debugging capable device found" line is suppressed
     *  -- retry loops (Remove Knox waits up to a minute) would otherwise print it every 2
     *  seconds. Every other message (the "tap Allow" guidance included) always goes through. */
    var quietDiscovery: Boolean = false

    /**
     * [authWaitSeconds]: how long to keep waiting for the user to tap "Allow USB debugging"
     * on the target's screen once our public key has been delivered (that delivery is what
     * makes the prompt appear). The old code gave the user a single 10-second read window and
     * returned -- the prompt was on the tablet, the tool had already quit, and a second
     * attempt (e.g. Read Info) was needed before the connection worked. Now the window is
     * long, the key is re-sent periodically (re-triggers the prompt if it was missed or
     * dismissed) and the transport is closed on every failure path so the next attempt
     * starts from a clean USB session.
     *
     * [allowPermissionPrompt]: false for any silent/automatic read (device just plugged in,
     * no button pressed yet) -- info reading on connect must come from the AT/MTP port only,
     * so this never pops the Android "allow this app to access the USB device" dialog nor the
     * on-device "Allow USB debugging?" prompt. If the device was already authorized by an
     * earlier explicit ADB action, the (silent, instant) permission check still passes and the
     * read proceeds; otherwise this returns false immediately with no dialog and no wait, so a
     * bare cable plug-in never shows a popup, blocks the UI or risks a USB re-enumeration
     * glitch. Pass true (the default) only from an action the user explicitly triggered that
     * needs ADB (Read ADB Info, Run ADB Shell, Remove Knox, reboot-to-X, ...); only then is
     * popping the permission dialog appropriate.
     */
    suspend fun connect(authWaitSeconds: Int = 60, allowPermissionPrompt: Boolean = true): Boolean {
        val dev = transport.findAdbCapableDevices().firstOrNull()
        if (dev == null) {
            if (!quietDiscovery) {
                log("No USB-debugging capable device found. Enable Developer Options -> USB debugging on the target and keep it plugged in.")
            }
            return false
        }
        if (!transport.hasPermission(dev)) {
            if (!allowPermissionPrompt) {
                // Silent path: never show the USB permission dialog on a bare connect. The
                // caller falls back to AT-only info (or just waits for an explicit action).
                return false
            }
            if (!requestPermission(dev)) {
                log("USB permission denied for the ADB-capable device.")
                return false
            }
        }
        if (!transport.open(dev)) {
            log("Failed to open the ADB USB interface.")
            return false
        }

        val keyPair = AdbCrypto.loadOrGenerateKeyPair(context)
        sendMessage(
            AdbMessage(
                AdbProtocolConst.A_CNXN,
                AdbProtocolConst.A_VERSION,
                AdbProtocolConst.MAX_PAYLOAD,
                "host::yas-flash-edl\u0000".toByteArray()
            )
        )

        var authAttempts = 0
        // True once the RSA public key has been delivered -- from that moment the tablet
        // shows (or is about to show) its "Allow USB debugging?" dialog and adbd stays
        // silent until the user answers, so reads must poll instead of failing the call.
        var pubkeySent = false
        var connected = false
        val authDeadline = System.currentTimeMillis() + authWaitSeconds * 1000L
        var lastNudgeAt = 0L
        try {
            while (true) {
                // Cooperative cancellation: after the console Stop button closes the
                // transport, bulk reads fail instantly and this loop would otherwise spin
                // until the deadline -- ensureActive() ends it the moment the task is cancelled.
                coroutineContext.ensureActive()
                val msg = readMessage(
                    timeoutMs = if (pubkeySent) 3000 else 10000,
                    logErrors = !pubkeySent
                )
                if (msg == null) {
                    if (!pubkeySent) return false
                    if (System.currentTimeMillis() >= authDeadline) break
                    val now = System.currentTimeMillis()
                    if (now - lastNudgeAt >= 5000) {
                        lastNudgeAt = now
                        log("Waiting for you to tap 'Allow' for USB debugging on the tablet screen...")
                        // Re-send the public key: this re-triggers the prompt if it was
                        // missed, behind another window, or dismissed by accident.
                        val pubKey = (AdbCrypto.publicKeyToAdbFormat(keyPair) + "\u0000").toByteArray()
                        runCatching {
                            sendMessage(AdbMessage(AdbProtocolConst.A_AUTH, AdbProtocolConst.AUTH_RSAPUBLICKEY, 0, pubKey))
                        }
                    }
                    continue
                }
                when (msg.command) {
                    AdbProtocolConst.A_CNXN -> {
                        banner = String(msg.payload).trimEnd('\u0000')
                        log("ADB connected: $banner")
                        connected = true
                        return true
                    }
                    AdbProtocolConst.A_AUTH -> {
                        if (msg.arg0 != AdbProtocolConst.AUTH_TOKEN) continue
                        authAttempts++
                        if (authAttempts == 1) {
                            val signature = AdbCrypto.sign(keyPair, msg.payload)
                            sendMessage(AdbMessage(AdbProtocolConst.A_AUTH, AdbProtocolConst.AUTH_SIGNATURE, 0, signature))
                        } else {
                            log("Check the target device's screen and tap 'Allow' for USB debugging.")
                            val pubKey = (AdbCrypto.publicKeyToAdbFormat(keyPair) + "\u0000").toByteArray()
                            sendMessage(AdbMessage(AdbProtocolConst.A_AUTH, AdbProtocolConst.AUTH_RSAPUBLICKEY, 0, pubKey))
                            pubkeySent = true
                            lastNudgeAt = System.currentTimeMillis()
                        }
                    }
                    else -> { /* ignore stray packets before the handshake completes */ }
                }
            }
            log("ADB authorization timed out: no 'Allow' within $authWaitSeconds seconds. Open Developer options -> USB debugging on the tablet and try again.")
            return false
        } finally {
            // Success keeps the session open for the shell()/reboot() calls that follow;
            // every failure path releases the USB interface so the next attempt is clean.
            if (!connected) transport.close()
        }
    }

    suspend fun shell(command: String, timeoutMs: Long = 15000): String {
        val localId = localIdCounter++
        sendMessage(AdbMessage(AdbProtocolConst.A_OPEN, localId, 0, "shell:$command\u0000".toByteArray()))

        val output = StringBuilder()
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            coroutineContext.ensureActive()
            val msg = readMessage() ?: break
            when (msg.command) {
                AdbProtocolConst.A_WRTE -> {
                    if (msg.arg1 == localId) {
                        output.append(String(msg.payload))
                        sendMessage(AdbMessage(AdbProtocolConst.A_OKAY, localId, msg.arg0))
                    }
                }
                AdbProtocolConst.A_CLSE -> {
                    if (msg.arg1 == localId) {
                        sendMessage(AdbMessage(AdbProtocolConst.A_CLSE, localId, msg.arg0))
                        return output.toString()
                    }
                }
                else -> { /* OKAY for the OPEN itself, etc. -- nothing to do */ }
            }
        }
        return output.toString()
    }

    /** target: "" (normal), "recovery", "download" (Samsung Odin/Download mode),
     *  "edl" (Qualcomm chips that expose it), "bootloader". */
    suspend fun reboot(target: String) {
        val localId = localIdCounter++
        sendMessage(AdbMessage(AdbProtocolConst.A_OPEN, localId, 0, "reboot:$target\u0000".toByteArray()))
        runCatching {
            val deadline = System.currentTimeMillis() + 3000
            while (System.currentTimeMillis() < deadline) {
                val msg = readMessage() ?: break
                if (msg.command == AdbProtocolConst.A_CLSE) break
            }
        }
    }

    fun close() {
        transport.close()
    }

    private suspend fun requestPermission(dev: UsbDevice): Boolean = suspendCancellableCoroutine { cont ->
        val usbManager = context.getSystemService(Context.USB_SERVICE) as UsbManager
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(ctx: Context, intent: Intent) {
                if (intent.action == ACTION_ADB_USB_PERMISSION) {
                    context.unregisterReceiver(this)
                    if (cont.isActive) {
                        cont.resume(intent.getBooleanExtra(UsbManager.EXTRA_PERMISSION_GRANTED, false))
                    }
                }
            }
        }
        val filter = IntentFilter(ACTION_ADB_USB_PERMISSION)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            context.registerReceiver(receiver, filter, Context.RECEIVER_NOT_EXPORTED)
        } else {
            context.registerReceiver(receiver, filter)
        }
        val flags = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            PendingIntent.FLAG_MUTABLE or PendingIntent.FLAG_ALLOW_UNSAFE_IMPLICIT_INTENT
        } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            PendingIntent.FLAG_MUTABLE
        } else {
            0
        }
        val pendingIntent = PendingIntent.getBroadcast(context, 0, Intent(ACTION_ADB_USB_PERMISSION), flags)
        usbManager.requestPermission(dev, pendingIntent)
        cont.invokeOnCancellation { runCatching { context.unregisterReceiver(receiver) } }
    }

    private fun sendMessage(msg: AdbMessage) {
        transport.write(msg.encodeHeader())
        if (msg.payload.isNotEmpty()) transport.write(msg.payload)
    }

    /** [logErrors] = false keeps poll-timeouts (waiting for the user to tap "Allow") silent. */
    private fun readMessage(timeoutMs: Int = 10000, logErrors: Boolean = true): AdbMessage? {
        return try {
            val header = transport.readExact(24, timeoutMs)
            val fields = AdbMessage.decodeHeader(header)
            val dataLen = fields[3]
            val payload = if (dataLen > 0) transport.readExact(dataLen, timeoutMs) else ByteArray(0)
            AdbMessage(fields[0], fields[1], fields[2], payload)
        } catch (e: Exception) {
            if (logErrors) log("ADB read error: ${e.message}")
            null
        }
    }
}
