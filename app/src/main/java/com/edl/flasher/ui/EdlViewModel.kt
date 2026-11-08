package com.edl.flasher.ui

import android.app.Application
import android.hardware.usb.UsbDevice
import android.net.Uri
import androidx.documentfile.provider.DocumentFile
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.edl.flasher.protocol.*
import com.edl.flasher.auth.LicenseService
import com.edl.flasher.auth.SensitiveOperationGate
import android.content.Context
import android.hardware.usb.UsbManager
import com.edl.flasher.usb.MtpDeviceInfoReader
import com.edl.flasher.usb.UsbAccessoryPopup
import com.edl.flasher.usb.AtCommandTransport
import com.edl.flasher.usb.EdlUsbTransport
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.io.IOException
import java.io.InputStream
import java.text.SimpleDateFormat
import java.util.*

/** Read GPT tab: which Firehose loader to upload.
 *  X216B / T505N = bundled in the APK (no file picker needed); MANUAL = user-picked file. */
enum class GptLoaderChoice { X216B, T505N, MANUAL }

/** A value the running task needs from the user mid-operation (e.g. the new serial/CSC to
 *  write, once the device's current info has already been read in the background). The UI
 *  shows this as a dialog whenever it is non-null, independent of [EdlUiState.isBusy] --
 *  the task is suspended on it and will not resume until [EdlViewModel.submitPromptInput]
 *  or [EdlViewModel.cancelPrompt] is called. */
data class PromptRequest(
    val id: String,
    val title: String,
    val message: String,
    val placeholder: String
)

data class EdlUiState(
    val usbConnected: Boolean = false,
    val deviceDescription: String = "No 9008 Device Detected",
    val usbSummary: String = "No USB device connected",
    val usbAny: Boolean = false,
    val deviceInfo: SaharaDeviceInfo? = null,
    val firehoseReady: Boolean = false,
    val selectedStorage: StorageType = StorageType.UFS,
    val useEmbeddedFirmware: Boolean = true,
    val embeddedFirmwareReady: Boolean = false,
    val embeddedFirmwareStatus: String = "Checking embedded assets...",
    // T505N tab: "Format + FRP" / "Erase FRP" -- built-in Firehose loader + partition
    // images, same shape as embeddedFirmwareReady/embeddedFirmwareStatus for X216B.
    val t505nFirmwareReady: Boolean = false,
    val t505nFirmwareStatus: String = "Checking embedded assets...",
    val t509FirmwareReady: Boolean = false,
    val t509FirmwareStatus: String = "Checking embedded assets...",
    val t509BromConnected: Boolean = false,
    val loaderUri: Uri? = null,
    // Read GPT tab: which built-in loader (or manual file) to upload.
    val gptLoaderChoice: GptLoaderChoice = GptLoaderChoice.X216B,
    val loaderName: String = "X216B.elf (built-in)",
    val frpFileUri: Uri? = null,
    val frpFileName: String = "FRP Image: Not Selected",
    val secEfsFileUri: Uri? = null,
    val secEfsFileName: String = "SEC_EFS Image: Not Selected",
    val persistentFileUri: Uri? = null,
    val persistentFileName: String = "PERSISTENT Image: Not Selected",
    val rawProgramUri: Uri? = null,
    val rawProgramName: String = "Select rawprogram*.xml",
    val patchXmlUri: Uri? = null,
    val patchXmlName: String = "Select patch*.xml (Optional)",
    val firmwareDirUri: Uri? = null,
    val firmwareDirName: String = "Select Firmware Folder",
    val partitions: List<PartitionEntry> = emptyList(),
    val selectedPartKeys: Set<String> = emptySet(),
    val selectedLunFilter: Int = -1,
    val usbKind: String = "",
    val odinConnected: Boolean = false,
    val odinSessionReady: Boolean = false,
    val odinDeviceDescription: String = "No Download-Mode Device Detected",
    // MODEL / DID / RAND / TMU_TEMP etc. read back from the Download-Mode bootloader via
    // "Read Device Info". Empty until that button is tapped, or if the bootloader didn't reply.
    val odinDeviceInfoText: String = "",
    val blTarUri: Uri? = null,
    val blTarName: String = "BL (Bootloader) .tar/.md5: Not Selected",
    val apTarUri: Uri? = null,
    val apTarName: String = "AP (System/Kernel) .tar/.md5: Not Selected",
    val cpTarUri: Uri? = null,
    val cpTarName: String = "CP (Modem) .tar/.md5: Not Selected",
    val cscTarUri: Uri? = null,
    val cscTarName: String = "CSC .tar/.md5: Not Selected",
    val userdataTarUri: Uri? = null,
    val userdataTarName: String = "userdata.img / .tar: Not Selected",
    // Components found inside each loaded package (slot -> entries) and the ones the user
    // un-ticked ("SLOT|label"). Everything is ticked by default.
    val odinEntries: Map<String, List<OdinTarFlasher.PackageEntry>> = emptyMap(),
    val odinDeselected: Set<String> = emptySet(),
    // Checksum pass real Odin always runs on a .tar.md5 before flashing it (slot -> result).
    // Absent while the check is still running; present once it finishes.
    val odinMd5: Map<String, OdinTarFlasher.Md5CheckResult> = emptyMap(),
    // Slots whose package is still being scanned (header listing + MD5) in the background.
    val odinScanning: Set<String> = emptySet(),
    val odinAutoReboot: Boolean = true,
    // Non-null while a running task is waiting on a value only the user can supply
    // (e.g. Change Serial's new SN, asked for mid-task after the current one was read).
    val pendingPrompt: PromptRequest? = null,
    // Some T505N userdata packages contain extra system images.  Keep the
    // safe default enabled so only userdata is sent from that package.
    val skipSystemFilesInUserdataTar: Boolean = true,
    // Quick format: allow a small (e.g. 64 MB) userdata.img to be written as-is.
    val allowSmallUserdata: Boolean = true,
    val adbConnected: Boolean = false,
    val mtpInfoText: String = "",
    // Storage capacity read over MTP ("Storage Total: ..." lines). Empty until read.
    val mtpStorageText: String = "",
    val adbInfoText: String = "",
    val infoImei: String = "",
    val infoSerial: String = "",
    val adbShellOutput: String = "",
    val isBusy: Boolean = false,
    val currentTask: String = "Ready",
    val progress: Float = 0f,
    val transferSpeedMbps: Double = 0.0,
    val logs: List<String> = listOf("YAS SOFTWARE v4.0")
)

/**
 * Wraps a stream so every read throws once [isStale] turns true. A plain blocking
 * `InputStream.read()` loop (tar header scan, full-file MD5 digest) has no coroutine
 * suspension point, so `Job.cancel()` alone does NOT stop it -- the read keeps running to
 * completion regardless. This is what actually stops it: if the user re-picks a file for the
 * same slot while a previous multi-GB scan of the old file is still in flight, the next chunk
 * read of the stale scan throws immediately instead of continuing to hammer storage I/O in the
 * background alongside the new one. Without this, repeatedly picking/re-picking large Odin
 * packages stacks up concurrent full-file reads that can starve the app badly enough for it to
 * be killed -- which is what looked like the app randomly exiting.
 */
private class CancellableInputStream(
    private val delegate: InputStream,
    private val isStale: () -> Boolean
) : InputStream() {
    private fun checkStale() {
        if (isStale()) throw IOException("Scan superseded by a newer file pick for this slot.")
    }
    override fun read(): Int { checkStale(); return delegate.read() }
    override fun read(b: ByteArray): Int { checkStale(); return delegate.read(b) }
    override fun read(b: ByteArray, off: Int, len: Int): Int { checkStale(); return delegate.read(b, off, len) }
    override fun close() = delegate.close()
}

class EdlViewModel(application: Application) : AndroidViewModel(application) {

    // Slugs registered in Supabase's yas_firmware_files catalog (see
    // supabase/03_firmware_storage.sql and the "Upload Firmware File to Server" GitHub
    // Action / tools/upload_firmware.py). Must match the --slug value used at upload
    // time EXACTLY, including the device-folder prefix.
    private val X216B_LOADER_SLUG = "x216b/X216B.elf"
    private val X216B_FRP_SLUG = "x216b/frp.bin"
    private val X216B_PERSISTENT_SLUG = "x216b/persistent.bin"
    private val X216B_MISC_SLUG = "x216b/misc.bin"
    private val X216B_SEC_EFS_SLUG = "x216b/sec_efs.bin"
    private val T505N_LOADER_SLUG = "t505n/T505N.elf"
    private val T505N_FRP_SLUG = "t505n/frp.bin"
    private val T505N_PERSISTENT_SLUG = "t505n/persistent.bin"
    private val T505N_MISC_SLUG = "t505n/misc.bin"
    // Matches github.com/SM-T509/Unisoc_T618_Source's own file names exactly
    // (loaders/T509/fdl1-dl.bin, loaders/T509/fdl2.bin) -- NOT the old "fdl1-sign.bin" /
    // "fdl2-sign.bin" names this app used before. Rename on the server to match if you
    // already uploaded under the old slugs, or re-run tools/upload_firmware.py with these.
    private val T509_FDL1_SLUG = "t509/fdl1-dl.bin"
    private val T509_FDL2_SLUG = "t509/fdl2.bin"
    // Added to match github.com/SM-T509/Unisoc_T618_Source's actual T509 flow: "Exit BROM"
    // there writes splloader.bin (not just a bare reset) and "FRP + MDM" writes these four
    // partition images -- it does NOT erase userdata. None of these four files exist in this
    // repo yet; see the T509 section of the chat reply for where to source them.
    private val T509_SPLLOADER_SLUG = "t509/splloader.bin"
    private val T509_MISC_SLUG = "t509/misc.bin"
    private val T509_PERSISTENT_SLUG = "t509/persistent.bin"
    private val T509_SEC_EFS_SLUG = "t509/sec_efs.bin"
    // Per docs/T509_ENGINE.md (github.com/SM-T509/Unisoc_T618_Source, confirmed from a real
    // captured trace): FDL1 / boot SPL and the 128-byte recovery stub share the SAME startup
    // chain (upload FDL1 -> upload stub, no END_DATA -> one EXEC_DATA runs the stub, which
    // bypasses BROM's signature check and jumps into FDL1). T509_Fix.bin is the alternate
    // image for the SAME fdl1-dl.bin / 0x5500
    // slot, used only to repair a desynced handshake (see t509FixHandshake()).
    private val T509_SIG_BYPASS_SLUG = "t509/custom_exec_no_verify_3ee8.bin"
    private val T509_SIG_BYPASS_ADDR = 0x3EE8
    private val T509_FIX_SLUG = "t509/T509_Fix.bin"

    private val context get() = getApplication<Application>().applicationContext
    private val transport = EdlUsbTransport(context)
    private val sahara = SaharaProtocol(transport, ::appendLog)
    private val firehose = FirehoseProtocol(transport, ::appendLog)
    private val odin = OdinProtocol(transport, ::appendLog)
    private val sprdFdl = SprdFdlProtocol(transport, ::appendLog)
    @Volatile private var quietInfoRead = false
    private val adbClient = AdbClient(context) { msg -> if (!quietInfoRead) appendLog(msg) }
    private val licenseService by lazy { LicenseService(context) }

    /** Asks the server to authorize ONE sensitive operation right before it runs (see
     *  SensitiveOperationGate / SETUP.md). Every function that flashes, erases, or
     *  otherwise touches the device's protected state must call this FIRST, inside its
     *  runTask{} block, so a denial throws and is logged exactly like any other
     *  precondition failure already in this file -- it never silently continues.
     *  Returns the server-derived key for operations that decrypt bundled firmware;
     *  callers that don't need a key (Odin/manual-file flows) can ignore the result. */
    private suspend fun requireOperationAuthorized(operation: String): ByteArray {
        return when (val outcome = SensitiveOperationGate.authorize(context, licenseService, operation)) {
            is SensitiveOperationGate.Outcome.Key -> outcome.key
            is SensitiveOperationGate.Outcome.Denied ->
                throw IllegalStateException("رفض الخادم العملية (${operation}): ${outcome.reason}")
        }
    }

    private val _uiState = MutableStateFlow(EdlUiState())
    val uiState: StateFlow<EdlUiState> = _uiState.asStateFlow()

    private val timeFormat = SimpleDateFormat("HH:mm:ss", Locale.US)

    private val scanMutex = kotlinx.coroutines.sync.Mutex()
    private val knownUsb = mutableSetOf<String>()

    init {
        checkEmbeddedFirmware()
        checkT505NFirmware()
        checkT509Firmware()
        transport.registerDetachListener(
            onDetached = { onUsbDetached(); scanUsb() },
            onAttached = { scanUsb() },
            // "Other" fires for any device detach that isn't the one EdlUsbTransport itself has
            // open (e.g. the phone was only ever connected over ADB/MTP -- a plain ADB session
            // never calls into EdlUsbTransport's openDevice, so its tracked `device` stays null
            // and a real cable unplug is reported here instead of via onDetached). Without this,
            // adbConnected/t509BromConnected never got cleared and the header badge kept showing
            // a stale purple "ADB" after the cable was physically removed. If no USB device of
            // any kind is left on the bus, this WAS the last one -- treat it as a full detach.
            onOtherDetached = {
                val usbManager = context.getSystemService(Context.USB_SERVICE) as UsbManager
                if (usbManager.deviceList.isEmpty()) {
                    onUsbDetached()
                }
                scanUsb()
            }
        )
        // Watcher: picks up every USB attach / re-enumeration (e.g. after rebooting into EDL)
        // so the cable never has to be re-plugged.
        viewModelScope.launch(Dispatchers.IO) {
            while (true) {
                try {
                    scanUsbNow()
                } catch (e: kotlinx.coroutines.CancellationException) {
                    throw e
                } catch (e: Exception) {
                    // keep watching
                }
                delay(500)
            }
        }
    }

    /** Called on app start/resume. */
    fun autoConnect() {
        scanUsb()
    }

    fun scanUsb() {
        viewModelScope.launch(Dispatchers.IO) { scanUsbNow() }
    }

    private fun onUsbDetached() {
        sahara.resetSession()
        // Forget every previously-seen device so the next scan treats any
        // currently attached device (including the one that was just
        // unplugged, if it immediately re-enumerates) as a brand-new
        // connection and asks for USB permission again.
        viewModelScope.launch(Dispatchers.IO) {
            scanMutex.lock()
            try {
                knownUsb.clear()
            } finally {
                scanMutex.unlock()
            }
        }
        _uiState.update {
            it.copy(
                usbConnected = false,
                firehoseReady = false,
                odinConnected = false,
                odinSessionReady = false,
                // These were missing: without them the header badge kept showing a stale
                // purple "ADB" (or BROM) state after the cable was physically unplugged,
                // because adbConnected / t509BromConnected are only ever set by specific
                // user-triggered actions (readAdbInfo, runAdbShell, ...) and nothing else
                // was clearing them on disconnect.
                adbConnected = false,
                t509BromConnected = false,
                deviceDescription = "Device disconnected",
                odinDeviceDescription = "Device disconnected"
            )
        }
        appendLog("USB device disconnected. Scanning for the newly connected device...")
    }

    fun appendLog(msg: String) {
        val shown = LogSanitizer.clean(msg) ?: return
        val stamp = timeFormat.format(Date())
        _uiState.update { state ->
            state.copy(logs = (state.logs + "[$stamp] $shown").takeLast(600))
        }
    }

    fun clearLogs() {
        _uiState.update { it.copy(logs = emptyList()) }
    }

    /** Firmware no longer ships inside the APK -- every file (X216B/T505N/T509) now streams
     *  from the private 'yas-firmware' Storage bucket per-operation (see RemoteFirmware.kt).
     *  This just checks the server catalog has every slug this build expects, so the UI can
     *  warn early instead of failing mid-flash. Silently reports "not ready" before sign-in
     *  (firmware_catalog() returns an empty list when not_authenticated) -- that's expected,
     *  not an error; the real check happens again right before each operation anyway. */
    private suspend fun remoteCatalogHasAll(slugs: List<String>): Pair<Boolean, String> {
        val present = try {
            RemoteFirmware.catalog(context, licenseService).map { it.slug }.toSet()
        } catch (_: Exception) {
            emptySet()
        }
        val missing = slugs.filterNot { it in present }
        return if (missing.isEmpty()) true to "Ready (server)" else false to "MISSING on server: ${missing.joinToString(", ")}"
    }

    fun checkEmbeddedFirmware() {
        viewModelScope.launch(Dispatchers.IO) {
            val (ready, status) = remoteCatalogHasAll(
                listOf(X216B_LOADER_SLUG, X216B_FRP_SLUG, X216B_PERSISTENT_SLUG, X216B_MISC_SLUG, X216B_SEC_EFS_SLUG)
            )
            _uiState.update { it.copy(embeddedFirmwareReady = ready, embeddedFirmwareStatus = status) }
            if (ready) appendLog("X216B firmware ready (server).")
        }
    }

    fun checkT505NFirmware() {
        viewModelScope.launch(Dispatchers.IO) {
            val (ready, status) = remoteCatalogHasAll(
                listOf(T505N_LOADER_SLUG, T505N_FRP_SLUG, T505N_PERSISTENT_SLUG, T505N_MISC_SLUG)
            )
            _uiState.update { it.copy(t505nFirmwareReady = ready, t505nFirmwareStatus = status) }
            if (ready) appendLog("T505N firmware ready (server).")
        }
    }

    fun setUseEmbeddedFirmware(enabled: Boolean) {
        _uiState.update { it.copy(useEmbeddedFirmware = enabled) }
        appendLog(
            if (enabled) "Switched to EMBEDDED firmware mode (automatic, no manual files needed)."
            else "Switched to CUSTOM/manual firmware mode (advanced override)."
        )
    }

    fun checkT509Firmware() {
        viewModelScope.launch(Dispatchers.IO) {
            // FDL1/FDL2 are the minimum to even talk to BROM; the other four are only
            // needed by "Exit BROM" (splloader) and "FRP + MDM" (all four), so report them
            // separately rather than blocking the FDL-only status on files those two
            // specific actions need.
            val (fdlReady, fdlStatus) = remoteCatalogHasAll(listOf(T509_FDL1_SLUG, T509_FDL2_SLUG))
            val (imagesReady, imagesStatus) = remoteCatalogHasAll(
                listOf(T509_SPLLOADER_SLUG, T509_MISC_SLUG, T509_PERSISTENT_SLUG, T509_SEC_EFS_SLUG)
            )
            val status = when {
                !fdlReady -> fdlStatus
                !imagesReady -> "FDL1/FDL2 ready. $imagesStatus (needed by Exit BROM / FRP + MDM)."
                else -> "Ready (server)"
            }
            _uiState.update { it.copy(t509FirmwareReady = fdlReady, t509FirmwareStatus = status) }
            if (fdlReady) appendLog("T509 FDL1/FDL2 ready (server).")
            if (!imagesReady) appendLog(imagesStatus)
        }
    }

    /** Attempts to drop the connected device into Unisoc BROM mode -- no ADB needed.
     *  1) If it is already enumerated as a BROM device, just open and handshake it.
     *  2) Otherwise, if it is enumerated as MTP, try the AT port (same technique as
     *     the MTP tab's "Download Mode" button, with Unisoc-specific commands) and
     *     re-scan for a few seconds in case it re-enumerates as BROM.
     *  No software command is universal across Unisoc basebands, so if neither works
     *  the fallback stays the hardware key-combo + USB plug-in, same as any other
     *  Unisoc repair tool. */
    fun t509ForceBrom() {
        runTask("T509 Force BROM") {
            suspend fun tryOpenBrom(): Boolean {
                val bromDevice = transport.findSprdBromDevice() ?: return false
                val opened = transport.requestPermissionAndOpen(bromDevice)
                if (!opened) return false
                sprdFdl.connect()
                _uiState.update { it.copy(t509BromConnected = true, usbConnected = true, deviceDescription = "Unisoc BROM") }
                appendLog("Device is in BROM mode and handshaked.")
                return true
            }

            if (tryOpenBrom()) return@runTask

            val mtpDevices = MtpInfoReader.findMtpDevices(context)
            if (mtpDevices.isEmpty()) {
                appendLog("No BROM device and no MTP device found. Power the device off, then plug in USB while holding its BROM key combo.")
                return@runTask
            }

            var sent = false
            AtCommandTransport(context).use { at ->
                for (dev in mtpDevices) {
                    val ok = runCatching { at.tryRebootToBrom(dev) { m -> appendLog(m) } }
                        .getOrElse { e -> appendLog("Could not communicate with the device."); false }
                    if (ok) { sent = true; break }
                }
            }
            if (!sent) {
                appendLog("The modem port did not confirm a mode switch. Power the device off, then plug in USB while holding its BROM key combo.")
                return@runTask
            }

            appendLog("Request accepted. Waiting for the device to reconnect in BROM mode...")
            repeat(10) {
                kotlinx.coroutines.delay(500)
                if (tryOpenBrom()) return@runTask
            }
            appendLog("Device did not re-enumerate as BROM after the request. Power it off and use its BROM key combo instead.")
        }
    }

    /** Recovers a stuck/out-of-sync BROM handshake: closes the USB link, forgets any
     *  previous session state, reopens the (already BROM-mode) device fresh, and
     *  retries the handshake with the buffer drained between attempts. This fixes a
     *  desynced handshake -- it does NOT put a device into BROM mode by itself; the
     *  device still has to already be enumerating as BROM (via "Force BROM" or the
     *  hardware key combo) before this button can do anything. */
    fun t509FixHandshake() {
        runTask("T509 Fix Handshake") {
            appendLog("Resetting BROM session state...")
            sprdFdl.resetSession()
            transport.close()
            _uiState.update { it.copy(t509BromConnected = false, usbConnected = false) }

            val bromDevice = transport.findSprdBromDevice()
                ?: throw IllegalStateException("No BROM device detected. The device must already be enumerating as BROM -- use 'Force BROM' or its hardware key combo first.")
            val opened = transport.requestPermissionAndOpen(bromDevice)
            if (!opened) throw IllegalStateException("Could not reopen the BROM USB interface.")

            sprdFdl.connect(maxAttempts = 5)
            _uiState.update { it.copy(t509BromConnected = true, usbConnected = true, deviceDescription = "Unisoc BROM") }
            appendLog("Raw BROM handshake confirmed.")

            // Per docs/T509_ENGINE.md: "the boot SPL capture is preferred for handshake
            // repair" -- T509_Fix.bin goes in FDL1's own 0x5500 slot, through the same
            // stub+EXEC chain, specifically to repair a desynced session. Only runs if that
            // file is actually staged; a bare BROM reconnect above is often enough on its own.
            val hasFix = try {
                RemoteFirmware.catalog(context, licenseService).any { it.slug == T509_FIX_SLUG }
            } catch (_: Exception) {
                false
            }
            if (hasFix) {
                appendLog("=== T509_Fix.bin staged: repairing the FDL1 session too ===")
                t509EnterBromAndLoadFdl(fdl1Slug = T509_FIX_SLUG)
                appendLog("Handshake repaired, FDL1/FDL2 running.")
            } else {
                appendLog("T509_Fix.bin not staged on the server -- stopped at the raw BROM handshake.")
            }
        }
    }

    /** Opens BROM (if not already open) and brings up FDL1 -> FDL2, matching the real
     *  captured T509 chain: if a recovery-stub payload is staged on the server, FDL1 is
     *  started THROUGH the stub (see [SprdFdlProtocol.uploadFdl1WithRecoveryStub] -- upload
     *  FDL1, upload the stub with no END_DATA, one EXEC_DATA runs the stub which bypasses
     *  BROM's signature check and jumps into FDL1). Otherwise falls back to the plain
     *  load-and-run shape, for a BROM build that accepts a signed FDL1 directly. Shared by
     *  [t509ExitBrom] and [t509FormatFrp] so both go through BROM the same way.
     *
     *  [fdl1Slug] lets [t509FixHandshake] substitute T509_Fix.bin in FDL1's own 0x5500 slot
     *  -- per docs/T509_ENGINE.md, that capture is "preferred for handshake repair". */
    private suspend fun t509EnterBromAndLoadFdl(fdl1Slug: String = T509_FDL1_SLUG) {
        if (!_uiState.value.t509BromConnected) {
            val bromDevice = transport.findSprdBromDevice()
                ?: throw IllegalStateException("No Unisoc BROM device detected. Use 'Force BROM' first.")
            val opened = transport.requestPermissionAndOpen(bromDevice)
            if (!opened) throw IllegalStateException("Could not open the BROM USB interface.")
            sprdFdl.connect()
            _uiState.update { it.copy(t509BromConnected = true, usbConnected = true, deviceDescription = "Unisoc BROM") }
        }

        val hasStub = try {
            RemoteFirmware.catalog(context, licenseService).any { it.slug == T509_SIG_BYPASS_SLUG }
        } catch (_: Exception) {
            false
        }

        appendLog("=== Starting FDL1 ===")
        if (hasStub) {
            sprdFdl.uploadFdl1WithRecoveryStub(
                fdl1Bytes = remoteFirmwareBytes(fdl1Slug),
                stubBytes = remoteFirmwareBytes(T509_SIG_BYPASS_SLUG),
                stubAddr = T509_SIG_BYPASS_ADDR
            )
        } else {
            sprdFdl.uploadFdl1(remoteFirmwareBytes(fdl1Slug))
        }

        appendLog("=== Loading FDL2 ===")
        sprdFdl.uploadFdl2(remoteFirmwareBytes(T509_FDL2_SLUG))
    }

    /** Leaves BROM mode the way github.com/SM-T509/Unisoc_T618_Source's "Exit BROM (No
     *  Format)" actually does it: load FDL1/FDL2, write splloader.bin (this is what
     *  recovers a device that is stuck looping back into BROM because its bootloader is
     *  missing/corrupt -- a bare reset only works if splloader is already fine), then
     *  reset. No partition other than splloader is touched; userdata is never erased.
     *
     *  Falls back to a bare BSL reset (the old behavior) only if splloader.bin is not
     *  staged on the server yet, since that at least still works for a device that is in
     *  BROM for a reason OTHER than a broken splloader. */
    fun t509ExitBrom() {
        runTask("T509 Exit BROM") {
            if (!_uiState.value.t509BromConnected && transport.findSprdBromDevice() == null) {
                appendLog("Not in BROM mode -- nothing to exit.")
                return@runTask
            }

            val hasSplloader = try {
                RemoteFirmware.catalog(context, licenseService).any { it.slug == T509_SPLLOADER_SLUG }
            } catch (_: Exception) {
                false
            }

            if (hasSplloader) {
                t509EnterBromAndLoadFdl()
                appendLog("=== Writing splloader ===")
                sprdFdl.writePartitionByName("splloader", remoteFirmwareBytes(T509_SPLLOADER_SLUG))
            } else {
                appendLog("splloader.bin is not staged on the server -- sending a bare reset instead.")
                appendLog("This only brings the device back if it was not stuck in BROM because of a broken bootloader.")
            }

            appendLog("=== Rebooting ===")
            sprdFdl.reset()
            sprdFdl.resetSession()
            transport.close()
            _uiState.update { it.copy(t509BromConnected = false, usbConnected = false, deviceDescription = "") }
            appendLog("Device released from BROM. It should reboot into its regular bootloader/Android.")
        }
    }

    /** "FRP + MDM": matches github.com/SM-T509/Unisoc_T618_Source's actual flow exactly --
     *  it writes misc, persistent, sec_efs and splloader with fixed images in one verified
     *  FDL session. It does NOT erase userdata (the previous version of this function did;
     *  that was a mismatch against the reference project this is meant to match, and far
     *  more destructive than what "FRP + MDM" is actually supposed to do). This is still
     *  destructive to those four partitions specifically -- keep [requireOperationAuthorized]
     *  in front of it. */
    fun t509FormatFrp() {
        runTask("T509 FRP + MDM") {
            requireOperationAuthorized("flash_frp_t509")

            val targets = listOf(
                "misc" to T509_MISC_SLUG,
                "persistent" to T509_PERSISTENT_SLUG,
                "sec_efs" to T509_SEC_EFS_SLUG,
                "splloader" to T509_SPLLOADER_SLUG
            )
            val (allPresent, catalogStatus) = remoteCatalogHasAll(targets.map { it.second })
            if (!allPresent) {
                throw IllegalStateException(
                    "$catalogStatus -- stage misc.bin/persistent.bin/sec_efs.bin/splloader.bin for this device " +
                        "under t509/ on the server before running FRP + MDM."
                )
            }

            t509EnterBromAndLoadFdl()

            appendLog("=== Writing misc / persistent / sec_efs / splloader ===")
            targets.forEachIndexed { idx, (partName, slug) ->
                sprdFdl.writePartitionByName(partName, remoteFirmwareBytes(slug))
                _uiState.update { it.copy(progress = (idx + 1).toFloat() / targets.size) }
            }

            appendLog("=== Rebooting ===")
            sprdFdl.reset()
            sprdFdl.resetSession()
            transport.close()
            _uiState.update { it.copy(t509BromConnected = false, usbConnected = false) }
            appendLog("Operation completed successfully.")
        }
    }

    fun setStorageType(type: StorageType) {
        _uiState.update { it.copy(selectedStorage = type) }
        appendLog("Storage type set to ${type.name} (${type.sectorSize}B/sector)")
    }

    fun setLunFilter(lun: Int) {
        _uiState.update { it.copy(selectedLunFilter = lun) }
    }

    fun togglePartitionSelection(key: String) {
        _uiState.update { state ->
            val next = state.selectedPartKeys.toMutableSet()
            if (!next.add(key)) next.remove(key)
            state.copy(selectedPartKeys = next)
        }
    }

    fun selectAllVisiblePartitions(visibleKeys: List<String>) {
        _uiState.update { state ->
            state.copy(selectedPartKeys = state.selectedPartKeys + visibleKeys)
        }
    }

    fun clearPartitionSelection() {
        _uiState.update { it.copy(selectedPartKeys = emptySet()) }
    }

    fun setGptLoaderChoice(choice: GptLoaderChoice) {
        _uiState.update { state ->
            // T505N's memory is eMMC (not UFS like X216B); switch the storage selector for them
            // automatically, same as the T505N tab's one-tap buttons, unless Firehose is already
            // up (changing storage mid-session needs a replug, so leave it alone then).
            val storage = if (choice == GptLoaderChoice.T505N && !state.firehoseReady) {
                StorageType.EMMC
            } else {
                state.selectedStorage
            }
            state.copy(gptLoaderChoice = choice, selectedStorage = storage)
        }
        appendLog(
            when (choice) {
                GptLoaderChoice.X216B -> "Read GPT loader: built-in X216B.elf."
                GptLoaderChoice.T505N -> "Read GPT loader: built-in T505N.elf (storage set to eMMC)."
                GptLoaderChoice.MANUAL -> "Read GPT loader: manual (choose a file)."
            }
        )
    }

    fun clearLoader() {
        _uiState.update { it.copy(loaderUri = null, loaderName = "X216B.elf (built-in)") }
        appendLog("Manual loader cleared.")
    }

    fun setLoaderUri(uri: Uri) {
        val doc = DocumentFile.fromSingleUri(context, uri)
        val name = doc?.name ?: uri.lastPathSegment.orEmpty()
        _uiState.update { it.copy(loaderUri = uri, loaderName = name, gptLoaderChoice = GptLoaderChoice.MANUAL) }
        appendLog("Custom loader selected: $name")
    }

    fun setFrpFileUri(uri: Uri) {
        val name = DocumentFile.fromSingleUri(context, uri)?.name ?: uri.lastPathSegment.orEmpty()
        _uiState.update { it.copy(frpFileUri = uri, frpFileName = "FRP: $name") }
        appendLog("Selected custom FRP write image: $name")
    }

    fun setSecEfsFileUri(uri: Uri) {
        val name = DocumentFile.fromSingleUri(context, uri)?.name ?: uri.lastPathSegment.orEmpty()
        _uiState.update { it.copy(secEfsFileUri = uri, secEfsFileName = "SEC_EFS: $name") }
        appendLog("Selected custom SEC_EFS write image: $name")
    }

    fun setPersistentFileUri(uri: Uri) {
        val name = DocumentFile.fromSingleUri(context, uri)?.name ?: uri.lastPathSegment.orEmpty()
        _uiState.update { it.copy(persistentFileUri = uri, persistentFileName = "PERSISTENT: $name") }
        appendLog("Selected custom PERSISTENT write image: $name")
    }

    fun autoDetectX216BFolder(treeUri: Uri) {
        val treeDoc = DocumentFile.fromTreeUri(context, treeUri) ?: return
        val files = treeDoc.listFiles()
        var foundCount = 0

        files.forEach { file ->
            val rawName = file.name.orEmpty()
            val name = rawName.lowercase(Locale.US)
            when {
                (name.endsWith(".elf") || name.endsWith(".mbn")) -> {
                    _uiState.update { it.copy(loaderUri = file.uri, loaderName = rawName) }
                    appendLog("Auto-loaded Loader: $rawName")
                    foundCount++
                }
                name.startsWith("frp") && !name.endsWith(".xml") -> {
                    _uiState.update { it.copy(frpFileUri = file.uri, frpFileName = "FRP: $rawName") }
                    appendLog("Auto-loaded FRP Image: $rawName")
                    foundCount++
                }
                name.startsWith("sec_efs") && !name.endsWith(".xml") -> {
                    _uiState.update { it.copy(secEfsFileUri = file.uri, secEfsFileName = "SEC_EFS: $rawName") }
                    appendLog("Auto-loaded SEC_EFS Image: $rawName")
                    foundCount++
                }
                (name.startsWith("persistent") || name.startsWith("persestent") || name.startsWith("presistent")) &&
                    !name.endsWith(".xml") -> {
                    _uiState.update { it.copy(persistentFileUri = file.uri, persistentFileName = "PERSISTENT: $rawName") }
                    appendLog("Auto-loaded PERSISTENT Image: $rawName")
                    foundCount++
                }
            }
        }
        appendLog("Folder scan complete: matched $foundCount custom service files.")
    }

    fun setRawProgramUri(uri: Uri) {
        val name = DocumentFile.fromSingleUri(context, uri)?.name ?: uri.lastPathSegment.orEmpty()
        _uiState.update { it.copy(rawProgramUri = uri, rawProgramName = name) }
        appendLog("RawProgram XML: $name")
    }

    fun setPatchXmlUri(uri: Uri) {
        val name = DocumentFile.fromSingleUri(context, uri)?.name ?: uri.lastPathSegment.orEmpty()
        _uiState.update { it.copy(patchXmlUri = uri, patchXmlName = name) }
        appendLog("Patch XML: $name")
    }

    fun setFirmwareDirUri(uri: Uri) {
        val name = DocumentFile.fromTreeUri(context, uri)?.name ?: uri.lastPathSegment.orEmpty()
        _uiState.update { it.copy(firmwareDirUri = uri, firmwareDirName = name) }
        appendLog("Firmware Directory: $name")
    }

    /** Manual "Rescan": re-processes every attached USB device (asks for permission again). */
    fun connectUsb() {
        viewModelScope.launch(Dispatchers.IO) {
            scanMutex.lock()
            try {
                knownUsb.clear()
            } finally {
                scanMutex.unlock()
            }
            scanUsbNow()
        }
    }

    private fun isEdlDevice(dev: UsbDevice): Boolean =
        dev.vendorId == EdlUsbTransport.QCOM_VID && dev.productId == EdlUsbTransport.EDL_PID

    private fun isDownloadDevice(dev: UsbDevice): Boolean =
        dev.vendorId == EdlUsbTransport.SAMSUNG_VID && dev.productId in EdlUsbTransport.SAMSUNG_DOWNLOAD_MODE_PIDS

    private fun usbKindLabel(dev: UsbDevice): String {
        if (isEdlDevice(dev)) return "Qualcomm EDL 9008"
        if (isDownloadDevice(dev)) return "Samsung Download Mode"
        if (dev.vendorId == EdlUsbTransport.SPRD_BROM_VID && dev.productId in EdlUsbTransport.SPRD_BROM_PIDS) return "Unisoc BROM"
        var adb = false
        var mtp = false
        var serial = false
        var vendor = false
        for (i in 0 until dev.interfaceCount) {
            val f = dev.getInterface(i)
            val name = runCatching { f.name }.getOrNull().orEmpty()
            val isAdb = f.interfaceClass == 0xFF && f.interfaceSubclass == 0x42 && f.interfaceProtocol == 0x01
            // Real MTP = still-image class 6/1/1, or the vendor 0xFF/0xFF/0 interface that is NAMED "MTP".
            // A bare 0xFF/0xFF is also used by modem/diag/BROM ports and must NOT be called MTP.
            // The interface name is only readable after USB permission, so before it Samsung's own
            // 0xFF/0xFF/0 interface is accepted as MTP by vendor id.
            val isMtp = (f.interfaceClass == 6 && f.interfaceSubclass == 1) ||
                (f.interfaceClass == 0xFF && f.interfaceSubclass == 0xFF && (
                    name.contains("MTP", ignoreCase = true) ||
                        (name.isEmpty() && f.interfaceProtocol == 0 && dev.vendorId == EdlUsbTransport.SAMSUNG_VID)))
            if (isAdb) adb = true
            else if (isMtp) mtp = true
            else if (f.interfaceClass == 2 || f.interfaceClass == 0x0A) serial = true
            else if (f.interfaceClass == 0xFF) vendor = true
        }
        return when {
            adb && mtp -> "MTP + ADB"
            adb -> "ADB"
            mtp -> "MTP"
            serial -> "Modem / serial port"
            vendor -> "Vendor USB port"
            else -> "USB Device"
        }
    }

    private fun describeUsb(dev: UsbDevice): String {
        val id = String.format(Locale.US, "%04X:%04X", dev.vendorId, dev.productId)
        val name = if (transport.hasPermission(dev)) {
            runCatching { dev.productName }.getOrNull()?.takeIf { it.isNotBlank() }
        } else null
        return buildString {
            append(usbKindLabel(dev))
            if (name != null) append(" - ").append(name)
            append(" [").append(id).append("]")
        }
    }

    private fun publishUsbHeader(devices: List<UsbDevice>) {
        val summary = if (devices.isEmpty()) "No USB device connected"
        else devices.joinToString("\n") { describeUsb(it) }
        val any = devices.isNotEmpty()
        _uiState.update {
            val kind = devices.firstOrNull()?.let { d -> usbKindLabel(d) }.orEmpty()
            if (it.usbSummary == summary && it.usbAny == any && it.usbKind == kind) it
            else it.copy(usbSummary = summary, usbAny = any, usbKind = kind)
        }
    }

    private suspend fun scanUsbNow() {
        if (!scanMutex.tryLock()) return
        try {
            val devices = transport.listDevices()
            val names = devices.map { it.deviceName }.toSet()
            // Forget unplugged devices so that plugging them in again counts as a NEW connection.
            knownUsb.retainAll(names)
            publishUsbHeader(devices)
            syncIdentityWithBus(devices)

            if (_uiState.value.isBusy) return
            for (dev in devices) {
                if (dev.deviceName in knownUsb) continue
                knownUsb.add(dev.deviceName)
                handleNewUsbDevice(dev)
                publishUsbHeader(transport.listDevices())
            }
        } finally {
            scanMutex.unlock()
        }
    }

    /** Keeps "Device Identity" honest: EDL / Odin / BROM data and MTP / ADB data belong to
     *  DIFFERENT USB modes and must never be shown together, and data of a device that is no
     *  longer on the bus (or is now in another mode) must disappear. */
    private fun syncIdentityWithBus(devices: List<UsbDevice>) {
        val edl = devices.any { isEdlDevice(it) }
        val download = devices.any { isDownloadDevice(it) }
        val brom = devices.any { it.vendorId == EdlUsbTransport.SPRD_BROM_VID && it.productId in EdlUsbTransport.SPRD_BROM_PIDS }
        val lowLevel = edl || download || brom
        // Same interface test the MTP / ADB readers use, so a device they can read is never
        // wiped here just because the header label names its mode differently.
        val normal = devices.filter { !isEdlDevice(it) && !isDownloadDevice(it) }
        fun ifaces(d: UsbDevice) = (0 until d.interfaceCount).map { d.getInterface(it) }
        val hasMtp = normal.any { d -> ifaces(d).any { it.interfaceClass == 6 || (it.interfaceClass == 0xFF && it.interfaceSubclass == 0xFF) } }
        val hasAdb = normal.any { d -> ifaces(d).any { it.interfaceClass == 0xFF && it.interfaceSubclass == 0x42 && it.interfaceProtocol == 0x01 } }
        _uiState.update { st ->
            var n = st
            // Sahara / HWID info only while a 9008 port exists.
            if (!edl && n.deviceInfo != null) n = n.copy(deviceInfo = null)
            if (!download && n.odinDeviceInfoText.isNotEmpty()) n = n.copy(odinDeviceInfoText = "")
            // MTP / ADB info only while that mode is really present and no low-level mode is.
            val keepMtp = hasMtp && !lowLevel
            val keepAdb = hasAdb && !lowLevel
            if (!keepMtp && (n.mtpInfoText.isNotEmpty() || n.mtpStorageText.isNotEmpty())) {
                n = n.copy(mtpInfoText = "", mtpStorageText = "")
            }
            if (!keepAdb && n.adbInfoText.isNotEmpty()) n = n.copy(adbInfoText = "")
            if (!keepMtp && !keepAdb && (n.infoImei.isNotEmpty() || n.infoSerial.isNotEmpty())) {
                n = n.copy(infoImei = "", infoSerial = "")
            }
            n
        }
    }

    private suspend fun handleNewUsbDevice(dev: UsbDevice) {
        appendLog("USB device connected: ${describeUsb(dev)}")
        if (!transport.hasPermission(dev)) {
            // Android may be showing its own "open with this app" dialog (or auto-granting the
            // permission) right now. Wait a moment so our request never stacks on top of it.
            delay(800)
            if (transport.listDevices().none { it.deviceName == dev.deviceName }) return
        }
        val granted = transport.ensurePermission(dev)
        if (!granted) {
            appendLog("USB permission denied for ${usbKindLabel(dev)}. Not asking again until a new USB device is connected.")
            return
        }
        when {
            isEdlDevice(dev) -> {
                if (transport.isConnected) return
                if (transport.requestPermissionAndOpen(dev)) {
                    sahara.resetSession()
                    _uiState.update {
                        it.copy(
                            usbConnected = true,
                            firehoseReady = false,
                            deviceDescription = "Qualcomm HS-USB QDLoader 9008",
                            odinConnected = false,
                            odinSessionReady = false
                        )
                    }
                    appendLog("9008 connected automatically (USB Bulk IN/OUT ready).")
                } else {
                    appendLog("ERROR: could not open the 9008 USB interface (busy).")
                }
            }

            isDownloadDevice(dev) -> {
                if (transport.isConnected) return
                if (transport.requestPermissionAndOpen(dev)) {
                    _uiState.update {
                        it.copy(
                            odinConnected = true,
                            odinSessionReady = false,
                            odinDeviceDescription = "Samsung Download Mode (Odin Protocol)",
                            usbConnected = false,
                            firehoseReady = false
                        )
                    }
                    appendLog("Download-Mode device connected automatically.")
                    autoProbeOdinInfo()
                } else {
                    appendLog("ERROR: could not open the Download-Mode USB interface (busy).")
                }
            }

            else -> appendLog("Recognized: ${describeUsb(dev)}")
        }
    }

    fun readSaharaDeviceInfo() {
        runTask("Reading Sahara Chip Info") {
            val info = sahara.probeDeviceInfo()
            _uiState.update { it.copy(deviceInfo = info) }
        }
    }

    private fun bootFirehoseWithBytes(loaderBytes: ByteArray) {
        val startNs = System.nanoTime()
        try {
            sahara.readInfoAndUploadLoader(
                loaderBytes = loaderBytes,
                onDeviceInfoRead = { info -> _uiState.update { it.copy(deviceInfo = info) } },
                onProgress = { sent, total -> updateProgress(sent, total, startNs) }
            )
        } catch (e: java.io.IOException) {
            if (!transport.isConnected) {
                throw java.io.IOException(
                    "${e.message}. The 9008 port dropped off USB while the loader was being sent: the boot ROM aborted " +
                        "the session (it only waits a short time for the host, and rejects a loader that does not match " +
                        "the chip's secure boot). Re-enter EDL and press Upload Loader right after it connects; " +
                        "if it repeats, the loader does not match this device/binary."
                )
            }
            appendLog("Sahara upload failed (${e.message}); resetting the session and retrying once...")
            sahara.rearmAfterFailure()
            sahara.readInfoAndUploadLoader(
                loaderBytes = loaderBytes,
                onDeviceInfoRead = { info -> _uiState.update { it.copy(deviceInfo = info) } },
                onProgress = { sent, total -> updateProgress(sent, total, startNs) }
            )
        }

        val storage = _uiState.value.selectedStorage
        val configured = firehose.configure(storage)
        _uiState.update { it.copy(firehoseReady = configured) }
    }

    private fun bootFirehoseInternal(loaderUri: Uri) {
        val loaderBytes = context.contentResolver.openInputStream(loaderUri)?.use { it.readBytes() }
            ?: throw IllegalStateException("Cannot read selected loader file")
        bootFirehoseWithBytes(loaderBytes)
    }

    private fun bootFirehoseFromEmbeddedLoader(serverKey: ByteArray) {
        appendLog("Loading loader...")
        val loaderBytes = EmbeddedFirmware.readAllBytes(context, EmbeddedFirmware.LOADER, serverKey)
        bootFirehoseWithBytes(loaderBytes)
    }

    /** Same as [bootFirehoseFromEmbeddedLoader] but fetches the (encrypted) loader from the
     *  private 'yas-firmware' Storage bucket instead of the APK's bundled assets. Every call
     *  re-checks the account's live license/device/ban/kill-switch state on the server
     *  (authorize_firmware_download in 03_firmware_storage.sql), so a suspended or expired
     *  account gets no loader even from an already-installed, patched APK. */
    private suspend fun bootFirehoseFromRemoteLoader(slug: String) {
        appendLog("Downloading loader from server...")
        val loaderBytes = remoteFirmwareBytes(slug)
        bootFirehoseWithBytes(loaderBytes)
    }

    /** Wraps a RemoteFirmware call so a denial surfaces as a readable reason, the same way
     *  [requireOperationAuthorized] already turns a denial into an IllegalStateException
     *  instead of a bare status code. */
    private suspend fun remoteFirmwareBytes(slug: String): ByteArray = try {
        RemoteFirmware.readAllBytes(context, licenseService, slug)
    } catch (e: RemoteFirmware.DownloadDenied) {
        throw IllegalStateException("رفض الخادم تحميل الملف ($slug): ${e.status}")
    }

    private suspend fun remoteFirmwareStream(slug: String): InputStream = try {
        RemoteFirmware.openStream(context, licenseService, slug)
    } catch (e: RemoteFirmware.DownloadDenied) {
        throw IllegalStateException("رفض الخادم تحميل الملف ($slug): ${e.status}")
    }

    /** Looks up each slug's size via the server catalog in one call. Doubles as an
     *  "every file is registered" precondition check -- throws naming the exact missing
     *  slug instead of failing partway through a multi-partition write. */
    private suspend fun remoteFirmwareSizes(slugs: List<String>): Map<String, Long> {
        val bySlug = RemoteFirmware.catalog(context, licenseService).associateBy { it.slug }
        return slugs.associateWith { slug ->
            bySlug[slug]?.sizeBytes?.takeIf { it >= 0 }
                ?: throw IllegalStateException(
                    "الملف '$slug' غير مسجل على السيرفر بعد. ارفعه عبر GitHub Actions " +
                        "(Upload Firmware File to Server) ثم أعد المحاولة."
                )
        }
    }

    fun runSaharaAndConfigureFirehose(autoReadGpt: Boolean = true) {
        val st = _uiState.value
        if (!st.firehoseReady) {
            when (st.gptLoaderChoice) {
                GptLoaderChoice.X216B -> { /* checked remotely at download time */ }
                GptLoaderChoice.T505N -> { /* checked remotely at download time */ }
                GptLoaderChoice.MANUAL -> if (st.loaderUri == null) {
                    appendLog("ERROR: Manual loader mode is selected but no loader file was chosen. Tap 'Choose loader' first.")
                    return
                }
            }
        }

        runTask("Booting Firehose & Reading GPT") {
            // Every path here either boots a licensed loader downloaded from the server, or
            // at minimum reads the device's GPT -- both require a live, authorized session.
            requireOperationAuthorized("boot_firehose_read_gpt")
            if (!_uiState.value.firehoseReady) {
                val cur = _uiState.value
                when (cur.gptLoaderChoice) {
                    GptLoaderChoice.X216B -> bootFirehoseFromRemoteLoader(X216B_LOADER_SLUG)
                    GptLoaderChoice.T505N -> bootFirehoseFromRemoteT505NLoader()
                    GptLoaderChoice.MANUAL -> {
                        val uri = cur.loaderUri ?: throw IllegalStateException("No manual loader selected.")
                        appendLog("Uploading manual loader (${cur.loaderName})...")
                        bootFirehoseInternal(uri)
                    }
                }
            }
            if (_uiState.value.firehoseReady && autoReadGpt) {
                scanAllGptInternal()
            }
        }
    }

    private data class WriteJob(
        val label: String,
        val aliases: Set<String>,
        val displayName: String,
        val sizeBytes: Long,
        // What the log shows for this step instead of the raw partition/file name.
        val logLabel: String,
        val open: suspend () -> InputStream
    )

    /** openInputStream() is declared nullable (the provider can return null, e.g. the file was
     *  deleted/moved or access was revoked after it was picked). A bare `!!` here used to throw
     *  a bare NullPointerException with no message, which runTask's catch block then logs as
     *  "ERROR [...]: null" -- unhelpful. This throws a clear, user-facing reason instead. */
    private fun openInputStreamOrThrow(uri: android.net.Uri): InputStream =
        context.contentResolver.openInputStream(uri)
            ?: throw IllegalStateException("تعذر فتح الملف المحدد. تأكد أنه لسه موجود ولم يتم نقله أو حذفه، ثم اختره تاني.")

    fun runX216BWipeAndWriteSequence() {
        runTask("X216B Auto Wipe & Write") {
            requireOperationAuthorized("flash_frp_x216b")
            val useEmbedded = true

            // Fetches sizes for all 4 files from the server catalog up front -- this also
            // acts as the "firmware is ready" precondition check (throws naming the exact
            // missing slug) instead of EmbeddedFirmware.allPresent()'s local file check.
            val remoteSizes: Map<String, Long>? = if (useEmbedded) {
                remoteFirmwareSizes(listOf(X216B_FRP_SLUG, X216B_PERSISTENT_SLUG, X216B_MISC_SLUG, X216B_SEC_EFS_SLUG))
            } else null

            if (!transport.isConnected) {
                val device = transport.findEdlDevice()
                    ?: throw IllegalStateException("No 9008 device detected on USB!")
                val opened = transport.requestPermissionAndOpen(device)
                if (!opened) throw IllegalStateException("Could not open USB 9008 interface.")
                sahara.resetSession()
                _uiState.update {
                    it.copy(
                        usbConnected = true,
                        deviceDescription = "Qualcomm HS-USB QDLoader 9008"
                    )
                }
            }

            if (!_uiState.value.firehoseReady) {
                if (useEmbedded) {
                    bootFirehoseFromRemoteLoader(X216B_LOADER_SLUG)
                } else {
                    val loaderUri = _uiState.value.loaderUri
                        ?: throw IllegalStateException("Please select a custom loader first, or enable embedded firmware!")
                    appendLog("Uploading loader (${_uiState.value.loaderName})...")
                    bootFirehoseInternal(loaderUri)
                }
            }

            appendLog("Reading Full GPT Partition Table...")
            scanAllGptInternal()

            val currentParts = _uiState.value.partitions
            if (currentParts.isEmpty()) {
                throw IllegalStateException("GPT Partition Table is empty! Check storage type (UFS/eMMC).")
            }

            appendLog("=== Writing partitions (FRP, Persistent, Misc, SEC_EFS) ===")

            val writeQueue: List<WriteJob> = if (useEmbedded) {
                val sizes = remoteSizes!!
                appendLog("Writing firmware images (downloading from server)...")
                listOf(
                    WriteJob("frp", setOf("frp"), "frp",
                        sizes.getValue(X216B_FRP_SLUG), "Erasing FRP 1") {
                        remoteFirmwareStream(X216B_FRP_SLUG)
                    },
                    WriteJob("persistent", setOf("persistent", "persestent", "presistent"), "persistent",
                        sizes.getValue(X216B_PERSISTENT_SLUG), "Erasing FRP 2") {
                        remoteFirmwareStream(X216B_PERSISTENT_SLUG)
                    },
                    WriteJob("misc", setOf("misc"), "misc",
                        sizes.getValue(X216B_MISC_SLUG), "Erasing DATA") {
                        remoteFirmwareStream(X216B_MISC_SLUG)
                    },
                    WriteJob("sec_efs", setOf("sec_efs"), "sec_efs",
                        sizes.getValue(X216B_SEC_EFS_SLUG), "Erasing MDM") {
                        remoteFirmwareStream(X216B_SEC_EFS_SLUG)
                    }
                )
            } else {
                listOfNotNull(
                    _uiState.value.frpFileUri?.let { uri ->
                        val doc = DocumentFile.fromSingleUri(context, uri)
                        WriteJob("frp", setOf("frp"), doc?.name ?: "frp", doc?.length() ?: 0L, "مسح frp 1") {
                            openInputStreamOrThrow(uri)
                        }
                    },
                    _uiState.value.persistentFileUri?.let { uri ->
                        val doc = DocumentFile.fromSingleUri(context, uri)
                        WriteJob("persistent", setOf("persistent", "persestent", "presistent"), doc?.name ?: "persistent", doc?.length() ?: 0L, "مسح frp 2") {
                            openInputStreamOrThrow(uri)
                        }
                    },
                    _uiState.value.secEfsFileUri?.let { uri ->
                        val doc = DocumentFile.fromSingleUri(context, uri)
                        WriteJob("sec_efs", setOf("sec_efs"), doc?.name ?: "sec_efs", doc?.length() ?: 0L, "مسح MDM") {
                            openInputStreamOrThrow(uri)
                        }
                    }
                )
            }

            if (!useEmbedded && writeQueue.size < 3) {
                appendLog("NOTE: Custom mode -- ${3 - writeQueue.size} file(s) were not selected and will be skipped.")
            }

            writeQueue.forEachIndexed { idx, job ->
                val targetPart = currentParts.firstOrNull { part ->
                    job.aliases.any { alias -> part.name.equals(alias, ignoreCase = true) }
                }
                if (targetPart == null) {
                    appendLog("ERROR: Partition '${job.label}' not found in GPT! Cannot write.")
                } else {
                    val startNs = System.nanoTime()
                    appendLog(job.logLabel)
                    job.open().use { input ->
                        firehose.writePartitionStream(
                            lun = targetPart.lun,
                            startSector = targetPart.firstLba,
                            maxPartitionSectors = targetPart.numSectors,
                            inputStream = input,
                            totalStreamBytes = job.sizeBytes
                        ) { done, total ->
                            updateProgress(done, total, startNs)
                        }
                    }
                }
            }

            appendLog("Operation completed successfully.")
            appendLog("Rebooting device...")
            performDeviceReset("reset")
        }
    }

    // =====================================================================================
    //  T505N tab: "Format + FRP" / "Erase FRP" (EDL 9008 / Firehose, built-in loader)
    // =====================================================================================
    // Same Qualcomm EDL/Firehose session as X216B and the Read GPT tab (one 9008 port, one
    // Firehose instance per app), just with the T505N's own embedded loader + images. The
    // T505N's storage is eMMC (not UFS like X216B), so both sequences force that before
    // booting the loader / reading the GPT.

    private fun bootFirehoseFromEmbeddedT505NLoader(serverKey: ByteArray) {
        appendLog("Loading T505N loader...")
        val loaderBytes = T505NFirmware.readAllBytes(context, T505NFirmware.LOADER, serverKey)
        bootFirehoseWithBytes(loaderBytes)
    }

    /** Same as [bootFirehoseFromEmbeddedT505NLoader] but downloads the loader from the
     *  'yas-firmware' Storage bucket instead of the APK's bundled assets. */
    private suspend fun bootFirehoseFromRemoteT505NLoader() {
        appendLog("Downloading T505N loader from server...")
        bootFirehoseWithBytes(remoteFirmwareBytes(T505N_LOADER_SLUG))
    }

    /** Opens the 9008 USB device if needed, forces eMMC storage, and boots the T505N loader
     *  into Firehose if it isn't already up. Shared by both T505N one-tap buttons below. */
    private suspend fun prepareT505NFirehose() {
        if (!transport.isConnected) {
            val device = transport.findEdlDevice()
                ?: throw IllegalStateException("No 9008 device detected on USB!")
            val opened = transport.requestPermissionAndOpen(device)
            if (!opened) throw IllegalStateException("Could not open USB 9008 interface.")
            sahara.resetSession()
            _uiState.update {
                it.copy(usbConnected = true, deviceDescription = "Qualcomm HS-USB QDLoader 9008")
            }
        }

        if (_uiState.value.firehoseReady && _uiState.value.selectedStorage != StorageType.EMMC) {
            appendLog(
                "WARNING: Firehose is already configured for ${_uiState.value.selectedStorage}, " +
                    "but the T505N is eMMC. Unplug/replug the cable and run this button again so it " +
                    "can reconfigure, or GPT reads below will be wrong."
            )
        } else if (!_uiState.value.firehoseReady) {
            _uiState.update { it.copy(selectedStorage = StorageType.EMMC) }
        }

        if (!_uiState.value.firehoseReady) {
            bootFirehoseFromRemoteT505NLoader()
        }
    }

    /** Writes frp(+persistent)(+misc) to the GPT partitions matching those names, in the
     *  same "FRP 1 / FRP 2 / DATA" step order and typo-tolerant aliases as X216B's sequence.
     *  Every file is downloaded from the server (see [remoteFirmwareStream]) instead of the
     *  APK's bundled assets. */
    private suspend fun writeT505NPartitions(currentParts: List<PartitionEntry>, includeMisc: Boolean) {
        val slugs = buildList {
            add(T505N_FRP_SLUG); add(T505N_PERSISTENT_SLUG)
            if (includeMisc) add(T505N_MISC_SLUG)
        }
        val sizes = remoteFirmwareSizes(slugs)
        appendLog("Writing firmware images (downloading from server)...")

        val jobs = buildList {
            add(
                WriteJob("frp", setOf("frp"), "frp",
                    sizes.getValue(T505N_FRP_SLUG), "Erasing FRP 1") {
                    remoteFirmwareStream(T505N_FRP_SLUG)
                }
            )
            add(
                WriteJob("persistent", setOf("persistent", "persestent", "presistent"), "persistent",
                    sizes.getValue(T505N_PERSISTENT_SLUG), "Erasing FRP 2") {
                    remoteFirmwareStream(T505N_PERSISTENT_SLUG)
                }
            )
            if (includeMisc) {
                add(
                    WriteJob("misc", setOf("misc"), "misc",
                        sizes.getValue(T505N_MISC_SLUG), "Erasing DATA") {
                        remoteFirmwareStream(T505N_MISC_SLUG)
                    }
                )
            }
        }

        jobs.forEach { job ->
            val targetPart = currentParts.firstOrNull { part ->
                job.aliases.any { alias -> part.name.equals(alias, ignoreCase = true) }
            }
            if (targetPart == null) {
                appendLog("ERROR: Partition '${job.label}' not found in GPT! Cannot write.")
            } else {
                val startNs = System.nanoTime()
                appendLog(job.logLabel)
                job.open().use { input ->
                    firehose.writePartitionStream(
                        lun = targetPart.lun,
                        startSector = targetPart.firstLba,
                        maxPartitionSectors = targetPart.numSectors,
                        inputStream = input,
                        totalStreamBytes = job.sizeBytes
                    ) { done, total ->
                        updateProgress(done, total, startNs)
                    }
                }
            }
        }
    }

    /** T505N tab: "Format + FRP" -- uploads the built-in T505N loader, reads the full GPT,
     *  then writes misc + frp + persistent, and reboots. No sec_efs/MDM image for this
     *  device (see [T505NFirmware]). */
    fun runT505NFormatFrpSequence() {
        runTask("T505N Format + FRP") {
            requireOperationAuthorized("flash_frp_t505n")
            prepareT505NFirehose()

            appendLog("Reading Full GPT Partition Table...")
            scanAllGptInternal()
            val currentParts = _uiState.value.partitions
            if (currentParts.isEmpty()) {
                throw IllegalStateException("GPT Partition Table is empty! Check storage type (UFS/eMMC).")
            }

            appendLog("=== Writing partitions (Misc, FRP, Persistent) ===")
            writeT505NPartitions(currentParts, includeMisc = true)

            appendLog("Operation completed successfully.")
            appendLog("Rebooting device...")
            performDeviceReset("reset")
        }
    }

    /** T505N tab: "Erase FRP" -- same loader + GPT read as "Format + FRP", but only writes
     *  frp + persistent (misc/DATA is left untouched), then reboots. */
    fun runT505NEraseFrpSequence() {
        runTask("T505N Erase FRP") {
            requireOperationAuthorized("flash_frp_t505n")
            prepareT505NFirehose()

            appendLog("Reading Full GPT Partition Table...")
            scanAllGptInternal()
            val currentParts = _uiState.value.partitions
            if (currentParts.isEmpty()) {
                throw IllegalStateException("GPT Partition Table is empty! Check storage type (UFS/eMMC).")
            }

            appendLog("=== Writing partitions (FRP, Persistent) ===")
            writeT505NPartitions(currentParts, includeMisc = false)

            appendLog("Operation completed successfully.")
            appendLog("Rebooting device...")
            performDeviceReset("reset")
        }
    }

    fun setBlTarUri(uri: Uri) {
        val name = DocumentFile.fromSingleUri(context, uri)?.name ?: uri.lastPathSegment.orEmpty()
        _uiState.update { it.copy(blTarUri = uri, blTarName = "BL: $name") }
        appendLog("Selected BL package: $name")
        scanPackage("BL", uri, name)
    }

    fun clearBlTar() = clearOdinSlot("BL")

    fun setApTarUri(uri: Uri) {
        val name = DocumentFile.fromSingleUri(context, uri)?.name ?: uri.lastPathSegment.orEmpty()
        _uiState.update { it.copy(apTarUri = uri, apTarName = "AP: $name") }
        appendLog("Selected AP package: $name")
        scanPackage("AP", uri, name)
    }

    fun clearApTar() = clearOdinSlot("AP")

    fun setCpTarUri(uri: Uri) {
        val name = DocumentFile.fromSingleUri(context, uri)?.name ?: uri.lastPathSegment.orEmpty()
        _uiState.update { it.copy(cpTarUri = uri, cpTarName = "CP: $name") }
        appendLog("Selected CP package: $name")
        scanPackage("CP", uri, name)
    }

    fun clearCpTar() = clearOdinSlot("CP")

    fun setCscTarUri(uri: Uri) {
        val name = DocumentFile.fromSingleUri(context, uri)?.name ?: uri.lastPathSegment.orEmpty()
        _uiState.update { it.copy(cscTarUri = uri, cscTarName = "CSC: $name") }
        appendLog("Selected CSC package: $name")
        scanPackage("CSC", uri, name)
    }

    fun clearCscTar() = clearOdinSlot("CSC")

    fun setUserdataTarUri(uri: Uri) {
        val name = DocumentFile.fromSingleUri(context, uri)?.name ?: uri.lastPathSegment.orEmpty()
        _uiState.update { it.copy(userdataTarUri = uri, userdataTarName = "userdata: $name") }
        appendLog("Selected userdata package: $name")
        scanPackage("USERDATA", uri, name)
    }

    fun clearUserdataTar() = clearOdinSlot("USERDATA")

    // Bumped every time a new file is picked for a slot; a scan captures its own number at
    // launch and checks it against this map to tell whether it has been superseded.
    private val scanGeneration = HashMap<String, Int>()

    /** Opens the chosen package in the background: lists every component, matches each one
     *  against this device's PIT (when already connected), and -- for a .tar.md5 -- runs the
     *  same checksum pass real Odin runs before it will touch the device.
     *
     *  Safe to call repeatedly in quick succession (re-picking, picking the wrong file by
     *  mistake, ...): each call supersedes any still-running scan for the same slot, and a
     *  superseded scan's next read throws immediately instead of continuing a now-pointless
     *  multi-GB read in the background -- see [CancellableInputStream]. */
    private fun scanPackage(slot: String, uri: Uri, fileName: String) {
        val myGen = (scanGeneration[slot] ?: 0) + 1
        scanGeneration[slot] = myGen
        fun stale() = scanGeneration[slot] != myGen

        _uiState.update { st ->
            st.copy(
                odinEntries = st.odinEntries - slot,
                odinDeselected = st.odinDeselected.filterNot { it.startsWith("$slot|") }.toSet(),
                odinMd5 = st.odinMd5 - slot,
                odinScanning = st.odinScanning + slot
            )
        }
        val isMd5Package = fileName.endsWith(".md5", ignoreCase = true)
        viewModelScope.launch(Dispatchers.IO) {
            try {
                val pit = odin.pitTable // may be null if the device isn't connected yet; entries just show "unmatched" then
                val entries: List<OdinTarFlasher.PackageEntry> = runCatching {
                    if (isRawImage(uri)) {
                        val size = context.contentResolver.openAssetFileDescriptor(uri, "r")?.use { it.length } ?: 0L
                        val base = fileName.substringAfterLast('/')
                        val part = pit?.findByFileName(base)
                        listOf(
                            OdinTarFlasher.PackageEntry(
                                name = base,
                                label = base.substringBeforeLast('.', base),
                                size = size,
                                pitPartitionId = part?.id,
                                pitPartitionName = part?.name?.ifBlank { part.fileName },
                                pitPartitionSizeBytes = part?.partitionSizeBytes ?: 0L
                            )
                        )
                    } else {
                        context.contentResolver.openInputStream(uri)
                            ?.let { CancellableInputStream(it, ::stale) }
                            ?.use { OdinTarFlasher.listEntries(it, pit) }
                            .orEmpty()
                    }
                }.getOrElse { e ->
                    if (!stale()) appendLog("Could not read the contents of $fileName: ${e.message}")
                    emptyList()
                }
                if (stale()) return@launch

                val md5Result: OdinTarFlasher.Md5CheckResult? = if (isMd5Package) {
                    appendLog("<ODIN> Check MD5.. do not unplug the cable while this runs ($fileName)")
                    runCatching {
                        context.contentResolver.openInputStream(uri)
                            ?.let { CancellableInputStream(it, ::stale) }
                            ?.use { OdinTarFlasher.verifyPackageMd5(it) }
                    }.getOrElse { e ->
                        if (!stale()) appendLog("<ODIN> Could not verify MD5 for $fileName: ${e.message}")
                        null
                    }
                } else null
                if (stale()) return@launch

                _uiState.update { st ->
                    st.copy(
                        odinEntries = st.odinEntries + (slot to entries),
                        odinMd5 = if (md5Result != null) st.odinMd5 + (slot to md5Result) else st.odinMd5
                    )
                }

                if (md5Result != null) {
                    when {
                        !md5Result.hasTrailer ->
                            appendLog("<ODIN> $fileName has no checksum trailer to verify (not a standard .tar.md5).")
                        md5Result.passed ->
                            appendLog("<ODIN> Checking MD5 finished Sucessfully.. (${md5Result.computed})")
                        else -> appendLog(
                            "<ODIN> Odin checksum fails!! expected=${md5Result.expected} " +
                                "computed=${md5Result.computed}. This package is corrupt or was renamed " +
                                "after download -- re-download it before flashing."
                        )
                    }
                }

                if (entries.isEmpty()) {
                    appendLog("$slot package: no components could be listed (it will be flashed as a whole).")
                } else {
                    val matched = entries.count { it.pitPartitionId != null }
                    val mismatched = entries.count { it.sizeMismatch }
                    val matchInfo = if (pit != null) " [$matched/${entries.size} match this device's PIT" +
                        (if (mismatched > 0) ", $mismatched size-mismatch]" else "]") else " [connect the device to verify PIT matches]"
                    appendLog("$slot package contains ${entries.size} component(s)$matchInfo: " + entries.joinToString(", ") { it.label })
                }
            } finally {
                // Only the scan that is still current clears the "scanning" flag -- a
                // superseded one must not clear the flag the newer scan just set.
                if (!stale()) _uiState.update { it.copy(odinScanning = it.odinScanning - slot) }
            }
        }
    }

    private fun clearOdinSlot(slot: String) {
        // Invalidate any scan still running for this slot so it stops hitting storage in the
        // background for a file that no longer applies (see scanPackage / CancellableInputStream).
        scanGeneration[slot] = (scanGeneration[slot] ?: 0) + 1
        _uiState.update { st ->
            val cleared = when (slot) {
                "BL" -> st.copy(blTarUri = null, blTarName = "BL (Bootloader) .tar/.md5: Not Selected")
                "AP" -> st.copy(apTarUri = null, apTarName = "AP (System/Kernel) .tar/.md5: Not Selected")
                "CP" -> st.copy(cpTarUri = null, cpTarName = "CP (Modem) .tar/.md5: Not Selected")
                "CSC" -> st.copy(cscTarUri = null, cscTarName = "CSC .tar/.md5: Not Selected")
                else -> st.copy(userdataTarUri = null, userdataTarName = "userdata.img / .tar: Not Selected")
            }
            cleared.copy(
                odinEntries = cleared.odinEntries - slot,
                odinDeselected = cleared.odinDeselected.filterNot { it.startsWith("$slot|") }.toSet(),
                odinMd5 = cleared.odinMd5 - slot,
                odinScanning = cleared.odinScanning - slot
            )
        }
    }

    /** Tick / untick one component of one package. */
    fun toggleOdinEntry(slot: String, label: String) {
        val key = "$slot|$label"
        _uiState.update {
            it.copy(odinDeselected = if (key in it.odinDeselected) it.odinDeselected - key else it.odinDeselected + key)
        }
    }

    /** Tick / untick every component of one package at once. */
    fun toggleOdinSlot(slot: String) {
        _uiState.update { st ->
            val labels = st.odinEntries[slot].orEmpty().map { "$slot|${it.label}" }
            val allOn = labels.none { it in st.odinDeselected }
            st.copy(odinDeselected = if (allOn) st.odinDeselected + labels else st.odinDeselected - labels.toSet())
        }
    }

    private fun entrySelected(slot: String, label: String): Boolean =
        "$slot|$label" !in _uiState.value.odinDeselected

    private fun shouldFlashFor(slot: String, honorSelection: Boolean): (String) -> Boolean {
        val base = userdataFilterFor(slot)
        return { l -> base(l) && (!honorSelection || entrySelected(slot, l)) }
    }

    fun setSkipSystemFilesInUserdataTar(enabled: Boolean) {
        _uiState.update { it.copy(skipSystemFilesInUserdataTar = enabled) }
        appendLog(
            if (enabled) {
                "USERDATA package filter enabled: system partitions will be skipped."
            } else {
                "USERDATA package filter disabled: every recognized image will be sent."
            }
        )
    }

    fun setAllowSmallUserdata(enabled: Boolean) {
        _uiState.update { it.copy(allowSmallUserdata = enabled) }
        appendLog(
            if (enabled) "Quick format enabled: small userdata.img will be flashed as-is."
            else "Quick format disabled: undersized userdata images are skipped."
        )
    }

    fun setOdinAutoReboot(enabled: Boolean) {
        _uiState.update { it.copy(odinAutoReboot = enabled) }
    }

    /** Sends the ODIN session-close + reboot command, exiting Download Mode
     *  without flashing anything. Connects first if not already connected. */
    fun exitDownloadMode() {
        runTask("Exit Download Mode") {
            openOdinConnectionIfNeeded()
            appendLog("Exiting Download Mode...")
            odin.shutdown(reboot = true)
            transport.close()
            _uiState.update {
                it.copy(
                    odinConnected = false,
                    odinSessionReady = false,
                    odinDeviceDescription = "No Download-Mode Device Detected"
                )
            }
            appendLog("Operation completed successfully.")
        }
    }

    /** Reads MODEL/DID/RAND/TMU_TEMP etc. back from the connected Download-Mode bootloader
     *  (the RAND field is the per-session random key the bootloader hands out at handshake
     *  time; it only shows up here once this has actually been read). Connects first if
     *  needed. Marked experimental in [OdinDeviceInfo.probe] because not every bootloader
     *  replies to the DVIF request, so the interface is always closed and reopened afterwards
     *  to leave the session clean for a normal Odin flash. */
    fun readOdinDeviceInfo() {
        runTask("Reading Download-Mode Device Info") {
            // DVIF only works on a FRESH handle, before the ODIN/LOKE handshake. If a session is
            // already open, close it cleanly first (end-session, no reboot) and reopen the interface.
            if (_uiState.value.odinSessionReady && transport.isConnected) {
                runCatching { odin.shutdown(reboot = false) }
            }
            transport.close()
            _uiState.update { it.copy(odinConnected = false, odinSessionReady = false) }
            openOdinTransportOnly()
            val info = OdinDeviceInfo.probe(transport, ::appendLog)
            publishOdinInfo(info)
            if (info.isEmpty) {
                // No answer: leave the USB handle in a clean state for the normal ODIN session.
                transport.close()
                _uiState.update { it.copy(odinConnected = false, odinSessionReady = false) }
            }
            openOdinConnectionIfNeeded()
        }
    }

    private fun publishOdinInfo(info: OdinDeviceInfo) {
        if (info.isEmpty) return
        _uiState.update { it.copy(odinDeviceInfoText = info.toDisplayText()) }
        val randNote = if (info.rand.isNotEmpty()) "RAND present" else "RAND not reported by this bootloader"
        appendLog("Device info: ${info.fields.size} field(s) read ($randNote).")
        info.fields["MODEL"]?.let { appendLog("Download Mode device model: $it") }
    }

    /** Opens just the USB interface (no ODIN handshake, no PIT) so DVIF can be sent first. */
    private suspend fun openOdinTransportOnly() {
        if (transport.isConnected) return
        val device = transport.findSamsungDownloadModeDevice()
            ?: throw IllegalStateException("No Download-Mode device detected on USB!")
        val opened = transport.requestPermissionAndOpen(device)
        if (!opened) throw IllegalStateException("Could not open USB Download-Mode interface.")
        _uiState.update {
            it.copy(
                odinConnected = true,
                odinDeviceDescription = "Samsung Download Mode (Odin Protocol)",
                usbConnected = false,
                firehoseReady = false
            )
        }
    }

    /** Reads DVIF right after a fresh connect (like Android Utility does) -- best effort, never fails the connect. */
    private suspend fun autoProbeOdinInfo() {
        if (_uiState.value.odinSessionReady || !transport.isConnected) return
        val info = kotlinx.coroutines.withContext(Dispatchers.IO) { OdinDeviceInfo.probe(transport, ::appendLog) }
        publishOdinInfo(info)
    }

    fun connectSamsungDownloadMode() {
        viewModelScope.launch(Dispatchers.IO) {
            val device = transport.findSamsungDownloadModeDevice()
            if (device == null) {
                _uiState.update {
                    it.copy(
                        odinConnected = false,
                        odinSessionReady = false,
                        odinDeviceDescription = "No Download-Mode Device Detected"
                    )
                }
                appendLog("No Samsung Download-Mode device detected on OTG.")
                return@launch
            }

            appendLog("Detected Samsung Download-Mode device (${device.deviceName})")
            val opened = transport.requestPermissionAndOpen(device)
            if (opened) {
                _uiState.update {
                    it.copy(
                        odinConnected = true,
                        odinSessionReady = false,
                        odinDeviceDescription = "Samsung Download Mode (Odin Protocol)",
                        usbConnected = false,
                        firehoseReady = false
                    )
                }
                appendLog("USB connected to Download-Mode device.")
                autoProbeOdinInfo()
            } else {
                appendLog("ERROR: USB permission denied or interface busy.")
            }
        }
    }

    private fun ensureOdinSession() {
        if (!_uiState.value.odinSessionReady) {
            odin.connect()
            _uiState.update { it.copy(odinSessionReady = true) }
        }
    }

    private suspend fun openOdinConnectionIfNeeded() {
        if (!transport.isConnected) {
            val device = transport.findSamsungDownloadModeDevice()
                ?: throw IllegalStateException("No Download-Mode device detected on USB!")
            val opened = transport.requestPermissionAndOpen(device)
            if (!opened) throw IllegalStateException("Could not open USB Download-Mode interface.")
            _uiState.update {
                it.copy(
                    odinConnected = true,
                    odinDeviceDescription = "Samsung Download Mode (Odin Protocol)",
                    usbConnected = false,
                    firehoseReady = false
                )
            }
        }
        ensureOdinSession()
    }

    private fun userdataFilterFor(label: String): (String) -> Boolean = { partitionLabel ->
        if (label != "USERDATA" || !_uiState.value.skipSystemFilesInUserdataTar) {
            true
        } else {
            // A few T505N packages include system-side images in
            // userdata.tar. Never skip userdata itself; skip only
            // well-known system/boot/vendor/product partitions.
            val systemPartitions = setOf(
                "system", "system_ext", "vendor", "product", "odm",
                "vendor_dlkm", "system_dlkm", "odm_dlkm", "boot",
                "vendor_boot", "init_boot", "dtbo", "vbmeta",
                "vbmeta_system", "vbmeta_vendor", "recovery", "super",
                "cache", "metadata"
            )
            partitionLabel.lowercase(Locale.US) !in systemPartitions
        }
    }

    /** True when [uri] is a bare .img (not a tar): no "ustar" magic at offset 257. */
    private fun isRawImage(uri: Uri): Boolean {
        val name = DocumentFile.fromSingleUri(context, uri)?.name.orEmpty().lowercase(Locale.US)
        if (name.endsWith(".tar") || name.endsWith(".md5") || name.endsWith(".tar.md5")) return false
        if (name.endsWith(".img")) return true
        return runCatching {
            context.contentResolver.openInputStream(uri)?.use { ins ->
                val head = ByteArray(262)
                var n = 0
                while (n < head.size) { val r = ins.read(head, n, head.size - n); if (r < 0) break; n += r }
                n < 262 || String(head, 257, 5, Charsets.US_ASCII) != "ustar"
            } ?: false
        }.getOrDefault(false)
    }

    private fun rawImageSize(uri: Uri, pit: OdinPitTable): Long {
        pit.findByFileName("userdata.img")
            ?: throw IllegalStateException("This device's PIT has no userdata.img entry.")
        return context.contentResolver.openAssetFileDescriptor(uri, "r")?.use { it.length }
            ?: throw IllegalStateException("Cannot read the size of the selected image.")
    }

    /** Flashes a bare userdata.img (e.g. the 64 MB quick-format image) to the PIT's userdata partition. */
    private fun flashRawImage(uri: Uri, pit: OdinPitTable) {
        val part = pit.findByFileName("userdata.img")
            ?: throw IllegalStateException("This device's PIT has no userdata.img entry.")
        val size = rawImageSize(uri, pit)
        val reason = OdinTarFlasher.undersizedUserdataReason("userdata", size, part)
        if (reason != null && !_uiState.value.allowSmallUserdata) {
            throw IllegalStateException("Refusing small userdata.img: $reason (enable Quick format to allow it).")
        }
        if (reason != null) appendLog("Quick-format mode: sending small userdata.img ($size bytes) on purpose.")
        appendLog("Flashing raw userdata.img -> PIT '${part.name}' (id=${part.id}, $size bytes)")
        appendLog(
            "USERDATA TRACE: PIT entry id=${part.id} name='${part.name}' fileName='${part.fileName}' " +
                "binType=${part.binType} devType=${part.devType} attribute=${part.attribute} " +
                "wireBlockSize=${part.wireBlockSize} partitionSizeBytes=${part.partitionSizeBytes} " +
                "imageSize=$size quickFormat=${reason != null}"
        )
        val start = System.nanoTime()
        var lastLoggedPct = -1
        try {
            context.contentResolver.openInputStream(uri)?.use { ins ->
                // Normal windowed transfer (same as every other partition) -- a working
                // third-party Odin tool flashes this same file successfully using normal
                // windowing, and on-device testing showed the single-block path
                // (singleSequence=true) getting rejected with "secure check failed"
                // (ack=-5) on the final ack, so it is never forced here anymore.
                odin.flashImage(part, ins, size, singleSequence = false, tolerateFinalAckWarning = (reason != null)) { done, total ->
                    updateProgress(done, total, start)
                    if (total > 0L) {
                        val pct = ((done * 100L) / total).toInt()
                        if (pct >= lastLoggedPct + 10 || done == total) {
                            lastLoggedPct = pct
                            appendLog("USERDATA TRACE: $pct% ($done / $total bytes)")
                        }
                    }
                }
            } ?: throw IllegalStateException("Cannot open userdata image.")
        } catch (e: IOException) {
            val elapsedMs = (System.nanoTime() - start) / 1_000_000
            appendLog(
                "USERDATA FLASH ERROR: write to PIT partition '${part.name.ifBlank { part.fileName }}' " +
                    "(id=${part.id}) failed after ${elapsedMs}ms: ${e.message}. " +
                    "Record this message to decide on a device-specific bypass later."
            )
            throw e
        }
    }

    /**
     * Real ODIN requires the combined size of every partition that will be
     * flashed to be sent once, before the first partition's transfer begins.
     * So every selected package is opened twice: once to sum sizes (matched
     * against this device's own PIT table), then again to actually stream
     * the data.
     */
    private suspend fun flashTarsWithOdin(allSlots: List<Pair<String, Uri>>, honorSelection: Boolean = true) {
        // Drop packages whose components were all un-ticked.
        val slots = allSlots.filter { (slot, _) ->
            val entries = _uiState.value.odinEntries[slot].orEmpty()
            val keep = !honorSelection || entries.isEmpty() || entries.any { entrySelected(slot, it.label) }
            if (!keep) appendLog("Skipping $slot: nothing selected inside it.")
            keep
        }
        if (slots.isEmpty()) throw IllegalStateException("Nothing is selected to flash. Tick at least one component.")

        // Same hard-abort real Odin applies: a package whose checksum already failed is never
        // sent to the device, even partially.
        val failedMd5 = slots.map { it.first }.filter { _uiState.value.odinMd5[it]?.passed == false }
        if (failedMd5.isNotEmpty()) {
            throw IllegalStateException(
                "Odin checksum fails for: ${failedMd5.joinToString(", ")}. Re-download the package(s) before flashing."
            )
        }

        appendLog("<ODIN> SetupConnection..")
        openOdinConnectionIfNeeded()
        val pit = odin.requirePit()
        appendLog("<ODIN> Get PIT for mapping.. ${pit.partitions.size} partitions (cpu_bl_id='${pit.cpuBlId}')")

        appendLog("<ODIN> File analysis.. computing total transfer size against this device's PIT")
        var total = 0L
        for ((label, uri) in slots) {
            context.contentResolver.openInputStream(uri)?.use { sizingStream ->
                total += if (isRawImage(uri)) {
                    rawImageSize(uri, pit)
                } else {
                    OdinTarFlasher.sumFlashableSize(
                        sizingStream, pit, shouldFlashFor(label, honorSelection),
                        allowUndersizedUserdata = _uiState.value.allowSmallUserdata
                    )
                }
            } ?: throw IllegalStateException("Cannot open $label file.")
        }
        if (total <= 0L) {
            throw IllegalStateException(
                "Nothing inside the selected package(s) matches a partition in this device's PIT table."
            )
        }
        appendLog("<ODIN> Firmware update start.. total ${OdinTarFlasher.formatBytes(total)} across ${slots.size} package(s)")
        odin.sendTotalSize(total)

        var partitionStartNs = System.nanoTime()
        var lastPartition = ""
        for ((label, uri) in slots) {
            appendLog("<ODIN> Opening $label package..")
            if (isRawImage(uri)) {
                flashRawImage(uri, pit)
                continue
            }
            context.contentResolver.openInputStream(uri)?.use { tarInput ->
                val flashed = OdinTarFlasher.flashTarStream(
                    tarInput = tarInput,
                    pit = pit,
                    odin = odin,
                    logger = ::appendLog,
                    onPartitionProgress = { partName, done, partTotal ->
                        if (partName != lastPartition) {
                            lastPartition = partName
                            partitionStartNs = System.nanoTime()
                        }
                        updateProgress(done, partTotal, partitionStartNs)
                    },
                    shouldFlash = shouldFlashFor(label, honorSelection),
                    allowUndersizedUserdata = _uiState.value.allowSmallUserdata
                )
                if (flashed.isEmpty()) {
                    appendLog("WARN: No recognizable/matching partition images found inside the $label package.")
                }
            } ?: throw IllegalStateException("Cannot open $label file.")
        }
    }

    fun runOdinFlashSequence() {
        runTask("Samsung Odin Flash") {
            requireOperationAuthorized("flash_odin")
            val slots = listOf(
                "BL" to _uiState.value.blTarUri,
                "AP" to _uiState.value.apTarUri,
                "CP" to _uiState.value.cpTarUri,
                "CSC" to _uiState.value.cscTarUri,
                "USERDATA" to _uiState.value.userdataTarUri
            ).filter { it.second != null }.map { it.first to it.second!! }

            if (slots.isEmpty()) {
                throw IllegalStateException("No .tar files selected. Pick at least one of BL/AP/CP/CSC/USERDATA.")
            }

            appendLog("<ODIN> Odin engine starting.. ${slots.size} package(s) selected")
            flashTarsWithOdin(slots)

            appendLog("<ODIN> RQT_CLOSE !!  RES OK !!  All threads completed. (succeed ${slots.size} / failed 0)")
            odin.shutdown(reboot = _uiState.value.odinAutoReboot)
            transport.close()
            _uiState.update {
                it.copy(
                    odinConnected = false,
                    odinSessionReady = false,
                    odinDeviceDescription = "No Download-Mode Device Detected"
                )
            }
        }
    }

    /**
     * One-tap "Format T505N" for a Samsung tablet in Download Mode: flashes ONLY the
     * userdata image from the selected userdata.tar / userdata.img, then closes the
     * session and reboots so Android recreates the data partition.
     */
    fun formatT505N() {
        runTask("Format T505N (Download Mode)") {
            requireOperationAuthorized("format_userdata")
            val uri = _uiState.value.userdataTarUri
                ?: throw IllegalStateException("Select the userdata.tar / userdata.img first.")

            // Safety: never let a package with extra system images touch anything but userdata.
            _uiState.update { it.copy(skipSystemFilesInUserdataTar = true) }

            appendLog("=== Formatting: ${_uiState.value.userdataTarName} ===")
            flashTarsWithOdin(listOf("USERDATA" to uri), honorSelection = false)

            odin.shutdown(reboot = true)
            transport.close()
            _uiState.update {
                it.copy(
                    odinConnected = false,
                    odinSessionReady = false,
                    odinDeviceDescription = "No Download-Mode Device Detected"
                )
            }
            appendLog("Format finished. The tablet is rebooting; the first boot can take a few minutes.")
        }
    }

    /** T505N tab: the user just picked the userdata file, so select it and format right away. */
    fun formatT505NWithUri(uri: Uri) {
        setUserdataTarUri(uri)
        formatT505N()
    }

    /**
     * "Test eMMC Write": finds out WHY an eMMC ignores writes in EDL. Reads storage info, then runs the
     * one-sector invert/read-back/restore probe on a disposable sector (userdata) with several loader
     * "dialects" (ZLP on/off, payload size, minimal vs full <program> attributes).
     */
    fun diagnoseStorageWrite() {
        runTask("Testing storage write") {
            check(_uiState.value.firehoseReady) { "Start Firehose first (Upload Loader + Read GPT)." }
            val parts = _uiState.value.partitions
            val target = parts.firstOrNull { it.name.equals("userdata", true) }
                ?: parts.firstOrNull { it.name.equals("cache", true) }
                ?: throw IllegalStateException("No userdata/cache partition in the GPT to test on. Read the GPT first.")
            val sector = target.firstLba + 2048L.coerceAtMost(target.numSectors / 2)
            appendLog("Write test on '${target.name}' LUN ${target.lun} sector $sector (original data is restored).")

            firehose.getStorageInfo(target.lun)

            data class Dialect(val name: String, val payload: Int, val zlp: Boolean, val full: Boolean, val skipStorageInit: Boolean = false)
            val dialects = listOf(
                Dialect("default (ZLP, 64K, minimal)", 65536, true, false),
                Dialect("ZLP, 16K, minimal", 16384, true, false),
                Dialect("no-ZLP, 16K, minimal", 16384, false, false),
                Dialect("ZLP, 16K, full attributes", 16384, true, true),
                Dialect("no-ZLP, 4K, full attributes", 4096, false, true),
                // Some Samsung-signed loaders reject/ignore the very first <program> after <configure>
                // unless storage init is explicitly skipped (it was already done by the loader itself on boot).
                Dialect("no-ZLP, 16K, full attrs, SkipStorageInit", 16384, false, true, skipStorageInit = true)
            )
            val storage = _uiState.value.selectedStorage
            var anyWorks = false
            var hung = false
            val verdicts = mutableListOf<FirehoseProtocol.WriteVerdict>()
            for (d in dialects) {
                val cfg = firehose.reconfigure(storage, d.payload, d.zlp, d.skipStorageInit)
                if (cfg.verdict == FirehoseProtocol.ReconfigureVerdict.HUNG) {
                    hung = true
                    appendLog(
                        "[${d.name}] <configure> got no reply at all (${cfg.detail}) -- the loader is already wedged " +
                            "from an earlier command in this session. Sending more commands now would only make it " +
                            "worse, so the remaining dialects are skipped. Unplug/replug and power-cycle the device " +
                            "before trying again."
                    )
                    break
                }
                if (cfg.verdict == FirehoseProtocol.ReconfigureVerdict.NAKED) {
                    appendLog("[${d.name}] loader refused <configure>; skipped.")
                    continue
                }
                val r = firehose.writeSelfTest(target.lun, sector, d.full)
                verdicts += r.verdict
                appendLog("[${d.name}] -> ${r.verdict}: ${r.detail}")
                if (r.verdict == FirehoseProtocol.WriteVerdict.WRITES_WORK) { anyWorks = true; break }
                if (r.verdict == FirehoseProtocol.WriteVerdict.HUNG) {
                    hung = true
                    appendLog(
                        "The loader stopped responding after this write attempt -- sending it more commands " +
                            "would only make things worse, so the remaining dialects are skipped."
                    )
                    break
                }
            }
            appendLog(
                when {
                    anyWorks -> "RESULT: writes work with the dialect above. Flash using it (the app keeps it configured)."
                    hung && verdicts.isEmpty() ->
                        "RESULT: the loader stopped answering <configure> itself, before any write was even attempted " +
                            "in this run -- it was already wedged from something earlier in this session (e.g. a previous " +
                            "manual erase/program attempt). This is why the test 'takes forever': every remaining dialect " +
                            "would also wait out its timeout for nothing. Power-cycle the tablet (unplug, hold Power+Vol " +
                            "Down ~10s) and re-enter the loader fresh, then run this test again as the FIRST command you " +
                            "send -- don't read/erase/program anything before it."
                    hung ->
                        "RESULT: the loader/controller stopped answering the moment a real write command was sent " +
                            "(the GPT still reads fine, only writes freeze it). That is a hardware-level symptom, not a " +
                            "protocol or loader-choice problem: either the eMMC itself has failed/is dying, or it is " +
                            "latched into a write-protected state the chip enforces at the bus level before the loader " +
                            "even gets a chance to answer. Trying another .elf load
