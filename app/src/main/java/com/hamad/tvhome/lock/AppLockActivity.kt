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
import androidx.compose.foundation.Image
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.nativeKeyEvent
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.runtime.CompositionLocalProvider
import androidx.core.graphics.drawable.toBitmap
import com.hamad.tvhome.MainActivity
import com.hamad.tvhome.design.TvColors
import com.hamad.tvhome.design.TvRow
import com.hamad.tvhome.design.TvType
import com.hamad.tvhome.design.tvLift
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

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        store = AppLockStore(this)
        mode = intent.getStringExtra(EXTRA_MODE) ?: MODE_MANAGE
        target = intent.getStringExtra(EXTRA_PACKAGE)
        val first = when {
            !store.hasPasscode -> Step.Choose
            mode == MODE_LOCK -> { target?.let { store.setLocked(it, true) }; finish(); return }
            else -> Step.Verify
        }
        val (label, icon) = appInfo(target)
        setContent {
            CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
                LockScreen(first, label, icon)
            }
        }
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() = cancel()

    private fun cancel() {
        if (mode == MODE_GUARD) goHome()
        finish()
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
        finish()
        return true
    }

    private fun appInfo(pkg: String?): Pair<String?, ImageBitmap?> {
        pkg ?: return null to null
        return runCatching {
            val pm = packageManager
            val ai = pm.getApplicationInfo(pkg, 0)
            val art = pm.getApplicationBanner(ai) ?: pm.getApplicationIcon(ai)
            pm.getApplicationLabel(ai).toString() to art.toBitmap(320, if (art.intrinsicWidth > art.intrinsicHeight) 180 else 320).asImageBitmap()
        }.getOrDefault(null to null)
    }

    // ---------------------------------------------------------------- UI

    @Composable
    private fun LockScreen(first: Step, label: String?, icon: ImageBitmap?) {
        var step by remember { mutableStateOf(first) }
        var pin by remember { mutableStateOf("") }
        var chosen by remember { mutableStateOf("") }
        var message by remember { mutableStateOf<String?>(null) }
        var lockout by remember { mutableIntStateOf(store.lockoutSeconds()) }
        val shake = remember { Animatable(0f) }
        val scope = rememberCoroutineScope()

        LaunchedEffect(lockout) {
            if (lockout > 0) { delay(1000); lockout = store.lockoutSeconds() }
        }

        fun submit(code: String) {
            when (step) {
                Step.Verify -> {
                    if (store.check(code)) {
                        if (!unlocked()) { step = Step.Manage; message = null }
                    } else {
                        lockout = store.lockoutSeconds()
                        message = if (lockout > 0) null else "Incorrect passcode"
                        scope.launch {
                            for (x in listOf(24f, -24f, 16f, -16f, 8f, 0f)) shake.animateTo(x, tween(45))
                        }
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
                        scope.launch { for (x in listOf(24f, -24f, 16f, -16f, 0f)) shake.animateTo(x, tween(45)) }
                    }
                }
                Step.Manage -> Unit
            }
            pin = ""
        }

        fun type(d: Char) {
            if (lockout > 0 || step == Step.Manage) return
            if (pin.length < PIN_LENGTH) {
                pin += d
                if (pin.length == PIN_LENGTH) {
                    val code = pin
                    scope.launch { delay(140); submit(code) }
                }
            }
        }

        fun erase(): Boolean {
            if (pin.isEmpty()) return false
            pin = pin.dropLast(1)
            return true
        }

        Box(
            Modifier
                .fillMaxSize()
                .background(TvColors.AppBackground)
                .background(TvColors.Scrim)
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
                        e.key == Key.Backspace || code == AndroidKeyEvent.KEYCODE_DEL -> { erase(); true }
                        e.key == Key.Back || code == AndroidKeyEvent.KEYCODE_ESCAPE -> {
                            if (!erase()) cancel(); true
                        }
                        else -> false
                    }
                },
            contentAlignment = Alignment.Center,
        ) {
            if (step == Step.Manage) {
                ManageScreen(message) { step = Step.Choose; message = null }
                return@Box
            }
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                modifier = Modifier.graphicsLayer { translationX = shake.value },
            ) {
                if (icon != null) {
                    Image(
                        icon, null,
                        Modifier.height(72.dp).clip(RoundedCornerShape(9.dp)),
                    )
                    Spacer(Modifier.height(22.dp))
                }
                BasicText(
                    when (step) {
                        Step.Choose -> "Choose a Passcode"
                        Step.Confirm -> "Enter It Again"
                        else -> "Enter Passcode"
                    },
                    style = TvType.Title3,
                )
                Spacer(Modifier.height(8.dp))
                BasicText(
                    when {
                        lockout > 0 -> "Too many tries. Try again in $lockout s."
                        message != null -> message!!
                        step == Step.Choose && mode != MODE_MANAGE -> "App Lock needs a 4-digit passcode"
                        step == Step.Choose -> "4 digits. Use the keypad or your remote's numbers."
                        label != null && mode == MODE_REMOVE -> "to stop locking $label"
                        label != null -> "to open $label"
                        else -> "for App Lock"
                    },
                    style = TvType.Caption1.copy(
                        color = if (lockout > 0 || (message != null && message != "Passcode saved")) TvColors.Red
                        else TvColors.SecondaryLabel,
                    ),
                )
                Spacer(Modifier.height(30.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(22.dp)) {
                    repeat(PIN_LENGTH) { i ->
                        val filled = i < pin.length
                        val s = remember { Animatable(1f) }
                        LaunchedEffect(filled) { if (filled) { s.snapTo(1.35f); s.animateTo(1f, spring()) } }
                        Box(
                            Modifier
                                .size(18.dp)
                                .graphicsLayer { scaleX = s.value; scaleY = s.value }
                                .clip(CircleShape)
                                .background(if (filled) TvColors.Label else TvColors.IdleFill),
                        )
                    }
                }
                Spacer(Modifier.height(40.dp))
                Keypad(
                    enabled = lockout == 0,
                    onDigit = ::type,
                    onDelete = { erase() },
                    onCancel = ::cancel,
                )
            }
        }
    }

    @Composable
    private fun Keypad(enabled: Boolean, onDigit: (Char) -> Unit, onDelete: () -> Unit, onCancel: () -> Unit) {
        val firstKey = remember { FocusRequester() }
        LaunchedEffect(Unit) { runCatching { firstKey.requestFocus() } }
        val rows = listOf("123", "456", "789")
        Column(verticalArrangement = Arrangement.spacedBy(14.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            rows.forEach { r ->
                Row(horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                    r.forEach { d ->
                        PadKey(
                            d.toString(),
                            enabled = enabled,
                            modifier = if (d == '1') Modifier.focusRequester(firstKey) else Modifier,
                        ) { onDigit(d) }
                    }
                }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                PadKey("Cancel", small = true) { onCancel() }
                PadKey("0", enabled = enabled) { onDigit('0') }
                PadKey("⌫", small = true) { onDelete() }
            }
        }
    }

    @Composable
    private fun PadKey(
        text: String,
        modifier: Modifier = Modifier,
        enabled: Boolean = true,
        small: Boolean = false,
        onClick: () -> Unit,
    ) {
        var focused by remember { mutableStateOf(false) }
        val shape = RoundedCornerShape(18.dp)
        Box(
            modifier
                .onFocusChanged { focused = it.isFocused }
                .width(92.dp)
                .height(62.dp)
                .tvLift(focused, shape, scale = 1.12f)
                .background(if (focused) TvColors.FocusedFill else TvColors.IdleFill)
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                    onClick = { if (enabled || small) onClick() },
                ),
            contentAlignment = Alignment.Center,
        ) {
            BasicText(
                text,
                style = (if (small) TvType.Caption1 else TvType.Headline).copy(
                    color = when {
                        focused -> TvColors.FocusedLabel
                        !enabled && !small -> TvColors.TertiaryLabel
                        else -> TvColors.Label
                    },
                    textAlign = TextAlign.Center,
                ),
            )
        }
    }

    private data class Launchable(val pkg: String, val label: String)

    private fun launchableApps(): List<Launchable> {
        val pm = packageManager
        return listOf(Intent.CATEGORY_LEANBACK_LAUNCHER, Intent.CATEGORY_LAUNCHER).flatMap { cat ->
            pm.queryIntentActivities(Intent(Intent.ACTION_MAIN).addCategory(cat), PackageManager.MATCH_ALL)
        }.map { Launchable(it.activityInfo.packageName, it.loadLabel(pm).toString()) }
            .filter { it.pkg != packageName }
            .distinctBy { it.pkg }
            .sortedBy { it.label.lowercase() }
    }

    @Composable
    private fun ManageScreen(note: String?, onChangePasscode: () -> Unit) {
        val apps = remember { launchableApps() }
        var locked by remember { mutableStateOf(store.lockedApps) }
        val firstRow = remember { FocusRequester() }
        LaunchedEffect(Unit) { runCatching { firstRow.requestFocus() } }
        Column(
            Modifier.fillMaxSize().padding(horizontal = 160.dp, vertical = 40.dp),
        ) {
            BasicText("App Lock", style = TvType.Title2)
            Spacer(Modifier.height(6.dp))
            BasicText(
                note ?: "Locked apps ask for your passcode every time they open.",
                style = TvType.Caption1,
            )
            Spacer(Modifier.height(20.dp))
            LazyColumn(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                item {
                    TvRow("Change Passcode", onClick = onChangePasscode, modifier = Modifier.focusRequester(firstRow), chevron = true)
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
