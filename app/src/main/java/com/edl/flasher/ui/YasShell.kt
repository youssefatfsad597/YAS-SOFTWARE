package com.edl.flasher.ui

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.*
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/**
 * v5.0 "exact glass" shell -- the Home / Devices / Tools / Console navigation (bottom nav,
 * bilingual AR/EN toggle) on top of the real [EdlMainScreen] tabs. No USB/protocol logic
 * lives here and there are NO redirect-only model stubs: tapping a device or a tool opens
 * the matching real tab (tabContent) directly -- the same page that owns the file pickers,
 * confirm dialogs and live progress for that model.
 *
 * Technical content (tabContent / console: hex, tables, logs) is always force-LTR,
 * independent of the AR/EN toggle below -- same rule EdlMainScreen already applies globally.
 */

private class ShellDevice(val name: String, val tab: Int, val family: Family, val connected: Boolean)
private enum class Family { MTK, UNISOC }

@Composable
internal fun YasShell(
    state: EdlUiState,
    selectedTab: Int,
    onSelectTab: (Int) -> Unit,
    onConnectUsb: () -> Unit,
    onReadAdbInfo: () -> Unit,
    onAdbReboot: (String, String) -> Unit,
    // Real 9008 Firehose factory reset -- the Home "Tools" quick action used to be a bare
    // redirect into the bottom-nav Tools page; it now executes the actual operation.
    onFactoryReset: () -> Unit,
    onClearLogs: () -> Unit,
    onStopTask: () -> Unit,
    // Opens the per-device/per-tool connection guide sheet (GuideSheet) for the given tab
    // index without leaving Home -- the "دليل التوصيل" quick button next to each device.
    onShowGuide: (Int) -> Unit = {},
    // Lets a caller (e.g. the post-connect overlay) jump the shell straight to a
    // bottom-nav section -- 0 Home, 1 Devices, 2 Tools, 3 Console -- from outside, since
    // `nav` below is otherwise private rememberSaveable state. Consumed once via
    // onNavRequestHandled so it doesn't re-fire on recomposition/rotation.
    navRequest: Int? = null,
    onNavRequestHandled: () -> Unit = {},
    topBar: @Composable () -> Unit,
    inspector: @Composable (Modifier) -> Unit,
    console: @Composable (Modifier) -> Unit,
    page: @Composable () -> Unit
) {
    var nav by rememberSaveable { mutableIntStateOf(0) }       // 0 Home, 1 Devices, 2 Tools, 3 Console
    var opened by rememberSaveable { mutableStateOf(false) }   // a real tab (tabContent) is on screen
    LaunchedEffect(navRequest) {
        val target = navRequest ?: return@LaunchedEffect
        nav = target
        opened = false
        onNavRequestHandled()
    }
    var homeTools by rememberSaveable { mutableStateOf(false) }
    var chip by rememberSaveable { mutableIntStateOf(0) }
    var confirmFactoryReset by rememberSaveable { mutableStateOf(false) }
    var arabic by rememberSaveable { mutableStateOf(false) }
    fun t(en: String, ar: String) = if (arabic) ar else en

    val devices = remember(state.x135gConnected, state.usbConnected, state.odinConnected, state.t509BromConnected) {
        listOf(
            ShellDevice("X135G", 1, Family.MTK, state.x135gConnected),
            ShellDevice("X216B", 0, Family.UNISOC, state.usbConnected),
            ShellDevice("T505N", 2, Family.UNISOC, state.odinConnected),
            ShellDevice("T509", 3, Family.UNISOC, state.t509BromConnected)
        )
    }
    val anyConnected = devices.any { it.connected } || state.adbConnected

    fun open(tabIndex: Int) { onSelectTab(tabIndex); opened = true }
    fun back() = when {
        opened -> opened = false
        nav != 0 -> nav = 0
        else -> Unit
    }
    BackHandler(enabled = opened || nav != 0) { back() }

    fun infoField(key: String): String =
        state.x135gInfoText.lineSequence()
            .firstOrNull { ':' in it && it.substringBefore(':').contains(key, ignoreCase = true) }
            ?.substringAfter(':')?.trim()?.takeIf { it.isNotBlank() } ?: "--"

    // Live detected-device label for the header indicator: the active protocol/mode for a
    // real session, the USB kind for a detected-but-not-opened device, or empty when the
    // bus is empty. Replaces the old hardcoded "MT6789" placeholder.
    val detectedDevice: String = when {
        anyConnected -> connModeLabel(state).ifBlank { "USB" }
        state.usbAny -> state.usbKind.ifBlank { "USB" }
        else -> ""
    }
    val idleDeviceLabel = t("No device", "لا يوجد جهاز")

    val direction = if (arabic) LayoutDirection.Rtl else LayoutDirection.Ltr
    CompositionLocalProvider(LocalLayoutDirection provides direction) {
        Column(Modifier.fillMaxSize()) {

            // ---------------- header ----------------
            Row(
                Modifier.fillMaxWidth().padding(18.dp, 20.dp, 18.dp, 8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                when {
                    opened -> {
                        IconChip(if (arabic) "\u203A" else "\u2039", onClick = ::back)
                        Spacer(Modifier.width(10.dp))
                        YText(
                            EXACT_TAB_TITLES.getOrElse(selectedTab) { "" },
                            size = 17.sp, weight = FontWeight.ExtraBold, color = Yas.Text
                        )
                    }
                    nav == 0 -> Column {
                        YText(
                            "YAS", size = 30.sp, weight = FontWeight.ExtraBold,
                            brush = Brush.linearGradient(listOf(Yas.Text, Color(0xFF9FD9EE)))
                        )
                        // Version comes from YasVersion (BuildConfig) -- never a stale
                        // hardcoded number; the connection mode lives in the device pill.
                        YText(
                            "SOFTWARE \u00b7 v${YasVersion.short}",
                            size = 11.sp, color = Yas.Muted, mono = true
                        )
                    }
                    else -> YText(
                        listOf("", t("Devices", "\u0627\u0644\u0623\u062c\u0647\u0632\u0629"), t("Tools", "\u0627\u0644\u0623\u062f\u0648\u0627\u062a"), t("Console", "\u0627\u0644\u0633\u062c\u0644"))[nav],
                        size = 20.sp, weight = FontWeight.ExtraBold, color = Yas.Text
                    )
                }
                Spacer(Modifier.weight(1f))
                IconChip(if (arabic) "EN" else "AR") { arabic = !arabic }
                Spacer(Modifier.width(8.dp))
                // Live USB / connected device indicator (upper-right header region): shows
                // the currently detected device, pulsing green while a session is open.
                DevicePill(
                    connected = detectedDevice.isNotEmpty(),
                    label = detectedDevice.ifEmpty { idleDeviceLabel },
                    onClick = onConnectUsb
                )
            }

            // ---------------- body ----------------
            Box(Modifier.weight(1f).fillMaxWidth()) {
                AnimatedContent(
                    targetState = Pair(opened, nav),
                    // v5.1: a plain crossfade let the outgoing and incoming pages render on
                    // top of each other for a frame whenever their heights differed, which
                    // read as "stuck together". A small, direction-aware slide (toward the
                    // new tab + a quick fade) keeps the two pages visually separated the
                    // whole time and makes the switch read as one page replacing another.
                    transitionSpec = {
                        val forward = targetState.second >= initialState.second
                        val dx = if (forward) 36 else -36
                        (slideInHorizontally(tween(220, easing = FastOutSlowInEasing)) { dx } + fadeIn(tween(220)))
                            .togetherWith(slideOutHorizontally(tween(180, easing = FastOutSlowInEasing)) { -dx / 2 } + fadeOut(tween(140)))
                    },
                    label = "yas-shell-body"
                ) { (isOpened, navIdx) ->
                    when {
                        isOpened -> CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
                            Box(Modifier.padding(horizontal = 10.dp)) { page() }
                        }

                        navIdx == 0 -> Column(Modifier.fillMaxSize().padding(horizontal = 18.dp)) {
                            Segmented(
                                left = t("This device", "\u0647\u0630\u0627 \u0627\u0644\u062c\u0647\u0627\u0632") to !homeTools,
                                right = t("Tools", "\u0623\u062f\u0648\u0627\u062a") to homeTools,
                                onLeft = { homeTools = false }, onRight = { homeTools = true }
                            )
                            Spacer(Modifier.height(14.dp))
                            if (homeTools) Column(Modifier.verticalScroll(rememberScrollState())) {
                                val idle = !state.isBusy
                                // Two clearly-labeled entry points into the MTP / ADB tool (tab 7):
                                // "MTP" (plain USB connection, no debugging needed) and "ADB"
                                // (reads ADB info over USB debugging) -- no extra explanation text,
                                // just the two labels so it's obvious which is which.
                                ActionRow(t("MTP", "MTP")) { open(7) }
                                ActionRow(t("ADB", "ADB"), enabled = idle) { onReadAdbInfo() }
                                ActionRow(t("Reboot", "\u0625\u0639\u0627\u062f\u0629 \u062a\u0634\u063a\u064a\u0644"), enabled = idle) { onAdbReboot("", "Normal Reboot") }
                                ActionRow(t("Reboot to Download Mode", "\u0625\u0639\u0627\u062f\u0629 \u062a\u0634\u063a\u064a\u0644 \u0644\u0648\u0636\u0639 Download"), enabled = idle) { onAdbReboot("download", "Download Mode") }
                                ActionRow(t("Reboot to Recovery", "\u0625\u0639\u0627\u062f\u0629 \u062a\u0634\u063a\u064a\u0644 \u0644\u0648\u0636\u0639 Recovery"), enabled = idle) { onAdbReboot("recovery", "Recovery") }
                                ActionRow(t("Factory Reset (9008)", "\u0636\u0628\u0637 \u0627\u0644\u0645\u0635\u0646\u0639 (9008)"), danger = true, enabled = idle) { confirmFactoryReset = true }
                            } else Column(Modifier.verticalScroll(rememberScrollState())) {
                                Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    devices.forEachIndexed { i, dv -> SelectChip(dv.name, i == chip, dv.connected) { chip = i } }
                                }
                                Spacer(Modifier.height(16.dp))
                                DeviceInfoCard(
                                    connected = devices[chip].connected,
                                    modeText = connModeLabel(state).ifBlank { "USB" },
                                    t = ::t, info = ::infoField
                                )
                                Spacer(Modifier.height(14.dp))
                                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                    // Direct, real access: opens the model's own tab with its
                                    // genuine actions -- no intermediate button-shell page.
                                    GridButton(
                                        t("Open ${devices[chip].name} tools", "\u0627\u0641\u062a\u062d \u0623\u062f\u0648\u0627\u062a ${devices[chip].name}"),
                                        danger = false, Modifier.weight(1f), primary = true
                                    ) { open(devices[chip].tab) }
                                    // "دليل التوصيل": opens the same per-device connection guide
                                    // sheet used elsewhere (how to get this exact model into its
                                    // flashing mode) right from Home, without opening the tab.
                                    GridButton(
                                        t("Connection Guide", "\u062f\u0644\u064a\u0644 \u0627\u0644\u062a\u0648\u0635\u064a\u0644"),
                                        danger = false, Modifier.weight(1f), primary = false
                                    ) { onShowGuide(devices[chip].tab) }
                                }
                            }
                        }

                        navIdx == 1 -> Column(Modifier.fillMaxSize().padding(horizontal = 18.dp)) {
                            Column(Modifier.verticalScroll(rememberScrollState())) {
                                // v5.1: the small status line under each device name (mode /
                                // "waiting for device") was redundant clutter next to the ON/--
                                // badge, which already says the same thing at a glance -- removed.
                                devices.forEachIndexed { i, d -> DeviceListRow(name = d.name, connected = d.connected) { open(d.tab) } }
                                Spacer(Modifier.height(10.dp))
                                // Device identity panel (IMEI / serial / model with COPY
                                // badges) -- was wired into the shell but never rendered.
                                inspector(Modifier.fillMaxWidth())
                            }
                        }

                        navIdx == 2 -> Column(Modifier.fillMaxSize().padding(horizontal = 18.dp)) {
                            Column(Modifier.verticalScroll(rememberScrollState())) {
                                EXACT_TOOLS.forEach { tool ->
                                    ToolRow(t(tool.titleEn, tool.titleAr), t(tool.subEn, tool.subAr)) {
                                        open(tool.tab)
                                    }
                                }
                                Spacer(Modifier.height(8.dp))
                                topBar()
                            }
                        }

                        else -> console(Modifier.fillMaxSize())
                    }
                }
            }

            // Live task banner: reachable from every page, never hidden behind a tab switch.
            if (state.isBusy && !(nav == 3 && !opened)) {
                Row(
                    Modifier.fillMaxWidth().padding(14.dp, 6.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Row(
                        Modifier.weight(1f).clip(Pill).background(Color(0x1A22D3EE))
                            .border(1.dp, Color(0x5922D3EE), Pill)
                            .clickable { opened = false; nav = 3 }
                            .padding(horizontal = 14.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        PulseDot(Yas.SkyText, pulsing = true)
                        YText(t("Task running \u00b7 view log", "\u0645\u0647\u0645\u0629 \u0634\u063a\u0627\u0644\u0629 \u00b7 \u0639\u0631\u0636 \u0627\u0644\u0633\u062c\u0644"), size = 11.5.sp, color = Yas.SkyText, weight = FontWeight.Bold)
                    }
                    GridButton(t("Stop", "\u0625\u064a\u0642\u0627\u0641"), danger = true, onClick = onStopTask)
                }
            }

            // ---------------- bottom nav ----------------
            Row(
                Modifier.fillMaxWidth()
                    .background(Color(0x990A0D18))
                    .padding(horizontal = 8.dp, vertical = 10.dp),
                horizontalArrangement = Arrangement.SpaceAround
            ) {
                listOf(
                    Triple(t("Home", "\u0627\u0644\u0631\u0626\u064a\u0633\u064a\u0629"), 0, NavGlyph.HOME),
                    Triple(t("Devices", "\u0627\u0644\u0623\u062c\u0647\u0632\u0629"), 1, NavGlyph.DEVICES),
                    Triple(t("Tools", "\u0627\u0644\u0623\u062f\u0648\u0627\u062a"), 2, NavGlyph.TOOLS),
                    Triple(t("Console", "\u0627\u0644\u0633\u062c\u0644"), 3, NavGlyph.CONSOLE)
                ).forEach { (label, idx, glyph) ->
                    val on = idx == nav && !opened
                    val tint = if (on) Yas.SkyText else Yas.Muted
                    Column(
                        Modifier.clip(RoundedCornerShape(14.dp))
                            .background(if (on) Yas.GlassFillStrong else Color.Transparent)
                            .clickable { nav = idx; opened = false }
                            .padding(horizontal = 14.dp, vertical = 6.dp),
                        horizontalAlignment = Alignment.CenterHorizontally
                    ) {
                        NavIcon(glyph, tint)
                        Spacer(Modifier.height(3.dp))
                        YText(label, size = 9.5.sp, color = tint, weight = if (on) FontWeight.Bold else FontWeight.SemiBold)
                    }
                }
            }
        }
    }

    if (confirmFactoryReset) {
        YASConfirmDialog(
            title = t("Factory reset?", "\u0636\u0628\u0637 \u0627\u0644\u0645\u0635\u0646\u0639\u061f"),
            message = t(
                "9008 Firehose factory reset. Requires the device in EDL with Firehose ready and the GPT read first (GPT Partitions tool). User data will be lost.",
                "\u0636\u0628\u0637 \u0645\u0635\u0646\u0639 \u0639\u0628\u0631 9008 Firehose. \u064a\u0644\u0632\u0645 \u0623\u0646 \u064a\u0643\u0648\u0646 \u0627\u0644\u062c\u0647\u0627\u0632 \u0641\u064a EDL \u0648\u0627\u0644\u0640 Firehose \u062c\u0627\u0647\u0632\u064b\u0627 \u0648\u0642\u0631\u0627\u0621\u0629 GPT \u0623\u0648\u0644\u064b\u0627 (\u0623\u062f\u0627\u0629 \u0623\u0642\u0633\u0627\u0645 GPT). \u062c\u0645\u064a\u0639 \u0627\u0644\u0628\u064a\u0627\u0646\u0627\u062a \u0633\u064a\u062a\u0645 \u0645\u0633\u062d\u0647\u0627."
            ),
            confirmText = t("Factory Reset", "\u0636\u0628\u0637 \u0627\u0644\u0645\u0635\u0646\u0639"),
            danger = true,
            risk = t(
                "The device goes back to factory state -- all data and apps are erased permanently.",
                "\u0627\u0644\u062c\u0647\u0627\u0632 \u064a\u0639\u0648\u062f \u0644\u062d\u0627\u0644\u0629 \u0627\u0644\u0645\u0635\u0646\u0639 -- \u0643\u0644 \u0627\u0644\u0628\u064a\u0627\u0646\u0627\u062a \u0648\u0627\u0644\u062a\u0637\u0628\u064a\u0642\u0627\u062a \u062a\u062a\u0645\u0633\u062d \u0628\u0634\u0643\u0644 \u062f\u0627\u0626\u0645."
            ),
            onConfirm = {
                confirmFactoryReset = false
                onFactoryReset()
            },
            onDismiss = { confirmFactoryReset = false }
        )
    }
}

// =====================================================================================
//  static data -- mirrors the approved preview 1:1
// =====================================================================================

private val EXACT_TAB_TITLES = listOf("X216B", "X135G", "T505N", "T509", "Read GPT", "XML Flasher", "Samsung Odin", "MTP / ADB", "\u0627\u0644\u0634\u0631\u062d")

/** Tools page: every entry opens its REAL tab directly (the tab owns the actual controls,
 *  file pickers and confirm dialogs). The old per-tool dummy button rows and the
 *  redirect-only "Erase FRP (9008)" entry are gone -- FRP/factory/power live in the
 *  "Device Power & Service" card inside the GPT Partitions tool itself. */
private class ShellTool(
    val titleEn: String, val titleAr: String,
    val subEn: String, val subAr: String,
    val tab: Int
)

private val EXACT_TOOLS = listOf(
    ShellTool("GPT Partitions (9008 EDL)", "\u0623\u0642\u0633\u0627\u0645 GPT (9008 EDL)", "Loader \u00b7 GPT table \u00b7 power & service", "\u0627\u0644\u0644\u0648\u062f\u0631 \u00b7 \u062c\u062f\u0648\u0644 GPT \u00b7 \u0627\u0644\u0637\u0627\u0642\u0629 \u0648\u0627\u0644\u062e\u062f\u0645\u0629", 4),
    ShellTool("XML Flasher", "\u0641\u0644\u0627\u0634\u0631 XML", "rawprogram / patch XML", "\u0628\u0631\u0645\u062c\u0629 \u062e\u0627\u0645 / \u062a\u0639\u062f\u064a\u0644 XML", 5),
    ShellTool("Samsung Odin", "\u0633\u0627\u0645\u0633\u0648\u0646\u062c Odin", "Download Mode firmware flash", "\u0641\u0644\u0627\u0634 \u0641\u064a\u0631\u0645\u0648\u064a\u0631 \u0648\u0636\u0639 Download", 6),
    ShellTool("MTP / ADB", "MTP / ADB", "Info \u00b7 reboots \u00b7 serial, CSC, Knox", "\u0645\u0639\u0644\u0648\u0645\u0627\u062a \u00b7 \u0625\u0639\u0627\u062f\u0629 \u062a\u0634\u063a\u064a\u0644 \u00b7 Serial \u0648 CSC \u0648 Knox", 7),
    // Full tool guide: how to enter the flashing/EDL mode for every supported model, how to
    // leave EDL again, and a searchable explanation of every button -- was previously only
    // reachable as a hidden tab, now it lives together with the rest of the Tools page.
    ShellTool(
        "Guide \u00b7 how to flash each model", "\u0627\u0644\u0634\u0631\u062d \u00b7 \u0627\u0632\u0627\u064a \u062a\u062f\u062e\u0644 \u0648\u0636\u0639 \u0627\u0644\u0641\u0644\u0627\u0634/EDL \u0644\u0643\u0644 \u0645\u0648\u062f\u064a\u0644",
        "Every button, every device mode, FAQ", "\u0643\u0644 \u0632\u0631\u0627\u0631 \u0648\u0643\u0644 \u0648\u0636\u0639 \u0648\u0627\u0644\u0623\u0633\u0626\u0644\u0629 \u0627\u0644\u0634\u0627\u0626\u0639\u0629",
        8
    )
)

private fun connModeLabel(s: EdlUiState): String = when {
    s.t509BromConnected -> "Unisoc BROM"
    s.usbConnected -> "9008 EDL"
    s.odinConnected -> "Samsung Odin"
    s.x135gConnected -> "MTK Preloader"
    s.adbConnected -> "ADB"
    s.usbAny -> s.usbKind.ifBlank { "USB" }
    // Empty means "nothing detected" -- callers render their own localized idle label.
    // The old hardcoded fallback here printed "MT6789" in the Home header even with no
    // device on the bus.
    else -> ""
}

// =====================================================================================
//  shell-local building blocks -- thin, glass-styled wrappers around the shared
//  Yas tokens / YText so this file never duplicates color literals.
// =====================================================================================

@Composable
private fun YText(
    text: String, size: androidx.compose.ui.unit.TextUnit, color: Color = Yas.Text,
    weight: FontWeight = FontWeight.Normal, mono: Boolean = false, brush: Brush? = null,
    spacing: androidx.compose.ui.unit.TextUnit = androidx.compose.ui.unit.TextUnit.Unspecified,
    modifier: Modifier = Modifier,
    maxLines: Int = Int.MAX_VALUE,
    overflow: androidx.compose.ui.text.style.TextOverflow = androidx.compose.ui.text.style.TextOverflow.Clip
) {
    androidx.compose.material3.Text(
        text, fontSize = size, fontWeight = weight,
        color = if (brush != null) Color.Unspecified else color,
        fontFamily = if (mono) FontFamily.Monospace else FontFamily.Default,
        letterSpacing = spacing,
        maxLines = maxLines,
        overflow = overflow,
        style = if (brush != null) androidx.compose.ui.text.TextStyle(brush = brush) else androidx.compose.ui.text.TextStyle.Default,
        modifier = modifier
    )
}

@Composable
private fun IconChip(text: String, onClick: () -> Unit) {
    Box(
        Modifier.clip(Pill).background(Yas.GlassFill).border(1.dp, Yas.GlassBorder, Pill)
            .clickable(onClick = onClick).size(36.dp),
        contentAlignment = Alignment.Center
    ) { YText(text, 12.sp, Yas.Text, FontWeight.Bold) }
}

/** Live USB / connected-device indicator. Green + pulsing while a session (or a detected
 *  device) is present; quiet muted "No device" otherwise. Tap = connect / re-scan. */
@Composable
private fun DevicePill(connected: Boolean, label: String, onClick: () -> Unit) {
    val color = if (connected) Yas.Success else Yas.Muted
    Row(
        Modifier.clip(Pill)
            .background(if (connected) Color(0x2410B981) else Yas.GlassFill)
            .border(1.dp, if (connected) Color(0x6610B981) else Yas.GlassBorder, Pill)
            .clickable(onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 8.dp)
            .widthIn(max = 170.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        PulseDot(color, pulsing = connected)
        YText(label, 11.5.sp, if (connected) color else Yas.TextSoft, FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

@Composable
private fun PulseDot(color: Color, pulsing: Boolean) {
    val alpha by if (pulsing) {
        val transition = rememberInfiniteTransition(label = "pulse")
        transition.animateFloat(
            initialValue = 0.35f, targetValue = 1f,
            animationSpec = infiniteRepeatable(tween(900), RepeatMode.Reverse), label = "pulse-alpha"
        )
    } else remember { mutableFloatStateOf(1f) }
    Box(Modifier.size(7.dp).clip(CircleShape).background(color.copy(alpha = alpha)))
}

@Composable
private fun Segmented(left: Pair<String, Boolean>, right: Pair<String, Boolean>, onLeft: () -> Unit, onRight: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().clip(S16).background(Yas.GlassFill).border(1.dp, Yas.GlassBorder, S16).padding(3.dp)
    ) {
        SegmentedButton(left.first, left.second, Modifier.weight(1f), onLeft)
        SegmentedButton(right.first, right.second, Modifier.weight(1f), onRight)
    }
}

@Composable
private fun SegmentedButton(label: String, on: Boolean, modifier: Modifier, onClick: () -> Unit) {
    Box(
        modifier.clip(RoundedCornerShape(12.dp))
            .background(if (on) Yas.GlassFillStrong else Color.Transparent)
            .border(1.dp, if (on) Yas.GlassBorderSoft else Color.Transparent, RoundedCornerShape(12.dp))
            .clickable(onClick = onClick).padding(vertical = 10.dp),
        contentAlignment = Alignment.Center
    ) { YText(label, 12.5.sp, if (on) Yas.Text else Yas.Muted, if (on) FontWeight.Bold else FontWeight.SemiBold) }
}

@Composable
private fun SelectChip(name: String, selected: Boolean, connected: Boolean, onClick: () -> Unit) {
    val shape = RoundedCornerShape(12.dp)
    Row(
        Modifier.clip(shape)
            .background(if (selected) Color(0x380EA5E9) else Yas.GlassFill)
            .border(1.dp, if (selected) Color(0x8C5ED3F3) else Yas.GlassBorder, shape)
            .clickable(onClick = onClick).padding(horizontal = 14.dp, vertical = 9.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        if (connected) PulseDot(Yas.Success, pulsing = false)
        YText(name, 12.5.sp, if (selected) Yas.Text else Yas.Muted, if (selected) FontWeight.Bold else FontWeight.Medium)
    }
}

@Composable
private fun DeviceInfoCard(connected: Boolean, modeText: String, t: (String, String) -> String, info: (String) -> String) {
    Column(
        Modifier.fillMaxWidth().clip(S20).background(Yas.GlassFillStrong).border(1.dp, Yas.GlassBorder, S20).padding(18.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            YText(t("Device Info", "\u0645\u0639\u0644\u0648\u0645\u0627\u062a \u0627\u0644\u062c\u0647\u0627\u0632"), 13.5.sp, Yas.Text, FontWeight.ExtraBold)
            Spacer(Modifier.weight(1f))
            Box(
                Modifier.clip(RoundedCornerShape(7.dp)).background(Color(0x2422D3EE)).border(1.dp, Color(0x5922D3EE), RoundedCornerShape(7.dp))
                    .padding(horizontal = 7.dp, vertical = 4.dp)
            ) { YText(if (connected) modeText else t("IDLE", "\u062e\u0627\u0645\u0644"), 9.5.sp, Yas.SkyText, FontWeight.ExtraBold) }
        }
        if (!connected) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(7.dp)) {
                PulseDot(Yas.SkyText, pulsing = true)
                YText(t("Waiting for device\u2026", "\u0641\u064a \u0627\u0646\u062a\u0638\u0627\u0631 \u0627\u0644\u062c\u0647\u0627\u0632\u2026"), 11.sp, Yas.SkyText)
            }
        } else {
            InfoLine(Color(0x387C3AED), t("Chipset", "\u0627\u0644\u0634\u0631\u064a\u062d\u0629"), info("chip"))
            InfoLine(Color(0x2E0EA5E9), t("Storage", "\u0627\u0644\u062a\u062e\u0632\u064a\u0646"), info("storage"))
            InfoLine(Color(0x2E10B981), t("Partitions", "\u0627\u0644\u0623\u0642\u0633\u0627\u0645"), info("partition"))
        }
    }
}

@Composable
private fun InfoLine(tint: Color, label: String, value: String) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        Box(Modifier.size(32.dp).clip(RoundedCornerShape(10.dp)).background(tint))
        Box(Modifier.weight(1f)) { YText(label, 11.5.sp, Yas.Muted) }
        YText(value, 11.5.sp, Yas.Text, FontWeight.SemiBold, mono = true)
    }
}

@Composable
private fun DeviceListRow(name: String, connected: Boolean, onClick: () -> Unit) {
    val shape = RoundedCornerShape(20.dp)
    Row(
        Modifier.fillMaxWidth().padding(bottom = 9.dp).clip(shape)
            .background(if (connected) Color(0x240EA5E9) else Yas.GlassFill)
            .border(1.dp, if (connected) Color(0x735ED3F3) else Yas.GlassBorder, shape)
            .clickable(onClick = onClick).padding(16.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        YText(name, 14.sp, Yas.Text, FontWeight.ExtraBold)
        Box(
            Modifier.clip(RoundedCornerShape(7.dp))
                .background(if (connected) Color(0x2910B981) else Yas.GlassFill)
                .border(1.dp, if (connected) Color(0x6610B981) else Yas.GlassBorder, RoundedCornerShape(7.dp))
                .padding(horizontal = 7.dp, vertical = 3.dp)
        ) { YText(if (connected) "ON" else "--", 9.5.sp, if (connected) Yas.Success else Yas.Muted, FontWeight.ExtraBold) }
    }
}

@Composable
private fun ToolRow(title: String, subtitle: String, onClick: () -> Unit) {
    val shape = RoundedCornerShape(20.dp)
    Column(
        Modifier.fillMaxWidth().padding(bottom = 7.dp).clip(shape)
            .background(Yas.GlassFill)
            .border(1.dp, Yas.GlassBorder, shape)
            .clickable(onClick = onClick).padding(16.dp)
    ) {
        YText(title, 14.sp, Yas.Text, FontWeight.Bold)
        Spacer(Modifier.height(4.dp))
        YText(subtitle, 11.sp, Yas.Muted)
    }
}

@Composable
private fun ActionRow(title: String, enabled: Boolean = true, danger: Boolean = false, onClick: () -> Unit) {
    val shape = RoundedCornerShape(20.dp)
    val color = if (!enabled) Yas.Muted else if (danger) Yas.DangerText else Yas.Text
    Row(
        Modifier.fillMaxWidth().padding(bottom = 9.dp).clip(shape)
            .background(if (danger) Color(0x1EDC2626) else Yas.GlassFill)
            .border(1.dp, if (danger) Color(0x66DC2626) else Yas.GlassBorder, shape)
            .clickable(enabled = enabled, onClick = onClick)
            .padding(16.dp),
        verticalAlignment = Alignment.CenterVertically
    ) { YText(title, 13.5.sp, color, FontWeight.SemiBold) }
}

@Composable
private fun GridButton(label: String, danger: Boolean, modifier: Modifier = Modifier, primary: Boolean = false, onClick: () -> Unit) {
    val shape = RoundedCornerShape(14.dp)
    val base = modifier.clip(shape)
    val filled = if (primary) base.background(Brush.verticalGradient(listOf(Color(0xFF38BDF8), Yas.Primary)))
    else base.background(if (danger) Color(0x24DC2626) else Yas.GlassFill)
    Box(
        filled
            .border(1.dp, if (danger) Color(0x66DC2626) else Yas.GlassBorder, shape)
            .clickable(onClick = onClick)
            .padding(vertical = 12.dp),
        contentAlignment = Alignment.Center
    ) {
        YText(
            label, 11.5.sp,
            if (primary) Color.White else if (danger) Yas.DangerText else Yas.Text,
            FontWeight.Bold
        )
    }
}

private enum class NavGlyph { HOME, DEVICES, TOOLS, CONSOLE }

@Composable
private fun NavIcon(glyph: NavGlyph, color: Color) = Canvas(Modifier.size(20.dp)) {
    val u = size.width / 20f
    val stroke = Stroke(1.6f * u)
    fun seg(x1: Float, y1: Float, x2: Float, y2: Float) =
        drawLine(color, Offset(x1 * u, y1 * u), Offset(x2 * u, y2 * u), 1.6f * u)
    when (glyph) {
        NavGlyph.HOME -> {
            seg(2f, 9f, 10f, 2f); seg(10f, 2f, 18f, 9f)
            drawRect(color, Offset(5 * u, 9 * u), Size(10 * u, 8 * u), style = stroke)
        }
        NavGlyph.DEVICES -> drawRoundRect(color, Offset(5 * u, 2 * u), Size(10 * u, 16 * u), CornerRadius(2 * u), style = stroke)
        NavGlyph.TOOLS -> for (x in 0..1) for (y in 0..1)
            drawRect(color, Offset((3 + 8 * x) * u, (3 + 8 * y) * u), Size(6 * u, 6 * u), style = stroke)
        NavGlyph.CONSOLE -> { seg(3f, 5f, 8f, 10f); seg(8f, 10f, 3f, 15f); seg(10f, 15f, 17f, 15f) }
    }
}
