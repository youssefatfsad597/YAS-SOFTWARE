package com.edl.flasher.auth

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.*
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Email
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.edl.flasher.R
import com.edl.flasher.ui.YasVersion
import androidx.compose.foundation.text.KeyboardActions
import kotlinx.coroutines.launch
import kotlinx.coroutines.delay
import java.time.Duration
import java.util.Locale

/** Dark, techy palette shared across the gate screens -- values are kept in sync with the
 *  in-app Yas tokens (EdlMainScreen.kt) so login / splash / app are one brand. */
private object Yas {
    val Bg = Color(0xFF060A13)
    val BgGlowTop = Color(0xFF0D1830)
    val Surface = Color(0xFF0C1322)
    val SurfaceHi = Color(0xFF121B2E)
    val Border = Color(0xFF1D2942)
    val BorderStrong = Color(0xFF2C3E63)

    val Primary = Color(0xFF0891B2)
    val Sky = Color(0xFF0EA5E9)
    val SkyText = Color(0xFF22D3EE)
    val Danger = Color(0xFFDC2626)
    val DangerText = Color(0xFFF87171)
    val Warning = Color(0xFFD97706)
    val WarningText = Color(0xFFFBBF24)
    val Success = Color(0xFF10B981)

    val Text = Color(0xFFF1F5F9)
    val TextSoft = Color(0xFFCBD5E1)
    val Muted = Color(0xFF64748B)

    // Glass tokens -- same translucent surfaces the running app renders over GlassBackdrop.
    val GlassFillStrong = Color(0x1AFFFFFF)
    val GlassBorder = Color(0x1AFFFFFF)
    val BlobSky = Color(0xFF0EA5E9)
    val BlobViolet = Color(0xFF7C3AED)
}

@Composable
fun AuthGate(
    service: LicenseService,
    recoveryToken: String? = null,
    recoveryError: String? = null,
    onRecoveryDone: () -> Unit = {},
    onAuthorizationChanged: (Boolean) -> Unit,
    content: @Composable () -> Unit
) {
    val context = LocalContext.current
    var authorized by remember { mutableStateOf(false) }
    var enteredApp by remember { mutableStateOf(false) }
    var checking by remember { mutableStateOf(true) }
    var verifying by remember { mutableStateOf(false) }
    var registerMode by remember { mutableStateOf(false) }
    var forgotMode by remember { mutableStateOf(false) }
    var email by remember { mutableStateOf(service.email()) }
    var password by remember { mutableStateOf("") }
    var rememberMe by remember { mutableStateOf(service.rememberEnabled()) }
    var showPassword by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf("") }
    var isError by remember { mutableStateOf(false) }
    var license by remember { mutableStateOf<LicenseService.License?>(null) }
    var tamperBlocked by remember { mutableStateOf(false) }
    var banned by remember { mutableStateOf(service.isLocallyBanned()) }
    val scope = rememberCoroutineScope()
    val adminService = remember { AdminService(service) }
    var isAdmin by remember { mutableStateOf(false) }
    var showAdmin by remember { mutableStateOf(false) }
    var showChangePassword by remember { mutableStateOf(false) }
    var changingPassword by remember { mutableStateOf(false) }
    var cpMessage by remember { mutableStateOf("") }
    var cpError by remember { mutableStateOf(false) }

    fun verify() {
        // Re-entry guard: the auto-verify on launch, the "إعادة التحقق" retry button and the
        // stale-session fallback all funnel through here -- two concurrent verify runs used
        // to race on license/message/checking and leave the gate in a half-finished state.
        if (verifying) return
        // Refuse to run against a re-signed/repackaged build or a mismatched applicationId.
        val sigOk = TamperGuard.verifySigningCertificate(context)
        val appIdOk = TamperGuard.applicationIdMatches(context)
        if (!sigOk || !appIdOk) {
            // DIAGNOSTIC ONLY — does not change any pass/fail outcome, just tells you
            // WHICH of the two checks actually failed on this device. Pull it with
            // `adb logcat -s YasTamperGuard`. Remove this block once diagnosed.
            android.util.Log.w(
                "YasTamperGuard",
                "blocked: signatureOk=$sigOk applicationIdOk=$appIdOk " +
                    "installedPkg=${context.packageName} expectedPkg=${com.edl.flasher.BuildConfig.APPLICATION_ID}"
            )
            tamperBlocked = true
            checking = false
            // Best-effort, fire-and-forget: bans this device server-side right away if it
            // already has an account (report_tamper no-ops silently if not signed in yet).
            scope.launch { runCatching { service.reportTamper(if (!sigOk) "bad_signature" else "app_id_mismatch") } }
            return
        }
        // Root access and runtime hooking/injection tools (Frida/Xposed/etc.) are both
        // treated as tampering and hard-blocked, same as a bad signature. Debugger
        // detection is intentionally not checked here (product decision).
        val rootHit = TamperGuard.hasRootIndicators()
        val hookHit = TamperGuard.hasHookingFrameworkIndicators()
        val emuHit = TamperGuard.hasEmulatorIndicators()
        val nativeHit = TamperGuard.hasNativeTraceIndicators()
        if (rootHit || hookHit || emuHit || nativeHit) {
            // Same deal: diagnostic-only logging, no behavior change.
            android.util.Log.w(
                "YasTamperGuard",
                "blocked: root=$rootHit hooking=$hookHit emulator=$emuHit native=$nativeHit " +
                    "model=${android.os.Build.MODEL} fingerprint=${android.os.Build.FINGERPRINT}"
            )
            tamperBlocked = true
            checking = false
            val reason = TamperGuard.currentIndicators(context) ?: "root_or_hooking_or_emulator"
            scope.launch { runCatching { service.reportTamper(reason) } }
            return
        }
        verifying = true
        checking = true
        scope.launch {
            try {
                val result = if (!service.hasSession() && service.canAutoSignIn()) {
                    try {
                        service.signInWithRememberedSession()
                    } catch (_: Exception) {
                        // Remembered refresh token no longer valid (expired, revoked, or
                        // already rotated by a sign-in elsewhere) -- forget it and fall back
                        // to the normal e-mail/password form instead of retrying forever.
                        service.forgetRememberedSession()
                        rememberMe = false
                        LicenseService.License(false, "signed_out", null, "انتهت الجلسة المحفوظة — سجّل الدخول مرة أخرى.")
                    }
                } else {
                    service.authorize()
                }
                license = result
                if (result.status == "device_banned") banned = true
                authorized = result.active
                message = result.message
                isError = !result.active
            } finally {
                // The flag pair MUST clear even if the service layer throws unexpectedly,
                // otherwise the gate stays stuck on "جارٍ التحقق من الترخيص..." forever.
                verifying = false
                checking = false
            }
        }
    }

    // Ban check comes first: a banned phone never reaches the login screen or the app UI.
    LaunchedEffect(Unit) {
        if (service.checkBanned()) { banned = true; checking = false } else verify()
    }
    LaunchedEffect(authorized) {
        onAuthorizationChanged(authorized && enteredApp)
        if (!authorized) { enteredApp = false; showAdmin = false; isAdmin = false }
        if (authorized) isAdmin = adminService.isAdmin()
        while (authorized) {
            delay(60_000)
            var result = service.authorize()
            if (result.status == "offline") {
                // Common case: the app was backgrounded and the radio hadn't reconnected
                // yet when this periodic check fired. One quick retry covers that without
                // making every resume-from-background feel slow.
                delay(8_000)
                result = service.authorize()
            }
            if (result.status == "offline") {
                // Still unreachable: a real connectivity problem, but the server was never
                // actually asked either time -- that says nothing about whether the license
                // is still valid, so don't log the user out on it. Just try again next cycle.
                continue
            }
            license = result
            if (result.status == "device_banned") banned = true
            if (!result.active) {
                authorized = false
                enteredApp = false
                message = result.message.ifBlank { "لم يعد الترخيص صالحًا." }
                isError = true
            }
        }
    }
    // The running app itself has no exit/logout control — closing the app (see
    // MainActivity.onDestroy) is what ends the session and counts as a logout.
    LaunchedEffect(enteredApp) { onAuthorizationChanged(authorized && enteredApp) }

    if (banned) {
        GateScaffold {
            Text(
                "هذا الجهاز محظور ولا يمكنه استخدام YAS SOFTWARE. إذا كنت تعتقد أن هذا خطأ، تواصل مع الإدارة.",
                style = MaterialTheme.typography.titleMedium,
                color = Yas.DangerText,
                textAlign = TextAlign.Center
            )
        }
        return
    }

    if (tamperBlocked) {
        GateScaffold {
            Text(
                "تعذر التحقق: هذه النسخة من التطبيق معدّلة أو موقّعة بشكل غير صحيح. يرجى تثبيت النسخة الرسمية من YAS SOFTWARE.",
                style = MaterialTheme.typography.titleMedium,
                color = Yas.DangerText,
                textAlign = TextAlign.Center
            )
        }
        return
    }

    // Opened from the password-reset e-mail link: ask for the new password.
    if (recoveryToken != null || recoveryError != null) {
        ResetPasswordScreen(
            token = recoveryToken,
            initialError = recoveryError,
            onSubmit = { newPw -> service.completePasswordReset(recoveryToken.orEmpty(), newPw) },
            onDone = { msg ->
                // The old session (if any) belongs to the old password: force a fresh sign-in.
                service.clearSession()
                service.forgetRememberedSession()
                rememberMe = false
                authorized = false; enteredApp = false; license = null; forgotMode = false; registerMode = false
                message = msg; isError = false
                onRecoveryDone()
            },
            onCancel = onRecoveryDone
        )
        return
    }

    if (authorized && showAdmin) {
        AdminScreen(service = adminService, onBack = { showAdmin = false })
        return
    }

    if (authorized && enteredApp) {
        content()
        return
    }

    if (authorized && !enteredApp) {
        SubscriptionGateScreen(
            license = license,
            isAdmin = isAdmin,
            onEnter = { enteredApp = true },
            onOpenAdmin = { showAdmin = true },
            onChangePassword = { cpMessage = ""; cpError = false; showChangePassword = true },
            onSignOut = {
                service.clearSession()
                service.forgetRememberedSession()
                rememberMe = false
                authorized = false
                enteredApp = false
                license = null
                password = ""   // never keep the old password in the form after a sign-out
                message = "تم تسجيل الخروج."
                isError = false
            }
        )
        if (showChangePassword) {
            ChangePasswordDialog(
                loading = changingPassword,
                message = cpMessage,
                isError = cpError,
                onDismiss = { if (!changingPassword) { showChangePassword = false; cpMessage = ""; cpError = false } },
                onSubmit = { current, newPw ->
                    changingPassword = true; cpMessage = ""; cpError = false
                    scope.launch {
                        try {
                            cpMessage = service.changePassword(current, newPw)
                            cpError = false
                            showChangePassword = false
                        } catch (e: Exception) {
                            cpMessage = e.message ?: "حدث خطأ."
                            cpError = true
                        }
                        changingPassword = false
                    }
                }
            )
        }
        return
    }

    LoginScreen(
        checking = checking,
        registerMode = registerMode,
        forgotMode = forgotMode,
        email = email,
        password = password,
        rememberMe = rememberMe,
        showPassword = showPassword,
        message = message,
        isError = isError,
        license = license,
        hasSession = service.hasSession(),
        onEmailChange = { email = it; isError = false },
        onPasswordChange = { password = it; isError = false },
        onToggleShowPassword = { showPassword = !showPassword },
        onToggleRemember = { rememberMe = it },
        onToggleRegisterMode = { registerMode = !registerMode; forgotMode = false; message = ""; isError = false },
        onToggleForgotMode = { forgotMode = !forgotMode; message = ""; isError = false },
        onRetry = { verify() },
        onSignOutStaleSession = {
            service.clearSession()
            service.forgetRememberedSession()
            rememberMe = false
            license = null
            password = ""
            message = "تم تسجيل الخروج."
            isError = false
        },
        onSubmit = {
            checking = true; message = ""; isError = false
            scope.launch {
                try {
                    when {
                        forgotMode -> {
                            message = service.resetPassword(email)
                            forgotMode = false
                        }
                        registerMode -> {
                            message = service.signUp(email, password)
                        }
                        else -> {
                            val result = service.signIn(email, password, rememberMe)
                            license = result
                            if (result.status == "device_banned") banned = true
                            message = result.message.ifBlank { if (result.active) "تم التحقق من الترخيص." else "الحساب غير مفعّل أو انتهت مدة الترخيص." }
                            isError = !result.active
                            authorized = result.active
                            if (result.active) password = ""   // clear the secret as soon as it is no longer needed
                        }
                    }
                } catch (e: Exception) {
                    message = e.message ?: "حدث خطأ."
                    isError = true
                }
                checking = false
            }
        }
    )
}

/** Shared backdrop: the same deep-navy radial gradient + soft accent blobs the running app
 *  draws behind every screen (GlassBackdrop), so the gate and the app read as one product. */
@Composable
private fun GateScaffold(content: @Composable ColumnScope.() -> Unit) {
    MaterialTheme(colorScheme = darkColorScheme(background = Yas.Bg, surface = Yas.Surface, primary = Yas.Primary)) {
        Box(
            Modifier
                .fillMaxSize()
                .background(
                    Brush.radialGradient(
                        colors = listOf(Yas.BgGlowTop, Yas.Bg),
                        center = Offset.Zero,
                        radius = 1600f
                    )
                )
        ) {
            // Decorative accent blobs -- same language as the in-app glass backdrop.
            Box(
                Modifier.fillMaxSize().background(
                    Brush.radialGradient(
                        listOf(Yas.BlobSky.copy(alpha = 0.10f), Color.Transparent),
                        center = Offset(1500f, 200f), radius = 950f
                    )
                )
            )
            Box(
                Modifier.fillMaxSize().background(
                    Brush.radialGradient(
                        listOf(Yas.BlobViolet.copy(alpha = 0.08f), Color.Transparent),
                        center = Offset(150f, 2100f), radius = 1050f
                    )
                )
            )
            Box(
                Modifier
                    .fillMaxSize()
                    .padding(20.dp),
                contentAlignment = Alignment.Center
            ) {
                Column(
                    Modifier.fillMaxWidth().widthIn(max = 460.dp).verticalScroll(rememberScrollState()),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(16.dp),
                    content = content
                )
            }
        }
    }
}

@Composable
private fun BrandHeader(subtitle: String) {
    // v5.1: yas_logo.png already bakes in its own "YAS SOFTWARE" wordmark, so showing the
    // full badge here and then the same words again right below it read as a duplicated,
    // slightly off brand mark. yas_logo_icon_fg.png is the glyph-only crop (just "YAS" +
    // the wrench, transparent margins) -- paired with the headline text below it, this is
    // the same icon-then-name layout used by the rest of the app and its launcher icon.
    Box(contentAlignment = Alignment.Center) {
        Box(
            Modifier
                .size(136.dp)
                .background(Brush.radialGradient(listOf(Yas.SkyText.copy(alpha = 0.30f), Color.Transparent)))
        )
        Image(
            painter = painterResource(id = R.drawable.yas_logo_icon_fg),
            contentDescription = "YAS SOFTWARE",
            modifier = Modifier.size(112.dp)
        )
    }
    Spacer(Modifier.height(2.dp))
    Text(
        "YAS SOFTWARE",
        style = MaterialTheme.typography.headlineMedium,
        color = Yas.Text,
        fontWeight = FontWeight.ExtraBold
    )
    Text(
        subtitle,
        style = MaterialTheme.typography.bodySmall,
        color = Yas.Muted,
        textAlign = TextAlign.Center
    )
}

@Composable
private fun TechCard(content: @Composable ColumnScope.() -> Unit) {
    // Glass card: translucent fill + hairline border over the blob backdrop, matching the
    // in-app YASCard language (was an opaque elevated Surface that read as a different app).
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(20.dp),
        color = Yas.GlassFillStrong,
        border = BorderStroke(1.dp, Yas.GlassBorder),
        tonalElevation = 0.dp,
        shadowElevation = 0.dp
    ) {
        Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(13.dp), content = content)
    }
}

@Composable
private fun StatusChip(status: String) {
    val (label, color) = when (status.lowercase()) {
        "active" -> "مفعّل" to Yas.Success
        "pending" -> "بانتظار التفعيل" to Yas.WarningText
        "expired" -> "منتهي" to Yas.DangerText
        "suspended" -> "موقوف" to Yas.DangerText
        "signed_out" -> "غير مسجل" to Yas.Muted
        "offline" -> "تعذر الاتصال" to Yas.DangerText
        "device_cooldown" -> "بانتظار تبديل الجهاز" to Yas.WarningText
        "device_revoked" -> "تم إلغاء الجهاز" to Yas.DangerText
        "device_banned" -> "الجهاز محظور" to Yas.DangerText
        else -> status to Yas.Muted
    }
    Surface(shape = RoundedCornerShape(50), color = color.copy(alpha = 0.14f), border = BorderStroke(1.dp, color.copy(alpha = 0.4f))) {
        Row(Modifier.padding(horizontal = 12.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            Box(Modifier.size(7.dp).clip(CircleShape).background(color))
            Text("حالة الحساب: $label", style = MaterialTheme.typography.labelMedium, color = color, fontWeight = FontWeight.Bold)
        }
    }
}

private fun formatDate(raw: String): String = try {
    val parsed = java.time.OffsetDateTime.parse(raw).toLocalDateTime()
    parsed.format(java.time.format.DateTimeFormatter.ofPattern("yyyy/MM/dd HH:mm", Locale.getDefault()))
} catch (_: Exception) { raw }

/** Human-friendly "متبقٍ: يومان وساعة" style countdown shown on the subscription gate screen. */
private fun remainingLabel(raw: String): String = try {
    val expiry = java.time.OffsetDateTime.parse(raw)
    val now = java.time.OffsetDateTime.now()
    val seconds = Duration.between(now, expiry).seconds
    if (seconds <= 0) "منتهي الصلاحية" else {
        val days = seconds / 86400
        val hours = (seconds % 86400) / 3600
        val minutes = (seconds % 3600) / 60
        val parts = mutableListOf<String>()
        if (days > 0) parts += "${days} يوم"
        if (days < 3 && hours > 0) parts += "${hours} ساعة"
        if (days == 0L && hours == 0L) parts += "${minutes} دقيقة"
        parts.joinToString(" و")
    }
} catch (_: Exception) { "" }

/** Shown right after a successful sign-in: the subscription/license summary the user must
 *  see before the main program opens. There is no in-app exit button — leaving the program
 *  (back button / closing the app) is what ends the session. */
@Composable
private fun SubscriptionGateScreen(
    license: LicenseService.License?,
    isAdmin: Boolean,
    onEnter: () -> Unit,
    onOpenAdmin: () -> Unit,
    onChangePassword: () -> Unit,
    onSignOut: () -> Unit
) {
    GateScaffold {
        BrandHeader(subtitle = "تم التحقق من حسابك بنجاح")
        TechCard {
            Text("ملخص الاشتراك", style = MaterialTheme.typography.titleMedium, color = Yas.Text, fontWeight = FontWeight.Bold)
            license?.let { lic ->
                StatusChip(lic.status)
                if (lic.expiresAt != null) {
                    Surface(shape = RoundedCornerShape(16.dp), color = Yas.SurfaceHi, border = BorderStroke(1.dp, Yas.Border), modifier = Modifier.fillMaxWidth()) {
                        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Text("المدة المتبقية على الاشتراك", style = MaterialTheme.typography.labelMedium, color = Yas.Muted)
                            Text(
                                remainingLabel(lic.expiresAt).ifBlank { "—" },
                                style = MaterialTheme.typography.headlineSmall,
                                color = Yas.SkyText,
                                fontWeight = FontWeight.ExtraBold
                            )
                            Text("تاريخ الانتهاء: ${formatDate(lic.expiresAt)}", style = MaterialTheme.typography.bodySmall, color = Yas.TextSoft)
                        }
                    }
                }
            }
            Button(
                onClick = onEnter,
                modifier = Modifier.fillMaxWidth().height(50.dp),
                shape = RoundedCornerShape(14.dp),
                colors = ButtonDefaults.buttonColors(containerColor = Yas.Primary, contentColor = Color.White)
            ) {
                Text("الدخول إلى البرنامج", fontWeight = FontWeight.Bold, fontSize = 15.sp)
            }
            if (isAdmin) {
                OutlinedButton(
                    onClick = onOpenAdmin,
                    modifier = Modifier.fillMaxWidth().height(50.dp),
                    shape = RoundedCornerShape(14.dp),
                    border = BorderStroke(1.dp, Yas.SkyText.copy(alpha = 0.5f)),
                    colors = ButtonDefaults.outlinedButtonColors(contentColor = Yas.SkyText)
                ) {
                    Text("لوحة الإدارة", fontWeight = FontWeight.Bold, fontSize = 14.sp)
                }
            }
            TextButton(onClick = onChangePassword, modifier = Modifier.fillMaxWidth()) {
                Text("تغيير كلمة المرور", color = Yas.SkyText)
            }
            TextButton(onClick = onSignOut, modifier = Modifier.fillMaxWidth()) {
                Text("تسجيل الخروج من هذا الحساب", color = Yas.Muted)
            }
        }
    }
}

/** Self-service password change for a user who still remembers their current password.
 *  The current password is re-verified server-side before the update (see
 *  LicenseService.changePassword); this dialog only collects and validates input. */
@Composable
private fun ChangePasswordDialog(
    loading: Boolean,
    message: String,
    isError: Boolean,
    onDismiss: () -> Unit,
    onSubmit: (current: String, newPassword: String) -> Unit
) {
    var current by remember { mutableStateOf("") }
    var newPw by remember { mutableStateOf("") }
    var confirmPw by remember { mutableStateOf("") }
    var showCurrent by remember { mutableStateOf(false) }
    var showNew by remember { mutableStateOf(false) }

    val fieldColors = OutlinedTextFieldDefaults.colors(
        focusedBorderColor = Yas.SkyText,
        unfocusedBorderColor = Yas.Border,
        focusedLabelColor = Yas.SkyText,
        unfocusedLabelColor = Yas.Muted,
        cursorColor = Yas.SkyText,
        focusedTextColor = Yas.Text,
        unfocusedTextColor = Yas.Text,
        focusedContainerColor = Yas.SurfaceHi,
        unfocusedContainerColor = Yas.SurfaceHi
    )
    val mismatch = confirmPw.isNotBlank() && confirmPw != newPw

    AlertDialog(
        onDismissRequest = { if (!loading) onDismiss() },
        containerColor = Yas.Surface,
        title = { Text("تغيير كلمة المرور", color = Yas.Text, fontWeight = FontWeight.Bold) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                OutlinedTextField(
                    value = current,
                    onValueChange = { current = it },
                    label = { Text("كلمة المرور الحالية") },
                    singleLine = true,
                    visualTransformation = if (showCurrent) VisualTransformation.None else PasswordVisualTransformation(),
                    trailingIcon = {
                        IconButton(onClick = { showCurrent = !showCurrent }) {
                            Icon(if (showCurrent) YasIcons.VisibilityOff else YasIcons.Visibility, contentDescription = null, tint = Yas.Muted)
                        }
                    },
                    shape = RoundedCornerShape(14.dp),
                    colors = fieldColors,
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    value = newPw,
                    onValueChange = { newPw = it },
                    label = { Text("كلمة المرور الجديدة (8 أحرف على الأقل)") },
                    singleLine = true,
                    visualTransformation = if (showNew) VisualTransformation.None else PasswordVisualTransformation(),
                    trailingIcon = {
                        IconButton(onClick = { showNew = !showNew }) {
                            Icon(if (showNew) YasIcons.VisibilityOff else YasIcons.Visibility, contentDescription = null, tint = Yas.Muted)
                        }
                    },
                    shape = RoundedCornerShape(14.dp),
                    colors = fieldColors,
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    value = confirmPw,
                    onValueChange = { confirmPw = it },
                    label = { Text("تأكيد كلمة المرور الجديدة") },
                    singleLine = true,
                    isError = mismatch,
                    visualTransformation = if (showNew) VisualTransformation.None else PasswordVisualTransformation(),
                    shape = RoundedCornerShape(14.dp),
                    colors = fieldColors,
                    modifier = Modifier.fillMaxWidth()
                )
                if (mismatch) {
                    Text("كلمتا المرور غير متطابقتين.", color = Yas.DangerText, style = MaterialTheme.typography.bodySmall)
                }
                if (message.isNotBlank()) {
                    Text(message, color = if (isError) Yas.DangerText else Yas.Success, style = MaterialTheme.typography.bodySmall)
                }
                if (loading) {
                    LinearProgressIndicator(
                        Modifier.fillMaxWidth().clip(RoundedCornerShape(4.dp)),
                        color = Yas.SkyText,
                        trackColor = Yas.SurfaceHi
                    )
                }
            }
        },
        confirmButton = {
            Button(
                enabled = !loading && current.isNotBlank() && newPw.length >= 8 && newPw == confirmPw,
                onClick = { onSubmit(current, newPw) },
                colors = ButtonDefaults.buttonColors(containerColor = Yas.Primary, contentColor = Color.White)
            ) { Text("تغيير") }
        },
        dismissButton = {
            TextButton(onClick = { if (!loading) onDismiss() }) { Text("إلغاء", color = Yas.Muted) }
        }
    )
}

@Composable
private fun ResetPasswordScreen(
    token: String?,
    initialError: String?,
    onSubmit: suspend (String) -> String,
    onDone: (String) -> Unit,
    onCancel: () -> Unit
) {
    var newPw by remember { mutableStateOf("") }
    var confirmPw by remember { mutableStateOf("") }
    var show by remember { mutableStateOf(false) }
    var loading by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf(initialError.orEmpty()) }
    val scope = rememberCoroutineScope()
    val fieldColors = OutlinedTextFieldDefaults.colors(
        focusedBorderColor = Yas.SkyText, unfocusedBorderColor = Yas.Border,
        focusedLabelColor = Yas.SkyText, unfocusedLabelColor = Yas.Muted, cursorColor = Yas.SkyText,
        focusedTextColor = Yas.Text, unfocusedTextColor = Yas.Text,
        focusedContainerColor = Yas.SurfaceHi, unfocusedContainerColor = Yas.SurfaceHi
    )
    val mismatch = confirmPw.isNotBlank() && confirmPw != newPw
    GateScaffold {
        BrandHeader("تعيين كلمة مرور جديدة")
        if (token != null) {
            OutlinedTextField(
                value = newPw, onValueChange = { newPw = it; error = "" },
                label = { Text("كلمة المرور الجديدة (8 أحرف على الأقل)") }, singleLine = true,
                visualTransformation = if (show) VisualTransformation.None else PasswordVisualTransformation(),
                trailingIcon = {
                    IconButton(onClick = { show = !show }) {
                        Icon(if (show) YasIcons.VisibilityOff else YasIcons.Visibility, contentDescription = null, tint = Yas.Muted)
                    }
                },
                shape = RoundedCornerShape(14.dp), colors = fieldColors, modifier = Modifier.fillMaxWidth()
            )
            OutlinedTextField(
                value = confirmPw, onValueChange = { confirmPw = it; error = "" },
                label = { Text("تأكيد كلمة المرور الجديدة") }, singleLine = true, isError = mismatch,
                visualTransformation = if (show) VisualTransformation.None else PasswordVisualTransformation(),
                shape = RoundedCornerShape(14.dp), colors = fieldColors, modifier = Modifier.fillMaxWidth()
            )
            if (mismatch) Text("كلمتا المرور غير متطابقتين.", color = Yas.DangerText, style = MaterialTheme.typography.bodySmall)
        }
        if (error.isNotBlank()) Text(error, color = Yas.DangerText, style = MaterialTheme.typography.bodyMedium, textAlign = TextAlign.Center)
        if (loading) LinearProgressIndicator(Modifier.fillMaxWidth().clip(RoundedCornerShape(4.dp)), color = Yas.SkyText, trackColor = Yas.SurfaceHi)
        if (token != null) {
            Button(
                enabled = !loading && newPw.length >= 8 && newPw == confirmPw,
                onClick = {
                    loading = true; error = ""
                    scope.launch {
                        try { onDone(onSubmit(newPw)) } catch (e: Exception) { error = e.message ?: "حدث خطأ." }
                        loading = false
                    }
                },
                colors = ButtonDefaults.buttonColors(containerColor = Yas.Primary, contentColor = Color.White),
                modifier = Modifier.fillMaxWidth()
            ) { Text("حفظ كلمة المرور") }
        }
        TextButton(onClick = { if (!loading) onCancel() }) { Text("رجوع لتسجيل الدخول", color = Yas.SkyText) }
    }
}

/** 0 (empty) to 5 (strong): length, case mix, digits, symbols. Purely a visual nudge for
 *  the person creating an account -- the server is the real gate (it rejects anything
 *  under 8 characters and known-weak/breached passwords regardless of what this shows). */
private fun passwordStrengthScore(pw: String): Int {
    if (pw.isEmpty()) return 0
    var score = 0
    if (pw.length >= 8) score++
    if (pw.length >= 12) score++
    if (pw.any { it.isDigit() }) score++
    if (pw.any { it.isUpperCase() } && pw.any { it.isLowerCase() }) score++
    if (pw.any { !it.isLetterOrDigit() }) score++
    return score
}

@Composable
private fun PasswordStrengthMeter(password: String) {
    if (password.isEmpty()) return
    val score = passwordStrengthScore(password)
    val (label, color) = when {
        score <= 1 -> "ضعيفة" to Yas.DangerText
        score <= 3 -> "متوسطة" to Yas.WarningText
        else -> "قوية" to Yas.Success
    }
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            repeat(5) { i ->
                Box(
                    Modifier
                        .weight(1f)
                        .height(4.dp)
                        .clip(RoundedCornerShape(2.dp))
                        .background(if (i < score) color else Yas.Border)
                )
            }
        }
        Text("قوة كلمة المرور: $label", style = MaterialTheme.typography.bodySmall, color = Yas.Muted)
    }
}

@Composable
private fun LoginScreen(
    checking: Boolean,
    registerMode: Boolean,
    forgotMode: Boolean,
    email: String,
    password: String,
    rememberMe: Boolean,
    showPassword: Boolean,
    message: String,
    isError: Boolean,
    license: LicenseService.License?,
    hasSession: Boolean,
    onEmailChange: (String) -> Unit,
    onPasswordChange: (String) -> Unit,
    onToggleShowPassword: () -> Unit,
    onToggleRemember: (Boolean) -> Unit,
    onToggleRegisterMode: () -> Unit,
    onToggleForgotMode: () -> Unit,
    onRetry: () -> Unit,
    onSignOutStaleSession: () -> Unit,
    onSubmit: () -> Unit
) {
    GateScaffold {
        BrandHeader(subtitle = "منصّة احترافية لإدارة وفلاش الأجهزة")

        TechCard {
            Text(
                if (checking) "جارٍ التحقق من الترخيص..." else if (forgotMode) "استعادة كلمة المرور" else if (registerMode) "إنشاء حساب جديد" else "تسجيل الدخول",
                style = MaterialTheme.typography.titleLarge,
                color = Yas.Text,
                fontWeight = FontWeight.Bold
            )

            if (license != null && !forgotMode) {
                Surface(shape = RoundedCornerShape(16.dp), color = Yas.SurfaceHi, border = BorderStroke(1.dp, Yas.Border), modifier = Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        StatusChip(license.status)
                        license.expiresAt?.let {
                            Text("انتهاء التفعيل: ${formatDate(it)}", style = MaterialTheme.typography.bodySmall, color = Yas.TextSoft)
                            val remaining = remainingLabel(it)
                            if (remaining.isNotBlank()) Text("متبقٍ: $remaining", style = MaterialTheme.typography.bodySmall, color = Yas.SkyText)
                        }
                    }
                }
            }

            val fieldColors = OutlinedTextFieldDefaults.colors(
                focusedBorderColor = Yas.SkyText,
                unfocusedBorderColor = Yas.Border,
                focusedLabelColor = Yas.SkyText,
                unfocusedLabelColor = Yas.Muted,
                cursorColor = Yas.SkyText,
                focusedTextColor = Yas.Text,
                unfocusedTextColor = Yas.Text,
                focusedContainerColor = Yas.SurfaceHi,
                unfocusedContainerColor = Yas.SurfaceHi
            )

            val emailValid = android.util.Patterns.EMAIL_ADDRESS.matcher(email.trim()).matches()
            val canSubmit = !checking && emailValid && (forgotMode || password.length >= 8)

            OutlinedTextField(
                value = email,
                onValueChange = onEmailChange,
                label = { Text("البريد الإلكتروني") },
                singleLine = true,
                isError = (isError && email.isBlank()) || (email.isNotBlank() && !emailValid),
                leadingIcon = { Icon(Icons.Filled.Email, contentDescription = null, tint = Yas.Muted) },
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Email, imeAction = ImeAction.Next),
                shape = RoundedCornerShape(14.dp),
                colors = fieldColors,
                modifier = Modifier.fillMaxWidth()
            )

            if (!forgotMode) {
                OutlinedTextField(
                    value = password,
                    onValueChange = onPasswordChange,
                    label = { Text("كلمة المرور (8 أحرف على الأقل)") },
                    singleLine = true,
                    isError = isError && password.length < 8,
                    leadingIcon = { Icon(Icons.Filled.Lock, contentDescription = null, tint = Yas.Muted) },
                    visualTransformation = if (showPassword) VisualTransformation.None else PasswordVisualTransformation(),
                    trailingIcon = {
                        IconButton(onClick = onToggleShowPassword) {
                            Icon(
                                if (showPassword) YasIcons.VisibilityOff else YasIcons.Visibility,
                                contentDescription = if (showPassword) "إخفاء كلمة المرور" else "إظهار كلمة المرور",
                                tint = Yas.Muted
                            )
                        }
                    },
                    // Done on the keyboard submits the form instead of doing nothing.
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, imeAction = ImeAction.Done),
                    keyboardActions = KeyboardActions(onDone = { if (canSubmit) onSubmit() }),
                    shape = RoundedCornerShape(14.dp),
                    colors = fieldColors,
                    modifier = Modifier.fillMaxWidth()
                )
                if (registerMode) PasswordStrengthMeter(password)
            }

            if (!forgotMode && !registerMode) {
                Row(
                    Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp)),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Checkbox(
                        checked = rememberMe,
                        onCheckedChange = onToggleRemember,
                        colors = CheckboxDefaults.colors(checkedColor = Yas.Primary, uncheckedColor = Yas.Muted, checkmarkColor = Color.White)
                    )
                    Text("حفظ البريد الإلكتروني وكلمة المرور", style = MaterialTheme.typography.bodyMedium, color = Yas.TextSoft)
                }
            }

            AnimatedVisibility(visible = message.isNotBlank()) {
                Row(verticalAlignment = Alignment.Top, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Icon(
                        if (isError) YasIcons.ErrorOutline else Icons.Filled.CheckCircle,
                        contentDescription = null,
                        tint = if (isError) Yas.DangerText else Yas.Success,
                        modifier = Modifier.size(18.dp)
                    )
                    Text(message, color = if (isError) Yas.DangerText else Yas.Success, style = MaterialTheme.typography.bodySmall)
                }
            }

            if (checking) {
                LinearProgressIndicator(
                    Modifier.fillMaxWidth().clip(RoundedCornerShape(4.dp)),
                    color = Yas.SkyText,
                    trackColor = Yas.SurfaceHi
                )
            }

            // v5.1: the same vertical cyan gradient the rest of the app uses for its one
            // "primary" accent (YASButton / GridButton in EdlMainScreen.kt / YasShell.kt),
            // instead of a flat Material button color -- so the login screen's main action
            // reads as the same tool, not a generic default-styled screen bolted onto it.
            val submitShape = RoundedCornerShape(14.dp)
            Box(
                Modifier
                    .fillMaxWidth()
                    .height(50.dp)
                    .clip(submitShape)
                    .background(
                        if (canSubmit) Brush.verticalGradient(listOf(Yas.Sky, Yas.Primary))
                        else Brush.verticalGradient(listOf(Yas.SurfaceHi, Yas.SurfaceHi))
                    )
                    .clickable(enabled = canSubmit, onClick = onSubmit),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    if (checking) "جارٍ المعالجة..." else if (forgotMode) "إرسال رابط الاستعادة" else if (registerMode) "إنشاء حساب" else "تسجيل الدخول",
                    color = if (canSubmit) Color.White else Yas.Muted,
                    fontWeight = FontWeight.Bold,
                    fontSize = 15.sp
                )
            }

            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                TextButton(onClick = onToggleRegisterMode) {
                    Text(if (registerMode) "لديك حساب؟ سجّل الدخول" else "إنشاء حساب جديد", color = Yas.SkyText)
                }
                if (!registerMode) {
                    TextButton(onClick = onToggleForgotMode) {
                        Text(if (forgotMode) "رجوع لتسجيل الدخول" else "نسيت كلمة المرور؟", color = Yas.SkyText)
                    }
                }
            }

            if (hasSession) {
                TextButton(onClick = onSignOutStaleSession, modifier = Modifier.fillMaxWidth()) {
                    Text("تسجيل الخروج", color = Yas.Muted)
                }
            }
            if (license?.status == "offline") {
                OutlinedButton(
                    onClick = onRetry,
                    modifier = Modifier.fillMaxWidth(),
                    border = BorderStroke(1.dp, Yas.BorderStrong),
                    colors = ButtonDefaults.outlinedButtonColors(contentColor = Yas.SkyText)
                ) { Text("إعادة التحقق") }
            }
        }

        Text(
            "يجب تأكيد البريد الإلكتروني وتفعيل الترخيص من الإدارة قبل استخدام الأدوات.",
            style = MaterialTheme.typography.bodySmall,
            color = Yas.Muted,
            textAlign = TextAlign.Center
        )

        // Brand footer -- the exact running build, same string the app header shows.
        Text(
            "YAS SOFTWARE \u00b7 v${YasVersion.short}",
            style = MaterialTheme.typography.labelSmall,
            color = Yas.Muted,
            textAlign = TextAlign.Center,
            modifier = Modifier.padding(top = 2.dp, bottom = 6.dp)
        )
    }
}
