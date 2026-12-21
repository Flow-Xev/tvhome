package com.hamad.tvhome.system

import android.Manifest
import android.accessibilityservice.AccessibilityService
import android.app.ActivityManager
import android.content.BroadcastReceiver
import android.content.ComponentCallbacks2
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import android.view.KeyEvent
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import com.hamad.tvhome.lock.AppLock
import com.hamad.tvhome.lock.AppLockActivity
import com.hamad.tvhome.lock.AppLockStore
import com.hamad.tvhome.lock.LockGuard
import com.hamad.tvhome.lock.LockShield
import com.hamad.tvhome.lock.SettingsGuard
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.mutableStateOf
import androidx.core.content.ContextCompat
import com.hamad.tvhome.AppEntry
import com.hamad.tvhome.AppRepository
import com.hamad.tvhome.OrderStore
import com.hamad.tvhome.prefs.LauncherPrefs
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * System-wide tvOS chrome, drawn as accessibility overlays over any app:
 * hold HOME → Control Center, double-press HOME → App Switcher, single press → normal Home.
 */
class SystemUiService : AccessibilityService() {

    private val main = Handler(Looper.getMainLooper())
    private var scope: CoroutineScope = MainScope()
    private lateinit var controls: SystemControls
    private lateinit var usage: UsageSource

    private val router = HomeKeyRouter(
        timers = object : HomeKeyRouter.Timers {
            override fun schedule(delayMs: Long, block: () -> Unit): HomeKeyRouter.Cancelable {
                val r = Runnable(block)
                main.postDelayed(r, delayMs)
                return HomeKeyRouter.Cancelable { main.removeCallbacks(r) }
            }
        },
        actions = object : HomeKeyRouter.Actions {
            override fun onSinglePress() = goHome()
            override fun onDoublePress() = showSwitcher()
            override fun onLongPress() = showControlCenter()
        },
    )

    private val buttons by lazy { RemoteButtons(this) }
    private val clipboard by lazy { TextClipboard(this) }
    /** Press / double press / hold for buttons assigned to Clipboard, one router per key code. */
    private val clipRouters = HashMap<Int, HomeKeyRouter>()
    private val clipUps = HashSet<Int>()

    private fun clipRouter(code: Int) = clipRouters.getOrPut(code) {
        HomeKeyRouter(
            timers = object : HomeKeyRouter.Timers {
                override fun schedule(delayMs: Long, block: () -> Unit): HomeKeyRouter.Cancelable {
                    val r = Runnable(block)
                    main.postDelayed(r, delayMs)
                    return HomeKeyRouter.Cancelable { main.removeCallbacks(r) }
                }
            },
            actions = object : HomeKeyRouter.Actions {
                override fun onSinglePress() = if (clipboard.isSelecting) clipboard.toggleSelect() else clipboard.copy()
                override fun onDoublePress() = clipboard.paste()
                override fun onLongPress() = clipboard.toggleSelect()
            },
        )
    }
    private val mouse by lazy { MouseCursor(this) }
    private var holdTask: Runnable? = null
    private var heldFired = false

    private var overlay: OverlayWindow? = null
    private var overlayState: OverlayState? = null
    /** Key codes whose DOWN an overlay consumed: their UP must not leak to the app below. */
    private val swallowUps = HashSet<Int>()
    private var homeClosesOverlay = false
    /** Our own GLOBAL_ACTION_HOME may be re-delivered as an injected key; let that one through. */
    private var passHomeUntil = 0L

    /** Foreground packages seen this session, newest first — real recency without usage access. */
    private val session = ArrayDeque<Usage>()
    private val dismissedAt = HashMap<String, Long>()
    private var catalog: Deferred<List<AppEntry>>? = null

    private val packageReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            catalog = null
        }
    }

    private var autoSearch: AutoSearch? = null
    private val searchReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: android.content.Context?, intent: android.content.Intent?) {
            val pkg = intent?.getStringExtra("pkg") ?: return
            val q = intent.getStringExtra("q") ?: return
            autoSearch?.start(pkg, q)
        }
    }

    override fun onServiceConnected() {
        super.onServiceConnected()
        LockShield.attach(this)
        autoSearch = AutoSearch(this)
        androidx.core.content.ContextCompat.registerReceiver(
            this, searchReceiver, android.content.IntentFilter("com.hamad.tvhome.AUTO_SEARCH"),
            androidx.core.content.ContextCompat.RECEIVER_NOT_EXPORTED,
        )
        scope = MainScope()
        controls = SystemControls(this)
        usage = UsageSource(this)
        val filter = IntentFilter().apply {
            addAction(Intent.ACTION_PACKAGE_ADDED)
            addAction(Intent.ACTION_PACKAGE_REMOVED)
            addAction(Intent.ACTION_PACKAGE_CHANGED)
            addDataScheme("package")
        }
        ContextCompat.registerReceiver(this, packageReceiver, filter, ContextCompat.RECEIVER_NOT_EXPORTED)
        val screen = IntentFilter().apply {
            addAction(Intent.ACTION_SCREEN_OFF)
            addAction(Intent.ACTION_SCREEN_ON)
            addAction(Intent.ACTION_USER_PRESENT)
            addAction(Intent.ACTION_DREAMING_STARTED)
            addAction(Intent.ACTION_DREAMING_STOPPED)
        }
        ContextCompat.registerReceiver(this, screenReceiver, screen, ContextCompat.RECEIVER_NOT_EXPORTED)
    }

    override fun onDestroy() {
        runCatching { unregisterReceiver(searchReceiver) }
        autoSearch?.stop()
        router.reset()
        clipRouters.values.forEach { it.reset() }
        clipboard.reset()
        dismissOverlayNow()
        mouse.hide()
        LockShield.detach()
        holdTask?.let(main::removeCallbacks)
        runCatching { unregisterReceiver(packageReceiver) }
        runCatching { unregisterReceiver(screenReceiver) }
        main.removeCallbacks(windowsCheck)
        scope.cancel()
        super.onDestroy()
    }

    override fun onInterrupt() {
        router.reset()
    }

    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        // The cached banners are ~1 MB each; the box has 2 GB. Rebuild on next open instead.
        if (level >= ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW && overlay == null) catalog = null
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        event ?: return
        when (event.eventType) {
            AccessibilityEvent.TYPE_WINDOWS_CHANGED -> return scheduleWindowsCheck()
            // Only requested while Settings or the package installer is in front (see setContentEvents).
            AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED -> {
                val pkg = event.packageName?.toString() ?: return
                if (SettingsGuard.watches(pkg)) scheduleWindowsCheck()
                return
            }
            AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED -> Unit
            else -> return
        }
        val pkg = event.packageName?.toString() ?: return
        // The stock Google TV home came to the front (a Home press that skipped the key filter,
        // a wake-up, a remote that sends Home below accessibility): bring this launcher back.
        val cls = event.className?.toString().orEmpty()
        if ((pkg == STOCK_LAUNCHER_X && cls.endsWith("HomeActivity")) || (pkg == STOCK_LAUNCHER_TV && cls.endsWith("MainActivity"))) {
            val now = SystemClock.uptimeMillis()
            if (now - lastStockRedirect > 700) {
                lastStockRedirect = now
                openOwnHome()
            }
            return
        }
        guardLockedApp(pkg, cls)
        if (pkg == packageName || pkg in TRANSIENT_PACKAGES) return
        session.removeAll { it.packageName == pkg }
        session.addFirst(Usage(pkg, System.currentTimeMillis()))
        while (session.size > SESSION_LIMIT) session.removeLast()
    }

    // ---- App Lock ----------------------------------------------------------------------------

    private val appLock by lazy { AppLockStore(this) }

    /**
     * Any way a locked app reaches the front (Settings → App info → Open, Recents, another
     * launcher, a voice assistant, a deep link, a notification, its own secondary activities, adb)
     * fires a window event for its package, whatever the activity class. It is covered at once by
     * an opaque shield, then the passcode screen. Leaving the app locks it again.
     */
    private fun guardLockedApp(pkg: String, cls: String, root: AccessibilityNodeInfo? = null) {
        if (pkg in TRANSIENT_PACKAGES || cls.contains("Keyboard", ignoreCase = true) || pkg.contains("inputmethod")) return
        if (pkg == packageName) {
            // Back on Home: everything opened with the passcode locks again
            if (cls.endsWith("MainActivity")) {
                appLock.relockAllExcept(null)
                LockShield.hide()
                setContentEvents(false)
            }
            return
        }
        val watched = SettingsGuard.watches(pkg) && appLock.active
        setContentEvents(watched)
        appLock.relockAllExcept(pkg)
        if (appLock.needsPasscode(pkg)) return launchGuard(pkg)
        if (watched) guardSystemPage(pkg, root)
    }

    /** Shield first, passcode screen next; checked again shortly in case the screen never came up. */
    private fun launchGuard(key: String) {
        if (LockGuard.showingFor == key || LockGuard.isPending(key)) return
        LockGuard.markPending(key)
        LockShield.show()
        pauseMedia()
        runCatching { startActivity(AppLockActivity.guard(this, key)) }
            .onFailure {
                // The passcode screen could not open: never leave the app usable, send the TV Home.
                Log.w(TAG, "App Lock screen failed for $key", it)
                LockShield.hide()
                goHome()
            }
        main.postDelayed({ scheduleWindowsCheck(0) }, GUARD_RECHECK_MS)
    }

    /**
     * Settings App-info and the uninstall dialog for a locked app (or for this launcher), and the
     * Accessibility page that could switch the guard off, all need the passcode: from them a
     * locked app could be opened, force-stopped, cleared or uninstalled.
     */
    private fun guardSystemPage(pkg: String, root: AccessibilityNodeInfo?) {
        val r = root ?: runCatching { rootInActiveWindow }.getOrNull() ?: return
        if (r.packageName?.toString() != pkg) return
        val target = SettingsGuard.protectedTarget(
            texts = visibleTexts(r),
            installer = pkg in SettingsGuard.INSTALLER_PACKAGES,
            labels = protectedLabels(),
            guardLabel = guardLabel,
            ownPackage = packageName,
        ) ?: return
        val key = "$pkg#$target"
        if (appLock.pageNeedsPasscode(key)) launchGuard(key)
    }

    private fun visibleTexts(root: AccessibilityNodeInfo): List<String> {
        val out = ArrayList<String>()
        val queue = ArrayDeque<AccessibilityNodeInfo>()
        queue.add(root)
        var seen = 0
        while (queue.isNotEmpty() && seen < TEXT_SCAN_LIMIT) {
            val n = queue.removeFirst()
            seen++
            if (!n.isVisibleToUser) continue
            n.text?.toString()?.takeIf { it.isNotBlank() }?.let(out::add)
            n.contentDescription?.toString()?.takeIf { it.isNotBlank() }?.let(out::add)
            for (i in 0 until n.childCount) n.getChild(i)?.let(queue::add)
        }
        return out
    }

    private var labelsFor: Set<String>? = null
    private var labelCache: Map<String, String> = emptyMap()

    /** Label → package for every locked app and this launcher, as Settings shows them. */
    private fun protectedLabels(): Map<String, String> {
        val locked = appLock.lockedApps
        if (locked == labelsFor) return labelCache
        val pm = packageManager
        val skip = AppLock.SETTINGS_PACKAGES.toSet() + SettingsGuard.INSTALLER_PACKAGES
        labelCache = (locked - skip + packageName).mapNotNull { p ->
            runCatching { pm.getApplicationLabel(pm.getApplicationInfo(p, 0)).toString() to p }.getOrNull()
        }.toMap()
        labelsFor = locked
        return labelCache
    }

    private val guardLabel: String? by lazy {
        runCatching {
            packageManager.getServiceInfo(android.content.ComponentName(this, SystemUiService::class.java), 0)
                .loadLabel(packageManager).toString()
        }.getOrNull()
    }

    /** Content events are costly over every app, so they are asked for only while a watched page is up. */
    private var contentEvents = false

    private fun setContentEvents(on: Boolean) {
        if (on == contentEvents) return
        val info = serviceInfo ?: return
        val bit = AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED
        info.eventTypes = if (on) info.eventTypes or bit else info.eventTypes and bit.inv()
        serviceInfo = info
        contentEvents = on
    }

    private var windowsScheduled = false
    private val windowsCheck = Runnable {
        windowsScheduled = false
        checkWindows()
    }

    /** Throttled with a trailing run, so the last change of a burst is always checked. */
    private fun scheduleWindowsCheck(delayMs: Long = WINDOWS_CHECK_MS) {
        if (windowsScheduled) {
            if (delayMs > 0) return
            main.removeCallbacks(windowsCheck)
        }
        windowsScheduled = true
        main.postDelayed(windowsCheck, delayMs)
    }

    private var pipCovered = false

    /**
     * Window changes catch what a window-state event can miss: an app that returns to the front
     * without a new activity (Back from a dialog, task resume from Recents, a closed lock screen),
     * a picture-in-picture window, and a Settings page that changed inside one activity.
     */
    private fun checkWindows() {
        if (!appLock.active) {
            LockShield.coverPip(null)
            pipCovered = false
            setContentEvents(false)
            return
        }
        val all = runCatching { windows }.getOrNull() ?: return
        val app = android.view.accessibility.AccessibilityWindowInfo.TYPE_APPLICATION
        var pip: android.graphics.Rect? = null
        for (w in all) {
            if (w.type != app || !w.isInPictureInPictureMode) continue
            val p = runCatching { w.root?.packageName?.toString() }.getOrNull() ?: continue
            if (appLock.needsPasscode(p)) pip = android.graphics.Rect().also(w::getBoundsInScreen)
        }
        LockShield.coverPip(pip)
        if (pip != null && !pipCovered) pauseMedia()
        pipCovered = pip != null
        val front = all.firstOrNull { it.type == app && it.isActive && !it.isInPictureInPictureMode }
            ?: all.firstOrNull { it.type == app && it.isFocused && !it.isInPictureInPictureMode }
            ?: return
        val root = runCatching { front.root }.getOrNull() ?: return
        val pkg = root.packageName?.toString() ?: return
        if (pkg == packageName || pkg in TRANSIENT_PACKAGES) return
        guardLockedApp(pkg, "", root)
    }

    /** Screen off or standby locks every app again; waking re-checks whatever is in front. */
    private val screenReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            when (intent.action) {
                Intent.ACTION_SCREEN_OFF, Intent.ACTION_DREAMING_STARTED -> {
                    appLock.relockAllExcept(null)
                    scheduleWindowsCheck(0)
                }
                else -> scheduleWindowsCheck(WAKE_CHECK_MS)
            }
        }
    }

    /** Stops a locked app's sound while its passcode screen is up. */
    private fun pauseMedia() {
        val am = getSystemService(Context.AUDIO_SERVICE) as? android.media.AudioManager ?: return
        val t = SystemClock.uptimeMillis()
        runCatching {
            am.dispatchMediaKeyEvent(KeyEvent(t, t, KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_MEDIA_PAUSE, 0))
            am.dispatchMediaKeyEvent(KeyEvent(t, t, KeyEvent.ACTION_UP, KeyEvent.KEYCODE_MEDIA_PAUSE, 0))
        }
    }

    // ---- Key routing -------------------------------------------------------------------------

    override fun onKeyEvent(event: KeyEvent): Boolean {
        val code = event.keyCode
        if (code == KeyEvent.KEYCODE_HOME) return onHomeKey(event)
        // While a locked app is covered and its passcode screen is opening, no key reaches the app.
        if (LockShield.visible) return true
        val first = event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0
        val capture = RemoteButtons.capture
        if (capture != null && first && code !in RemoteButtons.RESERVED && code != KeyEvent.KEYCODE_ESCAPE) {
            RemoteButtons.capture = null
            swallowUps += code
            capture(code)
            return true
        }
        if (code in swallowUps && code in buttons.keys()) {
            if (event.action == KeyEvent.ACTION_UP) swallowUps.remove(code)
            return true
        }
        if (onAssignedKey(event)) return true
        // Select mode owns the D-pad, OK and Back; their key-ups never leak to the app below.
        if (overlay == null && event.action == KeyEvent.ACTION_UP && clipUps.remove(code)) return true
        if (overlay == null && clipboard.isSelecting && clipboard.onKey(event)) {
            if (event.action == KeyEvent.ACTION_DOWN) clipUps += code
            return true
        }
        if (overlay == null && mouse.active && mouse.onKey(event)) return true
        val shown = overlay
        if (shown == null) {
            return event.action == KeyEvent.ACTION_UP && swallowUps.remove(code)
        }
        return when {
            code in CLOSE_KEYS -> {
                if (event.action == KeyEvent.ACTION_DOWN) {
                    swallowUps += code
                    if (event.repeatCount == 0) closeOverlay()
                } else {
                    swallowUps.remove(code)
                }
                true
            }
            code in OWNED_KEYS -> {
                if (event.action == KeyEvent.ACTION_DOWN) swallowUps += code else swallowUps.remove(code)
                shown.keys.dispatch(event)
                true
            }
            // Volume, media, power and anything else keep working underneath.
            else -> shown.keys.dispatch(event)
        }
    }

    /** An assigned button is consumed completely; apps below never see it. */
    private fun onAssignedKey(event: KeyEvent): Boolean {
        val code = event.keyCode
        if (overlay != null || code !in buttons.keys()) return false
        val press = buttons.get(code, false)
        val hold = buttons.get(code, true)
        if (press == RemoteAction.None && hold == RemoteAction.None) return false
        if (press == RemoteAction.Clipboard) {
            mouse.hide()
            val r = clipRouter(code)
            when (event.action) {
                KeyEvent.ACTION_DOWN -> r.onDown(event.repeatCount, (event.flags and KeyEvent.FLAG_LONG_PRESS) != 0)
                KeyEvent.ACTION_UP -> r.onUp(event.isCanceled)
            }
            return true
        }
        // In cursor mode one tap of the cursor button returns to normal, even if it was set on hold.
        if (mouse.active && event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0 &&
            (press == RemoteAction.Mouse || hold == RemoteAction.Mouse)
        ) {
            mouse.hide()
            say("Normal mode")
            heldFired = true
            swallowUps += code
            return true
        }
        if (event.action == KeyEvent.ACTION_DOWN) {
            if (event.repeatCount == 0) {
                heldFired = false
                holdTask?.let(main::removeCallbacks)
                holdTask = null
                if (hold != RemoteAction.None) {
                    holdTask = Runnable { heldFired = true; swallowUps += code; run(hold, code, true) }
                        .also { main.postDelayed(it, HomeKeyRouter.LONG_PRESS_MS) }
                }
            }
        } else {
            holdTask?.let(main::removeCallbacks)
            holdTask = null
            if (!heldFired && !event.isCanceled) run(press, code, false)
        }
        return true
    }

    private fun run(action: RemoteAction, code: Int = 0, hold: Boolean = false) {
        if (action != RemoteAction.Mouse && action != RemoteAction.Back && action != RemoteAction.None) mouse.hide()
        when (action) {
            RemoteAction.None -> Unit
            // Handled by its own press / double-press / hold router in onAssignedKey.
            RemoteAction.Clipboard -> if (hold) clipboard.toggleSelect() else clipboard.copy()
            RemoteAction.Mouse -> {
                mouse.toggle(buttons.largeCursor)
                say(if (mouse.active) "Cursor mode. Press the same button to exit." else "Normal mode")
            }
            RemoteAction.QuickMenu -> showControlCenter()
            RemoteAction.Switcher -> showSwitcher()
            RemoteAction.Home -> goHome()
            RemoteAction.Back -> performGlobalAction(GLOBAL_ACTION_BACK)
            RemoteAction.Search -> controls.perform(CcKind.Search)
            RemoteAction.Settings -> controls.perform(CcKind.Settings)
            RemoteAction.OpenApp -> buttons.app(code, hold)?.let { pkg ->
                (packageManager.getLeanbackLaunchIntentForPackage(pkg) ?: packageManager.getLaunchIntentForPackage(pkg))
                    ?.let { runCatching { startActivity(it.addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)) } }
            }
        }
    }

    private fun say(text: String) = android.widget.Toast.makeText(this, text, android.widget.Toast.LENGTH_SHORT).show()

    private fun onHomeKey(event: KeyEvent): Boolean {
        val injectedBySystem = (event.flags and KeyEvent.FLAG_FROM_SYSTEM) != 0
        if (injectedBySystem && SystemClock.uptimeMillis() < passHomeUntil) return false
        when (event.action) {
            KeyEvent.ACTION_DOWN -> when {
                overlay != null && !router.isTracking -> if (event.repeatCount == 0) homeClosesOverlay = true
                else -> router.onDown(event.repeatCount, (event.flags and KeyEvent.FLAG_LONG_PRESS) != 0)
            }
            KeyEvent.ACTION_UP -> when {
                homeClosesOverlay -> {
                    homeClosesOverlay = false
                    closeOverlay()
                }
                else -> router.onUp(event.isCanceled)
            }
        }
        return true
    }

    /**
     * Home opens this launcher directly. Google TV sends GLOBAL_ACTION_HOME (and the Home key)
     * to its own launcher whatever the default is, so we start ours ourselves; only if that
     * fails do we ask the system.
     */
    private fun goHome() {
        LockShield.hide()
        passHomeUntil = SystemClock.uptimeMillis() + PASS_HOME_MS
        if (!openOwnHome()) performGlobalAction(GLOBAL_ACTION_HOME)
    }

    private fun openOwnHome(): Boolean = runCatching {
        startActivity(
            android.content.Intent(android.content.Intent.ACTION_MAIN)
                .addCategory(android.content.Intent.CATEGORY_HOME)
                .setClass(this, com.hamad.tvhome.MainActivity::class.java)
                .addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK or android.content.Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED),
        )
    }.isSuccess

    private var lastStockRedirect = 0L

    // ---- Overlays ----------------------------------------------------------------------------

    private fun showOverlay(blurBehind: Boolean = false, content: @Composable (OverlayState) -> Unit): Boolean {
        if (overlay != null) return false
        val window = OverlayWindow(this)
        val state = OverlayState(window.keys) { onOverlayDismissed(window) }
        overlay = window
        overlayState = state
        if (!window.show(blurBehind) { content(state) }) {
            overlay = null
            overlayState = null
            return false
        }
        return true
    }

    private fun closeOverlay() {
        overlayState?.close() ?: dismissOverlayNow()
    }

    /** The composable finished its exit spring. Tear down outside its own composition. */
    private fun onOverlayDismissed(window: OverlayWindow) {
        if (overlay === window) {
            overlay = null
            overlayState = null
        }
        main.post { window.destroy() }
    }

    private fun dismissOverlayNow() {
        val window = overlay ?: return
        overlay = null
        overlayState = null
        window.destroy()
    }

    /** True while the frosted backdrop is being captured, so a second press can't open two panels. */
    private var capturingFrost = false

    private fun showControlCenter() {
        if (overlay != null || capturingFrost) return
        mouse.hide()
        // Live blur where the system has it: no screenshot, and video keeps moving behind.
        if (OverlayWindow(this).canBlurBehind) {
            showOverlay(blurBehind = true) { state ->
                ControlCenter(state, controls, frost = null, liveBlur = true) { kind -> onControlSelected(kind) }
            }
            return
        }
        capturingFrost = true
        // Screenshot first (the overlay must not be in it), then open over the frosted copy.
        FrostedBackdrop.capture(this) { frost ->
            capturingFrost = false
            showOverlay { state ->
                ControlCenter(state, controls, frost) { kind -> onControlSelected(kind) }
            }
        }
    }

    private fun onControlSelected(kind: CcKind) {
        val screenshotDelayMs = 250L
        when (kind) {
            // The display is about to go dark: an exit animation would stall until wake.
            CcKind.Sleep, CcKind.ScreenSaver -> {
                dismissOverlayNow()
                controls.perform(kind)
            }
            CcKind.Recents -> { dismissOverlayNow(); showSwitcher() }
            // The panel must be gone before the screenshot is taken or the power menu opens.
            CcKind.Screenshot, CcKind.PowerMenu -> {
                dismissOverlayNow()
                main.postDelayed({ controls.perform(kind) }, screenshotDelayMs)
            }
            CcKind.Cursor -> {
                dismissOverlayNow()
                mouse.toggle(buttons.largeCursor)
                say(if (mouse.active) "Cursor mode. Press the cursor button to exit." else "Normal mode")
            }
            else -> {
                controls.perform(kind)
                closeOverlay()
            }
        }
    }

    private fun showSwitcher() {
        if (overlay != null) return
        val cards = mutableStateOf<List<SwitcherCard>>(listOf(SwitcherCard.Home(emptyList())))
        val pending = catalogAsync()
        val sessionSnapshot = session.toList()
        val dismissedSnapshot = dismissedAt.toMap()
        // First load renders every banner (slow on the box): open at once and fill in.
        var opened = !pending.isCompleted && openSwitcher(cards)
        scope.launch {
            val entries = runCatching { pending.await() }
                .onFailure { Log.e(TAG, "App catalog failed", it) }
                .getOrDefault(emptyList())
            cards.value = withContext(Dispatchers.IO) { buildCards(entries, sessionSnapshot, dismissedSnapshot) }
            if (!opened) opened = openSwitcher(cards)
        }
    }

    private fun openSwitcher(cards: State<List<SwitcherCard>>): Boolean =
        showOverlay { state ->
            AppSwitcher(
                state = state,
                cards = cards.value,
                onOpen = { card -> openCard(card) },
                onClosed = { card -> closeApp(card.entry) },
            )
        }

    private fun buildCards(entries: List<AppEntry>, seen: List<Usage>, dismissed: Map<String, Long>): List<SwitcherCard> {
        val hidden = LauncherPrefs.get(this).state.value.hiddenApps
        val arranged = OrderStore(this).arrange(entries).filter { it.key !in hidden }
        val excluded = usage.homePackages()
        val apps = arranged.filter { !it.isPseudo && it.packageName !in excluded }
        val recents = orderRecents(apps, { it.packageName }, usage.recent(), seen, dismissed)
        return listOf(SwitcherCard.Home(arranged)) + recents.map { SwitcherCard.App(it) }
    }

    private fun openCard(card: SwitcherCard) {
        when (card) {
            is SwitcherCard.Home -> goHome()
            is SwitcherCard.App -> runCatching {
                if (!AppLock.interceptStart(this, card.entry.launchIntent)) startActivity(card.entry.launchIntent)
            }
                .onFailure { Log.w(TAG, "Cannot open ${card.entry.packageName}", it) }
        }
        closeOverlay()
    }

    /** tvOS "swipe up to close": hide the card until next use and stop the app if we may. */
    private fun closeApp(entry: AppEntry) {
        dismissedAt[entry.packageName] = System.currentTimeMillis()
        session.removeAll { it.packageName == entry.packageName }
        val canKill = ContextCompat.checkSelfPermission(this, Manifest.permission.KILL_BACKGROUND_PROCESSES) ==
            PackageManager.PERMISSION_GRANTED
        if (canKill) {
            val am = getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
            runCatching { am.killBackgroundProcesses(entry.packageName) }
                .onFailure { Log.w(TAG, "killBackgroundProcesses failed", it) }
        }
    }

    private fun catalogAsync(): Deferred<List<AppEntry>> =
        catalog ?: scope.async(Dispatchers.Default) { AppRepository(this@SystemUiService).load() }
            .also { catalog = it }

    private companion object {
        const val TAG = "SystemUi"
        const val PASS_HOME_MS = 500L
        const val STOCK_LAUNCHER_X = "com.google.android.apps.tv.launcherx"
        const val STOCK_LAUNCHER_TV = "com.google.android.tvlauncher"
        const val SESSION_LIMIT = 30
        const val WINDOWS_CHECK_MS = 150L
        const val WAKE_CHECK_MS = 300L
        const val GUARD_RECHECK_MS = 1_900L
        const val TEXT_SCAN_LIMIT = 400
        val CLOSE_KEYS = setOf(KeyEvent.KEYCODE_BACK, KeyEvent.KEYCODE_ESCAPE)
        val OWNED_KEYS = setOf(
            KeyEvent.KEYCODE_DPAD_UP,
            KeyEvent.KEYCODE_DPAD_DOWN,
            KeyEvent.KEYCODE_DPAD_LEFT,
            KeyEvent.KEYCODE_DPAD_RIGHT,
            KeyEvent.KEYCODE_DPAD_CENTER,
            KeyEvent.KEYCODE_ENTER,
            KeyEvent.KEYCODE_NUMPAD_ENTER,
        )
        /** Windows that come and go over an app without being "the app the user is in". */
        val TRANSIENT_PACKAGES = setOf("com.android.systemui", "android")
    }
}
