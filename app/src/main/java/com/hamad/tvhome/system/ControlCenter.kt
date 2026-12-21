package com.hamad.tvhome.system

import android.view.KeyEvent
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.hamad.tvhome.R
import com.hamad.tvhome.design.TvColors
import com.hamad.tvhome.design.TvMotion
import com.hamad.tvhome.design.TvType
import kotlinx.coroutines.delay
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Quick settings, redesigned after Samsung One UI's quick panel and scaled for a TV seen from
 * the sofa: the whole screen frosts over, and the controls float on it in three groups —
 * a header (clock + small round Settings/Power buttons), a card with the big Wi-Fi/Bluetooth
 * pills and a grid of round toggles, then a thick volume slider pill.
 *
 * Focus is the remote's only pointer, so it has to read from three metres: the focused control
 * floods white with a black glyph and lifts; an active connection is Samsung blue.
 */
private object Qs {
    val PanelWidth = 620.dp
    val TopInset = 30.dp
    val Drop = 36.dp
    val CardShape = RoundedCornerShape(30.dp)
    val CardPadding = 20.dp
    val Gap = 14.dp

    val HeaderButton = 46.dp
    val HeaderGlyph = 22.dp

    val PillHeight = 76.dp
    val PillShape = RoundedCornerShape(38.dp)
    val PillIcon = 50.dp
    val PillGlyph = 24.dp

    val Circle = 62.dp
    val CircleGlyph = 26.dp
    val CircleLabelGap = 8.dp

    val SliderHeight = 58.dp
    val SliderShape = RoundedCornerShape(29.dp)
    val SliderGlyph = 24.dp

    /** One UI's active-tile blue (#3E91FF), brighter than tvOS blue so it holds on a TV panel. */
    val Active = Color(0xFF3E91FF)
    /** Frosted surfaces: milky white over the blurred screen, with a hairline rim. */
    val Glass = Color(0x24FFFFFF)
    val GlassStrong = Color(0x33FFFFFF)
    val Rim = Color(0x2EFFFFFF)
    /** Darkens the frost so white type stays legible over a bright frame. */
    val FrostTint = Color(0x66000000)
    /** Used when the box can't capture the screen (Android 10 and older, secure windows). */
    val FallbackScrim = Color(0xE0101014)
    val IdleLabel = Color(0xC7FFFFFF)

    const val CIRCLE_FOCUS_SCALE = 1.12f
    const val HEADER_FOCUS_SCALE = 1.12f
    const val PILL_FOCUS_SCALE = 1.05f
    const val SLIDER_FOCUS_SCALE = 1.025f
    const val PRESSED_SCALE = 0.94f
    const val COLUMNS = 4
    const val STATUS_POLL_MS = 1_500L
}

private val SELECT_KEYS = setOf(KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_NUMPAD_ENTER)

private enum class RowStyle { Header, Pills, Circles, Slider }

private data class QsRow(val style: RowStyle, val kinds: List<CcKind>)

/** A focus position: row, then column within that row. */
private data class Cell(val row: Int, val col: Int)

private val HEADER_KINDS = listOf(CcKind.Settings, CcKind.Sleep)
private val PILL_KINDS = listOf(CcKind.Network, CcKind.Bluetooth)

/** Groups the available controls into the One UI layout, top to bottom. */
private fun layoutRows(kinds: List<CcKind>): List<QsRow> {
    val header = HEADER_KINDS.filter { it in kinds }
    val pills = PILL_KINDS.filter { it in kinds }
    val circles = kinds.filter { it !in HEADER_KINDS && it !in PILL_KINDS && it != CcKind.Volume }
    return buildList {
        if (header.isNotEmpty()) add(QsRow(RowStyle.Header, header))
        if (pills.isNotEmpty()) add(QsRow(RowStyle.Pills, pills))
        circles.chunked(Qs.COLUMNS).forEach { add(QsRow(RowStyle.Circles, it)) }
        if (CcKind.Volume in kinds) add(QsRow(RowStyle.Slider, listOf(CcKind.Volume)))
    }
}

/** Where focus lands when the panel opens: the first pill, else the first control. */
private fun firstCell(rows: List<QsRow>): Cell =
    Cell(rows.indexOfFirst { it.style == RowStyle.Pills }.coerceAtLeast(0), 0)

@Composable
fun ControlCenter(
    state: OverlayState,
    controls: SystemControls,
    frost: ImageBitmap?,
    onSelect: (CcKind) -> Unit,
) {
    val rows = remember { layoutRows(controls.availableKinds()) }
    var focus by remember { mutableStateOf(firstCell(rows)) }
    // Column to return to after passing through a shorter row (keeps your lane, like One UI).
    var lane by remember { mutableStateOf(focus.col) }
    var pressed by remember { mutableStateOf(false) }
    var network by remember { mutableStateOf(controls.networkStatus()) }
    var volume by remember { mutableStateOf(controls.volume()) }
    val presence = rememberPresence(state)

    LaunchedEffect(Unit) {
        while (true) {
            delay(Qs.STATUS_POLL_MS)
            network = controls.networkStatus()
            volume = controls.volume()
        }
    }

    OverlayKeys(state) { event ->
        if (rows.isEmpty()) return@OverlayKeys true
        val row = rows[focus.row]
        val kind = row.kinds[focus.col]
        if (event.keyCode in SELECT_KEYS) {
            // HIG "highlighted": the control dips while held; the action runs on release.
            when (event.action) {
                KeyEvent.ACTION_DOWN -> if (event.repeatCount == 0 && kind != CcKind.Volume) pressed = true
                KeyEvent.ACTION_UP -> if (pressed) {
                    pressed = false
                    onSelect(kind)
                }
            }
            return@OverlayKeys true
        }
        if (event.action != KeyEvent.ACTION_DOWN) return@OverlayKeys true
        pressed = false
        when (event.keyCode) {
            KeyEvent.KEYCODE_DPAD_UP -> if (focus.row > 0) {
                focus = Cell(focus.row - 1, lane.coerceAtMost(rows[focus.row - 1].kinds.lastIndex))
            }
            KeyEvent.KEYCODE_DPAD_DOWN -> if (focus.row < rows.lastIndex) {
                focus = Cell(focus.row + 1, lane.coerceAtMost(rows[focus.row + 1].kinds.lastIndex))
            }
            KeyEvent.KEYCODE_DPAD_LEFT ->
                if (kind == CcKind.Volume) volume = controls.stepVolume(-1)
                else if (focus.col > 0) focus = focus.copy(col = focus.col - 1).also { lane = it.col }
            KeyEvent.KEYCODE_DPAD_RIGHT ->
                if (kind == CcKind.Volume) volume = controls.stepVolume(+1)
                else if (focus.col < row.kinds.lastIndex) focus = focus.copy(col = focus.col + 1).also { lane = it.col }
            else -> return@OverlayKeys false
        }
        true
    }

    Box(Modifier.fillMaxSize()) {
        FrostLayer(frost, Modifier.fillMaxSize().graphicsLayer { alpha = presence.value.coerceIn(0f, 1f) })

        Column(
            Modifier
                .align(Alignment.TopCenter)
                .padding(top = Qs.TopInset)
                .width(Qs.PanelWidth)
                .graphicsLayer {
                    // One UI's panel drops from the top edge and settles.
                    val p = presence.value
                    alpha = p.coerceIn(0f, 1f)
                    translationY = -(1f - p) * Qs.Drop.toPx()
                },
            verticalArrangement = Arrangement.spacedBy(Qs.Gap),
        ) {
            rows.forEachIndexed { r, row ->
                if (row.style == RowStyle.Header) {
                    Header(row.kinds, focusedCol = if (focus.row == r) focus.col else -1, pressed)
                }
            }
            val cardRows = rows.withIndex().filter { it.value.style == RowStyle.Pills || it.value.style == RowStyle.Circles }
            if (cardRows.isNotEmpty()) {
                Column(
                    Modifier
                        .fillMaxWidth()
                        .glassSurface(Qs.CardShape, Qs.Glass)
                        .padding(Qs.CardPadding),
                    verticalArrangement = Arrangement.spacedBy(18.dp),
                ) {
                    cardRows.forEach { (r, row) ->
                        val focusedCol = if (focus.row == r) focus.col else -1
                        when (row.style) {
                            RowStyle.Pills -> Row(horizontalArrangement = Arrangement.spacedBy(Qs.Gap)) {
                                row.kinds.forEachIndexed { c, kind ->
                                    Pill(
                                        kind, network.takeIf { kind == CcKind.Network },
                                        focused = c == focusedCol, held = c == focusedCol && pressed,
                                        modifier = Modifier.weight(1f),
                                    )
                                }
                                if (row.kinds.size == 1) Spacer(Modifier.weight(1f))
                            }
                            else -> Row {
                                row.kinds.forEachIndexed { c, kind ->
                                    CircleToggle(kind, focused = c == focusedCol, held = c == focusedCol && pressed, Modifier.weight(1f))
                                }
                                // Short last row keeps the grid's column widths.
                                repeat(Qs.COLUMNS - row.kinds.size) { Spacer(Modifier.weight(1f)) }
                            }
                        }
                    }
                }
            }
            rows.forEachIndexed { r, row ->
                if (row.style == RowStyle.Slider) VolumeSlider(volume, focused = focus.row == r)
            }
        }
    }
}

/** The frosted screen behind everything: the blurred screenshot, tinted, or a dark scrim. */
@Composable
private fun FrostLayer(frost: ImageBitmap?, modifier: Modifier) {
    Box(modifier) {
        if (frost != null) {
            Image(frost, contentDescription = null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
            Box(
                Modifier
                    .fillMaxSize()
                    .background(Qs.FrostTint)
                    .background(
                        Brush.verticalGradient(0f to Color(0x59000000), 0.6f to Color.Transparent, 1f to Color(0x40000000)),
                    ),
            )
        } else {
            Box(Modifier.fillMaxSize().background(Qs.FallbackScrim))
        }
    }
}

/** A milky glass surface with a hairline rim, lighter at the top edge like One UI's cards. */
private fun Modifier.glassSurface(shape: Shape, fill: Color): Modifier = this
    .background(fill, shape)
    .background(Brush.verticalGradient(0f to Color(0x14FFFFFF), 0.5f to Color.Transparent), shape)
    .border(1.dp, Qs.Rim, shape)

@Composable
private fun liftScale(focused: Boolean, held: Boolean, focusScale: Float): Float {
    val target = when {
        held -> Qs.PRESSED_SCALE
        focused -> focusScale
        else -> 1f
    }
    val s by animateFloatAsState(target, TvMotion.focus(), label = "qsLift")
    return s
}

@Composable
private fun Header(kinds: List<CcKind>, focusedCol: Int, pressed: Boolean) {
    Row(Modifier.fillMaxWidth().padding(horizontal = 6.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) { Clock() }
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            kinds.forEachIndexed { c, kind ->
                val focused = c == focusedCol
                RoundGlyph(
                    kind = kind,
                    size = Qs.HeaderButton,
                    glyph = Qs.HeaderGlyph,
                    focused = focused,
                    active = false,
                    modifier = liftModifier(focused, focused && pressed, Qs.HEADER_FOCUS_SCALE),
                )
            }
        }
    }
}

@Composable
private fun liftModifier(focused: Boolean, held: Boolean, scale: Float): Modifier {
    val s = liftScale(focused, held, scale)
    return Modifier.graphicsLayer {
        scaleX = s
        scaleY = s
    }
}

/** A round glyph button: glass idle, Samsung blue when on, white with a black glyph when focused. */
@Composable
private fun RoundGlyph(kind: CcKind, size: Dp, glyph: Dp, focused: Boolean, active: Boolean, modifier: Modifier = Modifier) {
    val bg by animateColorAsState(
        when {
            focused -> TvColors.FocusedFill
            active -> Qs.Active
            else -> Qs.GlassStrong
        },
        tween(150), label = "qsCircleBg",
    )
    val fg by animateColorAsState(if (focused) TvColors.FocusedLabel else Color.White, tween(150), label = "qsCircleFg")
    Box(
        modifier
            .size(size)
            .graphicsLayer {
                shadowElevation = if (focused) 18.dp.toPx() else 0f
                shape = CircleShape
                clip = true
            }
            .background(bg, CircleShape)
            .border(1.dp, if (focused) Color.Transparent else Qs.Rim, CircleShape),
        contentAlignment = Alignment.Center,
    ) {
        Image(
            painterResource(kind.glyph),
            contentDescription = null,
            colorFilter = ColorFilter.tint(fg),
            modifier = Modifier.size(glyph),
        )
    }
}

/** One UI's big connection pill: round icon, title, live status. */
@Composable
private fun Pill(kind: CcKind, network: NetworkStatus?, focused: Boolean, held: Boolean, modifier: Modifier) {
    val active = network != null && network != NetworkStatus.Disconnected
    val title = when (network) {
        NetworkStatus.Ethernet -> stringResource(R.string.sys_cc_network)
        else -> stringResource(kind.label)
    }
    val subtitle = when (network) {
        null -> null
        is NetworkStatus.Wifi -> network.ssid ?: stringResource(R.string.sys_cc_wifi_connected)
        NetworkStatus.Ethernet -> stringResource(R.string.sys_cc_ethernet)
        NetworkStatus.Disconnected -> stringResource(R.string.sys_cc_wifi_off)
    }
    val s = liftScale(focused, held, Qs.PILL_FOCUS_SCALE)
    val bg by animateColorAsState(if (focused) TvColors.FocusedFill else Qs.Glass, tween(150), label = "qsPillBg")
    val fg by animateColorAsState(if (focused) TvColors.FocusedLabel else Color.White, tween(150), label = "qsPillFg")
    val sub by animateColorAsState(
        if (focused) TvColors.FocusedSecondaryLabel else Qs.IdleLabel, tween(150), label = "qsPillSub",
    )
    val iconBg = when {
        active -> Qs.Active
        focused -> Color(0x1A000000)
        else -> Qs.GlassStrong
    }
    val iconFg = if (active || !focused) Color.White else TvColors.FocusedLabel
    Row(
        modifier
            .height(Qs.PillHeight)
            .graphicsLayer {
                scaleX = s; scaleY = s
                shadowElevation = if (focused) 20.dp.toPx() else 0f
                shape = Qs.PillShape
                clip = true
            }
            .background(bg, Qs.PillShape)
            .border(1.dp, if (focused) Color.Transparent else Qs.Rim, Qs.PillShape)
            .padding(start = 13.dp, end = 20.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.size(Qs.PillIcon).background(iconBg, CircleShape), contentAlignment = Alignment.Center) {
            Image(
                painterResource(kind.glyph),
                contentDescription = null,
                colorFilter = ColorFilter.tint(iconFg),
                modifier = Modifier.size(Qs.PillGlyph),
            )
        }
        Spacer(Modifier.width(14.dp))
        Column(Modifier.weight(1f)) {
            BasicText(
                title,
                style = TvType.Callout.copy(color = fg, fontWeight = FontWeight.SemiBold),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (subtitle != null) {
                BasicText(subtitle, style = TvType.Caption1.copy(color = sub), maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
    }
}

/** One UI's round quick toggle with its label underneath. */
@Composable
private fun CircleToggle(kind: CcKind, focused: Boolean, held: Boolean, modifier: Modifier) {
    val s = liftScale(focused, held, Qs.CIRCLE_FOCUS_SCALE)
    val label by animateColorAsState(if (focused) Color.White else Qs.IdleLabel, tween(150), label = "qsLabel")
    Column(
        modifier.graphicsLayer { scaleX = s; scaleY = s },
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        RoundGlyph(kind, Qs.Circle, Qs.CircleGlyph, focused, active = false)
        Spacer(Modifier.height(Qs.CircleLabelGap))
        BasicText(
            stringResource(kind.label),
            style = TvType.Caption1.copy(
                color = label,
                fontWeight = if (focused) FontWeight.SemiBold else FontWeight.Medium,
                textAlign = TextAlign.Center,
            ),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(horizontal = 4.dp),
        )
    }
}

/** One UI's thick slider pill: the fill carries the speaker glyph; LEFT/RIGHT step the volume. */
@Composable
private fun VolumeSlider(level: VolumeLevel, focused: Boolean) {
    val fill by animateFloatAsState(level.fraction, TvMotion.move(), label = "qsVolume")
    val s = liftScale(focused, false, Qs.SLIDER_FOCUS_SCALE)
    val ring by animateColorAsState(if (focused) Color.White else Qs.Rim, tween(150), label = "qsRing")
    val percent = (level.fraction * 100).toInt()
    // The glyph sits on the fill once there is enough of it, so it turns dark like One UI.
    val glyphOnFill = level.fraction > 0.08f
    Box(
        Modifier
            .fillMaxWidth()
            .height(Qs.SliderHeight)
            .graphicsLayer {
                scaleX = s; scaleY = s
                shadowElevation = if (focused) 20.dp.toPx() else 0f
                shape = Qs.SliderShape
                clip = true
            }
            // Drawn, not laid out: the fill changes every step and must not trigger a relayout.
            .drawBehind {
                drawRect(Qs.Glass)
                val w = size.width * fill.coerceIn(0f, 1f)
                if (w > 0f) {
                    val h = size.height
                    drawRoundRect(
                        Color(0xF2FFFFFF),
                        size = Size(maxOf(w, h), h),
                        cornerRadius = CornerRadius(h / 2f),
                    )
                }
            }
            .border(if (focused) 2.5.dp else 1.dp, ring, Qs.SliderShape)
            .padding(horizontal = 20.dp),
    ) {
        Image(
            painterResource(CcKind.Volume.glyph),
            contentDescription = null,
            colorFilter = ColorFilter.tint(if (glyphOnFill) Color(0xFF1C1C1E) else Color.White),
            modifier = Modifier.size(Qs.SliderGlyph).align(Alignment.CenterStart),
        )
        BasicText(
            "$percent",
            style = TvType.Callout.copy(
                color = if (level.fraction > 0.9f) Color(0xFF1C1C1E) else Color.White,
                fontWeight = FontWeight.SemiBold,
            ),
            modifier = Modifier.align(Alignment.CenterEnd),
        )
    }
}

@Composable
private fun Clock() {
    val context = LocalContext.current
    val now by produceState(System.currentTimeMillis()) {
        while (true) {
            delay(MINUTE_MS - value % MINUTE_MS)
            value = System.currentTimeMillis()
        }
    }
    val is24h = android.text.format.DateFormat.is24HourFormat(context)
    // English UI with Western digits regardless of the box's Arabic locale.
    val time = remember(now, is24h) {
        SimpleDateFormat(if (is24h) "H:mm" else "h:mm", Locale.ENGLISH).format(Date(now))
    }
    val date = remember(now) { SimpleDateFormat("EEE, MMMM d", Locale.ENGLISH).format(Date(now)) }
    BasicText(time, style = TvType.Title1.copy(fontWeight = FontWeight.Normal), maxLines = 1)
    BasicText(date, style = TvType.Callout.copy(color = Qs.IdleLabel), maxLines = 1)
}

private const val MINUTE_MS = 60_000L
