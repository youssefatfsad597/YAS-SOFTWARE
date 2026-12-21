package com.edl.flasher

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.*
import com.edl.flasher.auth.AuthGate
import com.edl.flasher.auth.LicenseService
import com.edl.flasher.protocol.PartitionEntry
import com.edl.flasher.ui.EdlMainScreen
import com.edl.flasher.ui.EdlViewModel

class MainActivity : ComponentActivity() {

    private val viewModel: EdlViewModel by viewModels()
    private lateinit var licenseService: LicenseService
    @Volatile private var licenseAuthorized = false
    /** Recovery access token delivered by the password-reset deep link (yassoftware://reset-password). */
    private var recoveryToken by mutableStateOf<String?>(null)
    private var recoveryError by mutableStateOf<String?>(null)

    private fun handleDeepLink(intent: android.content.Intent?) {
        val data = intent?.data ?: return
        if (data.scheme != "yassoftware" || data.host != "reset-password") return
        // Supabase puts values in the fragment (#access_token=...); the web page may also
        // forward them as a query string. Accept both.
        val params = HashMap<String, String>()
        fun parse(raw: String?) {
            raw.orEmpty().split("&").forEach {
                val i = it.indexOf('=')
                if (i > 0) params[it.substring(0, i)] = android.net.Uri.decode(it.substring(i + 1).replace('+', ' '))
            }
        }
        parse(data.encodedFragment); parse(data.encodedQuery)
        val token = params["access_token"]
        if (!token.isNullOrBlank()) { recoveryToken = token; recoveryError = null }
        else recoveryError = params["error_description"] ?: "Invalid or expired recovery link. Request a new one."
        // Consume it so rotating the screen / re-resuming doesn't replay the link.
        intent.data = null
    }

    override fun onResume() {
        super.onResume()
        if (licenseAuthorized) viewModel.autoConnect()
    }

    // There is no exit/logout button inside the running app. Instead, actually leaving the
    // app (back button on the root screen, swiping it out of recents, the system reclaiming
    // it while finishing) is what ends the session: isFinishing() is true only when the
    // activity itself is going away, not during momentary onStop/onDestroy caused by file
    // pickers or other transient activities started on top of it. That keeps every close of
    // the app "counted" as a logout, requiring sign-in again on the next launch.
    override fun onDestroy() {
        if (isFinishing && ::licenseService.isInitialized) {
            licenseService.clearSession()
        }
        super.onDestroy()
    }

    override fun onNewIntent(intent: android.content.Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleDeepLink(intent)
        // USB_DEVICE_ATTACHED delivered while the app is open: permission may already be
        // granted by the system, so just rescan instead of asking again.
        if (licenseAuthorized) viewModel.autoConnect()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        licenseService = LicenseService(applicationContext)
        handleDeepLink(intent)
        setContent {
            MaterialTheme(colorScheme = darkColorScheme()) {
                AuthGate(service = licenseService,
                    recoveryToken = recoveryToken, recoveryError = recoveryError,
                    onRecoveryDone = { recoveryToken = null; recoveryError = null },
                    onAuthorizationChanged = { allowed ->
                    licenseAuthorized = allowed
                    if (allowed) viewModel.autoConnect()
                }) {
                val state by viewModel.uiState.collectAsState()
                var pendingPartition by remember { mutableStateOf<PartitionEntry?>(null) }

                val loaderPicker = rememberLauncherForActivityResult(
                    ActivityResultContracts.OpenDocument()
                ) { uri -> uri?.let(viewModel::setLoaderUri) }

                val frpFilePicker = rememberLauncherForActivityResult(
                    ActivityResultContracts.OpenDocument()
                ) { uri -> uri?.let(viewModel::setFrpFileUri) }

                val secEfsFilePicker = rememberLauncherForActivityResult(
                    ActivityResultContracts.OpenDocument()
                ) { uri -> uri?.let(viewModel::setSecEfsFileUri) }

                val persistentFilePicker = rememberLauncherForActivityResult(
                    ActivityResultContracts.OpenDocument()
                ) { uri -> uri?.let(viewModel::setPersistentFileUri) }

                val x216bFolderPicker = rememberLauncherForActivityResult(
                    ActivityResultContracts.OpenDocumentTree()
                ) { uri -> uri?.let(viewModel::autoDetectX216BFolder) }

                val rawProgramPicker = rememberLauncherForActivityResult(
                    ActivityResultContracts.OpenDocument()
                ) { uri -> uri?.let(viewModel::setRawProgramUri) }

                val patchXmlPicker = rememberLauncherForActivityResult(
                    ActivityResultContracts.OpenDocument()
                ) { uri -> uri?.let(viewModel::setPatchXmlUri) }

                val firmwareDirPicker = rememberLauncherForActivityResult(
                    ActivityResultContracts.OpenDocumentTree()
                ) { uri -> uri?.let(viewModel::setFirmwareDirUri) }

                val odinFolderPicker = rememberLauncherForActivityResult(
                    ActivityResultContracts.OpenDocumentTree()
                ) { uri -> uri?.let(viewModel::autoMapOdinFolder) }

                val blTarPicker = rememberLauncherForActivityResult(
                    ActivityResultContracts.OpenDocument()
                ) { uri -> uri?.let(viewModel::setBlTarUri) }

                val apTarPicker = rememberLauncherForActivityResult(
                    ActivityResultContracts.OpenDocument()
                ) { uri -> uri?.let(viewModel::setApTarUri) }

                val cpTarPicker = rememberLauncherForActivityResult(
                    ActivityResultContracts.OpenDocument()
                ) { uri -> uri?.let(viewModel::setCpTarUri) }

                val cscTarPicker = rememberLauncherForActivityResult(
                    ActivityResultContracts.OpenDocument()
                ) { uri -> uri?.let(viewModel::setCscTarUri) }

                val userdataTarPicker = rememberLauncherForActivityResult(
                    ActivityResultContracts.OpenDocument()
                ) { uri -> uri?.let(viewModel::setUserdataTarUri) }

                val t505nFormatPicker = rememberLauncherForActivityResult(
                    ActivityResultContracts.OpenDocument()
                ) { uri -> uri?.let(viewModel::formatT505NWithUri) }

                val backupSaver = rememberLauncherForActivityResult(
                    ActivityResultContracts.CreateDocument("application/octet-stream")
                ) { uri ->
                    val part = pendingPartition
                    if (uri != null && part != null) {
                        viewModel.backupPartition(part, uri)
                    }
                }

                val partitionImagePicker = rememberLauncherForActivityResult(
                    ActivityResultContracts.OpenDocument()
                ) { uri ->
                    val part = pendingPartition
                    if (uri != null && part != null) {
                        viewModel.flashSinglePartition(part, uri)
                    }
                }

                // ===== X135G (MTK BROM / Preloader) pickers =====
                var pendingX135gRead by remember { mutableStateOf<String?>(null) }
                var pendingX135gWrite by remember { mutableStateOf<String?>(null) }

                val x135gDaPicker = rememberLauncherForActivityResult(
                    ActivityResultContracts.OpenDocument()
                ) { uri -> uri?.let(viewModel::setX135gDaUri) }

                val x135gAuthPicker = rememberLauncherForActivityResult(
                    ActivityResultContracts.OpenDocument()
                ) { uri -> uri?.let(viewModel::setX135gAuthUri) }

                val x135gPreloaderPicker = rememberLauncherForActivityResult(
                    ActivityResultContracts.OpenDocument()
                ) { uri -> uri?.let(viewModel::setX135gPreloaderUri) }

                val x135gScatterPicker = rememberLauncherForActivityResult(
                    ActivityResultContracts.OpenDocument()
                ) { uri -> uri?.let(viewModel::setX135gScatterUri) }

                val x135gPartitionSaver = rememberLauncherForActivityResult(
                    ActivityResultContracts.CreateDocument("application/octet-stream")
                ) { uri ->
                    val name = pendingX135gRead
                    if (uri != null && name != null) {
                        viewModel.x135gSavePartition(name, uri)
                    }
                }

                val x135gImagePicker = rememberLauncherForActivityResult(
                    ActivityResultContracts.OpenDocument()
                ) { uri ->
                    val name = pendingX135gWrite
                    if (uri != null && name != null) {
                        viewModel.x135gWritePartition(name, uri)
                    }
                }

                // Gate 4 ("Write BCB / RO / MISC / PARA") verified raw-image picker.
                var pendingX135gRaw by remember { mutableStateOf<String?>(null) }
                val x135gRawImagePicker = rememberLauncherForActivityResult(
                    ActivityResultContracts.OpenDocument()
                ) { uri ->
                    val name = pendingX135gRaw
                    if (uri != null && name != null) {
                        viewModel.x135gWriteRawVerified(name, uri)
                    }
                }

                EdlMainScreen(
                    state = state,
                    onConnectUsb = viewModel::connectUsb,
                    onProbeChipInfo = viewModel::readSaharaDeviceInfo,
                    onPickLoader = { loaderPicker.launch(arrayOf("*/*")) },
                    onClearLoader = viewModel::clearLoader,
                    onSetGptLoaderChoice = viewModel::setGptLoaderChoice,
                    onPickFrpFile = { frpFilePicker.launch(arrayOf("*/*")) },
                    onPickSecEfsFile = { secEfsFilePicker.launch(arrayOf("*/*")) },
                    onPickPersistentFile = { persistentFilePicker.launch(arrayOf("*/*")) },
                    onPickX216BFolder = { x216bFolderPicker.launch(null) },
                    onRunX216BWipeAndWrite = viewModel::runX216BWipeAndWriteSequence,
                    onX135gConnect = viewModel::x135gConnect,
                    onX135gPickDa = { x135gDaPicker.launch(arrayOf("*/*")) },
                    onX135gPickAuth = { x135gAuthPicker.launch(arrayOf("*/*")) },
                    onX135gPickPreloader = { x135gPreloaderPicker.launch(arrayOf("*/*")) },
                    onX135gPickScatter = { x135gScatterPicker.launch(arrayOf("*/*")) },
                    onX135gToggleSlaBypass = viewModel::setX135gSlaBypass,
                    onX135gSelectPartition = viewModel::x135gSelectPartition,
                    onX135gReadPartition = { name ->
                        pendingX135gRead = name
                        x135gPartitionSaver.launch("${name}_x135g.bin")
                    },
                    onX135gWritePartition = { name ->
                        pendingX135gWrite = name
                        x135gImagePicker.launch(arrayOf("*/*"))
                    },
                    onX135gErasePartition = viewModel::x135gErasePartition,
                    onX135gEraseFrp = viewModel::x135gEraseFrp,
                    onX135gFormatWipe = viewModel::x135gFormatWipe,
                    onX135gReboot = viewModel::x135gReboot,
                    onX135gResolveDaDialog = viewModel::x135gResolveDaDialog,
                    onX135gSetEmiMode = viewModel::setX135gEmiMode,
                    onX135gSaveEmiPreloader = viewModel::x135gSaveEmiPreloader,
                    onX135gShowCacheFolder = viewModel::x135gShowCacheFolder,
                    onX135gResolveEmiDialog = viewModel::x135gResolveEmiDialog,
                    onX135gReadBcb = viewModel::x135gReadBcb,
                    onX135gWriteBcb = viewModel::x135gWriteBcb,
                    onX135gBackupToCache = viewModel::x135gBackupPartitionToCache,
                    onX135gEraseRaw = viewModel::x135gEraseRawVerified,
                    onX135gPickRawImage = { name ->
                        pendingX135gRaw = name
                        x135gRawImagePicker.launch(arrayOf("*/*"))
                    },
                    onX135gTogglePartitionSelection = viewModel::x135gTogglePartitionSelection,
                    onX135gSelectAllPartitions = viewModel::x135gSelectAllPartitions,
                    onX135gClearPartitionSelection = viewModel::x135gClearPartitionSelection,
                    onX135gEraseSelectedPartitions = viewModel::x135gEraseSelectedPartitions,
                    onX135gBackupSelectedPartitions = viewModel::x135gBackupSelectedToCache,
                    onToggleEmbeddedFirmware = viewModel::setUseEmbeddedFirmware,
                    onForceBrom = viewModel::t509ForceBrom,
                    onFixHandshake = viewModel::t509FixHandshake,
                    onExitBrom = viewModel::t509ExitBrom,
                    onT509FormatFrp = viewModel::t509FormatFrp,
                    onStorageSelected = viewModel::setStorageType,
                    onRunSaharaAndFirehose = { viewModel.runSaharaAndConfigureFirehose(autoReadGpt = true) },
                    onReadGpt = viewModel::readAllGptPartitions,
                    onDiagnoseWrite = viewModel::diagnoseStorageWrite,
                    onLunFilterSelected = viewModel::setLunFilter,
                    onTogglePartSelection = viewModel::togglePartitionSelection,
                    onSelectAllParts = viewModel::selectAllVisiblePartitions,
                    onClearPartSelection = viewModel::clearPartitionSelection,
                    onEraseSelectedParts = viewModel::eraseSelectedPartitions,
                    onBackupPartition = { part ->
                        pendingPartition = part
                        backupSaver.launch("${part.name}_lun${part.lun}.bin")
                    },
                    onFlashPartition = { part ->
                        pendingPartition = part
                        partitionImagePicker.launch(arrayOf("*/*"))
                    },
                    onErasePartition = viewModel::eraseSinglePartition,
                    onResetFrp = viewModel::resetFrpLock,
                    onFactoryReset = viewModel::factoryResetUserdata,
                    onPickRawProgram = { rawProgramPicker.launch(arrayOf("text/xml", "application/xml", "*/*")) },
                    onPickPatchXml = { patchXmlPicker.launch(arrayOf("text/xml", "application/xml", "*/*")) },
                    onPickFirmwareDir = { firmwareDirPicker.launch(null) },
                    onFlashFirmwareXml = viewModel::flashFullFirmwarePackage,
                    onResetDevice = viewModel::resetDevice,
                    onClearLogs = viewModel::clearLogs,
                    onStopTask = viewModel::stopCurrentTask,
                    onConnectOdinDevice = viewModel::connectSamsungDownloadMode,
                    onReadOdinDeviceInfo = viewModel::readOdinDeviceInfo,
                    onPickBlTar = { blTarPicker.launch(arrayOf("*/*")) },
                    onPickApTar = { apTarPicker.launch(arrayOf("*/*")) },
                    onPickCpTar = { cpTarPicker.launch(arrayOf("*/*")) },
                    onPickCscTar = { cscTarPicker.launch(arrayOf("*/*")) },
                    onPickUserdataTar = { userdataTarPicker.launch(arrayOf("*/*")) },
                    onPickAutoFirmwareFolder = { odinFolderPicker.launch(null) },
                    onClearAllOdinSlots = viewModel::clearAllOdinSlots,
                    onRunOdinFlash = viewModel::runOdinFlashSequence,
                    onToggleOdinSlot = viewModel::toggleOdinSlot,
                    onToggleOdinEntry = viewModel::toggleOdinEntry,
                    onClearBlTar = viewModel::clearBlTar,
                    onClearApTar = viewModel::clearApTar,
                    onClearCpTar = viewModel::clearCpTar,
                    onClearCscTar = viewModel::clearCscTar,
                    onClearUserdataTar = viewModel::clearUserdataTar,
                    onFormatT505N = { t505nFormatPicker.launch(arrayOf("*/*")) },
                    onRunT505NFormatFrp = viewModel::runT505NFormatFrpSequence,
                    onRunT505NEraseFrp = viewModel::runT505NEraseFrpSequence,
                    onToggleOdinAutoReboot = viewModel::setOdinAutoReboot,
                    onExitDownloadMode = viewModel::exitDownloadMode,
                    onReadMtpInfo = viewModel::readMtpInfo,
                    onMtpRebootAt = viewModel::atRebootDevice,
                    onMtpDownloadAt = viewModel::atToDownloadMode,
                    onReadAdbInfo = viewModel::readAdbInfo,
                    onAdbReboot = viewModel::adbRebootTo,
                    onAdbShell = viewModel::runAdbShell,
                    onAdbScript = viewModel::runAdbScript,
                    onAdbScriptWait = viewModel::runAdbScriptWait,
                    onMtpFormatAt = viewModel::atFormatDevice,
                    onChangeSerial = viewModel::runChangeSerial,
                    onChangeCsc = viewModel::runChangeCsc,
                    onSubmitPrompt = viewModel::submitPromptInput,
                    onCancelPrompt = viewModel::cancelPrompt,
                    onShowInfoPopup = viewModel::showPhoneInfoPopup
                )
                }
            }
        }
    }
}
