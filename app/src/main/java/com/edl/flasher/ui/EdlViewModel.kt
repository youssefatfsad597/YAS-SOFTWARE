package com.edl.flasher.ui

import android.app.Application
import android.hardware.usb.UsbDevice
import android.net.Uri
import android.provider.OpenableColumns
import androidx.documentfile.provider.DocumentFile
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.edl.flasher.protocol.*
// MtkPartition is declared NESTED inside MtkDaXml (protocol/MtkDaXml.kt); without this
// import the x135g state fields fail to compile with "Unresolved reference: MtkPartition".
import com.edl.flasher.protocol.MtkDaXml.MtkPartition
import com.edl.flasher.auth.LicenseService
import com.edl.flasher.auth.SensitiveOperationGate
import android.content.Context
import android.hardware.usb.UsbConstants
import android.hardware.usb.UsbManager
import com.edl.flasher.usb.MtpDeviceInfoReader
import com.edl.flasher.usb.MtkUsbTransport
import com.edl.flasher.usb.UsbAccessoryPopup
import com.edl.flasher.usb.AtCommandTransport
import com.edl.flasher.usb.EdlUsbTransport
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.text.SimpleDateFormat
import java.util.*
import java.util.concurrent.atomic.AtomicBoolean

/** Read GPT tab: which Firehose loader to upload.
 *  X216B / T505N = bundled in the APK (no file picker needed); MANUAL = user-picked file. */
enum class GptLoaderChoice { X216B, T505N, MANUAL }

/** Result of the X135G DA-file v6 gate: the tool ONLY accepts MTK All-In-One DA v6
 *  (XML mode) -- legacy agents would need the SEND_DA1 / SEND_DA2 / "setup da environment"
 *  / DA-extensions flow, which is not implemented here. Shown as a dialog in the tab. */
data class DaDialog(val accepted: Boolean, val message: String)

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
    // X135G tab (MTK BROM / Preloader). x135gInfoText carries the human-readable identity
    // (HW code, mode, security flags, MEID); the partition list comes from the XML DA's
    // READ-PARTITION-TABLE and stays on screen until the next connect replaces it.
    val x135gConnected: Boolean = false,
    val x135gDaReady: Boolean = false,
    val x135gInfoText: String = "",
    val x135gHwCode: Int = 0,
    val x135gPartitions: List<MtkPartition> = emptyList(),
    val x135gSelectedPartition: String = "",
    // Multi-select checkboxes for the Partitions list (Erase Selected / Backup Selected).
    // Independent of x135gSelectedPartition, which stays the single "tap a row" target
    // that Read-to-file / Write-image use (those two need exactly one source/destination).
    val x135gSelectedPartitions: Set<String> = emptySet(),
    val x135gDaUri: Uri? = null,
    val x135gDaName: String = "DA File (v6 XML): Not Selected",
    // Result of validating the picked DA file (v6-only gate) -- rendered as a dialog.
    val x135gDaDialog: DaDialog? = null,
    val x135gAuthUri: Uri? = null,
    val x135gAuthName: String = "Auth File (optional): Not Selected",
    // SLA bypass + manual preloader (mtkclient-style): bypass skips the proactive 0xE3
    // challenge and lets SEND_DA's own SLA retry handle it; a preloader file boots the
    // device's own agent first so an unsigned DA is accepted (SLA/DAA bypass path).
    val x135gPreloaderUri: Uri? = null,
    val x135gPreloaderName: String = "Preloader File (optional): Not Selected",
    val x135gSlaBypass: Boolean = false,
    // Manual GPT-recovery input (Gate 2): an Android_scatter.txt for the SAME model, used
    // only to cross-check / later reconstruct the partition layout when the device's own
    // primary+backup GPT are both gone. Read-only input -- loading it writes nothing by
    // itself. x135gScatterInfoText carries the parse summary + the device cross-check.
    val x135gScatterUri: Uri? = null,
    val x135gScatterName: String = "Scatter File (manual GPT recovery, optional): Not Selected",
    val x135gScatterInfoText: String = "",
    val x135gScatterPartitions: List<MtkPartition> = emptyList(),
    // Gate 0 -- "Use EMI preloader from device": connection mode ("device" | "file"), the
    // BROM-fallback dialog, and the device preloader cached by "Save EMI preloader".
    val x135gEmiMode: String = "device",
    val x135gEmiDialog: DaDialog? = null,
    val x135gEmiSavedPath: String = "",
    val x135gEmiInfoText: String = "",
    // Gate 4 -- parsed bootloader_message of misc (BCB tab display).
    val x135gBcbInfo: BcbInfo? = null,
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
    // Time of the LAST successful device-info read (any mode: MTP, ADB, EDL HWID, Odin).
    // The Device Identity panel shows it so the user can tell when the numbers were read.
    // Read info is kept on screen until a NEW read replaces it -- unplugging the cable or
    // switching USB modes does NOT clear it anymore (it just stays, marked with this time).
    val infoSavedAt: String = "",
    val adbShellOutput: String = "",
    val isBusy: Boolean = false,
    val currentTask: String = "Ready",
    val progress: Float = 0f,
    val transferSpeedMbps: Double = 0.0,
    // Boot header line: always the real build version (YasVersion.short), never a stale
    // hardcoded string -- previously this printed "v4.4" while the build was v4.9.x.
    val logs: List<String> = listOf("YAS SOFTWARE v${YasVersion.short}  \u00B7  EDL / Odin / ADB")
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
    // X135G (MTK BROM / Preloader) stack: separate transport + protocol pair so an MTK
    // session can never disturb the EDL / Odin handle. USB permission requests are routed
    // through the shared EdlUsbTransport path (one dialog system-wide).
    private val mtkTransport = MtkUsbTransport(context) { dev -> transport.ensurePermission(dev) }
    private val mtkBrom = MtkBromProtocol(mtkTransport, ::appendLog)
    @Volatile private var mtkDa: MtkDaXml? = null
    @Volatile private var mtkDaFile: MtkDaFile? = null
    @Volatile private var mtkDaRaw: ByteArray? = null
    @Volatile private var mtkPartitions: List<MtkPartition> = emptyList()
    /** Android build props captured at connect -- Gate 3 MDM profile lookup needs the model. */
    private var mtkLastProps: Map<String, String> = emptyMap()
    @Volatile private var quietInfoRead = false
    // quietInfoRead keeps the ADB identity read silent (never logs "ADB connected: ...",
    // etc.). Outside of info reads the messages -- the "tap Allow" guidance included --
    // always reach the console; retry-loop spam is silenced at the source via
    // adbClient.quietDiscovery instead of muting everything.
    private val adbClient = AdbClient(context) { msg -> if (!quietInfoRead) appendLog(msg) }
    // v4.3 console Stop button: the Job of the currently running task + the flag its
    // catch/finally consult to tell "stopped by the user" apart from a real failure.
    private var currentTaskJob: Job? = null
    private val stopRequested = AtomicBoolean(false)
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
                // X135G: the XML DA session dies with the cable (connection state only --
                // the last-read identity text stays visible per the persistence policy).
                x135gConnected = false,
                x135gDaReady = false,
                deviceDescription = "Device disconnected",
                odinDeviceDescription = "Device disconnected"
            )
        }
        runCatching {
            mtkTransport.close()
            mtkDa = null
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
        // Keep one identity line after a clear so the console never renders fully blank
        // and always states the exact build it is running.
        _uiState.update {
            it.copy(logs = listOf("[${timeFormat.format(Date())}] YAS SOFTWARE v${YasVersion.short} -- log cleared"))
        }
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
    /** Opens and handshakes an already-BROM-enumerated device, if one is on the bus. Used by
     *  both [t509ForceBrom] and the automatic-detection path in [handleNewUsbDevice] -- a T509
     *  that was already in BROM mode when it got plugged in (or that re-enumerates as BROM on
     *  its own) used to only get a generic "Recognized: ..." log line with nothing actually
     *  opened/handshaked, so t509BromConnected stayed false and every BROM button (especially
     *  Exit BROM, which checks that flag) silently did nothing until some OTHER button
     *  happened to call this first. */
    private suspend fun tryOpenBrom(): Boolean {
        val bromDevice = transport.findSprdBromDevice() ?: return false
        val opened = transport.requestPermissionAndOpen(bromDevice)
        if (!opened) return false
        try {
            sprdFdl.connect()
        } catch (e: Exception) {
            // Every caller of tryOpenBrom() polls it in a loop (t509ForceBrom repeats it up
            // to 55x while waiting for the device to re-enumerate) and treats a plain "false"
            // return as "not ready yet, keep polling" -- a handshake attempt made right after
            // the device switches mode is EXPECTED to fail a few times before USB settles.
            // Previously connect()'s exception propagated straight out of tryOpenBrom()
            // uncaught, which aborted the whole repeat{} loop on the very first transient
            // failure instead of letting it keep polling. Also close the transport here
            // (instead of leaving it open) so the next poll iteration's
            // requestPermissionAndOpen() starts from a clean interface rather than one this
            // failed attempt already claimed.
            sprdFdl.resetSession()
            runCatching { transport.close() }
            return false
        }
        _uiState.update { it.copy(t509BromConnected = true, usbConnected = true, deviceDescription = "Unisoc BROM") }
        appendLog("Device is in BROM mode and handshaked.")
        return true
    }

    /** Forces the NEXT T509 operation to start completely fresh (re-detect the device,
     *  re-open USB, re-handshake from zero) instead of trusting whatever t509BromConnected
     *  says. This is called whenever a T509 operation fails partway through FDL1/FDL2/a
     *  partition write, because leaving t509BromConnected = true after that point let the
     *  next button press skip re-opening the device entirely and try to talk FDL1 straight
     *  into a session whose real state is now unknown (FDL2 may have halted after an
     *  OPERATION_FAILED, or the device may have silently dropped off USB) -- this was
     *  confirmed as the actual cause of a "no response within 1500ms" failure on an Exit
     *  BROM run that came right after an earlier FRP + MDM run had already failed. */
    private fun t509ResetSessionAfterFailure() {
        runCatching { sprdFdl.resetSession() }
        runCatching { transport.close() }
        _uiState.update { it.copy(t509BromConnected = false, usbConnected = false) }
    }

    fun t509ForceBrom() {
        runTask("T509 Force BROM") {
            if (tryOpenBrom()) return@runTask

            // Diag kick first (reference SpdMode.ForceBromAsync step 2): if the tablet is
            // enumerating with a Unisoc Diag port (1782:4D01), the auth + FRACTAL + HDLC
            // autodloader kick is the strongest switch. This whole path was missing here --
            // the old flow only ever talked to the Samsung modem (MTP) AT port, so a device
            // showing a Diag port had no kick route at all.
            val usbManager = context.getSystemService(Context.USB_SERVICE) as UsbManager
            val diagDevices = usbManager.deviceList.values
                .filter { it.vendorId == 0x1782 && it.productId == 0x4D01 }
            if (diagDevices.isNotEmpty()) {
                AtCommandTransport(context).use { at ->
                    for (diag in diagDevices) {
                        val kicked = runCatching { at.kickDiagToBrom(diag) { m -> appendLog(m) } }
                            .getOrElse { e -> appendLog("Could not communicate with the Diag port."); false }
                        if (kicked) {
                            // The reference polls for the BROM port after its kick; 6s covers
                            // the normal re-enumeration window before falling through to the
                            // modem-AT sequence below.
                            repeat(24) {
                                kotlinx.coroutines.delay(250)
                                if (tryOpenBrom()) return@runTask
                            }
                        }
                    }
                }
            }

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

            // The old window was 12 x 150ms (1.8s) -- too short: units whose USB
            // re-enumeration takes 3-5s got a false "did not re-enumerate" failure. The
            // reference polls the BROM port for up to 30s after the switch request; 7.5s
            // here covers the real-world window without feeling stuck.
            repeat(30) {
                kotlinx.coroutines.delay(250)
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
     *  hardware key combo) before this button can do anything. As of this revision the
     *  device STAYS in BROM afterwards (the reference engine's Fix Handshake uses
     *  T509BootTarget.Brom: "the device stays available for the next operation") --
     *  rebooting it out here (the old behavior) forced another BROM entry before every
     *  follow-up action. */
    fun t509FixHandshake() {
        runTask("T509 Fix Handshake") { try {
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
                // Per docs/T509_ENGINE.md: "No partition is written in this flow" -- Fix
                // Handshake stops at CHECK_BAUD + CONNECT against FDL1 and must NOT continue
                // on into loading FDL2, which t509EnterBromAndLoadFdl() always does. That's
                // an unnecessary extra ~5s settle plus another failure point that could keep
                // a simple handshake repair from succeeding, for a step this flow doesn't need.
                t509EnterBromAndLoadFdl1(fdl1Slug = T509_FIX_SLUG)
                appendLog("Handshake repaired, FDL1 running.")
            } else {
                appendLog("T509_Fix.bin not staged on the server -- stopped at the raw BROM handshake.")
            }

            // Per the reference engine's Fix Handshake flow (T509BootTarget.Brom): NO reset at
            // the end -- the device stays in BROM/FDL1 so it remains available for the next
            // operation ("FRP + MDM" / "Exit BROM" can use the session as-is; "Force BROM" is
            // not needed again). The old reboot here discarded a working, repaired session and
            // forced a second BROM entry before every follow-up.
            appendLog("Handshake repair complete. Device stays in BROM, ready for the next operation.")
        } catch (e: Exception) { t509ResetSessionAfterFailure(); throw e } }
    }

    /** Opens BROM (if not already open) and brings up FDL1 only, matching the real captured
     *  T509 chain up through "CHECK_BAUD + CONNECT" against the running FDL1: if a
     *  recovery-stub payload is staged on the server, FDL1 is started THROUGH the stub (see
     *  [SprdFdlProtocol.uploadFdl1WithRecoveryStub] -- upload FDL1, upload the stub with no
     *  END_DATA, one EXEC_DATA runs the stub which bypasses BROM's signature check and jumps
     *  into FDL1). Otherwise falls back to the plain load-and-run shape, for a BROM build
     *  that accepts a signed FDL1 directly. Does NOT load FDL2 and writes no partition --
     *  see [t509EnterBromAndLoadFdl] for the full chain used by actions that do.
     *
     *  [fdl1Slug] lets [t509FixHandshake] and [t509ExitBrom]'s splloader-missing fallback
     *  substitute T509_Fix.bin in FDL1's own 0x5500 slot -- per docs/T509_ENGINE.md, that
     *  capture is "preferred for handshake repair". */
    /** Closes the stale BROM transport, waits up to [waitMs] for the device to re-appear
     *  with the same SPRD BROM VID/PID (it re-enumerates after FDL1 EXEC), then opens it.
     *  Called as the [SprdFdlProtocol.uploadFdl1WithRecoveryStub] `reopen` lambda so the
     *  protocol layer can hand back a live connection for the post-FDL1 reconnect. */
    private suspend fun reopenBromDeviceAfterFdl1Exec() {
        transport.close()
        appendLog("Waiting for the device to re-appear as FDL1...")
        // Poll for up to 20 s in 500ms steps -- FDL1 takes 10-15 s to initialize DRAM
        // and USB; the extra 5 s is margin for slow units.
        val deadline = System.currentTimeMillis() + 20_000L
        var dev: android.hardware.usb.UsbDevice? = null
        while (dev == null && System.currentTimeMillis() < deadline) {
            dev = transport.findSprdBromDevice()
            if (dev == null) kotlinx.coroutines.delay(500)
        }
        if (dev == null) {
            // The handle was already closed above, so "reconnect on the existing handle"
            // is impossible -- re-open whatever Unisoc device is still on the bus (the
            // unit simply never re-enumerated), otherwise the next CONNECT is guaranteed
            // to fail on a closed transport.
            val stillThere = transport.findSprdBromDevice()
            if (stillThere != null && transport.requestPermissionAndOpen(stillThere)) {
                appendLog("Device never re-enumerated -- reopened the existing Unisoc port instead.")
            } else {
                appendLog("Device did not re-appear within 20 s and no Unisoc port is open -- reconnect will fail.")
            }
            return
        }
        val opened = transport.requestPermissionAndOpen(dev)
        if (!opened) appendLog("WARNING: could not reopen the device after FDL1 exec -- reconnect may fail.")
        else appendLog("Device reopened for FDL1 session.")
    }

    private suspend fun t509EnterBromAndLoadFdl1(fdl1Slug: String = T509_FDL1_SLUG) {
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
                stubAddr = T509_SIG_BYPASS_ADDR,
                reopen = { runBlocking { reopenBromDeviceAfterFdl1Exec() } }
            )
        } else {
            sprdFdl.uploadFdl1(
                bytes = remoteFirmwareBytes(fdl1Slug),
                reopen = { runBlocking { reopenBromDeviceAfterFdl1Exec() } }
            )
        }
    }

    /** Opens BROM (if not already open) and brings up FDL1 -> FDL2, matching the real
     *  captured T509 chain. Shared by [t509ExitBrom] and [t509FormatFrp] so both go through
     *  BROM and load the full chain the same way -- both of those write a partition
     *  afterwards, which needs FDL2 running. [t509FixHandshake] only needs the raw
     *  handshake repaired, not a partition write, so it calls [t509EnterBromAndLoadFdl1]
     *  directly instead and stops there, per docs/T509_ENGINE.md's "Fix Handshake" flow:
     *  "No partition is written in this flow."
     *
     *  [fdl1Slug] is forwarded to [t509EnterBromAndLoadFdl1]. */
    private suspend fun t509EnterBromAndLoadFdl(fdl1Slug: String = T509_FDL1_SLUG) {
        t509EnterBromAndLoadFdl1(fdl1Slug)
        appendLog("=== Loading FDL2 ===")
        sprdFdl.uploadFdl2(remoteFirmwareBytes(T509_FDL2_SLUG))
    }

    /** Leaves BROM mode the way github.com/SM-T509/Unisoc_T618_Source's "Exit BROM (No
     *  Format)" actually does it: load FDL1/FDL2, write splloader.bin (this is what
     *  recovers a device that is stuck looping back into BROM because its bootloader is
     *  missing/corrupt -- a bare reset only works if splloader is already fine), then
     *  reset. No partition other than splloader is touched; userdata is never erased.
     *
     *  Falls back to writing T509_Fix.bin AS the splloader partition's content (not as an FDL1
     *  substitute -- that is a different role for the same file name, used only by
     *  [t509FixHandshake]) when splloader.bin itself is not staged on the server yet, per
     *  docs/T509_ENGINE.md's "Exit BROM (No Format)" section -- since a bare reset does nothing
     *  for a device stuck in BROM specifically because its bootloader is corrupt. Only if
     *  NEITHER file is staged does this fall all the way back to a bare BSL reset (the old
     *  behavior), which at least still works for a device that is in BROM for a reason OTHER
     *  than a broken splloader/bootloader. */
    fun t509ExitBrom() {
        runTask("T509 Exit BROM") { try {
            if (!_uiState.value.t509BromConnected && transport.findSprdBromDevice() == null) {
                appendLog("Not in BROM mode -- nothing to exit.")
                return@runTask
            }

            // writePartitionByName("splloader", ...) below flashes the bootloader -- every
            // other function in this file that flashes/erases protected state calls
            // requireOperationAuthorized FIRST (see its own doc comment). This one didn't,
            // which let a splloader write bypass the server-side ban/kill-switch/tamper
            // check that every sibling T509 operation (Force BROM aside) already enforces.
            requireOperationAuthorized("flash_splloader_t509")

            val hasSplloader = try {
                RemoteFirmware.catalog(context, licenseService).any { it.slug == T509_SPLLOADER_SLUG }
            } catch (_: Exception) {
                false
            }

            // Per docs/T509_ENGINE.md's "Exit BROM (No Format)" section (FlashSplloaderOnly):
            // whichever file is resolved here -- splloader.bin, or the T509_Fix.bin fallback --
            // the engine ALWAYS starts a normal FDL session (real fdl1-dl.bin -> FDL2) and
            // writes that file's bytes to the splloader PARTITION. T509_Fix.bin's role here is
            // only as substitute splloader *content* (a captured known-good image) -- it is a
            // completely different use of the same file name from t509FixHandshake's role for
            // it, where T509_Fix.bin is instead loaded into FDL1's own 0x5500 RAM slot and no
            // partition is written at all. A previous version of this function conflated the
            // two: it tried to use T509_Fix.bin as an FDL1 substitute here too, which is not
            // what the reference engine does and would either fail outright or silently skip
            // the partition write a device stuck in BROM over a broken bootloader actually needs.
            val fixSlug = if (!hasSplloader) {
                try {
                    if (RemoteFirmware.catalog(context, licenseService).any { it.slug == T509_FIX_SLUG }) T509_FIX_SLUG else null
                } catch (_: Exception) {
                    null
                }
            } else null
            val splloaderSlug = if (hasSplloader) T509_SPLLOADER_SLUG else fixSlug

            if (splloaderSlug != null) {
                if (!hasSplloader) {
                    appendLog("splloader.bin is not staged -- using T509_Fix.bin as the splloader image instead.")
                }
                t509EnterBromAndLoadFdl()
                appendLog("=== Writing splloader ===")
                sprdFdl.writePartitionByName("splloader", remoteFirmwareBytes(splloaderSlug))
            } else {
                appendLog("Neither splloader.bin nor T509_Fix.bin is staged on the server -- sending a bare reset instead.")
                appendLog("This only brings the device back if it was not stuck in BROM because of a broken bootloader.")
            }

            appendLog("=== Rebooting ===")
            sprdFdl.reset()
            sprdFdl.resetSession()
            transport.close()
            _uiState.update { it.copy(t509BromConnected = false, usbConnected = false, deviceDescription = "") }
            appendLog("Device released from BROM. It should reboot into its regular bootloader/Android.")
        } catch (e: Exception) { t509ResetSessionAfterFailure(); throw e } }
    }

    /** "FRP + MDM": matches github.com/SM-T509/Unisoc_T618_Source's actual flow exactly --
     *  it writes misc, persistent, sec_efs and splloader with fixed images in one verified
     *  FDL session. It does NOT erase userdata (the previous version of this function did;
     *  that was a mismatch against the reference project this is meant to match, and far
     *  more destructive than what "FRP + MDM" is actually supposed to do). This is still
     *  destructive to those four partitions specifically -- keep [requireOperationAuthorized]
     *  in front of it. */
    fun t509FormatFrp() {
        runTask("T509 FRP + MDM") { try {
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
        } catch (e: Exception) { t509ResetSessionAfterFailure(); throw e } }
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

            if (_uiState.value.isBusy) return
            for (dev in devices) {
                if (dev.deviceName in knownUsb) continue
                knownUsb.add(dev.deviceName)
                handleNewUsbDevice(dev)
                publishUsbHeader(transport.listDevices())
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // v4.4: scanUsbNow is launched bare from scanUsb / connectUsb / onUsbDetached --
            // an unexpected throw (USB stack hiccup) used to reach the default handler and
            // kill the whole process. Log it instead.
            appendLog("ERROR: USB scan failed: ${e.message ?: e.javaClass.simpleName}")
        } finally {
            scanMutex.unlock()
        }
    }

    // NOTE (persistence policy change): the old syncIdentityWithBus() wiped mtpInfoText /
    // adbInfoText / infoImei / infoSerial / deviceInfo / odinDeviceInfoText as soon as the
    // device left that USB mode -- so every cable unplug erased the identity the user had
    // just read. That was wrong: the Device Identity panel now KEEPS the last read info
    // (with its infoSavedAt timestamp) until a NEW read replaces it, exactly like desktop
    // tools behave. Only the live connection badges (EDL / Odin / ADB / BROM) still turn
    // off when the cable is removed -- see onUsbDetached().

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

            dev.vendorId == EdlUsbTransport.SPRD_BROM_VID && dev.productId in EdlUsbTransport.SPRD_BROM_PIDS -> {
                if (_uiState.value.t509BromConnected) return
                if (!tryOpenBrom()) appendLog("Recognized: ${describeUsb(dev)}")
            }

            dev.vendorId == MtkUsbTransport.MTK_VID -> {
                // MediaTek BROM / Preloader (X135G tab): the handshake is timing-sensitive,
                // so it stays user-initiated. Just announce it.
                val kind = when (dev.productId) {
                    MtkUsbTransport.BROM_PID -> "MTK BROM"
                    in MtkUsbTransport.PRELOADER_PIDS -> "MTK Preloader"
                    in MtkUsbTransport.DA_PIDS -> "MTK DA"
                    else -> "MTK USB Port"
                }
                appendLog("$kind device connected (X135G tab): open the X135G tab and press Connect.")
                _uiState.update { it.copy(x135gInfoText = if (it.x135gInfoText.isBlank()) "$kind detected" else it.x135gInfoText) }
            }

            else -> {
                appendLog("Recognized: ${describeUsb(dev)}")
                // Read the identity automatically while connecting: no button press needed.
                maybeAutoReadInfo(dev)
            }
        }
    }

    /** Auto "Read Info": the moment a phone/tablet is attached in a mode this app can read
     *  (MTP / File Transfer, a modem-port mode, or pure ADB), read its identity in the
     *  background so SN / IMEI / model are already on screen without any button press.
     *  The result lands in the Device Identity panel and stays there even after the cable
     *  is unplugged (until the next read). Skipped while another task runs and for devices
     *  with nothing readable (random USB sticks, the AOA accessory re-enumeration after
     *  "Open Browser", chargers...). */
    private fun maybeAutoReadInfo(dev: UsbDevice) {
        if (_uiState.value.isBusy) return
        // The phone re-enumerates as an Android Open Accessory (Google VID) right after the
        // "Open Browser" popup: not a real device, never auto-read it.
        if (dev.vendorId == 0x18D1 && (dev.productId == 0x2D00 || dev.productId == 0x2D01)) return
        // MediaTek BROM / Preloader ports: handled by the X135G tab's Connect button --
        // the identity read here would fire useless AT/MTP attempts at the boot ROM.
        if (dev.vendorId == MtkUsbTransport.MTK_VID) return
        var hasMtp = false
        var hasModem = false
        var hasAdb = false
        for (i in 0 until dev.interfaceCount) {
            val itf = dev.getInterface(i)
            if (itf.interfaceClass == 6 || (itf.interfaceClass == 0xFF && itf.interfaceSubclass == 0xFF)) hasMtp = true
            if (itf.interfaceClass == UsbConstants.USB_CLASS_COMM || itf.interfaceClass == UsbConstants.USB_CLASS_CDC_DATA) hasModem = true
            if (itf.interfaceClass == 0xFF && itf.interfaceSubclass == 0x42 && itf.interfaceProtocol == 0x01) hasAdb = true
        }
        when {
            hasMtp || hasModem -> runTask("Auto Read Info (on connect)", skipServerCheck = true) {
                // The MTP / modem stack needs a moment after enumeration (same reason the
                // manual read waits after the permission grant); without this the first
                // auto-read comes back half-empty. This is longer than the old 700ms: a
                // manual "Read Info" press naturally happens a second or two after the
                // cable goes in (the user has to notice the device, open the tab, tap the
                // button), by which point the modem port is already warm -- the silent
                // auto-read fires right on the enumeration event, so it needs its own
                // extra settle time to see the same thing "Read Info" sees (IMEI included).
                delay(1500)
                performFullDeviceInfoRead()
            }
            hasAdb -> runTask("Auto Read Info (on connect)", skipServerCheck = true) {
                delay(700)
                // Silent on-connect read: never pop the USB-debugging permission dialog here.
                // If this device was already authorized earlier, the read still succeeds
                // instantly; otherwise it just waits for the user to press "Read ADB Info".
                readAdbInfoInternal(allowPermissionPrompt = false)
            }
        }
    }

    fun readSaharaDeviceInfo() {
        runTask("Reading Sahara Chip Info") {
            val info = sahara.probeDeviceInfo()
            if (info != null) {
                _uiState.update { it.copy(deviceInfo = info, infoSavedAt = timeFormat.format(Date())) }
            }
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
    } catch (e: java.net.UnknownHostException) {
        // This is the device running the app having no internet connection right now (DNS
        // lookup failed), not a server-side or protocol error -- the raw exception message
        // ("Unable to resolve host...") is confusing and not actionable as shown.
        throw IllegalStateException("لا يوجد اتصال بالإنترنت في الجهاز اللي شغال عليه التطبيق. تأكد من الاتصال وأعد المحاولة.")
    }

    private suspend fun remoteFirmwareStream(slug: String): InputStream = try {
        RemoteFirmware.openStream(context, licenseService, slug)
    } catch (e: RemoteFirmware.DownloadDenied) {
        throw IllegalStateException("رفض الخادم تحميل الملف ($slug): ${e.status}")
    } catch (e: java.net.UnknownHostException) {
        throw IllegalStateException("لا يوجد اتصال بالإنترنت في الجهاز اللي شغال عليه التطبيق. تأكد من الاتصال وأعد المحاولة.")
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

    /** Odin tab: "Clear All" -- empties every package slot (BL/AP/CP/CSC/USERDATA) in one tap.
     *  Each slot goes through the same clearOdinSlot() path as its individual Clear button, so
     *  any background scan for it is cancelled (scanGeneration bump) and its component list,
     *  ticks and md5 state are dropped together with the Uri. */
    fun clearAllOdinSlots() {
        for (slot in listOf("BL", "AP", "CP", "CSC", "USERDATA")) clearOdinSlot(slot)
        appendLog("All Odin package slots cleared.")
    }

    /** Odin tab: the user picked a firmware FOLDER instead of five separate files. Scans the
     *  folder once and fills every slot it can match by file name (BL_* / AP_* / CP_* / MODEM_* /
     *  CSC_* / HOME_CSC_* / USERDATA_* / userdata.img), then runs the same per-slot background
     *  scan (component list + Odin-style md5 pass) each package would get from a manual pick.
     *  In folder mode the folder defines the whole package set: every slot is cleared FIRST so
     *  a leftover package from an older pick can never be flashed next to a newer folder's
     *  files -- mixing packages from different firmware builds is the classic soft-brick recipe.
     *  A non-tree Uri (single-file pick) is also accepted and just routed to its own slot
     *  without touching the other slots. */
    fun autoMapOdinFolder(dirUri: Uri) {
        viewModelScope.launch(Dispatchers.IO) {
            val root = DocumentFile.fromTreeUri(context, dirUri)
            val dirName = root?.name ?: dirUri.lastPathSegment.orEmpty()

            // Collect candidate files. SAF trees are walked recursively (depth-capped so a
            // pathological folder structure cannot hang the scan); a non-tree Uri falls back
            // to being treated as one picked file.
            val files = mutableListOf<DocumentFile>()
            val isFolder = root != null
            if (root != null) {
                _uiState.update { it.copy(firmwareDirUri = dirUri, firmwareDirName = dirName) }
                appendLog("Firmware Directory: $dirName")
                fun walk(dir: DocumentFile, depth: Int) {
                    for (f in dir.listFiles()) {
                        if (f.isDirectory) {
                            if (depth < 3) walk(f, depth + 1)
                        } else {
                            files.add(f)
                        }
                    }
                }
                try {
                    walk(root, 0)
                } catch (t: Throwable) {
                    appendLog("Auto-map: could not read folder \"$dirName\": ${t.message ?: t.javaClass.simpleName}")
                    return@launch
                }
            } else {
                DocumentFile.fromSingleUri(context, dirUri)?.let { files.add(it) }
            }

            // First match per slot wins; files are sorted by name first so a plain "CSC_..."
            // archive beats "HOME_CSC_..." when both are present (C < H alphabetically).
            val picked = LinkedHashMap<String, DocumentFile>()
            val skipped = mutableListOf<String>()
            for (f in files.sortedBy { it.name.orEmpty() }) {
                val fn = f.name.orEmpty()
                val slot = odinSlotForFileName(fn) ?: continue
                if (picked.containsKey(slot)) skipped.add(fn) else picked[slot] = f
            }

            if (picked.isEmpty()) {
                appendLog("Auto-map: no BL/AP/CP/CSC/USERDATA package found in \"$dirName\" -- pick the files manually.")
                return@launch
            }

            if (isFolder) {
                // Folder mode replaces the whole package set (see doc above).
                listOf("BL", "AP", "CP", "CSC", "USERDATA").forEach { clearOdinSlot(it) }
            }
            appendLog("Auto-map: ${picked.size} package(s) found in \"$dirName\".")
            for ((slot, f) in picked) {
                appendLog("Auto-map $slot -> ${f.name}")
                when (slot) {
                    "BL" -> setBlTarUri(f.uri)
                    "AP" -> setApTarUri(f.uri)
                    "CP" -> setCpTarUri(f.uri)
                    "CSC" -> setCscTarUri(f.uri)
                    "USERDATA" -> setUserdataTarUri(f.uri)
                }
            }
            for (s in skipped) appendLog("Auto-map: skipped duplicate $s")
            val unmatched = files.size - picked.size - skipped.size
            if (unmatched > 0) appendLog("Auto-map: $unmatched other file(s) in the folder did not match any slot.")
        }
    }

    /** Maps a firmware file name to its Odin slot, or null when the file is not a flashable
     *  package. Matches Samsung's official archive names (BL_Axxx_..., AP_Axxx_..., CP_Axxx_...,
     *  CSC_Axxx_..., HOME_CSC_Axxx_..., USERDATA_...) plus bare names like BL.tar / AP.tar.md5 /
     *  userdata.img. Legacy Odin slot aliases (PDA/PHONE) are accepted too. */
    private fun odinSlotForFileName(fileName: String): String? {
        val lower = fileName.lowercase()
        val flashable = lower.endsWith(".tar.md5") || lower.endsWith(".tar") ||
            lower.endsWith(".img") || lower.endsWith(".md5") || lower.endsWith(".bin")
        if (!flashable) return null
        val tokens = lower.substringBeforeLast('.').split('_', '-', '.', ' ')
        return when (tokens.firstOrNull()) {
            "home" -> "CSC" // HOME_CSC_... : same CSC slot, but keeps user data on flash
            "bl", "bootloader" -> "BL"
            "ap", "pda" -> "AP"
            "cp", "modem", "phone" -> "CP"
            "csc" -> "CSC"
            "userdata", "data" -> "USERDATA"
            else -> null
        }
    }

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
            } catch (e: CancellationException) {
                // v4.4: launched bare -- an unexpected throw used to reach the default
                // handler and kill the process. Cancel quietly, log anything else.
                throw e
            } catch (e: Exception) {
                if (!stale()) appendLog("ERROR: Could not scan $fileName: ${e.message ?: e.javaClass.simpleName}")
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
        _uiState.update { it.copy(odinDeviceInfoText = info.toDisplayText(), infoSavedAt = timeFormat.format(Date())) }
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
            try {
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
            } catch (e: CancellationException) {
                // v4.4: launched bare -- an unexpected throw (USB stack error while probing)
                // used to reach the default handler and kill the process. Log it instead.
                throw e
            } catch (e: Exception) {
                appendLog("ERROR: Could not connect to the Download-Mode device: ${e.message ?: e.javaClass.simpleName}")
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
                            "even gets a chance to answer. Trying another .elf loader will very likely hang the same way. " +
                            "The device may need a hard reset (hold Power + Vol Down ~10s) to come back after this. " +
                            "The only test that can tell write-protect apart from a dead chip is an eMMC ISP tool reading " +
                            "EXT_CSD (USER_WP / PERM_WP bits, PRE_EOL_INFO, device life-time estimate); either outcome " +
                            "there means the eMMC needs replacing, not a software fix."
                    verdicts.isNotEmpty() && verdicts.all { it == FirehoseProtocol.WriteVerdict.SILENTLY_IGNORED } ->
                        "RESULT: the loader ACKs every write but the eMMC never changes. That is not a protocol problem: " +
                            "the eMMC is write-protected (power-on/permanent WP) or has dropped into read-only mode " +
                            "(worn-out/failed chip). Erase cannot help. Needs an eMMC ISP tool to read EXT_CSD " +
                            "(USER_WP, PRE_EOL_INFO, life-time estimate); permanent WP / EOL read-only means replacing the eMMC."
                    verdicts.isNotEmpty() && verdicts.all { it == FirehoseProtocol.WriteVerdict.REJECTED } ->
                        "RESULT: the loader NAKs writes cleanly and quickly. Likely a restricted/signed programmer or the " +
                            "wrong variant for this binary: try another SDM662 programmer for the same device/binary."
                    else -> "RESULT: mixed/unclear (${verdicts.joinToString()}). Send me this log."
                }
            )
        }
    }

    fun readAllGptPartitions() {
        runTask("Reading Full GPT Table") {
            scanAllGptInternal()
        }
    }

    private fun scanAllGptInternal() {
        val allPartitions = mutableListOf<PartitionEntry>()
        val isUfs = _uiState.value.selectedStorage == StorageType.UFS
        val maxLuns = if (isUfs) 6 else 1

        appendLog("Scanning full GPT across ${if (isUfs) "LUN 0..5 (UFS)" else "LUN 0 (eMMC)"}...")
        for (lun in 0 until maxLuns) {
            val lunParts = runCatching { GptParser.readGptForLun(firehose, lun) }
                .getOrDefault(emptyList())
            if (lunParts.isNotEmpty()) {
                appendLog("LUN $lun: Read ${lunParts.size} partitions.")
                allPartitions.addAll(lunParts)
            }
        }

        _uiState.update {
            it.copy(
                partitions = allPartitions,
                selectedPartKeys = emptySet()
            )
        }
        appendLog("Full GPT Loaded: Total ${allPartitions.size} partitions ready.")
    }

    fun backupPartition(partition: PartitionEntry, destUri: Uri) {
        runTask("Reading '${partition.name}'") {
            val startNs = System.nanoTime()
            appendLog("Reading partition '${partition.name}' (LUN ${partition.lun}, LBA ${partition.firstLba}..${partition.lastLba})...")
            context.contentResolver.openOutputStream(destUri)?.use { out ->
                firehose.readSectors(
                    lun = partition.lun,
                    startSector = partition.firstLba,
                    numSectors = partition.numSectors,
                    output = out
                ) { done, total ->
                    updateProgress(done, total, startNs)
                }
            }
            appendLog("Operation completed successfully.")
        }
    }

    fun flashSinglePartition(partition: PartitionEntry, sourceImageUri: Uri) {
        runTask("Writing '${partition.name}'") {
            requireOperationAuthorized("flash_partition")
            val doc = DocumentFile.fromSingleUri(context, sourceImageUri)
            val totalBytes = doc?.length() ?: 0L
            val startNs = System.nanoTime()

            appendLog("Writing '${doc?.name}' -> partition '${partition.name}' (LUN ${partition.lun})...")
            context.contentResolver.openInputStream(sourceImageUri)?.use { input ->
                firehose.writePartitionStream(
                    lun = partition.lun,
                    startSector = partition.firstLba,
                    maxPartitionSectors = partition.numSectors,
                    inputStream = input,
                    totalStreamBytes = totalBytes
                ) { done, total ->
                    updateProgress(done, total, startNs)
                }
            }
            appendLog("Operation completed successfully.")
        }
    }

    fun eraseSinglePartition(partition: PartitionEntry) {
        runTask("Erasing '${partition.name}'") {
            requireOperationAuthorized("erase_partition")
            appendLog("Erasing '${partition.name}' (LUN ${partition.lun}, ${partition.numSectors} sectors)...")
            firehose.eraseSectors(partition.lun, partition.firstLba, partition.numSectors)
            appendLog("Operation completed successfully.")
        }
    }

    fun eraseSelectedPartitions() {
        val selectedKeys = _uiState.value.selectedPartKeys
        val targets = _uiState.value.partitions.filter { it.idKey in selectedKeys }
        if (targets.isEmpty()) {
            appendLog("No partitions selected to erase.")
            return
        }

        runTask("Erasing ${targets.size} Selected Partitions") {
            requireOperationAuthorized("erase_partition")
            targets.forEachIndexed { idx, part ->
                appendLog("[${idx + 1}/${targets.size}] Erasing '${part.name}' (LUN ${part.lun})...")
                firehose.eraseSectors(part.lun, part.firstLba, part.numSectors)
                _uiState.update { it.copy(progress = (idx + 1).toFloat() / targets.size.toFloat()) }
            }
            _uiState.update { it.copy(selectedPartKeys = emptySet()) }
            appendLog("Operation completed successfully.")
        }
    }

    // Keep this alias set identical to the "frp"/"persistent" aliases used by the X216B and
    // T505N write sequences above ("persestent"/"presistent" are real typos seen in some
    // devices' own GPT partition names) so "Erase FRP" matches the same partitions on the
    // same device that the dedicated per-device flows would.
    private val FRP_PARTITION_ALIASES = setOf("frp", "config", "persistent", "persestent", "presistent")
    private val USERDATA_PARTITION_ALIASES = setOf("userdata", "metadata", "cache")

    fun resetFrpLock() {
        val frpTargets = _uiState.value.partitions.filter { part ->
            FRP_PARTITION_ALIASES.any { alias -> part.name.equals(alias, ignoreCase = true) }
        }
        if (frpTargets.isEmpty()) {
            appendLog("ERROR: Read GPT first! Could not find an 'frp', 'config' or 'persistent' partition.")
            return
        }
        runTask("Resetting FRP Lock") {
            requireOperationAuthorized("flash_frp")
            frpTargets.forEach { part ->
                appendLog("Erasing FRP partition '${part.name}' on LUN ${part.lun}...")
                firehose.eraseSectors(part.lun, part.firstLba, part.numSectors)
            }
            appendLog("Operation completed successfully.")
        }
    }

    fun factoryResetUserdata() {
        val targets = _uiState.value.partitions.filter { part ->
            USERDATA_PARTITION_ALIASES.any { alias -> part.name.equals(alias, ignoreCase = true) }
        }
        if (targets.isEmpty()) {
            appendLog("ERROR: Read GPT first! Could not find a 'userdata', 'metadata' or 'cache' partition.")
            return
        }
        runTask("Factory Reset (Wiping Userdata)") {
            requireOperationAuthorized("factory_reset")
            targets.forEach { part ->
                val sectorsToWipe = if (part.name.equals("userdata", true) && part.numSectors > 8192) 8192L else part.numSectors
                appendLog("Formatting '${part.name}' (LUN ${part.lun})...")
                firehose.eraseSectors(part.lun, part.firstLba, sectorsToWipe)
            }
            appendLog("Operation completed successfully.")
        }
    }

    fun flashFullFirmwarePackage() {
        val rawUri = _uiState.value.rawProgramUri
        val dirUri = _uiState.value.firmwareDirUri
        if (rawUri == null || dirUri == null) {
            appendLog("ERROR: Select both rawprogram*.xml and the Firmware Folder first.")
            return
        }
        if (!_uiState.value.firehoseReady) {
            appendLog("ERROR: Firehose is not ready. Connect the 9008 device and run Sahara + Firehose from the 'Read GPT' tab first.")
            return
        }

        runTask("Flashing Full XML Firmware") {
            requireOperationAuthorized("flash_full")
            val treeDoc = DocumentFile.fromTreeUri(context, dirUri)
                ?: throw IllegalStateException("Cannot access firmware folder")
            val fileMap = treeDoc.listFiles().associateBy { it.name.orEmpty() }

            val ops = context.contentResolver.openInputStream(rawUri)?.use {
                FirmwareXmlParser.parseRawProgramXml(it)
            }.orEmpty()
            if (ops.isEmpty()) {
                throw IllegalStateException("No <program> entries with a filename were found in ${_uiState.value.rawProgramName}. Is this a rawprogram*.xml?")
            }

            appendLog("Loaded ${ops.size} flash operations from ${_uiState.value.rawProgramName}.")

            var written = 0
            var skipped = 0
            ops.forEachIndexed { index, op ->
                if (op.startSector < 0L) {
                    appendLog("Skipping ${op.label} (${op.filename}): start_sector '${op.startSectorRaw}' is relative to the disk end and is not supported.")
                    skipped++
                    return@forEachIndexed
                }
                val imgDoc = fileMap[op.filename]
                if (imgDoc == null) {
                    appendLog("Skipping ${op.label} (${op.filename} not found)")
                    skipped++
                    return@forEachIndexed
                }

                appendLog("[${index + 1}/${ops.size}] Writing ${op.label} (${op.filename})...")
                val startNs = System.nanoTime()
                val fileLen = imgDoc.length()

                val input = context.contentResolver.openInputStream(imgDoc.uri)
                    ?: throw IllegalStateException("Cannot open ${op.filename}")
                input.use {
                    firehose.writePartitionStream(
                        lun = op.physicalPartitionNumber,
                        startSector = op.startSector,
                        maxPartitionSectors = op.numPartitionSectors,
                        inputStream = it,
                        totalStreamBytes = fileLen
                    ) { done, total ->
                        updateProgress(done, total, startNs)
                    }
                }
                written++
            }

            if (written == 0) {
                throw IllegalStateException("Nothing was written: none of the image files listed in the XML were found in the selected folder.")
            }

            _uiState.value.patchXmlUri?.let { patchUri ->
                val patches = context.contentResolver.openInputStream(patchUri)?.use {
                    FirmwareXmlParser.parsePatchXml(it)
                }.orEmpty()

                appendLog("Applying ${patches.size} disk patches...")
                patches.forEach { attrs -> firehose.applyPatch(attrs) }
                appendLog("Patches applied.")
            }

            appendLog("Operation completed: $written written, $skipped skipped.")
        }
    }

    fun resetDevice(mode: String = "reset") {
        runTask("Resetting Device ($mode)") {
            performDeviceReset(mode)
        }
    }

    /** Sends <power> and waits for the device to leave EDL. Shared by [resetDevice] and any other
     *  task (e.g. [runX216BWipeAndWriteSequence]) that needs to reboot the phone as its last step --
     *  callers that are already inside a [runTask] block call this directly instead of [resetDevice],
     *  since nesting runTask calls would no-op because isBusy is already true. */
    private suspend fun performDeviceReset(mode: String = "reset") {
        if (!_uiState.value.firehoseReady) {
            appendLog("ERROR: Firehose not ready. Cannot send power command.")
            return
        }
        appendLog("Sending '$mode' command...")
        var accepted = false
        try {
            accepted = firehose.powerControl(mode)
        } catch (e: Exception) {
            appendLog("Warning: ${e.message}")
        }

        if (accepted) {
            appendLog("Reset accepted: device is rebooting now (no need to unplug the cable).")
            // Keep the USB session open until the phone has really left the 9008 bus.
            // Closing it right after the ACK can leave some loaders half-reset, which is
            // what used to force a cable pull. If it is still in EDL, ask again.
            var gone = waitForEdlToLeave(6000)
            var attempt = 1
            while (!gone && attempt < 3 && transport.isConnected) {
                attempt++
                appendLog("Device is still in EDL. Re-sending '$mode' (attempt $attempt of 3)...")
                runCatching { firehose.powerControl(mode) }
                gone = waitForEdlToLeave(5000)
            }
            if (!gone) {
                appendLog("WARNING: The device stayed in EDL after the reset. Hold Power + Vol Down for about 10 seconds to force the restart.")
            }
        } else {
            appendLog("WARNING: the loader refused <power>. It will not reboot from software; hold Power + Vol Down ~10s.")
        }

        transport.close()
        _uiState.update {
            it.copy(
                usbConnected = false,
                firehoseReady = false,
                partitions = emptyList(),
                deviceDescription = "No 9008 Device Detected"
            )
        }
        // Always forget the old handle: whatever shows up next (normal boot, Download Mode,
        // or 9008 again) is treated as a brand-new connection, so no cable re-plug is needed.
        scanMutex.lock()
        try {
            knownUsb.clear()
        } finally {
            scanMutex.unlock()
        }
        appendLog("Device reset command sent. Waiting for the device to come back (no need to unplug the cable)...")
        rescanUsbAfterReset()
    }

    /** True once no Qualcomm 9008 device is left on the USB bus; false if it is still there at the timeout. */
    private suspend fun waitForEdlToLeave(timeoutMs: Long): Boolean {
        val end = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < end) {
            if (transport.listDevices().none { isEdlDevice(it) }) return true
            delay(500)
        }
        return false
    }

    /** USB attach events that arrive while a task is running are ignored by scanUsbNow() (busy),
     *  so after a reset we poll for a few seconds until the device shows up again and gets reconnected. */
    private fun rescanUsbAfterReset() {
        viewModelScope.launch(Dispatchers.IO) {
            for (i in 1..20) {
                delay(1000)
                scanUsbNow()
                val st = _uiState.value
                if (st.usbConnected || st.odinConnected) break
            }
        }
    }

    /** Reads info from a device connected in MTP / File Transfer mode, no ADB needed:
     *  1) USB descriptors + MTP GetDeviceInfo (manufacturer, model, firmware, serial)
     *  2) READ-ONLY AT queries (IMEI, serial, model, firmware) over the phone's modem/CDC
     *     port, when the current USB mode exposes one. Nothing is ever written to the device.
     *  The serial shown is the USB serial-number descriptor (same as adb/fastboot); the AT
     *  serial is only used when the descriptor is blank. */
    // =====================================================================================
    //  X135G (Samsung Galaxy Tab A11 / SM-X135G -- MediaTek Helio G99) : BROM / Preloader
    //  Full mtkclient-style flow: handshake -> info -> SLA/DAA auth -> DA v6 (XML) boot ->
    //  partition table -> read / write / erase partitions, FRP erase, format via misc.
    // =====================================================================================

    /** Download Agent: MANUAL SELECTION ONLY -- no DA file is bundled with the app.
     *  Only MTK All-In-One DA v6 (XML mode) is accepted: legacy agents need the
     *  SEND_DA1 / SEND_DA2 / "setup da environment" / DA-extensions flow, which this
     *  tool does not implement (it speaks the XML v6 protocol exclusively). The picked
     *  file is parsed and gated right here, and the tab shows the result as a dialog. */
    fun x135gResolveDaDialog(accepted: Boolean) {
        if (!accepted) {
            mtkDaRaw = null
            _uiState.update {
                it.copy(
                    x135gDaUri = null,
                    x135gDaName = "DA File (v6 XML): Not Selected",
                    x135gDaDialog = null
                )
            }
            appendLog("X135G DA file rejected -- select a valid MTK All-In-One DA v6 (XML) file.")
        } else {
            _uiState.update { it.copy(x135gDaDialog = null) }
        }
    }

    fun setX135gDaUri(uri: Uri) {
        // Read + parse on IO: All-In-One DA files are ~10 MB and the SAF read would
        // otherwise run on the main thread (appendLog / _uiState.update are thread-safe).
        viewModelScope.launch(Dispatchers.IO) {
        val name = runCatching { queryDisplayName(uri) }.getOrNull() ?: uri.lastPathSegment ?: "DA file"
        val raw = try {
            openInputStreamOrThrow(uri).use { it.readBytes() }
        } catch (e: Exception) {
            _uiState.update { it.copy(x135gDaDialog = DaDialog(false, "تعذر قراءة الملف:\n${e.message ?: "unknown error"}")) }
            appendLog("X135G DA file could not be read: ${e.message}")
            return@launch
        }
        val dialog: DaDialog = try {
            val parsed = MtkDaFile.parse(raw)
            if (!parsed.isXmlDa) {
                DaDialog(
                    false,
                    "الملف ليس DA الإصدار السادس بوضع XML.\n\n" +
                        "الإصدار المقروء: ${parsed.versionString}\n\n" +
                        "الأداة تدعم فقط ملفات All-In-One DA بصيغة MTK_DA_v6 (XML).\n" +
                        "ملفات DA القديمة أو المستخرجة (v5 أو ملفات DA1/DA2 منفصلة) تعمل " +
                        "ببروتوكول ثنائي قديم مختلف ولا تدعم هنا.\n" +
                        "ملاحظة: مع ملف v6 الأداة تنفذ الخطوات الكاملة:\n" +
                        "Send DA1 ← Jump ← Setup DA Environment ← Download DA2"
                )
            } else {
                val chips = parsed.entries.joinToString("، ") { e ->
                    "0x${e.hwCode.toString(16).uppercase()}" + (chipName(e.hwCode)?.let { " ($it)" } ?: "")
                }
                DaDialog(
                    true,
                    "تم قبول ملف DA v6 بنجاح.\n\n" +
                        "الملف: $name\n" +
                        "الإصدار: ${parsed.versionString}\n\n" +
                        "الشرائح المدعومة في الملف (${parsed.entries.size}):\n$chips\n\n" +
                        "الاتصال سيمر بنفس خطوات الأدوات الاحترافية:\n" +
                        "Send DA1 ← Jump ← Setup DA Environment ← Download DA2"
                )
            }
        } catch (e: Exception) {
            DaDialog(
                false,
                "الملف ليس ملف DA صالح (MTK_DOWNLOAD_AGENT).\n\n" +
                    "التفاصيل: ${e.message ?: "invalid file"}\n\n" +
                    "الأداة تدعم فقط ملفات All-In-One DA الإصدار السادس (MTK_DA_v6)."
            )
        }
        val accepted = dialog.accepted
        if (accepted) mtkDaRaw = raw else mtkDaRaw = null
        _uiState.update {
            it.copy(
                x135gDaUri = if (accepted) uri else null,
                x135gDaName = if (accepted) "DA File (v6 XML): $name" else "DA File (v6 XML): Not Selected",
                x135gDaDialog = dialog
            )
        }
        appendLog(
            if (accepted) "X135G DA file accepted: $name (v6 XML, ${raw.size} bytes)"
            else "X135G DA file rejected: $name -- only MTK All-In-One DA v6 (XML) is supported."
        )
        }
    }

    fun setX135gAuthUri(uri: Uri) {
        val name = runCatching { queryDisplayName(uri) }.getOrNull() ?: uri.lastPathSegment ?: "auth file"
        _uiState.update { it.copy(x135gAuthUri = uri, x135gAuthName = "Auth File: $name") }
        appendLog("X135G auth file set: $name")
    }

    /** Manual preloader for the X135G tab (mtkclient --preloader): parsed with the
     *  mtkclient container rules (magic 0x014D4D4D, load = base@0x1C + jump@0x30, body
     *  starts at the jump offset; anything else is raw shellcode at 0x201000). */
    fun setX135gPreloaderUri(uri: Uri) {
        val name = runCatching { queryDisplayName(uri) }.getOrNull() ?: uri.lastPathSegment ?: "preloader file"
        _uiState.update { it.copy(x135gPreloaderUri = uri, x135gPreloaderName = "Preloader File: $name") }
        appendLog("X135G preloader file set: $name (it boots before the DA on the next Connect)")
    }

    /** Manual GPT-recovery input (Gate 2): loads an MTK Android_scatter file and reports
     *  what it contains, plus -- when a live DA session already exists -- a cross-check
     *  against the connected device's actual reported user-area size. Read-only: this
     *  never writes anything by itself, it only stocks x135gScatterPartitions for a later,
     *  explicit recovery step. */
    fun setX135gScatterUri(uri: Uri) {
        viewModelScope.launch(Dispatchers.IO) {
            val name = runCatching { queryDisplayName(uri) }.getOrNull() ?: uri.lastPathSegment ?: "scatter file"
            val text = try {
                openInputStreamOrThrow(uri).use { it.readBytes() }.toString(Charsets.UTF_8)
            } catch (e: Exception) {
                appendLog("X135G scatter file could not be read: ${e.message}")
                return@launch
            }
            val parsed = try {
                MtkScatterFile.parse(text)
            } catch (e: Exception) {
                _uiState.update {
                    it.copy(
                        x135gScatterUri = null,
                        x135gScatterName = "Scatter File (manual GPT recovery, optional): Not Selected",
                        x135gScatterInfoText = "",
                        x135gScatterPartitions = emptyList()
                    )
                }
                appendLog("X135G scatter file rejected: $name -- ${e.message}")
                return@launch
            }

            // Pick the section that matches the live session's storage type when one
            // exists; otherwise pick whichever section is non-empty (both parsed if the
            // file covers both -- most MTK scatter files do).
            val liveType = mtkDa?.storage?.type
            val useUfs = when {
                liveType != null -> liveType.equals("UFS", ignoreCase = true)
                parsed.ufs.isNotEmpty() -> true
                else -> false
            }
            val chosen = if (useUfs) parsed.ufs else parsed.emmc
            val chosenLabel = if (useUfs) "UFS" else "EMMC"
            val scatterParts = chosen.map { MtkPartition(it.name, it.startByte, it.sizeBytes) }
            val span = parsed.impliedSpan(chosen)

            val info = buildString {
                append("Scatter: $name")
                if (parsed.platform.isNotBlank()) append("  [${parsed.platform}]")
                append("\nParsed: ${parsed.emmc.size} EMMC partitions, ${parsed.ufs.size} UFS partitions.")
                append("\nUsing the $chosenLabel section (${chosen.size} partitions) -- implied user-area span: ${formatBytes(span)}.")
                val liveUser = mtkDa?.storage?.userSize ?: 0L
                if (liveUser > 0) {
                    val deltaPct = if (liveUser > 0) kotlin.math.abs(span - liveUser) * 100.0 / liveUser else 100.0
                    if (deltaPct < 1.0) {
                        append("\nMatches the connected device's reported user area (${formatBytes(liveUser)}) -- this scatter is almost certainly for THIS exact unit.")
                    } else {
                        append(
                            "\nDOES NOT match the connected device's reported user area (${formatBytes(liveUser)}, " +
                                "%.1f%% off) -- do not use this file for recovery unless you are sure it is the right model.".format(deltaPct)
                        )
                    }
                } else {
                    append("\nNo live device session yet to cross-check against -- connect first, then reload this file to confirm it matches.")
                }
                val pgpt = chosen.firstOrNull { it.name.equals("pgpt", ignoreCase = true) }
                if (pgpt != null) {
                    append(
                        "\npgpt (the GPT region itself): offset 0x${java.lang.Long.toHexString(pgpt.startByte)}, " +
                            "size ${formatBytes(pgpt.sizeBytes)}."
                    )
                }
            }
            _uiState.update {
                it.copy(
                    x135gScatterUri = uri,
                    x135gScatterName = "Scatter File: $name",
                    x135gScatterInfoText = info,
                    x135gScatterPartitions = scatterParts
                )
            }
            appendLog("X135G scatter file loaded: $name (${parsed.totalCount} partitions total, using $chosenLabel section)")
            info.lineSequence().forEach { appendLog(it) }
        }
    }

    /** SLA BYPASS toggle (kept for the existing UI button -- the connect flow itself is
     *  now fully automatic in BOTH switch states: BROM runs the key database first and
     *  the DA upload retries on 0x1D0D; preloader mode skips the proactive challenge and
     *  relies on the same automatic retry). The switch only changes the log wording. */
    fun setX135gSlaBypass(enabled: Boolean) {
        _uiState.update { it.copy(x135gSlaBypass = enabled) }
        appendLog(
            if (enabled) "X135G SLA BYPASS: automatic (key database + payload retry on rejection -- nothing to configure)."
            else "X135G SLA BYPASS: automatic (the connect decides by itself; this switch no longer changes the flow)."
        )
    }

    fun x135gSelectPartition(name: String) {
        _uiState.update { it.copy(x135gSelectedPartition = name) }
    }

    // ==============================================================================
    // X135G multi-select (checkboxes) -- Erase Selected / Backup Selected. Mirrors the
    // same selectedPartKeys pattern the Qualcomm "Read GPT" tab already uses.
    // ==============================================================================

    fun x135gTogglePartitionSelection(name: String) {
        _uiState.update { current ->
            val set = current.x135gSelectedPartitions
            current.copy(x135gSelectedPartitions = if (name in set) set - name else set + name)
        }
    }

    fun x135gSelectAllPartitions(names: List<String>) {
        _uiState.update { it.copy(x135gSelectedPartitions = names.toSet()) }
    }

    fun x135gClearPartitionSelection() {
        _uiState.update { it.copy(x135gSelectedPartitions = emptySet()) }
    }

    /** Erases every checked partition, one at a time, with the same ERASE-PARTITION ->
     *  raw-range-erase fallback [x135gErasePartition] uses -- a rejection on one partition
     *  never aborts the rest of the batch. */
    fun x135gEraseSelectedPartitions() {
        val targets = _uiState.value.x135gSelectedPartitions.toList()
        if (targets.isEmpty()) {
            appendLog("No X135G partitions selected to erase.")
            return
        }
        runTask("X135G: Erasing ${targets.size} selected partition(s)") {
            requireOperationAuthorized("erase_partition")
            val da = x135gEnsureDa()
            targets.forEachIndexed { idx, name ->
                val part = x135gPartitionOrThrow(name)
                appendLog("[${idx + 1}/${targets.size}] Erasing '${part.name}' (${formatBytes(part.sizeBytes)})...")
                runCatching { da.erasePartition(part.name) }
                    .onFailure {
                        appendLog("ERASE-PARTITION rejected (${it.message}) -- retrying with a raw range erase...")
                        da.eraseFlash(da.storage.partType, part.startByte, part.sizeBytes)
                    }
                _uiState.update { it.copy(progress = (idx + 1).toFloat() / targets.size.toFloat()) }
            }
            _uiState.update { it.copy(x135gSelectedPartitions = emptySet()) }
            appendLog("Operation completed successfully.")
        }
    }

    /** Backs up every checked partition's first 64 KB to the app cache (same bounded head
     *  backup [x135gBackupPartitionToCache] does for one partition at a time). */
    fun x135gBackupSelectedToCache() {
        val targets = _uiState.value.x135gSelectedPartitions.toList()
        if (targets.isEmpty()) {
            appendLog("No X135G partitions selected to back up.")
            return
        }
        runTask("X135G: Backing up ${targets.size} selected partition(s)") {
            val da = x135gEnsureDa()
            val modelTag = (mtkLastProps["model"] ?: "mtk").replace(Regex("[^A-Za-z0-9._-]"), "_")
            var lastPath = ""
            targets.forEachIndexed { idx, name ->
                val part = x135gPartitionOrThrow(name)
                val len = minOf(part.sizeBytes, 64L * 1024)
                appendLog("[${idx + 1}/${targets.size}] Backing up the first ${formatBytes(len)} of '${part.name}'...")
                val data = da.readFlash(da.storage.partType, part.startByte, len)
                val f = File(mtkCacheDir(), "${modelTag}_${part.name}_head_${System.currentTimeMillis()}.bin")
                f.writeBytes(data)
                lastPath = f.absolutePath
                _uiState.update { it.copy(progress = (idx + 1).toFloat() / targets.size.toFloat()) }
            }
            appendLog("Backup saved to: ${mtkCacheDir().absolutePath}")
            _uiState.update { it.copy(x135gEmiSavedPath = lastPath) }
        }
    }

    fun x135gConnect() {
        runTask("X135G: Connect (MTK BROM/Preloader)") {
            requireOperationAuthorized("boot_firehose_read_gpt")
            x135gConnectInternal()
        }
    }

    /** After JUMP_DA of a manual preloader the link resets: the device drops the old port
     *  and usually re-enumerates as its preloader USB device (0x0E8D PID 0x2000/0x2001).
     *  Closes the stale handle, polls for the new port (mtkclient sleeps ~2 s and re-inits
     *  the port the same way), and never returns with the transport left closed. */
    private suspend fun reopenMtkAfterPreloaderExec() {
        mtkTransport.close()
        val deadline = System.currentTimeMillis() + 15_000L
        var dev: android.hardware.usb.UsbDevice? = null
        while (dev == null && System.currentTimeMillis() < deadline) {
            dev = mtkTransport.findMtkDevices().firstOrNull()
            if (dev == null) kotlinx.coroutines.delay(500)
        }
        val target = dev
            ?: throw IllegalStateException("The preloader USB port did not appear within 15 s. Disconnect, power off, reconnect and retry.")
        if (!mtkTransport.ensurePermission(target)) throw IllegalStateException("USB permission denied for the preloader port.")
        if (!mtkTransport.open(target)) throw IllegalStateException("Could not open the preloader USB interface (busy).")
        appendLog("Preloader port reopened: ${describeUsb(target)}.")
    }

    /** Waits up to [timeoutMs] for an MTK port to appear (mtkclient-style polling), so a
     *  button pressed while the device is still re-enumerating -- or before the cable is
     *  plugged at all -- still succeeds once the port shows up. */
    private suspend fun x135gWaitForDevice(timeoutMs: Long = 30_000L): UsbDevice {
        val deadline = System.currentTimeMillis() + timeoutMs
        var announced = false
        while (true) {
            val dev = runCatching { mtkTransport.findMtkDevices().firstOrNull() }.getOrNull()
            if (dev != null) return dev
            if (!announced) {
                appendLog("No MTK port yet -- waiting up to ${timeoutMs / 1000} s (plug the cable / boot to BROM or preloader mode)...")
                announced = true
            }
            if (System.currentTimeMillis() >= deadline) {
                throw IllegalStateException(
                    "No MTK device appeared within ${timeoutMs / 1000} s. Power the tablet OFF " +
                        "(hold Vol+ / Vol- for BROM), or boot it to preloader mode, connect the cable and try again."
                )
            }
            kotlinx.coroutines.delay(500)
        }
    }

    /** Gate 0: uploads a preloader image (the user's external file or the cached EMI dump)
     *  with SEND_DA (sig_len 0x100 -- the same constant mtkclient uses for preloaders) +
     *  JUMP_DA, waits for its USB port, and re-handshakes so the DA upload continues
     *  through the RUNNING preloader. Used by both connection modes. */
    private suspend fun bootPreloaderBytes(raw: ByteArray) {
        val pl = MtkPreloaderFile.parse(raw)
        appendLog(pl.describe())
        appendLog("Booting the preloader (SEND_DA + JUMP_DA, sig_len 0x100)...")
        if (!mtkBrom.sendDa(pl.loadAddr, pl.payload.size, 0x100, pl.payload)) {
            throw IllegalStateException(
                "SEND_DA (preloader) was rejected even after SLA handling. Power the tablet " +
                    "completely off, reconnect the cable, and try again."
            )
        }
        if (!mtkBrom.jumpDa(pl.loadAddr)) throw IllegalStateException("JUMP_DA (preloader) failed.")
        appendLog("Preloader is running -- waiting for its USB port to come back...")
        reopenMtkAfterPreloaderExec()
        appendLog("Re-handshaking with the running preloader...")
        if (!mtkBrom.handshake()) {
            throw IllegalStateException(
                "Handshake with the running preloader failed. Disconnect, power off, " +
                    "reconnect and retry (SLA handling is automatic)."
            )
        }
        mtkBrom.resetState()
        mtkBrom.detectBromMode()
        mtkBrom.getHwCode()
        appendLog(mtkBrom.describe())
        runCatching { mtkBrom.getHwSwVer() }
        // The running preloader gates nothing for the DA upload below -- continue as usual.
    }

    private suspend fun x135gConnectInternal() {
        _uiState.update { it.copy(x135gEmiDialog = null) }
        // Every X135G button tolerates the cable being plugged AFTER the tap: wait up to
        // 30 s for an MTK port (BROM or preloader) to show up before giving up.
        val dev = x135gWaitForDevice()
        if (!mtkTransport.ensurePermission(dev)) throw IllegalStateException("USB permission denied for the MTK port.")
        if (!mtkTransport.open(dev)) throw IllegalStateException("Could not open the MTK USB interface (busy).")

        appendLog("MTK handshake (A0 0A 50 05)...")
        if (!mtkBrom.handshake()) {
            throw IllegalStateException(
                "Handshake failed. Power the tablet off completely, hold Vol+ / Vol- (BROM) " +
                    "or press no button (preloader mode), reconnect the cable and try again."
            )
        }
        mtkBrom.resetState()
        mtkBrom.detectBromMode()
        mtkBrom.getHwCode()
        appendLog("Device Mode: " + if (mtkBrom.isBrom) "BROM mode" else "Preloader mode detected")
        appendLog("Found port: ${describeUsb(dev)}")
        appendLog(mtkBrom.describe())
        mtkBrom.getTargetConfig()
        runCatching { mtkBrom.getHwSwVer() }
        runCatching { mtkBrom.getMeId() }.onFailure { appendLog("ME_ID not reported by this port.") }
        runCatching { mtkBrom.getSocId() }

        if (mtkBrom.targetConfig.sla) {
            // SLA handling is FULLY AUTOMATIC (mtkclient order): on a BROM link the
            // embedded key database runs first; if no key matches, the DA upload below
            // still retries SLA automatically when the device answers 0x1D0D -- nothing
            // for the technician to decide. On a preloader link the proactive challenge
            // is skipped (mtkclient handle_sla is a no-op there) and the same automatic
            // retry covers the upload.
            if (mtkBrom.isBrom) {
                appendLog("SLA is enabled -- automatic SLA bypass: trying the built-in key database...")
                if (mtkBrom.slaChallenge()) {
                    appendLog("SLA bypass OK -- the device accepted the authentication.")
                } else {
                    appendLog("SLA: no built-in key unlocked it from here -- continuing anyway; the DA upload retries SLA automatically if the device demands it.")
                }
            } else {
                appendLog("SLA flag is set in preloader mode -- proactive challenge skipped automatically (the DA upload handles SLA if the device demands it).")
            }
        }
        if (mtkBrom.targetConfig.daa) {
            appendLog("DAA: True -- Device is protected!")
            if (!mtkBrom.isBrom) {
                // SEND_AUTH (0xE2) is a BROM-only command: preloaders never answer it and
                // the link would stall. The running preloader verifies the DA signature
                // itself, so the auth file is not needed here (mtkclient gates the auth
                // upload on is_brom exactly the same way).
                appendLog("Preloader mode: the auth file is not needed (SEND_AUTH is BROM-only; the running preloader verifies the DA itself). Skipped automatically.")
            } else {
                val authUri = _uiState.value.x135gAuthUri
                if (authUri != null) {
                    appendLog("Auth file: ${queryDisplayName(authUri) ?: authUri.lastPathSegment ?: "auth file"}")
                }
                if (authUri == null) {
                    appendLog("WARNING: DAA is enabled and no auth file is selected. If the DA upload is rejected, pick the device's auth file in the tab and reconnect.")
                } else {
                    appendLog("DAA is enabled -- uploading the selected auth file...")
                    val authBytes = openInputStreamOrThrow(authUri).use { it.readBytes() }
                    if (!mtkBrom.sendAuth(authBytes)) {
                        appendLog("booting device to da: FAIL")
                        throw IllegalStateException("The auth file was rejected by the device.")
                    }
                }
            }
        }

        // ===== Gate 0 -- connection mode ==============================================
        // "Use EMI preloader from device" (default): in preloader mode the device's OWN
        // preloader is already running and has initialized DRAM with its own EMI params,
        // so NO preloader file is needed. In BROM mode the preloader is not running, so
        // the cached copy saved by "Save EMI preloader from device" is booted (auth/DAA
        // respected), or the connect aborts with a clear dialog. "External preloader
        // file" boots the file ONLY on a BROM link (classic mtkclient parse_preloader
        // flow: SEND_DA sig_len 0x100 + JUMP_DA, then continue the DA upload through
        // the running preloader -- the classic SLA/DAA "Auth Bypass" path); on a
        // preloader link the file is skipped automatically, because the running
        // DAA-protected preloader rejects a pushed preloader image.
        val emiFromDevice = _uiState.value.x135gEmiMode == "device"
        if (emiFromDevice && !mtkBrom.isBrom) {
            appendLog(
                "Use EMI preloader from device: the device's own preloader is already running " +
                    "(DRAM initialized by its own EMI) -- no preloader file needed."
            )
        } else if (emiFromDevice && mtkBrom.isBrom) {
            appendLog("BROM mode: the device's own preloader is NOT running, so it cannot be taken from the device right now.")
            val cached = findCachedEmiPreloader(mtkBrom.hwCode)
            if (cached == null) {
                _uiState.update {
                    it.copy(
                        x135gEmiDialog = DaDialog(
                            false,
                            "الجهاز الآن في وضع BROM -- الـ preloader بتاعه مش شغال، فمش ممكن يُؤخذ من الجهاز في اللحظة دي.\n\n" +
                                "اختار أحد الحلين:\n" +
                                "1) وصّل الجهاز في وضع Preloader (اقفله عادي ووصّل الكابل من غير ما تضغط أي زرار) واتصل تاني.\n" +
                                "2) اختار ملف preloader خارجي من زرار Preloader File واتصل تاني.\n\n" +
                                "زرار \"Save EMI preloader from device\" بيحفظ نسخة من preloader الجهاز في ذاكرة الأداة: بعد أول حفظ (من اتصال في وضع Preloader)، أي اتصال في وضع BROM هيتقلع من النسخة المحفوظة تلقائيًا من غير أي ملف خارجي."
                        )
                    )
                }
                appendLog("Connect aborted: BROM mode with no cached EMI preloader and no external preloader file.")
                runCatching { mtkTransport.close() }
                return
            }
            appendLog("Booting the cached EMI preloader: ${cached.name} (DAA auth respected)...")
            bootPreloaderBytes(cached.readBytes())
        } else {
            // External preloader file mode: the file is booted ONLY on a BROM link,
            // where no preloader is running and DRAM still needs its EMI params
            // (mtkclient boots a preloader exclusively from BROM; on a preloader link
            // it goes straight to the DA upload through the RUNNING preloader).
            // On a running, DAA-protected preloader a pushed preloader image is
            // rejected by its signature check ("Upload failed, status ..."), so the
            // boot is skipped automatically here and the file is saved for the next
            // BROM-mode connect.
            val preloaderUri = _uiState.value.x135gPreloaderUri
            if (!mtkBrom.isBrom) {
                if (preloaderUri != null) {
                    appendLog(
                        "External preloader file skipped automatically: the device's own preloader is already " +
                            "running (preloader mode) and a DAA-protected preloader rejects a preloader image pushed " +
                            "via SEND_DA. The file will be booted on a BROM-mode connect (Vol+ / Vol- while plugging)."
                    )
                } else {
                    appendLog("Preloader mode: the device's own preloader is already running -- no preloader file needed.")
                }
            } else if (preloaderUri != null) {
                val plRaw = openInputStreamOrThrow(preloaderUri).use { it.readBytes() }
                bootPreloaderBytes(plRaw)
            }
        }

        // Download Agent: MANUAL SELECTION ONLY -- no DA file is bundled with the app.
        // The v6 gate already ran at pick time (with the dialog); re-validate here so a
        // stale or replaced file can never slip into the legacy SEND_DA1/SEND_DA2 flow.
        val daUri = _uiState.value.x135gDaUri
            ?: throw IllegalStateException(
                "لا يوجد ملف DA. اختر ملف DA v6 (XML) من زرار DA File في تبويب X135G ثم اتصل من جديد."
            )
        val daRaw = mtkDaRaw ?: openInputStreamOrThrow(daUri).use { it.readBytes() }
        val daFile = MtkDaFile.parse(daRaw)
        if (!daFile.isXmlDa) {
            throw IllegalStateException(
                "ملف الـ DA المختار ليس الإصدار السادس بوضع XML. الأداة تدعم فقط All-In-One DA بصيغة MTK_DA_v6؛ " +
                    "ملفات DA القديمة أو المستخرجة (v5 أو DA1/DA2 منفصلة) تعمل ببروتوكول ثنائي مختلف غير مدعوم هنا."
            )
        }
        appendLog("DA file: ${daFile.versionString} (XML mode: ${daFile.isXmlDa})")
        val entry = daFile.select(mtkBrom.hwCode, mtkBrom.hwVer, mtkBrom.swVer)
        appendLog(
            "Using DA entry for HW code 0x${entry.hwCode.toString(16).uppercase()}" +
                " (${chipName(entry.hwCode) ?: "unknown chip"})"
        )
        val da1 = daFile.extractDa1(entry, daRaw)
        // mtkclient upload_da1 (xml_lib.py): da2 is uploaded WITHOUT the trailing
        // signature block -- self.daconfig.da2 = da2[:-da2sig_len]. The running DA1
        // validates stage 2 against its own embedded all-in-one signature; pushing
        // the signature bytes on top makes the transfer size mismatch the DA1's
        // expectation and the agent stops reading (the "MTK USB write failed at
        // offset 0" failure on this X135G). The stripped size is also exactly what
        // the working reference tool streams: "Download 2nd DA(5fd28)".
        val da2Full = daFile.extractDa2(entry, daRaw)
        val da2 = daFile.extractDa2Image(entry, daRaw)
        val da1Region = entry.regions[1]
        val da2Region = entry.regions[2]
        appendLog(
            "DA2: full region ${da2Full.size} bytes (0x${java.lang.Long.toHexString(da2Full.size.toLong())}), " +
                "signature block ${da2Region.sigLen} bytes stripped -> uploading ${da2.size} bytes " +
                "(0x${java.lang.Long.toHexString(da2.size.toLong())}) [mtkclient da2[:-sig_len] parity]"
        )

        appendLog("Uploading DA stage 1 (${da1.size} bytes) to 0x${da1Region.startAddr.toString(16).uppercase()}...")
        if (!mtkBrom.sendDa(da1Region.startAddr, da1.size, da1Region.sigLen, da1)) {
            appendLog("Downloading DA file... [FAIL]")
            throw IllegalStateException(
                "SEND_DA (stage 1) was rejected by the device. On a DAA-protected preloader this means the DA " +
                    "image signature was not accepted: use the device's own signed DA file, or connect in BROM mode " +
                    "(Vol+ / Vol- while plugging) where the selected auth file and the automatic SLA handling apply."
            )
        }
        appendLog("Downloading DA file... [OK]")
        appendLog("Stage 1 uploaded -- jumping to 0x${da1Region.startAddr.toString(16).uppercase()}...")
        if (!mtkBrom.jumpDa(da1Region.startAddr)) {
            appendLog("Jumping To 0x${da1Region.startAddr.toString(16).uppercase()}: FAIL")
            throw IllegalStateException("JUMP_DA (stage 1) failed.")
        }
        appendLog("Jumping To 0x${da1Region.startAddr.toString(16).uppercase()}: OK")

        val progress: (Long, Long) -> Unit = { done, total ->
            setTaskProgress(if (total > 0) done.toFloat() / total else 0f)
        }
        val da = MtkDaXml(mtkTransport, ::appendLog, progress)
        // mtkclient upload_da1: after JUMP_DA the XML DA1 announces itself with a bare
        // CMD:START on the SAME port, and mtkclient's usbread keeps retrying with growing
        // timeouts while the DA execs. On some devices the DA re-initializes USB first
        // (re-enumeration with the same PID), which kills the stale handle -- so on any
        // bring-up hiccup close the handle, wait for the port to settle/reappear, reopen
        // and continue the XML session (same reopen pattern as the preloader exec).
        try {
            appendLog("DA stage 1 is exec'ing -- waiting for its CMD:START announcement...")
            da.expectStart()
            appendLog("[DA] CMD:START received and acked -- the XML DA session is alive.")
        } catch (first: Exception) {
            appendLog(
                "Stage-1 bring-up interrupted after JUMP_DA (${first.message ?: "error"}) -- " +
                    "waiting for the DA port to settle / re-enumerate..."
            )
            runCatching { mtkTransport.close() }
            val dev = x135gWaitForDevice(15_000L)
            if (!mtkTransport.ensurePermission(dev)) throw IllegalStateException("USB permission denied for the re-enumerated DA port.")
            if (!mtkTransport.open(dev)) throw IllegalStateException("Could not reopen the MTK USB interface (busy).")
            appendLog("DA port reopened: ${describeUsb(dev)} -- continuing the XML DA session.")
            da.expectStart()
            appendLog("[DA] CMD:START received and acked -- the XML DA session is alive.")
        }
        // SET-RUNTIME-PARAMETER carries the initialize_dram flag. mtkclient hardcodes
        // YES (correct on a BROM link where the DA must bring DRAM up). On a preloader
        // link the device's OWN preloader already initialized live LPDDR4, and the
        // X135G DA1 -- verified from the actual loader image, which embeds the full
        // LPDDR4 init code and parses da/adv/initialize_dram -- stalls exactly here
        // when told to re-initialize live DRAM. So start with the flag that matches
        // the boot mode; if the DA stays silent, drain and try the other variant once.
        var initDram = mtkBrom.isBrom
        try {
            da.setupEnv(initDram)
            appendLog("[DA] SET-RUNTIME-PARAMETER accepted (initialize_dram=${if (initDram) "YES" else "NO"}).")
        } catch (e: Exception) {
            appendLog(
                "No response with initialize_dram=${if (initDram) "YES" else "NO"} " +
                    "(${e.message ?: "error"}) -- draining and trying the ${if (initDram) "NO" else "YES"} variant..."
            )
            val drained = runCatching { da.drainPending() }.getOrDefault(ByteArray(0))
            if (drained.isNotEmpty()) {
                appendLog(
                    "[DA] late reply drained (${drained.size} bytes): " +
                        String(drained, Charsets.UTF_8).trimEnd('\u0000').take(160)
                )
            }
            initDram = !initDram
            try {
                da.setupEnv(initDram)
                appendLog("[DA] SET-RUNTIME-PARAMETER accepted with the alternate variant (initialize_dram=${if (initDram) "YES" else "NO"}).")
            } catch (e2: Exception) {
                throw IllegalStateException(
                    "The DA stage 1 acknowledged CMD:START but stays silent for XML commands " +
                        "(both initialize_dram variants tried: ${e2.message ?: "no response"}). " +
                        "Retry in the other boot mode -- BROM: hold Vol+ / Vol- while plugging (auth + preloader " +
                        "files selected); preloader: press no button while plugging -- and share this log."
                )
            }
        }
        var bringUpPhase = "stage-1 host setup (HOST-SUPPORTED-COMMANDS / NOTIFY-INIT-HW / SET-HOST-INFO)"
        try {
            da.setupHost()
            bringUpPhase = "stage-2 BOOT-TO transfer (${da2.size} bytes -> 0x${da2Region.startAddr.toString(16).uppercase()})"
            appendLog("Uploading DA stage 2 (${da2.size} bytes) to 0x${da2Region.startAddr.toString(16).uppercase()}...")
            da.bootTo(da2Region.startAddr, da2)
            appendLog("[DA] Stage 2 transferred and accepted (CMD:END OK + CMD:START) -- successfully booted to stage 2.")
            // mtkclient upload_da tail: host-capability + hw-init re-announce on the live
            // DA2 (dialog-level rejections are tolerated inside MtkDaXml -- the Samsung
            // v6 agent answers ERR!UNSUPPORTED here), then the USB speed bump, then SLA.
            bringUpPhase = "post-transfer DA2 setup re-announce (HOST-SUPPORTED-COMMANDS / NOTIFY-INIT-HW)"
            da.setupHwInit()
            bringUpPhase = "USB speed negotiation (CAN-HIGHER-USB-SPEED)"
            da.bumpUsbSpeed()
        } catch (e: Exception) {
            appendLog("booting device to da: FAIL -- ${e.message ?: "error"}")
            appendLog(
                "Context: stage-1 XML session was alive (CMD:START + SET-RUNTIME-PARAMETER accepted) and the " +
                    "failure happened in: $bringUpPhase. " +
                    "Retry once with a fresh cable plug before diagnosing further."
            )
            throw e
        }
        appendLog("booting device to da: OK")

        // mtkclient upload_da order: DA-stage SLA first, GET-HW-INFO after -- an agent
        // with DA.SLA enabled refuses further commands until the signature is accepted.
        da.handleDaSla(da2)

        val hw = da.getHwInfo()
        appendLog(
            storageLine(hw) +
                if (hw.cid.isNotEmpty()) " | Flash ID: ${hw.cid.take(32)} ${cidAscii(hw.cid)}" else ""
        )
        // mtkclient upload_da tail: reinit(True) re-reads GET-HW-INFO, then
        // check_lifecycle() queries EMMC-CONTROL / LIFE-CYCLE-STATUS. Both are
        // read-only; the lifecycle probe is informational only (UFS agents may
        // not implement EMMC-CONTROL -- the result is never fatal here).
        runCatching { da.checkLifecycle() }
            .onSuccess { healthy ->
                appendLog(if (healthy) "Life cycle status: OK" else "Life cycle status: not reported (non-fatal)")
            }
            .onFailure { appendLog("Life cycle status: probe skipped (${it.message ?: "unsupported"})") }

        val parts = da.readPartitionTable()
        appendLog("Partition table : OK [${parts.size}]")
        // Gate 2 -- read-only GPT sanity checks + the partition-presence report the
        // service gates rely on. Zero writes.
        // verifyGate2 / MtkGptVerify.verify never throw for a bad GPT -- every check reports
        // its own OK/FAILED line below. This catch is only for a real transport failure while
        // reading the raw primary/backup windows (readFlash IOException), not for GPT content.
        // Its return value is the REAL partition list (decoded from the raw GPT entries),
        // which is what the UI should show -- not the DA's possibly-truncated `parts`.
        val fullParts = runCatching { verifyGate2(da, parts) }
            .onFailure { appendLog("GPT verification : could not read the raw GPT windows -- ${it.message}") }
            .getOrDefault(parts)

        // Read-only device-info pass (same order the reference tools show):
        // 1) SLA PROP straight from the agent -- DISABLED means no SLA gate is active.
        val slaProp = runCatching { da.getSlaPropertyText() }.getOrNull()
        appendLog(
            "SLA PROP : " + (slaProp?.uppercase() ?: "NOT REPORTED") +
                (if (slaProp != null && slaProp.contains("DISABLED", true)) "  (معطل)" else "")
        )
        // 2) Android build properties read from build.prop data on the flash (read-only).
        val props = runCatching { da.readDeviceProps(fullParts) }.getOrElse {
            appendLog("Reading Device Info : failed -- ${it.message ?: "read error"}")
            emptyMap()
        }
        if (props.isNotEmpty()) {
            appendLog("Reading Device Info : OK [${props["fs"] ?: "UNKNOWN FS"}]")
            deviceInfoLines(props).forEach { appendLog(it) }
        } else {
            appendLog("Reading Device Info : لم تُعثر على خصائص داخل النطاق المفحوص (قراءة فقط، غير مؤثرة)")
        }

        mtkDa = da
        mtkDaFile = daFile
        mtkDaRaw = daRaw
        mtkPartitions = fullParts
        mtkLastProps = props
        val info = buildString {
            append(mtkBrom.describe())
            append("\nActive Sec Flag : ")
            append(
                buildList {
                    if (mtkBrom.targetConfig.sbc) add("SBC")
                    if (mtkBrom.targetConfig.sla) add("SLA")
                    if (mtkBrom.targetConfig.daa) add("DAA")
                    if (mtkBrom.targetConfig.cert) add("CERT")
                }.joinToString(",").ifEmpty { "none" }
            )
            append("\nSLA PROP : ")
            append(slaProp?.uppercase() ?: "NOT REPORTED")
            append("\n")
            append(storageLine(hw))
            if (hw.cid.isNotEmpty()) append(" | Flash ID: ${hw.cid.take(32)} ${cidAscii(hw.cid)}")
            deviceInfoLines(props).forEach {
                append("\n")
                append(it)
            }
        }
        _uiState.update {
            it.copy(
                x135gConnected = true,
                x135gDaReady = true,
                x135gHwCode = mtkBrom.hwCode,
                x135gInfoText = info,
                x135gPartitions = fullParts,
                x135gSelectedPartition = "",
                x135gSelectedPartitions = emptySet()
            )
        }
        appendLog("X135G ready: ${fullParts.size} partitions read. FRP / format / read / write are available now.")
    }

    /** "- Storage : LU0: 4.00MB | LU1: 4.00MB | LU2: 59.59GB | Sector: 4096B" (UFS) or the
     *  eMMC equivalent. GET-HW-INFO already returns the real on-device logical sector size
     *  in hw.blockSize (MtkDaXml.getHwInfo, field "block_size") -- it was being read but
     *  never surfaced in the log. This is required to confirm before any future GPT-rebuild
     *  write (512 vs 4096-byte sectors changes every LBA in a rebuilt table). */
    private fun storageLine(hw: MtkDaXml.StorageInfo): String {
        val b1 = if (hw.boot1Size > 0) formatBytes(hw.boot1Size) else "n/a"
        val b2 = if (hw.boot2Size > 0) formatBytes(hw.boot2Size) else "n/a"
        val user = if (hw.userSize > 0) formatBytes(hw.userSize) else "n/a"
        val sector = " | Sector: ${hw.blockSize}B"
        return when {
            hw.type.equals("UFS", true) -> "- Storage : LU0: $b1 | LU1: $b2 | LU2: $user$sector"
            hw.type.equals("EMMC", true) -> "- Storage : BOOT1: $b1 | BOOT2: $b2 | USER: $user$sector"
            else -> "- Storage : ${hw.type} | USER: $user$sector"
        }
    }

    /** Decodes the printable ASCII embedded in the flash CID (UFS IDs read as plain text,
     *  e.g. 4B4D3550... -> "KM5P9001DM-B424"). */
    private fun cidAscii(cid: String): String {
        val clean = cid.trim().removePrefix("0x")
        if (clean.length < 16 || clean.any { Character.digit(it, 16) < 0 }) return ""
        val sb = StringBuilder()
        for (chunk in clean.chunked(2)) {
            val v = chunk.toIntOrNull(16) ?: continue
            val c = v.toChar()
            if (c in '!'..'~') sb.append(c)
        }
        val ascii = sb.toString().trim()
        return if (ascii.length >= 4) "($ascii)" else ""
    }

    /** Formats the device-info fields found on the flash (reference-tool style lines). */
    private fun deviceInfoLines(props: Map<String, String>): List<String> {
        val lines = mutableListOf<String>()
        props["marketName"]?.let { lines.add("- Market Name : $it") }
        props["model"]?.let { lines.add("- Model : $it") }
        props["manufacturer"]?.let { lines.add("- Manufacturer : $it") }
        props["brand"]?.let { lines.add("- Brand : $it") }
        props["device"]?.let { lines.add("- Device : $it") }
        props["product"]?.let { lines.add("- Product : $it") }
        props["android"]?.let { android ->
            var line = "- Android Version : $android"
            props["sdk"]?.let { line += " [SDK:$it]" }
            props["oneui"]?.let { line += " [ONEUI:${formatOneUi(it)}]" }
            lines.add(line)
        }
        props["securityPatch"]?.let { lines.add("- Security Patch : $it") }
        props["buildId"]?.let { lines.add("- Build ID : $it") }
        props["displayId"]?.let { lines.add("- Display ID : $it") }
        props["buildDate"]?.let { lines.add("- Build Date : $it") }
        props["fingerprint"]?.let { lines.add("- Fingerprint : $it") }
        return lines
    }

    /** OneUI compact code (e.g. "80000") -> "8.0.0"; anything else passes through. */
    private fun formatOneUi(raw: String): String {
        val n = raw.toLongOrNull() ?: return raw
        if (n < 10000) return raw
        return "${n / 10000}.${(n / 100) % 100}.${n % 100}"
    }

    /** Gate 2 -- read-only GPT sanity verification (primary header parse + CRC, backup
     *  header parse + entry-array match, every extent inside the user area) plus the
     *  presence report for the partitions the service gates touch. Zero writes.
     *
     *  Returns the full, real partition list: decoded straight from the raw, CRC-validated
     *  GPT entry array (primary preferred, backup as fallback), NOT the DA's READ-PARTITION-
     *  TABLE answer -- some agents (the Samsung X135G one included) reply to that command
     *  with a short, fixed list regardless of what's actually on the disk, which is why the
     *  UI used to get stuck at "2 partitions" while "GPT check: entries=64 OK" sat right above
     *  it in the same log. [parts] (the DA's list) is only the last-resort fallback now. */
    private fun verifyGate2(da: MtkDaXml, parts: List<MtkPartition>): List<MtkPartition> {
        val user = da.storage.userSize
        // Real on-device logical sector size (GET-HW-INFO's block_size, UFS floor 4096B
        // per JEDEC) -- MtkGptVerify used to hardcode 512, which parses both the primary
        // and backup headers at the wrong byte offset on this UFS device and reports a
        // false "signature missing" even when the on-flash GPT is intact.
        val sectorSize = da.storage.blockSize.takeIf { it > 0 } ?: 512L
        appendLog("GPT verification : using sector size ${sectorSize}B (from GET-HW-INFO)")
        val primary = da.readFlash(da.storage.partType, 0, 34L * sectorSize)
        val winStart = MtkGptVerify.backupWindowStart(user, sectorSize)
        val backup = if (user > 33L * sectorSize) {
            da.readFlash(da.storage.partType, winStart, user - winStart)
        } else ByteArray(0)
        MtkGptVerify.verify(
            primary, backup,
            winStart,
            parts, user, sectorSize
        ).forEach { appendLog(it) }

        // Decode the entries ourselves: primary window starts at absolute byte 0, header at
        // LBA1 (= sectorSize); backup window starts at winStart, header at backupHeaderOffset.
        val fromPrimary = MtkGptVerify.decodeEntries(primary, sectorSize.toInt(), 0L, sectorSize)
        val full = fromPrimary.ifEmpty {
            val backupHeaderOff = (MtkGptVerify.backupHeaderOffset(user, sectorSize) - winStart).toInt()
            MtkGptVerify.decodeEntries(backup, backupHeaderOff, winStart, sectorSize)
        }.ifEmpty { parts }
        if (full !== parts) {
            appendLog("GPT entries decoded from raw table : ${full.size} real partitions (DA reported ${parts.size})")
        }

        val wanted = listOf("frp", "misc", "userdata", "para", "ro")
        appendLog(
            "Gate targets : " + wanted.joinToString(" | ") { n ->
                "$n ${if (full.any { it.name.equals(n, true) }) "OK" else "MISSING"}"
            }
        )
        return full
    }

    private fun x135gDaOrThrow(): MtkDaXml =
        mtkDa ?: throw IllegalStateException("Not connected. Connect from the X135G tab first (Boot Device / Read Info button).")

    /** Every X135G operation boots on demand: with no live DA session it runs the full
     *  BROM/preloader connect flow (which itself waits up to 30 s for the MTK port), so
     *  any button pressed before the cable is plugged still succeeds once the device
     *  shows up. The connect flow also (re)fills the Device Identity panel. */
    private suspend fun x135gEnsureDa(): MtkDaXml {
        mtkDa?.let { return it }
        appendLog("No active DA session -- booting the device automatically (Boot Device / Read Info flow, waits up to 30 s for the port)...")
        x135gConnectInternal()
        return mtkDa ?: throw IllegalStateException("The DA did not come up; see the log above for the failure reason.")
    }

    private fun x135gPartitionOrThrow(name: String): MtkPartition =
        mtkPartitions.firstOrNull { it.name.equals(name, ignoreCase = true) }
            ?: throw IllegalStateException("Partition '$name' not found in the device's partition table.")

    /** Reads a whole partition (streamed, never fully buffered) to a SAF document. */
    fun x135gSavePartition(name: String, destUri: Uri) {
        runTask("X135G: Read partition '$name'") {
            val da = x135gEnsureDa()
            val part = x135gPartitionOrThrow(name)
            appendLog("Reading '${part.name}' (${formatBytes(part.sizeBytes)} at 0x${part.startByte.toString(16).uppercase()})...")
            context.contentResolver.openOutputStream(destUri, "w")?.use { out ->
                da.readFlashTo(da.storage.partType, part.startByte, part.sizeBytes, out)
            } ?: throw IllegalStateException("Could not open the destination file for writing.")
            appendLog("Partition saved: ${destUri.lastPathSegment}")
        }
    }

    /** Writes a partition image file (padded to 512-byte blocks) into its partition.
     *  The image size is probed via SAF BEFORE reading it into memory (crash guard). */
    fun x135gWritePartition(name: String, imageUri: Uri) {
        runTask("X135G: Write partition '$name'") {
            requireOperationAuthorized("flash_partition")
            val da = x135gEnsureDa()
            val part = x135gPartitionOrThrow(name)
            val cap = minOf(part.sizeBytes, 512L * 1024 * 1024)
            val declared = queryUriSize(imageUri)
            if (declared != null && declared > cap) {
                throw IllegalStateException(
                    "Image (${formatBytes(declared)}) is larger than partition '${part.name}' " +
                        "(${formatBytes(part.sizeBytes)})" +
                        (if (part.sizeBytes > cap) " -- and above the ${formatBytes(cap)} write cap of this flow" else "") + "."
                )
            }
            val data = openInputStreamOrThrow(imageUri).use { it.readBytes() }
            if (data.isEmpty()) throw IllegalStateException("The selected image file is empty.")
            if (data.size.toLong() > part.sizeBytes) {
                throw IllegalStateException(
                    "Image (${formatBytes(data.size.toLong())}) is larger than partition " +
                        "'${part.name}' (${formatBytes(part.sizeBytes)})."
                )
            }
            if (data.size > 512 * 1024 * 1024) {
                throw IllegalStateException("Images above 512 MB are not supported by this write flow.")
            }
            appendLog("Writing ${formatBytes(data.size.toLong())} into '${part.name}' at 0x${part.startByte.toString(16).uppercase()}...")
            da.writeFlash(da.storage.partType, part.startByte, data)
            appendLog("Operation completed successfully.")
        }
    }

    fun x135gErasePartition(name: String) {
        runTask("X135G: Erase partition '$name'") {
            requireOperationAuthorized("erase_partition")
            val da = x135gEnsureDa()
            val part = x135gPartitionOrThrow(name)
            appendLog("Erasing '${part.name}' (${formatBytes(part.sizeBytes)})...")
            // ERASE-PARTITION is not in mtkclient's XML flow (it only speaks range-based
            // ERASE-FLASH), so a rejection here must not kill the op: fall back to the raw
            // range erase -- the same pattern x135gEraseFrp and the safe-erase path use.
            // sendCommand drains the ERR!UNSUPPORTED sequence first, so the retry starts
            // on a clean dialog.
            runCatching { da.erasePartition(part.name) }
                .onFailure {
                    appendLog("ERASE-PARTITION rejected (${it.message}) -- retrying with a raw range erase...")
                    da.eraseFlash(da.storage.partType, part.startByte, part.sizeBytes)
                }
            appendLog("Operation completed successfully.")
        }
    }

    /** FRP removal on MTK: erase the device's own frp partition through the DA. Boots the
     *  device on demand (waits up to 30 s for the port) if no DA session is live. */
    fun x135gEraseFrp() {
        runTask("X135G: Erase FRP") {
            requireOperationAuthorized("flash_frp")
            val da = x135gEnsureDa()
            val target = mtkPartitions.firstOrNull { it.name.equals("frp", ignoreCase = true) }
                ?: throw IllegalStateException("No 'frp' partition found in the device's partition table.")
            appendLog("Erasing the FRP partition (${formatBytes(target.sizeBytes)})...")
            runCatching { da.erasePartition(target.name) }
                .onFailure {
                    appendLog("ERASE-PARTITION rejected (${it.message}) -- retrying with a raw range erase...")
                    da.eraseFlash(da.storage.partType, target.startByte, target.sizeBytes)
                }
            appendLog("FRP erased. After flashing/wiping, the device will no longer ask for the previous Google account.")
        }
    }

    /** Format = the verified BCB step only: backup misc, write the AOSP bootloader_message
     *  (command "boot-recovery" + --wipe_data), READ BACK to verify, then reboot -- the
     *  tablet's own recovery wipes + rebuilds userdata at full size. (The Patch MDM step
     *  was removed for now; FRP has its own button.) Boots on demand like every op. */
    fun x135gFormatWipe() {
        runTask("X135G: Format (BCB -> misc + reboot)") {
            val t0 = System.currentTimeMillis()
            requireOperationAuthorized("factory_reset")
            val da = x135gEnsureDa()
            val part = x135gPartitionOrThrow("misc")
            val (command, recovery) = MtkBcb.presetFactoryReset()
            appendLog("Format... (misc: command=\"$command\")")
            val img = MtkBcb.build(command, recovery)
            if (img.size > part.sizeBytes) throw IllegalStateException("misc partition smaller than the 2 KB BCB.")
            val original = da.readFlash(da.storage.partType, part.startByte, MtkBcb.SIZE.toLong())
            val backup = File(mtkCacheDir(), "misc_bcb_backup_${System.currentTimeMillis()}.bin")
            backup.writeBytes(original)
            da.writeFlash(da.storage.partType, part.startByte, img)
            val parsed = MtkBcb.parse(da.readFlash(da.storage.partType, part.startByte, MtkBcb.SIZE.toLong()))
            if (parsed == null || parsed.command != command) {
                throw IllegalStateException("BCB read-back does not show the written command -- FAILED (original misc saved as ${backup.name}).")
            }
            appendLog("Format... [OK] (verified: magic + command read back; original misc backed up as ${backup.name})")
            appendLog("Rebooting to apply the BCB flag -- the tablet's own recovery wipes ALL user data...")
            da.reboot()
            appendLog("Reboot OK")
            appendLog("All Tasks Completed -- Elapsed ${fmtElapsed(System.currentTimeMillis() - t0)}")
            // The DA session is gone after the reboot.
            x135gResetSessionState()
        }
    }

    fun x135gReboot() {
        runTask("X135G: Reboot") {
            val da = x135gEnsureDa()
            appendLog("Rebooting the tablet to normal mode...")
            da.reboot()
            x135gResetSessionState()
        }
    }

    // ==============================================================================
    // Gate 0 -- "Use EMI preloader from device": cache + save + show-folder
    // ==============================================================================

    private fun mtkCacheDir(): File = File(context.filesDir, "mtk_cache").apply { mkdirs() }

    /** Newest cached device preloader matching the HW code (saved by "Save EMI preloader
     *  from device"). Naming: <model>_0x<hwcode>_emi_preloader.bin */
    private fun findCachedEmiPreloader(hwCode: Int): File? {
        val suffix = "_0x${hwCode.toString(16)}_emi_preloader.bin"
        return mtkCacheDir().listFiles()
            ?.filter { it.name.lowercase().endsWith(suffix.lowercase()) }
            ?.maxByOrNull { it.lastModified() }
    }

    /** Reads the device's OWN preloader from boot0 (UFS LUN0 / eMMC BOOT1) through the
     *  running DA and stores it in the app cache. This cache is what makes later
     *  BROM-mode sessions work with no external preloader file. */
    fun x135gSaveEmiPreloader() {
        runTask("X135G: Save EMI preloader from device") {
            val da = x135gEnsureDa()
            val len = if (da.storage.boot1Size in 1..(16L * 1024 * 1024)) da.storage.boot1Size else 4L * 1024 * 1024
            appendLog("Reading the device's own preloader from boot0 (${da.storage.boot1PartType}, ${formatBytes(len)})...")
            val dump = da.readFlash(da.storage.boot1PartType, 0, len)
            if (dump.all { it == 0.toByte() }) {
                throw IllegalStateException("boot0 read back all zeros -- empty preloader dump, aborting.")
            }
            val pl = runCatching { MtkPreloaderFile.parse(dump) }.getOrNull()
            if (pl != null) appendLog(pl.describe())
            else appendLog("WARNING: the dump does not carry the standard preloader container header -- saved raw (raw-shellcode rules apply when booting it).")
            val model = mtkLastProps["model"]?.takeIf { it.isNotBlank() } ?: "mtk"
            val f = File(mtkCacheDir(), "${model}_0x${mtkBrom.hwCode.toString(16)}_emi_preloader.bin")
            f.writeBytes(dump)
            _uiState.update {
                it.copy(
                    x135gEmiSavedPath = f.absolutePath,
                    x135gEmiInfoText = "EMI preloader cached:\n${f.name} (${formatBytes(f.length())})" +
                        (pl?.let { p -> "\nload 0x${java.lang.Integer.toHexString(p.loadAddr).uppercase()}" } ?: "") +
                        "\n(EMI/DRAM parameters live inside this preloader body; DRAM is only initialized from them on the BROM path.)"
                )
            }
            appendLog("EMI preloader saved: ${f.absolutePath}")
            appendLog("Later BROM-mode sessions with \"Use EMI preloader from device\" ON will boot from this cached preloader automatically.")
        }
    }

    /** "Show folder" -- lists the app-private cache folder (backups + EMI dumps). */
    fun x135gShowCacheFolder() {
        runTask("X135G: Cache folder") {
            val dir = mtkCacheDir()
            appendLog("Cache folder: ${dir.absolutePath}")
            val files = dir.listFiles()?.sortedByDescending { it.lastModified() } ?: emptyList()
            if (files.isEmpty()) appendLog("  (empty -- nothing cached yet)")
            files.take(10).forEach { appendLog("  - ${it.name} (${formatBytes(it.length())})") }
            if (files.size > 10) appendLog("  ... and ${files.size - 10} more")
            _uiState.update { it.copy(x135gEmiSavedPath = dir.absolutePath) }
        }
    }

    fun setX135gEmiMode(mode: String) {
        _uiState.update { it.copy(x135gEmiMode = mode) }
        appendLog(
            if (mode == "device") "Connection mode: Use EMI preloader from device (no preloader file needed in preloader mode)."
            else "Connection mode: External preloader file (classic manual flow)."
        )
    }

    fun x135gResolveEmiDialog() {
        _uiState.update { it.copy(x135gEmiDialog = null) }
    }

    // ==============================================================================
    // Gate 3 -- Format = the verified BCB step (implemented in x135gFormatWipe above).
    // The old multi-step service chain (direct userdata erase / FRP / Patch MDM) was
    // removed per request -- FRP keeps its own button, Patch MDM is dropped for now.
    // ==============================================================================

    /** SAF size probe BEFORE a picked image is read into memory -- reading a multi-GB
     *  file with readBytes() was producing OutOfMemoryError crashes. */
    private fun queryUriSize(uri: Uri): Long? = runCatching {
        context.contentResolver.query(uri, arrayOf(OpenableColumns.SIZE), null, null, null)?.use { c ->
            if (c.moveToFirst() && !c.isNull(0)) c.getLong(0) else null
        }
    }.getOrNull()

    /** mm:ss elapsed stamp, reference-tool style ("Elapsed 00m:05s"). */
    private fun fmtElapsed(ms: Long): String =
        String.format(Locale.US, "%02dm:%02ds", ms / 60000, (ms % 60000) / 1000)

    /** True when a block reads back erased (all 0x00 or all 0xFF). */
    private fun isErased(data: ByteArray): Boolean =
        data.all { it == 0.toByte() } || data.all { it == (-1).toByte() }

    // ==============================================================================
    // Gate 4 -- "Write BCB / RO / MISC / PARA" dialog functions
    // ==============================================================================

    /** Reads and parses the current bootloader_message of misc (BCB tab display). */
    fun x135gReadBcb() {
        runTask("X135G: Read BCB (misc)") {
            val da = x135gEnsureDa()
            val part = x135gPartitionOrThrow("misc")
            val block = da.readFlash(da.storage.partType, part.startByte, MtkBcb.SIZE.toLong())
            val info = MtkBcb.parse(block)
            if (info == null) {
                appendLog("misc carries no recognizable bootloader_message (all zeros = clean).")
                _uiState.update { it.copy(x135gBcbInfo = null) }
            } else {
                appendLog("Current BCB [${info.variant}]:")
                appendLog("  command   = \"${info.command}\"")
                if (info.status.isNotBlank()) appendLog("  status    = \"${info.status}\"")
                if (info.recovery.isNotBlank()) appendLog("  recovery  = ${info.recovery.replace("\n", " | ")}")
                if (info.stage.isNotBlank()) appendLog("  stage     = \"${info.stage}\"")
                _uiState.update { it.copy(x135gBcbInfo = info) }
            }
        }
    }

    /** Writes a BCB (command + recovery payload) into misc with backup + read-back verify. */
    fun x135gWriteBcb(command: String, recovery: String) {
        runTask("X135G: Write BCB") {
            requireOperationAuthorized("flash_partition")
            val da = x135gEnsureDa()
            val part = x135gPartitionOrThrow("misc")
            appendLog("Write BCB... (misc: command=\"$command\")")
            val img = MtkBcb.build(command, recovery)
            if (img.size > part.sizeBytes) throw IllegalStateException("misc partition smaller than the 2 KB BCB.")
            val original = da.readFlash(da.storage.partType, part.startByte, MtkBcb.SIZE.toLong())
            val backup = File(mtkCacheDir(), "misc_bcb_backup_${System.currentTimeMillis()}.bin")
            backup.writeBytes(original)
            da.writeFlash(da.storage.partType, part.startByte, img)
            val parsed = MtkBcb.parse(da.readFlash(da.storage.partType, part.startByte, MtkBcb.SIZE.toLong()))
            if (parsed == null || parsed.command != command) {
                throw IllegalStateException("BCB read-back does not show the written command -- FAILED (original saved as ${backup.name}).")
            }
            appendLog("Write BCB... [OK] (verified: magic + command read back; original backed up as ${backup.name})")
            _uiState.update { it.copy(x135gBcbInfo = parsed) }
        }
    }

    /** Backs up the first 64 KB (or the whole small partition) to the app cache. */
    fun x135gBackupPartitionToCache(name: String) {
        runTask("X135G: Backup '$name' head to cache") {
            val da = x135gEnsureDa()
            val part = x135gPartitionOrThrow(name)
            val len = minOf(part.sizeBytes, 64L * 1024)
            appendLog("Backing up the first ${formatBytes(len)} of '${part.name}'...")
            val data = da.readFlash(da.storage.partType, part.startByte, len)
            val modelTag = (mtkLastProps["model"] ?: "mtk").replace(Regex("[^A-Za-z0-9._-]"), "_")
            val f = File(mtkCacheDir(), "${modelTag}_${part.name}_head_${System.currentTimeMillis()}.bin")
            f.writeBytes(data)
            appendLog("Backup saved: ${f.absolutePath}")
            _uiState.update { it.copy(x135gEmiSavedPath = f.absolutePath) }
        }
    }

    /** Gate 4 raw image write with a head backup + FULL read-back compare (chunked) --
     *  only then the OK line. Used by the MISC / PARA / RO tabs. */
    fun x135gWriteRawVerified(name: String, imageUri: Uri) {
        runTask("X135G: Write '$name' (verified)") {
            requireOperationAuthorized("flash_partition")
            val da = x135gEnsureDa()
            val part = x135gPartitionOrThrow(name)
            val cap = minOf(part.sizeBytes, 512L * 1024 * 1024)
            val declared = queryUriSize(imageUri)
            if (declared != null && declared > cap) {
                throw IllegalStateException(
                    "Image (${formatBytes(declared)}) is larger than partition '${part.name}' " +
                        "(${formatBytes(part.sizeBytes)})" +
                        (if (part.sizeBytes > cap) " -- and above the ${formatBytes(cap)} write cap of this flow" else "") + "."
                )
            }
            val data = openInputStreamOrThrow(imageUri).use { it.readBytes() }
            if (data.isEmpty()) throw IllegalStateException("The selected image file is empty.")
            if (data.size.toLong() > part.sizeBytes) {
                throw IllegalStateException(
                    "Image (${formatBytes(data.size.toLong())}) is larger than partition " +
                        "'${part.name}' (${formatBytes(part.sizeBytes)})."
                )
            }
            appendLog("Writing ${formatBytes(data.size.toLong())} into '${part.name}' at 0x${part.startByte.toString(16).uppercase()}...")
            val head = da.readFlash(da.storage.partType, part.startByte, minOf(part.sizeBytes, 64L * 1024))
            val backup = File(mtkCacheDir(), "${part.name}_head_backup_${System.currentTimeMillis()}.bin")
            backup.writeBytes(head)
            da.writeFlash(da.storage.partType, part.startByte, data)
            val chunk = 1024L * 1024
            var off = 0L
            while (off < data.size) {
                val n = minOf(chunk, (data.size - off).toLong()).toInt()
                val back = da.readFlash(da.storage.partType, part.startByte + off, n.toLong())
                if (!back.contentEquals(data.copyOfRange(off.toInt(), off.toInt() + n))) {
                    throw IllegalStateException("Read-back mismatch at offset $off -- FAILED (original head saved as ${backup.name}).")
                }
                off += n
            }
            appendLog("Write '${part.name}'... [OK] (verified: ${data.size} bytes read back identical; original head backed up as ${backup.name})")
        }
    }

    /** Gate 4 raw erase with a head backup + erased-pattern sample verification. */
    fun x135gEraseRawVerified(name: String) {
        runTask("X135G: Erase '$name' (verified)") {
            requireOperationAuthorized("erase_partition")
            val da = x135gEnsureDa()
            val part = x135gPartitionOrThrow(name)
            appendLog("Erasing '${part.name}' (${formatBytes(part.sizeBytes)})...")
            val head = da.readFlash(da.storage.partType, part.startByte, minOf(part.sizeBytes, 64L * 1024))
            val backup = File(mtkCacheDir(), "${part.name}_head_backup_${System.currentTimeMillis()}.bin")
            backup.writeBytes(head)
            runCatching { da.erasePartition(part.name) }
                .onFailure {
                    appendLog("ERASE-PARTITION rejected (${it.message}) -- raw range erase instead...")
                    da.eraseFlash(da.storage.partType, part.startByte, part.sizeBytes)
                }
            val n = 4096L.coerceAtMost(part.sizeBytes)
            val sampleOffsets = listOf(0L, part.sizeBytes / 2, (part.sizeBytes - n).coerceAtLeast(0))
            val bad = sampleOffsets.mapNotNull { rel ->
                if (!isErased(da.readFlash(da.storage.partType, part.startByte + rel, n))) "0x${rel.toString(16)}" else null
            }
            if (bad.isNotEmpty()) {
                throw IllegalStateException("erase verification FAILED at ${bad.joinToString()} (original head saved as ${backup.name}).")
            }
            appendLog("Erase '${part.name}'... [OK] (verified: sample sectors read back erased; original head backed up as ${backup.name})")
        }
    }

    private fun x135gResetSessionState() {
        mtkDa = null
        mtkPartitions = emptyList()
        _uiState.update {
            it.copy(
                x135gConnected = false,
                x135gDaReady = false,
                x135gPartitions = emptyList(),
                x135gSelectedPartition = "",
                x135gSelectedPartitions = emptySet()
            )
        }
        runCatching { mtkTransport.close() }
    }

    private fun formatBytes(bytes: Long): String = when {
        bytes >= 1 shl 30 -> String.format(Locale.US, "%.2f GB", bytes / 1073741824.0)
        bytes >= 1 shl 20 -> String.format(Locale.US, "%.2f MB", bytes / 1048576.0)
        bytes >= 1 shl 10 -> String.format(Locale.US, "%.1f KB", bytes / 1024.0)
        else -> "$bytes B"
    }

    private fun queryDisplayName(uri: Uri): String? =
        context.contentResolver.query(uri, arrayOf(android.provider.OpenableColumns.DISPLAY_NAME), null, null, null)
            ?.use { c -> if (c.moveToFirst() && !c.isNull(0)) c.getString(0) else null }

    fun readMtpInfo() {
        runTask("Reading MTP Device Info") {
            // The user pressed the button and is watching the screen, so this is exactly
            // the case the ADB "Allow USB debugging?" prompt is meant for: give it the
            // full wait (same window as the dedicated "Read ADB Info" button), not the
            // short one the silent auto-connect pass uses.
            performFullDeviceInfoRead(fullAdbWait = true)
        }
    }

    /**
     * Reads SN / IMEI / model / firmware / storage over MTP + the AT (modem) port -- exactly
     * what the "Read Info" button does -- and publishes it to the Device Info panel. Returns the
     * resolved serial ("" if none could be read). AT is always the primary source for every
     * field; ADB is only ever consulted as a last-resort IMEI fallback (see below), never to
     * read the rest of the identity.
     *
     * Shared by [readMtpInfo] and the Change Serial / Change CSC flows: both of those run this
     * same background read first, so the device's current identity is already on screen (and
     * passed into the prompt) by the time the user is asked for the new value.
     *
     * [fullAdbWait]: true = wait the full window (20s, same as the dedicated "Read ADB Info"
     * button) for the ADB IMEI fallback below, because a human pressed a button and is
     * watching the screen for the "Allow USB debugging?" prompt -- this is also the only case
     * allowed to pop that prompt (and the USB permission dialog) at all. false (the default,
     * used by the silent on-connect auto-read in [maybeAutoReadInfo] and by the Change Serial /
     * CSC flows) = never prompt: the ADB fallback only fires if the device was already
     * authorized earlier, otherwise info stays AT-only with no popup and no wait. This whole
     * read runs under [runTask], which
     * holds [EdlUiState.isBusy] for its entire duration and blocks every other action in the
     * app while isBusy is true -- so waiting the full 20-60s here on every silent auto-connect
     * would freeze the whole UI for up to a minute on any device without a working modem port,
     * not just look slow. The in-app help (DEVICE IDENTITY panel, "IMEI ظهر Unavailable؟")
     * already documents this split: the automatic pass is a quick best-effort try, and
     * pressing "Read Info" again (or "Read ADB Info") is the deliberate full-length retry.
     */
    /** Rows of the Device Info panel, grouped in sections. A row whose value could not be read
     *  (blank, "NA", "null", "Unknown", "Unavailable", "-" ...) is simply NEVER added, so the
     *  panel only ever shows real, read values and a failed field leaves no empty box behind.
     *  The first source that supplies a label wins, so callers add the best source first. */
    private class IdentityRows {
        private val sections = LinkedHashMap<String, LinkedHashMap<String, String>>()

        fun put(section: String, label: String, value: String?) {
            val v = value.orEmpty().replace(Regex("\\s+"), " ").trim()
            if (!isUsable(v)) return
            sections.getOrPut(section) { LinkedHashMap() }.putIfAbsent(label, v)
        }

        fun get(section: String, label: String): String = sections[section]?.get(label).orEmpty()

        /** True when not a single readable row was collected. */
        fun isEmpty(): Boolean = sections.values.all { it.isEmpty() }

        /** Number of rows outside [section] (the USB descriptor rows are always present). */
        fun countExcept(section: String): Int = sections.filterKeys { it != section }.values.sumOf { it.size }

        /** "[Section]" header followed by "Label: value" lines -- the format the info grid parses. */
        fun toText(): String = sections.entries
            .filter { it.value.isNotEmpty() }
            .joinToString("\n\n") { (title, rows) ->
                "[$title]\n" + rows.entries.joinToString("\n") { "${it.key}: ${it.value}" }
            }

        companion object {
            private val JUNK = setOf("-", "--", "\u2014", "na", "n/a", "null", "(null)", "unknown", "unavailable", "undefined", "none found")
            fun isUsable(v: String): Boolean = v.isNotBlank() && v.lowercase() !in JUNK
        }
    }

    /** One full modem-port read (see [AtCommandTransport.queryIdentity]) with the retries that
     *  make a cold read reliable: the modem port is often not ready right after enumeration, and
     *  an IMEI-less result used to be the most common symptom. Retries only fire when nothing
     *  (or nothing useful) came back, so a healthy read stays a single short pass. */
    private suspend fun readAtIdentity(dev: UsbDevice): Map<String, String> {
        suspend fun once(): Map<String, String> = try {
            AtCommandTransport(context).use { it.queryIdentity(dev) }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            emptyMap()
        }
        var at = once()
        if (at.isEmpty()) { delay(700); at = once() }
        if (at.isEmpty()) { delay(1500); at = once() }
        else if (!at.containsKey("AT+DEVCONINFO") && extractImeis(at).isEmpty()) {
            // The port answered but the main identity command never did: one more full pass.
            delay(500)
            val retry = once()
            if (retry.isNotEmpty()) at = at + retry
        }
        return at
    }

    private suspend fun performFullDeviceInfoRead(fullAdbWait: Boolean = false): String {
        // Information reads are silent on purpose: the result goes to the Device Info panel only.
        // On failure the PREVIOUS read info stays on screen untouched (info persistence policy):
        // only the console explains why the new read produced nothing.
        try {
            val devices = MtpInfoReader.findModemDevices(context)
            val mtpNames = MtpInfoReader.findMtpDevices(context).map { it.deviceName }.toSet()
            if (devices.isEmpty()) {
                appendLog("Read Info: no device found. Connect the phone by USB (MTP or a mode that includes MODEM).")
                return ""
            }
            val usbManager = context.getSystemService(Context.USB_SERVICE) as UsbManager
            var serial = ""
            val sections = ArrayList<String>()
            val allImeis = LinkedHashSet<String>()

            for (listed in devices) {
                val hadPermission = transport.hasPermission(listed)
                val granted = transport.ensurePermission(listed)
                if (!granted) {
                    appendLog("Read Info: USB permission was not granted for ${listed.deviceName}, so nothing could be read from it.")
                    continue
                }
                // Right after the permission dialog the phone's responder is still settling.
                if (!hadPermission) delay(250)
                // Use the freshest handle (the device may have re-enumerated meanwhile).
                val dev = usbManager.deviceList.values.firstOrNull { it.deviceName == listed.deviceName } ?: listed

                // ---- 1) Modem (AT) port: the primary source for every field ----
                val at = readAtIdentity(dev)
                val devRaw = at["AT+DEVCONINFO"].orEmpty()
                // Samsung AT+DEVCONINFO answers with KEY(value) pairs.
                val kv = LinkedHashMap<String, String>()
                Regex("([A-Z0-9_]+)\\(([^)]*)\\)").findAll(devRaw)
                    .forEach { kv[it.groupValues[1]] = it.groupValues[2].replace(Regex("\\s+"), "").trim() }
                fun k(key: String): String = kv[key].orEmpty().takeIf { IdentityRows.isUsable(it) }.orEmpty()
                fun v(vararg keys: String): String {
                    for (key in keys) {
                        val txt = at[key].orEmpty().lines()
                            .map { it.trim().replace(Regex("^\\+[A-Za-z]+:\\s*"), "") }
                            .filter { it.isNotEmpty() }
                            .joinToString(" | ")
                        if (txt.isNotBlank()) return txt
                    }
                    return ""
                }

                val imeis = LinkedHashSet<String>()
                imeis.addAll(extractImeis(at))
                val modemSerial = k("SN")
                // ATI = "Manufacturer: ... / Model: ... / Revision: ... / IMEI: ..." (see extractImeis).
                fun ati(label: String): String =
                    Regex("(?im)^\\s*" + label + "\\s*:\\s*(.+?)\\s*$").find(at["ATI"].orEmpty())?.groupValues?.get(1).orEmpty()
                var model = k("MN").ifBlank { v("AT+CGMM") }.ifBlank { ati("Model") }
                var maker = v("AT+CGMI").ifBlank { ati("Manufacturer") }
                var usbSerial = runCatching { dev.serialNumber }.getOrNull().orEmpty()
                var mtpVersion = ""

                // ---- 2) MTP: only as a fallback for what the modem port did not supply ----
                // (it used to run first and, when the phone's MTP responder was slow, cost 5-15 s
                // on every read for values the modem port already had).
                val needMtp = dev.deviceName in mtpNames &&
                    (at.isEmpty() || model.isBlank() || maker.isBlank() || (modemSerial.isBlank() && usbSerial.isBlank()))
                if (needMtp) {
                    val mtp = runCatching { MtpDeviceInfoReader.read(usbManager, dev) }.getOrNull()
                    if (mtp != null) {
                        if (maker.isBlank()) maker = mtp.manufacturer
                        if (model.isBlank()) model = mtp.model
                        mtpVersion = mtp.deviceVersion
                        // mtp.serial is intentionally never preferred: on many Samsung devices it is
                        // a vendor-specific value, not the real serial number.
                        if (usbSerial.isBlank() && mtp.serial.isNotBlank()) usbSerial = mtp.serial
                    }
                }
                // Last fallbacks: the USB descriptor strings (the product string is often just a
                // generic "SAMSUNG_Android", so it is never used as a model).
                if (maker.isBlank()) maker = runCatching { dev.manufacturerName }.getOrNull().orEmpty()
                if (model.isBlank()) {
                    model = runCatching { dev.productName }.getOrNull().orEmpty().takeIf { !it.contains("android", true) }.orEmpty()
                }

                // ---- 3) Last-resort IMEI source: ADB (only if the device exposes an ADB interface) ----
                val hasAdbInterface = (0 until dev.interfaceCount).any { i ->
                    val itf = dev.getInterface(i)
                    itf.interfaceClass == 0xFF && itf.interfaceSubclass == 0x42 && itf.interfaceProtocol == 0x01
                }
                // Diagnostics for the "no IMEI" message below -- only ever used when imeis is
                // still empty after this block, so they cost nothing on a normal successful read.
                var adbAttempted = false
                var adbConnected = false
                var adbSawPermissionError = false
                if (imeis.isEmpty() && hasAdbInterface) {
                    // The modem explicitly reporting "no IMEI" (Wi-Fi only model) is a strong hint that
                    // waiting the full 20 s for a USB-debugging prompt is pointless.
                    val modemSaysNoImei = kv.containsKey("IMEI") && normalizeImeis(kv["IMEI"].orEmpty()).isEmpty()
                    val prevQuiet = quietInfoRead
                    quietInfoRead = true
                    adbAttempted = true
                    try {
                        adbConnected = adbClient.connect(
                            authWaitSeconds = if (fullAdbWait) (if (modemSaysNoImei) 8 else 20) else 4,
                            allowPermissionPrompt = fullAdbWait
                        )
                        if (adbConnected) {
                            // android.os.IPhoneSubInfo's AIDL transaction code for getImei()/getDeviceId()
                            // is NOT stable across Android/OneUI versions -- every multi-SIM or security
                            // method Google or Samsung inserted earlier in the interface shifts it, so
                            // "service call iphonesubinfo 1" (the code that only ever matched old Android)
                            // silently returns an empty, data-less Parcel on most phones built after it --
                            // which is exactly why this fallback used to fail with nothing in the console
                            // to explain it. Walk the whole range codes have actually shipped at (1-7),
                            // each also tried in the slotted getImeiForSlot(int slot) shape some versions
                            // require (one trailing i32 argument = slot 0), and stop at the first one that
                            // actually parses into a plausible IMEI. Both ADB-side sources go through
                            // normalizeImeis() so an IMEISV (16 digits) is cut back to the real 15-digit
                            // IMEI, same as the modem reads.
                            // ONE shell round trip for every source instead of ~16 separate ones (each
                            // of those cost a full ADB exchange, which is a big part of why a read that
                            // fell through to ADB took so long). Sections are tagged with marker lines
                            // so each Parcel / property block is parsed on its own -- parseParcelDigits
                            // would otherwise glue the digits of different transaction codes together.
                            val script = buildString {
                                for (code in 1..7) {
                                    append("echo '#S$code'; service call iphonesubinfo $code; ")
                                    append("echo '#T$code'; service call iphonesubinfo $code i32 0; ")
                                }
                                append("echo '#P'; ")
                                append("getprop ril.imei; getprop ril.imei1; getprop persist.radio.imei; ")
                                append("getprop persist.radio.imei1; getprop persist.vendor.radio.imei; ")
                                append("getprop vendor.radio.imei1; getprop ro.ril.oem.imei; getprop gsm.imei; ")
                                // Unisoc/MediaTek RILs (several Tab A SKUs are not Qualcomm) use these.
                                append("getprop persist.vendor.radio.imei1; getprop persist.sys.imei; ")
                                append("getprop ril.ICC_IMEI; getprop vendor.ril.IMEI; ")
                                // dumpsys prints the service's cached state instead of going through the
                                // Binder permission check that "service call" hits.
                                append("echo '#D'; dumpsys iphonesubinfo 2>/dev/null")
                            }
                            val all = adbClient.shell(script, timeoutMs = 20000)
                            if (all.contains("Permission Denial", true) || all.contains("SecurityException", true)) {
                                adbSawPermissionError = true
                            }
                            val propIdx = all.indexOf("#P")
                            val dumpIdx = all.indexOf("#D")
                            val svcText = if (propIdx >= 0) all.substring(0, propIdx) else all
                            val propText = if (propIdx >= 0) all.substring(propIdx, if (dumpIdx > propIdx) dumpIdx else all.length) else ""
                            val dumpText = if (dumpIdx >= 0) all.substring(dumpIdx) else ""

                            var viaService: String? = null
                            for (block in svcText.split(Regex("(?m)^#[ST]\\d+\\s*$"))) {
                                viaService = parseParcelDigits(block)?.let { normalizeImeis(it).firstOrNull() }
                                if (viaService != null) break
                            }
                            val viaProp = propText.lines()
                                .filter { !it.startsWith("#") }
                                .mapNotNull { ln -> normalizeImeis(ln).firstOrNull() }
                                .firstOrNull()
                            val viaDump = Regex("(?i)imei\\w*\\s*[:=]\\s*([0-9]{14,16})").find(dumpText)
                                ?.groupValues?.get(1)?.let { normalizeImeis(it).firstOrNull() }
                            (viaService ?: viaProp ?: viaDump)?.let { imeis.add(it) }
                        }
                    } finally {
                        runCatching { adbClient.close() }
                        quietInfoRead = prevQuiet
                    }
                }

                // ---- 4) Build the panel rows (unreadable fields are skipped, never shown empty) ----
                val shownSerial = modemSerial.ifBlank { usbSerial }
                if (shownSerial.isNotBlank()) serial = shownSerial
                allImeis.addAll(imeis)

                // AT+VERSNAME=3,2,3 -> Android/OS version ("+VERSNAME:3,2,3,14" -> "14").
                val osVer = at["AT+VERSNAME=3,2,3"].orEmpty()
                    .lines().firstOrNull { it.contains("+VERSNAME", ignoreCase = true) }
                    ?.substringAfterLast(',')?.trim()?.filter { it.isDigit() }
                    ?.takeIf { it.length in 1..2 }
                // AT+PRECONFG=1,0 -> Sales Code (CSC).
                val csc = Regex("\\+PRECONFG:\\s*1,\\s*([A-Za-z]{3})").find(at["AT+PRECONFG=1,0"].orEmpty())
                    ?.groupValues?.get(1)?.uppercase()
                val verParts = k("VER").split("/").map { it.trim() }
                val apVersion = verParts.firstOrNull().orEmpty()
                // Fallback Android version from the AP build letter (same rule the reference tool uses):
                // ...C.. = 13, D = 14, E = 15, F = 16.
                val osFromBuild = apVersion.takeIf { IdentityRows.isUsable(it) && it.length >= 10 }
                    ?.get(9)?.let { when (it) { 'C' -> "13"; 'D' -> "14"; 'E' -> "15"; 'F' -> "16"; else -> null } }

                val rows = IdentityRows()
                rows.put("Identity", "Manufacturer", maker)
                rows.put("Identity", "Model", model)
                k("BASE").takeIf { !it.equals(model, true) }?.let { rows.put("Identity", "Base model", it) }
                rows.put("Identity", "Serial (SN)", shownSerial)
                if (modemSerial.isNotBlank() && usbSerial.isNotBlank() && !modemSerial.equals(usbSerial, true)) {
                    rows.put("Identity", "USB serial", usbSerial)
                }
                imeis.forEachIndexed { i, imei -> rows.put("Identity", if (imeis.size > 1) "IMEI ${i + 1}" else "IMEI", imei) }
                rows.put("Identity", "Unique number", k("UN"))
                rows.put("Identity", "Phone number", k("PN"))

                if (verParts.size >= 2) {
                    val names = listOf("AP / PDA", "CSC version", "CP", "Bootloader")
                    verParts.forEachIndexed { i, part -> rows.put("Firmware", names.getOrElse(i) { "Build ${i + 1}" }, part) }
                } else {
                    rows.put("Firmware", "Version", k("VER"))
                }
                if (!k("HIDVER").equals(k("VER"), true)) rows.put("Firmware", "Hidden version", k("HIDVER"))
                rows.put("Firmware", "Baseband", v("AT+CGMR"))
                rows.put("Firmware", "Android", osVer ?: osFromBuild)
                rows.put("Firmware", "MTP version", mtpVersion)

                rows.put("Region", "Sales code (CSC)", csc ?: k("OMCCODE"))
                rows.put("Region", "Product code", k("PRD"))
                rows.put("Region", "Country", k("CC"))
                rows.put("Region", "MCC / MNC", listOf(k("MCC"), k("MNC")).filter { it.isNotBlank() }.joinToString(" / "))
                rows.put("Region", "AID", k("AID"))

                rows.put("Status", "Connections", k("CON").replace(",", ", "))
                rows.put("Status", "Lock", k("LOCK"))
                rows.put("Status", "Limit", k("LIMIT"))
                rows.put("Status", "SDP", k("SDP"))
                rows.put("Status", "Partitions (HVID)", k("HVID").replace(",", ", ").replace(":", " = "))

                rows.put("USB", "Vendor / Product ID", "0x%04X / 0x%04X".format(dev.vendorId, dev.productId))
                rows.put("USB", "Interfaces", dev.interfaceCount.toString())

                // Only the USB descriptor rows would be left = nothing was really read.
                val identityRead = rows.countExcept("USB") > 0
                if (!identityRead) {
                    appendLog(
                        "Read Info: the phone did not return any identity data in this USB mode. " +
                            "Some phones only expose the modem port in a modem/diag USB mode (on some Samsung phones: dial *#0808# and pick a mode that includes MODEM), then press Read Info again."
                    )
                    continue
                }
                if (imeis.isEmpty() && at.isNotEmpty()) {
                    val why = when {
                        !hasAdbInterface ->
                            "no ADB interface was exposed to fall back on, either -- " +
                                "enable Developer options -> USB debugging and reconnect, or on Samsung dial " +
                                "*#0808# and pick a USB mode that includes MODEM, then press Read Info again."
                        !adbAttempted ->
                            "the ADB fallback was skipped."
                        !adbConnected ->
                            "ADB did not connect in time -- if a USB debugging prompt appeared on the phone, " +
                                "tap Allow, then press Read Info again (manual presses wait up to 20 s for it)."
                        adbSawPermissionError ->
                            "ADB connected but the phone's firmware refused the IMEI query with a permission " +
                                "error -- some OneUI/Android builds block this over ADB even when authorized. " +
                                "Try *#0808# and a USB mode that includes MODEM instead."
                        else ->
                            "neither the modem port nor ADB returned one -- genuinely Wi-Fi-only models have " +
                                "no IMEI; if this phone should have one, try *#0808# and a USB mode that " +
                                "includes MODEM."
                    }
                    appendLog("Read Info: the device did not report an IMEI ($why)")
                    // What the phone actually answered, command by command (with timings), so a read
                    // that still has no IMEI explains itself instead of needing another round of guessing.
                    val trace = at["__TRACE"].orEmpty()
                    if (trace.isNotBlank()) appendLog("Read Info trace:\n$trace")
                }
                sections.add(rows.toText())
            }

            if (sections.isEmpty()) return ""   // the PREVIOUS read stays on screen
            _uiState.update {
                it.copy(
                    mtpInfoText = sections.joinToString("\n\n"),
                    mtpStorageText = "",
                    infoImei = allImeis.joinToString("\n"),
                    infoSerial = serial,
                    infoSavedAt = timeFormat.format(Date())
                )
            }
            return serial
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // Keep the previously read info on screen (persistence policy) -- only the console
            // tells the user this read failed and why.
            appendLog("Read Info failed: ${e.message}. The previous read info is still shown.")
            return ""
        }
    }

    /** Turns a raw IMEI field into clean 15-digit IMEI(s). Every IMEI we display to the user is
     *  exactly 15 digits long (TAC + SN + Luhn check digit) -- this is what was breaking the
     *  MTP read: AT+CGSN / AT+IMEINUM on many Samsung basebands return the 16-digit IMEISV
     *  (15 IMEI + 1-digit Software Version Number), and the old code kept all 16 digits, so
     *  the panel showed a "wrong IMEI" that was just the real IMEI with one extra digit glued
     *  on. We now strip the SV byte in every shape it can arrive in:
     *  - "351234567890123" -- a plain 15-digit IMEI: kept as-is;
     *  - "35123456789012" -- a rare 14-digit IMEI (older format without Luhn check digit): kept;
     *  - "3512345678901234" -- 16-digit IMEISV: SV byte stripped, returns 15 digits;
     *  - "IMEI(351234567890123;351234567890456)" -- dual-IMEI replies: BOTH values split
     *    into 15 / 15 by the digit filter (30 digits glued together);
     *  - 31-32 digits: two IMEIs with an SV byte between them (15+1+15=31, or IMEISV+IMEISV
     *    = 16+16=32) -- skip the SV byte in the middle so IMEI2 comes out right;
     *  - 17-29 or 33+ digits: IMEI + unpredictable junk -- take the first 15 only. */
    private fun normalizeImeis(raw: String): List<String> {
        val digits = raw.filter { it.isDigit() }
        return when {
            // Too short to be any kind of IMEI.
            digits.length < 14 -> emptyList()
            // 14-digit IMEI (older format without Luhn check digit): keep as-is.
            digits.length == 14 -> listOf(digits)
            // 15-digit IMEI (standard, TAC + SN + check digit): keep as-is.
            digits.length == 15 -> listOf(digits)
            // 16-digit IMEISV (15 IMEI + 1-digit Software Version Number): strip the SV byte.
            // This is the case that previously caused the "wrong IMEI" reads in MTP mode.
            digits.length == 16 -> listOf(digits.substring(0, 15))
            // 17-29 digits: one IMEI glued with junk (SV bytes, stray digits): take the first 15.
            digits.length < 30 -> listOf(digits.substring(0, 15))
            // 30 digits: exactly two 15-digit IMEIs glued together (dual-SIM "IMEI(a;b)").
            digits.length == 30 -> listOf(digits.substring(0, 15), digits.substring(15, 30))
            // 31-32 digits: two IMEIs with an SV byte between them (15+1+15=31, or 16+16=32
            // where both IMEIs carry their own SV byte). Skip the SV byte so IMEI2 starts at
            // index 16 instead of 15 -- without this, IMEI2 was off by one digit.
            digits.length <= 32 -> listOf(digits.substring(0, 15), digits.substring(16, 31)).distinct()
            // 33+ digits: unpredictable shape, take only the first 15.
            else -> listOf(digits.substring(0, 15))
        }
    }

    /** Pulls IMEIs out of one AT reply (CGSN/GSN/IMEINUM answer with the bare number). */
    private fun imeisFromReply(reply: String): List<String> {
        val found = mutableListOf<String>()
        Regex("(?<![0-9])[0-9]{14,16}(?![0-9])").findAll(reply).forEach { found.addAll(normalizeImeis(it.value)) }
        if (found.isEmpty()) Regex("(?<![0-9])[0-9]{17,}(?![0-9])").findAll(reply).forEach { found.addAll(normalizeImeis(it.value)) }
        return found
    }

    /** All IMEIs found across the collected AT replies, in preference order:
     *  DEVCONINFO's IMEI / IMEI1 / IMEI2 / IMEISV keys first, then the bare CGSN/GSN/IMEINUM
     *  answers, then a last-resort scan for IMEI(...) anywhere in any reply (covers shifted
     *  or merged replies, including the dual-IMEI "IMEI(a;b)" shape). */
    private fun extractImeis(at: Map<String, String>): LinkedHashSet<String> {
        val found = LinkedHashSet<String>()
        val devRaw = at["AT+DEVCONINFO"].orEmpty()
        val kv = LinkedHashMap<String, String>()
        Regex("([A-Z0-9_]+)\\(([^)]*)\\)").findAll(devRaw)
            .forEach { kv[it.groupValues[1]] = it.groupValues[2].replace(Regex("\\s+"), "").trim() }
        // IMEI_1 (underscore) is a distinct key some basebands use instead of IMEI1 -- kept
        // separate from it rather than folded in, since regex key capture is exact-match.
        listOf("IMEI", "IMEI1", "IMEI2", "IMEISV", "IMEIS", "IMEI_1").forEach { k ->
            normalizeImeis(kv[k].orEmpty()).forEach { found.add(it) }
        }
        listOf("AT+CGSN", "AT+GSN", "AT+IMEINUM").forEach { k -> imeisFromReply(at[k].orEmpty()).forEach { found.add(it) } }
        // ATI answers "IMEI: <15 digits>" as a plain line (newer One UI keeps the IMEI(...) field of
        // DEVCONINFO empty/locked but still answers ATI), possibly one such line per SIM slot.
        Regex("(?im)^\\s*IMEI\\w*\\s*[:=]\\s*([0-9]{14,16})").findAll(at["ATI"].orEmpty())
            .forEach { normalizeImeis(it.groupValues[1]).forEach { v -> found.add(v) } }
        if (found.isEmpty()) {
            // "__"-prefixed keys are internal diagnostics (the read trace), not device replies.
            Regex("IMEI\\(([0-9;, ]{14,40})").findAll(at.filterKeys { !it.startsWith("__") }.values.joinToString("\n"))
                .forEach { normalizeImeis(it.groupValues[1]).forEach { v -> found.add(v) } }
        }
        // Last resort only: some basebands' DEVCONINFO mislabels the IMEI field as SERIAL_NO
        // outright (it's not a typo in the reference tool's own key list -- it genuinely checks
        // this too). Only trusted once every real IMEI key above came back empty, so a normal
        // device's actual serial number is never mistaken for an IMEI.
        if (found.isEmpty()) {
            normalizeImeis(kv["SERIAL_NO"].orEmpty()).forEach { found.add(it) }
        }
        return found
    }

    /** Sends a mode-switch AT command (reboot / Download Mode) over the phone's modem port
     *  while it is in MTP mode. No ADB needed. */
    private fun runAtModeAction(title: String, label: String, send: suspend (AtCommandTransport, UsbDevice) -> Boolean) {
        runTask(title) {
            val devices = MtpInfoReader.findModemDevices(context)
            if (devices.isEmpty()) {
                appendLog("ERROR: No device with a modem port found. Connect the phone by USB and select a mode that includes MODEM (*#0808#).")
                return@runTask
            }
            var done = false
            for (dev in devices) {
                val ok = runCatching {
                    AtCommandTransport(context).use { send(it, dev) }
                }.getOrElse { e ->
                    appendLog("Could not communicate with the device.")
                    false
                }
                if (ok) { done = true; break }
            }
            if (done) {
                appendLog("Request accepted. The device is switching to $label; wait a few seconds, it connects automatically.")
            } else {
                appendLog("No reply and the device stayed on the USB bus. This USB mode probably has no AT port (on some Samsung phones: *#0808# -> pick a mode with MODEM).")
            }
        }
    }

    /** "Show Info Popup": makes the connected phone display its USB-accessory popup (title +
     *  "view" button that opens [uri] in the phone's browser). Works over plain USB. */
    fun showPhoneInfoPopup(uri: String) = runTask("Open Browser") {
        val devices = MtpInfoReader.findModemDevices(context)
        if (devices.isEmpty()) {
            appendLog("ERROR: No device found. Connect the phone by USB (MTP / File Transfer mode).")
            return@runTask
        }
        val usbManager = context.getSystemService(Context.USB_SERVICE) as UsbManager
        for (listed in devices) {
            if (!transport.ensurePermission(listed)) { appendLog("USB permission denied."); continue }
            val dev = usbManager.deviceList.values.firstOrNull { it.deviceName == listed.deviceName } ?: listed
            val result = runCatching { UsbAccessoryPopup.show(usbManager, dev, "YAS SOFTWARE", uri) }
                .getOrDefault(UsbAccessoryPopup.Result.FAILED)
            when (result) {
                UsbAccessoryPopup.Result.SHOWN -> { appendLog("Popup sent. Check the phone screen (the USB connection restarts)."); return@runTask }
                UsbAccessoryPopup.Result.NOT_SUPPORTED -> appendLog("This device does not support USB accessory mode.")
                UsbAccessoryPopup.Result.FAILED -> appendLog("Could not send the popup to the device.")
            }
        }
    }

    fun atRebootDevice() = runTask("AT Reboot (MTP)") {
        val devices = MtpInfoReader.findModemDevices(context)
        if (devices.isEmpty()) {
            appendLog("ERROR: No device with a modem port found. Connect the phone by USB and select a mode that includes MODEM (*#0808#).")
            return@runTask
        }
        var rebooted = false
        for (dev in devices) {
            val ok = runCatching { AtCommandTransport(context).use { it.tryReboot(dev) { m -> appendLog(m) } } }
                .getOrElse { e -> appendLog("Could not communicate with the device."); false }
            if (ok) { rebooted = true; break }
        }
        if (rebooted) appendLog("Reboot confirmed (device left the USB bus).")
        else appendLog("Reboot NOT confirmed. Use 'ADB -> Reboot' if USB debugging is on.")
    }

    /** "Restore Storage": formats the phone (userdata wipe) with AT commands while it is
     *  in MTP mode and reboots it, so userdata is re-created at the full original size. */
    fun atFormatDevice() = runTask("Format MTP") {
        requireOperationAuthorized("factory_reset")
        val devices = MtpInfoReader.findModemDevices(context)
        if (devices.isEmpty()) {
            appendLog("ERROR: No device with a modem port found. Connect the phone by USB and select a mode that includes MODEM (*#0808#).")
            return@runTask
        }
        appendLog("Restoring storage... all user data will be erased.")
        var ok = false
        for (dev in devices) {
            ok = runCatching { AtCommandTransport(context).use { at -> at.onProgress = { f -> setTaskProgress(f) }; at.formatAndReboot(dev) { m -> appendLog(m) } } }
                .getOrElse { e -> appendLog("Could not communicate with the device."); false }
            if (ok) break
        }
        if (ok) {
            setTaskProgress(1f)
            appendLog("Format started. The phone is rebuilding userdata at its full size and will reboot; the first boot can take a few minutes. Afterwards connect in MTP mode and tap Read Info.")
            _uiState.update { it.copy(mtpInfoText = "", mtpStorageText = "", infoImei = "", infoSerial = "") }
        } else {
            appendLog("Format NOT confirmed. Make sure the phone is unlocked, USB mode includes MODEM (*#0808# on Samsung), then retry.")
        }
    }

    /** Changes the device's Samsung-style serial number (11 characters, A-Z / 0-9) over its AT
     *  port (MTP mode, no ADB / root needed), then reboots it so the change takes effect.
     *
     *  One-button flow: nothing has to be typed before pressing the button. The task connects
     *  on its own, reads ONLY the current serial in the background (fast -- not the full
     *  device-info read "Read Info" does), THEN pauses and asks the user for the new serial,
     *  showing them the current one as context. It does not wait for the phone to come back on
     *  the USB bus after rebooting -- the task reports success as soon as the write is
     *  acknowledged and the reboot command is sent.
     *
     * Progress stages:
     *   0%–15 %   Connect + read ONLY the current serial in the background (fast: a single
     *             AT+SERIALNO? query, not the full device-info read "Read Info" does)
     *   15%       Ask the user for the new serial (task is suspended here, not failed)
     *   15%–60 %  Write sequence (service-init + AT+SERIALNO=2,<SN>), 1 attempt
     *   65%–95 %  Reboot command sent
     */
    fun runChangeSerial() {
        runTask("Change Serial Number") {
            requireOperationAuthorized("change_serial")
            appendLog("Changing serial...")

            setTaskProgress(0.02f)
            val mtpDevices = MtpInfoReader.findModemDevices(context)
            if (mtpDevices.isEmpty()) {
                appendLog("ERROR: No device with a modem port found.")
                appendLog("Connect the phone via USB -> dial *#0808# -> choose a mode that includes MODEM.")
                return@runTask
            }

            // ── Stage 1: Read ONLY the current serial (fast, silent) -- not the full device
            // info "Read Info" does, and not logged: it's just context for the input dialog. ──
            var currentSerial = ""
            for (dev in mtpDevices) {
                currentSerial = runCatching {
                    AtCommandTransport(context).use { at -> at.readModemSerial(dev, attempts = 1) }
                }.getOrElse { "" }
                if (currentSerial.isNotBlank()) break
            }
            if (currentSerial.isNotBlank()) _uiState.update { it.copy(infoSerial = currentSerial) }
            setTaskProgress(0.15f)

            // ── Stage 2: Ask the user for the new serial now that we know the old one ──
            val typed = requestUserText(
                id = "serial",
                title = "Enter New Serial",
                message = if (currentSerial.isNotBlank())
                    "Current serial is \"$currentSerial\". Enter the new 11-character serial to write (A-Z, 0-9)."
                else
                    "Enter the new 11-character serial to write (A-Z, 0-9).",
                placeholder = "e.g. R58N123ABCD"
            )
            if (typed == null) {
                appendLog("Cancelled: no serial entered.")
                return@runTask
            }
            val sn = typed.trim().uppercase()
            if (!Regex("^[A-Z0-9]{11}$").matches(sn)) {
                appendLog("ERROR: Serial must be exactly 11 characters, letters A-Z and digits only.")
                return@runTask
            }
            setTaskProgress(0.2f)

            // ── Stage 3: Write new serial (service-init + serial write with retries) ──
            var written = false
            for (dev in mtpDevices) {
                written = runCatching {
                    AtCommandTransport(context).use { at ->
                        at.onProgress = { f -> setTaskProgress(0.15f + f * 0.45f) }
                        at.changeSerialSequence(dev, sn, maxAttempts = 1, log = { msg -> appendLog(msg) })
                    }
                }.getOrElse { e ->
                    appendLog("ERROR: Could not communicate with the device: ${e.message}")
                    false
                }
                if (written) break
            }

            if (!written) {
                appendLog("ERROR: The device did not accept the new serial.")
                appendLog("(Wrong USB mode, unsupported firmware, or Knox/MDM locked.)")
                return@runTask
            }

            // ── Stage 4: Reboot so the new serial takes effect ─────────────────────
            setTaskProgress(0.65f)
            appendLog("Rebooting...")
            for (dev in mtpDevices) {
                val ok = runCatching {
                    AtCommandTransport(context).use { at ->
                        at.onProgress = { f -> setTaskProgress(0.65f + f * 0.3f) }
                        at.rebootVerifiedWithPowerReset(dev, log = {})
                    }
                }.getOrDefault(false)
                if (ok) break
            }

            // ── Stage 5: Done — report success right away, no wait / re-read ──────
            setTaskProgress(1f)
            _uiState.update {
                it.copy(mtpInfoText = "", mtpStorageText = "", infoImei = "", infoSerial = sn)
            }
            appendLog("Done. Serial: $sn")
        }
    }

    /** Writes a new 3-letter Sales Code (CSC / region code) to the device over its AT port
     *  (MTP mode, no ADB / root needed), then reboots it so the change takes effect.
     *
     *  One-button flow, same shape as Change Serial: nothing has to be typed before pressing
     *  the button. The task connects on its own, reads ONLY the current CSC in the background
     *  (fast -- not the full device-info read "Read Info" does), THEN pauses and asks the user
     *  for the new CSC. It does not wait for the phone to come back on the USB bus after
     *  rebooting -- the task reports success as soon as the write is acknowledged and the
     *  reboot command is sent.
     *
     * Progress stages:
     *   0%–15 %   Connect + read ONLY the current CSC in the background (fast: a single
     *             AT+PRECONFG=1,0 query, not the full device-info read "Read Info" does)
     *   15%       Ask the user for the new CSC (task is suspended here, not failed)
     *   15%–60 %  Write sequence (service-init + AT+PRECONFG), 1 attempt
     *   65%–95 %  Reboot command sent
     */
    fun runChangeCsc() {
        runTask("Change Sales Code (CSC)") {
            requireOperationAuthorized("change_csc")
            appendLog("Changing CSC...")

            setTaskProgress(0.02f)
            val mtpDevices = MtpInfoReader.findModemDevices(context)
            if (mtpDevices.isEmpty()) {
                appendLog("ERROR: No device with a modem port found.")
                appendLog("Connect the phone via USB -> dial *#0808# -> choose a mode that includes MODEM.")
                return@runTask
            }

            // ── Stage 1: Read ONLY the current CSC (fast, silent) -- just context for the
            // input dialog, not logged. ──
            var currentCsc = ""
            for (dev in mtpDevices) {
                currentCsc = runCatching {
                    AtCommandTransport(context).use { at -> at.readModemCsc(dev, attempts = 1) }
                }.getOrElse { "" }
                if (currentCsc.isNotBlank()) break
            }
            setTaskProgress(0.15f)

            // ── Stage 2: Ask the user for the new CSC now that we know the old one ──
            val typed = requestUserText(
                id = "csc",
                title = "Enter New CSC",
                message = if (currentCsc.isNotBlank())
                    "Current CSC is \"$currentCsc\". Enter the new 3-letter Sales Code to write (A-Z)."
                else
                    "Enter the new 3-letter Sales Code to write (A-Z).",
                placeholder = "e.g. XSG"
            )
            if (typed == null) {
                appendLog("Cancelled: no CSC entered.")
                return@runTask
            }
            val csc = typed.trim().uppercase()
            if (!Regex("^[A-Z]{3}$").matches(csc)) {
                appendLog("ERROR: CSC must be exactly 3 letters (A-Z).")
                return@runTask
            }
            setTaskProgress(0.2f)

            // ── Stage 3: Write new CSC (service-init + PRECONFG write with retries) ──
            var written = false
            for (dev in mtpDevices) {
                written = runCatching {
                    AtCommandTransport(context).use { at ->
                        at.onProgress = { f -> setTaskProgress(0.15f + f * 0.45f) }
                        at.changeCscSequence(dev, csc, maxAttempts = 1, log = { msg -> appendLog(msg) })
                    }
                }.getOrElse { e ->
                    appendLog("ERROR: Could not communicate with the device: ${e.message}")
                    false
                }
                if (written) break
            }

            if (!written) {
                appendLog("ERROR: The device did not accept the new CSC.")
                appendLog("(Wrong USB mode, unsupported firmware, or Knox/MDM locked.)")
                return@runTask
            }

            // ── Stage 4: Reboot so the new CSC takes effect ─────────────────────────
            setTaskProgress(0.65f)
            appendLog("Rebooting...")
            for (dev in mtpDevices) {
                val ok = runCatching {
                    AtCommandTransport(context).use { at ->
                        at.onProgress = { f -> setTaskProgress(0.65f + f * 0.3f) }
                        at.rebootVerifiedWithPowerReset(dev, log = {})
                    }
                }.getOrDefault(false)
                if (ok) break
            }

            // ── Stage 5: Done — report success right away, no wait / re-read ──────
            setTaskProgress(1f)
            appendLog("Operation completed successfully.")
            appendLog("CSC is now \"$csc\".")
        }
    }

    fun atToDownloadMode() = runAtModeAction("AT -> Download Mode (MTP)", "Download Mode") { at, dev ->
        at.tryRebootToDownloadMode(dev) { appendLog(it) }
    }

    /** Connects over the standard ADB protocol (same handshake a PC's adb uses --
     *  the target still shows its normal "Allow USB debugging?" prompt on first use)
     *  and reads basic build/device properties via 'getprop'. */
    fun readAdbInfo() {
        runTask("Reading ADB Device Info") {
            // Explicit button press: this IS the user asking for an ADB read, so the
            // permission / on-device "Allow USB debugging" prompt is expected here.
            readAdbInfoInternal(allowPermissionPrompt = true)
        }
    }

    /** The ADB identity-read body, shared by the manual "Read Info" button and the automatic
     *  read that runs when a device with USB debugging is connected.
     *  [allowPermissionPrompt]: false for the silent auto-read on connect -- see
     *  [AdbClient.connect]. That call stays silent unless the device was already authorized. */
    private suspend fun readAdbInfoInternal(allowPermissionPrompt: Boolean = true) {
        quietInfoRead = true
        // 20 s authorization window: enough for the operator to tap "Allow" when this runs
        // from an explicit button press; moot when allowPermissionPrompt is false since that
        // path returns immediately instead of waiting.
        if (!adbClient.connect(authWaitSeconds = 20, allowPermissionPrompt = allowPermissionPrompt)) {
            if (allowPermissionPrompt) {
                // Keep the previously read info on screen (persistence policy); console explains.
                appendLog("ADB Read Info failed: could not connect. Enable USB Debugging and accept the prompt on the device.")
            }
            // Silent auto-read: no log, no popup -- the device just wasn't already
            // authorized, nothing to report. The user can press "Read ADB Info" to authorize.
            _uiState.update { it.copy(adbConnected = false) }
            return
        }
            val keys = listOf(
                "ro.product.manufacturer", "ro.product.model", "ro.product.name", "ro.product.device",
                "ro.board.platform", "ro.build.version.release", "ro.build.version.sdk",
                "ro.build.version.security_patch", "ro.serialno",
                "ro.boot.verifiedbootstate", "ro.boot.flash.locked", "ro.boot.vbmeta.device_state",
                "ro.oem_unlock_supported", "ro.crypto.state", "ro.crypto.type", "ro.boot.warranty_bit",
                "ro.build.display.id", "ro.build.PDA", "ro.bootloader", "gsm.version.baseband",
                "ro.csc.sales_code", "ro.build.version.incremental", "ro.build.type", "ro.build.tags",
                "ro.build.date", "ro.build.fingerprint",
                "ril.imei", "persist.radio.imei", "ro.ril.oem.imei"
            )
            val raw = adbClient.shell("for p in ${keys.joinToString(" ")}; do echo \"\$p=\$(getprop \$p)\"; done")
            val props = raw.lines().mapNotNull { line ->
                val i = line.indexOf('=')
                if (i <= 0) null else line.substring(0, i).trim() to line.substring(i + 1).trim()
            }.toMap()
            fun p(k: String): String = props[k]?.takeIf { it.isNotBlank() } ?: "-"

            var imei: String? = null
            for (cmd in listOf("service call iphonesubinfo 1", "service call iphonesubinfo 1 s16 com.android.shell")) {
                // parseParcelDigits returns whatever digits it scraped from the Parcel; on
                // some firmware that includes the SV byte (16 digits). Wrap it in
                // normalizeImeis() so we always end up with a 15-digit IMEI, the same shape
                // the modem-port read produces.
                imei = parseParcelDigits(adbClient.shell(cmd))?.let { normalizeImeis(it).firstOrNull() }
                if (imei != null) break
            }
            if (imei == null) {
                imei = listOf("ril.imei", "persist.radio.imei", "ro.ril.oem.imei")
                    .mapNotNull { k -> normalizeImeis(props[k].orEmpty()).firstOrNull() }
                    .firstOrNull()
            }

            // Same rule as the MTP / modem read: a property the device did not return is not shown
            // at all (no "-" rows), and the rows are grouped into the same sections.
            fun pv(k: String): String = props[k].orEmpty()
            val rows = IdentityRows()
            rows.put("Identity", "Manufacturer", pv("ro.product.manufacturer"))
            rows.put("Identity", "Model", pv("ro.product.model"))
            rows.put("Identity", "Product name", pv("ro.product.name"))
            rows.put("Identity", "Device", pv("ro.product.device"))
            rows.put("Identity", "Platform", pv("ro.board.platform"))
            rows.put("Identity", "Serial (SN)", pv("ro.serialno"))
            rows.put("Identity", "IMEI", imei)

            val sdk = pv("ro.build.version.sdk")
            rows.put("Firmware", "Android", pv("ro.build.version.release").let { rel -> if (rel.isBlank()) "" else rel + if (sdk.isNotBlank()) " (SDK $sdk)" else "" })
            rows.put("Firmware", "Security Patch", pv("ro.build.version.security_patch"))
            rows.put("Firmware", "AP / PDA", pv("ro.build.PDA"))
            rows.put("Firmware", "Bootloader", pv("ro.bootloader"))
            rows.put("Firmware", "Baseband", pv("gsm.version.baseband"))
            rows.put("Firmware", "CSC", pv("ro.csc.sales_code"))
            rows.put("Firmware", "Build ID", pv("ro.build.display.id"))
            rows.put("Firmware", "Incremental", pv("ro.build.version.incremental"))
            rows.put("Firmware", "Build type / tags", listOf(pv("ro.build.type"), pv("ro.build.tags")).filter { it.isNotBlank() }.joinToString(" / "))
            rows.put("Firmware", "Build date", pv("ro.build.date"))
            rows.put("Firmware", "Fingerprint", pv("ro.build.fingerprint"))

            rows.put("Protection", "Verified boot", pv("ro.boot.verifiedbootstate"))
            val locked = pv("ro.boot.flash.locked")
            val vbmeta = pv("ro.boot.vbmeta.device_state")
            rows.put("Protection", "Bootloader locked", locked + if (locked.isNotBlank() && vbmeta.isNotBlank()) " (vbmeta: $vbmeta)" else "")
            rows.put("Protection", "OEM unlock supported", pv("ro.oem_unlock_supported"))
            rows.put("Protection", "Encryption", listOf(pv("ro.crypto.state"), pv("ro.crypto.type")).filter { it.isNotBlank() }.joinToString(" / "))
            rows.put("Protection", "Knox warranty bit", pv("ro.boot.warranty_bit"))
            val summary = rows.toText()
        // (silent: info reads never write to the log)
        _uiState.update {
            it.copy(
                adbConnected = true,
                adbInfoText = summary,
                infoImei = imei.orEmpty(),
                infoSerial = pv("ro.serialno"),
                infoSavedAt = timeFormat.format(Date())
            )
        }
    }

    /** Extracts the digits from the quoted ASCII column of a `service call` Parcel dump (IMEI). */
    private fun parseParcelDigits(out: String): String? {
        val sb = StringBuilder()
        Regex("'([^']*)'").findAll(out).forEach { m ->
            m.groupValues[1].forEach { c -> if (c.isDigit()) sb.append(c) }
        }
        val d = sb.toString()
        return if (d.length >= 14) d.take(15) else null
    }

    /** Sends a manually typed command to the device's ADB shell and appends the output. */
    fun runAdbShell(command: String) {
        var cmd = command.trim()
        if (cmd.isEmpty()) return
        // Accept pasted PC-style commands such as "adb shell getprop".
        cmd = cmd.removePrefix("adb ").trim().removePrefix("shell ").trim()
        if (cmd.isEmpty()) return
        runTask("ADB Shell") {
            if (!adbClient.connect()) {
                _uiState.update {
                    it.copy(
                        adbConnected = false,
                        adbShellOutput = (it.adbShellOutput + "\n\$ " + cmd + "\nADB connection failed. Enable USB Debugging and accept the prompt on the device.").takeLast(8000)
                    )
                }
                return@runTask
            }
            val out = adbClient.shell(cmd, timeoutMs = 30000).trimEnd()
            _uiState.update {
                it.copy(
                    adbConnected = true,
                    adbShellOutput = (it.adbShellOutput + "\n\$ " + cmd + "\n" + out.ifEmpty { "(no output)" }).trim().takeLast(8000)
                )
            }
        }
    }

    /** Runs a multi-step ADB script (e.g. Remove Knox) without echoing raw command output to
     *  the shell panel: the person sees a loading bar with a percentage PLUS one clear log
     *  line per package/command (v4.4: تم تعطيله / مش موجودة / تم تخطيه) instead of silence. */
    fun runAdbScript(title: String, script: String, expectedModel: String? = null) =
        runAdbScriptImpl(title, script, waitForDeviceSeconds = 0, expectedModel)

    /** v4.3: same as [runAdbScript] but keeps retrying the ADB handshake for up to 60 seconds
     *  AND, once a device answers, holds the authorization window open for up to 60 more so
     *  the operator has time to tap "Allow USB debugging" on the tablet (samfw-style).
     *  Used by every Remove Knox path: the QR sheet's "Enable ADB" and the plain confirms. */
    fun runAdbScriptWait(title: String, script: String, expectedModel: String? = null) =
        runAdbScriptImpl(title, script, waitForDeviceSeconds = 60, expectedModel)

    /** v4.4 (operator field diagnosis): the Knox Guard client -- com.samsung.android.kgclient,
     *  shown on the device as "Device Services" -- is what re-arms the Knox lock: it stayed
     *  alive after the old Remove-Knox script, kept calling the KG server in the background,
     *  and re-applied the lock the moment the tablet found Wi-Fi. The T505N/T509 scripts now
     *  disable the two KG packages (kgclient + kgc) FIRST, so they are explicitly EXEMPT from
     *  the owner/admin skip below. Every OTHER package that is a current device owner or an
     *  active device admin (detected from dumpsys device_policy) is still skipped, because
     *  disabling one of those is what trips the anti-tamper lock "Tablet locked (8133)". */
    private val KG_PKGS = setOf("com.samsung.android.kgclient", "com.samsung.android.kgc")

    private val DISABLED_PKG_REGEX =
        Regex("pm\\s+(?:disable-user|uninstall|hide|suspend)\\s+(?:--user\\s+\\d+\\s+)?([A-Za-z][A-Za-z0-9_.]+)")

    /** v4.4: failure signature of a script step's shell output. "failure" covers Android's
     *  `pm` replies like "Failure [not installed for user 0]" that contain none of the
     *  other words; matching is a plain contains-check, same semantics as before. */
    private val SCRIPT_STEP_ERROR_REGEX =
        Regex("exception|unknown package|not found|failure|error", RegexOption.IGNORE_CASE)

    /** Extracts the packages that are CURRENT device owners / active device admins from a
     *  `dumpsys device_policy` dump. Disabling one of those is what trips the anti-tamper
     *  lock, so runAdbScriptImpl skips any disable/uninstall targeting them. */
    private fun parseProtectedAdminPkgs(dump: String): Set<String> {
        val pkgs = LinkedHashSet<String>()
        // "... Owner is: com.example.dpc/com.example.dpc.AdminReceiver" (device / profile owner)
        Regex("Owner is:\\s*([A-Za-z][A-Za-z0-9_.]+)(?:/[A-Za-z0-9_.$]+)?").findAll(dump).forEach {
            pkgs.add(it.groupValues[1])
        }
        // The "Active Admins:" section lists every enrolled admin as <pkg>/<component>.
        val section = Regex("(?ism)^\\s*Active\\s+Admins?\\s*:(.*?)(?=^\\S)").find(dump)?.groupValues?.get(1)
        if (section != null) {
            Regex("([A-Za-z][A-Za-z0-9_.]+)/[A-Za-z0-9_.$]+").findAll(section).forEach {
                pkgs.add(it.groupValues[1])
            }
        }
        pkgs.remove("android")
        return pkgs
    }

    private fun runAdbScriptImpl(title: String, script: String, waitForDeviceSeconds: Int, expectedModel: String? = null) {
        val steps = script.split(';').map { it.trim() }.filter { it.isNotEmpty() }
        if (steps.isEmpty()) {
            appendLog("$title: the script has no commands — nothing to run.")
            return
        }
        runTask(title) {
            appendLog("$title started. Please wait...")
            // v4.3: patient, visible connect. The retry loop is quiet about its per-attempt
            // "no device" lines (quietDiscovery) but every real message -- ADB connected,
            // "tap Allow" guidance, the nudge while the prompt is up -- goes to the console.
            // v4.4: the whole connect phase (including the FIRST attempt) is wrapped in
            // try/finally -- previously a throw from the first connect() left the
            // quietDiscovery flag permanently flipped for every later task.
            val wasQuietDiscovery = adbClient.quietDiscovery
            var connected = false
            try {
                adbClient.quietDiscovery = waitForDeviceSeconds > 0
                if (waitForDeviceSeconds > 0) {
                    appendLog(
                        "في انتظار التعرف على الجهاز عبر USB debugging — فعّل USB debugging على التابلت ووافق على رسالة Allow USB debugging لو ظهرت على شاشته " +
                            "(الانتظار لحد $waitForDeviceSeconds ثانية) | Waiting for the device: enable USB debugging and tap Allow when the prompt shows on the tablet..."
                    )
                }
                connected = adbClient.connect(authWaitSeconds = if (waitForDeviceSeconds > 0) 60 else 20)
                if (!connected && waitForDeviceSeconds > 0) {
                    val deadline = System.currentTimeMillis() + waitForDeviceSeconds * 1000L
                    while (!connected && System.currentTimeMillis() < deadline) {
                        delay(2000)
                        connected = adbClient.connect(authWaitSeconds = 60)
                    }
                }
            } finally {
                adbClient.quietDiscovery = wasQuietDiscovery
            }
            if (!connected) {
                _uiState.update { it.copy(adbConnected = false) }
                appendLog(
                    "ERROR: مفيش اتصال ADB. فعّل USB debugging على التابلت ووافق على رسالة Allow USB debugging على شاشته وبعدين حاول تاني " +
                        "-- Could not connect over USB debugging. Enable USB Debugging and accept the Allow prompt on the device, then try again."
                )
                return@runTask
            }
            _uiState.update { it.copy(adbConnected = true) }

            // v4.3 preflight (samfw-style): log WHICH device the script is about to run on,
            // and warn when it is not the model this script was written for. A warning, not
            // an abort: model variants (SM-T505 vs SM-T505N...) must not strand the flow.
            val deviceModel = runCatching {
                adbClient.shell("getprop ro.product.model", timeoutMs = 10000).trim()
            }.getOrDefault("")
            if (deviceModel.isNotEmpty()) {
                appendLog("Device model: $deviceModel")
                if (expectedModel != null && !deviceModel.equals(expectedModel, ignoreCase = true)) {
                    appendLog("WARNING: expected $expectedModel but found $deviceModel — السكربت ده معمول لموديل تاني، راجع قبل ما تكمل.")
                }
            }

            // v4.2 anti-tamper guard, v4.4 exemption: never disable a package that is currently
            // a device owner or an active device admin -- EXCEPT the two Knox Guard packages,
            // which the Remove-Knox scripts disable FIRST by design (see KG_PKGS above).
            val detectedAdmins = runCatching {
                parseProtectedAdminPkgs(adbClient.shell("dumpsys device_policy", timeoutMs = 15000))
            }.getOrDefault(emptySet())
            // detectedAdmins already excludes the KG packages (they are disabled FIRST on
            // purpose); everything else that is an owner/admin stays protected.
            val protectedPkgs = detectedAdmins - KG_PKGS
            if (protectedPkgs.isNotEmpty()) {
                appendLog(
                    "حماية من قفل الحماية (8133): الباكدجات دي مالك/مسؤول نشط على الجهاز ومش هتتعطل: " +
                        protectedPkgs.joinToString()
                )
            }

            var failed = 0
            steps.forEachIndexed { i, step ->
                val pkg = DISABLED_PKG_REGEX.find(step)?.groupValues?.get(1)
                if (pkg != null && pkg in protectedPkgs) {
                    appendLog("باكدج ${i + 1}/${steps.size}: تم تخطي تعطيل '$pkg' — باكدج مالك/مسؤول نشط (تعطيله بيفتعل قفل 8133).")
                } else {
                    // v4.4: a throw (cable pulled / device rebooted mid-script) must NOT be
                    // reported as success -- the fallback text starts with "error" so the
                    // step is counted and logged as failed.
                    val out = runCatching { adbClient.shell(step, timeoutMs = 20000) }
                        .getOrElse { e -> "error: ${e.message ?: e.javaClass.simpleName}" }
                    val hadError =
                        !step.startsWith("reboot") && SCRIPT_STEP_ERROR_REGEX.containsMatchIn(out)
                    if (hadError) failed++
                    // v4.4: one clear log line per package/command (the operator asked for
                    // a visible result per package instead of a silent progress bar).
                    // NOTE: lines use a "باكدج i/n" prefix, NOT "[i/n]" -- LogSanitizer
                    // drops "[i/n] ..." lines as internal protocol chatter, and these
                    // must reach the console.
                    if (pkg != null) {
                        appendLog(
                            if (hadError) "باكدج ${i + 1}/${steps.size}: $pkg — مش موجودة على الجهاز أو فشل التعطيل (تم التخطي)."
                            else "باكدج ${i + 1}/${steps.size}: $pkg — تم تعطيله ✓"
                        )
                    } else {
                        // v5.1: never echo the raw shell command itself to the console --
                        // only a plain, numbered step result (✓ / ✗). The technician needs
                        // to know whether step N worked, not the literal adb command run.
                        appendLog(
                            if (hadError) "خطوة ${i + 1}/${steps.size}: فشلت ✗"
                            else "خطوة ${i + 1}/${steps.size}: تم تنفيذها ✓"
                        )
                    }
                }
                setTaskProgress((i + 1).toFloat() / steps.size)
            }
            setTaskProgress(1f)
            appendLog(
                when {
                    failed == 0 -> "$title completed successfully."
                    else -> "$title completed with failures. الخطوات اللي فشلت متعلّمة بـ ✗ فوق — راجع اللوج; الباكدجات اللي مش موجودة على الجهاز طبيعي تتخطى."
                }
            )
            // v4.4: post-reboot verification, per the operator's checklist. If every package
            // shows up disabled and the lock STILL comes back, this output is what narrows
            // down the leftover client.
            if (script.contains("kgclient")) {
                appendLog(
                    "بعد ما الجهاز يرجع من الـ reboot: تحقق من التعطيل بأمر " +
                        "pm list packages -d | grep -iE \"knox|kg|mdm|smdms\" " +
                        "(من تبويب MTP / ADB بعد إعادة تفعيل الـ USB debugging). " +
                        "لو القفل رجع بعد شوية ومع كل الحزم ظاهرة في قائمة التعطيل، ابعت الناتج عشان تحديد الحزمة الفاضلة."
                )
            }
        }
    }

    /** Reboots the connected device into the requested target mode over ADB.
     *  'target' follows the standard adb reboot targets: "" (normal), "recovery",
     *  "download" (Samsung Odin/Download mode), "edl" (Qualcomm chips that expose it).
     *  The device itself decides whether a given target is supported. */
    fun adbRebootTo(target: String, label: String) {
        runTask("ADB Reboot -> $label") {
            if (!adbClient.connect()) {
                appendLog("ERROR: could not establish ADB connection (is USB Debugging enabled and authorized?).")
                return@runTask
            }
            adbClient.reboot(target)
            appendLog("Reboot command sent. Device should switch to $label shortly.")
            adbClient.close()
            _uiState.update { it.copy(adbConnected = false) }
        }
    }

    private fun setTaskProgress(f: Float) {
        _uiState.update { it.copy(progress = f.coerceIn(0f, 1f)) }
    }

    private fun updateProgress(doneBytes: Long, totalBytes: Long, startTimeNs: Long) {
        if (totalBytes <= 0L) return
        val elapsedSec = ((System.nanoTime() - startTimeNs) / 1_000_000_000.0).coerceAtLeast(0.001)
        val mbps = (doneBytes / (1024.0 * 1024.0)) / elapsedSec
        val fraction = (doneBytes.toFloat() / totalBytes.toFloat()).coerceIn(0f, 1f)
        _uiState.update {
            it.copy(progress = fraction, transferSpeedMbps = mbps)
        }
    }

    private var pendingPromptDeferred: CompletableDeferred<String?>? = null

    /** Suspends the running task and shows [PromptRequest] as a dialog, independent of the
     *  busy/progress UI. Returns the text the user entered, or null if they cancelled.
     *  Call only from inside a [runTask] block. */
    private suspend fun requestUserText(id: String, title: String, message: String, placeholder: String): String? {
        val deferred = CompletableDeferred<String?>()
        pendingPromptDeferred = deferred
        _uiState.update { it.copy(pendingPrompt = PromptRequest(id, title, message, placeholder)) }
        return try {
            deferred.await()
        } finally {
            pendingPromptDeferred = null
            _uiState.update { it.copy(pendingPrompt = null) }
        }
    }

    /** Called by the UI when the user submits the pending prompt's dialog. */
    fun submitPromptInput(text: String) {
        pendingPromptDeferred?.complete(text)
    }

    /** Called by the UI when the user dismisses/cancels the pending prompt's dialog. */
    fun cancelPrompt() {
        pendingPromptDeferred?.complete(null)
    }

    /** [skipServerCheck] = true only for the AUTO info read that runs when a cable is plugged
     *  in: the read is purely local (USB only), so a temporarily unreachable server must not
     *  turn every cable connect into an "ERROR: No server connection" log line. Every
     *  user-initiated task keeps the server check as before. */
    private fun runTask(taskTitle: String, skipServerCheck: Boolean = false, block: suspend () -> Unit) {
        // Atomic check-and-set: reading isBusy synchronously and only setting it to true
        // later, inside the launched coroutine, leaves a gap -- launch() returns immediately
        // without waiting for that update, so two calls to runTask within that window (a
        // double-tap, or an auto-retry path firing while a manual button press is still being
        // dispatched) both see isBusy == false and both run block() concurrently against the
        // same sprdFdl/transport instance -- two interleaved USB sessions talking over each
        // other. That is what produces two back-to-back "Uploading FDL1..." log lines and the
        // handshake corruption/disconnect that follows. MutableStateFlow.update is itself
        // atomic (compare-and-set loop), so doing the check *inside* it makes "is anything
        // already running" and "claim the busy slot" a single operation with no gap for a
        // second caller to slip through.
        var claimed = false
        _uiState.update { current ->
            if (current.isBusy) {
                current
            } else {
                claimed = true
                current.copy(isBusy = true, currentTask = taskTitle, progress = 0f, transferSpeedMbps = 0.0)
            }
        }
        if (!claimed) return
        currentTaskJob = viewModelScope.launch(Dispatchers.IO) {
            try {
                // Every operation -- including a plain info read -- confirms the server
                // connection first, in one place, with one message. No per-operation checks.
                if (!skipServerCheck) {
                    val (reachable, reason) = licenseService.checkServerReachable()
                    if (!reachable) {
                        val suffix = if (reason.isNotBlank()) " -- $reason" else ""
                        appendLog("ERROR: No server connection.$suffix")
                        return@launch
                    }
                }
                block()
            } catch (t: Throwable) {
                // Throwable (not Exception): OOM from a picked image or an Error thrown by
                // the USB stack must end up as a log line, never as an app crash.
                // v4.3: a cancellation after the console Stop button is NOT a failure -- the
                // console must say the operation was stopped by the user.
                if (stopRequested.get() || t is CancellationException) {
                    appendLog("⛔ [$taskTitle] العملية اتوقفت بواسطة المستخدم -- Operation stopped by the user.")
                } else {
                    appendLog("ERROR [$taskTitle]: ${t.message ?: t.javaClass.simpleName}")
                }
            } finally {
                stopRequested.set(false)
                quietInfoRead = false
                _uiState.update {
                    it.copy(isBusy = false, currentTask = "Ready")
                }
                // USB attach/detach events that arrived while busy were skipped: catch up now.
                // Guarded -- a failure here must never crash the app from a finally block.
                runCatching { scanUsb() }
            }
        }
    }

    /** v4.3: the console's Stop button. Force-stops whatever task is running: the coroutine
     *  is cancelled AND every USB transport is closed, which unblocks a bulkTransfer stuck
     *  in a read/write (cancellation alone cannot interrupt a blocking USB call). The
     *  interrupted task ends in runTask's catch and logs "stopped by the user". */
    fun stopCurrentTask() {
        if (!_uiState.value.isBusy) return
        stopRequested.set(true)
        appendLog("⏹ جاري إيقاف العملية بواسطة المستخدم -- Stopping the operation (requested by the user)...")
        // A task suspended on a mid-task prompt (Change Serial / Change CSC) is waiting on
        // this deferred -- cancelling it ends the task the same way.
        runCatching { pendingPromptDeferred?.cancel() }
        // Closing the transports is what actually breaks a blocking USB read/write.
        runCatching { adbClient.close() }
        runCatching { transport.close() }
        runCatching { mtkTransport.close() }
        currentTaskJob?.cancel()
    }

    override fun onCleared() {
        super.onCleared()
        transport.unregisterDetachListener()
        transport.close()
        adbClient.close()
        runCatching { mtkTransport.close() }
    }
}
