package com.hamad.tvhome.system

import android.view.KeyEvent
import androidx.compose.ui.geometry.Offset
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
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalDensity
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
 * the sofa: the whole screen frosts over, and the controls float on it — a fixed header (clock +
 * round Edit/Settings/Power buttons), then a scrolling area with a card of compact pills (Wi-Fi,
 * Bluetooth, Sleep timer) and a 5-column grid of round toggles, then a thick volume slider pill.
 * Edit mode lets the owner remove and add buttons; the choice is saved in [QsTiles].
 *
 * Focus is the remote's only pointer, so it has to read from three metres: the focused control
 * floods white with a black glyph and lifts; an active connection is Samsung blue.
 */
private object Qs {
    val PanelWidth = 640.dp
    val TopInset = 30.dp
    val BottomInset = 24.dp
    val Drop = 36.dp
    val CardShape = RoundedCornerShape(30.dp)
    val CardPadding = 20.dp
    val Gap = 14.dp
    val RowGap = 18.dp
    /** Keep this much of the panel visible beyond the focused row while scrolling. */
    val ScrollMargin = 28.dp

    val HeaderButton = 46.dp
    val HeaderGlyph = 22.dp

    val PillHeight = 64.dp
    val PillShape = RoundedCornerShape(32.dp)
    val PillIcon = 42.dp
    val PillGlyph = 21.dp

    val Circle = 56.dp
    val CircleGlyph = 24.dp
    val CircleLabelGap = 8.dp
    val Badge = 22.dp

    val SliderHeight = 58.dp
    val SliderShape = RoundedCornerShape(29.dp)
    val SliderGlyph = 24.dp

    /** One UI's active-tile blue (#3E91FF), brighter than tvOS blue so it holds on a TV panel. */
    val Active = Color(0xFF3E91FF)
    /** Edit badges: One UI's remove red and add green. */
    val Remove = Color(0xFFFF453A)
    val Add = Color(0xFF30D158)
    /** Frosted surfaces: milky white over the blurred screen, with a hairline rim. */
    val Glass = Color(0x24FFFFFF)
    val GlassStrong = Color(0x33FFFFFF)
    val Rim = Color(0x2EFFFFFF)
    /** Darkens the frost so white type stays legible over a bright frame. */
    val FrostTint = Color(0x66000000)
    /** Base of the fake frost: nearly opaque, so sharp video does not show through. */
    val FallbackScrim = Color(0xFA000000)
    val IdleLabel = Color(0xC7FFFFFF)

    const val CIRCLE_FOCUS_SCALE = 1.12f
    const val HEADER_FOCUS_SCALE = 1.12f
    const val PILL_FOCUS_SCALE = 1.05f
    const val SLIDER_FOCUS_SCALE = 1.025f
    const val PRESSED_SCALE = 0.94f
    const val COLUMNS = 5
    const val PILLS_PER_ROW = 3
    const val STATUS_POLL_MS = 1_500L
}

private val SELECT_KEYS = setOf(KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_NUMPAD_ENTER)

private enum class RowStyle { Header, Pills, Circles, Slider, EditShown, EditAdd }

private data class QsRow(val style: RowStyle, val kinds: List<CcKind>)

/** A focus position: row, then column within that row. */
private data class Cell(val row: Int, val col: Int)

/** Live state the tiles show, refreshed by polling while the panel is open. */
private data class QsStatus(
    val network: NetworkStatus,
    val volume: VolumeLevel,
    val muted: Boolean,
    val bluetooth: Boolean?,
    val sleepMinutes: Int?,
)

private fun SystemControls.status() = QsStatus(networkStatus(), volume(), isMuted(), bluetoothOn(), sleepMinutesLeft())

/** Normal layout, top to bottom: header, pills (3 a row), round toggles (5 a row), volume. */
private fun normalRows(header: List<CcKind>, shown: List<CcKind>): List<QsRow> = buildList {
    if (header.isNotEmpty()) add(QsRow(RowStyle.Header, header))
    shown.filter { it.pill }.chunked(Qs.PILLS_PER_ROW).forEach { add(QsRow(RowStyle.Pills, it)) }
    shown.filter { !it.pill && !it.wide }.chunked(Qs.COLUMNS).forEach { add(QsRow(RowStyle.Circles, it)) }
    if (CcKind.Volume in shown) add(QsRow(RowStyle.Slider, listOf(CcKind.Volume)))
}

/** Edit layout: a Done button, the shown buttons (select = remove), then the ones to add. */
private fun editRows(shown: List<CcKind>, addable: List<CcKind>): List<QsRow> = buildList {
    add(QsRow(RowStyle.Header, listOf(CcKind.Edit)))
    shown.chunked(Qs.COLUMNS).forEach { add(QsRow(RowStyle.EditShown, it)) }
    addable.chunked(Qs.COLUMNS).forEach { add(QsRow(RowStyle.EditAdd, it)) }
}

/** Keeps focus on a real cell after the rows change (a button was removed or added). */
private fun clamp(cell: Cell, rows: List<QsRow>): Cell {
    if (rows.isEmpty()) return Cell(0, 0)
    val r = cell.row.coerceIn(0, rows.lastIndex)
    return Cell(r, cell.col.coerceIn(0, rows[r].kinds.lastIndex))
}

@Composable
fun ControlCenter(
    state: OverlayState,
    controls: SystemControls,
    frost: ImageBitmap?,
    liveBlur: Boolean = false,
    onSelect: (CcKind) -> Unit,
) {
    val context = LocalContext.current
    val available = remember { controls.availableKinds() }
    val header = remember { available.filter { it.header } }
    var shown by remember { mutableStateOf(QsTiles.load(context, available)) }
    var editing by remember { mutableStateOf(false) }
    val rows = remember(shown, editing) {
        if (editing) editRows(shown, QsTiles.addable(shown, available)) else normalRows(header, shown)
    }
    var focus by remember { mutableStateOf(Cell(if (rows.size > 1) 1 else 0, 0)) }
    // Column to return to after passing through a shorter row (keeps your lane, like One UI).
    var lane by remember { mutableStateOf(0) }
    var pressed by remember { mutableStateOf(false) }
    var status by remember { mutableStateOf(controls.status()) }
    val presence = rememberPresence(state)
    val scroll = rememberScrollState()
    val rowBounds = remember { mutableMapOf<Int, Rect>() }
    var viewport by remember { mutableStateOf<Rect?>(null) }
    val density = LocalDensity.current

    LaunchedEffect(Unit) {
        while (true) {
            delay(Qs.STATUS_POLL_MS)
            status = controls.status()
        }
    }

    // Scroll so the focused row (plus a margin) is inside the viewport. One-shot, no idle frames.
    LaunchedEffect(focus.row, rows) {
        val view = viewport ?: return@LaunchedEffect
        val row = rowBounds[focus.row] ?: return@LaunchedEffect
        val margin = with(density) { Qs.ScrollMargin.toPx() }
        val delta = when {
            focus.row == 0 || rows[focus.row].style == RowStyle.Header -> -scroll.value.toFloat()
            row.bottom + margin > view.bottom -> row.bottom + margin - view.bottom
            row.top - margin < view.top -> row.top - margin - view.top
            else -> 0f
        }
        if (delta != 0f) scroll.animateScrollTo((scroll.value + delta).toInt().coerceIn(0, scroll.maxValue), TvMotion.move())
    }

    fun select(kind: CcKind, style: RowStyle) {
        when {
            style == RowStyle.Header && kind == CcKind.Edit -> {
                editing = !editing
                val next = if (editing) editRows(shown, QsTiles.addable(shown, available)) else normalRows(header, shown)
                focus = clamp(Cell(if (next.size > 1) 1 else 0, 0), next)
                lane = focus.col
            }
            style == RowStyle.EditShown -> {
                shown = shown - kind
                QsTiles.save(context, shown)
            }
            style == RowStyle.EditAdd -> {
                shown = shown + kind
                QsTiles.save(context, shown)
            }
            kind.staysOpen -> {
                controls.perform(kind)
                status = controls.status()
            }
            else -> onSelect(kind)
        }
    }

    // Removing or adding moves buttons between rows: keep focus on a real cell.
    LaunchedEffect(rows) { focus = clamp(focus, rows) }

    OverlayKeys(state) { event ->
        if (rows.isEmpty()) return@OverlayKeys true
        val here = clamp(focus, rows)
        val row = rows[here.row]
        val kind = row.kinds[here.col]
        val isSlider = row.style == RowStyle.Slider
        if (event.keyCode in SELECT_KEYS) {
            // HIG "highlighted": the control dips while held; the action runs on release.
            when (event.action) {
                KeyEvent.ACTION_DOWN -> if (event.repeatCount == 0 && !isSlider) pressed = true
                KeyEvent.ACTION_UP -> if (pressed) {
                    pressed = false
                    select(kind, row.style)
                }
            }
            return@OverlayKeys true
        }
        if (event.action != KeyEvent.ACTION_DOWN) return@OverlayKeys true
        pressed = false
        when (event.keyCode) {
            KeyEvent.KEYCODE_DPAD_UP -> if (here.row > 0) {
                focus = Cell(here.row - 1, lane.coerceAtMost(rows[here.row - 1].kinds.lastIndex))
            }
            KeyEvent.KEYCODE_DPAD_DOWN -> if (here.row < rows.lastIndex) {
                focus = Cell(here.row + 1, lane.coerceAtMost(rows[here.row + 1].kinds.lastIndex))
            }
            KeyEvent.KEYCODE_DPAD_LEFT ->
                if (isSlider) status = status.copy(volume = controls.stepVolume(-1))
                else if (here.col > 0) focus = here.copy(col = here.col - 1).also { lane = it.col }
            KeyEvent.KEYCODE_DPAD_RIGHT ->
                if (isSlider) status = status.copy(volume = controls.stepVolume(+1))
                else if (here.col < row.kinds.lastIndex) focus = here.copy(col = here.col + 1).also { lane = it.col }
            else -> return@OverlayKeys false
        }
        true
    }

    Box(Modifier.fillMaxSize()) {
        FrostLayer(frost, liveBlur, Modifier.fillMaxSize().graphicsLayer { alpha = presence.value.coerceIn(0f, 1f) })

        Column(
            Modifier
                .align(Alignment.TopCenter)
                .fillMaxHeight()
                .padding(top = Qs.TopInset, bottom = Qs.BottomInset)
                .width(Qs.PanelWidth)
                .graphicsLayer {
                    // One UI's panel drops from the top edge and settles.
                    val p = presence.value
                    alpha = p.coerceIn(0f, 1f)
                    translationY = -(1f - p) * Qs.Drop.toPx()
                },
        ) {
            val f = clamp(focus, rows)
            rows.forEachIndexed { r, row ->
                if (row.style == RowStyle.Header) {
                    Header(
                        row.kinds,
                        focusedCol = if (f.row == r) f.col else -1,
                        pressed = pressed,
                        editing = editing,
                        modifier = Modifier.onGloballyPositioned { rowBounds[r] = it.boundsInWindow() },
                    )
                }
            }
            Spacer(Modifier.height(Qs.Gap))
            // Everything under the header scrolls; focus drives the scroll position.
            Column(
                Modifier
                    .weight(1f, fill = false)
                    .onGloballyPositioned { viewport = it.boundsInWindow() }
                    .verticalScroll(scroll, enabled = false)
                    .padding(vertical = 6.dp),
                verticalArrangement = Arrangement.spacedBy(Qs.Gap),
            ) {
                if (editing) {
                    EditSections(rows, f, pressed, rowBounds)
                } else {
                    NormalSections(rows, f, pressed, status, rowBounds)
                }
            }
        }
    }
}

@Composable
private fun NormalSections(rows: List<QsRow>, f: Cell, pressed: Boolean, status: QsStatus, rowBounds: MutableMap<Int, Rect>) {
    val cardRows = rows.withIndex().filter { it.value.style == RowStyle.Pills || it.value.style == RowStyle.Circles }
    if (cardRows.isNotEmpty()) {
        Column(
            Modifier
                .fillMaxWidth()
                .glassSurface(Qs.CardShape, Qs.Glass)
                .padding(Qs.CardPadding),
            verticalArrangement = Arrangement.spacedBy(Qs.RowGap),
        ) {
            cardRows.forEach { (r, row) ->
                val focusedCol = if (f.row == r) f.col else -1
                val track = Modifier.onGloballyPositioned { rowBounds[r] = it.boundsInWindow() }
                if (row.style == RowStyle.Pills) {
                    Row(track, horizontalArrangement = Arrangement.spacedBy(Qs.Gap)) {
                        row.kinds.forEachIndexed { c, kind ->
                            Pill(kind, status, focused = c == focusedCol, held = c == focusedCol && pressed, modifier = Modifier.weight(1f))
                        }
                        repeat(Qs.PILLS_PER_ROW - row.kinds.size) { Spacer(Modifier.weight(1f)) }
                    }
                } else {
                    Row(track) {
                        row.kinds.forEachIndexed { c, kind ->
                            val muted = kind == CcKind.Mute && status.muted
                            CircleToggle(
                                kind,
                                focused = c == focusedCol,
                                held = c == focusedCol && pressed,
                                active = muted,
                                label = if (muted) stringResource(R.string.qs_unmute) else stringResource(kind.label),
                                modifier = Modifier.weight(1f),
                            )
                        }
                        // Short last row keeps the grid's column widths.
                        repeat(Qs.COLUMNS - row.kinds.size) { Spacer(Modifier.weight(1f)) }
                    }
                }
            }
        }
    }
    rows.forEachIndexed { r, row ->
        if (row.style == RowStyle.Slider) {
            VolumeSlider(
                status.volume,
                muted = status.muted,
                focused = f.row == r,
                modifier = Modifier.onGloballyPositioned { rowBounds[r] = it.boundsInWindow() },
            )
        }
    }
}

@Composable
private fun EditSections(rows: List<QsRow>, f: Cell, pressed: Boolean, rowBounds: MutableMap<Int, Rect>) {
    listOf(RowStyle.EditShown, RowStyle.EditAdd).forEach { style ->
        val sectionRows = rows.withIndex().filter { it.value.style == style }
        if (style == RowStyle.EditAdd && sectionRows.isEmpty()) return@forEach
        Column(
            Modifier
                .fillMaxWidth()
                .glassSurface(Qs.CardShape, Qs.Glass)
                .padding(Qs.CardPadding),
            verticalArrangement = Arrangement.spacedBy(Qs.RowGap),
        ) {
            BasicText(
                stringResource(if (style == RowStyle.EditShown) R.string.qs_edit_title else R.string.qs_available),
                style = TvType.Callout.copy(fontWeight = FontWeight.SemiBold),
            )
            if (style == RowStyle.EditShown) {
                BasicText(stringResource(R.string.qs_edit_hint), style = TvType.Caption1.copy(color = Qs.IdleLabel))
            }
            sectionRows.forEach { (r, row) ->
                val focusedCol = if (f.row == r) f.col else -1
                Row(Modifier.onGloballyPositioned { rowBounds[r] = it.boundsInWindow() }) {
                    row.kinds.forEachIndexed { c, kind ->
                        CircleToggle(
                            kind,
                            focused = c == focusedCol,
                            held = c == focusedCol && pressed,
                            active = false,
                            label = stringResource(kind.label),
                            badge = if (style == RowStyle.EditShown) EditBadge.Remove else EditBadge.Add,
                            modifier = Modifier.weight(1f),
                        )
                    }
                    repeat(Qs.COLUMNS - row.kinds.size) { Spacer(Modifier.weight(1f)) }
                }
            }
        }
    }
}

private enum class EditBadge { Remove, Add }

/** The frosted screen behind everything: the blurred screenshot, tinted, or a dark scrim. */
@Composable
private fun FrostLayer(frost: ImageBitmap?, liveBlur: Boolean, modifier: Modifier) {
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
        } else if (liveBlur) {
            Box(Modifier.fillMaxSize().background(Qs.FrostTint))
        } else {
            FakeFrost()
        }
    }
}

/** Stands in for blur when the screen can't be captured: soft pools of colour under a milky veil. */
@Composable
private fun FakeFrost() {
    Box(
        Modifier.fillMaxSize().drawBehind {
            drawRect(Qs.FallbackScrim)
            fun glow(color: Color, x: Float, y: Float, r: Float) {
                val center = Offset(size.width * x, size.height * y)
                val radius = size.width * r
                drawCircle(
                    Brush.radialGradient(listOf(color, Color.Transparent), center, radius),
                    radius,
                    center,
                )
            }
            glow(Color(0x666A4CFF), 0.50f, 0.50f, 0.36f)
            glow(Color(0x732F6BFF), 0.02f, 0.02f, 0.24f)
            glow(Color(0x66A23BE8), 0.98f, 0.05f, 0.22f)
            glow(Color(0x59FF3D7F), 0.98f, 0.98f, 0.24f)
            glow(Color(0x59FF8A2A), 0.02f, 0.98f, 0.22f)
            glow(Color(0x4019C7B5), 0.50f, 1.08f, 0.18f)
        },
    )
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
private fun Header(kinds: List<CcKind>, focusedCol: Int, pressed: Boolean, editing: Boolean, modifier: Modifier) {
    Row(modifier.fillMaxWidth().padding(horizontal = 6.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) { Clock() }
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
            kinds.forEachIndexed { c, kind ->
                val focused = c == focusedCol
                val lift = liftModifier(focused, focused && pressed, Qs.HEADER_FOCUS_SCALE)
                if (editing && kind == CcKind.Edit) {
                    DoneButton(focused, lift)
                } else {
                    RoundGlyph(kind.glyph, Qs.HeaderButton, Qs.HeaderGlyph, focused, active = false, modifier = lift)
                }
            }
        }
    }
}

/** Edit mode's exit: a white-on-blue capsule, the One UI "Done". */
@Composable
private fun DoneButton(focused: Boolean, modifier: Modifier) {
    val bg by animateColorAsState(if (focused) TvColors.FocusedFill else Qs.Active, tween(150), label = "qsDoneBg")
    val fg by animateColorAsState(if (focused) TvColors.FocusedLabel else Color.White, tween(150), label = "qsDoneFg")
    Box(
        modifier
            .height(Qs.HeaderButton)
            .background(bg, RoundedCornerShape(Qs.HeaderButton / 2))
            .padding(horizontal = 22.dp),
        contentAlignment = Alignment.Center,
    ) {
        BasicText(stringResource(R.string.qs_done), style = TvType.Callout.copy(color = fg, fontWeight = FontWeight.SemiBold))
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
private fun RoundGlyph(glyphRes: Int, size: Dp, glyph: Dp, focused: Boolean, active: Boolean, modifier: Modifier = Modifier) {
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
            painterResource(glyphRes),
            contentDescription = null,
            colorFilter = ColorFilter.tint(fg),
            modifier = Modifier.size(glyph),
        )
    }
}

/** One UI's connection pill (compact, three to a row): round icon, title, live status. */
@Composable
private fun Pill(kind: CcKind, status: QsStatus, focused: Boolean, held: Boolean, modifier: Modifier) {
    val network = status.network
    val title = when {
        kind == CcKind.Network && network == NetworkStatus.Ethernet -> stringResource(R.string.sys_cc_network)
        else -> stringResource(kind.label)
    }
    val subtitle: String?
    val active: Boolean
    when (kind) {
        CcKind.Network -> {
            active = network != NetworkStatus.Disconnected
            subtitle = when (network) {
                is NetworkStatus.Wifi -> network.ssid ?: stringResource(R.string.sys_cc_wifi_connected)
                NetworkStatus.Ethernet -> stringResource(R.string.sys_cc_ethernet)
                NetworkStatus.Disconnected -> stringResource(R.string.sys_cc_wifi_off)
            }
        }
        CcKind.Bluetooth -> {
            active = status.bluetooth == true
            subtitle = status.bluetooth?.let { stringResource(if (it) R.string.qs_on else R.string.qs_off) }
        }
        CcKind.SleepTimer -> {
            active = status.sleepMinutes != null
            subtitle = status.sleepMinutes?.let { stringResource(R.string.qs_minutes_left, it) } ?: stringResource(R.string.qs_off)
        }
        else -> {
            active = false
            subtitle = null
        }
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
            .padding(start = 11.dp, end = 14.dp),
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
        Spacer(Modifier.width(10.dp))
        Column(Modifier.weight(1f)) {
            BasicText(
                title,
                style = TvType.Body.copy(color = fg, fontWeight = FontWeight.SemiBold),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (subtitle != null) {
                BasicText(subtitle, style = TvType.Caption2.copy(color = sub), maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
    }
}

/** One UI's round quick toggle with its label underneath; in Edit mode it wears a −/+ badge. */
@Composable
private fun CircleToggle(
    kind: CcKind,
    focused: Boolean,
    held: Boolean,
    active: Boolean,
    label: String,
    modifier: Modifier,
    badge: EditBadge? = null,
) {
    val s = liftScale(focused, held, Qs.CIRCLE_FOCUS_SCALE)
    val labelColor by animateColorAsState(if (focused) Color.White else Qs.IdleLabel, tween(150), label = "qsLabel")
    Column(
        modifier.graphicsLayer { scaleX = s; scaleY = s },
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Box {
            RoundGlyph(kind.glyph, Qs.Circle, Qs.CircleGlyph, focused, active)
            if (badge != null) {
                Box(
                    Modifier
                        .align(Alignment.TopEnd)
                        .offset(x = 6.dp, y = (-4).dp)
                        .size(Qs.Badge)
                        .background(if (badge == EditBadge.Remove) Qs.Remove else Qs.Add, CircleShape)
                        .border(1.5.dp, Color(0x99000000), CircleShape),
                    contentAlignment = Alignment.Center,
                ) {
                    Image(
                        painterResource(if (badge == EditBadge.Remove) R.drawable.sys_minus else R.drawable.sys_plus),
                        contentDescription = null,
                        colorFilter = ColorFilter.tint(Color.White),
                        modifier = Modifier.size(14.dp),
                    )
                }
            }
        }
        Spacer(Modifier.height(Qs.CircleLabelGap))
        BasicText(
            label,
            style = TvType.Caption1.copy(
                color = labelColor,
                fontWeight = if (focused) FontWeight.SemiBold else FontWeight.Medium,
                textAlign = TextAlign.Center,
            ),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(horizontal = 2.dp),
        )
    }
}

/** One UI's thick slider pill: the fill carries the speaker glyph; LEFT/RIGHT step the volume. */
@Composable
private fun VolumeSlider(level: VolumeLevel, muted: Boolean, focused: Boolean, modifier: Modifier) {
    val fraction = if (muted) 0f else level.fraction
    val fill by animateFloatAsState(fraction, TvMotion.move(), label = "qsVolume")
    val s = liftScale(focused, false, Qs.SLIDER_FOCUS_SCALE)
    val ring by animateColorAsState(if (focused) Color.White else Qs.Rim, tween(150), label = "qsRing")
    val percent = (fraction * 100).toInt()
    // The glyph sits on the fill once there is enough of it, so it turns dark like One UI.
    val glyphOnFill = fraction > 0.08f
    Box(
        modifier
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
            painterResource(if (muted) R.drawable.sys_mute else CcKind.Volume.glyph),
            contentDescription = null,
            colorFilter = ColorFilter.tint(if (glyphOnFill) Color(0xFF1C1C1E) else Color.White),
            modifier = Modifier.size(Qs.SliderGlyph).align(Alignment.CenterStart),
        )
        BasicText(
            if (muted) stringResource(R.string.qs_unmute) else "$percent",
            style = TvType.Callout.copy(
                color = if (fraction > 0.9f) Color(0xFF1C1C1E) else Color.White,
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
