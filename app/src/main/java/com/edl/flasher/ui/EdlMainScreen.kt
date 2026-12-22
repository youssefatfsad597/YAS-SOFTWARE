@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)

package com.edl.flasher.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.OpenableColumns
import android.widget.Toast
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.ui.draw.blur
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.draw.scale
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.coerceIn
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.edl.flasher.R
import com.edl.flasher.protocol.OdinTarFlasher
import com.edl.flasher.protocol.PartitionEntry
import com.edl.flasher.protocol.StorageType
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

// =====================================================================================
//  YAS SOFTWARE - design tokens (v4.1 redesign: Deep Navy & Cyan -- premium dark theme)
//  Names are kept identical to v4.0; only the values changed, so every screen in the
//  app picks up the new look with zero structural risk.
// =====================================================================================
internal object Yas {
    val Bg = Color(0xFF060A13)
    val Surface = Color(0xFF0C1322)
    val SurfaceHi = Color(0xFF121B2E)
    val Border = Color(0xFF1D2942)
    val BorderStrong = Color(0xFF2C3E63)
    val Terminal = Color(0xFF040810)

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
    val Idle = Color(0xFF94A3B8)

    // v4.4 "glass" redesign tokens -- translucent surfaces that sit on top of the
    // blurred radial backdrop (GlassBackdrop) instead of a flat navy fill, plus the
    // soft out-of-focus accent blobs used behind every screen.
    val GlassFill = Color(0x0DFFFFFF)       // rgba(255,255,255,.05)
    val GlassFillStrong = Color(0x1AFFFFFF) // rgba(255,255,255,.10)
    val GlassBorder = Color(0x1AFFFFFF)     // rgba(255,255,255,.10)
    val GlassBorderSoft = Color(0x0FFFFFFF) // rgba(255,255,255,.06)
    val BlobCyan = Color(0xFF22D3EE)
    val BlobSky = Color(0xFF0EA5E9)
    val BlobViolet = Color(0xFF7C3AED)
    val BlobGreen = Color(0xFF10B981)
}

internal val S6 = RoundedCornerShape(8.dp)
internal val S8 = RoundedCornerShape(12.dp)
internal val S16 = RoundedCornerShape(16.dp)
internal val S20 = RoundedCornerShape(20.dp)
internal val Pill = RoundedCornerShape(999.dp)

// =====================================================================================
//  v5.2 LIVING glass backdrop -- deep navy radial gradient + four softly blurred accent
//  blobs that slowly drift, breathe and shift hue (independent periods so the motion
//  never looks mechanically synced), instead of sitting frozen in one spot like the old
//  v4.4 backdrop. Still purely decorative and still drawn once behind the whole app --
//  every existing screen and dialog keeps working unchanged on top of it. Only the blob
//  position/alpha/color are animated; the blur radius and base gradient stops stay fixed
//  since animating blur is expensive on Android and buys nothing visually here.
// =====================================================================================

@Composable
private fun GlassBackdrop(modifier: Modifier = Modifier, content: @Composable BoxScope.() -> Unit) {
    val infinite = rememberInfiniteTransition(label = "yas-bg-live")

    @Composable
    fun floatAnim(from: Float, to: Float, periodMs: Int, label: String) = infinite.animateFloat(
        initialValue = from,
        targetValue = to,
        animationSpec = infiniteRepeatable(tween(periodMs, easing = LinearEasing), RepeatMode.Reverse),
        label = label
    )

    val cyanX by floatAnim(-70f, -10f, 9000, "cyanX")
    val cyanY by floatAnim(-90f, -40f, 11000, "cyanY")
    val cyanHue by floatAnim(0f, 1f, 7000, "cyanHue")

    val violetX by floatAnim(-90f, -30f, 13000, "violetX")
    val violetY by floatAnim(260f, 200f, 10000, "violetY")
    val violetHue by floatAnim(0f, 1f, 8500, "violetHue")

    val greenX by floatAnim(60f, 110f, 12000, "greenX")
    val greenY by floatAnim(-60f, -10f, 9500, "greenY")
    val greenHue by floatAnim(0f, 1f, 7800, "greenHue")

    // Fourth accent blob (warm amber <-> pink), purely for a richer, more colorful mix --
    // kept small and faint so it adds warmth without competing with the cyan brand color.
    val amberAlpha by floatAnim(0.08f, 0.20f, 6500, "amberAlpha")
    val amberScale by floatAnim(0.9f, 1.15f, 8200, "amberScale")
    val amberHue by floatAnim(0f, 1f, 9800, "amberHue")

    val baseShift by floatAnim(0f, 1f, 16000, "baseShift")

    Box(
        modifier = modifier
            .fillMaxSize()
            .background(
                Brush.radialGradient(
                    colors = listOf(
                        lerp(Color(0xFF121B36), Color(0xFF17213F), baseShift),
                        Color(0xFF070A14),
                        Color(0xFF03050A)
                    )
                )
            )
    ) {
        Box(
            Modifier
                .size(260.dp)
                .offset(x = cyanX.dp, y = cyanY.dp)
                .align(Alignment.TopEnd)
                .blur(80.dp)
                .background(lerp(Yas.BlobCyan, Yas.BlobSky, cyanHue).copy(alpha = 0.30f), CircleShape)
        )
        Box(
            Modifier
                .size(230.dp)
                .offset(x = violetX.dp, y = violetY.dp)
                .align(Alignment.TopStart)
                .blur(80.dp)
                .background(lerp(Yas.BlobViolet, Color(0xFFEC4899), violetHue).copy(alpha = 0.22f), CircleShape)
        )
        Box(
            Modifier
                .size(220.dp)
                .offset(x = greenX.dp, y = greenY.dp)
                .align(Alignment.BottomEnd)
                .blur(90.dp)
                .background(lerp(Yas.BlobGreen, Color(0xFF22D3EE), greenHue).copy(alpha = 0.14f), CircleShape)
        )
        Box(
            Modifier
                .size(190.dp)
                .scale(amberScale)
                .align(Alignment.BottomStart)
                .offset(x = (-50).dp, y = 40.dp)
                .blur(85.dp)
                .background(lerp(Color(0xFFF59E0B), Color(0xFFF43F5E), amberHue).copy(alpha = amberAlpha), CircleShape)
        )
        content()
    }
}

// =====================================================================================
//  Reusable building blocks
// =====================================================================================

@Composable
private fun YText(
    text: String,
    modifier: Modifier = Modifier,
    size: TextUnit = 12.sp,
    color: Color = Yas.Text,
    weight: FontWeight = FontWeight.Normal,
    mono: Boolean = false,
    maxLines: Int = Int.MAX_VALUE,
    overflow: TextOverflow = TextOverflow.Clip,
    align: TextAlign? = null,
    spacing: TextUnit = TextUnit.Unspecified
) {
    Text(
        text = text,
        modifier = modifier,
        color = color,
        fontSize = size,
        fontWeight = weight,
        fontFamily = if (mono) FontFamily.Monospace else FontFamily.Default,
        maxLines = maxLines,
        overflow = overflow,
        textAlign = align,
        letterSpacing = spacing
    )
}

@Composable
private fun YDivider(modifier: Modifier = Modifier) {
    Box(modifier.fillMaxWidth().height(1.dp).background(Yas.Border))
}

/** Standard surface card with an optional header (tag + title + subtitle + trailing slot). */
@Composable
private fun YASCard(
    modifier: Modifier = Modifier,
    title: String? = null,
    subtitle: String? = null,
    tag: String? = null,
    elevated: Boolean = false,
    trailing: (@Composable () -> Unit)? = null,
    content: @Composable ColumnScope.() -> Unit
) {
    // v4.4 glass card: a translucent white fill over the blurred backdrop (not a
    // solid navy panel) with a soft border, matching the redesign concept's cards.
    // "elevated" cards additionally pick up a faint accent glow, same as the
    // connected-device card highlight in the concept.
    Column(
        modifier = modifier
            .fillMaxWidth()
            .background(if (elevated) Yas.GlassFillStrong else Yas.GlassFill, S16)
            .border(1.dp, if (elevated) Yas.Primary.copy(alpha = 0.45f) else Yas.GlassBorder, S16)
            .padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        if (title != null || trailing != null) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                if (tag != null) TagChip(tag)
                Column(modifier = Modifier.weight(1f)) {
                    if (title != null) YText(title, size = 13.sp, weight = FontWeight.SemiBold)
                    if (subtitle != null) YText(subtitle, size = 11.sp, color = Yas.Muted)
                }
                trailing?.invoke()
            }
        }
        content()
    }
}

@Composable
private fun TagChip(
    text: String,
    color: Color = Yas.SkyText,
    // v4.4: callers in tight headers (GuideSheet / ConnectionOverlay) pass
    // weight(1f, fill = false) so the chip ellipsizes instead of pushing the
    // close button past the edge on narrow screens.
    modifier: Modifier = Modifier
) {
    YText(
        text = text,
        size = 9.sp,
        mono = true,
        weight = FontWeight.Bold,
        color = color,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
        spacing = 0.8.sp,
        modifier = modifier
            .background(color.copy(alpha = 0.12f), S6)
            .border(1.dp, color.copy(alpha = 0.30f), S6)
            .padding(horizontal = 6.dp, vertical = 3.dp)
    )
}

@Composable
private fun PulseDot(color: Color, pulsing: Boolean) {
    val alpha = if (pulsing) {
        val transition = rememberInfiniteTransition(label = "pulse")
        transition.animateFloat(
            initialValue = 0.30f,
            targetValue = 1f,
            animationSpec = infiniteRepeatable(tween(900, easing = LinearEasing), RepeatMode.Reverse),
            label = "pulseAlpha"
        ).value
    } else {
        1f
    }
    Box(
        Modifier
            .size(8.dp)
            .background(color.copy(alpha = alpha), CircleShape)
    )
}

@Composable
private fun StatusBadge(
    text: String,
    color: Color,
    modifier: Modifier = Modifier,
    pulsing: Boolean = false
) {
    // v4.4: fully-rounded glass pill (was a small rounded-rect chip), matching the
    // "Connected" status pill in the redesign concept.
    Row(
        modifier = modifier
            .background(color.copy(alpha = 0.14f), Pill)
            .border(1.dp, color.copy(alpha = 0.40f), Pill)
            .padding(horizontal = 10.dp, vertical = 5.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        PulseDot(color, pulsing)
        YText(text, size = 11.sp, color = color, weight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

private enum class BtnStyle { Primary, Secondary, Danger, DangerSoft, Warning, Success, Ghost }

@Composable
private fun YASButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    style: BtnStyle = BtnStyle.Secondary,
    enabled: Boolean = true,
    compact: Boolean = false,
    large: Boolean = false
) {
    val (bg, fg, bd) = when (style) {
        BtnStyle.Primary -> Triple(Yas.Primary, Color.White, Yas.Primary)
        BtnStyle.Secondary -> Triple(Color.Transparent, Yas.Text, Yas.BorderStrong)
        BtnStyle.Danger -> Triple(Yas.Danger, Color.White, Yas.Danger)
        BtnStyle.DangerSoft -> Triple(Yas.Danger.copy(alpha = 0.12f), Yas.DangerText, Yas.Danger.copy(alpha = 0.45f))
        BtnStyle.Warning -> Triple(Yas.Warning, Color(0xFF1A1100), Yas.Warning)
        BtnStyle.Success -> Triple(Yas.Success, Color(0xFF03241A), Yas.Success)
        BtnStyle.Ghost -> Triple(Color.Transparent, Yas.SkyText, Color.Transparent)
    }
    val a = if (enabled) 1f else 0.38f
    // Primary buttons get a subtle vertical cyan gradient -- the single premium accent of the
    // theme; every other style stays flat. Disabled buttons always fall back to the flat,
    // dimmed fill so the enabled/disabled distinction stays obvious.
    val buttonBackground = if (style == BtnStyle.Primary && enabled) {
        Brush.verticalGradient(listOf(Yas.Sky, Yas.Primary))
    } else {
        SolidColor(bg.copy(alpha = bg.alpha * a))
    }
    Row(
        modifier = modifier
            .height(if (large) 44.dp else if (compact) 28.dp else 36.dp)
            .clip(S6)
            .background(buttonBackground)
            .border(1.dp, bd.copy(alpha = bd.alpha * a), S6)
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick)
            .padding(horizontal = if (compact) 10.dp else 14.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.Center
    ) {
        YText(
            text = text,
            size = if (large) 13.sp else if (compact) 11.sp else 12.sp,
            color = fg.copy(alpha = a),
            weight = FontWeight.SemiBold,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}

@Composable
private fun YASCheck(checked: Boolean, onChange: (Boolean) -> Unit, enabled: Boolean = true) {
    val shape = RoundedCornerShape(4.dp)
    Box(
        modifier = Modifier
            .size(18.dp)
            .alpha(if (enabled) 1f else 0.4f)
            .clip(shape)
            .background(if (checked) Yas.Primary else Color.Transparent)
            .border(1.dp, if (checked) Yas.Primary else Yas.BorderStrong, shape)
            .clickable(enabled = enabled, role = Role.Checkbox) { onChange(!checked) },
        contentAlignment = Alignment.Center
    ) {
        if (checked) YText("\u2713", size = 12.sp, color = Color.White, weight = FontWeight.Bold)
    }
}

@Composable
private fun FilterPill(text: String, selected: Boolean, onClick: () -> Unit) {
    YText(
        text = text,
        size = 11.sp,
        mono = true,
        weight = FontWeight.SemiBold,
        color = if (selected) Color.White else Yas.Idle,
        maxLines = 1,
        modifier = Modifier
            .clip(S6)
            .background(if (selected) Yas.Primary else Yas.SurfaceHi)
            .border(1.dp, if (selected) Yas.Primary else Yas.Border, S6)
            .clickable(onClick = onClick)
            .padding(horizontal = 10.dp, vertical = 5.dp)
    )
}

@Composable
private fun <T> Segmented(
    options: List<T>,
    selected: T,
    label: (T) -> String,
    enabled: Boolean = true,
    onSelect: (T) -> Unit
) {
    val inner = RoundedCornerShape(4.dp)
    // v4.4: horizontalScroll so long option labels (e.g. "eMMC · 512B" at a large font
    // scale) scroll instead of clipping the last segment — one change fixes every call site.
    Row(
        modifier = Modifier
            .height(32.dp)
            .alpha(if (enabled) 1f else 0.5f)
            .background(Yas.Bg, S6)
            .border(1.dp, Yas.Border, S6)
            .horizontalScroll(rememberScrollState())
            .padding(2.dp),
        horizontalArrangement = Arrangement.spacedBy(2.dp)
    ) {
        options.forEach { opt ->
            val sel = opt == selected
            Box(
                modifier = Modifier
                    .fillMaxHeight()
                    .clip(inner)
                    .background(if (sel) Yas.Primary else Color.Transparent)
                    .clickable(enabled = enabled) { onSelect(opt) }
                    .padding(horizontal = 12.dp),
                contentAlignment = Alignment.Center
            ) {
                YText(
                    label(opt),
                    size = 11.sp,
                    weight = FontWeight.SemiBold,
                    color = if (sel) Color.White else Yas.Muted,
                    maxLines = 1
                )
            }
        }
    }
}

/** Compact single-line input (search box / shell prompt) that matches the industrial look. */
@Composable
private fun YASTextField(
    value: String,
    onValueChange: (String) -> Unit,
    placeholder: String,
    modifier: Modifier = Modifier,
    mono: Boolean = false,
    leading: String? = null,
    enabled: Boolean = true,
    imeAction: ImeAction = ImeAction.Done,
    onSubmit: (() -> Unit)? = null
) {
    BasicTextField(
        value = value,
        onValueChange = onValueChange,
        enabled = enabled,
        singleLine = true,
        textStyle = TextStyle(
            color = Yas.Text,
            fontSize = 12.sp,
            fontFamily = if (mono) FontFamily.Monospace else FontFamily.Default
        ),
        cursorBrush = SolidColor(Yas.SkyText),
        keyboardOptions = KeyboardOptions(imeAction = imeAction),
        keyboardActions = KeyboardActions(
            onDone = { onSubmit?.invoke() },
            onSend = { onSubmit?.invoke() },
            onGo = { onSubmit?.invoke() }
        ),
        modifier = modifier.height(34.dp),
        decorationBox = { inner ->
            Row(
                modifier = Modifier
                    .fillMaxSize()
                    .clip(S6)
                    .background(Yas.Bg)
                    .border(1.dp, Yas.Border, S6)
                    .padding(horizontal = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                if (leading != null) YText(leading, size = 12.sp, mono = true, color = Yas.SkyText, weight = FontWeight.Bold)
                Box(modifier = Modifier.weight(1f), contentAlignment = Alignment.CenterStart) {
                    if (value.isEmpty()) {
                        YText(placeholder, size = 12.sp, color = Yas.Muted, maxLines = 1, overflow = TextOverflow.Ellipsis, mono = mono)
                    }
                    inner()
                }
            }
        }
    )
}

private fun Modifier.dashedBorder(color: Color, radius: Dp = 8.dp, strokeWidth: Dp = 1.dp): Modifier =
    this.drawBehind {
        drawRoundRect(
            color = color,
            style = Stroke(
                width = strokeWidth.toPx(),
                pathEffect = PathEffect.dashPathEffect(floatArrayOf(14f, 9f), 0f)
            ),
            cornerRadius = CornerRadius(radius.toPx())
        )
    }

@Composable
private fun FolderGlyph(color: Color, modifier: Modifier = Modifier.size(22.dp)) {
    Canvas(modifier) {
        val w = size.width
        val h = size.height
        drawRoundRect(
            color = color.copy(alpha = 0.75f),
            topLeft = Offset(0f, h * 0.10f),
            size = Size(w * 0.44f, h * 0.26f),
            cornerRadius = CornerRadius(2.dp.toPx())
        )
        drawRoundRect(
            color = color,
            topLeft = Offset(0f, h * 0.24f),
            size = Size(w, h * 0.66f),
            cornerRadius = CornerRadius(3.dp.toPx())
        )
    }
}

/**
 * Tap-to-browse "drop target" card for a file / folder. Shows a dashed outline while empty and a
 * solid card with the selected name (and an optional clear button) once something is chosen.
 */
@Composable
private fun FileSelectorField(
    label: String,
    value: String,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    badge: String? = null,
    badgeColor: Color = Yas.Idle,
    onClear: (() -> Unit)? = null
) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .alpha(if (enabled) 1f else 0.5f)
            .clip(S8)
            .background(if (selected) Yas.SurfaceHi else Yas.Bg)
            .then(
                if (selected) Modifier.border(1.dp, Yas.BorderStrong, S8)
                else Modifier.dashedBorder(Yas.BorderStrong)
            )
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        FolderGlyph(if (selected) Yas.SkyText else Yas.Muted)
        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                // v4.4: the label shrinks/ellipsizes FIRST so the REQUIRED / OPTIONAL chip
                // never gets clipped at large font scales on narrow screens.
                YText(
                    label,
                    size = 10.sp,
                    color = Yas.Muted,
                    weight = FontWeight.SemiBold,
                    spacing = 0.6.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false)
                )
                if (badge != null) TagChip(badge, badgeColor)
            }
            YText(
                text = value,
                size = 12.sp,
                mono = selected,
                color = if (selected) Yas.Text else Yas.TextSoft,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis
            )
        }
        if (selected && onClear != null) {
            YASButton("\u2715", onClear, style = BtnStyle.Ghost, compact = true, enabled = enabled)
        } else {
            YText("BROWSE", size = 10.sp, color = Yas.SkyText, weight = FontWeight.Bold, spacing = 0.8.sp)
        }
    }
}

@Composable
private fun SectionLabel(text: String) {
    YText(text, size = 10.sp, color = Yas.Muted, weight = FontWeight.Bold, spacing = 1.sp)
}

@Composable
internal fun YASConfirmDialog(
    title: String,
    message: String,
    confirmText: String,
    danger: Boolean = false,
    // v4.1: optional plain-Arabic risk line answering "what happens to my device / data?".
    // Existing call sites compile unchanged (optional); dangerous operations pass it.
    risk: String? = null,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = Yas.Surface,
        shape = S8,
        title = { YText(title, size = 15.sp, weight = FontWeight.Bold) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                YText(message, size = 12.sp, color = Yas.TextSoft)
                if (risk != null) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(S6)
                            .background(Yas.Warning.copy(alpha = 0.12f))
                            .border(1.dp, Yas.Warning.copy(alpha = 0.45f), S6)
                            .padding(horizontal = 10.dp, vertical = 8.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        YText("!", size = 13.sp, color = Yas.WarningText, weight = FontWeight.Bold)
                        YText(risk, color = Yas.WarningText, modifier = Modifier.weight(1f), size = 11.sp)
                    }
                }
            }
        },
        confirmButton = {
            YASButton(confirmText, onConfirm, style = if (danger) BtnStyle.Danger else BtnStyle.Primary)
        },
        dismissButton = {
            YASButton("Cancel", onDismiss, style = BtnStyle.Secondary)
        }
    )
}

// =====================================================================================
//  Helpers
// =====================================================================================

private fun copyToClipboard(context: Context, label: String, text: String) {
    if (text.isBlank()) return
    val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
    cm.setPrimaryClip(ClipData.newPlainText(label, text))
    Toast.makeText(context, "Copied: $label", Toast.LENGTH_SHORT).show()
}

private fun formatSize(bytes: Long): String {
    val kb = bytes / 1024.0
    val mb = kb / 1024.0
    val gb = mb / 1024.0
    return when {
        gb >= 1.0 -> String.format(Locale.US, "%.2f GB", gb)
        mb >= 1.0 -> String.format(Locale.US, "%.2f MB", mb)
        else -> String.format(Locale.US, "%.0f KB", kb)
    }
}

/** Size of a SAF document, resolved off the main thread. Null while loading / unknown. */
@Composable
private fun rememberUriSize(uri: Uri?): String? {
    val context = LocalContext.current
    val size by produceState<Long?>(initialValue = null, key1 = uri) {
        value = if (uri == null) {
            null
        } else {
            withContext(Dispatchers.IO) {
                runCatching {
                    context.contentResolver.query(uri, arrayOf(OpenableColumns.SIZE), null, null, null)?.use { c ->
                        if (c.moveToFirst() && !c.isNull(0)) c.getLong(0) else null
                    }
                }.getOrNull()
            }
        }
    }
    return size?.let { formatSize(it) }
}

private data class ConnMode(val label: String, val color: Color, val live: Boolean)

private fun connMode(s: EdlUiState): ConnMode = when {
    s.t509BromConnected -> ConnMode("Unisoc BROM", Yas.Success, true)
    s.usbConnected -> ConnMode("9008 EDL", Yas.Success, true)
    s.odinConnected -> ConnMode("Samsung Odin", Color(0xFF60A5FA), true)
    s.x135gConnected -> ConnMode("MTK Preloader", Color(0xFF34D399), true)
    // MTP-only, ADB-only and MTP+ADB are three distinct states and must never collapse into
    // one label: that's what made the old badge show "MTP + ADB" even when only MTP (no ADB
    // daemon) was actually connected.
    s.adbConnected && s.usbAny -> ConnMode(
        if (s.usbKind.contains("MTP")) "MTP + ADB" else "ADB", Yas.SkyText, true
    )
    s.adbConnected -> ConnMode("ADB", Color(0xFFA78BFA), true)
    s.usbAny -> ConnMode(s.usbKind.ifBlank { "USB" }, Color(0xFFFBBF24), true)
    else -> ConnMode("Disconnected", Yas.Idle, false)
}

private sealed interface InfoItem {
    data class Section(val title: String) : InfoItem
    data class Field(val key: String, val value: String) : InfoItem
    data class Note(val text: String) : InfoItem
}

/** Turns the free-form "Key: value" / "[Group]" / "--- Group ---" info text into typed rows. */
private fun parseInfoBlocks(text: String): List<InfoItem> = text.lines().mapNotNull { raw ->
    val l = raw.trim()
    when {
        l.isEmpty() -> null
        l.startsWith("[") && l.endsWith("]") -> InfoItem.Section(l.substring(1, l.length - 1))
        l.startsWith("---") -> InfoItem.Section(l.trim('-', ' '))
        else -> {
            val i = l.indexOf(':')
            if (i in 1..32) InfoItem.Field(l.substring(0, i).trim(), l.substring(i + 1).trim())
            else InfoItem.Note(l)
        }
    }
}

private fun parseInfoFields(text: String): List<Pair<String, String>> =
    parseInfoBlocks(text)
        .filterIsInstance<InfoItem.Field>()
        .filter { isRealInfoValue(it.value) }
        .map { it.key to it.value }

private val INFO_JUNK_VALUES = setOf("-", "--", "\u2014", "na", "n/a", "null", "(null)", "unknown", "unavailable", "undefined")

/** False for a value the device did not really return ("", "-", "NA", "null", "Unknown",
 *  "Unavailable ..."): such a row is never drawn. */
private fun isRealInfoValue(v: String): Boolean {
    val t = v.trim().lowercase()
    return t.isNotEmpty() && t !in INFO_JUNK_VALUES && !t.startsWith("unavailable")
}

/** One titled group of info rows (title == null for rows that come before any section header). */
private data class InfoGroup(val title: String?, val items: List<InfoItem>) {
    val fieldCount: Int get() = items.count { it is InfoItem.Field }
}

/** Parses the info text, drops every row whose value was not really read, and drops every
 *  section that is left without rows -- so a field that could not be read leaves no empty row
 *  and no empty heading behind, and the remaining rows stay neatly grouped. */
private fun groupInfo(text: String): List<InfoGroup> {
    val groups = ArrayList<InfoGroup>()
    var title: String? = null
    var current = ArrayList<InfoItem>()
    fun flush() {
        if (current.isNotEmpty()) groups.add(InfoGroup(title, current))
        current = ArrayList()
    }
    for (item in parseInfoBlocks(text)) {
        when (item) {
            is InfoItem.Section -> { flush(); title = item.title }
            is InfoItem.Field -> if (isRealInfoValue(item.value)) current.add(item)
            is InfoItem.Note -> current.add(item)
        }
    }
    flush()
    return groups
}

private fun logColor(line: String): Color = when {
    // Clear, important-first color hierarchy: a technician scanning the console should be
    // able to tell "bad" from "good" from "just progress" at a glance, in either language.
    line.contains("✗") || line.contains("ERROR", ignoreCase = true) ||
        line.contains("FAILED", ignoreCase = true) || line.contains("فشل") -> Yas.DangerText
    line.contains("SKIPPED", ignoreCase = true) || line.contains("WARN", ignoreCase = true) ||
        line.contains("not installed", ignoreCase = true) ||
        line.contains("تخطي") || line.contains("تم تخطي") -> Yas.WarningText
    line.contains("✓") || line.endsWith("— done") ||
        line.contains("Successfully", ignoreCase = true) || line.contains("FINISHED") ||
        line.contains("completed successfully", ignoreCase = true) ||
        line.contains("تم تعطيله") || line.contains("مكتمل") -> Yas.Success
    line.contains("STEP") || line.contains("GPT") -> Yas.SkyText
    else -> Color(0xFFB6C2D4)
}

// =====================================================================================
//  Root screen
// =====================================================================================

@Composable
fun EdlMainScreen(
    state: EdlUiState,
    onConnectUsb: () -> Unit,
    // v4.3 console Stop button: force-stops whatever task is running (see EdlViewModel).
    onStopTask: () -> Unit = {},
    onProbeChipInfo: () -> Unit,
    onPickLoader: () -> Unit,
    onPickFrpFile: () -> Unit,
    onPickSecEfsFile: () -> Unit,
    onPickPersistentFile: () -> Unit,
    onPickX216BFolder: () -> Unit,
    onRunX216BWipeAndWrite: () -> Unit,
    // X135G (MTK BROM / Preloader) tab callbacks.
    onX135gConnect: () -> Unit,
    onX135gPickDa: () -> Unit,
    onX135gPickAuth: () -> Unit,
    onX135gPickPreloader: () -> Unit,
    onX135gPickScatter: () -> Unit,
    onX135gToggleSlaBypass: (Boolean) -> Unit,
    onX135gSelectPartition: (String) -> Unit,
    onX135gReadPartition: (String) -> Unit,
    onX135gWritePartition: (String) -> Unit,
    onX135gErasePartition: (String) -> Unit,
    onX135gEraseFrp: () -> Unit,
    onX135gFormatWipe: () -> Unit,
    onX135gReboot: () -> Unit,
    // EMI preloader mode + DA gate + verified raw writer (BCB / MISC / PARA / RO) callbacks.
    onX135gResolveDaDialog: (Boolean) -> Unit,
    onX135gSetEmiMode: (String) -> Unit,
    onX135gSaveEmiPreloader: () -> Unit,
    onX135gShowCacheFolder: () -> Unit,
    onX135gResolveEmiDialog: () -> Unit,
    onX135gReadBcb: () -> Unit,
    onX135gWriteBcb: (String, String) -> Unit,
    onX135gBackupToCache: (String) -> Unit,
    onX135gEraseRaw: (String) -> Unit,
    onX135gPickRawImage: (String) -> Unit,
    onX135gTogglePartitionSelection: (String) -> Unit,
    onX135gSelectAllPartitions: (List<String>) -> Unit,
    onX135gClearPartitionSelection: () -> Unit,
    onX135gEraseSelectedPartitions: () -> Unit,
    onX135gBackupSelectedPartitions: () -> Unit,
    onToggleEmbeddedFirmware: (Boolean) -> Unit,
    onForceBrom: () -> Unit,
    onFixHandshake: () -> Unit,
    onExitBrom: () -> Unit,
    onT509FormatFrp: () -> Unit,
    onStorageSelected: (StorageType) -> Unit,
    onRunSaharaAndFirehose: () -> Unit,
    onReadGpt: () -> Unit,
    onDiagnoseWrite: () -> Unit,
    onLunFilterSelected: (Int) -> Unit,
    onTogglePartSelection: (String) -> Unit,
    onSelectAllParts: (List<String>) -> Unit,
    onClearPartSelection: () -> Unit,
    onEraseSelectedParts: () -> Unit,
    onBackupPartition: (PartitionEntry) -> Unit,
    onFlashPartition: (PartitionEntry) -> Unit,
    onErasePartition: (PartitionEntry) -> Unit,
    onResetFrp: () -> Unit,
    onFactoryReset: () -> Unit,
    onPickRawProgram: () -> Unit,
    onPickPatchXml: () -> Unit,
    onPickFirmwareDir: () -> Unit,
    onFlashFirmwareXml: () -> Unit,
    onResetDevice: (String) -> Unit,
    onClearLogs: () -> Unit,
    onConnectOdinDevice: () -> Unit,
    onPickBlTar: () -> Unit,
    onPickApTar: () -> Unit,
    onPickCpTar: () -> Unit,
    onPickCscTar: () -> Unit,
    onPickUserdataTar: () -> Unit,
    onReadOdinDeviceInfo: () -> Unit,
    onRunOdinFlash: () -> Unit,
    onToggleOdinSlot: (String) -> Unit,
    onToggleOdinEntry: (String, String) -> Unit,
    onFormatT505N: () -> Unit,
    onRunT505NFormatFrp: () -> Unit,
    onRunT505NEraseFrp: () -> Unit,
    onToggleOdinAutoReboot: (Boolean) -> Unit,
    onExitDownloadMode: () -> Unit,
    onReadMtpInfo: () -> Unit,
    onMtpRebootAt: () -> Unit,
    onMtpDownloadAt: () -> Unit,
    onReadAdbInfo: () -> Unit,
    onAdbReboot: (String, String) -> Unit,
    onAdbShell: (String) -> Unit,
    onAdbScript: ((String, String, String?) -> Unit)? = null,
    // v4.3: same as onAdbScript but the ViewModel keeps retrying the ADB handshake for up
    // to 60 seconds AND holds the Allow-USB-debugging window open (used by every Remove Knox
    // path). The third parameter is the expected ro.product.model (logged as a warning on
    // mismatch) -- null when the script has no single expected model.
    onAdbScriptWait: ((String, String, String?) -> Unit)? = null,
    // MTP storage read + AT format ("restore original space"). Optional so older call sites compile.
    onMtpFormatAt: (() -> Unit)? = null,
    // One-button flows: no text field to fill in first. The task reads the device in the
    // background on its own, then asks for the new value mid-task via onSubmitPrompt / onCancelPrompt.
    onChangeSerial: (() -> Unit)? = null,
    onChangeCsc: (() -> Unit)? = null,
    onSubmitPrompt: ((String) -> Unit)? = null,
    onCancelPrompt: (() -> Unit)? = null,
    onShowInfoPopup: ((String) -> Unit)? = null,
    // Optional "clear selection" hooks. The buttons only appear once a caller supplies them, so
    // existing call sites keep compiling and behaving exactly as before.
    onClearLoader: (() -> Unit)? = null,
    onSetGptLoaderChoice: (GptLoaderChoice) -> Unit = {},
    onClearRawProgram: (() -> Unit)? = null,
    onClearPatchXml: (() -> Unit)? = null,
    onClearFirmwareDir: (() -> Unit)? = null,
    onClearBlTar: (() -> Unit)? = null,
    onClearApTar: (() -> Unit)? = null,
    onClearCpTar: (() -> Unit)? = null,
    onClearCscTar: (() -> Unit)? = null,
    onClearUserdataTar: (() -> Unit)? = null,
    // v4.6 Odin additions: map all five slots from one firmware folder + clear everything.
    onPickAutoFirmwareFolder: () -> Unit = {},
    onClearAllOdinSlots: () -> Unit = {}
) {
    var selectedTab by remember { mutableIntStateOf(0) }
    // v4.9.5: one-shot request to jump YasShell's bottom nav (0 Home..3 Console) from here;
    // see onConnected below and YasShell's navRequest/onNavRequestHandled parameters.
    var shellNavRequest by remember { mutableStateOf<Int?>(null) }
    var confirmEraseTarget by remember { mutableStateOf<PartitionEntry?>(null) }
    var confirmBatchErase by remember { mutableStateOf(false) }
    // v4.1 additions: per-tab connection guide sheet + connect overlay with a 30s countdown.
    var showGuide by remember { mutableStateOf(false) }
    var connectOverlay by remember { mutableStateOf<GuideTarget?>(null) }
    // v4.2: Remove-Knox on T505N / T509 opens the YAS-Provisioning QR sheet first; pressing
    // "Enable ADB" there closes the sheet and runs the script with a 30s device-connect wait.
    var knoxQrTarget by remember { mutableStateOf<KnoxQrTarget?>(null) }
    // X135G (MTK BROM / Preloader) sits right after X216B -- both are the first-stop
    // "device family" tabs; every other tab keeps its previous relative order (indices shifted by one).
    val tabTitles = listOf("X216B", "X135G", "T505N", "T509", "Read GPT", "XML Flasher", "Samsung Odin", "MTP / ADB", "الشرح")

    confirmEraseTarget?.let { target ->
        YASConfirmDialog(
            title = "Confirm partition erase",
            message = "Erase '${target.name}' on LUN ${target.lun} (${formatSize(target.sizeInBytes)})? This cannot be undone.",
            confirmText = "Erase now",
            danger = true,
            risk = "Erasing the partition is permanent -- back it up with Read first if it matters.",
            onConfirm = {
                onErasePartition(target)
                confirmEraseTarget = null
            },
            onDismiss = { confirmEraseTarget = null }
        )
    }

    if (confirmBatchErase) {
        YASConfirmDialog(
            title = "Erase selected partitions",
            message = "Erase ${state.selectedPartKeys.size} selected partition(s)? This cannot be undone.",
            confirmText = "Erase all selected",
            danger = true,
            risk = "Every selected partition is erased permanently -- double-check the selection before confirming.",
            onConfirm = {
                onEraseSelectedParts()
                confirmBatchErase = false
            },
            onDismiss = { confirmBatchErase = false }
        )
    }

    // Remove-Knox scripts run quietly (loading bar only, commands never shown). EVERY path --
    // the plain confirm dialogs AND the QR sheet's "Enable ADB" -- uses the WAITING runner:
    // it retries the ADB connection for up to 60 s and holds the authorization window open
    // while the operator taps "Allow USB debugging" on the tablet. That is the exact gap the
    // old code had: a single 10 s handshake attempt, so the prompt either never appeared or
    // the tool quit before it was answered, and Remove Knox only worked after a Read Info.
    // [model] = the expected ro.product.model; a mismatch is logged as a warning, not an abort.
    val knoxRunner: (String, String?) -> Unit = { cmd, model ->
        when {
            onAdbScriptWait != null -> onAdbScriptWait("Remove Knox (ADB)", cmd, model)
            onAdbScript != null -> onAdbScript("Remove Knox (ADB)", cmd, model)
            else -> onAdbShell(cmd)
        }
    }
    val knoxQrRunner: (String, String?) -> Unit = knoxRunner

    val tabContent: @Composable () -> Unit = {
        when (selectedTab) {
            0 -> ServiceTab(
                state = state,
                onRunX216BWipeAndWrite = onRunX216BWipeAndWrite,
                onAdbShell = { cmd -> knoxRunner(cmd, null) },
                onKnoxQr = { knoxQrTarget = KnoxQrTarget.X216B }
            )
            1 -> X135GTab(
                state = state,
                onConnect = onX135gConnect,
                onConnectWithGuide = if (state.x135gConnected) null else ({ connectOverlay = GuideTarget.X135G }),
                onPickDa = onX135gPickDa,
                onPickAuth = onX135gPickAuth,
                onPickPreloader = onX135gPickPreloader,
                onPickScatter = onX135gPickScatter,
                onToggleSlaBypass = onX135gToggleSlaBypass,
                onSelectPartition = onX135gSelectPartition,
                onReadPartition = onX135gReadPartition,
                onWritePartition = onX135gWritePartition,
                onErasePartition = onX135gErasePartition,
                onEraseFrp = onX135gEraseFrp,
                onFormatWipe = onX135gFormatWipe,
                onReboot = onX135gReboot,
                onResolveDaDialog = onX135gResolveDaDialog,
                onSetEmiMode = onX135gSetEmiMode,
                onSaveEmiPreloader = onX135gSaveEmiPreloader,
                onShowCacheFolder = onX135gShowCacheFolder,
                onResolveEmiDialog = onX135gResolveEmiDialog,
                onReadBcb = onX135gReadBcb,
                onWriteBcb = onX135gWriteBcb,
                onBackupToCache = onX135gBackupToCache,
                onEraseRaw = onX135gEraseRaw,
                onPickRawImage = onX135gPickRawImage,
                onTogglePartitionSelection = onX135gTogglePartitionSelection,
                onSelectAllPartitions = onX135gSelectAllPartitions,
                onClearPartitionSelection = onX135gClearPartitionSelection,
                onEraseSelectedPartitions = onX135gEraseSelectedPartitions,
                onBackupSelectedPartitions = onX135gBackupSelectedPartitions
            )
            2 -> T505NTab(
                state = state,
                onMtpDownloadAt = onMtpDownloadAt,
                onFormatT505N = onFormatT505N,
                onRunT505NFormatFrp = onRunT505NFormatFrp,
                onRunT505NEraseFrp = onRunT505NEraseFrp,
                onMtpFormatAt = onMtpFormatAt,
                onAdbShell = { cmd -> knoxRunner(cmd, "SM-T505N") },
                onKnoxQr = { knoxQrTarget = KnoxQrTarget.T505N }
            )
            3 -> T509Tab(
                state = state,
                onForceBrom = onForceBrom,
                onFixHandshake = onFixHandshake,
                onExitBrom = onExitBrom,
                onFormatFrp = onT509FormatFrp,
                onAdbShell = { cmd -> knoxRunner(cmd, "SM-T509") },
                onKnoxQr = { knoxQrTarget = KnoxQrTarget.T509 }
            )
            4 -> ReadGptTab(
                state = state,
                onProbeChipInfo = onProbeChipInfo,
                onPickLoader = onPickLoader,
                onClearLoader = onClearLoader,
                onSetLoaderChoice = onSetGptLoaderChoice,
                onStorageSelected = onStorageSelected,
                onRunSaharaAndFirehose = onRunSaharaAndFirehose,
                onReadGpt = onReadGpt,
                onDiagnoseWrite = onDiagnoseWrite,
                onLunFilterSelected = onLunFilterSelected,
                onTogglePartSelection = onTogglePartSelection,
                onSelectAllParts = onSelectAllParts,
                onClearPartSelection = onClearPartSelection,
                onRequestBatchErase = { confirmBatchErase = true },
                onBackupPartition = onBackupPartition,
                onFlashPartition = onFlashPartition,
                onRequestErasePartition = { confirmEraseTarget = it },
                // 9008 power / service controls, moved out of the top bar: they only make
                // sense next to the partition tools that share the same Firehose session.
                onResetDevice = onResetDevice,
                onResetFrp = onResetFrp,
                onFactoryReset = onFactoryReset
            )
            5 -> XmlFlasherTab(
                state = state,
                onPickRawProgram = onPickRawProgram,
                onPickPatchXml = onPickPatchXml,
                onPickFirmwareDir = onPickFirmwareDir,
                onClearRawProgram = onClearRawProgram,
                onClearPatchXml = onClearPatchXml,
                onClearFirmwareDir = onClearFirmwareDir,
                onFlashFirmwareXml = onFlashFirmwareXml
            )
            6 -> OdinTab(
                state = state,
                onConnectOdinDevice = onConnectOdinDevice,
                onConnectWithGuide = if (state.odinConnected) null else ({ connectOverlay = GuideTarget.ODIN }),
                onPickBlTar = onPickBlTar,
                onPickApTar = onPickApTar,
                onPickCpTar = onPickCpTar,
                onPickCscTar = onPickCscTar,
                onPickUserdataTar = onPickUserdataTar,
                onClearBlTar = onClearBlTar,
                onClearApTar = onClearApTar,
                onClearCpTar = onClearCpTar,
                onClearCscTar = onClearCscTar,
                onClearUserdataTar = onClearUserdataTar,
                onReadOdinDeviceInfo = onReadOdinDeviceInfo,
                onRunOdinFlash = onRunOdinFlash,
                onToggleOdinSlot = onToggleOdinSlot,
                onToggleOdinEntry = onToggleOdinEntry,
                onToggleOdinAutoReboot = onToggleOdinAutoReboot,
                onExitDownloadMode = onExitDownloadMode,
                onMtpDownloadAt = onMtpDownloadAt,
                onPickAutoFirmwareFolder = onPickAutoFirmwareFolder,
                onClearAllOdinSlots = onClearAllOdinSlots
            )
            7 -> AdbMtpTab(
                state = state,
                onReadMtpInfo = onReadMtpInfo,
                onMtpRebootAt = onMtpRebootAt,
                onMtpDownloadAt = onMtpDownloadAt,
                onReadAdbInfo = onReadAdbInfo,
                onAdbReboot = onAdbReboot,
                onAdbShell = onAdbShell,
                onChangeSerial = onChangeSerial,
                onChangeCsc = onChangeCsc,
                onSubmitPrompt = onSubmitPrompt,
                onCancelPrompt = onCancelPrompt,
                onShowInfoPopup = onShowInfoPopup,
                onMtpFormatAt = onMtpFormatAt,
                onRemoveKnoxDns = { knoxRunner(X216B_ADB_COMMAND, null) },
                onKnoxQrT505n = { knoxQrTarget = KnoxQrTarget.T505N },
                onKnoxQrX216b = { knoxQrTarget = KnoxQrTarget.X216B }
            )
            else -> ExplainTab()
        }
    }

    // Technical UI: hex / LBA / tables must never be mirrored, whatever the device language is.
    CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
        // v4.4: deep radial gradient + blurred accent blobs behind the whole app
        // (see GlassBackdrop) instead of a flat navy fill -- every tab, dialog and
        // panel below is unchanged, they just sit on glass instead of solid color.
        GlassBackdrop(modifier = Modifier.fillMaxSize()) {
        Box(modifier = Modifier.fillMaxSize()) {
            YasShell(
                state = state,
                selectedTab = selectedTab,
                onSelectTab = { selectedTab = it },
                onConnectUsb = onConnectUsb,
                onReadAdbInfo = onReadAdbInfo,
                onAdbReboot = onAdbReboot,
                onFactoryReset = onFactoryReset,
                onClearLogs = onClearLogs,
                onStopTask = onStopTask,
                onShowGuide = { tab -> selectedTab = tab; showGuide = true },
                navRequest = shellNavRequest,
                onNavRequestHandled = { shellNavRequest = null },
                topBar = { TopBar(state, onConnectUsb) { showGuide = true } },
                inspector = { DeviceInspector(state, it) },
                console = { ConsolePanel(state, onClearLogs, onStopTask, it) },
                page = tabContent
            )
        }
        }
    }

    // Global, tab-independent: a running task (Change Serial / Change CSC, ...) is suspended
    // waiting for a value only the user can supply. Shown over whichever tab is active.
    state.pendingPrompt?.let { prompt ->
        MidTaskPromptDialog(prompt, onSubmit = { onSubmitPrompt?.invoke(it) }, onCancel = { onCancelPrompt?.invoke() })
    }

    // v4.1: per-tab connection guide sheet.
    if (showGuide) {
        GuideSheet(tabIndex = selectedTab, onDismiss = { showGuide = false })
    }
    // v4.2: Remove-Knox QR provisioning sheet (T505N / T509). "Enable ADB" clears the state
    // (closing the sheet immediately) and runs the script with the 30-second connect wait.
    knoxQrTarget?.let { target ->
        ProvisioningSheet(
            deviceTitle = "${target.device} — إزالة Knox",
            qrRes = target.qrRes,
            onDismiss = { knoxQrTarget = null },
            onEnableAdb = {
                val script = target.script
                val model = target.model
                knoxQrTarget = null
                knoxQrRunner(script, model)
            }
        )
    }
    // v4.1: connect overlay (countdown + live protocol tail). Pure UI -- it only observes
    // EdlUiState and re-invokes the same connect callbacks; USB/protocol logic untouched.
    connectOverlay?.let { target ->
        val startConnect: () -> Unit = when (target) {
            GuideTarget.X135G -> onX135gConnect
            GuideTarget.ODIN -> onConnectOdinDevice
        }
        ConnectionOverlay(
            target = target,
            state = state,
            onStartConnect = startConnect,
            onClose = { connectOverlay = null },
            onConnected = {
                connectOverlay = null
                // Successful connect -> straight into the live session: jump YasShell to its
                // Console section (nav index 3) so the protocol log is the first thing on screen.
                shellNavRequest = 3
            }
        )
    }
}

/** Dialog for [EdlUiState.pendingPrompt]: a running background task (Change Serial / Change
 *  CSC) has already read the device on its own and is now paused waiting for the one value
 *  only the user can supply. Per-id input shaping/validation keeps this generic enough to
 *  reuse for future mid-task prompts without new UI. */
@Composable
private fun MidTaskPromptDialog(
    prompt: PromptRequest,
    onSubmit: (String) -> Unit,
    onCancel: () -> Unit
) {
    var text by remember(prompt.id) { mutableStateOf("") }
    fun shape(v: String): String = when (prompt.id) {
        "serial" -> v.uppercase().filter { it.isLetter() || it.isDigit() }.take(11)
        "csc" -> v.uppercase().filter { it.isLetter() }.take(3)
        else -> v
    }
    val valid = when (prompt.id) {
        "serial" -> Regex("^[A-Z0-9]{11}$").matches(text)
        "csc" -> Regex("^[A-Z]{3}$").matches(text)
        else -> text.isNotBlank()
    }
    AlertDialog(
        onDismissRequest = onCancel,
        containerColor = Yas.Surface,
        shape = S8,
        title = { YText(prompt.title, size = 15.sp, weight = FontWeight.Bold) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                YText(prompt.message, size = 12.sp, color = Yas.TextSoft)
                YASTextField(
                    value = text,
                    onValueChange = { text = shape(it) },
                    placeholder = prompt.placeholder,
                    modifier = Modifier.fillMaxWidth(),
                    mono = true
                )
            }
        },
        confirmButton = {
            YASButton("Write", { onSubmit(text) }, style = BtnStyle.Danger, enabled = valid)
        },
        dismissButton = {
            YASButton("Cancel", onCancel, style = BtnStyle.Secondary)
        }
    )
}

// =====================================================================================
//  Top bar + tab bar
// =====================================================================================

@Composable
private fun TopBar(
    state: EdlUiState,
    onConnectUsb: () -> Unit,
    onOpenGuide: () -> Unit
) {
    val mode = connMode(state)

    val brand: @Composable () -> Unit = {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Image(
                painter = painterResource(id = R.drawable.yas_logo_icon_fg),
                contentDescription = "YAS SOFTWARE logo",
                // v5.1: the glyph-only crop (no baked-in "YAS SOFTWARE" wordmark, transparent
                // margins) instead of the full square badge -- next to the actual "YAS
                // SOFTWARE" text it used to show a second, illegible copy of the same words.
                modifier = Modifier.size(42.dp)
            )
            Column {
                Row(horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                    YText("YAS", size = 15.sp, color = Yas.SkyText, weight = FontWeight.ExtraBold)
                    YText("SOFTWARE", size = 15.sp, weight = FontWeight.ExtraBold)
                }
                // Version comes from YasVersion (BuildConfig.VERSION_NAME) so the bar can
                // never print a stale hardcoded number again.
                YText("v${YasVersion.short}  \u00B7  EDL / Odin / ADB", size = 10.sp, color = Yas.Muted, maxLines = 1)
            }
        }
    }

    // Minimal top bar: brand + live mode badge + USB summary + Re-scan + Guide. The 9008
    // power / service controls (Reboot, Power Off, Erase FRP, Factory Reset) moved to the
    // "Device Power & Service" card in the GPT Partitions tab -- they are 9008-only tools
    // and they used to clutter every header and invite taps with no device attached.
    val toolbar: @Composable () -> Unit = {
        YASButton("Re-scan USB", onConnectUsb, style = BtnStyle.Secondary, compact = true, enabled = !state.isBusy)
        YASButton("الدليل", onOpenGuide, style = BtnStyle.Ghost, compact = true)
    }

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .background(Yas.GlassFill)
            .padding(horizontal = 14.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        brand()
        StatusBadge(mode.label, mode.color, pulsing = mode.live)
        YText(
            text = state.usbSummary,
            size = 11.sp,
            color = Yas.Muted,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f)
        )
        // Scroll (not on the outer Row -- it holds the weight(1f) summary text):
        // at large font scales the fixed buttons could exceed the width and the last
        // button (Guide) used to be clipped off the right edge.
        Row(
            modifier = Modifier.horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            toolbar()
        }
    }
}

@Composable
private fun TabBar(titles: List<String>, selected: Int, onSelect: (Int) -> Unit) {
    // v4.1 pill-style tabs: the active tab is a filled chip, inactive ones stay quiet.
    // v4.4: pill-shaped tabs on a glass strip instead of a solid navy bar, same as
    // the segmented control in the redesign concept.
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .background(Yas.GlassFill)
            .horizontalScroll(rememberScrollState())
            .padding(horizontal = 6.dp, vertical = 6.dp),
        horizontalArrangement = Arrangement.spacedBy(4.dp)
    ) {
        titles.forEachIndexed { index, title ->
            val sel = index == selected
            Row(
                modifier = Modifier
                    .clip(Pill)
                    .background(if (sel) Yas.GlassFillStrong else Color.Transparent)
                    .border(1.dp, if (sel) Yas.Primary.copy(alpha = 0.65f) else Color.Transparent, Pill)
                    .clickable(role = Role.Tab) { onSelect(index) }
                    .padding(horizontal = 12.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                YText("${index + 1}", size = 10.sp, mono = true, weight = FontWeight.Bold, color = if (sel) Yas.SkyText else Yas.Muted)
                YText(
                    title,
                    size = 12.sp,
                    weight = if (sel) FontWeight.SemiBold else FontWeight.Medium,
                    color = if (sel) Yas.Text else Yas.Muted,
                    maxLines = 1
                )
            }
        }
    }
}

// =====================================================================================
//  Right-hand panels: device inspector + console
// =====================================================================================

@Composable
private fun CopyBadge(onClick: () -> Unit) {
    YText(
        text = "COPY",
        size = 9.sp,
        mono = true,
        weight = FontWeight.Bold,
        color = Yas.SkyText,
        spacing = 0.6.sp,
        modifier = Modifier
            .clip(S6)
            .border(1.dp, Yas.Border, S6)
            .clickable(role = Role.Button, onClick = onClick)
            .padding(horizontal = 6.dp, vertical = 3.dp)
    )
}

@Composable
private fun InspectorRow(label: String, value: String, copy: Boolean = true, mono: Boolean = true) {
    val context = LocalContext.current
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.Top
    ) {
        YText(
            label,
            size = 10.sp,
            color = Yas.Muted,
            weight = FontWeight.Medium,
            modifier = Modifier.width(74.dp).padding(top = 2.dp)
        )
        YText(value, size = 11.sp, mono = mono, modifier = Modifier.weight(1f))
        if (copy) CopyBadge { copyToClipboard(context, label, value) }
    }
}

@Composable
private fun DeviceInspector(state: EdlUiState, modifier: Modifier = Modifier) {
    val mode = connMode(state)
    val fields = remember(state.mtpInfoText, state.adbInfoText) {
        parseInfoFields(state.mtpInfoText) + parseInfoFields(state.adbInfoText)
    }
    fun find(vararg keys: String): String? =
        fields.firstOrNull { f -> keys.any { k -> f.first.equals(k, ignoreCase = true) } }
            ?.second
            ?.takeIf { isRealInfoValue(it) }

    // Read info PERSISTS until a new read replaces it: unplugging the cable or switching
    // USB modes no longer hides it. The "Last read" row and the SAVED badge tell the user
    // whether the numbers on screen come from the device that is connected right now or
    // from an earlier read (e.g. the device was unplugged / rebooted into another mode).
    val info = state.deviceInfo
    val readInfoDone = state.mtpInfoText.isNotBlank() || state.adbInfoText.isNotBlank()
    // Storage rows removed: the device info read no longer touches MTP storage at all.
    val maker = if (readInfoDone) find("Manufacturer") else null
    val model = if (readInfoDone) find("Model", "Base model") else null
    val deviceTitle = listOfNotNull(
        maker?.takeIf { model == null || !model.contains(it, ignoreCase = true) },
        model
    ).joinToString(" ")
    val imeis = if (!readInfoDone) emptyList() else state.infoImei.lines().map { it.trim() }.filter { it.isNotEmpty() }
    val firmware = listOf(
        "AP / PDA" to find("AP / PDA", "PDA"),
        "CSC ver" to find("CSC version"),
        "CP" to find("CP"),
        "Bootloader" to find("Bootloader"),
        "Baseband" to find("Baseband"),
        "CSC" to find("Sales code (CSC)", "CSC"),
        "Android" to find("Android"),
        "Patch" to find("Security Patch"),
        "Build ID" to find("Build ID")
    ).mapNotNull { (k, v) -> if (v == null || !readInfoDone) null else k to v }
    val serial = if (readInfoDone) state.infoSerial else ""
    val hasData = deviceTitle.isNotBlank() || serial.isNotBlank() ||
        imeis.isNotEmpty() || info != null || firmware.isNotEmpty() ||
        state.usbConnected || state.odinConnected || state.x135gConnected
    val hasSavedData = readInfoDone || info != null || state.odinDeviceInfoText.isNotBlank()

    Column(
        modifier = modifier
            .background(Yas.Surface, S8)
            .border(1.dp, Yas.Border, S8)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            YText("DEVICE IDENTITY", size = 11.sp, color = Yas.Muted, weight = FontWeight.Bold, spacing = 1.sp)
            Spacer(Modifier.weight(1f))
            // Saved badge: there IS read info on screen, but no device is currently connected
            // in the mode it came from -- the panel is showing the last successful read.
            // v4.4: the badge takes weight(fill=false) so at a large font scale it ellipsizes
            // FIRST and the connection-mode badge (the only live indicator) stays fully visible.
            if (!mode.live && hasSavedData) {
                StatusBadge(
                    text = if (state.infoSavedAt.isNotBlank()) "SAVED \u00B7 ${state.infoSavedAt}" else "SAVED",
                    color = Yas.SkyText,
                    modifier = Modifier.weight(1f, fill = false),
                    pulsing = false
                )
            }
            StatusBadge(mode.label, mode.color, pulsing = mode.live)
        }
        YDivider()
        Column(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            if (state.infoSavedAt.isNotBlank() && hasSavedData) {
                InspectorRow("Last read", state.infoSavedAt, copy = false, mono = true)
            }
            if (state.x135gConnected) {
                InspectorRow("MTK port", state.x135gInfoText.ifBlank { "MTK Preloader" }, copy = false, mono = false)
                if (state.x135gPartitions.isNotEmpty()) {
                    InspectorRow("MTK partitions", "${state.x135gPartitions.size} partitions (from the XML DA)", copy = false, mono = false)
                }
            }
            if (state.t509BromConnected) {
                InspectorRow("BROM port", state.deviceDescription, copy = false, mono = false)
            } else if (state.usbConnected) {
                InspectorRow("EDL port", state.deviceDescription, copy = false, mono = false)
            }
            if (state.odinConnected) InspectorRow("Odin", state.odinDeviceDescription, copy = false, mono = false)
            if (deviceTitle.isNotBlank()) InspectorRow("Device", deviceTitle, copy = false, mono = false)
            if (serial.isNotBlank()) InspectorRow("Serial (SN)", serial)
            imeis.forEachIndexed { i, imei ->
                InspectorRow(if (imeis.size > 1) "IMEI ${i + 1}" else "IMEI", imei)
            }

            if (info != null) {
                YDivider(Modifier.padding(vertical = 2.dp))
                SectionLabel("QUALCOMM HWID")
                InspectorRow("HWID", info.msmIdHex)
                InspectorRow("SoC", info.socName, copy = false, mono = false)
                InspectorRow("OEM", info.oemName, copy = false, mono = false)
                InspectorRow("Sahara SN", info.serialHex)
                InspectorRow("PK_HASH", info.pkHashHex)
                if (info.fullHwIdHex.isNotBlank()) InspectorRow("Full HWID", info.fullHwIdHex)
            }

            if (firmware.isNotEmpty()) {
                YDivider(Modifier.padding(vertical = 2.dp))
                SectionLabel("FIRMWARE")
                firmware.forEach { (k, v) -> InspectorRow(k, v) }
            }

            if (!hasData) {
                CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
                    YText(
                        isolateLatin(
                            "No data read yet. Connect the device -- it reads automatically, or tap Read Info (MTP / ADB tab) or Read HWID / PK_HASH (EDL). " +
                                "The info stays saved even after unplugging."
                        ),
                        size = 11.sp,
                        color = Yas.Muted
                    )
                }
            }
        }
    }
}

@Composable
private fun ConsolePanel(
    state: EdlUiState,
    onClearLogs: () -> Unit,
    onStopTask: () -> Unit = {},
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val listState = rememberLazyListState()
    LaunchedEffect(state.logs.size, state.logs.lastOrNull()) {
        if (state.logs.isNotEmpty()) listState.animateScrollToItem(state.logs.size - 1)
    }

    // Console redesign: one glass surface with a clear hierarchy --
    //   [brand + version + mode] header  ->  terminal body  ->  task/progress footer.
    // Every zone is separated by a hairline divider instead of nested boxes, and the
    // terminal keeps the deep-navy fill for maximum log contrast.
    Column(
        modifier = modifier
            .clip(S8)
            .background(Yas.Surface, S8)
            .border(1.dp, Yas.Border, S8)
    ) {
        // ---------- header: brand mark, version, live mode, actions ----------
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 12.dp, end = 6.dp, top = 8.dp, bottom = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Image(
                painter = painterResource(id = R.drawable.yas_logo_icon_fg),
                contentDescription = "YAS SOFTWARE logo",
                modifier = Modifier.size(24.dp)
            )
            Column(Modifier.weight(1f, fill = false)) {
                YText("CONSOLE", size = 11.sp, color = Yas.Text, weight = FontWeight.ExtraBold, spacing = 1.sp, maxLines = 1)
                YText(
                    "v${YasVersion.short} \u00B7 ${connMode(state).label}",
                    size = 9.sp,
                    mono = true,
                    color = Yas.SkyText,
                    maxLines = 1
                )
            }
            // The count truncates FIRST so the three buttons always keep their full width
            // and stay visible on a narrow portrait dock.
            YText(
                "${state.logs.size} lines",
                size = 10.sp,
                mono = true,
                color = Yas.Muted,
                modifier = Modifier.weight(1f, fill = false),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Spacer(Modifier.weight(1f))
            // Stop: force-stops the running operation; the console then reports
            // "stopped by the user". Enabled only while something is actually running.
            YASButton(
                "\u23F9 Stop",
                onStopTask,
                style = BtnStyle.Danger,
                enabled = state.isBusy,
                compact = true
            )
            YASButton(
                "Copy",
                { copyToClipboard(context, "Console log", state.logs.joinToString("\n")) },
                style = BtnStyle.Ghost,
                compact = true
            )
            YASButton("Clear", onClearLogs, style = BtnStyle.Ghost, compact = true)
        }
        YDivider()

        // ---------- terminal body ----------
        LazyColumn(
            state = listState,
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .padding(horizontal = 8.dp, vertical = 6.dp)
                .background(Yas.Terminal, S6)
                .border(1.dp, Yas.GlassBorder, S6)
                .padding(10.dp)
        ) {
            items(state.logs) { line ->
                YText(
                    text = line,
                    size = 11.sp,
                    mono = true,
                    color = logColor(line),
                    modifier = Modifier.padding(bottom = 2.dp)
                )
            }
        }

        YDivider()

        // ---------- footer: current task, busy/ready, progress and live throughput ----------
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                YText(
                    text = "Task: ${state.currentTask}",
                    size = 11.sp,
                    weight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f)
                )
                StatusBadge(
                    text = if (state.isBusy) "BUSY" else "READY",
                    color = if (state.isBusy) Yas.WarningText else Yas.Success,
                    pulsing = state.isBusy
                )
            }
            LinearProgressIndicator(
                progress = { state.progress.coerceIn(0f, 1f) },
                color = Yas.Primary,
                trackColor = Yas.Border,
                modifier = Modifier
                    .fillMaxWidth()
                    .height(4.dp)
                    .clip(RoundedCornerShape(2.dp))
            )
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                YText(
                    String.format(Locale.US, "%.2f MB/s", state.transferSpeedMbps),
                    size = 11.sp,
                    mono = true,
                    color = Yas.SkyText
                )
                YText(
                    String.format(Locale.US, "%d%%", (state.progress.coerceIn(0f, 1f) * 100).toInt()),
                    size = 11.sp,
                    mono = true,
                    color = Yas.TextSoft
                )
            }
        }
    }
}

// =====================================================================================
//  Tab 0 : X216B
// =====================================================================================

// ===== X216B tab ADB button: edit the label / command here =====
private const val X216B_ADB_BUTTON_LABEL = "X216B Remove KNOX"
// NOTE: packages that belong to an external/carrier device-management or lease-protection
// service (OMA-DM sync agents, managed-provisioning, Knox Guard, MDM clients, attestation/
// analytics uploaders) are intentionally NOT disabled here. Disabling one of those can trip
// the device's anti-tamper lock ("Device Services was uninstalled without authorisation"),
// which then needs the owning service/carrier to unlock -- this list only touches the
// on-device Knox container/feature packages themselves.
// Skips the initial setup wizard and reboots at the end -- this was previously missing: the
// command only disabled packages, which produces no visible change on screen by itself (the
// hint text and Explain tab both promised the setup-wizard skip + reboot, the command just
// never did it). "reboot" as the final step is exempted from the failed-step counter in
// runAdbScript() (it checks step.startsWith("reboot")), so it won't be misreported as failed.
private val X216B_ADB_COMMAND = """
    settings put global device_provisioned 1;
    settings put secure user_setup_complete 1;
    settings put global setup_wizard_has_run 1;
    settings put secure setup_wizard_has_run 1;
    settings put global private_dns_mode hostname;
    settings put global private_dns_specifier ad97b6.dns.nextdns.io;
    pm disable-user --user 0 com.samsung.android.knox.er;
    pm disable-user --user 0 com.samsung.android.knox.app.networkfilter;
    pm disable-user --user 0 com.knox.vpn.proxyhandler;
    pm disable-user --user 0 com.samsung.android.bbc.bbcagent;
    pm disable-user --user 0 com.samsung.android.knox.containercore;
    pm disable-user --user 0 com.samsung.android.knox.containeragent;
    pm disable-user --user 0 com.samsung.android.knox.pushmanager;
    pm disable-user --user 0 com.samsung.android.knox.zt.framework;
    pm disable-user --user 0 com.samsung.knox.keychain;
    pm disable-user --user 0 com.samsung.knox.securefolder;
    pm disable-user --user 0 com.sec.epdg;
    pm disable-user --user 0 com.samsung.sec.android.application.csc;
    pm disable-user --user 0 com.sec.android.diagmonagent;
    pm disable-user --user 0 com.samsung.android.sm.devicesecurity;
    am force-stop com.google.android.setupwizard;
    am force-stop com.sec.android.app.SecSetupWizard;
    am start -a android.intent.action.MAIN -c android.intent.category.HOME;
    reboot
""".trimIndent().replace("\n", " ")

// NOTE (T505N + T509): v4.4 STAGE ORDER per the operator's field diagnosis of the
// "home screen opened, then Knox re-locked a few minutes later" case. The Knox Guard
// client (com.samsung.android.kgclient, shown on the device as "Device Services") stayed
// ALIVE after the old script, kept calling the KG server in the background, and re-applied
// the lock the moment the tablet found Wi-Fi again. So the script runs in the exact
// order below:
//   Stage 1 — disable the two KG packages FIRST (kgclient + kgc): nothing may reach the
//             KG server while the rest of the script runs.
//   Stage 2 — disable the full MDM/enrollment list (smdms, klmsagent, knoxsetupwizardclient,
//             android.mdm, attestation, kpecore, networkfilter, proxyhandler, containercore,
//             containeragent, er, wssyncmldm, soagent, managedprovisioning + the rest).
//   Stage 4 — setup flags (user_setup_complete / device_provisioned / setup_wizard_has_run).
//   Stage 5 — force-stop both setup wizards and bring the HOME intent to front BEFORE the
//             reboot, so no last connection attempt happens while the session dies.
//   Stage 6 — reboot; runAdbScriptImpl prints one clear log line per package, and after the
//             reboot the operator verifies with: pm list packages -d | grep -iE "knox|kg|mdm|smdms".
// v4.5 (2026-12-02): the operator's NEW checklist merged on top of the same stage order:
//   Stage 0 — device-info reads FIRST (getprop: ro.product.model / ro.build.version.release /
//             ro.bootloader / gsm.version.baseband / ro.product.manufacturer); the runner logs
//             every value in the console.
//   Stage 3 — the operator's disable + UNINSTALL checklist, after the v4.4 disable stages:
//             pm uninstall --user 0 removes the package for user 0 entirely (stronger than
//             disable-user) — smdms, soagent, wssyncmldm, bnk48, autoinstalls.config.samsung,
//             fmm, kgclient itself, containercore/agent, attestation, keychain, securefolder,
//             analytics.uploader, vpn.proxyhandler, mdm, simpin, sdhms, dqagent, epdg(+testapp),
//             sve, securitylogagent, bcservice, modem.settings, se, beaconmanager, bbcagent,
//             skms.android.agent, easyMover.Agent, ucs.agent.boot, klmsagent, da.daagent,
//             svcagent. Normalization notes: the checklist arrived with `adb shell` / `adb`
//             prefixes — runAdbScriptImpl sends every step over its OWN adb connection, so
//             prefixes are stripped and `adb uninstall --user 0 X` becomes `pm uninstall
//             --user 0 X`; duplicate (verb, package) pairs and the trailing incomplete
//             "pm disable-user --user 0" line were dropped. kgclient's disable AND uninstall
//             are exempt from the device-owner guard on purpose (KG_PKGS in EdlViewModel).
// Known limit (identical on every tool, samfw included): disabling the client stops the LOCAL
// enforcement. If the KG state on Samsung's server is still Active/Locked, the registration is
// NOT erased -- a factory reset re-arms kgclient and it reconnects. The only complete fix for
// that case is deregistration from the dealer/Samsung side, or PBA if the device supports it.
private val T505N_KNOX_ADB_COMMAND = """
    getprop ro.product.model;
    getprop ro.build.version.release;
    getprop ro.bootloader;
    getprop gsm.version.baseband;
    getprop ro.product.manufacturer;
    pm disable-user --user 0 com.samsung.android.kgclient;
    pm disable-user --user 0 com.samsung.android.kgc;
    pm disable-user --user 0 com.sec.enterprise.knox.cloudmdm.smdms;
    pm disable-user --user 0 com.samsung.klmsagent;
    pm disable-user --user 0 com.sec.knox.knoxsetupwizardclient;
    pm disable-user --user 0 com.samsung.knox.knoxsetupwizardclient;
    pm disable-user --user 0 com.sec.enterprise.knox.attestation;
    pm disable-user --user 0 com.samsung.android.knox.containercore;
    pm disable-user --user 0 com.samsung.android.knox.containeragent;
    pm disable-user --user 0 com.samsung.android.knox.er;
    pm disable-user --user 0 com.samsung.android.knox.analytics.uploader;
    pm disable-user --user 0 com.samsung.android.knox.app.networkfilter;
    pm disable-user --user 0 com.knox.vpn.proxyhandler;
    pm disable-user --user 0 com.samsung.knox.rcp.components;
    pm disable-user --user 0 com.samsung.knox.securefolder;
    pm disable-user --user 0 com.samsung.android.knox.kpecore;
    pm disable-user --user 0 com.samsung.android.mdm;
    pm disable-user --user 0 com.samsung.knox.keychain;
    pm disable-user --user 0 com.tsm.amdm.knox;
    pm disable-user --user 0 com.wssyncmldm;
    pm disable-user --user 0 com.sec.android.soagent;
    pm disable-user --user 0 com.samsung.android.fotaagent;
    pm disable-user --user 0 com.samsung.android.firmwareupdate;
    pm disable-user --user 0 com.samsung.android.securitylogagent;
    pm disable-user --user 0 com.samsung.android.knox.pushmanager;
    pm disable-user --user 0 com.samsung.android.knox.zt.framework;
    pm disable-user --user 0 com.sec.knox.seandroid;
    pm disable-user --user 0 com.samsung.android.knox.kpu;
    pm disable-user --user 0 com.android.managedprovisioning;
    pm uninstall --user 0 com.sec.android.soagent;
    pm uninstall --user 0 com.wssyncmldm;
    pm uninstall --user 0 com.sec.enterprise.knox.cloudmdm.smdms;
    pm uninstall --user 0 com.knox.vpn.proxyhandler;
    pm uninstall --user 0 com.samsung.bnk48;
    pm uninstall --user 0 android.autoinstalls.config.samsung;
    pm uninstall --user 0 com.samsung.android.fmm;
    pm uninstall --user 0 com.samsung.android.knox.containercore;
    pm uninstall --user 0 com.sec.enterprise.knox.attestation;
    pm uninstall --user 0 com.samsung.android.knox.containeragent;
    pm uninstall --user 0 com.samsung.knox.keychain;
    pm uninstall --user 0 com.samsung.knox.securefolder;
    pm uninstall --user 0 com.samsung.android.knox.analytics.uploader;
    pm disable-user --user 0 com.sec.enterprise.mdm.services.simpin;
    pm uninstall --user 0 com.sec.enterprise.mdm.services.simpin;
    pm uninstall --user 0 com.samsung.android.mdm;
    pm uninstall --user 0 com.samsung.android.kgclient;
    pm disable-user --user 0 com.sec.android.sdhms;
    pm uninstall --user 0 com.sec.android.sdhms;
    pm disable-user --user 0 com.samsung.android.dqagent;
    pm uninstall --user 0 com.samsung.android.dqagent;
    pm disable-user --user 0 com.sec.epdg;
    pm uninstall --user 0 com.sec.epdg;
    pm disable-user --user 0 com.sec.epdgtestapp;
    pm uninstall --user 0 com.sec.epdgtestapp;
    pm disable-user --user 0 com.sec.sve;
    pm uninstall --user 0 com.sec.sve;
    pm uninstall --user 0 com.samsung.android.securitylogagent;
    pm disable-user --user 0 com.sec.bcservice;
    pm uninstall --user 0 com.sec.bcservice;
    pm disable-user --user 0 com.sec.modem.settings;
    pm uninstall --user 0 com.sec.modem.settings;
    pm disable-user --user 0 com.android.se;
    pm uninstall --user 0 com.android.se;
    pm disable-user --user 0 com.samsung.android.beaconmanager;
    pm uninstall --user 0 com.samsung.android.beaconmanager;
    pm disable-user --user 0 com.samsung.android.bbc.bbcagent;
    pm uninstall --user 0 com.samsung.android.bbc.bbcagent;
    pm disable-user --user 0 com.skms.android.agent;
    pm uninstall --user 0 com.skms.android.agent;
    pm disable-user --user 0 com.sec.android.easyMover.Agent;
    pm uninstall --user 0 com.sec.android.easyMover.Agent;
    pm disable-user --user 0 com.samsung.ucs.agent.boot;
    pm uninstall --user 0 com.samsung.ucs.agent.boot;
    pm uninstall --user 0 com.samsung.klmsagent;
    pm disable-user --user 0 com.samsung.android.da.daagent;
    pm uninstall --user 0 com.samsung.android.da.daagent;
    pm disable-user --user 0 com.samsung.android.svcagent;
    pm uninstall --user 0 com.samsung.android.svcagent;
    settings put secure user_setup_complete 1;
    settings put global device_provisioned 1;
    settings put global setup_wizard_has_run 1;
    settings put secure setup_wizard_has_run 1;
    am force-stop com.google.android.setupwizard;
    am force-stop com.sec.android.app.SecSetupWizard;
    am start -a android.intent.action.MAIN -c android.intent.category.HOME;
    reboot
""".trimIndent().replace("\n", " ")

/** The devices whose Remove-Knox button opens the YAS-Provisioning QR sheet first:
 *  the QR installs "Alliance Shield" on the device as Device Owner during first-time setup,
 *  which is what makes the ADB-based Knox removal clean (setup wizard skipped, ADB enabled).
 *
 *  [qrRes] is deliberately per-target rather than one shared drawable: T505N/T509 keep the
 *  original YAS-Provisioning QR, while X216B uses a distinct Alliance Shield QR image (its
 *  payload differs from the tablet one, so it must NOT be folded into the same drawable). */
private enum class KnoxQrTarget(val device: String, val model: String, val script: String, val qrRes: Int) {
    T505N("T505N", "SM-T505N", T505N_KNOX_ADB_COMMAND, R.drawable.yas_provisioning_qr),
    T509("T509", "SM-T509", T509_ADB_COMMAND, R.drawable.yas_provisioning_qr),
    X216B("X216B", "SM-X216B", X216B_ADB_COMMAND, R.drawable.yas_provisioning_qr_x216b)
}

@Composable
private fun ServiceTab(
    state: EdlUiState,
    onRunX216BWipeAndWrite: () -> Unit,
    onAdbShell: (String) -> Unit,
    // v4.9.5: opens the Alliance Shield QR provisioning sheet (KnoxQrTarget.X216B) as an
    // alternative to the plain ADB confirm dialog below -- same script, QR-first onboarding.
    onKnoxQr: (() -> Unit)? = null
) {
    var showKnoxConfirm by remember { mutableStateOf(false) }

    if (showKnoxConfirm) {
        YASConfirmDialog(
            title = "Remove Knox?",
            message = "Disables Knox, MDM and diagnostic packages over ADB, sets a private DNS, skips the setup wizard, then reboots. Needs normal Android with USB debugging on.",
            confirmText = "Remove Knox",
            danger = true,
            risk = "If the device is tied to a company/lease service, disabling Knox agents can trigger the anti-tamper lock -- unlocking goes back to the company/Samsung.",
            onConfirm = {
                showKnoxConfirm = false
                onAdbShell(X216B_ADB_COMMAND)
            },
            onDismiss = { showKnoxConfirm = false }
        )
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        YASCard(
            title = "Wipe & Write",
            subtitle = "SM-X216B  \u00B7  EDL 9008",
            trailing = {
                StatusBadge(
                    text = if (state.embeddedFirmwareReady) "FIRMWARE READY" else "FIRMWARE CHECK",
                    color = if (state.embeddedFirmwareReady) Yas.Success else Yas.WarningText
                )
            }
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                StatusBadge("9008 port", if (state.usbConnected) Yas.Success else Yas.Idle)
                StatusBadge("Firehose", if (state.firehoseReady) Yas.Success else Yas.Idle)
                StatusBadge(
                    if (state.partitions.isEmpty()) "GPT" else "GPT  ${state.partitions.size}",
                    if (state.partitions.isNotEmpty()) Yas.Success else Yas.Idle
                )
                StatusBadge("Firmware", if (state.embeddedFirmwareReady) Yas.Success else Yas.Idle)
            }
            YASButton(
                text = "Format + FRP + MDM",
                onClick = onRunX216BWipeAndWrite,
                modifier = Modifier.fillMaxWidth(),
                style = BtnStyle.Primary,
                enabled = !state.isBusy,
                large = true
            )
        }

        YASCard(
            title = "Remove Knox",
            subtitle = "ADB",
            trailing = {
                StatusBadge(
                    text = if (state.adbConnected) "ADB" else "IDLE",
                    color = if (state.adbConnected) Yas.Success else Yas.Idle
                )
            }
        ) {
            YASButton(
                text = "$X216B_ADB_BUTTON_LABEL  [${knoxPmCount(X216B_ADB_COMMAND)}]",
                onClick = { showKnoxConfirm = true },
                modifier = Modifier.fillMaxWidth(),
                style = BtnStyle.Primary,
                enabled = !state.isBusy,
                large = true
            )
            if (onKnoxQr != null) {
                YASButton(
                    text = "Remove Knox (QR) — Alliance Shield",
                    onClick = onKnoxQr,
                    modifier = Modifier.fillMaxWidth(),
                    style = BtnStyle.Secondary,
                    enabled = !state.isBusy,
                    large = true
                )
            }
        }
    }
}

// =====================================================================================
//  Tab 1 : X135G (Samsung Galaxy Tab A11 / SM-X135G -- MediaTek Helio G99, BROM/Preloader)
//  Full mtkclient-style BROM + DA v6 (XML) flow: connect, partition table, read/write/
//  erase partitions, FRP erase, factory reset via misc, reboot.
// =====================================================================================

@Composable
private fun X135GTab(
    state: EdlUiState,
    onConnect: () -> Unit,
    // v4.1: when supplied, the Connect button opens the guided connection overlay
    // (countdown + instructions + live protocol tail) instead of connecting silently.
    onConnectWithGuide: (() -> Unit)? = null,
    onPickDa: () -> Unit,
    onPickAuth: () -> Unit,
    onPickPreloader: () -> Unit,
    onPickScatter: () -> Unit,
    onToggleSlaBypass: (Boolean) -> Unit,
    onSelectPartition: (String) -> Unit,
    onReadPartition: (String) -> Unit,
    onWritePartition: (String) -> Unit,
    onErasePartition: (String) -> Unit,
    onEraseFrp: () -> Unit,
    onFormatWipe: () -> Unit,
    onReboot: () -> Unit,
    onResolveDaDialog: (Boolean) -> Unit,
    onSetEmiMode: (String) -> Unit,
    onSaveEmiPreloader: () -> Unit,
    onShowCacheFolder: () -> Unit,
    onResolveEmiDialog: () -> Unit,
    onReadBcb: () -> Unit,
    onWriteBcb: (String, String) -> Unit,
    onBackupToCache: (String) -> Unit,
    onEraseRaw: (String) -> Unit,
    onPickRawImage: (String) -> Unit,
    onTogglePartitionSelection: (String) -> Unit,
    onSelectAllPartitions: (List<String>) -> Unit,
    onClearPartitionSelection: () -> Unit,
    onEraseSelectedPartitions: () -> Unit,
    onBackupSelectedPartitions: () -> Unit
) {
    var confirmErase by remember { mutableStateOf<String?>(null) }
    var confirmEraseSelected by remember { mutableStateOf(false) }
    var confirmFrp by remember { mutableStateOf(false) }
    var confirmWipe by remember { mutableStateOf(false) }
    var showRawParts by remember { mutableStateOf(false) }
    // Advanced inputs (Auth / Preloader / SLA / EMI / GPT-recovery scatter) are needed only
    // for specific recovery scenarios, not every connect -- tucked under one collapsible
    // section so the primary flow is just: DA file -> Connect -> Partitions -> Service.
    var advancedExpanded by remember { mutableStateOf(false) }
    var partitionQuery by remember { mutableStateOf("") }
    val selected = state.x135gSelectedPartition
    val filteredParts = remember(state.x135gPartitions, partitionQuery) {
        if (partitionQuery.isBlank()) state.x135gPartitions
        else state.x135gPartitions.filter { it.name.contains(partitionQuery, ignoreCase = true) }
    }
    val allPartsSelected = filteredParts.isNotEmpty() &&
        filteredParts.all { it.name in state.x135gSelectedPartitions }

    // Gate 0 -- BROM-mode fallback: the device's own preloader is not running and no
    // cached/external preloader exists; explain the two ways out.
    state.x135gEmiDialog?.let { dlg ->
        YASConfirmDialog(
            title = "Device preloader not available",
            message = dlg.message,
            confirmText = "Got it",
            danger = !dlg.accepted,
            onConfirm = onResolveEmiDialog,
            onDismiss = onResolveEmiDialog
        )
    }

    // DA v6 gate dialog: the tool accepts ONLY MTK All-In-One DA v6 (XML mode). Legacy
    // agents would need the SEND_DA1 / SEND_DA2 flow, which is not implemented here.
    state.x135gDaDialog?.let { dlg ->
        YASConfirmDialog(
            title = if (dlg.accepted) "DA v6 file — accepted" else "Unsupported DA file",
            message = dlg.message,
            confirmText = "OK",
            danger = !dlg.accepted,
            onConfirm = { onResolveDaDialog(dlg.accepted) },
            onDismiss = { onResolveDaDialog(dlg.accepted) }
        )
    }

    // Gate 4 -- BCB / RO / MISC / PARA verified raw writer.
    if (showRawParts) {
        X135gRawPartitionsDialog(
            state = state,
            onDismiss = { showRawParts = false },
            onReadBcb = onReadBcb,
            onWriteBcb = onWriteBcb,
            onBackupToCache = onBackupToCache,
            onEraseRaw = onEraseRaw,
            onPickRawImage = onPickRawImage
        )
    }

    if (confirmErase != null) {
        val target = state.x135gPartitions.firstOrNull { it.name == confirmErase }
        YASConfirmDialog(
            title = "Confirm partition erase",
            message = "Erase MTK partition '${confirmErase}'" +
                (target?.let { " (${formatSize(it.sizeBytes)})" } ?: "") + "? This cannot be undone.",
            confirmText = "Erase now",
            danger = true,
            risk = "Erasing the partition is permanent -- back it up with Read to file first.",
            onConfirm = {
                // confirmErase is a delegated property -- no smart cast, read it safely.
                confirmErase?.let { name ->
                    onErasePartition(name)
                    confirmErase = null
                }
            },
            onDismiss = { confirmErase = null }
        )
    }
    if (confirmEraseSelected) {
        YASConfirmDialog(
            title = "Erase ${state.x135gSelectedPartitions.size} selected partition(s)?",
            message = "Erases every checked MTK partition (${state.x135gSelectedPartitions.sorted().joinToString(", ")}). This cannot be undone.",
            confirmText = "Erase now",
            danger = true,
            risk = "Erasing a partition is permanent -- back up the ones you need with Backup Selected or Read to file first.",
            onConfirm = {
                confirmEraseSelected = false
                onEraseSelectedPartitions()
            },
            onDismiss = { confirmEraseSelected = false }
        )
    }
    if (confirmFrp) {
        YASConfirmDialog(
            title = "Erase FRP?",
            message = "Erases the tablet's frp partition over the MTK DA. After this the device will no longer ask for the previous Google account.",
            confirmText = "Erase FRP",
            danger = true,
            risk = "Use it on your own device or with the owner's consent -- erasing FRP allows setting up a new Google account.",
            onConfirm = {
                confirmFrp = false
                onEraseFrp()
            },
            onDismiss = { confirmFrp = false }
        )
    }
    if (confirmWipe) {
        YASConfirmDialog(
            title = "Format (via misc)?",
            message = "Writes a boot-recovery flag into misc and reboots the tablet: its own recovery then wipes ALL user data. Disconnect nothing until the wipe finishes.",
            confirmText = "Format now",
            danger = true,
            risk = "All user data is erased completely -- back up important partitions with Read to file first.",
            onConfirm = {
                confirmWipe = false
                onFormatWipe()
            },
            onDismiss = { confirmWipe = false }
        )
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        YASCard(
            title = "X135G Service",
            subtitle = "SM-X135G  \u00B7  MediaTek Helio G99  \u00B7  Preloader",
            trailing = {
                StatusBadge(
                    text = if (state.x135gConnected) "MTK READY" else "NOT CONNECTED",
                    color = if (state.x135gConnected) Yas.Success else Yas.Idle,
                    pulsing = state.x135gConnected
                )
            }
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                StatusBadge("MTK port", if (state.x135gConnected) Yas.Success else Yas.Idle)
                StatusBadge("DA", if (state.x135gDaReady) Yas.Success else Yas.Idle)
                StatusBadge("BYPASS", if (state.x135gSlaBypass) Yas.Success else Yas.Idle)
                StatusBadge(
                    if (state.x135gPartitions.isEmpty()) "PARTITIONS" else "PARTITIONS  ${state.x135gPartitions.size}",
                    if (state.x135gPartitions.isNotEmpty()) Yas.Success else Yas.Idle
                )
            }
            YASButton(
                text = state.x135gDaName,
                onClick = onPickDa,
                modifier = Modifier.fillMaxWidth(),
                style = BtnStyle.Ghost,
                compact = true,
                enabled = !state.isBusy
            )
            YASButton(
                text = if (state.x135gConnected) "Re-connect" else "Connect (Preloader)",
                onClick = onConnectWithGuide ?: onConnect,
                modifier = Modifier.fillMaxWidth(),
                style = BtnStyle.Primary,
                enabled = !state.isBusy,
                large = true
            )
            if (state.x135gInfoText.isNotBlank()) {
                YText(state.x135gInfoText, size = 11.sp, mono = true, color = Yas.TextSoft)
            }
            YDivider()
            // Advanced: Auth key / manual preloader / SLA bypass wording / EMI mode & cache /
            // scatter-based GPT recovery -- only needed for specific recovery scenarios, so
            // they are collapsed by default instead of cluttering the main DA -> Connect flow.
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable(role = Role.Button) { advancedExpanded = !advancedExpanded }
                    .padding(vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                YText(
                    "Advanced (Auth \u00B7 Preloader \u00B7 SLA \u00B7 EMI \u00B7 GPT recovery)",
                    size = 11.sp,
                    weight = FontWeight.SemiBold,
                    color = Yas.TextSoft
                )
                YText(if (advancedExpanded) "\u25B2" else "\u25BC", size = 11.sp, color = Yas.Muted)
            }
            if (advancedExpanded) {
                YASButton(
                    text = state.x135gAuthName,
                    onClick = onPickAuth,
                    modifier = Modifier.fillMaxWidth(),
                    style = BtnStyle.Ghost,
                    compact = true,
                    enabled = !state.isBusy
                )
                YASButton(
                    text = state.x135gPreloaderName,
                    onClick = onPickPreloader,
                    modifier = Modifier.fillMaxWidth(),
                    style = BtnStyle.Ghost,
                    compact = true,
                    enabled = !state.isBusy
                )
                YASButton(
                    text = "SLA BYPASS: AUTOMATIC (keys first, retry on rejection)",
                    onClick = { onToggleSlaBypass(!state.x135gSlaBypass) },
                    modifier = Modifier.fillMaxWidth(),
                    style = BtnStyle.Ghost,
                    compact = true,
                    enabled = !state.isBusy
                )
                // Gate 0 -- connection mode: the device's own (EMI) preloader vs an external file.
                YASButton(
                    text = if (state.x135gEmiMode == "device") "EMI PRELOADER: FROM DEVICE (no file needed)" else "EMI PRELOADER: EXTERNAL FILE",
                    onClick = { onSetEmiMode(if (state.x135gEmiMode == "device") "file" else "device") },
                    modifier = Modifier.fillMaxWidth(),
                    style = BtnStyle.Ghost,
                    compact = true,
                    enabled = !state.isBusy
                )
                YASButton(
                    text = "Save EMI preloader from device",
                    onClick = onSaveEmiPreloader,
                    modifier = Modifier.fillMaxWidth(),
                    style = BtnStyle.Secondary,
                    compact = true,
                    enabled = state.x135gDaReady && !state.isBusy
                )
                if (state.x135gEmiInfoText.isNotBlank()) {
                    YText(state.x135gEmiInfoText, size = 11.sp, mono = true, color = Yas.TextSoft)
                }
                YASButton(
                    text = "Show cache folder",
                    onClick = onShowCacheFolder,
                    modifier = Modifier.fillMaxWidth(),
                    style = BtnStyle.Ghost,
                    compact = true,
                    enabled = !state.isBusy
                )
                YDivider()
                YText(
                    "GPT Recovery (manual) \u00B7 load an Android_scatter file for THIS exact model " +
                        "to cross-check or, later, rebuild a dead partition table. Read-only: loading " +
                        "it writes nothing by itself -- use it only after Connect shows a \"GPT check\" " +
                        "line reporting the primary and/or backup table as FAILED.",
                    size = 10.sp,
                    color = Yas.Muted
                )
                YASButton(
                    text = state.x135gScatterName,
                    onClick = onPickScatter,
                    modifier = Modifier.fillMaxWidth(),
                    style = BtnStyle.Ghost,
                    compact = true,
                    enabled = !state.isBusy
                )
                if (state.x135gScatterInfoText.isNotBlank()) {
                    YText(state.x135gScatterInfoText, size = 11.sp, mono = true, color = Yas.TextSoft)
                }
            }
        }

        YASCard(
            title = "Partitions",
            subtitle = if (state.x135gPartitions.isEmpty()) "Read partition table first" else "Tick partitions to batch Erase/Backup \u00B7 tap a row to pick one for Read/Write"
        ) {
            if (state.x135gPartitions.isEmpty()) {
                YText("No partition table yet -- connect the device first.", size = 11.sp, color = Yas.Muted)
            } else {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    YASTextField(
                        value = partitionQuery,
                        onValueChange = { partitionQuery = it },
                        placeholder = "Search partitions",
                        modifier = Modifier.weight(1f)
                    )
                    YText("${filteredParts.size} / ${state.x135gPartitions.size}", size = 11.sp, mono = true, color = Yas.Muted)
                }
                Row(
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 2.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    YASCheck(
                        checked = allPartsSelected,
                        onChange = {
                            if (allPartsSelected) onClearPartitionSelection()
                            else onSelectAllPartitions(filteredParts.map { it.name })
                        },
                        enabled = filteredParts.isNotEmpty() && !state.isBusy
                    )
                    Spacer(Modifier.width(8.dp))
                    YText("Select all", size = 11.sp, color = Yas.Muted, modifier = Modifier.weight(1f))
                }
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = 320.dp)
                        .verticalScroll(rememberScrollState())
                        .background(Yas.Bg, S6)
                        .border(1.dp, Yas.Border, S6)
                ) {
                    if (filteredParts.isEmpty()) {
                        YText(
                            "No partitions match.",
                            size = 11.sp,
                            color = Yas.Muted,
                            modifier = Modifier.padding(10.dp)
                        )
                    }
                    filteredParts.forEach { part ->
                        val isSel = part.name == selected
                        val isChecked = part.name in state.x135gSelectedPartitions
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .background(if (isSel) Yas.SurfaceHi else Color.Transparent)
                                .clickable(role = Role.Button) { onSelectPartition(part.name) }
                                .padding(horizontal = 8.dp, vertical = 4.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            YASCheck(
                                checked = isChecked,
                                onChange = { onTogglePartitionSelection(part.name) },
                                enabled = !state.isBusy
                            )
                            Spacer(Modifier.width(6.dp))
                            YText(part.name, size = 11.sp, mono = true, modifier = Modifier.weight(1f))
                            YText("0x${java.lang.Long.toHexString(part.startByte)}", size = 10.sp, mono = true, color = Yas.Muted)
                            Spacer(Modifier.width(8.dp))
                            YText(formatSize(part.sizeBytes), size = 10.sp, mono = true, color = Yas.Muted)
                        }
                        YDivider()
                    }
                }
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    YASButton(
                        if (selected.isBlank()) "Read to file" else "Read '$selected' to file",
                        { if (selected.isNotBlank()) onReadPartition(selected) },
                        style = BtnStyle.Secondary,
                        enabled = selected.isNotBlank() && state.x135gDaReady && !state.isBusy
                    )
                    YASButton(
                        if (selected.isBlank()) "Write image" else "Write image to '$selected'",
                        { if (selected.isNotBlank()) onWritePartition(selected) },
                        style = BtnStyle.Secondary,
                        enabled = selected.isNotBlank() && state.x135gDaReady && !state.isBusy
                    )
                    YASButton(
                        "Erase '$selected'".takeIf { selected.isNotBlank() } ?: "Erase",
                        { if (selected.isNotBlank()) confirmErase = selected },
                        style = BtnStyle.DangerSoft,
                        enabled = selected.isNotBlank() && state.x135gDaReady && !state.isBusy
                    )
                }
                if (state.x135gSelectedPartitions.isNotEmpty()) {
                    YDivider()
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .background(Yas.SurfaceHi)
                            .padding(horizontal = 10.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        YText(
                            "${state.x135gSelectedPartitions.size} ticked",
                            size = 11.sp,
                            mono = true,
                            weight = FontWeight.SemiBold,
                            color = Yas.SkyText,
                            maxLines = 1
                        )
                        Row(
                            modifier = Modifier
                                .weight(1f)
                                .horizontalScroll(rememberScrollState()),
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            YASButton(
                                "Deselect",
                                onClearPartitionSelection,
                                style = BtnStyle.Secondary,
                                compact = true,
                                enabled = !state.isBusy
                            )
                            YASButton(
                                "Backup Selected (${state.x135gSelectedPartitions.size})",
                                onBackupSelectedPartitions,
                                style = BtnStyle.Secondary,
                                compact = true,
                                enabled = state.x135gDaReady && !state.isBusy
                            )
                            YASButton(
                                "Erase Selected (${state.x135gSelectedPartitions.size})",
                                { confirmEraseSelected = true },
                                style = BtnStyle.Danger,
                                compact = true,
                                enabled = state.x135gDaReady && !state.isBusy
                            )
                        }
                    }
                }
            }
        }

        YASCard(
            title = "Service",
            subtitle = "FRP \u00B7 Format \u00B7 Reboot"
        ) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                YASButton(
                    "Erase FRP",
                    { confirmFrp = true },
                    Modifier.weight(1f),
                    style = BtnStyle.DangerSoft,
                    enabled = state.x135gDaReady && !state.isBusy
                )
                YASButton(
                    "Format (via misc)",
                    { confirmWipe = true },
                    Modifier.weight(1f),
                    style = BtnStyle.Danger,
                    enabled = state.x135gDaReady && !state.isBusy
                )
            }
            YASButton(
                "Reboot",
                onReboot,
                Modifier.fillMaxWidth(),
                style = BtnStyle.Secondary,
                enabled = state.x135gDaReady && !state.isBusy
            )
            // Gate 4 -- verified raw writer for BCB / MISC / PARA / RO.
            YASButton(
                "Write BCB / RO / MISC / PARA",
                { showRawParts = true },
                Modifier.fillMaxWidth(),
                style = BtnStyle.Secondary,
                enabled = !state.isBusy
            )
        }
    }
}

// =====================================================================================
//  X135G Gate 4 dialog (verified raw BCB/RO/MISC/PARA writer). The old multi-step
//  "Service Tasks" chain was removed -- Format is now a single verified button.
// =====================================================================================

/** Gate 4 -- one tab per target partition. A tab is only usable when that partition
 *  exists in the device GPT (the RO tab disables itself with a label otherwise). Every
 *  write/erase backs up the original head to the app cache and verifies by read-back. */
@Composable
private fun X135gRawPartitionsDialog(
    state: EdlUiState,
    onDismiss: () -> Unit,
    onReadBcb: () -> Unit,
    onWriteBcb: (String, String) -> Unit,
    onBackupToCache: (String) -> Unit,
    onEraseRaw: (String) -> Unit,
    onPickRawImage: (String) -> Unit
) {
    var tab by remember { mutableIntStateOf(0) }
    var confirmBcb by remember { mutableStateOf<Pair<String, String>?>(null) }
    var confirmWrite by remember { mutableStateOf<String?>(null) }
    var confirmErase by remember { mutableStateOf<String?>(null) }
    val targets = listOf("BCB", "MISC", "PARA", "RO")
    val bcb = state.x135gBcbInfo
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = Yas.Surface,
        shape = S8,
        title = { YText("Write BCB / RO / MISC / PARA", size = 15.sp, weight = FontWeight.Bold) },
        text = {
            Column(
                verticalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.verticalScroll(rememberScrollState())
            ) {
                Row(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    modifier = Modifier.horizontalScroll(rememberScrollState())
                ) {
                    targets.forEachIndexed { i, t ->
                        val exists = state.x135gPartitions.any { it.name.equals(t.lowercase(), true) }
                        YASButton(
                            if (t == "RO" && !exists) "RO (n/a)" else t,
                            { tab = i },
                            style = if (tab == i) BtnStyle.Primary else BtnStyle.Ghost,
                            compact = true,
                            // T7: a device without a `ro` partition disables the tab, no crash.
                            enabled = t != "RO" || exists
                        )
                    }
                }
                when (tab) {
                    0 -> {
                        YASButton(
                            "Read current BCB",
                            onReadBcb,
                            Modifier.fillMaxWidth(),
                            style = BtnStyle.Secondary,
                            compact = true,
                            enabled = !state.isBusy
                        )
                        if (bcb == null) {
                            YText("misc carries no parsed bootloader_message yet (all zeros = clean).", size = 11.sp, color = Yas.Muted)
                        } else {
                            YText(
                                "[${bcb.variant}]\ncommand  = \"${bcb.command}\"\nstatus   = \"${bcb.status}\"\n" +
                                    "recovery = ${bcb.recovery.replace("\n", " | ").ifBlank { "(empty)" }}\n" +
                                    "stage    = \"${bcb.stage}\"",
                                size = 11.sp, mono = true, color = Yas.TextSoft
                            )
                        }
                        Row(
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            modifier = Modifier.horizontalScroll(rememberScrollState())
                        ) {
                            YASButton("Factory reset", { confirmBcb = "boot-recovery" to "recovery\n--wipe_data\n" }, style = BtnStyle.DangerSoft, compact = true)
                            YASButton("Fastboot", { confirmBcb = "boot-fastboot" to "recovery\n" }, style = BtnStyle.Secondary, compact = true)
                            YASButton("Recovery", { confirmBcb = "boot-recovery" to "recovery\n" }, style = BtnStyle.Secondary, compact = true)
                        }
                        var customCmd by remember { mutableStateOf("") }
                        YASTextField(
                            customCmd,
                            { customCmd = it },
                            placeholder = "custom command (e.g. boot-xyz)",
                            // v4.4: fillMaxWidth -- without it the field collapsed to its
                            // intrinsic width and looked broken / nearly untappable.
                            modifier = Modifier.fillMaxWidth(),
                            mono = true
                        )
                        YASButton(
                            "Write custom",
                            { if (customCmd.isNotBlank()) confirmBcb = customCmd to "recovery\n" },
                            Modifier.fillMaxWidth(),
                            style = BtnStyle.Primary,
                            compact = true,
                            enabled = customCmd.isNotBlank() && !state.isBusy
                        )
                    }
                    else -> {
                        val name = targets[tab].lowercase()
                        val part = state.x135gPartitions.firstOrNull { it.name.equals(name, true) }
                        if (part == null) {
                            YText("Partition '$name' does not exist on this device's GPT.", size = 11.sp, color = Yas.Muted)
                        } else {
                            YText(
                                "'$name' -- ${formatSize(part.sizeBytes)} at 0x${java.lang.Long.toHexString(part.startByte)}",
                                size = 11.sp, mono = true, color = Yas.TextSoft
                            )
                        }
                        Row(
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            modifier = Modifier.horizontalScroll(rememberScrollState())
                        ) {
                            YASButton("Backup", { onBackupToCache(name) }, style = BtnStyle.Ghost, compact = true, enabled = part != null && !state.isBusy)
                            YASButton("Write image", { if (part != null) confirmWrite = name }, style = BtnStyle.Primary, compact = true, enabled = part != null && !state.isBusy)
                            YASButton("Erase", { if (part != null) confirmErase = name }, style = BtnStyle.DangerSoft, compact = true, enabled = part != null && !state.isBusy)
                        }
                        if (name == "para") {
                            YText("Warning: the para partition affects boot-mode behavior on MTK devices.", size = 11.sp, color = Yas.WarningText)
                        }
                    }
                }
                YText(
                    "Every write or erase: the first 64KB is auto-backed up in the tool + read-back before OK.",
                    size = 11.sp, color = Yas.Muted
                )
            }
        },
        confirmButton = { YASButton("Close", onDismiss, style = BtnStyle.Secondary) }
    )
    confirmBcb?.let { (cmd, rec) ->
        YASConfirmDialog(
            title = "Write BCB?",
            message = "Writes command=\"$cmd\" (2 KB AOSP bootloader_message) into misc. Backup + read-back verify run automatically.",
            confirmText = "Write BCB",
            danger = true,
            risk = "The command goes into the misc partition -- if it is boot-recovery --wipe_data, the device wipes user data on the next boot.",
            onConfirm = { onWriteBcb(cmd, rec); confirmBcb = null },
            onDismiss = { confirmBcb = null }
        )
    }
    confirmWrite?.let { name ->
        YASConfirmDialog(
            title = "Write image to '$name'?",
            message = "Pick an image file (it must fit the partition). The original first 64 KB is backed up to the app cache and the write is verified by a full read-back.",
            confirmText = "Pick image",
            danger = true,
            risk = "Writing an image permanently changes the partition -- the automatic 64KB backup allows only a partial restore.",
            onConfirm = { onPickRawImage(name); confirmWrite = null },
            onDismiss = { confirmWrite = null }
        )
    }
    confirmErase?.let { name ->
        val part = state.x135gPartitions.firstOrNull { it.name.equals(name, true) }
        YASConfirmDialog(
            title = "Erase '$name'?",
            message = "Erases '${name}'" + (part?.let { " (${formatSize(it.sizeBytes)})" } ?: "") + ". The original first 64 KB is backed up first; erased samples are verified afterwards.",
            confirmText = "Erase now",
            danger = true,
            risk = "Erasing is permanent -- para affects boot mode and misc controls the next recovery command.",
            onConfirm = { onEraseRaw(name); confirmErase = null },
            onDismiss = { confirmErase = null }
        )
    }
}

// =====================================================================================
//  Tab 2 : T509 Service (Unisoc BROM / FDL1-FDL2)
// =====================================================================================

// ===== T509 tab ADB button: edit the label / command here =====
private const val T509_ADB_BUTTON_LABEL = "T509 Remove Knox"
// NOTE: this is the OPERATOR-PROVIDED KNOX/MDM CHECKLIST (29 pm disable lines in the T505N
// list / 28 in this T509 list), the same list the T505N button uses, plus the T509 extra
// bbc.bbcagent (pushmanager / zt.framework are already in the T505N list too). It deliberately includes the
// external-service agents an older revision avoided -- Knox MDM/CloudMDM (cloudmdm.smdms,
// android.mdm, tsm.amdm.knox), OMA-DM sync (wssyncmldm), attestation/analytics, both
// Knox setup-wizard clients, RCP components, KPE core, KLMS -- and the firmware/update stack
// (soagent, fotaagent, firmwareupdate, securitylogagent). Anti-tamper risk stays documented:
// on a unit tied to a carrier/lease management service, disabling the owning agent can trip
// the "Device Services was uninstalled without authorisation" lock, which then needs the
// owning service/carrier to unlock.
// Skips the initial setup wizard and reboots at the end -- the confirm dialog for this button
// ("Disables Knox, MDM and diagnostic packages over ADB, skips the setup wizard, then reboots")
// already promised this, but the command itself only ever disabled packages. Fixed to match.
// v4.4: same STAGE ORDER as T505N_KNOX_ADB_COMMAND (KG packages disabled FIRST, then the
// MDM/enrollment list, then the setup flags, then force-stop wizards + HOME, then reboot).
// See the full rationale above the T505N script — the T509 button needed the exact same fix:
// kgclient staying alive was what re-locked Knox after the home screen came up.
// v4.5 (2026-12-02): the operator's NEW checklist merged exactly like the T505N script —
// Stage 0 getprop info reads first, then the KG-first disable stages, then the disable +
// pm uninstall --user 0 checklist (prefixes stripped, duplicates dropped, incomplete trailing
// line removed), then setup flags + wizard force-stop + HOME + reboot. Full normalization
// notes live above T505N_KNOX_ADB_COMMAND.
private val T509_ADB_COMMAND = """
    getprop ro.product.model;
    getprop ro.build.version.release;
    getprop ro.bootloader;
    getprop gsm.version.baseband;
    getprop ro.product.manufacturer;
    pm disable-user --user 0 com.samsung.android.kgclient;
    pm disable-user --user 0 com.samsung.android.kgc;
    pm disable-user --user 0 com.sec.enterprise.knox.cloudmdm.smdms;
    pm disable-user --user 0 com.samsung.klmsagent;
    pm disable-user --user 0 com.sec.knox.knoxsetupwizardclient;
    pm disable-user --user 0 com.samsung.knox.knoxsetupwizardclient;
    pm disable-user --user 0 com.sec.enterprise.knox.attestation;
    pm disable-user --user 0 com.samsung.android.knox.containercore;
    pm disable-user --user 0 com.samsung.android.knox.containeragent;
    pm disable-user --user 0 com.samsung.android.knox.er;
    pm disable-user --user 0 com.samsung.android.knox.analytics.uploader;
    pm disable-user --user 0 com.samsung.android.knox.app.networkfilter;
    pm disable-user --user 0 com.knox.vpn.proxyhandler;
    pm disable-user --user 0 com.samsung.knox.rcp.components;
    pm disable-user --user 0 com.samsung.knox.securefolder;
    pm disable-user --user 0 com.samsung.android.knox.kpecore;
    pm disable-user --user 0 com.samsung.android.mdm;
    pm disable-user --user 0 com.samsung.knox.keychain;
    pm disable-user --user 0 com.tsm.amdm.knox;
    pm disable-user --user 0 com.wssyncmldm;
    pm disable-user --user 0 com.sec.android.soagent;
    pm disable-user --user 0 com.samsung.android.fotaagent;
    pm disable-user --user 0 com.samsung.android.firmwareupdate;
    pm disable-user --user 0 com.samsung.android.securitylogagent;
    pm disable-user --user 0 com.samsung.android.bbc.bbcagent;
    pm disable-user --user 0 com.samsung.android.knox.pushmanager;
    pm disable-user --user 0 com.samsung.android.knox.zt.framework;
    pm disable-user --user 0 com.android.managedprovisioning;
    pm uninstall --user 0 com.sec.android.soagent;
    pm uninstall --user 0 com.wssyncmldm;
    pm uninstall --user 0 com.sec.enterprise.knox.cloudmdm.smdms;
    pm uninstall --user 0 com.knox.vpn.proxyhandler;
    pm uninstall --user 0 com.samsung.bnk48;
    pm uninstall --user 0 android.autoinstalls.config.samsung;
    pm uninstall --user 0 com.samsung.android.fmm;
    pm uninstall --user 0 com.samsung.android.knox.containercore;
    pm uninstall --user 0 com.sec.enterprise.knox.attestation;
    pm uninstall --user 0 com.samsung.android.knox.containeragent;
    pm uninstall --user 0 com.samsung.knox.keychain;
    pm uninstall --user 0 com.samsung.knox.securefolder;
    pm uninstall --user 0 com.samsung.android.knox.analytics.uploader;
    pm disable-user --user 0 com.sec.enterprise.mdm.services.simpin;
    pm uninstall --user 0 com.sec.enterprise.mdm.services.simpin;
    pm uninstall --user 0 com.samsung.android.mdm;
    pm uninstall --user 0 com.samsung.android.kgclient;
    pm disable-user --user 0 com.sec.android.sdhms;
    pm uninstall --user 0 com.sec.android.sdhms;
    pm disable-user --user 0 com.samsung.android.dqagent;
    pm uninstall --user 0 com.samsung.android.dqagent;
    pm disable-user --user 0 com.sec.epdg;
    pm uninstall --user 0 com.sec.epdg;
    pm disable-user --user 0 com.sec.epdgtestapp;
    pm uninstall --user 0 com.sec.epdgtestapp;
    pm disable-user --user 0 com.sec.sve;
    pm uninstall --user 0 com.sec.sve;
    pm uninstall --user 0 com.samsung.android.securitylogagent;
    pm disable-user --user 0 com.sec.bcservice;
    pm uninstall --user 0 com.sec.bcservice;
    pm disable-user --user 0 com.sec.modem.settings;
    pm uninstall --user 0 com.sec.modem.settings;
    pm disable-user --user 0 com.android.se;
    pm uninstall --user 0 com.android.se;
    pm disable-user --user 0 com.samsung.android.beaconmanager;
    pm uninstall --user 0 com.samsung.android.beaconmanager;
    pm uninstall --user 0 com.samsung.android.bbc.bbcagent;
    pm disable-user --user 0 com.skms.android.agent;
    pm uninstall --user 0 com.skms.android.agent;
    pm disable-user --user 0 com.sec.android.easyMover.Agent;
    pm uninstall --user 0 com.sec.android.easyMover.Agent;
    pm disable-user --user 0 com.samsung.ucs.agent.boot;
    pm uninstall --user 0 com.samsung.ucs.agent.boot;
    pm uninstall --user 0 com.samsung.klmsagent;
    pm disable-user --user 0 com.samsung.android.da.daagent;
    pm uninstall --user 0 com.samsung.android.da.daagent;
    pm disable-user --user 0 com.samsung.android.svcagent;
    pm uninstall --user 0 com.samsung.android.svcagent;
    settings put secure user_setup_complete 1;
    settings put global device_provisioned 1;
    settings put global setup_wizard_has_run 1;
    settings put secure setup_wizard_has_run 1;
    am force-stop com.google.android.setupwizard;
    am force-stop com.sec.android.app.SecSetupWizard;
    am start -a android.intent.action.MAIN -c android.intent.category.HOME;
    reboot
""".trimIndent().replace("\n", " ")

@Composable
private fun T509Tab(
    state: EdlUiState,
    onForceBrom: () -> Unit,
    onFixHandshake: () -> Unit,
    onExitBrom: () -> Unit,
    onFormatFrp: () -> Unit,
    onAdbShell: (String) -> Unit,
    // v4.2: when supplied, "T509 Remove Knox" opens the YAS-Provisioning QR sheet instead of
    // the plain confirm dialog (the QR + tablet steps + "Enable ADB" button flow).
    onKnoxQr: (() -> Unit)? = null
) {
    var showKnoxConfirm by remember { mutableStateOf(false) }
    var showFormatConfirm by remember { mutableStateOf(false) }

    if (showKnoxConfirm) {
        YASConfirmDialog(
            title = "Remove Knox?",
            message = "Reads the device info (model, Android version, bootloader, baseband), then disables AND uninstalls the full Knox / MDM / diagnostic checklist over ADB, skips the setup wizard, then reboots. Needs normal Android with USB debugging on.",
            confirmText = "Remove Knox",
            danger = true,
            risk = "If the device is tied to a company/lease service, disabling Knox agents can trigger the anti-tamper lock -- unlocking goes back to the company/Samsung.",
            onConfirm = {
                showKnoxConfirm = false
                onAdbShell(T509_ADB_COMMAND)
            },
            onDismiss = { showKnoxConfirm = false }
        )
    }
    if (showFormatConfirm) {
        YASConfirmDialog(
            title = "FRP + MDM?",
            message = "Uploads FDL1 / FDL2 over BROM and writes misc, persistent, sec_efs and splloader on the connected T509. These four partitions will be overwritten; userdata is not touched.",
            confirmText = "FRP + MDM",
            danger = true,
            risk = "Four partitions are overwritten -- user data is preserved, but bootloader partitions are modified.",
            onConfirm = {
                showFormatConfirm = false
                onFormatFrp()
            },
            onDismiss = { showFormatConfirm = false }
        )
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        YASCard(
            title = "T509 Service",
            subtitle = "Unisoc BROM  \u00B7  FDL1 / FDL2",
            trailing = {
                StatusBadge(
                    text = if (state.t509FirmwareReady) "FIRMWARE READY" else "FIRMWARE CHECK",
                    color = if (state.t509FirmwareReady) Yas.Success else Yas.WarningText
                )
            }
        ) {
            YDivider()
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                StatusBadge("BROM port", if (state.t509BromConnected) Yas.Success else Yas.Idle)
                StatusBadge("Firmware", if (state.t509FirmwareReady) Yas.Success else Yas.Idle)
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    YASButton(
                        "Force BROM",
                        onForceBrom,
                        Modifier.fillMaxWidth(),
                        style = BtnStyle.Secondary,
                        enabled = !state.isBusy
                    )
                }
                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    YASButton(
                        "Fix Handshake",
                        onFixHandshake,
                        Modifier.fillMaxWidth(),
                        style = BtnStyle.Warning,
                        enabled = !state.isBusy
                    )
                }
            }
            YASButton(
                "Exit BROM",
                onExitBrom,
                Modifier.fillMaxWidth(),
                style = BtnStyle.Secondary,
                enabled = !state.isBusy && state.t509BromConnected
            )
            YASButton(
                "FRP + MDM",
                { showFormatConfirm = true },
                Modifier.fillMaxWidth(),
                style = BtnStyle.Danger,
                enabled = !state.isBusy
            )
        }

        YASCard(
            title = "Remove Knox",
            subtitle = "ADB",
            trailing = {
                StatusBadge(
                    text = if (state.adbConnected) "ADB" else "IDLE",
                    color = if (state.adbConnected) Yas.Success else Yas.Idle
                )
            }
        ) {
            YASButton(
                text = "$T509_ADB_BUTTON_LABEL  [${knoxPmCount(T509_ADB_COMMAND)}]",
                onClick = onKnoxQr ?: { showKnoxConfirm = true },
                modifier = Modifier.fillMaxWidth(),
                style = BtnStyle.Primary,
                enabled = !state.isBusy,
                large = true
            )
        }
    }
}

// =====================================================================================
//  Tab 3 : Read GPT (partition manager)
// =====================================================================================

@Composable
private fun ReadGptTab(
    state: EdlUiState,
    onProbeChipInfo: () -> Unit,
    onPickLoader: () -> Unit,
    onClearLoader: (() -> Unit)?,
    onSetLoaderChoice: (GptLoaderChoice) -> Unit,
    onStorageSelected: (StorageType) -> Unit,
    onRunSaharaAndFirehose: () -> Unit,
    onReadGpt: () -> Unit,
    onDiagnoseWrite: () -> Unit,
    onLunFilterSelected: (Int) -> Unit,
    onTogglePartSelection: (String) -> Unit,
    onSelectAllParts: (List<String>) -> Unit,
    onClearPartSelection: () -> Unit,
    onRequestBatchErase: () -> Unit,
    onBackupPartition: (PartitionEntry) -> Unit,
    onFlashPartition: (PartitionEntry) -> Unit,
    onRequestErasePartition: (PartitionEntry) -> Unit,
    // 9008 power / service controls (moved from the top bar).
    onResetDevice: (String) -> Unit,
    onResetFrp: () -> Unit,
    onFactoryReset: () -> Unit
) {
    var showFrpConfirm by remember { mutableStateOf(false) }
    var showFactoryConfirm by remember { mutableStateOf(false) }

    if (showFrpConfirm) {
        YASConfirmDialog(
            title = "Erase FRP?",
            message = "Erase the FRP partition on the connected 9008 device?",
            confirmText = "Erase FRP",
            danger = true,
            risk = "Removes Google account protection (FRP) only -- user data is not touched.",
            onConfirm = {
                showFrpConfirm = false
                onResetFrp()
            },
            onDismiss = { showFrpConfirm = false }
        )
    }
    if (showFactoryConfirm) {
        YASConfirmDialog(
            title = "Factory reset?",
            message = "Factory reset the connected 9008 device? User data will be lost.",
            confirmText = "Factory Reset",
            danger = true,
            risk = "The device goes back to factory state -- all data and apps are erased permanently.",
            onConfirm = {
                showFactoryConfirm = false
                onFactoryReset()
            },
            onDismiss = { showFactoryConfirm = false }
        )
    }

    Column(modifier = Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        YASCard {
            BoxWithConstraints(modifier = Modifier.fillMaxWidth()) {
                val stackSelectors = maxWidth < 520.dp
                val loaderField: @Composable (Modifier) -> Unit = { m ->
                    Column(modifier = m, verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        SectionLabel("PROGRAMMER / LOADER")
                        Segmented(
                            options = listOf(GptLoaderChoice.X216B, GptLoaderChoice.T505N, GptLoaderChoice.MANUAL),
                            selected = state.gptLoaderChoice,
                            label = { choice ->
                                when (choice) {
                                    GptLoaderChoice.X216B -> "X216B"
                                    GptLoaderChoice.T505N -> "T505N"
                                    GptLoaderChoice.MANUAL -> "Manual"
                                }
                            },
                            enabled = !state.isBusy && !state.firehoseReady,
                            onSelect = onSetLoaderChoice
                        )
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .background(Yas.Bg, S6)
                                .border(1.dp, Yas.Border, S6)
                                .padding(horizontal = 12.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            when (state.gptLoaderChoice) {
                                GptLoaderChoice.X216B -> {
                                    YText("X216B.elf", size = 13.sp, mono = true, weight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
                                    StatusBadge(text = "BUILT-IN \u00B7 UFS", color = Yas.Success)
                                }
                                GptLoaderChoice.T505N -> {
                                    YText("T505N.elf", size = 13.sp, mono = true, weight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
                                    StatusBadge(text = "BUILT-IN \u00B7 eMMC", color = Yas.Success)
                                }
                                GptLoaderChoice.MANUAL -> {
                                    val picked = state.loaderUri != null
                                    YText(
                                        if (picked) state.loaderName else "No loader selected",
                                        size = 13.sp, mono = true, weight = FontWeight.SemiBold,
                                        modifier = Modifier.weight(1f)
                                    )
                                    YASButton(
                                        if (picked) "Change" else "Choose loader",
                                        onPickLoader,
                                        style = BtnStyle.Secondary,
                                        compact = true,
                                        enabled = !state.isBusy && !state.firehoseReady
                                    )
                                    if (picked && onClearLoader != null) {
                                        YASButton(
                                            "Clear",
                                            onClearLoader,
                                            style = BtnStyle.Secondary,
                                            compact = true,
                                            enabled = !state.isBusy && !state.firehoseReady
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
                val storageSelector: @Composable () -> Unit = {
                    Segmented(
                        options = StorageType.entries,
                        selected = state.selectedStorage,
                        label = { st -> (if (st == StorageType.EMMC) "eMMC" else st.name) + " \u00B7 ${st.sectorSize}B" },
                        enabled = !state.isBusy,
                        onSelect = onStorageSelected
                    )
                }
                if (stackSelectors) {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        loaderField(Modifier.fillMaxWidth())
                        storageSelector()
                    }
                } else {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        loaderField(Modifier.weight(1f))
                        storageSelector()
                    }
                }
            }
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                YASButton(
                    "Read HWID / PK_HASH",
                    onProbeChipInfo,
                    style = BtnStyle.Secondary,
                    enabled = state.usbConnected && !state.firehoseReady && !state.isBusy
                )
                YASButton(
                    "Upload Loader + Read GPT",
                    onRunSaharaAndFirehose,
                    style = BtnStyle.Primary,
                    enabled = state.usbConnected && !state.isBusy &&
                        (state.gptLoaderChoice != GptLoaderChoice.MANUAL || state.loaderUri != null || state.firehoseReady)
                )
                YASButton(
                    "Read GPT (${state.partitions.size})",
                    onReadGpt,
                    style = BtnStyle.Secondary,
                    enabled = state.firehoseReady && !state.isBusy
                )
                StatusBadge(
                    text = if (state.firehoseReady) "FIREHOSE READY" else if (state.usbConnected) "9008 CONNECTED" else "NO 9008 DEVICE",
                    color = if (state.firehoseReady) Yas.Success else if (state.usbConnected) Yas.SkyText else Yas.Idle,
                    pulsing = state.firehoseReady
                )
            }
        }

        PartitionTable(
            state = state,
            onLunFilterSelected = onLunFilterSelected,
            onTogglePartSelection = onTogglePartSelection,
            onSelectAllParts = onSelectAllParts,
            onClearPartSelection = onClearPartSelection,
            onRequestBatchErase = onRequestBatchErase,
            onBackupPartition = onBackupPartition,
            onFlashPartition = onFlashPartition,
            onRequestErasePartition = onRequestErasePartition,
            // weight(1f) alone can be squeezed to 0dp on a phone (short screen + the loader
            // card above taking its natural height) and the partition list would then simply
            // not render. heightIn(min=...) keeps the flexible/proportional sizing but puts a
            // floor under it so the GPT sections are always visible, on any screen size.
            modifier = Modifier.weight(1f).heightIn(min = 220.dp)
        )

        // Device Power & Service -- the 9008-only power controls, moved here from the old
        // top bar so they live in the same tool as the Firehose session they depend on.
        // Color-coded by function: amber = power state, red = destructive service ops.
        YASCard(
            title = "Device Power & Service",
            subtitle = "9008 EDL \u00B7 Firehose \u00B7 FRP \u00B7 Factory"
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                StatusBadge("Firehose", if (state.firehoseReady) Yas.Success else Yas.Idle)
                StatusBadge("GPT", if (state.partitions.isNotEmpty()) Yas.Success else Yas.Idle)
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                YASButton(
                    "Reboot",
                    { onResetDevice("reset") },
                    Modifier.weight(1f),
                    style = BtnStyle.Warning,
                    enabled = !state.isBusy
                )
                YASButton(
                    "Power Off",
                    { onResetDevice("off") },
                    Modifier.weight(1f),
                    style = BtnStyle.DangerSoft,
                    enabled = !state.isBusy
                )
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                YASButton(
                    "Erase FRP (9008)",
                    { showFrpConfirm = true },
                    Modifier.weight(1f),
                    style = BtnStyle.DangerSoft,
                    enabled = state.firehoseReady && !state.isBusy
                )
                YASButton(
                    "Factory Reset (9008)",
                    { showFactoryConfirm = true },
                    Modifier.weight(1f),
                    style = BtnStyle.Danger,
                    enabled = state.firehoseReady && !state.isBusy
                )
            }
        }
    }
}

// Partition-table column floors. v4.4: LUN / SIZE cells are laid out with widthIn(min=...)
// (not fixed width) so at large font scales the text grows the cell instead of being
// hard-clipped -- the weighted NAME / LBA columns absorb the difference. ACTIONS needs a
// true fixed width: three compact buttons measure ~164 dp, so 150 dp clipped "Erase" on
// every screen size; 176 dp fits them with room to spare.
private val LunColWidth = 56.dp
private val SizeColWidth = 84.dp
private val ActionsColWidth = 176.dp

@Composable
private fun PartitionTable(
    state: EdlUiState,
    onLunFilterSelected: (Int) -> Unit,
    onTogglePartSelection: (String) -> Unit,
    onSelectAllParts: (List<String>) -> Unit,
    onClearPartSelection: () -> Unit,
    onRequestBatchErase: () -> Unit,
    onBackupPartition: (PartitionEntry) -> Unit,
    onFlashPartition: (PartitionEntry) -> Unit,
    onRequestErasePartition: (PartitionEntry) -> Unit,
    modifier: Modifier = Modifier
) {
    var query by rememberSaveable { mutableStateOf("") }

    val luns = remember(state.partitions) { state.partitions.map { it.lun }.distinct().sorted() }
    val filtered = remember(state.partitions, state.selectedLunFilter, query) {
        state.partitions.filter { part ->
            val matchesLun = state.selectedLunFilter == -1 || part.lun == state.selectedLunFilter
            val matchesQuery = query.isBlank() || part.name.contains(query, ignoreCase = true)
            matchesLun && matchesQuery
        }
    }
    val allSelected = filtered.isNotEmpty() && filtered.all { it.idKey in state.selectedPartKeys }

    Column(
        modifier = modifier
            .fillMaxWidth()
            .background(Yas.Surface, S8)
            .border(1.dp, Yas.Border, S8)
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(10.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                YASTextField(
                    value = query,
                    onValueChange = { query = it },
                    placeholder = "Search partitions",
                    modifier = Modifier.weight(1f)
                )
                YText("${filtered.size} / ${state.partitions.size}", size = 11.sp, mono = true, color = Yas.Muted)
            }
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                FilterPill("ALL  ${state.partitions.size}", state.selectedLunFilter == -1) { onLunFilterSelected(-1) }
                luns.forEach { lun ->
                    val count = state.partitions.count { it.lun == lun }
                    FilterPill("LUN $lun  $count", state.selectedLunFilter == lun) { onLunFilterSelected(lun) }
                }
            }
        }
        YDivider()

        BoxWithConstraints(modifier = Modifier.weight(1f).fillMaxWidth()) {
            val stacked = maxWidth < 560.dp
            Column(modifier = Modifier.fillMaxSize()) {
                PartitionHeader(
                    stacked = stacked,
                    allSelected = allSelected,
                    enabled = filtered.isNotEmpty() && !state.isBusy,
                    onToggleAll = {
                        if (allSelected) onClearPartSelection()
                        else onSelectAllParts(filtered.map { it.idKey })
                    }
                )
                if (filtered.isEmpty()) {
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxWidth()
                            .padding(16.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        YText(
                            text = if (state.partitions.isEmpty())
                                "No GPT loaded yet."
                            else
                                "No partitions match.",
                            size = 12.sp,
                            color = Yas.Muted,
                            align = TextAlign.Center
                        )
                    }
                } else {
                    LazyColumn(modifier = Modifier.weight(1f).fillMaxWidth()) {
                        itemsIndexed(filtered, key = { _, p -> p.idKey }) { index, part ->
                            PartitionRow(
                                part = part,
                                checked = part.idKey in state.selectedPartKeys,
                                zebra = index % 2 == 1,
                                stacked = stacked,
                                busy = state.isBusy,
                                onToggle = { onTogglePartSelection(part.idKey) },
                                onRead = { onBackupPartition(part) },
                                onWrite = { onFlashPartition(part) },
                                onErase = { onRequestErasePartition(part) }
                            )
                        }
                    }
                }

                if (state.selectedPartKeys.isNotEmpty()) {
                    YDivider()
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .background(Yas.SurfaceHi)
                            .padding(horizontal = 10.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        YText(
                            "${state.selectedPartKeys.size} selected",
                            size = 11.sp,
                            mono = true,
                            weight = FontWeight.SemiBold,
                            color = Yas.SkyText,
                            maxLines = 1
                        )
                        Row(
                            modifier = Modifier
                                .weight(1f)
                                .horizontalScroll(rememberScrollState()),
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            YASButton(
                                "Select All",
                                { onSelectAllParts(filtered.map { it.idKey }) },
                                style = BtnStyle.Secondary,
                                compact = true,
                                enabled = filtered.isNotEmpty() && !state.isBusy
                            )
                            YASButton("Deselect", onClearPartSelection, style = BtnStyle.Secondary, compact = true)
                            YASButton(
                                "Erase Selected (${state.selectedPartKeys.size})",
                                onRequestBatchErase,
                                style = BtnStyle.Danger,
                                compact = true,
                                enabled = !state.isBusy
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun PartitionHeader(stacked: Boolean, allSelected: Boolean, enabled: Boolean, onToggleAll: () -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .background(Yas.SurfaceHi)
            .padding(horizontal = 10.dp, vertical = 7.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Box(modifier = Modifier.width(24.dp)) { YASCheck(allSelected, { onToggleAll() }, enabled) }
        YText("NAME", Modifier.weight(1.2f), size = 10.sp, color = Yas.Muted, weight = FontWeight.Bold, spacing = 1.sp)
        YText("LUN", Modifier.widthIn(min = LunColWidth), size = 10.sp, color = Yas.Muted, weight = FontWeight.Bold, spacing = 1.sp)
        YText("SIZE", Modifier.widthIn(min = SizeColWidth), size = 10.sp, color = Yas.Muted, weight = FontWeight.Bold, spacing = 1.sp)
        if (!stacked) {
            YText("LBA RANGE", Modifier.weight(1.6f), size = 10.sp, color = Yas.Muted, weight = FontWeight.Bold, spacing = 1.sp)
            YText(
                "ACTIONS",
                Modifier.width(ActionsColWidth),
                size = 10.sp,
                color = Yas.Muted,
                weight = FontWeight.Bold,
                spacing = 1.sp,
                align = TextAlign.End
            )
        }
    }
}

@Composable
private fun LunChip(lun: Int) {
    YText(
        text = "LUN $lun",
        size = 10.sp,
        mono = true,
        weight = FontWeight.SemiBold,
        color = Yas.TextSoft,
        maxLines = 1,
        modifier = Modifier
            .background(Yas.SurfaceHi, S6)
            .border(1.dp, Yas.Border, S6)
            .padding(horizontal = 6.dp, vertical = 2.dp)
    )
}

@Composable
private fun PartitionActions(busy: Boolean, onRead: () -> Unit, onWrite: () -> Unit, onErase: () -> Unit) {
    Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        YASButton("Read", onRead, style = BtnStyle.Secondary, compact = true, enabled = !busy)
        YASButton("Write", onWrite, style = BtnStyle.Primary, compact = true, enabled = !busy)
        YASButton("Erase", onErase, style = BtnStyle.DangerSoft, compact = true, enabled = !busy)
    }
}

@Composable
private fun PartitionRow(
    part: PartitionEntry,
    checked: Boolean,
    zebra: Boolean,
    stacked: Boolean,
    busy: Boolean,
    onToggle: () -> Unit,
    onRead: () -> Unit,
    onWrite: () -> Unit,
    onErase: () -> Unit
) {
    val bg = when {
        checked -> Yas.Primary.copy(alpha = 0.14f)
        zebra -> Yas.SurfaceHi.copy(alpha = 0.45f)
        else -> Color.Transparent
    }
    if (!stacked) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .background(bg)
                .clickable(onClick = onToggle)
                .padding(horizontal = 10.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Box(modifier = Modifier.width(24.dp)) { YASCheck(checked, { onToggle() }) }
            YText(
                part.name,
                Modifier.weight(1.2f),
                size = 12.5.sp,
                weight = FontWeight.SemiBold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Box(modifier = Modifier.widthIn(min = LunColWidth)) { LunChip(part.lun) }
            YText(formatSize(part.sizeInBytes), Modifier.widthIn(min = SizeColWidth), size = 11.sp, mono = true, color = Yas.TextSoft, maxLines = 1)
            YText(
                "${part.firstLba} \u2013 ${part.lastLba}",
                Modifier.weight(1.6f),
                size = 10.sp,
                mono = true,
                color = Yas.Muted,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Box(modifier = Modifier.width(ActionsColWidth), contentAlignment = Alignment.CenterEnd) {
                PartitionActions(busy, onRead, onWrite, onErase)
            }
        }
    } else {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .background(bg)
                .clickable(onClick = onToggle)
                .padding(horizontal = 10.dp, vertical = 6.dp),
            verticalArrangement = Arrangement.spacedBy(5.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Box(modifier = Modifier.width(24.dp)) { YASCheck(checked, { onToggle() }) }
                YText(
                    part.name,
                    Modifier.weight(1f),
                    size = 12.5.sp,
                    weight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Box(modifier = Modifier.widthIn(min = LunColWidth)) { LunChip(part.lun) }
                YText(formatSize(part.sizeInBytes), Modifier.widthIn(min = SizeColWidth), size = 11.sp, mono = true, color = Yas.TextSoft, maxLines = 1)
            }
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = 32.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                YText(
                    "LBA ${part.firstLba} \u2013 ${part.lastLba}",
                    Modifier.weight(1f),
                    size = 10.sp,
                    mono = true,
                    color = Yas.Muted,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                PartitionActions(busy, onRead, onWrite, onErase)
            }
        }
    }
}

// =====================================================================================
//  Tab 4 : XML Flasher
// =====================================================================================

@Composable
private fun XmlFlasherTab(
    state: EdlUiState,
    onPickRawProgram: () -> Unit,
    onPickPatchXml: () -> Unit,
    onPickFirmwareDir: () -> Unit,
    onClearRawProgram: (() -> Unit)?,
    onClearPatchXml: (() -> Unit)?,
    onClearFirmwareDir: (() -> Unit)?,
    onFlashFirmwareXml: () -> Unit
) {
    val canFlash = state.firehoseReady && !state.isBusy && state.rawProgramUri != null && state.firmwareDirUri != null

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        YASCard(
            title = "XML Flasher",
            subtitle = "Qualcomm  \u00B7  rawprogram / patch XML",
            trailing = {
                StatusBadge(
                    text = if (state.firehoseReady) "FIREHOSE READY" else "FIREHOSE NOT READY",
                    color = if (state.firehoseReady) Yas.Success else Yas.WarningText,
                    pulsing = state.firehoseReady
                )
            }
        ) {
            if (!state.firehoseReady) {
            }
            FileSelectorField(
                label = "RAWPROGRAM XML",
                value = state.rawProgramName,
                selected = state.rawProgramUri != null,
                onClick = onPickRawProgram,
                enabled = !state.isBusy,
                badge = "REQUIRED",
                badgeColor = Yas.WarningText,
                onClear = onClearRawProgram
            )
            FileSelectorField(
                label = "PATCH XML",
                value = state.patchXmlName,
                selected = state.patchXmlUri != null,
                onClick = onPickPatchXml,
                enabled = !state.isBusy,
                badge = "OPTIONAL",
                badgeColor = Yas.Idle,
                onClear = onClearPatchXml
            )
            FileSelectorField(
                label = "FIRMWARE FOLDER",
                value = state.firmwareDirName,
                selected = state.firmwareDirUri != null,
                onClick = onPickFirmwareDir,
                enabled = !state.isBusy,
                badge = "REQUIRED",
                badgeColor = Yas.WarningText,
                onClear = onClearFirmwareDir
            )
            YDivider()
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                StatusBadge("Firehose", if (state.firehoseReady) Yas.Success else Yas.Idle)
                StatusBadge("rawprogram", if (state.rawProgramUri != null) Yas.Success else Yas.Idle)
                StatusBadge("patch", if (state.patchXmlUri != null) Yas.Success else Yas.Idle)
                StatusBadge("folder", if (state.firmwareDirUri != null) Yas.Success else Yas.Idle)
            }
            YASButton(
                text = "XML Flash",
                onClick = onFlashFirmwareXml,
                modifier = Modifier.fillMaxWidth(),
                style = BtnStyle.Primary,
                enabled = canFlash,
                large = true
            )
        }
    }
}

// =====================================================================================
//  Tab 5 : Samsung Odin
// =====================================================================================

@Composable
private fun OdinSlotRow(
    tag: String,
    placeholder: String,
    name: String,
    uri: Uri?,
    enabled: Boolean,
    onBrowse: () -> Unit,
    onClear: (() -> Unit)?,
    md5: OdinTarFlasher.Md5CheckResult? = null,
    scanning: Boolean = false
) {
    val selected = uri != null
    val size = rememberUriSize(uri)
    Column(modifier = Modifier.fillMaxWidth().padding(vertical = 6.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Box(
                modifier = Modifier
                    // v4.4: min-width instead of fixed -- "USERDATA" hard-clipped inside the
                    // 82 dp box at large font scales; the weighted name column absorbs growth.
                    .widthIn(min = 82.dp)
                    .background(Yas.SurfaceHi, S6)
                    .border(1.dp, if (selected) Yas.Primary.copy(alpha = 0.65f) else Yas.Border, S6)
                    .padding(vertical = 7.dp),
                contentAlignment = Alignment.Center
            ) {
                YText(
                    tag,
                    size = 11.sp,
                    mono = true,
                    weight = FontWeight.Bold,
                    color = if (selected) Yas.Text else Yas.Muted,
                    maxLines = 1
                )
            }
            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(1.dp)) {
                YText(
                    text = if (selected) name.substringAfter(": ", name) else placeholder,
                    size = 12.sp,
                    mono = selected,
                    color = if (selected) Yas.Text else Yas.Muted,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                YText(
                    text = if (selected) (size ?: "\u2014") else "No file selected",
                    size = 10.sp,
                    mono = true,
                    color = Yas.Muted,
                    maxLines = 1
                )
            }
            YASButton("Browse", onBrowse, style = BtnStyle.Secondary, compact = true, enabled = enabled)
            if (selected && onClear != null) {
                YASButton("\u2715", onClear, style = BtnStyle.Ghost, compact = true, enabled = enabled)
            }
        }
        // Visible progress for the background scan (header listing + MD5), so a large AP/CP
        // package doesn't look frozen while it's being read.
        if (selected && scanning) {
            YText(
                text = "Scanning\u2026 listing components" + (if (name.endsWith(".md5", ignoreCase = true)) " and verifying MD5" else ""),
                size = 10.sp,
                mono = true,
                color = Yas.WarningText,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
        // Technical checksum status: real Odin always runs this pass on a .tar.md5 before
        // it will flash it, and hard-aborts the whole operation if it fails.
        if (selected && !scanning && md5 != null && md5.hasTrailer) {
            YText(
                text = if (md5.passed) "MD5: PASS (${md5.computed?.take(10)}\u2026)"
                else "MD5: FAIL -- expected ${md5.expected?.take(10)}\u2026 got ${md5.computed?.take(10)}\u2026",
                size = 10.sp,
                mono = true,
                color = if (md5.passed) Yas.Success else Yas.Danger,
                maxLines = 1,
                // v4.4: ellipsis instead of a hard clip -- a truncated MD5 FAIL reason is
                // exactly the kind of safety message that must stay readable.
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

@Composable
private fun OdinComponentList(
    slot: String,
    entries: List<OdinTarFlasher.PackageEntry>,
    deselected: Set<String>,
    enabled: Boolean,
    onToggleSlot: () -> Unit,
    onToggleEntry: (String) -> Unit
) {
    if (entries.isEmpty()) return
    var expanded by remember(slot, entries.size) { mutableStateOf(true) }
    val selectedCount = entries.count { "$slot|${it.label}" !in deselected }
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(bottom = 8.dp)
            .background(Yas.Bg, S6)
            .border(1.dp, Yas.Border, S6)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .background(Yas.SurfaceHi, S6)
                .clickable { expanded = !expanded }
                .padding(horizontal = 10.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            YASCheck(selectedCount == entries.size, { onToggleSlot() }, enabled = enabled)
            YText(
                "$slot: $selectedCount / ${entries.size} selected",
                size = 11.sp,
                weight = FontWeight.SemiBold,
                color = Yas.TextSoft,
                modifier = Modifier.weight(1f)
            )
            YText(if (expanded) "\u25B2" else "\u25BC", size = 10.sp, color = Yas.Muted)
        }
        if (expanded) {
            entries.forEach { e ->
                val on = "$slot|${e.label}" !in deselected
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable(enabled = enabled) { onToggleEntry(e.label) }
                        .padding(horizontal = 10.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    YASCheck(on, { onToggleEntry(e.label) }, enabled = enabled)
                    Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(1.dp)) {
                        YText(
                            e.label,
                            size = 11.sp,
                            mono = true,
                            color = if (on) Yas.Text else Yas.Muted,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        // Technical PIT-match line: exactly which device partition this file
                        // resolves to (by id), or why it won't be written at all.
                        YText(
                            text = when {
                                e.pitPartitionId == null -> "no PIT match -- will be skipped"
                                e.sizeMismatch -> "PIT id=${e.pitPartitionId} '${e.pitPartitionName}' \u00B7 size mismatch vs ${formatSize(e.pitPartitionSizeBytes)}"
                                else -> "PIT id=${e.pitPartitionId} '${e.pitPartitionName}' \u00B7 ${formatSize(e.pitPartitionSizeBytes)} capacity"
                            },
                            size = 9.sp,
                            mono = true,
                            color = when {
                                e.pitPartitionId == null -> Yas.Muted
                                e.sizeMismatch -> Yas.WarningText
                                else -> Yas.Muted
                            },
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    YText(formatSize(e.size), size = 10.sp, mono = true, color = Yas.Muted, maxLines = 1)
                }
            }
        }
    }
}

@Composable
private fun OdinTab(
    state: EdlUiState,
    onConnectOdinDevice: () -> Unit,
    // v4.1: guided connect overlay for the first (not-yet-connected) connect.
    onConnectWithGuide: (() -> Unit)? = null,
    onPickBlTar: () -> Unit,
    onPickApTar: () -> Unit,
    onPickCpTar: () -> Unit,
    onPickCscTar: () -> Unit,
    onPickUserdataTar: () -> Unit,
    onClearBlTar: (() -> Unit)?,
    onClearApTar: (() -> Unit)?,
    onClearCpTar: (() -> Unit)?,
    onClearCscTar: (() -> Unit)?,
    onClearUserdataTar: (() -> Unit)?,
    onReadOdinDeviceInfo: () -> Unit,
    onRunOdinFlash: () -> Unit,
    onToggleOdinSlot: (String) -> Unit,
    onToggleOdinEntry: (String, String) -> Unit,
    onToggleOdinAutoReboot: (Boolean) -> Unit,
    onExitDownloadMode: () -> Unit,
    onMtpDownloadAt: () -> Unit,
    onPickAutoFirmwareFolder: () -> Unit = {},
    onClearAllOdinSlots: () -> Unit = {}
) {
    val slotUris = listOf(
        "BL" to state.blTarUri, "AP" to state.apTarUri, "CP" to state.cpTarUri,
        "CSC" to state.cscTarUri, "USERDATA" to state.userdataTarUri
    )
    // Something is flashable when a package is loaded and at least one of its components is ticked
    // (a package whose contents could not be listed counts as ticked).
    val anySlot = slotUris.any { (slot, uri) ->
        val entries = state.odinEntries[slot].orEmpty()
        uri != null && (entries.isEmpty() || entries.any { "$slot|${it.label}" !in state.odinDeselected })
    }
    // Same hard-abort real Odin applies: never offer to flash while a loaded package's own
    // checksum has failed.
    val anyMd5Failed = slotUris.any { (slot, uri) -> uri != null && state.odinMd5[slot]?.passed == false }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        YASCard(
            title = "Download Mode",
            subtitle = state.odinDeviceDescription,
            trailing = {
                StatusBadge(
                    text = if (state.odinConnected) "CONNECTED" else "NOT CONNECTED",
                    color = if (state.odinConnected) Yas.Success else Yas.Idle,
                    pulsing = state.odinConnected
                )
            }
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                YASButton(
                    text = if (state.odinConnected) "Reconnect" else "Connect",
                    onClick = onConnectWithGuide ?: onConnectOdinDevice,
                    style = BtnStyle.Primary,
                    enabled = !state.isBusy
                )
                YASButton(
                    text = "MTP \u2192 Download",
                    onClick = onMtpDownloadAt,
                    style = BtnStyle.Warning,
                    enabled = !state.isBusy && !state.odinConnected
                )
                YASButton(
                    text = "Exit Download Mode",
                    onClick = onExitDownloadMode,
                    style = BtnStyle.Secondary,
                    enabled = !state.isBusy
                )
                YASButton(
                    text = "Read Device Info",
                    onClick = onReadOdinDeviceInfo,
                    style = BtnStyle.Secondary,
                    enabled = !state.isBusy
                )
            }
            if (state.odinDeviceInfoText.isNotBlank()) {
                YDivider()
                YText(
                    text = state.odinDeviceInfoText,
                    size = 11.sp,
                    mono = true,
                    color = Yas.TextSoft
                )
            }
        }

        YASCard(
            title = "Firmware slots",
            subtitle = "BL \u2192 AP \u2192 CP \u2192 CSC \u2192 USERDATA",
            trailing = {
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    YASButton(
                        "Auto Firmware Folder",
                        onPickAutoFirmwareFolder,
                        style = BtnStyle.Secondary,
                        compact = true,
                        enabled = !state.isBusy
                    )
                    YASButton(
                        "Clear all",
                        onClearAllOdinSlots,
                        style = BtnStyle.Ghost,
                        compact = true,
                        enabled = !state.isBusy
                    )
                }
            }
        ) {
            Column {
                OdinSlotRow("BL", "Bootloader", state.blTarName, state.blTarUri, !state.isBusy, onPickBlTar, onClearBlTar, state.odinMd5["BL"], "BL" in state.odinScanning)
                OdinComponentList("BL", state.odinEntries["BL"].orEmpty(), state.odinDeselected, !state.isBusy, { onToggleOdinSlot("BL") }, { onToggleOdinEntry("BL", it) })
                YDivider()
                OdinSlotRow("AP", "System / Kernel", state.apTarName, state.apTarUri, !state.isBusy, onPickApTar, onClearApTar, state.odinMd5["AP"], "AP" in state.odinScanning)
                OdinComponentList("AP", state.odinEntries["AP"].orEmpty(), state.odinDeselected, !state.isBusy, { onToggleOdinSlot("AP") }, { onToggleOdinEntry("AP", it) })
                YDivider()
                OdinSlotRow("CP", "Modem", state.cpTarName, state.cpTarUri, !state.isBusy, onPickCpTar, onClearCpTar, state.odinMd5["CP"], "CP" in state.odinScanning)
                OdinComponentList("CP", state.odinEntries["CP"].orEmpty(), state.odinDeselected, !state.isBusy, { onToggleOdinSlot("CP") }, { onToggleOdinEntry("CP", it) })
                YDivider()
                OdinSlotRow("CSC", "CSC", state.cscTarName, state.cscTarUri, !state.isBusy, onPickCscTar, onClearCscTar, state.odinMd5["CSC"], "CSC" in state.odinScanning)
                OdinComponentList("CSC", state.odinEntries["CSC"].orEmpty(), state.odinDeselected, !state.isBusy, { onToggleOdinSlot("CSC") }, { onToggleOdinEntry("CSC", it) })
                YDivider()
                OdinSlotRow(
                    "USERDATA",
                    "userdata",
                    state.userdataTarName,
                    state.userdataTarUri,
                    !state.isBusy,
                    onPickUserdataTar,
                    onClearUserdataTar,
                    state.odinMd5["USERDATA"],
                    "USERDATA" in state.odinScanning
                )
                OdinComponentList("USERDATA", state.odinEntries["USERDATA"].orEmpty(), state.odinDeselected, !state.isBusy, { onToggleOdinSlot("USERDATA") }, { onToggleOdinEntry("USERDATA", it) })
            }
        }

        YASCard(title = "Execution") {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable(enabled = !state.isBusy) { onToggleOdinAutoReboot(!state.odinAutoReboot) },
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                YASCheck(state.odinAutoReboot, onToggleOdinAutoReboot, enabled = !state.isBusy)
                YText("Auto-reboot after the operation", size = 12.sp, color = Yas.TextSoft)
            }
            YASButton(
                text = "Odin Flash",
                onClick = onRunOdinFlash,
                modifier = Modifier.fillMaxWidth(),
                style = BtnStyle.Primary,
                enabled = !state.isBusy && anySlot && !anyMd5Failed,
                large = true
            )
        }
    }
}

// =====================================================================================
//  Tab 1 : T505N (MTP Download + Format by flashing userdata)
// =====================================================================================

@Composable
private fun T505NTab(
    state: EdlUiState,
    onMtpDownloadAt: () -> Unit,
    onFormatT505N: () -> Unit,
    onRunT505NFormatFrp: () -> Unit,
    onRunT505NEraseFrp: () -> Unit,
    onMtpFormatAt: (() -> Unit)? = null,
    onAdbShell: ((String) -> Unit)? = null,
    // v4.2: when supplied, "Remove Knox" opens the YAS-Provisioning QR sheet instead of the
    // plain confirm dialog (the QR + tablet steps + "Enable ADB" button flow).
    onKnoxQr: (() -> Unit)? = null
) {
    var showFormatConfirm by remember { mutableStateOf(false) }
    var showRestoreConfirm by remember { mutableStateOf(false) }
    var showKnoxConfirm by remember { mutableStateOf(false) }
    var showEdlFormatFrpConfirm by remember { mutableStateOf(false) }
    var showEdlEraseFrpConfirm by remember { mutableStateOf(false) }
    if (showEdlFormatFrpConfirm) {
        YASConfirmDialog(
            title = "Format + FRP?",
            message = "Uploads the built-in T505N Firehose loader over EDL (9008), reads the full GPT, then writes misc, FRP and persistent, and reboots. User data will be lost.",
            confirmText = "Format + FRP",
            danger = true,
            risk = "All user data is erased permanently -- do not unplug until the device reboots by itself.",
            onConfirm = {
                showEdlFormatFrpConfirm = false
                onRunT505NFormatFrp()
            },
            onDismiss = { showEdlFormatFrpConfirm = false }
        )
    }
    if (showEdlEraseFrpConfirm) {
        YASConfirmDialog(
            title = "Erase FRP?",
            message = "Uploads the built-in T505N Firehose loader over EDL (9008), reads the full GPT, then writes only FRP and persistent, and reboots.",
            confirmText = "Erase FRP",
            danger = true,
            risk = "Only FRP and persistent are written -- user data is preserved.",
            onConfirm = {
                showEdlEraseFrpConfirm = false
                onRunT505NEraseFrp()
            },
            onDismiss = { showEdlEraseFrpConfirm = false }
        )
    }
    if (showKnoxConfirm) {
        YASConfirmDialog(
            title = "Remove Knox?",
            message = "Reads the device info (model, Android version, bootloader, baseband), then disables AND uninstalls every Knox / MDM / diagnostic package on the device over ADB (container, Secure Folder, licensing, attestation, enterprise routing, container agent/push/zero-touch, network filter, VPN, OMA-DM/FOTA sync agents), skips the setup wizard, then reboots. On some carrier/lease units disabling Knox packages can trip the device's own anti-tamper lock. Needs normal Android with USB debugging on.",
            confirmText = "Remove Knox",
            danger = true,
            risk = "On company/lease devices the \"Device Services was uninstalled without authorisation\" lock can trigger -- unlocking goes back to the company/Samsung.",
            onConfirm = {
                showKnoxConfirm = false
                onAdbShell?.invoke(T505N_KNOX_ADB_COMMAND)
            },
            onDismiss = { showKnoxConfirm = false }
        )
    }
    if (showRestoreConfirm) {
        YASConfirmDialog(
            title = "Restore Storage?",
            message = "Restore Storage formats the phone (MTP mode) and reboots it, so userdata is rebuilt at its full size. ALL USER DATA IS ERASED. FRP / Samsung account lock is not removed.",
            confirmText = "Restore Now",
            danger = true,
            risk = "All user data is erased -- Samsung account / FRP is NOT removed.",
            onConfirm = {
                showRestoreConfirm = false
                onMtpFormatAt?.invoke()
            },
            onDismiss = { showRestoreConfirm = false }
        )
    }
    if (showFormatConfirm) {
        YASConfirmDialog(
            title = "Format T505N?",
            message = "You will be asked to choose the userdata file. Only userdata is flashed to the tablet in Download Mode, then it reboots. All user data will be erased. FRP / Samsung account lock is not removed by this.",
            confirmText = "Choose file & Format",
            danger = true,
            risk = "All user data is erased -- FRP / Samsung account is NOT removed.",
            onConfirm = {
                showFormatConfirm = false
                onFormatT505N()
            },
            onDismiss = { showFormatConfirm = false }
        )
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        YASCard(
            title = "T505N",
            subtitle = state.odinDeviceDescription,
            trailing = {
                StatusBadge(
                    text = if (state.odinConnected) "DOWNLOAD MODE" else "NOT CONNECTED",
                    color = if (state.odinConnected) Yas.Success else Yas.Idle,
                    pulsing = state.odinConnected
                )
            }
        ) {
            // ---- 1. Download Mode ----
            SectionLabel("1  \u00B7  DOWNLOAD MODE")
            YASButton(
                text = "MTP Download",
                onClick = onMtpDownloadAt,
                modifier = Modifier.fillMaxWidth(),
                style = BtnStyle.Warning,
                enabled = !state.isBusy && !state.odinConnected,
                large = true
            )

            // ---- 2. Format ----
            YDivider()
            SectionLabel("2  \u00B7  FORMAT")
            YASButton(
                text = "Format",
                onClick = { showFormatConfirm = true },
                modifier = Modifier.fillMaxWidth(),
                style = BtnStyle.Danger,
                enabled = !state.isBusy,
                large = true
            )

            // ---- 3. Restore Storage ----
            if (onMtpFormatAt != null) {
                YDivider()
                SectionLabel("3  \u00B7  RESTORE STORAGE")
                YASButton(
                    text = "Restore Storage",
                    onClick = { showRestoreConfirm = true },
                    modifier = Modifier.fillMaxWidth(),
                    style = BtnStyle.Danger,
                    enabled = !state.isBusy && !state.odinConnected && !state.usbConnected,
                    large = true
                )
            }

            // ---- 4. Remove Knox ----
            if (onAdbShell != null) {
                YDivider()
                SectionLabel("4  \u00B7  KNOX")
                YASButton(
                    text = "Remove Knox  [${knoxPmCount(T505N_KNOX_ADB_COMMAND)}]",
                    onClick = onKnoxQr ?: { showKnoxConfirm = true },
                    modifier = Modifier.fillMaxWidth(),
                    style = BtnStyle.Danger,
                    enabled = !state.isBusy,
                    large = true
                )
            }
        }

        YASCard(
            title = "EDL 9008 Service",
            subtitle = "SM-T505N  \u00B7  Firehose (built-in loader, eMMC)",
            trailing = {
                StatusBadge(
                    text = if (state.t505nFirmwareReady) "FIRMWARE READY" else "FIRMWARE CHECK",
                    color = if (state.t505nFirmwareReady) Yas.Success else Yas.WarningText
                )
            }
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                StatusBadge("9008 port", if (state.usbConnected) Yas.Success else Yas.Idle)
                StatusBadge("Firehose", if (state.firehoseReady) Yas.Success else Yas.Idle)
                StatusBadge(
                    if (state.partitions.isEmpty()) "GPT" else "GPT  ${state.partitions.size}",
                    if (state.partitions.isNotEmpty()) Yas.Success else Yas.Idle
                )
                StatusBadge("Firmware", if (state.t505nFirmwareReady) Yas.Success else Yas.Idle)
            }
            YASButton(
                text = "Format + FRP",
                onClick = { showEdlFormatFrpConfirm = true },
                modifier = Modifier.fillMaxWidth(),
                style = BtnStyle.Primary,
                enabled = !state.isBusy,
                large = true
            )
            YASButton(
                text = "Erase FRP",
                onClick = { showEdlEraseFrpConfirm = true },
                modifier = Modifier.fillMaxWidth(),
                style = BtnStyle.DangerSoft,
                enabled = !state.isBusy,
                large = true
            )
        }
    }
}

// =====================================================================================
//  Tab 6 : MTP / ADB utilities
// =====================================================================================

/** Rows whose value the operator is most likely to need are drawn a little stronger. */
private fun isKeyInfoRow(key: String): Boolean =
    key.startsWith("IMEI", ignoreCase = true) || key.startsWith("Serial", ignoreCase = true) ||
        key.equals("Model", ignoreCase = true)

@Composable
private fun InfoGrid(text: String) {
    val context = LocalContext.current
    val groups = remember(text) { groupInfo(text) }
    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        groups.forEach { group ->
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(S6)
                    .background(Yas.Bg)
                    .border(1.dp, Yas.Border, S6)
            ) {
                if (group.title != null) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .background(Yas.SurfaceHi)
                            .padding(horizontal = 10.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Box(
                            Modifier
                                .width(3.dp)
                                .height(12.dp)
                                .background(Yas.Primary, RoundedCornerShape(2.dp))
                        )
                        Spacer(Modifier.width(8.dp))
                        YText(
                            text = group.title.uppercase(),
                            size = 10.sp,
                            color = Yas.SkyText,
                            weight = FontWeight.Bold,
                            spacing = 1.sp,
                            modifier = Modifier.weight(1f)
                        )
                        YText("${group.fieldCount}", size = 9.sp, mono = true, color = Yas.Muted)
                    }
                    YDivider()
                }
                group.items.forEachIndexed { i, item ->
                    if (i > 0) YDivider(Modifier.alpha(0.55f))
                    when (item) {
                        is InfoItem.Field -> {
                            val strong = isKeyInfoRow(item.key)
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable(role = Role.Button) { copyToClipboard(context, item.key, item.value) }
                                    .padding(horizontal = 10.dp, vertical = 7.dp),
                                horizontalArrangement = Arrangement.spacedBy(10.dp),
                                verticalAlignment = Alignment.Top
                            ) {
                                YText(
                                    item.key,
                                    size = 11.sp,
                                    color = Yas.Muted,
                                    weight = FontWeight.Medium,
                                    modifier = Modifier.width(112.dp)
                                )
                                YText(
                                    item.value,
                                    size = 11.sp,
                                    mono = true,
                                    color = if (strong) Yas.SkyText else Yas.Text,
                                    weight = if (strong) FontWeight.SemiBold else FontWeight.Normal,
                                    modifier = Modifier.weight(1f)
                                )
                            }
                        }
                        is InfoItem.Note -> YText(
                            text = item.text,
                            size = 11.sp,
                            color = Yas.TextSoft,
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 10.dp, vertical = 7.dp)
                        )
                        is InfoItem.Section -> Unit
                    }
                }
            }
        }
    }
}

@Composable
private fun InfoGridCard(title: String, subtitle: String, text: String) {
    val context = LocalContext.current
    val groups = remember(text) { groupInfo(text) }
    val total = groups.sumOf { it.fieldCount }
    // "Copy all" copies exactly what is on screen (unreadable rows already removed).
    val cleanText = remember(groups) {
        groups.joinToString("\n\n") { g ->
            (if (g.title != null) "[${g.title}]\n" else "") + g.items.joinToString("\n") { item ->
                when (item) {
                    is InfoItem.Field -> "${item.key}: ${item.value}"
                    is InfoItem.Note -> item.text
                    is InfoItem.Section -> ""
                }
            }
        }
    }
    YASCard(
        title = title,
        subtitle = subtitle.ifBlank { "$total fields \u00B7 tap a row to copy it" },
        trailing = {
            YASButton(
                "Copy all",
                { copyToClipboard(context, title, cleanText) },
                style = BtnStyle.Ghost,
                compact = true
            )
        }
    ) {
        InfoGrid(text)
    }
}

// Default page opened by the "Open Browser" button when the URL field is left empty.
private const val DEFAULT_BROWSER_URL = "https://www.youtube.com"

// Removes Factory Reset Protection over plain ADB: disables the Google account / Setup Wizard
// check that is what actually puts up the FRP lock screen after a reset, and marks setup as
// already completed so that check never runs again. Unlike the existing "Erase FRP" (Read GPT
// tab) and T509 "Format+FRP" buttons -- which erase a raw frp/config/persistent partition over
// Qualcomm Firehose or Unisoc FDL and so only work on those chipsets -- this is pure pm/settings
// over the ADB protocol, so it works the same on any chipset (Qualcomm, Samsung Exynos such as
// the T505N, Unisoc). It must be run from a normal Android session with USB debugging already
// authorized, BEFORE the device is factory reset -- it cannot reach a device that is already
// sitting on the FRP/Google-account lock screen, since that screen has no ADB access to begin
// with (this is a removal done ahead of time, not an unlock of an already-locked screen).
private val REMOVE_FRP_COMMAND = """
    pm disable-user --user 0 com.google.android.gsf.login;
    pm disable-user --user 0 com.google.android.setupwizard;
    pm disable-user --user 0 com.google.android.gms.setup;
    pm disable-user --user 0 com.google.android.backuptransport;
    settings put secure user_setup_complete 1;
    settings put global device_provisioned 1;
    settings put secure skip_first_use_hints 1
""".trimIndent().replace("\n", " ")

@Composable
private fun AdbMtpTab(
    state: EdlUiState,
    onReadMtpInfo: () -> Unit,
    onMtpRebootAt: () -> Unit,
    onMtpDownloadAt: () -> Unit,
    onReadAdbInfo: () -> Unit,
    onAdbReboot: (String, String) -> Unit,
    onAdbShell: (String) -> Unit,
    onChangeSerial: (() -> Unit)? = null,
    onChangeCsc: (() -> Unit)? = null,
    onSubmitPrompt: ((String) -> Unit)? = null,
    onCancelPrompt: (() -> Unit)? = null,
    onShowInfoPopup: ((String) -> Unit)? = null,
    onMtpFormatAt: (() -> Unit)? = null,
    // v4.5: KNOX shortcuts inside the ADB card. onRemoveKnoxDns runs the X216B script
    // (private DNS + Knox disable + setup-wizard skip + reboot); onKnoxQrT505n opens the
    // same YAS-Provisioning QR sheet the T505N tab uses (Device Owner enrollment ->
    // setup wizard skipped + ADB enabled), then runs the full T505N checklist.
    onRemoveKnoxDns: (() -> Unit)? = null,
    onKnoxQrT505n: (() -> Unit)? = null,
    // v4.9.5: X216B's own Alliance Shield QR flow (KnoxQrTarget.X216B) -- distinct QR image
    // from T505N/T509's, same Device-Owner-provisioning -> Remove-Knox pattern.
    onKnoxQrX216b: (() -> Unit)? = null
) {
    val context = LocalContext.current
    var showFormatMtpConfirm by remember { mutableStateOf(false) }
    var showKnoxDnsConfirm by remember { mutableStateOf(false) }
    var shellCmd by remember { mutableStateOf("") }
    var showSerialConfirm by remember { mutableStateOf(false) }
    var showCscConfirm by remember { mutableStateOf(false) }
    var showRemoveFrpConfirm by remember { mutableStateOf(false) }

    if (showRemoveFrpConfirm) {
        YASConfirmDialog(
            title = "Remove FRP?",
            message = "Disables the Google account / Setup Wizard FRP check over ADB and marks setup already completed, so a later factory reset won't show the FRP lock screen. Pure ADB protocol -- works on any chipset (Qualcomm, Exynos, Unisoc). Must be run now, while USB debugging is authorized, BEFORE the reset -- it cannot reach a device already stuck on the FRP lock screen.",
            confirmText = "Remove FRP",
            danger = true,
            risk = "Run it BEFORE the reset with USB debugging on -- it cannot fix an FRP screen that is already showing.",
            onConfirm = {
                showRemoveFrpConfirm = false
                onAdbShell(REMOVE_FRP_COMMAND)
            },
            onDismiss = { showRemoveFrpConfirm = false }
        )
    }
    if (showKnoxDnsConfirm) {
        YASConfirmDialog(
            title = "Remove Knox (ADB)?",
            message = "Runs the X216B Remove-Knox script over ADB: sets a private DNS (NextDNS), disables the Knox container/feature packages, skips the setup wizard, then reboots. Needs normal Android with USB debugging on.",
            confirmText = "Remove Knox (ADB)",
            danger = true,
            risk = "If the device is tied to a company/lease service, disabling Knox agents can trigger the anti-tamper lock -- unlocking goes back to the company/Samsung.",
            onConfirm = {
                showKnoxDnsConfirm = false
                onRemoveKnoxDns?.invoke()
            },
            onDismiss = { showKnoxDnsConfirm = false }
        )
    }
    if (showFormatMtpConfirm) {
        YASConfirmDialog(
            title = "Format MTP?",
            message = "Formats the phone (MTP mode) and reboots it, so userdata is rebuilt at its full size. ALL USER DATA IS ERASED. FRP / Samsung account lock is not removed.",
            confirmText = "Format Now",
            danger = true,
            risk = "All user data is erased -- Samsung account / FRP is NOT removed.",
            onConfirm = {
                showFormatMtpConfirm = false
                onMtpFormatAt?.invoke()
            },
            onDismiss = { showFormatMtpConfirm = false }
        )
    }
    if (showSerialConfirm) {
        YASConfirmDialog(
            title = "Change Serial?",
            message = "Reads the device's current serial in the background (quick, not a full info read), then asks you for the new 11-character serial. The phone reboots normally once it's written.",
            confirmText = "Start",
            danger = true,
            risk = "Changing the serial is permanent -- double-check the new value (11 characters) before writing.",
            onConfirm = {
                showSerialConfirm = false
                onChangeSerial?.invoke()
            },
            onDismiss = { showSerialConfirm = false }
        )
    }
    if (showCscConfirm) {
        YASConfirmDialog(
            title = "Change CSC?",
            message = "Reads the device's current Sales Code in the background (quick, not a full info read), then asks you for the new 3-letter CSC. The phone reboots once it's written so the new region settings take effect.",
            confirmText = "Start",
            danger = true,
            risk = "The new code changes region settings after the reboot -- double-check the 3 letters.",
            onConfirm = {
                showCscConfirm = false
                onChangeCsc?.invoke()
            },
            onDismiss = { showCscConfirm = false }
        )
    }
    val sendShell: () -> Unit = {
        if (!state.isBusy && shellCmd.isNotBlank()) onAdbShell(shellCmd)
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        // ------------------------------- MTP -------------------------------
        YASCard(
            title = "MTP",
            subtitle = "File Transfer mode \u00B7 no USB debugging needed",
            trailing = {
                StatusBadge(
                    text = if (state.mtpInfoText.isNotBlank()) "INFO READ" else "MODEM PORT",
                    color = if (state.mtpInfoText.isNotBlank()) Yas.Success else Yas.Idle
                )
            }
        ) {
            SectionLabel("DEVICE")
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                YASButton("Read Info", onReadMtpInfo, Modifier.weight(1f), style = BtnStyle.Primary, enabled = !state.isBusy, large = true)
                YASButton("Open Browser", { onShowInfoPopup?.invoke(DEFAULT_BROWSER_URL) }, Modifier.weight(1f), style = BtnStyle.Secondary, enabled = !state.isBusy && onShowInfoPopup != null, large = true)
            }

            YDivider()
            SectionLabel("MODE")
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                YASButton("Download Mode", onMtpDownloadAt, Modifier.weight(1f), style = BtnStyle.Secondary, enabled = !state.isBusy, large = true)
                YASButton("Reboot", onMtpRebootAt, Modifier.weight(1f), style = BtnStyle.Warning, enabled = !state.isBusy, large = true)
            }

            if (onMtpFormatAt != null) {
                YDivider()
                SectionLabel("FORMAT")
                YASButton(
                    "FORMAT MTP",
                    { showFormatMtpConfirm = true },
                    Modifier.fillMaxWidth(),
                    style = BtnStyle.Danger,
                    enabled = !state.isBusy && !state.odinConnected && !state.usbConnected,
                    large = true
                )
            }

            if (onChangeSerial != null) {
                YDivider()
                SectionLabel("CHANGE SERIAL (SAMSUNG)")
                YASButton(
                    "Change Serial",
                    { showSerialConfirm = true },
                    Modifier.fillMaxWidth(),
                    style = BtnStyle.Danger,
                    enabled = !state.isBusy,
                    large = true
                )
            }

            if (onChangeCsc != null) {
                YDivider()
                SectionLabel("CHANGE CSC (SALES CODE)")
                YASButton(
                    "Change CSC",
                    { showCscConfirm = true },
                    Modifier.fillMaxWidth(),
                    style = BtnStyle.Danger,
                    enabled = !state.isBusy,
                    large = true
                )
            }
        }

        // ------------------------------- ADB -------------------------------
        YASCard(
            title = "ADB",
            subtitle = "USB debugging must be on and authorized",
            trailing = {
                StatusBadge(
                    text = if (state.adbConnected) "ADB" else "IDLE",
                    color = if (state.adbConnected) Yas.Success else Yas.Idle,
                    pulsing = state.adbConnected
                )
            }
        ) {
            SectionLabel("DEVICE")
            YASButton("Read Info", onReadAdbInfo, Modifier.fillMaxWidth(), style = BtnStyle.Primary, enabled = !state.isBusy, large = true)

            YDivider()
            SectionLabel("REBOOT TO")
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                YASButton("Download", { onAdbReboot("download", "Download Mode") }, Modifier.weight(1f), style = BtnStyle.Secondary, enabled = !state.isBusy, large = true)
                YASButton("Recovery", { onAdbReboot("recovery", "Recovery") }, Modifier.weight(1f), style = BtnStyle.Secondary, enabled = !state.isBusy, large = true)
                YASButton("Reboot", { onAdbReboot("", "Normal Reboot") }, Modifier.weight(1f), style = BtnStyle.Warning, enabled = !state.isBusy, large = true)
            }

            YDivider()
            SectionLabel("FRP")
            YASButton(
                "Remove FRP",
                { showRemoveFrpConfirm = true },
                modifier = Modifier.fillMaxWidth(),
                style = BtnStyle.Danger,
                enabled = !state.isBusy,
                large = true
            )

            // v4.5: KNOX — same Remove-Knox engine as the device tabs (60 s connect wait,
            // per-package log lines, anti-tamper guard). "Remove Knox (ADB)" = the X216B
            // script including the private DNS step; "(QR)" = the T505N provisioning-QR
            // flow (Device Owner enrollment -> setup wizard skipped, ADB enabled) then the
            // full checklist.
            if (onRemoveKnoxDns != null) {
                YDivider()
                SectionLabel("KNOX")
                YASButton(
                    "Remove Knox (ADB)  [${knoxPmCount(X216B_ADB_COMMAND)}]",
                    { showKnoxDnsConfirm = true },
                    modifier = Modifier.fillMaxWidth(),
                    style = BtnStyle.Danger,
                    enabled = !state.isBusy,
                    large = true
                )
                if (onKnoxQrT505n != null) {
                    YASButton(
                        "Remove Knox (QR) — T505N/T509",
                        { onKnoxQrT505n?.invoke() },
                        modifier = Modifier.fillMaxWidth(),
                        style = BtnStyle.Danger,
                        enabled = !state.isBusy,
                        large = true
                    )
                }
                if (onKnoxQrX216b != null) {
                    YASButton(
                        "Remove Knox (QR) — Alliance Shield",
                        { onKnoxQrX216b?.invoke() },
                        modifier = Modifier.fillMaxWidth(),
                        style = BtnStyle.Danger,
                        enabled = !state.isBusy,
                        large = true
                    )
                }
            }
        }

        YASCard(
            title = "ADB Shell",
            trailing = {
                StatusBadge(
                    text = if (state.adbConnected) "ADB" else "IDLE",
                    color = if (state.adbConnected) Yas.Success else Yas.Idle,
                    pulsing = state.adbConnected
                )
            }
        ) {
            val outScroll = rememberScrollState()
            LaunchedEffect(state.adbShellOutput) { outScroll.animateScrollTo(outScroll.maxValue) }
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 120.dp, max = 260.dp)
                    .background(Yas.Terminal, S6)
                    .border(1.dp, Yas.Border, S6)
            ) {
                SelectionContainer {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .verticalScroll(outScroll)
                            .padding(8.dp)
                    ) {
                        if (state.adbShellOutput.isBlank()) {
                            YText("Output appears here", size = 11.sp, mono = true, color = Yas.Muted)
                        } else {
                            state.adbShellOutput.lines().forEach { l ->
                                YText(
                                    text = l,
                                    size = 11.sp,
                                    mono = true,
                                    color = if (l.startsWith("\$ ")) Yas.SkyText else Yas.TextSoft
                                )
                            }
                        }
                    }
                }
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                YASTextField(
                    value = shellCmd,
                    onValueChange = { shellCmd = it },
                    placeholder = "Command",
                    modifier = Modifier.weight(1f),
                    mono = true,
                    leading = "\$",
                    imeAction = ImeAction.Send,
                    onSubmit = sendShell
                )
                YASButton("Send", sendShell, style = BtnStyle.Primary, enabled = !state.isBusy && shellCmd.isNotBlank())
                YASButton(
                    "Copy",
                    { copyToClipboard(context, "ADB output", state.adbShellOutput) },
                    style = BtnStyle.Secondary,
                    enabled = state.adbShellOutput.isNotBlank()
                )
            }
        }

        if (state.mtpInfoText.isNotBlank()) {
            InfoGridCard("MTP info", "", state.mtpInfoText)
        }
        if (state.adbInfoText.isNotBlank()) {
            InfoGridCard("ADB info", "", state.adbInfoText)
        }
    }
}

// =====================================================================================
//  Tab : Guide (help / explanation)
//
//  Body mini-format (one item per line):
//    "## text"  -> sub heading
//    "1. text"  -> numbered step (number badge on the right)
//    "• text"   -> bullet
//    "! text"   -> warning / important note
//    ""         -> small gap
//    otherwise  -> normal paragraph
// =====================================================================================

private data class ExplainSection(val title: String, val body: String)
private data class ExplainQA(val q: String, val a: String)

private val EXPLAIN_INTRO = """
YAS SOFTWARE بيشتغل من موبايل أندرويد واحد وبيتحكم في الجهاز الهدف بكابل واحد:
أجهزة Samsung Qualcomm (X216B / T505N)، وUnisoc (T509)، وMediaTek (X135G / Galaxy Tab A11).
## قراءة معلومات الجهاز
1. أوصّل الجهاز -- التطبيق بيقرا الموديل وSN وIMEI والفيرموير تلقائيًا من غير ما تدوس حاجة.
2. المعلومات بتفضل ظاهرة في لوحة DEVICE IDENTITY حتى بعد فصل الكابل (شارة SAVED = آخر قراءة محفوظة).
3. لو أندرويد سألك "فتح YAS SOFTWARE عند توصيل جهاز USB ده؟" اختار التطبيق وفعّل Always.
## إزاي تستخدم الشرح ده
1. جهازك Qualcomm؟ اقرا قسم "EDL" مرة واحدة.
2. بعدها افتح قسم "خطوات كاملة" الخاص بجهازك واتبع الخطوات بالترتيب.
3. كل زرار موضح في "شرح الأزرار حسب التبويب" -- استخدم خانة البحث فوق باسم الزرار بالظبط.
! التطبيق بيشتغل على الموبايل الأندرويد بتاعك، والجهاز الهدف بيتوصل بالموبايل ده (كابل OTG لوضع EDL).
""".trimIndent()

private val EXPLAIN_EDL = ExplainSection(
    title = "EDL: إيه هو وإزاي تدخله بالكابل المعدل؟",
    body = """
## إيه هو EDL؟
EDL (Emergency Download Mode) هو وضع صيانة جوه شريحة Qualcomm نفسها، أقل مستوى من الأندرويد والبووتلودر. لما الجهاز يدخله بيظهر باسم "Qualcomm HS-USB QDLoader 9008" (اختصارًا 9008)، والتطبيق يقدر يقرا ويكتب على الذاكرة مباشرة.

## امتى تحتاجه؟
• الجهاز مش بيفتح (بوت لووب، شاشة سودة، أو مقفول FRP).
• عايز Wipe & Write كامل (تبويب X216B).
• عايز تقرا GPT أو تكتب/تمسح partitions (تبويب Read GPT).

## أولًا: تجهيز الكابل المعدل (مرة واحدة بس)
1. خد كابل USB قديم تقدر تضحي بيه، ويكون كابل بيانات (مش كابل شحن بس).
2. شيل الغلاف الخارجي للكابل بحرص من غير ما تقطع الأسلاك اللي جواه.
3. هتلاقي جواه 4 أسلاك: أحمر، أسود، أخضر، أبيض.
4. شيل العزل من طرف السلك الأخضر وطرف السلك الأسود لحد ما النحاس يظهر.
5. وصّل النحاس بتاع الأخضر بالنحاس بتاع الأسود (لفّهم على بعض أو لحّمهم).
6. اعزل التوصيلة بشريط لاصق، وخلي الأحمر والأبيض بعيد عنها ومتلمسهمش.
! ألوان الأسلاك في الغالب بالشكل ده، لكن في كابلات قليلة بتختلف. لو الطريقة مجابتش نتيجة، جرّب كابل تاني.

## ثانيًا: الدخول في EDL
1. افصل التابلت من أي كابل أو شاحن، واعمل له إيقاف تشغيل كامل (Power Off) واستنى لحد ما الشاشة تطفي خالص.
2. وصّل الكابل المعدل في الاتنين مع بعض من الأول: طرفه في الـ OTG (على الموبايل اللي عليه التطبيق)، وطرفه التاني في التابلت.
3. دوس بسرعة على زرار Volume Up و Volume Down مع بعض، وكرر الضغط حوالي 15 مرة.
4. بعد كده شيل الكابل المعدل من الـ OTG ومن التابلت.
5. وصّل كابل بيانات سليم (شغال عادي) مكان الكابل المعدل -- والتطبيق المفروض يقرا الجهاز على طول.
6. لو ظهرت على شاشة التابلت علامة شحن (أيقونة بطارية) وانت لسه بتوصّل الكابل المعدل، شيله وقرّبه تاني؛ لو اتكررت، ممكن تكون المشكلة في الكابل المعدل نفسه وتحتاج تجرب كابل تاني.
7. لو الجهاز ظهر في التطبيق على إنه 9008، يبقى دخل EDL بنجاح وتقدر تكمل من غير ما تفصل أي كابل.
8. لو مظهرش، اعمل الخطوات من 1 لـ 7 تاني من الأول، وزوّد عدد مرات الضغط على أزرار الصوت.
9. بعد ما يظهر 9008، افتح تبويب X216B أو Read GPT حسب اللي محتاجه.
""".trimIndent()
)

private val EXPLAIN_SECTIONS: List<ExplainSection> = listOf(
    ExplainSection(
        title = "لوحة معلومات الجهاز وقراءة الـ IMEI (DEVICE IDENTITY)",
        body = """
## القراءة التلقائية عند التوصيل
1. أوصّل الجهاز في وضع MTP (أو أي وضع فيه منفذ مودم) والمعلومات بتتقرا تلقائيًا.
2. في وضع ADB (USB Debugging) القراءة التلقائية بتشتغل برضه عن طريق ADB.
3. "Read Info" محتاجها بس لو عايز قراءة يدوية جديدة.

## المعلومات بتفضل محفوظة
• فصل الكابل أو إعادة تشغيل الجهاز أو تغيير وضع USB مش بيمسح المعلومات المقروءة.
• لو مفيش جهاز متوصل، اللوحة بتعرض شارة "SAVED · وقت آخر قراءة" -- يعني اللي قدامك آخر قراءة محفوظة، مش اتصال شغال.
• صف "Last read" جوه اللوحة بيوريك توقيت آخر قراءة بالظبط.

## قراءة الـ IMEI
• المصدر الأساسي دايمًا منفذ المودم (AT) -- كل المعلومات (الموديل، السيريال، الفيرموير...) بتتقرا منه، مش من ADB.
• الـ IMEI بس له استثناء: لو منفذ المودم مش موجود أو رد من غير IMEI، والجهاز شغال عليه USB Debugging، التطبيق بيحاول ياخد الـ IMEI (مش أي حاجة تانية) عن طريق ADB.
• القراءة التلقائية عند التوصيل بتستنى على إذن ADB "Allow USB debugging?" لثواني معدودة بس (مش أكتر) -- عشان القراءة التلقائية ميّقفش التطبيق كله مستني دقيقة كاملة. لو الجهاز شريحتين بيظهروا: IMEI 1 و IMEI 2.
• لو فاتك تدوس "Allow" في الوقت القصير ده، دوس "Read Info" تاني يدويًا: بيستنى وقت أطول (زي زرار "Read ADB Info" بالظبط) عشان يدّيك وقت كافي تدوس Allow.
• أي خانة الجهاز ملهاش قيمة ليها (أو القراءة ما جابتهاش) بتتشال من اللوحة خالص -- مفيش خانات فاضية ولا "Unavailable". لو الـ IMEI مش موجود: اتأكد إن وضع USB فيه MODEM (على سامسونج: اتصل بـ *#0808# واختار وضع فيه MODEM) ودوس "Read Info" تاني. سبب الرسالة بيتكتب في الكونسول.
• الفيرموير بيظهر في صفوف منفصلة جوه اللوحة (AP / Bootloader / Baseband / CSC / Android / Security Patch)، وكل صف ليه زرار نسخ.
""".trimIndent()
    ),
    ExplainSection(
        title = "الشريط العلوي (Re-scan USB / الدليل)",
        body = """
الشريط العلوي في كل التبويبات فيه زرارين بس:

## "Re-scan USB"
بيلقط أي جهاز اتوصّل جديد (9008 / Download Mode / BROM / MTP / ADB) من غير ما تفصل الكابل. مؤشر الجهاز المتصل بيظهر جنب اللوجو -- أخضر وبيلمع لما يكون فيه اتصال شغال.

## زرار "الدليل"
بيفتح دليل توصيل مخصوص لكل تبويب: خطوات التوصيل بالرسم المتحرك والتحذيرات الخاصة بالجهاز اللي انت واقف عليه.

## "Reboot" و"Power Off" و"Erase FRP" و"Factory Reset"
الأزرار دي اتنقلت كلها لتبويب Read GPT في كارت "Device Power & Service" -- كلها بتشتغل في وضع EDL (9008) بس. "Reboot" و"Power Off" بيبعتوا أمر الطاقة عن طريق بروتوكول EDL، و"Erase FRP" و"Factory Reset" متعطلين (رمادي) لحد ما Firehose يبقى READY وجدول الأقسام يكون مقروء.
• "Erase FRP": بتتشال حماية حساب جوجل (FRP) بس، من غير ما يتمسح الباقي.
• "Factory Reset": الجهاز بيترجع لإعدادات المصنع وبتتمسح كل بياناته.
""".trimIndent()
    ),
    ExplainSection(
        title = "تبويب X216B",
        body = """
## "Format + FRP + MDM"
النتيجة: الجهاز بيترجع لإعدادات المصنع بالكامل، وبتتشال حماية حساب جوجل (FRP) وأي قفل إدارة أجهزة (MDM) كان شغال عليه. الجهاز لازم يكون في EDL (9008) قبل ما تضغطه، والعملية بتاخد شوية دقايق واللوج بيوضح التقدم.
لو كتابة أي قسم فشلت بالطريقة الأساسية (مثلًا الانترنت قطع أو السيرفر رفض)، الأداة بتجرّب لوحدها طريقة تنظيف بديلة آمنة لنفس القسم وتكمل العملية عادي.

## "X216B Remove KNOX"
النتيجة: شاشة الإعداد الأولي بتتخطى، وتنبيهات/قيود Knox بتختفي، وبعدها الجهاز بيعمل reboot لوحده. محتاج الجهاز يكون شغال أندرويد عادي و USB Debugging مفعّل.
الزرار مبيلمسش "Device Services (kgclient)" ولا أي باكدج إدارة أجهزة شغال -- عشان قفل حماية التلاعب (8133) ميشغّلش أبدًا من الزرار ده. الجواب الكامل عن القفل ده موجود في قسم "أسئلة شائعة".
""".trimIndent()
    ),
    ExplainSection(
        title = "تبويب X135G (MTK BROM / Preloader -- Galaxy Tab A11 / SM-X135G)",
        body = """
التبويب ده مخصوص لأجهزة MTK (منها Samsung Galaxy Tab A11 / SM-X135G اللي شريحتها MediaTek Helio G99)، وبيشتغل في وضع Preloader أو وضع BROM بنفس بروتوكول mtkclient.

## تجهيز الجهاز والاتصال
1. اقفل الجهاز تمامًا (شاشة مطفية خالص) وأوصل الكابل: هيشتغل في وضع Preloader لوحده من غير أزرار.
2. افتح تبويب X135G واضغط "Connect (Preloader)" -- التطبيق بيعمل handshake وبيقري HW code وحالة الحماية، وبرفع الـ DA ويقرا جدول الأقسام كامل.
3. لو الجهاز طلب مصادقة DAA: اختار ملف الـ Auth بتاع الجهاز من فوق قبل الاتصال.
4. لو الجهاز شغال بحماية SLA/DAA: فعّل "SLA BYPASS" واختار ملف الـ Preloader بتاع الجهاز -- الأداة بتقلع منّه وتكمل من خلاله.
5. "EMI PRELOADER: FROM DEVICE" معناها إن الأداة هتستخدم بروتوكول الجهاز نفسه من غير أي ملف -- دي الطريقة الأسهل والأسلم لو متوفرة.

## العمليات
• قائمة الأقسام: بيقرا جدول الأقسام كامل من الـ DA -- دوّر على القسم واضغط عليه.
• "Read to file": بيقرا القسم كامل ويحفظه في ملف (نسخة احتياطية قبل أي تعديل).
• "Write image": يكتب صورة على القسم المحدد -- لازم حجم الصورة أقل من أو يساوي حجم القسم.
• "Erase": يمسح القسم المحدد نهائيًا.
• "Erase FRP": يمسح قسم frp -- بعد كده الجهاز مش هيطلب حساب جوجل القديم.
• "Format (via misc)": بيكتب إشارة التنظيف جوه قسم misc ويعيد تشغيل الجهاز، فالريكفري بتاع الجهاز نفسه يعمل فورمات كامل ويعيد بناء المساحة -- دي أسلم طريقة للفورمات على MTK.
• "Reboot": يعيد تشغيل الجهاز للوضع العادي.
• "Write BCB / RO / MISC / PARA": كاتب متقدم للأقسام الصغيرة دي مع نسخة احتياطية تلقائية لأول 64KB والتحقق بالقراءة بعد الكتابة.
! متفصلش الكابل أثناء أي عملية. الفورمات بيمسح كل بيانات المستخدم -- خد نسخة احتياطية من الأقسام المهمة الأول بـ Read to file.
""".trimIndent()
    ),
    ExplainSection(
        title = "تبويب T505N",
        body = """
## "MTP Download"
النتيجة: الجهاز وهو شغال عادي بالأندرويد بيدخل Download Mode من غير ما تحتاج تعمل كومبينيشن أزرار.

## "Format"
النتيجة: الجهاز بيتمسح (فورمات)، وبعد ما يخلص بيعمل reboot لوحده. محتاج الجهاز يكون في Download Mode قبلها.

## "Restore Storage"
النتيجة: مساحة التخزين بترجع لحجمها الكامل الأصلي (لو كانت اتقللت من فورمات سريع)، وبعدها الجهاز بيعمل reboot لوحده. محتاج الجهاز يكون شغال عادي (مش في Download Mode).

## "Remove Knox"
النتيجة: قائمة Knox/MDM الكاملة بتتعطّل وبتتشال من الجهاز بالترتيب الأمان ده: قراءة معلومات الجهاز الأول، بعدها تعطيل عميل Knox Guard الأول (عشان مينفعش يوصل للسيرفر ويرجّع القفل)، بعدها قائمة تعطيل MDM/التسجيل كاملة، بعدها قائمة التعطيل + الشيل الفعلي، بعدها تخطي شاشة الإعداد، وإيقاف wizards وفتح الشاشة الرئيسية، وأخيرًا إعادة التشغيل. كل باكدج بيظهر له سطر نتيجة ملوّن في اللوج. محتاج ADB شغال (أندرويد عادي + USB Debugging).
تنبيه: لو الجهاز مربوط بخدمة إدارة شركة/تأجير، تعطيل وكيل الخدمة ممكن يشغّل قفل حماية التلاعب وفكّه يرجع للشركة/سامسونج.

## "Format + FRP"  (كارت EDL 9008 Service)
النتيجة: بتتشال حماية حساب جوجل (FRP) وأقسام الإدارة مع بعض بالكتابة على أقسام التخدمة، وبعدها reboot تلقائي. محتاج الجهاز في EDL (9008) بس -- كل حاجة بتترفع تلقائي.
لو كتابة أي قسم فشلت بالطريقة الأساسية، الأداة بتكتب إشارة التنظيف مكانها أو بتمسحه طريقة بديلة لوحدها وتكمل عادي.

## "Erase FRP"  (كارت EDL 9008 Service)
النتيجة: حماية حساب جوجل (FRP) بس هي اللي بتتشال من غير ما يتمسح باقي بيانات الجهاز، وبعدها reboot تلقائي.
""".trimIndent()
    ),
    ExplainSection(
        title = "تبويب T509",
        body = """
## "Force BROM"
النتيجة: الجهاز بيدخل وضع الصيانة بتاع Unisoc (BROM، زي EDL عند Qualcomm) من غير كومبينيشن أزرار. محتاج الجهاز يكون شغال في وضع MTP قبلها.

## "Fix Handshake"
النتيجة: لو الاتصال مع الجهاز وهو في BROM اتعلّق أو مش بيرد، الزرار ده بيعيد المحاولة وبيصلّح الاتصال. بعد الإصلاح الجهاز بيفضل في BROM وجاهز للعملية اللي بعدها مباشرة.

## "Exit BROM"
النتيجة: الجهاز بيخرج من BROM ويرجع يشتغل عادي (إعادة تشغيل طبيعية).

## "FRP + MDM"
النتيجة: بتتكتب أقسام التخدمة (misc / persistent / sec_efs / splloader) على الجهاز. بيانات المستخدم مش بتتمسح.
لو كتابة أي قسم فشلت بالطريقة الأساسية، الأداة بتجرّب طريقة بديلة آمنة لنفس القسم لوحدها وتكمل عادي.

## "T509 Remove Knox"
النتيجة: نفس ترتيب أمان سكربت T505N بالظبط: قراءة معلومات الجهاز، تعطيل عميل Knox Guard الأول، قائمة MDM كاملة، التعطيل + الشيل الفعلي، تخطي شاشة الإعداد، وإعادة التشغيل. محتاج أندرويد عادي + USB Debugging.
""".trimIndent()
    ),
    ExplainSection(
        title = "تبويب Read GPT",
        body = """
## اختيار اللودر
• X216B: بيستخدم X216B.elf المدمج تلقائيًا (التخزين UFS).
• T505N: بيستخدم T505N.elf المدمج تلقائيًا، واختياره بيظبط نوع التخزين على eMMC تلقائيًا (التخزين الحقيقي للـ T505N).
• Manual: تختار ملف .elf أو .mbn بنفسك، استخدمه لو عندك لودر تاني أنسب لجهازك (لازم تظبط نوع التخزين يدويًا في الحالة دي).

## اختيار نوع التخزين
حدده قبل القراءة عشان حجم الـ sector يتظبط: UFS = 4096 بايت (X216B)، eMMC = 512 بايت (T505N).

## "Read HWID / PK_HASH"
بيقرا هوية الشريحة. بيشتغل أول ما الجهاز يبقى في EDL (9008)، من غير ما ترفع اللودر.

## "Upload Loader + Read GPT"
بيشغّل اللودر اللي حددته ويقرا جدول الـ partitions. ده أول زرار تضغطه بعد دخول EDL.

## جدول الـ partitions
• Read: يحفظ نسخة من الـ partition كملف.
• Write: يكتب ملف على الـ partition.
• Erase: يمسح الـ partition.
• تقدر تحدد أكتر من قسم وتعمل "Erase Selected" عليهم مرة واحدة.
""".trimIndent()
    ),
    ExplainSection(
        title = "تبويب XML Flasher",
        body = """
لتفليش فيرموير Qualcomm كامل عن طريق ملفات rawprogram.xml و patch.xml، زي أدوات QFIL.

## الخانات
• RAWPROGRAM XML: الملف اللي بيوصف كل partition هيتكتب فين (مطلوب).
• PATCH XML: ملف تصحيحات إضافي (اختياري، مش كل فيرموير محتاجه).
• FIRMWARE FOLDER: المجلد اللي فيه كل ملفات .img المذكورة في rawprogram.xml (مطلوب).

## الخطوات
1. ادخل EDL (اقرا قسم "EDL" فوق).
2. في تبويب Read GPT حدد اللودر واضغط "Upload Loader + Read GPT".
3. ارجع لتبويب XML Flasher واختار RAWPROGRAM XML.
4. اختار PATCH XML لو الفيرموير فيه واحد.
5. اختار FIRMWARE FOLDER.
6. اضغط "XML Flash" وسيب العملية تخلص من غير ما تفصل الكابل.
""".trimIndent()
    ),
    ExplainSection(
        title = "تبويب Samsung Odin",
        body = """
## الأزرار
• "Connect": بيدوّر على جهاز في Samsung Download Mode ويفتح الاتصال.
• "MTP → Download": بيبعت الجهاز لـ Download Mode وهو شغال عادي.
• "Exit Download Mode": بيطلّع الجهاز من Download Mode للوضع العادي.
• "Read Device Info": بيقرا معلومات الجهاز من وضع التحميل.
• "Odin Flash": بيبدأ الفلاشة الفعلية. لازم الجهاز يكون ظاهر "DOWNLOAD MODE" قبل ما تضغطه.

## خانات الفيرموير (الترتيب الصح: BL ثم AP ثم CP ثم CSC ثم USERDATA)
• BL: ملف البووتلودر.
• AP: نظام التشغيل نفسه (غالبًا أكبر ملف).
• CP: المودم / الباسباند.
• CSC: إعدادات الدولة والشبكة. اختار CSC العادي لو عايز فورمات كامل، أو HOME_CSC لو عايز تحافظ على بيانات المستخدم.
• USERDATA: اختياري، لو معاك ملف userdata منفصل.
• "Auto Firmware Folder": بتحدد فولدر الفيرموير مرة واحدة والأداة بتوزّع ملفات BL/AP/CP/CSC/USERDATA على الخانات لوحدها من أسماء الملفات.
• الأداة بتتحقق من checksum بتاع كل حزمة (.tar.md5) قبل الفلاش، وبتعرض قايمة مكونات كل حزمة مع اسم القسم المطابقة ليها في الجهاز.
""".trimIndent()
    ),
    ExplainSection(
        title = "تبويب MTP / ADB",
        body = """
## قسم MTP (الجهاز شغال عادي، من غير USB Debugging، عن طريق منفذ المودم)
• "Read Info": بيقرا ويعرض كل معلومات الجهاز: الموديل، السيريال SN، الـ IMEI، الفيرموير، إصدار الأندرويد، كود المنطقة CSC، البلد وحالة القفل. القراءة بتشتغل تلقائي أول ما توصّل الجهاز كمان.
• "Open Browser": بيخلي الجهاز يفتح رابط في المتصفح مباشرة.
• "Download Mode": يبعت الجهاز لوضع التحميل. "Reboot": إعادة تشغيل عادية.
• "FORMAT MTP": نفس وظيفة "Restore Storage" في تبويب T505N، بس من هنا.
• "Change Serial": بيقرا السيريال الحالي بسرعة، وبعدين بيسألك عن السيريال الجديد (11 حرف/رقم) ويكتبه في أجهزة سامسونج، وبعدها الجهاز بيعمل reboot لوحده.
• "Change CSC": نفس الفكرة بالظبط بس لـ Sales Code (3 حروف)، وبعدها reboot عشان الكود الجديد يسري.

## قسم ADB (لازم أندرويد عادي + USB Debugging شغال)
• "Read Info": بيقرا معلومات كاملة عن الجهاز.
• "Download" / "Recovery" / "Reboot": يعيد تشغيل الجهاز للوضع المطلوب.
• "Remove FRP": بيلغي فحص حساب جوجل عن طريق ADB. لازم تعمله قبل الفورمات وإنت لسه داخل بـ USB Debugging -- مالوش فايدة لو الجهاز واقف على شاشة FRP بالفعل.
• "Remove Knox (ADB)": بيشغّل سكربت X216B (DNS خاص + تعطيل باكدجات Knox + تخطي شاشة الإعداد + reboot) من غير ما تبدل تبويب.
• "Remove Knox (QR)": نفس زرار "Remove Knox" بتاع T505N بالظبط -- بيوريك QR التجهيز الرسمي، وبعد ما تفعّل ADB على التابلت بيشغّل القايمة الكاملة (تعطيل + شيل) ويعيد التشغيل.
""".trimIndent()
    ),
)

private val EXPLAIN_WORKFLOWS: List<ExplainSection> = listOf(
    ExplainSection(
        title = "خطوات كاملة: إزالة Knox بالـ QR (T505N / T509)",
        body = """
1. اضغط "Remove Knox" -- هتفتح شاشة QR الخاصة بالتجهيز.
2. بعد ما الفورمات يخلص والجهاز يقعد على شاشة الترحيب، متكملش الإعداد -- دوس على أي مكان فاضي في الشاشة حوالي 6 مرات ورا بعض لحد ما كاميرا الـ QR تفتح.
3. اعمل Scan لـ QR بتاع Alliance Shield -- هيثبّت "Alliance Shield" كمالك للجهاز (Device Owner)؛ أوصّل الواي-فاي لما يطلب، وشاشة الإعداد هتتخطى لوحدها.
4. فعّل USB debugging لو مش متفعل: Settings > About tablet > Software information، دوس على "Build number" 7 مرات، وبعدين Developer options > USB debugging.
5. وصّل التابلت بالموبايل اللي عليه التطبيق، ووافق على رسالة "Allow USB debugging?"، وبعدين اضغط "تفعيل ADB" في شاشة الأداة.
6. الأداة بتستنى الجهاز لحد 60 ثانية، وبعدها بتشغّل قايمة التعطيل + الشيل (سطر نتيجة لكل باكدج)، وبعدها الجهاز بيعمل reboot.
""".trimIndent()
    ),
    ExplainSection(
        title = "خطوات كاملة: X216B من الأول للآخر",
        body = """
## المرحلة 1: التجهيز والدخول في EDL
1. لو في شريحة (خط) جوه التابلت، شيلها قبل ما تبدأ.
2. ادخل الجهاز في EDL بالكابل المعدل (اتبع قسم "EDL" فوق).
3. افتح تبويب X216B واضغط "Format + FRP + MDM".
4. استنى لحد ما العملية تخلص من غير ما تفصل الكابل.
5. افصل الكابل وسيب الجهاز يقلع. أول إقلاع بياخد دقايق وممكن يعمل reboot أكتر من مرة.

## المرحلة 2: الإعداد الأولي (من غير واي-فاي)
6. كمّل الإعداد الأولي (اللغة وغيره).
7. لما توصل لشاشة الواي-فاي، متوصلش بأي شبكة، واختار تخطي (Skip) وكمّل لحد الشاشة الرئيسية.
8. من الإعدادات دوّر على "Auto Blocker" (موجودة في إعدادات Samsung الحديثة وبتمنع أوامر USB) واقفلها Off.

## المرحلة 3: تفعيل USB Debugging
9. روح Settings > About tablet > Software information.
10. دوس على "Build number" 7 مرات ورا بعض لحد ما تظهر رسالة إنك بقيت مطوّر (developer).
11. ارجع لـ Settings وافتح "Developer options" (تحت System أو في آخر القائمة).
12. فعّل "USB debugging".
13. وصّل الجهاز بالموبايل اللي عليه التطبيق، وهتظهر على الجهاز رسالة "Allow USB debugging?".
14. دوس Allow (ممكن تختار "Always allow from this computer").

## المرحلة 4: إزالة Knox
15. ارجع لتبويب X216B واضغط "X216B Remove KNOX".
""".trimIndent()
    ),
    ExplainSection(
        title = "خطوات كاملة: T509 من الأول للآخر",
        body = """
1. وصّل الجهاز الشغال (MTP) بكابل بيانات سليم بالموبايل اللي عليه التطبيق.
2. اضغط "Force BROM" -- الجهاز هيدخل BROM من غير أزرار.
3. لو الاتصال اتعلق: اضغط "Fix Handshake".
4. أول ما شارة منفذ BROM تبقى خضرا، شغّل العملية المطلوبة ("FRP + MDM" مثلًا).
""".trimIndent()
    ),
    ExplainSection(
        title = "خطوات كاملة: تفليش فيرموير سامسونج بـ Odin",
        body = """
## المرحلة 1: تجهيز الفيرموير
1. حدد موديل الجهاز بالظبط (مثلًا SM-X216B) ورمز الـ CSC.
2. نزّل الفيرموير المطابق من موقع متخصص، وتأكد إن الـ CSC مطابق لبلد/شريك الجهاز.
3. فك ضغط الملف (.zip). هتلاقي ملفات .tar.md5 منفصلة: BL و AP و CP و CSC (أو HOME_CSC)، وأحيانًا USERDATA.

## المرحلة 2: تعبئة الخانات في تبويب Samsung Odin
4. حط ملف BL في خانة BL.
5. حط ملف AP في خانة AP.
6. حط ملف CP في خانة CP.
7. حط ملف CSC في خانة CSC. (CSC العادي = فورمات كامل، HOME_CSC = يحافظ على بيانات المستخدم).
8. حط USERDATA لو موجود عندك. (أو استخدم "Auto Firmware Folder" وحدد الفولدر مرة واحدة.)

## المرحلة 3: الفلاش
9. ادخل Download Mode: بزرار "MTP → Download" لو الجهاز شغال، أو بكومبينيشن الأزرار.
10. اضغط "Connect" وتأكد إن الحالة بقت "DOWNLOAD MODE".
11. اضغط "Odin Flash" وسيب العملية تخلص من غير ما تفصل الكابل.

## تحذيرات مهمة
! Odin العادي مبيشيلش قفل FRP ولا حساب سامسونج، دي مش وظيفته.
! لو الفيرموير فيه بووتلودر غير أصلي أو معدّل، ممكن Knox Warranty Bit يتحول لـ 0x1. ده دائم ومبيترجعش وبيأثر على الضمان.
! الجهاز بيرفض فيرموير أقدم من اللي عليه (anti-rollback / SW REV CHECK). لو ظهر الفشل ده، استخدم فيرموير أحدث أو نفس الإصدار.
! لازم CSC الفيرموير يطابق موديل ومنطقة الجهاز بالظبط، وإلا ممكن يفشل الفلاش.
""".trimIndent()
    ),
)

private val EXPLAIN_QA: List<ExplainQA> = listOf(
    ExplainQA(
        "قفل 8133 \"Tablet locked -- Device Services\" ده إيه؟",
        "القفل ده بيشتغل لما باكدج Device Services (Knox Guard) يتشال بأداة تانية من غير إذن. في الأداة دي: زرار X216B مبيلمسوش أبدًا، وزراري T505N / T509 بيعطلوا عميل KG الأول (فمش بيقدر يوصل للسيرفر ويرجّع القفل)، وأي باكدج مالك/إدارة شغال بيتخطى تلقائيًا مع سطر واضح في اللوج. لو القفل اتشغّل قبل كده بأداة تانية: وصّل الجهاز بـ ADB وشغّل إرجاع الباكدج (pm install-existing وبعدها pm enable لـ com.samsung.android.kgclient) واعمل reboot -- أو افلش الفيرموير الأصلي."
    ),
    ExplainQA(
        "عملت Remove Knox وKnox رجع تاني -- ليه؟",
        "تعطيل العميل بيوقف التنفيذ المحلي بس. لو حالة Knox على سيرفر سامسونج لسه Active/Locked، التسجيل مش بيتشال: الفورمات بيرجّع kgclient وبيقفل تاني أول ما الواي-فاي يتوصّل. الحل الكامل هو إلغاء التسجيل من جهة الموزّع/سامسونج (أو PBA لو الجهاز بيدعمه). ولو رجع والباكدجات كلها ظاهرة معطلة، شغّل فحص قايمة الباكدجات المعطلة بعد الـ reboot وقارن النتيجة."
    ),
    ExplainQA(
        "هل Remove Knox بيشيل تسجيل Knox من سيرفرات سامسونج؟",
        "لا. ولا أداة تقدر تعمل كده عن طريق ADB أو EDL لوحدهم. الزرار بيعطل ويشيل باكدجات العميل من الجهاز، فبيوقف التنفيذ المحلي وبيوقف مراسلة السيرفر. إلغاء التسجيل من جهة السيرفر (الموزّع/سامسونج) هو الحل الكامل الوحيد."
    ),
    ExplainQA(
        "تبويب X135G: الجهاز مش بيتصل أو الـ handshake بيفشل؟",
        """
1. اقفل الجهاز تمامًا (Power Off واستنى الشاشة تطفي خالص) وأوصل الكابل -- هيظهر وضع Preloader تلقائيًا.
2. لو عايز BROM: امسك Vol+ و Vol- مع بعض وأنت بتوصل الكابل.
3. جرّب كابل بيانات حقيقي ومنفذ تاني، واضغط "Connect" تاني (المحاولة التانية بتشتغل غالبًا بعد إعادة التوصيل).
4. لو الاتصال نجح والـ DA اترفض: الجهاز غالبًا شغال بحماية DAA -- اختار ملف Auth بتاع الجهاز من فوق واتصل من جديد.
""".trimIndent()
    ),
    ExplainQA(
        "المعلومات المقروءة كانت بتختفي بمجرد ما أفصل الكابل -- ده اتصلّح؟",
        "أيوه. المعلومات اللي اتقرات (الموديل، SN، IMEI، الفيرموير، HWID...) بتفضل ظاهرة في لوحة DEVICE IDENTITY حتى بعد فصل الكابل أو تغيير وضع USB، وبتتغير بس لما تعمل قراءة جديدة. ولو مفيش جهاز متوصل، هتلاقي شارة \"SAVED · وقت القراءة\" فوق في اللوحة -- يعني البيانات دي آخر قراءة محفوظة مش اتصال شغال حاليًا.".trimIndent()
    ),
    ExplainQA(
        "أندرويد مش بيعرض لي اختيار التطبيق لما أوصّل الجهاز؟",
        """
الرسالة بتظهر أول ما توصّل جهاز سامسونج أو جهاز 9008 (EDL) أو Unisoc، وهي شكلها: "YAS SOFTWARE -- Open when this USB device is connected?".
1. لو ما ظهرتش، جرّب كابل بيانات حقيقي (مش كابل شحن بس).
2. لو اخترت التطبيق مرة وفعّلت "Always / دائمًا"، أندرويد مش هيسألك تاني -- هيفتح التطبيق لوحده أول ما توصّل الجهاز.
3. لو التطبيق كان مفتوح أصلًا لما وصلت الجهاز، مش هيظهر سؤال إضافي -- التطبيق بيتعرف على الجهاز ويقراه تلقائيًا.
""".trimIndent()
    ),
    ExplainQA(
        "الـ IMEI مش ظاهر في اللوحة رغم إن الجهاز متوصل؟",
        """
1. اتأكد إن وضع USB على الجهاز فيه منفذ مودم: على سامسونج اتصل بـ *#0808# واختار وضع يحتوي على MODEM، وبعدين أعد التوصيل.
2. جرب تدوس "Read Info" تاني -- المنفذ ساعات بيتأخر شوية بعد التوصيل.
3. فجّل USB Debugging ووافق على رسالة "Allow USB debugging?" -- ساعات التطبيق بيجيب الـ IMEI عن طريق ADB لو المنفذ مش موجود. مهم: القراءة التلقائية عند التوصيل بتستنى على رسالة الموافقة دي ثواني معدودة بس (عشان متوقفش التطبيق كله)، فلو فاتك تدوس Allow بسرعة، دوس "Read Info" يدويًا -- ده بيستنى وقت أطول.
4. الأجهزة اللي من غير شريحة (Wi-Fi only) ملهاش IMEI أصلًا -- ده طبيعي.
""".trimIndent()
    ),
    ExplainQA(
        "الجهاز مش بيظهر 9008 بعد الكابل المعدل؟",
        """
1. اتأكد إن التابلت مطفي تمامًا (Power Off) قبل ما توصل الكابل المعدل.
2. اتأكد إن السلك الأخضر موصّل بالأسود بشكل ثابت ومفيش شريط عازل بينهم، وإن الأحمر والأبيض مش لامسينهم.
3. لو شاشة التابلت وريتلك علامة شحن (أيقونة بطارية) وانت لسه بتوصّل الكابل المعدل نفسه، شيله وقرّبه تاني -- ولو اتكررت، جرّب كابل تاني تعمل منه الكابل المعدل، لأن المشكلة غالبًا في الكابل نفسه.
4. زوّد عدد مرات الضغط على Volume Up + Volume Down مع بعض (جرّب 25-30 مرة بدل الـ 15)، وخلي شيل الكابل المعدل وتوصيل الكابل السليم بعده سريع قد ما تقدر.
5. جرّب كابل سليم تاني (بيانات مش شحن بس)، لأن بعض الكابلات بتبقى شحن بس.
6. اعمل الخطوات كلها من الأول مرة تانية.
""".trimIndent()
    ),
    ExplainQA(
        "إيه الفرق بين FORMAT MTP و Restore Storage؟",
        "نفس الوظيفة بالظبط. الاتنين في مكانين مختلفين في التطبيق (تبويب MTP / ADB وتبويب T505N).".trimIndent()
    ),
    ExplainQA(
        "مفيش Developer Options في الإعدادات؟",
        """
بتكون مخفية لحد ما تفعّلها:
1. روح Settings > About tablet > Software information.
2. دوس على "Build number" 7 مرات ورا بعض بسرعة.
3. هتظهر رسالة إنك بقيت مطوّر، وبعدها هتلاقي Developer options في آخر قائمة Settings.
""".trimIndent()
    ),
    ExplainQA(
        "عملت Remove Knox والجهاز اتقفل أو ظهرله تحذير أمان؟",
        "على بعض الأجهزة اللي عليها MDM أو تأجير من شركة اتصالات (Carrier lease)، إلغاء باكدجات معينة ممكن يفعّل قفل الحماية بتاع الخدمة نفسها. أزرار الأداة بتتجنب الباكدجات دي في الزرار العادي، لكن زي ما شرحنا في أول سؤال، الأزرار الجديدة بتشتغل بترتيب أمان بيقلّل الخطر جدًا. لو القفل ظهر برضه، فكّه بيرجع للشركة/سامسونج.".trimIndent()
    ),
    ExplainQA(
        "Odin رفض الفلاش برسالة SECURE CHECK FAIL أو SW REV CHECK FAIL؟",
        """
• SECURE CHECK FAIL: الفيرموير مش مناسب أو مش متوقّع للجهاز ده (موديل أو CSC مختلف).
• SW REV CHECK FAIL: الفيرموير أقدم من اللي على الجهاز، والحماية بتمنع التراجع لإصدار أقدم.
في الحالتين نزّل الفيرموير الصح من موقع موثوق بنفس الموديل والـ CSC بالظبط، وبإصدار مساوي أو أحدث.
""".trimIndent()
    ),
)

/** Matches runs of Latin letters/digits (with the ASCII punctuation that usually
 *  travels with them) for bidi isolation: each run is wrapped in LRI...PDI so it
 *  keeps its left-to-right order inside Arabic text. The run may not end with a
 *  space, so no separator is lost when the surrounding Arabic resumes. */
private val LATIN_RUN = Regex("[A-Za-z0-9](?:[A-Za-z0-9 .*+#,;:!?()\\[\\]\\-/_'\"&@%]*[A-Za-z0-9.*+#,;:!?()\\[\\]\\-/_'\"&@%])?")

private fun isolateLatin(s: String): String =
    LATIN_RUN.replace(s) { "\u2066" + it.value + "\u2069" }

/** Arabic text inside the guide: RTL direction, right-aligned, with every Latin run
 *  (button names, English terms, numbers) isolated so it keeps its left-to-right order
 *  inside the Arabic sentence -- same rendering as the app's original Arabic guide. */
@Composable
private fun RtlText(
    text: String,
    modifier: Modifier = Modifier,
    size: TextUnit = 12.sp,
    color: Color = Yas.TextSoft,
    weight: FontWeight = FontWeight.Normal
) {
    Text(
        text = isolateLatin(text),
        modifier = modifier,
        color = color,
        fontSize = size,
        fontWeight = weight,
        lineHeight = (size.value * 1.65f).sp,
        textAlign = TextAlign.Right,
        style = TextStyle(textDirection = TextDirection.Rtl)
    )
}

private fun knoxPmCount(script: String): Int =
    script.split(";").count { it.contains("pm ") }

/** Renders the guide mini-format: '## ' heading, '1.' step, '•' bullet, '!' warning --
 *  right-aligned RTL like the rest of the Arabic guide. */
@Composable
private fun ExplainBody(body: String, modifier: Modifier = Modifier) {
    CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Rtl) {
        Column(
            modifier = modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            val numbered = Regex("^(\\d+)\\.\\s+(.*)$")
            body.lines().forEach { raw ->
                val indent = raw.length - raw.trimStart().length
                val line = raw.trim()
                val startPad = if (indent > 0) 18.dp else 0.dp
                when {
                    line.isEmpty() -> Spacer(Modifier.height(2.dp))
                    line.startsWith("## ") -> {
                        Spacer(Modifier.height(6.dp))
                        RtlText(line.removePrefix("## "), size = 13.sp, color = Yas.SkyText, weight = FontWeight.Bold)
                    }
                    line.startsWith("! ") -> Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(8.dp))
                            .background(Yas.Warning.copy(alpha = 0.12f))
                            .border(1.dp, Yas.Warning.copy(alpha = 0.45f), RoundedCornerShape(8.dp))
                            .padding(horizontal = 10.dp, vertical = 8.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        YText("!", size = 13.sp, color = Yas.WarningText, weight = FontWeight.Bold)
                        RtlText(line.removePrefix("! "), color = Yas.WarningText, modifier = Modifier.weight(1f))
                    }
                    numbered.matches(line) -> {
                        val m = numbered.find(line)!!
                        Row(
                            modifier = Modifier.fillMaxWidth().padding(start = startPad),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalAlignment = Alignment.Top
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(22.dp)
                                    .clip(CircleShape)
                                    .background(Yas.Sky.copy(alpha = 0.25f))
                                    .border(1.dp, Yas.Sky, CircleShape),
                                contentAlignment = Alignment.Center
                            ) {
                                YText(m.groupValues[1], size = 11.sp, color = Yas.SkyText, weight = FontWeight.Bold)
                            }
                            RtlText(m.groupValues[2], color = Yas.Text, modifier = Modifier.weight(1f).padding(top = 1.dp))
                        }
                    }
                    line.startsWith("• ") -> Row(
                        modifier = Modifier.fillMaxWidth().padding(start = startPad),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        YText("•", size = 13.sp, color = Yas.SkyText)
                        RtlText(line.removePrefix("• "), modifier = Modifier.weight(1f))
                    }
                    else -> RtlText(line, modifier = Modifier.padding(start = startPad))
                }
            }
        }
    }
}

@Composable
private fun ExplainTab() {
    var openSections by remember { mutableStateOf(setOf<String>()) }
    var openQa by remember { mutableStateOf(setOf<Int>()) }
    // البحث بيفلتر كل قسم / خطوات / سؤال بمطابقة النص، والمطابقات بتتفتح تلقائي أثناء البحث.
    var query by remember { mutableStateOf("") }
    val searching = query.isNotBlank()

    fun matches(text: String): Boolean =
        !searching || text.contains(query.trim(), ignoreCase = true)

    fun toggle(key: String) {
        openSections = if (key in openSections) openSections - key else openSections + key
    }

    val edlVisible = matches(EXPLAIN_EDL.title) || matches(EXPLAIN_EDL.body)
    val buttonSections = EXPLAIN_SECTIONS.filter { matches(it.title) || matches(it.body) }
    val workflows = EXPLAIN_WORKFLOWS.filter { matches(it.title) || matches(it.body) }
    val qaVisible = EXPLAIN_QA.mapIndexed { i, qa -> i to (matches(qa.q) || matches(qa.a)) }.filter { it.second }.map { it.first }
    val anyResult = edlVisible || buttonSections.isNotEmpty() || workflows.isNotEmpty() || qaVisible.isNotEmpty()

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        YASCard(title = "شرح البرنامج", subtitle = "دليل الاستخدام الكامل") {
            YASTextField(
                value = query,
                onValueChange = { query = it },
                placeholder = "دوّر في الشرح: اسم زرار، تبويب، أو مشكلة...",
                modifier = Modifier.fillMaxWidth()
            )
            Spacer(Modifier.height(8.dp))
            ExplainBody(EXPLAIN_INTRO)
        }

        if (edlVisible) ExplainCard(
            EXPLAIN_EDL,
            expanded = EXPLAIN_EDL.title in openSections || searching
        ) { toggle(EXPLAIN_EDL.title) }

        if (buttonSections.isNotEmpty()) {
            ExplainLabel("شرح الأزرار حسب التبويب")
            buttonSections.forEach { sec ->
                ExplainCard(sec, expanded = sec.title in openSections || searching) { toggle(sec.title) }
            }
        }

        if (workflows.isNotEmpty()) {
            ExplainLabel("خطوات كاملة")
            workflows.forEach { sec ->
                ExplainCard(sec, expanded = sec.title in openSections || searching) { toggle(sec.title) }
            }
        }

        if (qaVisible.isNotEmpty()) {
            ExplainLabel("أسئلة شائعة")
            YASCard {
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    qaVisible.forEachIndexed { j, i ->
                        val qa = EXPLAIN_QA[i]
                        if (j > 0) YDivider()
                        CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Rtl) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable { openQa = if (i in openQa) openQa - i else openQa + i }
                                    .padding(vertical = 8.dp),
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                YText(if (i in openQa || searching) "▾" else "◂", size = 12.sp, color = Yas.SkyText)
                                RtlText(qa.q, size = 13.sp, color = Yas.Text, weight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
                            }
                        }
                        if (i in openQa || searching) {
                            ExplainBody(qa.a, modifier = Modifier.padding(bottom = 8.dp))
                        }
                    }
                }
            }
        }

        if (searching && !anyResult) {
            YASCard {
                CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Rtl) {
                    RtlText(
                        "مفيش نتيجة للبحث ده. جرّب كلمة أقصر أو اسم الزرار زي ما هو مكتوب في التطبيق.",
                        size = 12.sp,
                        color = Yas.TextSoft
                    )
                }
            }
        }
    }
}

@Composable
private fun ExplainLabel(text: String) {
    CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Rtl) {
        Box(Modifier.fillMaxWidth().padding(top = 6.dp, start = 4.dp, end = 4.dp)) {
            RtlText(text, size = 12.sp, color = Yas.TextSoft, weight = FontWeight.Bold)
        }
    }
}

@Composable
private fun ExplainCard(section: ExplainSection, expanded: Boolean, onToggle: () -> Unit) {
    YASCard {
        CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Rtl) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable(role = Role.Button, onClick = onToggle),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                YText(if (expanded) "▾" else "◂", size = 13.sp, color = Yas.SkyText)
                RtlText(section.title, size = 14.sp, color = Yas.Text, weight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
            }
        }
        if (expanded) {
            Spacer(Modifier.height(8.dp))
            ExplainBody(section.body)
        }
    }
}

// =====================================================================================
//  v4.1 UI redesign additions: connection guides + guided connect overlay
//
//  - GuideTarget / ConnectionOverlay: the two flows with a real "Connect" button
//    (X135G MTK and Samsung Odin). Pure UI: it observes EdlUiState, runs a 30-second
//    countdown, shows the connection steps and the REAL protocol log tail, and re-invokes
//    the existing connect callback. No USB / protocol / ViewModel logic is touched here.
//  - GuideSheet + guideForTab: every tab has its own dedicated connection guide. All
//    procedures are taken from the app's own documentation (EXPLAIN_* sections and tab
//    hints) -- nothing invented.
// =====================================================================================

private enum class GuideTarget { X135G, ODIN }

private enum class DeviceGlyphMode { PRELOADER, EDL_CABLE, DOWNLOAD_MODE, UNISOC, ADB, MTP }

private data class GuideData(
    val title: String,
    val modeTag: String,
    val mode: DeviceGlyphMode,
    val steps: List<String>,
    val warnings: List<String> = emptyList(),
    // v4.2: the tablet-side setup steps that must be done AFTER a format (QR provisioning,
    // Wi-Fi, USB debugging) before an ADB-based action like Remove Knox can run.
    val tabletSteps: List<String> = emptyList(),
    // v4.2: when true the guide shows the YAS-Provisioning QR sheet hint (Remove Knox flow).
    val usesProvisioningQr: Boolean = false
)

private fun guideForTab(tab: Int): GuideData = when (tab) {
    0 -> GuideData(
        title = "X216B — دخول EDL وتشغيل Format + FRP + MDM",
        modeTag = "QUALCOMM EDL 9008",
        mode = DeviceGlyphMode.EDL_CABLE,
        steps = listOf(
            "جهّز الكابل المعدل مرة واحدة: وصّل السلك الأخضر بالأسود واعزلهم -- التفاصيل الكاملة في تبويب الشرح.",
            "اعمل إيقاف تشغيل كامل للتابلت واستنى الشاشة تطفي خالص.",
            "وصّل الكابل المعدل موبايل ← تابلت، ودوس على Volume Up و Volume Down مع بعض بسرعة عدة مرات (حوالي 15 ضغطة سريعة).",
            "بدّل الكابل المعدل بكابل بيانات سليم -- الجهاز المفروض يظهر 9008 في التطبيق.",
            "أول ما يظهر 9008: افتح تبويب X216B واضغط Format + FRP + MDM."
        ),
        warnings = listOf(
            "العملية بتمسح كل بيانات الجهاز وبتاخد دقايق -- سيب الكابل موصّل لحد ما تخلص.",
            "لو ظهرت أيقونة شحن على التابلت وانت بتوصّل الكابل المعدل، فصله وجرّب تاني؛ لو اتكررت جرّب كابل معدل تاني."
        )
    )
    1 -> GuideData(
        title = "X135G — Galaxy Tab A11 (SM-X135G) · Helio G99",
        modeTag = "MTK PRELOADER",
        mode = DeviceGlyphMode.PRELOADER,
        steps = listOf(
            "اعمل إيقاف تشغيل كامل واستنى الشاشة تطفي خالص، بعدها أوصّل الكابل -- الجهاز يدخل وضع Preloader لوحده من غير أزرار.",
            "الكابل لازم يكون كابل بيانات حقيقي موصّل بالموبايل اللي عليه التطبيق.",
            "اضغط Connect (Preloader) -- التطبيق بيعمل handshake وبيقري HW code والحماية وبرفع الـ DA المدمج.",
            "لو الجهاز طلب مصادقة DAA: اختار ملف Auth بتاع الجهاز من فوق قبل الاتصال.",
            "لو الجهاز شغال بحماية SLA/DAA: فعّل SLA BYPASS واختار ملف Preloader بتاع الجهاز -- الأداة بتقلع منّه وتكمل من خلاله."
        ),
        warnings = listOf(
            "كابلات الشحن مش هتشتغل -- لازم كابل بيانات.",
            "لو أول محاولة اتصال فشلت، أعد توصيل الكابل واضغط Re-connect."
        )
    )
    2 -> GuideData(
        title = "T505N — Download Mode + الفورمات",
        modeTag = "SAMSUNG DOWNLOAD MODE",
        mode = DeviceGlyphMode.DOWNLOAD_MODE,
        steps = listOf(
            "الجهاز شغال عادي: اضغط MTP Download في التطبيق -- يدخل Download Mode من غير أي كومبينيشن أزرار.",
            "الجهاز مقفول: امسك Volume Up و Volume Down وانت بتوصّل كابل البيانات السليم (مش الكابل المعدل)، واستمر ضاغط لحد ما الشاشة الخضرا (شاشة تحذير Download Mode) تظهر، وبعدها دوس Volume Up للتأكيد.",
            "اتأكد إن الحالة بقت DOWNLOAD MODE في التطبيق.",
            "اضغط Format واختار ملف userdata المطلوب."
        ),
        warnings = listOf(
            "الفورمات بيمسح كل بيانات المستخدم -- FRP / حساب سامسونج مش بيتشال بيه.",
            "الجهاز بيعمل reboot لوحده لما يخلص -- سيب الكابل موصّل."
        ),
        tabletSteps = TABLET_QR_STEPS,
        usesProvisioningQr = true
    )
    3 -> GuideData(
        title = "T509 — Unisoc BROM (FDL1 / FDL2)",
        modeTag = "UNISOC BROM",
        mode = DeviceGlyphMode.UNISOC,
        steps = listOf(
            "وصّل الجهاز الشغال (MTP) بالكابل بالموبايل اللي عليه التطبيق.",
            "اضغط Force BROM -- الجهاز يدخل BROM (وضع صيانة Unisoc) من غير أي كومبينيشن أزرار.",
            "لو الاتصال اتعلق أو مش بيرد: اضغط Fix Handshake.",
            "أول ما شارة منفذ BROM تبقى خضرا، شغّل العملية المطلوبة (FRP + MDM مثلًا)."
        ),
        warnings = listOf("FRP + MDM بتكتب أربعة أقسام بس -- بيانات المستخدم محفوظة."),
        tabletSteps = TABLET_QR_STEPS,
        usesProvisioningQr = true
    )
    4 -> GuideData(
        title = "Read GPT — Qualcomm EDL 9008",
        modeTag = "QUALCOMM EDL 9008",
        mode = DeviceGlyphMode.EDL_CABLE,
        steps = listOf(
            "أدخل الجهاز في EDL (9008) -- الدليل الكامل للكابل المعدل في تبويب الشرح.",
            "وصّل الجهاز بكابل بيانات سليم بالموبايل اللي عليه التطبيق.",
            "اختار اللودر: X216B (UFS) أو T505N (eMMC) -- الاتنين مدمجين -- أو Manual لملف اللودر بتاعك.",
            "اضغط Upload Loader + Read GPT -- ده أول زرار تضغطه بعد دخول EDL."
        ),
        warnings = listOf("نوع التخزين بيتظبط تلقائي مع لودر T505N (eMMC) -- للأجهزة التانية اتأكد منه يدويًا قبل القراءة.")
    )
    5 -> GuideData(
        title = "XML Flasher — rawprogram / patch",
        modeTag = "QUALCOMM FIREHOSE",
        mode = DeviceGlyphMode.EDL_CABLE,
        steps = listOf(
            "الجهاز لازم يكون في EDL (9008).",
            "في تبويب Read GPT: اختار اللودر واضغط Upload Loader + Read GPT (لازم Firehose يكون READY).",
            "اختار RAWPROGRAM XML و PATCH XML (لو الفيرموير فيه واحد) و FIRMWARE FOLDER اللي فيها ملفات img.",
            "اضغط XML Flash وسيب العملية تخلص من غير ما تفصل الكابل."
        ),
        warnings = listOf("متفصلش الكابل أثناء الفلاش مطلقًا.")
    )
    6 -> GuideData(
        title = "Samsung Odin — Download Mode + فلاش الفيرموير",
        modeTag = "SAMSUNG DOWNLOAD MODE",
        mode = DeviceGlyphMode.DOWNLOAD_MODE,
        steps = listOf(
            "الجهاز شغال عادي: اضغط MTP → Download.",
            "الجهاز مقفول: امسك Volume Up و Volume Down وانت بتوصّل كابل البيانات السليم، واستمر ضاغط لحد الشاشة الخضرا (تحذير Download Mode)، وبعدها دوس Volume Up للتأكيد.",
            "اضغط Connect واتأكد إن الحالة بقت DOWNLOAD MODE.",
            "عبّي الخانات بالترتيب: BL وبعدها AP وبعدها CP وبعدها CSC (CSC العادي = فورمات كامل، HOME_CSC يحافظ على البيانات).",
            "اضغط Odin Flash وسيب العملية تخلص."
        ),
        warnings = listOf(
            "Odin مش بيشيل FRP ولا حساب سامسونج -- دي مش وظيفته.",
            "الفيرموير لازم يطابق الموديل والـ CSC بإصدار مساوي أو أحدث (SW REV CHECK بيرفض الأقدم).",
            "البووتلودر المعدّل ممكن يقلب Knox Warranty Bit لـ 0x1 -- افلش فيرموير أصلي دايمًا."
        )
    )
    7 -> GuideData(
        title = "MTP / ADB — توصيل عادي",
        modeTag = "MTP · ADB",
        mode = DeviceGlyphMode.ADB,
        steps = listOf(
            "MTP: وصّل الجهاز وهو شغال عادي -- مش محتاج USB debugging، والقراءة بتشتغل تلقائي.",
            "أول توصيل أندرويد هيسألك: \"فتح YAS SOFTWARE عند توصيل جهاز USB ده؟\" -- اختار التطبيق وفعّل Always.",
            "ADB: فعّل USB debugging -- دوس على Build number 7 مرات في About tablet، وبعدين Developer options.",
            "في رسالة Allow USB debugging? دوس Allow (وممكن Always allow)."
        ),
        warnings = listOf("لو الـ IMEI مش ظاهر: على سامسونج اتصل بـ *#0808# واختار وضع فيه MODEM وبعدها أعد التوصيل.")
    )
    else -> GuideData(
        title = "الدليل",
        modeTag = "HELP",
        mode = DeviceGlyphMode.MTP,
        steps = listOf(
            "شرح كل زرار وخطوات كل جهاز والأسئلة الشائعة كلها في تبويب الشرح.",
            "استخدم خانة البحث فوق عشان توصل لأي زرار أو مشكلة بسرعة."
        )
    )
}

/** خطوات التابلت بعد الفورمات، المشتركة بين أدلة T505N / T509 وشاشة QR بتاع Remove Knox:
 *  فورمات ← دوسات شاشة الترحيب ← Scan لـ QR التجهيز بتاع YAS ← واي-فاي ← USB debugging. */
private val TABLET_QR_STEPS = listOf(
    "بعد ما الفورمات يخلص والجهاز يقعد: متكملش الإعداد -- على شاشة الترحيب دوس على أي مكان فاضي عدة مرات ورا بعض (حوالي 6 دوسات) لحد ما كاميرا الـ QR تفتح.",
    "اعمل Scan لـ QR الرسمي اللي زرار Remove Knox بيوريه -- هيثبّت Alliance Shield كمالك للجهاز (Device Owner).",
    "أوصّل الواي-فاي لما يطلب وكمّل الخطوات -- التطبيق هيتثبّت وشاشة الإعداد هتتخطى لوحدها.",
    "فعّل USB debugging لو مش متفعل: Settings > About tablet > Software information، دوس على Build number 7 مرات، وبعدين Developer options > USB debugging.",
    "وصّل التابلت بالموبايل بالكابل، ووافق على رسالة Allow USB debugging?، وبعدها اضغط تفعيل ADB في شاشة الأداة."
)

/**
 * Animated connection diagram: tablet + USB cable + host phone. The hardware buttons that
 * must be pressed are highlighted with a press animation — both buttons press TOGETHER on
 * the same phase. v4.4 the animation differs by mode, matching the real gesture:
 * EDL (modified cable) = QUICK REPEATED presses (Vol+ + Vol- together, several times fast),
 * Download mode (intact cable) = one STEADY hold with the tablet screen turning GREEN
 * (the Download Mode warning screen). A glowing link joins the buttons while pressed, a
 * data flow runs along the cable, and small label chips spell out WHICH buttons (if any)
 * are involved for this connection mode.
 */
@Composable
private fun DeviceDiagram(mode: DeviceGlyphMode, modifier: Modifier = Modifier) {
    val accent = Yas.SkyText
    val frame = Yas.BorderStrong
    val needsButtons = mode == DeviceGlyphMode.EDL_CABLE || mode == DeviceGlyphMode.DOWNLOAD_MODE
    val transition = rememberInfiniteTransition(label = "diagram")
    val t by transition.animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(tween(2600, easing = LinearEasing)),
        label = "t"
    )

    BoxWithConstraints(modifier.fillMaxWidth().height(150.dp)) {
        val w = maxWidth
        val h = maxHeight
        // The same proportions the canvas below uses, so the label chips sit on the shapes.
        val dx = w * 0.30f
        val dy = h * 0.08f
        val dh = h * 0.84f
        val volY = dy + dh * 0.20f
        val volY2 = dy + dh * 0.34f
        // Both hardware buttons are pressed AT THE SAME TIME in every mode that needs them.
        // v4.4 the two modes now move differently, matching the real gestures:
        //  - EDL (modified cable): QUICK REPEATED presses -- both buttons pulse fast, like
        //    tapping Vol+ + Vol- together several times in a row (~15 quick presses).
        //  - Download mode (intact cable): a STEADY HOLD -- both buttons stay pressed the
        //    whole time until the tablet screen turns green (Download Mode warning screen).
        val edlCycle = if (mode == DeviceGlyphMode.EDL_CABLE) t * 3.2f else t
        fun pressedAt(phase: Float): Boolean = when (mode) {
            DeviceGlyphMode.DOWNLOAD_MODE -> true
            DeviceGlyphMode.EDL_CABLE -> ((edlCycle + phase) % 1f) < 0.34f
            else -> false
        }
        val press0 = pressedAt(0f)
        val press1 = pressedAt(0f)

        Canvas(modifier = Modifier.matchParentSize()) {
            val wp = size.width
            val hp = size.height
            val dw = wp * 0.34f
            val dyp = hp * 0.08f
            val dhp = hp * 0.84f
            val dxp = wp * 0.30f
            // tablet body + screen
            drawRoundRect(color = frame, topLeft = Offset(dxp, dyp), size = Size(dw, dhp), cornerRadius = CornerRadius(10.dp.toPx()))
            drawRoundRect(
                color = Yas.Bg,
                topLeft = Offset(dxp + 5.dp.toPx(), dyp + 5.dp.toPx()),
                size = Size(dw - 10.dp.toPx(), dhp - 10.dp.toPx()),
                cornerRadius = CornerRadius(7.dp.toPx())
            )
            val sx = dxp + 14.dp.toPx()
            val sy = dyp + 14.dp.toPx()
            val sw = dw - 28.dp.toPx()
            val sh = dhp - 28.dp.toPx()
            when (mode) {
                DeviceGlyphMode.DOWNLOAD_MODE -> {
                    // v4.4: the whole screen turns GREEN -- that is the "green screen" the
                    // operator waits for (the Samsung Download Mode warning screen), so the
                    // diagram says "keep holding until THIS appears".
                    drawRoundRect(
                        color = Yas.Success.copy(alpha = 0.30f),
                        topLeft = Offset(sx, sy),
                        size = Size(sw, sh),
                        cornerRadius = CornerRadius(4.dp.toPx())
                    )
                    // warning triangle on the green screen (green outline, like the device)
                    val cx = sx + sw / 2f
                    val cy = sy + sh * 0.36f
                    val r = sw * 0.18f
                    val tri = androidx.compose.ui.graphics.Path().apply {
                        moveTo(cx, cy - r)
                        lineTo(cx + r * 0.9f, cy + r * 0.7f)
                        lineTo(cx - r * 0.9f, cy + r * 0.7f)
                        close()
                    }
                    drawPath(tri, color = Yas.Success, style = Stroke(width = 2.dp.toPx()))
                    drawRoundRect(
                        color = Yas.Success.copy(alpha = 0.75f),
                        topLeft = Offset(sx + sw * 0.25f, sy + sh * 0.72f),
                        size = Size(sw * 0.5f, 2.dp.toPx()),
                        cornerRadius = CornerRadius(1.dp.toPx())
                    )
                }
                DeviceGlyphMode.ADB, DeviceGlyphMode.MTP -> {
                    // info rows on the screen
                    listOf(0.30f to 0.70f, 0.50f to 0.50f, 0.70f to 0.40f).forEach { (f, len) ->
                        drawRoundRect(
                            color = accent.copy(alpha = 0.55f),
                            topLeft = Offset(sx, sy + sh * f),
                            size = Size(sw * len, 2.dp.toPx()),
                            cornerRadius = CornerRadius(1.dp.toPx())
                        )
                    }
                }
                else -> {
                    // service-mode indicator: dot + bar
                    drawCircle(color = accent, radius = 3.dp.toPx(), center = Offset(sx + sw / 2f, sy + sh * 0.34f))
                    drawRoundRect(
                        color = accent.copy(alpha = 0.45f),
                        topLeft = Offset(sx + sw * 0.20f, sy + sh * 0.58f),
                        size = Size(sw * 0.6f, 2.dp.toPx()),
                        cornerRadius = CornerRadius(1.dp.toPx())
                    )
                }
            }
            // volume buttons on the tablet's edge. Modes that need them light up with a
            // SIMULTANEOUS press animation (same phase, like pressing both with two fingers
            // at once); other modes keep them dim to say "no buttons involved".
            fun drawVolButton(top: Float, pressed: Boolean, lit: Boolean) {
                val y = dyp + dhp * top
                val xShift = if (pressed) 1.5.dp.toPx() else 0f
                drawRoundRect(
                    color = when {
                        pressed -> accent
                        lit -> accent.copy(alpha = 0.55f)
                        else -> frame
                    },
                    topLeft = Offset(dxp - 4.dp.toPx() + xShift, y),
                    size = Size(4.dp.toPx(), dhp * 0.10f),
                    cornerRadius = CornerRadius(2.dp.toPx())
                )
                if (pressed) {
                    // glow ring around the button being pressed
                    drawCircle(
                        color = accent.copy(alpha = 0.30f),
                        radius = 7.dp.toPx(),
                        center = Offset(dxp - 3.dp.toPx(), y + dhp * 0.05f)
                    )
                }
            }
            drawVolButton(0.20f, press0, needsButtons)
            drawVolButton(0.34f, press1, needsButtons)
            if (press0 && press1) {
                // glowing link through the gap between the two buttons: one joint press
                drawRoundRect(
                    color = accent.copy(alpha = 0.55f),
                    topLeft = Offset(dxp - 2.dp.toPx(), dyp + dhp * 0.30f),
                    size = Size(2.dp.toPx(), dhp * 0.04f),
                    cornerRadius = CornerRadius(1.dp.toPx())
                )
            }
            // USB cable from the tablet edge to the host phone + flowing data dots
            val startX = dxp + dw
            val yMid = dyp + dhp * 0.5f
            val endX = wp - 14.dp.toPx()
            drawLine(color = frame, start = Offset(startX, yMid), end = Offset(endX, yMid), strokeWidth = 3.dp.toPx())
            // host phone (the phone running YAS SOFTWARE)
            val phoneW = 12.dp.toPx()
            val phoneH = 22.dp.toPx()
            drawRoundRect(
                color = frame,
                topLeft = Offset(endX + 1.dp.toPx(), yMid - phoneH / 2f),
                size = Size(phoneW, phoneH),
                cornerRadius = CornerRadius(3.dp.toPx())
            )
            drawCircle(color = accent, radius = 2.dp.toPx(), center = Offset(endX + 1.dp.toPx() + phoneW / 2f, yMid - phoneH * 0.28f))
            if (mode == DeviceGlyphMode.EDL_CABLE) {
                // modified-cable hint: the green wire tied to the black wire
                val mx = startX + (endX - startX) / 2f
                drawLine(color = Color(0xFF22C55E), start = Offset(mx, yMid - 12.dp.toPx()), end = Offset(mx, yMid - 3.dp.toPx()), strokeWidth = 2.dp.toPx())
                drawLine(color = Color(0xFF64748B), start = Offset(mx, yMid + 12.dp.toPx()), end = Offset(mx, yMid + 3.dp.toPx()), strokeWidth = 2.dp.toPx())
                drawCircle(color = Color(0xFF22C55E), radius = 3.dp.toPx(), center = Offset(mx, yMid - 3.dp.toPx()))
                drawCircle(color = Color(0xFF64748B), radius = 3.dp.toPx(), center = Offset(mx, yMid + 3.dp.toPx()))
            }
            // data flow: three dots travelling from the host phone to the tablet
            if (mode != DeviceGlyphMode.ADB && mode != DeviceGlyphMode.MTP) {
                val f0 = (t * 1.2f) % 1f
                for (k in 0..2) {
                    val f = ((f0 - k * 0.07f) + 1f) % 1f
                    val x = startX + (endX - startX) * f
                    drawCircle(
                        color = accent.copy(alpha = (0.85f - k * 0.30f).coerceAtLeast(0f)),
                        radius = (2.6f - k * 0.7f).dp.toPx(),
                        center = Offset(x, yMid)
                    )
                }
            }
        }

        // label chips: WHICH buttons are pressed (or that none are needed at all).
        // v4.4: the chips used to sit 16-18 dp apart with ~18 dp heights -- on portrait
        // screens they overlapped each other AND the tablet (text stuck together).
        // Vol+/Vol- now sit beside their own button with a clear gap, and the long caption
        // moved to the far-left margin (x = 4.dp) where nothing can collide with it.
        if (needsButtons) {
            DiagramLabel("Vol+", x = dx - 52.dp, y = volY - 9.dp, color = accent, highlight = press0)
            DiagramLabel("Vol-", x = dx - 52.dp, y = volY2 + 3.dp, color = accent, highlight = press1)
            if (mode == DeviceGlyphMode.DOWNLOAD_MODE) {
                // steady hold caption, matching the animation: pressed the whole time
                DiagramLabel("استمر ضاغط", x = 4.dp, y = volY2 + 24.dp, color = Yas.WarningText, highlight = true)
                DiagramLabel("لحد ما الشاشة تبقى خضرا", x = 4.dp, y = volY2 + 46.dp, color = Yas.Success, highlight = true)
            } else {
                // both chips highlight on the SAME beat; this caption says "together, fast"
                DiagramLabel("مع بعض وبسرعة", x = 4.dp, y = volY2 + 24.dp, color = Yas.WarningText, highlight = press0 && press1)
            }
        }
        when (mode) {
            DeviceGlyphMode.PRELOADER ->
                DiagramLabel("من غير أزرار — أوصّل الكابل بس", x = 4.dp, y = volY + 14.dp, color = Yas.Success, highlight = true)
            DeviceGlyphMode.UNISOC ->
                DiagramLabel("من غير أزرار — دوس Force BROM في التطبيق", x = 4.dp, y = volY + 14.dp, color = Yas.SkyText, highlight = true)
            else -> {}
        }
    }
}

/** A tiny chip used on top of the connection diagram. */
@Composable
private fun DiagramLabel(text: String, x: Dp, y: Dp, color: Color, highlight: Boolean) {
    Box(
        modifier = Modifier
            .offset(x = x, y = y)
            .clip(RoundedCornerShape(6.dp))
            .background(if (highlight) color.copy(alpha = 0.22f) else Yas.Surface.copy(alpha = 0.75f))
            .border(1.dp, if (highlight) color else Yas.Border, RoundedCornerShape(6.dp))
            .padding(horizontal = 7.dp, vertical = 3.dp)
    ) {
        YText(isolateLatin(text), size = 9.sp, color = if (highlight) color else Yas.Muted, weight = FontWeight.SemiBold)
    }
}

/** Full per-tab connection guide sheet (opened from the top bar). */
@Composable
private fun GuideSheet(tabIndex: Int, onDismiss: () -> Unit) {
    val g = guideForTab(tabIndex)
    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        // Centered card capped at 560 dp: fills the width on a phone, keeps a consistent
        // sheet proportion on a tablet instead of stretching edge to edge.
        Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .widthIn(max = 560.dp)
                .padding(16.dp)
                .background(Yas.Surface, S8)
                .border(1.dp, Yas.BorderStrong, S8)
                .padding(16.dp)
                .verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Column(modifier = Modifier.weight(1f)) {
                    YText(g.title, size = 15.sp, weight = FontWeight.Bold)
                    RtlText("دليل التوصيل", size = 11.sp, color = Yas.Muted)
                }
                // v4.4: the chip shrinks first so the ✕ close button never clips off the edge.
                TagChip(g.modeTag, modifier = Modifier.weight(1f, fill = false))
                YASButton("\u2715", onDismiss, style = BtnStyle.Ghost, compact = true)
            }
            DeviceDiagram(g.mode)
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    g.steps.forEachIndexed { i, step ->
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                            verticalAlignment = Alignment.Top
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(22.dp)
                                    .clip(CircleShape)
                                    .background(Yas.Sky.copy(alpha = 0.22f))
                                    .border(1.dp, Yas.Sky, CircleShape),
                                contentAlignment = Alignment.Center
                            ) {
                                YText("${i + 1}", size = 11.sp, color = Yas.SkyText, weight = FontWeight.Bold)
                            }
                            RtlText(step, modifier = Modifier.weight(1f).padding(top = 2.dp), size = 12.sp, color = Yas.Text)
                        }
                    }
                }
            if (g.tabletSteps.isNotEmpty()) {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        RtlText("خطوات التابلت بعد الفورمات (YAS كمالك للجهاز + ADB)", size = 12.sp, weight = FontWeight.Bold, color = Yas.Text)
                        g.tabletSteps.forEachIndexed { i, step ->
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(10.dp),
                                verticalAlignment = Alignment.Top
                            ) {
                                Box(
                                    modifier = Modifier
                                        .size(22.dp)
                                        .clip(CircleShape)
                                        .background(Yas.Success.copy(alpha = 0.18f))
                                        .border(1.dp, Yas.Success, CircleShape),
                                    contentAlignment = Alignment.Center
                                ) {
                                    YText("${i + 1}", size = 11.sp, color = Yas.Success, weight = FontWeight.Bold)
                                }
                                RtlText(step, modifier = Modifier.weight(1f).padding(top = 2.dp), size = 12.sp, color = Yas.Text)
                            }
                        }
                        RtlText("زرار Remove Knox بيوريك الـ QR الرسمي (Alliance Shield) وبعده الخطوات دي -- أول ما تفعّل ADB على التابلت وتوصّله، اضغط تفعيل ADB هنا. الأداة بتشغّل العملية كلها وبتستنى الجهاز لحد 60 ثانية.", size = 11.sp, color = Yas.Muted)
                    }
            }
            if (g.warnings.isNotEmpty()) {
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        g.warnings.forEach { warn ->
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(S6)
                                    .background(Yas.Warning.copy(alpha = 0.12f))
                                    .border(1.dp, Yas.Warning.copy(alpha = 0.45f), S6)
                                    .padding(horizontal = 10.dp, vertical = 8.dp),
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                YText("!", size = 13.sp, color = Yas.WarningText, weight = FontWeight.Bold)
                                RtlText(warn, size = 11.sp, color = Yas.WarningText, modifier = Modifier.weight(1f))
                            }
                        }
                    }
            }
                RtlText("التفاصيل الكاملة والأسئلة الشائعة في تبويب الشرح.", size = 11.sp, color = Yas.Muted)
        }
        }
    }
}

/**
 * The YAS-Provisioning QR sheet shown INSTEAD of the plain confirm dialog when the user
 * presses Remove Knox on T505N / T509: the official provisioning QR (installs "YAS Enable
 * ADB" on the tablet as Device Owner during first-time setup), the full tablet steps in
 * order, and a big "Enable ADB" button. Pressing "Enable ADB" closes this sheet IMMEDIATELY
 * and the caller starts the Remove Knox script, waiting up to 60 seconds for the tablet
 * to connect over ADB (and holding the Allow-USB-debugging window open while it waits).
 *
 * Layout: the card is CENTERED and capped at 560 dp -- on a phone it fills the width, on a
 * tablet it keeps a consistent sheet proportion instead of stretching edge to edge. The QR
 * itself is flexible and proportional (up to 320 dp, locked 10:11) so it stays scannable
 * without dominating the sheet.
 */
@Composable
private fun ProvisioningSheet(
    deviceTitle: String,
    qrRes: Int,
    onDismiss: () -> Unit,
    onEnableAdb: () -> Unit
) {
    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .widthIn(max = 560.dp)
                    .padding(16.dp)
                    .background(Yas.Surface, S8)
                    .border(1.dp, Yas.BorderStrong, S8)
                    .padding(16.dp)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    Column(modifier = Modifier.weight(1f)) {
                        RtlText("QR التجهيز الرسمي — Alliance Shield", size = 15.sp, color = Yas.Text, weight = FontWeight.Bold)
                        RtlText("$deviceTitle · بيثبّت Alliance Shield كمالك للجهاز (Device Owner) وبيفعّل ADB", size = 11.sp, color = Yas.Muted)
                    }
                    YASButton("\u2715", onDismiss, style = BtnStyle.Ghost, compact = true)
                }

                // The official QR, on a clean white background so any scanner reads it.
                // Flexible proportional size: fills the sheet up to a 320 dp cap, always 10:11.
                Box(
                    modifier = Modifier.fillMaxWidth(),
                    contentAlignment = Alignment.Center
                ) {
                    Image(
                        painter = painterResource(qrRes),
                        contentDescription = "Alliance Shield provisioning QR",
                        modifier = Modifier
                            .widthIn(max = 320.dp)
                            .fillMaxWidth()
                            .aspectRatio(10f / 11f)
                            .clip(S8)
                            .background(Color.White)
                            .border(1.dp, Yas.Border, S8)
                            .padding(8.dp)
                    )
                }
                    RtlText("اعمل Scan للـ QR ده بكاميرا التابلت نفسها أثناء الإعداد الأولي (من شاشة الـ QR اللي بتفتح بالدوس على مكان فاضي)", size = 11.sp, color = Yas.Muted)

                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        RtlText("الخطوات بالترتيب", size = 13.sp, weight = FontWeight.Bold, color = Yas.Text)
                        TABLET_QR_STEPS.forEachIndexed { i, step ->
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(10.dp),
                                verticalAlignment = Alignment.Top
                            ) {
                                Box(
                                    modifier = Modifier
                                        .size(22.dp)
                                        .clip(CircleShape)
                                        .background(Yas.Sky.copy(alpha = 0.22f))
                                        .border(1.dp, Yas.Sky, CircleShape),
                                    contentAlignment = Alignment.Center
                                ) {
                                    YText("${i + 1}", size = 11.sp, color = Yas.SkyText, weight = FontWeight.Bold)
                                }
                                RtlText(step, modifier = Modifier.weight(1f).padding(top = 2.dp), size = 12.sp, color = Yas.Text)
                            }
                        }
                    }

                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(S6)
                            .background(Yas.Warning.copy(alpha = 0.12f))
                            .border(1.dp, Yas.Warning.copy(alpha = 0.45f), S6)
                            .padding(horizontal = 10.dp, vertical = 8.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        YText("!", size = 13.sp, color = Yas.WarningText, weight = FontWeight.Bold)
                        RtlText("قفل \"Tablet locked (8133) -- Device Services\" بيشتغل لما باكدج Device Services (Knox Guard) يتشال بأداة تانية من غير إذن. في الأداة دي: زرار X216B مبيلمسوش أبدًا، وزراري T505N / T509 بيعطلوا عميل KG الأول (فمش بيقدر يوصل للسيرفر ويرجّع القفل)، وأي باكدج مالك/إدارة شغال بيتخطى تلقائيًا مع سطر واضح في اللوج. لو القفل اتشغّل قبل كده بأداة تانية: وصّل الجهاز بـ ADB ورجّع الباكدج (pm install-existing وبعدها pm enable لـ com.samsung.android.kgclient) واعمل reboot -- أو افلش الفيرموير الأصلي.", size = 11.sp, color = Yas.WarningText, modifier = Modifier.weight(1f))
                    }

                    YASButton(
                        text = "تفعيل ADB — تشغيل إزالة Knox",
                        onClick = onEnableAdb,
                        modifier = Modifier.fillMaxWidth(),
                        style = BtnStyle.Primary,
                        large = true
                    )
                    YASButton("إغلاق", onDismiss, style = BtnStyle.Secondary, modifier = Modifier.fillMaxWidth(), compact = true)
            }
        }
    }
}

@Composable
private fun CountdownRing(secondsLeft: Int, total: Int, done: Boolean, failed: Boolean) {
    val color = when {
        done -> Yas.Success
        failed -> Yas.DangerText
        else -> Yas.SkyText
    }
    Box(contentAlignment = Alignment.Center) {
        Canvas(modifier = Modifier.size(64.dp)) {
            val stroke = 5.dp.toPx()
            drawArc(
                color = Yas.Border,
                startAngle = 0f, sweepAngle = 360f, useCenter = false,
                style = Stroke(width = stroke)
            )
            drawArc(
                color = color,
                startAngle = -90f,
                sweepAngle = 360f * (secondsLeft.toFloat() / total).coerceIn(0f, 1f),
                useCenter = false,
                style = Stroke(width = stroke, cap = StrokeCap.Round)
            )
        }
        YText(
            if (done) "\u2713" else if (failed) "\u2715" else "$secondsLeft",
            size = 16.sp,
            mono = true,
            weight = FontWeight.Bold,
            color = color
        )
    }
}

/**
 * Guided connection overlay for the X135G (MTK) and Samsung Odin connect buttons.
 * 30-second UI-level countdown, live connection states, the device's own connection steps,
 * and the real protocol log tail. On success it auto-closes and opens the console dock.
 * If the device is not detected in 30 seconds: keeps the checklist visible with Retry/Close.
 */
@Composable
private fun ConnectionOverlay(
    target: GuideTarget,
    state: EdlUiState,
    onStartConnect: () -> Unit,
    onClose: () -> Unit,
    onConnected: () -> Unit
) {
    val g = when (target) {
        GuideTarget.X135G -> guideForTab(1)
        GuideTarget.ODIN -> guideForTab(6)
    }
    val connected = when (target) {
        GuideTarget.X135G -> state.x135gConnected
        GuideTarget.ODIN -> state.odinConnected
    }

    var secondsLeft by remember { mutableIntStateOf(30) }
    var attempts by remember { mutableIntStateOf(0) }

    // Kick the real connect flow once when the overlay opens; Retry re-invokes the SAME
    // callback (attempt key) -- never any new USB/protocol behavior.
    LaunchedEffect(Unit) { onStartConnect() }
    LaunchedEffect(attempts) {
        if (attempts > 0) onStartConnect()
    }
    LaunchedEffect(attempts) {
        secondsLeft = 30
        var elapsed = 0
        while (elapsed < 30) {
            kotlinx.coroutines.delay(1000)
            elapsed += 1
            secondsLeft = 30 - elapsed
        }
    }
    LaunchedEffect(connected) {
        if (connected) {
            kotlinx.coroutines.delay(1200)
            onConnected()
        }
    }

    val phase = when {
        connected -> "CONNECTED"
        secondsLeft <= 0 && !state.isBusy -> "TIMEOUT"
        state.isBusy -> "CONNECTING"
        else -> "WAITING"
    }

    Dialog(onDismissRequest = onClose, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        // Centered card capped at 560 dp -- same proportion rule as the guide/QR sheets.
        Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .widthIn(max = 560.dp)
                .padding(16.dp)
                .background(Yas.Surface, S8)
                .border(1.dp, if (connected) Yas.Success else Yas.BorderStrong, S8)
                .padding(16.dp)
                // v4.4: the TIMEOUT phase lists the full Arabic warnings + Retry row; on a
                // short landscape phone or at a large font scale the Retry button fell off
                // the bottom with no way to reach it -- the sheet is scrollable now.
                .verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Column(modifier = Modifier.weight(1f)) {
                    YText(g.title, size = 15.sp, weight = FontWeight.Bold)
                    RtlText("جاري توصيل الجهاز", size = 11.sp, color = Yas.Muted)
                }
                // v4.4: the chip shrinks first so the ✕ close button never clips off the edge.
                TagChip(g.modeTag, modifier = Modifier.weight(1f, fill = false))
                YASButton("\u2715", onClose, style = BtnStyle.Ghost, compact = true)
            }

            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                CountdownRing(secondsLeft = secondsLeft, total = 30, done = connected, failed = phase == "TIMEOUT")
                Column(verticalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.weight(1f)) {
                    when (phase) {
                        "CONNECTED" -> {
                            StatusBadge("الجهاز متوصل", Yas.Success, pulsing = true)
                            YText(
                                text = if (target == GuideTarget.X135G) {
                                    state.x135gInfoText.ifBlank { "MTK Preloader" }
                                } else {
                                    state.odinDeviceDescription
                                },
                                size = 11.sp, mono = true, color = Yas.TextSoft,
                                maxLines = 2, overflow = TextOverflow.Ellipsis
                            )
                        }
                        "TIMEOUT" -> StatusBadge("انتهى الوقت — الجهاز مظهرش", Yas.DangerText)
                        "CONNECTING" -> StatusBadge("بيحاول الاتصال...", Yas.SkyText, pulsing = true)
                        else -> StatusBadge("في انتظار الجهاز...", Yas.WarningText, pulsing = true)
                    }
                    // Live protocol tail: REAL messages only, straight from the app console.
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .background(Yas.Terminal, S6)
                            .border(1.dp, Yas.Border, S6)
                            .padding(8.dp)
                    ) {
                        state.logs.takeLast(3).forEach { line ->
                            YText(
                                line,
                                size = 10.sp,
                                mono = true,
                                color = logColor(line),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                }
            }

            if (phase == "TIMEOUT") {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        RtlText("راجع دي وحاول تاني:", size = 12.sp, color = Yas.Text, weight = FontWeight.SemiBold)
                        g.warnings.forEach { warn ->
                            RtlText("• $warn", size = 11.sp, color = Yas.WarningText)
                        }
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            YASButton("إعادة المحاولة", { attempts += 1 }, style = BtnStyle.Primary)
                            YASButton("إغلاق", onClose, style = BtnStyle.Secondary)
                        }
                    }
            } else if (phase != "CONNECTED") {
                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        g.steps.take(3).forEachIndexed { i, step ->
                            RtlText("${i + 1}. $step", size = 11.sp, color = Yas.Muted)
                        }
                        RtlText("الدليل الكامل: زرار الدليل فوق.", size = 10.sp, color = Yas.Muted)
                    }
            }
        }
        }
    }
}
