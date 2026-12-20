package com.hamad.tvhome.lock

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.view.KeyEvent as AndroidKeyEvent
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.border
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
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
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.runtime.CompositionLocalProvider
import androidx.core.graphics.drawable.toBitmap
import com.hamad.tvhome.MainActivity
import com.hamad.tvhome.design.TvButton
import com.hamad.tvhome.design.TvColors
import com.hamad.tvhome.design.TvDims
import com.hamad.tvhome.design.TvShapes
import com.hamad.tvhome.design.TvRow
import com.hamad.tvhome.design.TvType
import com.hamad.tvhome.design.tvLift
import com.hamad.tvhome.design.LiquidGlass.liquidGlass
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * tvOS-style passcode screen for App Lock. Works with the D-pad keypad on screen and with the
 * remote's number keys (0–9 type, Delete/Back erase). Modes:
 *  OPEN   – app was launched from Home/Search/Switcher; on success it is opened.
 *  GUARD  – a locked app came to the front some other way; success reveals it, Cancel goes Home.
 *  REMOVE – stop locking an app (needs the passcode).
 *  LOCK   – lock an app; asks the user to choose a passcode first when there is none.
 *  MANAGE – App Lock settings: locked apps, change passcode, turn off.
 */
class AppLockActivity : ComponentActivity() {

    private enum class Step { Verify, Choose, Confirm, Manage }

    private lateinit var store: AppLockStore
    private var mode = MODE_MANAGE
    private var target: String? = null
    private var done = false
    /** Guarding a system page (Settings App info, uninstall, Accessibility): target is "page#package". */
    private var isPage = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        store = AppLockStore(this)
        mode = intent.getStringExtra(EXTRA_MODE) ?: MODE_MANAGE
        target = intent.getStringExtra(EXTRA_PACKAGE)
        isPage = target?.contains('#') == true
        val first = when {
            !store.hasPasscode -> Step.Choose
            mode == MODE_LOCK -> { target?.let { store.setLocked(it, true) }; finish(); return }
            else -> Step.Verify
        }
        val (label, art) = appInfo(target?.substringAfter('#'))
        setContent {
            CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
                LockScreen(first, label, art)
            }
        }
    }

    /** The guard asked again for another app or page while this screen was up: start over for it. */
    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        if (intent.getStringExtra(EXTRA_PACKAGE) != target || (intent.getStringExtra(EXTRA_MODE) ?: MODE_MANAGE) != mode) {
            setIntent(intent)
            recreate()
        }
    }

    override fun onResume() {
        super.onResume()
        if (mode == MODE_GUARD || mode == MODE_OPEN) LockGuard.showingFor = target
        // The black shield covered the app while this screen opened; drop it once this has drawn.
        window.decorView.post { LockShield.hide() }
    }

    override fun onPause() {
        if (LockGuard.showingFor == target) LockGuard.showingFor = null
        super.onPause()
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() = cancel()

    /** Back with nothing typed, or Cancel: a lock screen never reveals what it covers, it goes Home. */
    private fun cancel() {
        if (mode == MODE_GUARD || mode == MODE_OPEN) goHome()
        finish()
    }

    /** A guarded app must never be left uncovered: leaving this screen in any way other than the passcode goes Home. */
    override fun onUserLeaveHint() {
        super.onUserLeaveHint()
        if (mode == MODE_GUARD && !done) goHome()
    }

    private fun goHome() {
        runCatching {
            startActivity(
                Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME)
                    .setClass(this, MainActivity::class.java)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            )
        }
    }

    /** Called once the passcode is right (or newly chosen). Returns true when the screen is done. */
    private fun unlocked(): Boolean {
        val pkg = target
        when (mode) {
            MODE_OPEN -> {
                pkg?.let(store::markUnlocked)
                val open = if (Build.VERSION.SDK_INT >= 33) {
                    intent.getParcelableExtra(EXTRA_INTENT, Intent::class.java)
                } else {
                    @Suppress("DEPRECATION") intent.getParcelableExtra(EXTRA_INTENT)
                }
                open?.let { runCatching { startActivity(it.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) } }
            }
            MODE_GUARD -> pkg?.let(store::markUnlocked)
            MODE_REMOVE -> pkg?.let { store.setLocked(it, false) }
            MODE_LOCK -> pkg?.let { store.setLocked(it, true) }
            MODE_MANAGE -> return false
        }
        done = true
        finish()
        return true
    }

    /** The app's tile art, plus a tiny copy of it that the screen stretches into a soft wash. */
    private class AppArt(val icon: ImageBitmap?, val wash: ImageBitmap?)

    private fun appInfo(pkg: String?): Pair<String?, AppArt> {
        pkg ?: return null to AppArt(null, null)
        return runCatching {
            val pm = packageManager
            val ai = pm.getApplicationInfo(pkg, 0)
            val art = pm.getApplicationBanner(ai) ?: pm.getApplicationIcon(ai)
            val wide = art.intrinsicWidth > art.intrinsicHeight
            val icon = art.toBitmap(320, if (wide) 180 else 320)
            val wash = android.graphics.Bitmap.createScaledBitmap(icon, 12, if (wide) 7 else 12, true)
            pm.getApplicationLabel(ai).toString() to AppArt(icon.asImageBitmap(), wash.asImageBitmap())
        }.getOrDefault(null to AppArt(null, null))
    }

    // ---------------------------------------------------------------- UI

    @Composable
    private fun LockScreen(first: Step, label: String?, art: AppArt) {
        var step by remember { mutableStateOf(first) }
        var pin by remember { mutableStateOf("") }
        var chosen by remember { mutableStateOf("") }
        var message by remember { mutableStateOf<String?>(null) }
        var lockout by remember { mutableIntStateOf(store.lockoutSeconds()) }
        var busy by remember { mutableStateOf(false) }
        val shake = remember { Animatable(0f) }
        val scope = rememberCoroutineScope()

        LaunchedEffect(lockout) {
            if (lockout > 0) { delay(1000); lockout = store.lockoutSeconds() }
        }

        fun shakeIt() {
            scope.launch {
                for (x in listOf(30f, -26f, 20f, -14f, 8f, -3f, 0f)) shake.animateTo(x, tween(45))
            }
        }

        fun submit(code: String) {
            when (step) {
                Step.Verify -> {
                    if (store.check(code)) {
                        if (!unlocked()) { step = Step.Manage; message = null }
                    } else {
                        lockout = store.lockoutSeconds()
                        message = if (lockout > 0) null else "Incorrect passcode"
                        shakeIt()
                    }
                }
                Step.Choose -> { chosen = code; step = Step.Confirm; message = null }
                Step.Confirm -> {
                    if (code == chosen) {
                        store.setPasscode(code)
                        if (mode == MODE_MANAGE) { step = Step.Manage; message = "Passcode saved" }
                        else unlocked()
                    } else {
                        step = Step.Choose; message = "Passcodes didn't match. Try again."
                        shakeIt()
                    }
                }
                Step.Manage -> Unit
            }
            pin = ""
            busy = false
        }

        fun type(d: Char) {
            if (lockout > 0 || busy || step == Step.Manage) return
            if (pin.length < PIN_LENGTH) {
                pin += d
                message = null
                if (pin.length == PIN_LENGTH) {
                    busy = true
                    val code = pin
                    // Long enough for the fourth dot to land before it is checked.
                    scope.launch { delay(180); submit(code) }
                }
            }
        }

        fun erase(): Boolean {
            if (pin.isEmpty() || busy) return false
            pin = pin.dropLast(1)
            return true
        }

        Box(
            Modifier
                .fillMaxSize()
                .background(Color.Black)
                .onPreviewKeyEvent { e ->
                    if (step == Step.Manage) return@onPreviewKeyEvent false
                    if (e.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
                    val code = e.nativeKeyEvent.keyCode
                    when {
                        code in AndroidKeyEvent.KEYCODE_0..AndroidKeyEvent.KEYCODE_9 -> {
                            type('0' + (code - AndroidKeyEvent.KEYCODE_0)); true
                        }
                        code in AndroidKeyEvent.KEYCODE_NUMPAD_0..AndroidKeyEvent.KEYCODE_NUMPAD_9 -> {
                            type('0' + (code - AndroidKeyEvent.KEYCODE_NUMPAD_0)); true
                        }
                        e.key == Key.Backspace || code == AndroidKeyEvent.KEYCODE_DEL ||
                            code == AndroidKeyEvent.KEYCODE_FORWARD_DEL -> { erase(); true }
                        e.key == Key.Back || code == AndroidKeyEvent.KEYCODE_ESCAPE -> {
                            if (!erase()) cancel(); true
                        }
                        else -> false
                    }
                },
            contentAlignment = Alignment.Center,
        ) {
            LockBackdrop(art)
            if (step == Step.Manage) {
                ManageScreen(message) { step = Step.Choose; message = null }
                return@Box
            }
            Row(
                Modifier.fillMaxSize().padding(horizontal = LockDims.SideMargin),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                // Leading half: what is locked, and the passcode so far.
                Column(Modifier.weight(1f), horizontalAlignment = Alignment.CenterHorizontally) {
                    AppBadge(art.icon)
                    Spacer(Modifier.height(22.dp))
                    BasicText(
                        when (step) {
                            Step.Choose -> "Choose a Passcode"
                            Step.Confirm -> "Verify Passcode"
                            else -> label ?: "Enter Passcode"
                        },
                        style = TvType.Title3.copy(textAlign = TextAlign.Center),
                        maxLines = 1,
                    )
                    Spacer(Modifier.height(8.dp))
                    val warn = lockout > 0 || (message != null && message != "Passcode saved")
                    BasicText(
                        when {
                            lockout > 0 -> "Too many attempts. Try again in ${lockout}s."
                            message != null -> message.orEmpty()
                            step == Step.Choose && mode != MODE_MANAGE -> "Choose a 4-digit passcode for App Lock."
                            step == Step.Choose -> "Use the keypad or the number keys on your remote."
                            step == Step.Confirm -> "Enter the same passcode again."
                            isPage -> "Enter your passcode to change this in Settings."
                            label != null && mode == MODE_REMOVE -> "Enter your passcode to unlock $label."
                            label != null -> "Locked. Enter your passcode to open."
                            else -> "Enter your App Lock passcode."
                        },
                        style = TvType.Caption1.copy(
                            color = if (warn) TvColors.Red else TvColors.SecondaryLabel,
                            textAlign = TextAlign.Center,
                        ),
                    )
                    Spacer(Modifier.height(30.dp))
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(LockDims.DotGap),
                        modifier = Modifier.graphicsLayer { translationX = shake.value },
                    ) {
                        repeat(PIN_LENGTH) { i -> PinDot(filled = i < pin.length, error = warn && pin.isEmpty()) }
                    }
                }
                // Trailing half: the keypad on a glass platter.
                Box(Modifier.weight(1f), contentAlignment = Alignment.Center) {
                    Keypad(enabled = lockout == 0 && !busy, onDigit = ::type, onDelete = { erase() }, onCancel = ::cancel)
                }
            }
        }
    }

    /**
     * The locked app's own artwork stretched from a tiny copy (a cheap, smooth blur that works on
     * Android 11), under a dark scrim and a vignette so white type reads on any picture.
     */
    @Composable
    private fun LockBackdrop(art: AppArt) {
        art.wash?.let {
            Image(
                it, null,
                Modifier.fillMaxSize(),
                contentScale = ContentScale.Crop,
                filterQuality = FilterQuality.High,
                alpha = 0.9f,
            )
        } ?: Box(Modifier.fillMaxSize().background(TvColors.AppBackground))
        Box(
            Modifier.fillMaxSize().background(
                Brush.verticalGradient(0f to Color(0x8C000000), 0.55f to Color(0xB8000000), 1f to Color(0xE6000000)),
            ),
        )
        Box(
            Modifier.fillMaxSize().background(
                Brush.radialGradient(0.55f to Color.Transparent, 1f to Color(0x99000000)),
            ),
        )
    }

    /** The locked app's tile, large, with a padlock badge on its corner. */
    @Composable
    private fun AppBadge(icon: ImageBitmap?) {
        Box(Modifier.size(width = LockDims.TileW + 16.dp, height = LockDims.TileH + 16.dp)) {
            Box(
                Modifier
                    .align(Alignment.Center)
                    .size(width = LockDims.TileW, height = LockDims.TileH)
                    .graphicsLayer {
                        shadowElevation = 24.dp.toPx()
                        shape = RoundedCornerShape(TvDims.CornerLarge)
                        clip = true
                    }
                    .background(TvColors.MaterialRegular),
                contentAlignment = Alignment.Center,
            ) {
                if (icon != null) Image(icon, null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
                else LockGlyph(Modifier.size(44.dp), TvColors.Label)
            }
            Box(
                Modifier
                    .align(Alignment.BottomEnd)
                    .size(36.dp)
                    .graphicsLayer { shadowElevation = 8.dp.toPx(); shape = CircleShape; clip = true }
                    .background(TvColors.FocusedFill),
                contentAlignment = Alignment.Center,
            ) { LockGlyph(Modifier.size(18.dp), TvColors.FocusedLabel) }
        }
    }

    /** A padlock drawn from shapes (no icon font on the box). */
    @Composable
    private fun LockGlyph(modifier: Modifier, color: Color) {
        Canvas(modifier) {
            val w = size.width
            val h = size.height
            val stroke = w * 0.13f
            drawArc(
                color, 180f, 180f, false,
                topLeft = Offset(w * 0.24f, h * 0.06f),
                size = Size(w * 0.52f, h * 0.6f),
                style = Stroke(stroke),
            )
            drawRect(color, topLeft = Offset(w * 0.24f, h * 0.34f), size = Size(stroke, h * 0.12f))
            drawRect(color, topLeft = Offset(w * 0.76f - stroke, h * 0.34f), size = Size(stroke, h * 0.12f))
            drawRoundRect(
                color,
                topLeft = Offset(w * 0.12f, h * 0.44f),
                size = Size(w * 0.76f, h * 0.52f),
                cornerRadius = CornerRadius(w * 0.12f),
            )
        }
    }

    /** One passcode digit: a ring that fills with a springy pop as it is typed, red after a miss. */
    @Composable
    private fun PinDot(filled: Boolean, error: Boolean) {
        val pop = remember { Animatable(1f) }
        val fill = remember { Animatable(if (filled) 1f else 0f) }
        LaunchedEffect(filled) {
            if (filled) {
                launch { fill.animateTo(1f, tween(90)) }
                pop.snapTo(1.35f)
                pop.animateTo(1f, spring(dampingRatio = 0.5f, stiffness = 600f))
            } else {
                fill.animateTo(0f, tween(120))
            }
        }
        val ring = if (error) TvColors.Red else TvColors.Label
        Canvas(
            Modifier
                .size(LockDims.Dot)
                .graphicsLayer { scaleX = pop.value; scaleY = pop.value },
        ) {
            val r = size.minDimension / 2f
            drawCircle(ring.copy(alpha = 0.85f), r - 1.5.dp.toPx(), style = Stroke(2.dp.toPx()))
            if (fill.value > 0f) drawCircle(TvColors.Label, (r - 1.5.dp.toPx()) * fill.value)
        }
    }

    /**
     * A phone-style 3×4 keypad sized for the couch: 1–9, then Cancel · 0 · Delete. The D-pad walks
     * it (Compose 2-D focus search), OK presses the focused key; number keys type directly.
     */
    @Composable
    private fun Keypad(enabled: Boolean, onDigit: (Char) -> Unit, onDelete: () -> Unit, onCancel: () -> Unit) {
        val start = remember { FocusRequester() }
        LaunchedEffect(Unit) { runCatching { start.requestFocus() } }
        val alpha = remember { Animatable(1f) }
        LaunchedEffect(enabled) { alpha.animateTo(if (enabled) 1f else 0.45f, tween(200)) }
        Column(
            Modifier
                .graphicsLayer { this.alpha = alpha.value }
                .clip(RoundedCornerShape(LockDims.PadCorner))
                .liquidGlass(RoundedCornerShape(LockDims.PadCorner), intensity = 0.35f)
                .padding(LockDims.PadInset),
            verticalArrangement = Arrangement.spacedBy(LockDims.KeyGap),
        ) {
            listOf("123", "456", "789").forEach { row ->
                Row(horizontalArrangement = Arrangement.spacedBy(LockDims.KeyGap)) {
                    row.forEach { d ->
                        PadKey(
                            modifier = if (d == '5') Modifier.focusRequester(start) else Modifier,
                            enabled = enabled,
                            onClick = { onDigit(d) },
                        ) { fg -> BasicText(d.toString(), style = TvType.Title3.copy(color = fg, textAlign = TextAlign.Center)) }
                    }
                }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(LockDims.KeyGap)) {
                PadKey(enabled = true, subtle = true, onClick = onCancel) { fg ->
                    BasicText("Cancel", style = TvType.Caption1.copy(color = fg, textAlign = TextAlign.Center))
                }
                PadKey(enabled = enabled, onClick = { onDigit('0') }) { fg ->
                    BasicText("0", style = TvType.Title3.copy(color = fg, textAlign = TextAlign.Center))
                }
                PadKey(enabled = true, subtle = true, onClick = onDelete) { fg -> DeleteGlyph(Modifier.size(30.dp, 22.dp), fg) }
            }
        }
    }

    /** Backspace arrow drawn from a path. */
    @Composable
    private fun DeleteGlyph(modifier: Modifier, color: Color) {
        Canvas(modifier) {
            val w = size.width
            val h = size.height
            val s = 2.dp.toPx()
            val body = androidx.compose.ui.graphics.Path().apply {
                moveTo(w * 0.30f, s); lineTo(w - s, s); lineTo(w - s, h - s); lineTo(w * 0.30f, h - s)
                lineTo(s, h / 2f); close()
            }
            drawPath(body, color, style = Stroke(s, join = androidx.compose.ui.graphics.StrokeJoin.Round))
            val cx = w * 0.62f
            val cy = h / 2f
            val d = h * 0.2f
            drawLine(color, Offset(cx - d, cy - d), Offset(cx + d, cy + d), s, androidx.compose.ui.graphics.StrokeCap.Round)
            drawLine(color, Offset(cx - d, cy + d), Offset(cx + d, cy - d), s, androidx.compose.ui.graphics.StrokeCap.Round)
        }
    }

    /** One keypad key: a round glass key that lifts and turns white on focus and dips on press. */
    @Composable
    private fun PadKey(
        modifier: Modifier = Modifier,
        enabled: Boolean,
        subtle: Boolean = false,
        onClick: () -> Unit,
        content: @Composable (Color) -> Unit,
    ) {
        var focused by remember { mutableStateOf(false) }
        val press = remember { Animatable(1f) }
        val scope = rememberCoroutineScope()
        val fg = when {
            focused -> TvColors.FocusedLabel
            !enabled -> TvColors.TertiaryLabel
            else -> TvColors.Label
        }
        Box(
            modifier
                .onFocusChanged { focused = it.isFocused }
                .size(LockDims.Key)
                .graphicsLayer { scaleX = press.value; scaleY = press.value }
                .tvLift(focused, CircleShape, scale = 1.16f)
                .background(
                    when {
                        focused -> TvColors.FocusedFill
                        subtle -> Color.Transparent
                        else -> TvColors.IdleFill
                    },
                )
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                    onClick = {
                        if (!enabled) return@clickable
                        scope.launch { press.snapTo(0.9f); press.animateTo(1f, spring(dampingRatio = 0.6f, stiffness = 700f)) }
                        onClick()
                    },
                ),
            contentAlignment = Alignment.Center,
        ) { content(fg) }
    }

    /** Lock-screen sizes (dp = tvOS pt ÷ 2): keys big enough to read from the sofa, a 3×4 pad. */
    private object LockDims {
        val SideMargin = 80.dp
        val TileW = 200.dp
        val TileH = 120.dp
        val Dot = 22.dp
        val DotGap = 22.dp
        val Key = 66.dp
        val KeyGap = 16.dp
        val PadInset = 22.dp
        val PadCorner = 40.dp
    }

    private data class Launchable(val pkg: String, val label: String)

    private fun launchableApps(): List<Launchable> {
        val pm = packageManager
        return listOf(Intent.CATEGORY_LEANBACK_LAUNCHER, Intent.CATEGORY_LAUNCHER).flatMap { cat ->
            pm.queryIntentActivities(Intent(Intent.ACTION_MAIN).addCategory(cat), PackageManager.MATCH_ALL)
        }.map { Launchable(it.activityInfo.packageName, it.loadLabel(pm).toString()) }
            .filter { it.pkg != packageName && it.pkg !in AppLock.SETTINGS_PACKAGES }
            .distinctBy { it.pkg }
            .sortedBy { it.label.lowercase() }
    }

    @Composable
    private fun ManageScreen(note: String?, onChangePasscode: () -> Unit) {
        val apps = remember { launchableApps() }
        var locked by remember { mutableStateOf(store.lockedApps) }
        val settingsApps = remember { AppLock.installedSettings(this) }
        var settingsLocked by remember { mutableStateOf(store.settingsProtected(settingsApps)) }
        val firstRow = remember { FocusRequester() }
        LaunchedEffect(Unit) { runCatching { firstRow.requestFocus() } }
        Column(
            Modifier.fillMaxSize().padding(horizontal = 160.dp, vertical = 40.dp),
        ) {
            BasicText("App Lock", style = TvType.Title2)
            Spacer(Modifier.height(6.dp))
            BasicText(
                note ?: "Locked apps ask for your passcode every time they open, however they are opened. Lock Settings so App Lock can't be switched off there.",
                style = TvType.Caption1,
            )
            Spacer(Modifier.height(20.dp))
            LazyColumn(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                item {
                    TvRow("Change Passcode", onClick = onChangePasscode, modifier = Modifier.focusRequester(firstRow), chevron = true)
                }
                if (settingsApps.isNotEmpty()) item {
                    TvRow(
                        "Lock Settings",
                        value = if (settingsLocked) "On" else "Off",
                        onClick = {
                            store.setSettingsProtected(settingsApps, !settingsLocked)
                            settingsLocked = store.settingsProtected(settingsApps)
                            locked = store.lockedApps
                        },
                    )
                }
                item {
                    TvRow("Turn Off App Lock", onClick = { store.turnOff(); finish() })
                }
                item {
                    Spacer(Modifier.height(16.dp))
                    BasicText(
                        "LOCKED APPS · ${locked.size}",
                        style = TvType.Caption2,
                        modifier = Modifier.padding(start = 16.dp, bottom = 6.dp),
                    )
                }
                items(apps, key = { it.pkg }) { app ->
                    val on = app.pkg in locked
                    TvRow(
                        app.label,
                        value = if (on) "Locked" else "Off",
                        onClick = {
                            store.setLocked(app.pkg, !on)
                            locked = store.lockedApps
                        },
                    )
                }
            }
        }
    }

    companion object {
        const val PIN_LENGTH = 4
        const val EXTRA_MODE = "mode"
        const val EXTRA_PACKAGE = "package"
        const val EXTRA_INTENT = "open_intent"
        const val MODE_OPEN = "open"
        const val MODE_GUARD = "guard"
        const val MODE_REMOVE = "remove"
        const val MODE_LOCK = "lock"
        const val MODE_MANAGE = "manage"

        private fun base(c: Context, mode: String, pkg: String?) =
            Intent(c, AppLockActivity::class.java)
                .putExtra(EXTRA_MODE, mode)
                .putExtra(EXTRA_PACKAGE, pkg)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_NO_ANIMATION)

        fun unlockAndOpen(c: Context, pkg: String, open: Intent) =
            base(c, MODE_OPEN, pkg).putExtra(EXTRA_INTENT, Intent(open))

        fun guard(c: Context, pkg: String) =
            base(c, MODE_GUARD, pkg).addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)

        fun lock(c: Context, pkg: String) = base(c, MODE_LOCK, pkg)
        fun remove(c: Context, pkg: String) = base(c, MODE_REMOVE, pkg)
        fun manage(c: Context) = base(c, MODE_MANAGE, null)
    }
}
