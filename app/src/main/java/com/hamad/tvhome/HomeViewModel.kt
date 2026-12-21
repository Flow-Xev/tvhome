package com.hamad.tvhome

import android.app.Application
import android.app.SearchManager
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.hamad.tvhome.home.Bar
import com.hamad.tvhome.home.ContentRepository
import com.hamad.tvhome.home.HeroItem
import com.hamad.tvhome.home.HeroStore
import com.hamad.tvhome.home.Providers
import com.hamad.tvhome.home.ContentRow
import com.hamad.tvhome.home.RowStore
import com.hamad.tvhome.home.ShelfImages
import com.hamad.tvhome.home.ShelfCursor
import com.hamad.tvhome.home.ShelfNav
import com.hamad.tvhome.home.Tab
import com.hamad.tvhome.home.TabPage
import com.hamad.tvhome.home.Title
import com.hamad.tvhome.home.Zone
import com.hamad.tvhome.prefs.LauncherPrefs
import com.hamad.tvhome.prefs.LauncherSettings
import com.hamad.tvhome.search.SearchActivity
import com.hamad.tvhome.settings.SettingsActivity
import com.hamad.tvhome.tmdb.TmdbClient
import com.hamad.tvhome.weather.WeatherActivity
import com.hamad.tvhome.weather.WeatherRepository
import com.hamad.tvhome.weather.WeatherSnapshot
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.supervisorScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlinx.coroutines.yield

enum class SheetAction(val label: String, val destructive: Boolean = false) {
    Move("Move"),
    Hide("Hide App"),
    Info("App Info"),
    Lock("Lock App"),
    Unlock("Unlock App"),
    Uninstall("Uninstall", destructive = true),
    Cancel("Cancel"),
}

data class Sheet(val app: AppEntry, val actions: List<SheetAction>, val focus: Int = 0)

data class Nudge(val dir: Dir, val id: Long)

/**
 * Home: a floating tab bar (Search · Home · Movies · TV Shows · Apps · Settings) over per-tab
 * pages. All focus lives here as fine-grained snapshot state (see [TabPage]) so the UI only
 * recomposes the pieces a key press actually changes.
 */
class HomeViewModel(app: Application) : AndroidViewModel(app) {
    private val repo = AppRepository(app)
    private val order = OrderStore(app)
    private val prefs = LauncherPrefs.get(app)
    private val tmdb = TmdbClient.get(app)
    private val weatherRepo = WeatherRepository.get(app)
    private val content = ContentRepository(tmdb)
    private val _intents = MutableSharedFlow<Intent>(extraBufferCapacity = 4)
    val intents: SharedFlow<Intent> = _intents
    private val _ticks = MutableSharedFlow<Unit>(extraBufferCapacity = 1)
    /** One event per successful focus move, for the click sound. */
    val ticks: SharedFlow<Unit> = _ticks

    val pages: Map<Tab, TabPage> = Tab.entries.associateWith(::TabPage)
    var tab by mutableStateOf(Tab.Home)
        private set
    var barSlot by mutableIntStateOf(Bar.slotOf(Tab.Home))
        private set
    var apps by mutableStateOf<List<AppEntry>>(emptyList())
        private set
    var editing by mutableStateOf(false)
        private set
    var sheet by mutableStateOf<Sheet?>(null)
        private set
    var pressedKey by mutableStateOf<String?>(null)
        private set
    var nudge by mutableStateOf<Nudge?>(null)
        private set
    var resumed by mutableStateOf(true)
        private set
    var autoplay by mutableStateOf(true)
        private set
    /** Bumped on every key press; the UI's inactivity dim restarts from it. */
    var inputSeq by mutableIntStateOf(0)
        private set
    /** Direction of the last D-pad move (not observed): the newly focused card sways toward it. */
    var lastDir: Dir = Dir.Right
        private set

    val page: TabPage get() = pages.getValue(tab)

    /** Live weather for the pill at the top-left; null (pill hidden) until the first real answer. */
    var weather by mutableStateOf<WeatherSnapshot?>(null)
        private set

    /** Every installed app in the user's order, hidden ones included (they keep their place). */
    private var allApps: List<AppEntry> = emptyList()
    private var settings: LauncherSettings = prefs.state.value
    private var region: String = settings.contentRegion
    private val loads = HashMap<Tab, Job>()
    /**
     * A complete fresh lineup per tab (art kept on disk, already saved), waiting for a calm moment
     * to replace the whole shown hero in one soft crossfade. Never a partial set: see [acceptHero].
     */
    private val pendingHero = HashMap<Tab, List<HeroItem>>()
    private val pendingHeroSince = HashMap<Tab, Long>()
    /** Complete fresh rows per tab, waiting until focus is out of the rows so nothing jumps. */
    private val pendingRows = HashMap<Tab, List<ContentRow>>()
    /** Tabs whose hero / rows are a complete lineup from the network this run (the rest are stale). */
    private val heroOnline = HashSet<Tab>()
    private val rowsOnline = HashSet<Tab>()

    private var nudgeSeq = 0L

    init {
        autoplay = settings.topShelfAutoplay
        pages.getValue(Tab.Home).row = Zone.HERO
        restoreSavedHero()
        reload()
        viewModelScope.launch { prefs.state.collect(::applySettings) }
        viewModelScope.launch {
            weatherRepo.snapshot.collect {
                weather = it
                if (it == null && barSlot == Bar.WEATHER) barSlot = Bar.slotOf(tab)
            }
        }
        viewModelScope.launch {
            while (true) {
                weatherRepo.refresh()
                delay(WEATHER_REFRESH_MS)
            }
        }
    }

    // ── Saved hero, gradual refresh ─────────────────────────────────────────────────────────

    /**
     * The last stack and rows that loaded, put on the pages before the first frame (offline, slow
     * network, cold start): Home opens on real titles with their names, logos and details instead
     * of placeholders or the wallpaper, and fresh content replaces them as it arrives.
     */
    private fun restoreSavedHero() {
        val app = getApplication<Application>()
        for (t in CONTENT_TABS) {
            val p = pages.getValue(t)
            val saved = runCatching { HeroStore.loadNow(app, t) }.getOrDefault(emptyList())
            if (saved.isNotEmpty() && p.hero.isEmpty()) {
                p.hero = saved
                p.heroPage = 0
                p.heroLoading = false
            }
            val rows = runCatching { RowStore.loadNow(app, t) }.getOrDefault(emptyList())
            if (rows.isNotEmpty() && p.rows.isEmpty()) {
                p.rows = rows
                p.rowsCached = true
                p.rowsLoading = false
            }
        }
        // Focus settling reads state declared further down this class: run it once construction is done.
        viewModelScope.launch {
            yield()
            CONTENT_TABS.forEach { settleFocus(pages.getValue(it)) }
        }
        // Puts waiting lineups in at a calm moment (see applyPendingIfCalm).
        viewModelScope.launch {
            var seenSeq = inputSeq
            var seqAt = android.os.SystemClock.uptimeMillis()
            while (true) {
                delay(SWAP_TICK_MS)
                val now = android.os.SystemClock.uptimeMillis()
                if (inputSeq != seenSeq) {
                    seenSeq = inputSeq
                    seqAt = now
                }
                for (t in CONTENT_TABS) applyPendingIfCalm(t, idleMs = now - seqAt, now = now)
            }
        }
        staleLoop()
    }

    private fun heroVisible(tab: Tab) = resumed && this.tab == tab

    private fun autoplaying(p: TabPage) =
        autoplay && p.row < 0 && p.hero.size > 1 && p.autoAdvances < p.hero.size && sheet == null

    /** Focus is on one of the title rows (not the hero, the bar or the apps row). */
    private fun inTitleRows(p: TabPage) = p.row >= (if (showsAppsRow(p)) 1 else 0)

    /**
     * A waiting lineup goes in when nobody would see a jump: at once on a tab that isn't on
     * screen; while autoplay pages, with its next turn ([autoAdvance]); otherwise once the remote
     * has been still for a moment. Rows wait until focus is out of them, so focus and scroll stay put.
     */
    private fun applyPendingIfCalm(tab: Tab, idleMs: Long, now: Long) {
        val p = pages.getValue(tab)
        val visible = heroVisible(tab)
        if (pendingHero.containsKey(tab)) {
            val waited = now - (pendingHeroSince[tab] ?: now)
            val calm = when {
                !visible -> true
                sheet != null -> false
                autoplaying(p) -> waited >= HERO_PENDING_MAX_MS && idleMs >= HERO_IDLE_SWAP_MS
                p.row == Zone.HERO -> idleMs >= HERO_IDLE_SWAP_MS
                else -> idleMs >= ROW_IDLE_SWAP_MS
            }
            if (calm) applyHero(tab)
        }
        if (pendingRows.containsKey(tab) && (!visible || !inTitleRows(p))) applyRows(tab)
    }

    /** Replaces the whole shown hero with the waiting lineup; the backdrop crossfades softly. */
    private fun applyHero(tab: Tab) {
        val fresh = pendingHero.remove(tab) ?: return
        pendingHeroSince.remove(tab)
        val p = pages.getValue(tab)
        p.heroEpoch++
        p.hero = fresh
        p.heroPage = 0
        p.heroLoading = false
        settleFocus(p)
    }

    /** Replaces every shown row with the waiting ones (cards keep their column per row id). */
    private fun applyRows(tab: Tab) {
        val rows = pendingRows.remove(tab) ?: return
        val p = pages.getValue(tab)
        p.rows = rows
        p.rowsCached = false
        p.rowsLoading = false
        settleFocus(p)
    }

    /**
     * A hero lineup came back from the network. A poor link can return only a few titles, or
     * only a few whose art downloads, so the saved stack and the shown hero are only ever
     * replaced by a complete set ([isFullHero]); a short one is dropped and the tab stays stale
     * so it is fetched again. An empty hero takes whatever arrives, since anything beats nothing.
     */
    private suspend fun acceptHero(tab: Tab, p: TabPage, fresh: List<HeroItem>) {
        if (fresh.isEmpty()) return
        val app = getApplication<Application>()
        val showsFresh = p.hero.isEmpty()
        if (showsFresh) {
            p.hero = fresh
            p.heroPage = 0
        }
        val kept = keepAll(fresh)
        if (!isFullHero(kept, fresh, p.hero.size)) return
        HeroStore.save(app, tab, kept)
        heroOnline += tab
        if (showsFresh && p.hero === fresh) return
        ShelfImages.prefetchLogo(app, kept.first())
        pendingHero[tab] = kept
        pendingHeroSince[tab] = android.os.SystemClock.uptimeMillis()
        if (!heroVisible(tab)) applyHero(tab)
    }

    private fun isFullHero(kept: List<HeroItem>, fresh: List<HeroItem>, shown: Int): Boolean =
        kept.size >= HeroStore.MIN_FULL || (kept.isNotEmpty() && kept.size == fresh.size && kept.size >= shown)

    /** Downloads and keeps each item's art (a few at a time), in order; items whose art fails drop out. */
    private suspend fun keepAll(items: List<HeroItem>): List<HeroItem> = coroutineScope {
        val app = getApplication<Application>()
        val gate = Semaphore(HERO_KEEP_PARALLEL)
        items.map { item ->
            async {
                gate.withPermit {
                    try {
                        item.takeIf { HeroStore.keep(app, it) }
                    } catch (e: kotlinx.coroutines.CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        null
                    }
                }
            }
        }.awaitAll().filterNotNull()
    }

    /**
     * Rows came back from the network. Only a complete set ([ROWS_FULL_SHARE] of the expected
     * rows) replaces the shown rows and the saved ones, and only after the first cards' art is on
     * disk, so the new rows appear with their pictures rather than empty frames.
     */
    private suspend fun acceptRows(tab: Tab, p: TabPage, fresh: List<ContentRow>, expected: Int) {
        if (fresh.isEmpty()) return
        val app = getApplication<Application>()
        val full = fresh.size >= kotlin.math.ceil(expected * ROWS_FULL_SHARE).toInt()
        if (p.rows.isEmpty()) {
            p.rows = fresh
            p.rowsCached = !full
            if (full) {
                rowsOnline += tab
                RowStore.save(app, tab, fresh)
            }
            return
        }
        if (!full) return
        RowStore.prefetch(app, fresh)
        RowStore.save(app, tab, fresh)
        rowsOnline += tab
        pendingRows[tab] = fresh
        if (!heroVisible(tab) || !inTitleRows(p)) applyRows(tab)
    }

    fun reload() {
        viewModelScope.launch {
            allApps = withContext(Dispatchers.Default) { order.arrange(repo.load()) }
            publishApps()
            ensureContent(Tab.Home)
            delay(PREFETCH_DELAY_MS)
            ensureContent(Tab.Movies)
            ensureContent(Tab.Shows)
        }
    }

    /** When Home was last left; coming back after a while (or the TV waking) brings a new lineup. */
    private var pausedAt = 0L

    fun onResume() {
        resumed = true
        applySettings(prefs.state.value)
        // The full reload never runs in front of the user: it only happens while another app is
        // open (see onPause). Coming back just cancels a reload that has not started yet.
        backgroundRefresh?.cancel()
        backgroundRefresh = null
        // Offline at boot: try again whenever Home comes back.
        if (allApps.isNotEmpty()) Tab.entries.forEach { if (isEmpty(pages.getValue(it))) ensureContent(it) }
        // Rows can load while the hero failed (one flaky request is enough): bring the hero back too.
        if (allApps.isNotEmpty()) Tab.entries.forEach(::ensureHero)
    }

    /** New hero picks and rows for every content tab; the old ones stay until the new ones land. */
    fun refreshLineup() {
        for (t in CONTENT_TABS) {
            loads[t]?.cancel()
            loads.remove(t)
            pages.getValue(t).heroPage = 0
            ensureContent(t, force = true)
        }
    }

    private var backgroundRefresh: Job? = null

    /**
     * Coming back from an app keeps the same hero and rows, exactly where they were. A new lineup
     * is only fetched while the screen is off (TV asleep), so waking the TV still shows fresh picks
     * and nothing ever reshuffles in front of the user.
     */
    fun onPause() {
        pausedAt = System.currentTimeMillis()
        resumed = false
        // Nobody is looking: whatever complete lineup is waiting goes in now.
        CONTENT_TABS.forEach {
            applyHero(it)
            applyRows(it)
        }
    }

    private val screenOff = object : android.content.BroadcastReceiver() {
        override fun onReceive(context: android.content.Context, intent: android.content.Intent) {
            if (intent.action == android.content.Intent.ACTION_SCREEN_OFF && allApps.isNotEmpty()) refreshLineup()
        }
    }

    init {
        androidx.core.content.ContextCompat.registerReceiver(
            app,
            screenOff,
            android.content.IntentFilter(android.content.Intent.ACTION_SCREEN_OFF),
            androidx.core.content.ContextCompat.RECEIVER_NOT_EXPORTED,
        )
    }

    override fun onCleared() {
        runCatching { getApplication<Application>().getSystemService(android.net.ConnectivityManager::class.java)?.unregisterNetworkCallback(network) }
        runCatching { getApplication<Application>().unregisterReceiver(screenOff) }
        super.onCleared()
    }

    // ── Settings & content ───────────────────────────────────────────────────────────────────

    private fun applySettings(next: LauncherSettings) {
        val prev = settings
        settings = next
        autoplay = next.topShelfAutoplay
        if (next.hiddenApps != prev.hiddenApps) publishApps()
        if (next.weatherCity != prev.weatherCity) viewModelScope.launch { weatherRepo.refresh(force = true) }
        if (next.contentRegion != region) {
            region = next.contentRegion
            loads.values.forEach { it.cancel() }
            loads.clear()
            pendingHero.clear()
            pendingRows.clear()
            heroOnline.clear()
            rowsOnline.clear()
            Tab.entries.forEach { ensureContent(it, force = true) }
        }
    }

    /** Re-derives the visible apps from [allApps] minus hidden ones, keeping grid focus on the same app. */
    private fun publishApps() {
        val grid = pages.getValue(Tab.Apps)
        val focusKey = apps.getOrNull(grid.gridFocus)?.key
        val visible = allApps.filter { it.key !in settings.hiddenApps }
        val keyIndex = visible.indexOfFirst { it.key == focusKey }
        apps = visible
        grid.gridFocus = if (keyIndex >= 0) keyIndex else grid.gridFocus.coerceIn(0, (visible.size - 1).coerceAtLeast(0))
        editing = editing && visible.isNotEmpty()
        sheet = null
        pages.values.forEach(::settleFocus)
    }

    /**
     * A page still needs loading while it has no rows, or shows the saved hero or rows from an
     * earlier run (or a short set from a poor link) instead of a complete lineup from today.
     */
    private fun isEmpty(p: TabPage) = p.tab != Tab.Apps && (p.rows.isEmpty() || isStale(p.tab))

    private fun isStale(tab: Tab) = tab != Tab.Apps && (tab !in heroOnline || tab !in rowsOnline)

    /** Loads every content tab up front so switching tabs never waits on the network. */
    fun prefetchTabs() {
        for (t in Tab.entries) ensureContent(t)
    }

    private fun ensureContent(tab: Tab, force: Boolean = false) {
        if (tab == Tab.Apps) return
        val p = pages.getValue(tab)
        if (loads[tab]?.isActive == true) return
        if (!force && !isEmpty(p)) return
        val hero = force || tab !in heroOnline
        val rows = force || tab !in rowsOnline
        if (hero && p.hero.isEmpty()) p.heroLoading = true
        if (rows && p.rows.isEmpty()) p.rowsLoading = true
        val reg = region
        loads[tab] = viewModelScope.launch { load(tab, p, reg, hero, rows) }
    }

    /** Fetches the hero and/or rows of one tab side by side; each is accepted on its own. */
    private suspend fun load(tab: Tab, p: TabPage, reg: String, hero: Boolean, rows: Boolean): Unit = supervisorScope {
        val installed = allApps.mapTo(HashSet()) { it.packageName }
        if (hero) launch {
            try {
                val fresh = content.hero(tab, reg, installed)
                if (reg == region) acceptHero(tab, p, fresh)
            } finally {
                p.heroLoading = false
                settleFocus(p)
            }
        }
        if (rows) launch {
            try {
                val fresh = content.rows(tab, reg, installed)
                if (reg == region) acceptRows(tab, p, fresh, content.expectedRows(tab, installed))
            } finally {
                p.rowsLoading = false
                settleFocus(p)
            }
        }
        Unit
    }

    /** Backoff step of [staleLoop]; reset when the network comes back. */
    private var staleStep = 0

    /**
     * While any tab still shows saved (or short) content, try again on a backoff, so a box that
     * sat on a poor link, or booted before the router, picks up today's lineup on its own even
     * if Android never reports the network as validated.
     */
    private fun staleLoop() = viewModelScope.launch {
        while (true) {
            delay(STALE_RETRY_MS[staleStep.coerceAtMost(STALE_RETRY_MS.lastIndex)])
            val stale = CONTENT_TABS.filter(::isStale)
            if (allApps.isEmpty() || stale.isEmpty()) {
                staleStep = 0
                continue
            }
            staleStep++
            stale.forEach { ensureContent(it) }
        }
    }

    /**
     * The network came back (Wi-Fi reconnect, router reboot, box booted before the router):
     * every tab still on saved or short content fetches a complete lineup, which then replaces
     * all of its hero and rows (see [acceptHero], [acceptRows]).
     */
    private fun onNetworkBack() {
        staleStep = 0
        if (allApps.isEmpty()) return
        CONTENT_TABS.forEach { ensureContent(it) }
    }

    /** The default network has validated internet (not just a Wi-Fi link). Main thread only. */
    private var online = false
    private var comeback: Job? = null

    private fun setOnline(ok: Boolean) {
        val was = online
        online = ok
        if (!ok || was) return
        comeback?.cancel()
        comeback = viewModelScope.launch {
            // Let DNS and the route settle; the first request on a fresh link often fails.
            delay(NETWORK_SETTLE_MS)
            onNetworkBack()
        }
    }

    /** Callbacks arrive on a binder thread: every state change hops to the main thread. */
    private val network = object : android.net.ConnectivityManager.NetworkCallback() {
        override fun onCapabilitiesChanged(n: android.net.Network, caps: android.net.NetworkCapabilities) {
            val ok = hasInternet(caps)
            viewModelScope.launch(Dispatchers.Main) { setOnline(ok) }
        }

        override fun onLost(n: android.net.Network) {
            viewModelScope.launch(Dispatchers.Main) { setOnline(false) }
        }
    }

    private fun hasInternet(caps: android.net.NetworkCapabilities?) =
        caps != null &&
            caps.hasCapability(android.net.NetworkCapabilities.NET_CAPABILITY_INTERNET) &&
            caps.hasCapability(android.net.NetworkCapabilities.NET_CAPABILITY_VALIDATED)

    init {
        runCatching {
            val cm = getApplication<Application>().getSystemService(android.net.ConnectivityManager::class.java)
            online = hasInternet(cm?.getNetworkCapabilities(cm.activeNetwork))
            cm?.registerDefaultNetworkCallback(network)
        }
    }

    /** A content tab with no hero (offline at boot, one failed request): load it again. */
    private fun ensureHero(tab: Tab) {
        if (tab == Tab.Apps || pages.getValue(tab).hero.isNotEmpty()) return
        heroOnline -= tab
        ensureContent(tab)
    }

    /** Keeps a page's focus on something that exists after its content or the app list changed. */
    private fun settleFocus(p: TabPage) {
        if (p.tab == Tab.Apps) {
            if (apps.isEmpty() && p.row >= 0) p.row = Zone.BAR
            return
        }
        val rows = rowCount(p)
        when {
            p.row == Zone.HERO && !p.hasHero -> p.row = if (rows > 0) 0 else Zone.BAR
            p.row >= rows -> p.row = when {
                rows > 0 -> rows - 1
                p.hasHero -> Zone.HERO
                else -> Zone.BAR
            }
        }
    }

    // ── Rows of a page (the UI lays them out in this same order) ─────────────────────────────

    fun showsAppsRow(p: TabPage): Boolean = p.tab == Tab.Home && apps.isNotEmpty()

    private fun rowCount(p: TabPage): Int = (if (showsAppsRow(p)) 1 else 0) + p.rows.size

    private fun rowId(p: TabPage, row: Int): String =
        if (showsAppsRow(p)) {
            if (row == 0) APPS_ROW else p.rows[row - 1].id
        } else {
            p.rows[row].id
        }

    private fun rowSize(p: TabPage, row: Int): Int =
        if (showsAppsRow(p)) {
            if (row == 0) apps.size else p.rows[row - 1].items.size
        } else {
            p.rows[row].items.size
        }

    private fun titleAt(p: TabPage, row: Int, col: Int): Title? {
        val content = if (showsAppsRow(p)) p.rows.getOrNull(row - 1) else p.rows.getOrNull(row)
        return content?.items?.getOrNull(col)
    }

    // ── Input ────────────────────────────────────────────────────────────────────────────────

    fun onDirection(dir: Dir) {
        val p = page
        inputSeq++
        lastDir = dir
        when {
            sheet != null -> moveSheet(dir)
            editing -> moveApp(dir)
            p.row == Zone.BAR -> moveInBar(p, dir)
            p.tab == Tab.Apps -> moveInGrid(p, dir)
            p.row == Zone.HERO -> moveInHero(p, dir)
            else -> moveInRows(p, dir)
        }
    }

    fun onSelect() {
        val p = page
        inputSeq++
        val s = sheet
        when {
            s != null -> runSheetAction(s.actions[s.focus], s.app)
            editing -> finishEditing()
            p.row == Zone.BAR -> selectInBar(p)
            p.tab == Tab.Apps -> apps.getOrNull(p.gridFocus)?.let { launch(it.key, it.launchIntent) }
            p.row == Zone.HERO -> selectHero(p)
            else -> selectInRows(p)
        }
    }

    fun onLongSelect() {
        val p = page
        inputSeq++
        when {
            sheet != null -> Unit
            editing -> openSheet(apps.getOrNull(p.gridFocus), fromEditing = true)
            p.tab == Tab.Apps && p.row >= 0 && apps.isNotEmpty() -> editing = true
            else -> focusedApp(p)?.let(::startMoving)
        }
    }

    fun onMenu() {
        val p = page
        inputSeq++
        when {
            sheet != null -> sheet = null
            p.tab == Tab.Apps && p.row >= 0 -> openSheet(apps.getOrNull(p.gridFocus), fromEditing = editing)
            else -> openSheet(focusedApp(p), fromEditing = false)
        }
    }

    /** Back unwinds one level and never leaves Home: content → tab bar → Home tab. */
    fun onBack() {
        val p = page
        inputSeq++
        when {
            sheet != null -> sheet = null
            editing -> finishEditing()
            p.row != Zone.BAR -> {
                p.row = Zone.BAR
                p.autoAdvances = 0
                barSlot = Bar.slotOf(tab)
                tick()
            }
            barSlot != Bar.slotOf(tab) -> {
                barSlot = Bar.slotOf(tab)
                tick()
            }
            tab != Tab.Home -> {
                switchTab(Tab.Home)
                barSlot = Bar.slotOf(Tab.Home)
                tick()
            }
        }
    }

    /** Home pressed while already home: the Home tab, scrolled to the top, everything dismissed. */
    fun onHome() {
        inputSeq++
        if (editing) persistOrder(apps)
        editing = false
        sheet = null
        pressedKey = null
        switchTab(Tab.Home)
        barSlot = Bar.slotOf(Tab.Home)
        val home = page
        home.heroButton = ShelfNav.PLAY
        home.autoAdvances = 0
        home.row = when {
            home.hasHero -> Zone.HERO
            rowCount(home) > 0 -> 0
            else -> Zone.BAR
        }
    }

    /** Autoplay: one page per call; stops after one full loop so an idle screen goes still. */
    fun autoAdvance() {
        val p = page
        // A complete new lineup waiting? It arrives as this turn, in one soft crossfade.
        if (pendingHero.containsKey(p.tab)) return applyHero(p.tab)
        if (p.hero.size < 2) return
        p.heroPage = (p.heroPage + 1) % p.hero.size
        // Not counted: automatic rotation keeps going; only paging by hand pauses it.
    }

    // ── Movement ─────────────────────────────────────────────────────────────────────────────

    private fun moveInBar(p: TabPage, dir: Dir) {
        when (dir) {
            Dir.Left, Dir.Right -> {
                if (barSlot == Bar.BLUETOOTH) {
                    if (dir == Dir.Left) {
                        barSlot = Bar.STATUS
                        tick()
                    } else {
                        nudge(dir)
                    }
                    return
                }
                if (barSlot == Bar.STATUS) {
                    barSlot = if (dir == Dir.Left) Bar.SETTINGS else Bar.BLUETOOTH
                    tick()
                    return
                }
                if (barSlot == Bar.SETTINGS && dir == Dir.Right) {
                    barSlot = Bar.STATUS
                    tick()
                    return
                }
                if (barSlot == Bar.WEATHER) {
                    if (dir == Dir.Right) {
                        barSlot = Bar.SEARCH
                        tick()
                    } else {
                        nudge(dir)
                    }
                    return
                }
                if (barSlot == Bar.SEARCH && dir == Dir.Left && weather != null) {
                    barSlot = Bar.WEATHER
                    tick()
                    return
                }
                val next = barSlot + dir.dx
                if (next !in 0 until Bar.COUNT) return nudge(dir)
                barSlot = next
                Bar.tabAt(next)?.let(::switchTab)
                tick()
            }
            Dir.Down -> enterContent(p)
            Dir.Up -> nudge(dir)
        }
    }

    private fun switchTab(next: Tab) {
        if (next == tab) return
        tab = next
        val p = pages.getValue(next)
        p.row = Zone.BAR
        p.autoAdvances = 0
        ensureContent(next)
    }

    private fun enterContent(p: TabPage) {
        val target = when {
            p.tab == Tab.Apps -> if (apps.isNotEmpty()) 0 else null
            p.hasHero -> Zone.HERO
            rowCount(p) > 0 -> 0
            else -> null
        } ?: return nudge(Dir.Down)
        if (p.tab == Tab.Apps) p.gridFocus = p.gridFocus.coerceIn(0, apps.size - 1)
        p.row = target
        barSlot = Bar.slotOf(p.tab)
        tick()
    }

    private fun leaveToBar(p: TabPage) {
        p.row = Zone.BAR
        barSlot = Bar.slotOf(p.tab)
        tick()
    }

    private fun moveInGrid(p: TabPage, dir: Dir) {
        if (dir == Dir.Up && p.gridFocus < GridNav.COLUMNS) return leaveToBar(p)
        val next = GridNav.move(p.gridFocus, apps.size, dir) ?: return nudge(dir)
        p.gridFocus = next
        tick()
    }

    private fun moveInHero(p: TabPage, dir: Dir) {
        when (dir) {
            Dir.Up -> leaveToBar(p)
            Dir.Down -> if (rowCount(p) > 0) focusRow(p, 0) else nudge(dir)
            Dir.Left, Dir.Right -> {
                if (p.hero.isEmpty()) return nudge(dir)
                val next = ShelfNav.move(ShelfCursor(p.heroPage, p.heroButton), p.hero.size, dir)
                    ?: return nudge(dir)
                // Paging by hand ends autoplay until focus leaves the hero (HIG: "until focused").
                if (next.page != p.heroPage && pendingHero.containsKey(p.tab)) {
                    // Paging while a new lineup waits: the page turn brings it in.
                    applyHero(p.tab)
                    p.autoAdvances = p.hero.size
                    p.heroButton = next.button
                    tick()
                    return
                }
                if (next.page != p.heroPage) p.autoAdvances = p.hero.size
                p.heroPage = next.page
                p.heroButton = next.button
                tick()
            }
        }
    }

    private fun moveInRows(p: TabPage, dir: Dir) {
        val r = p.row
        when (dir) {
            Dir.Left, Dir.Right -> {
                val col = p.col(rowId(p, r))
                val next = col.intValue.coerceAtMost(rowSize(p, r) - 1) + dir.dx
                if (next !in 0 until rowSize(p, r)) return nudge(dir)
                col.intValue = next
                tick()
            }
            Dir.Up -> when {
                r > 0 -> focusRow(p, r - 1)
                p.hasHero -> {
                    p.row = Zone.HERO
                    p.heroButton = ShelfNav.PLAY
                    p.autoAdvances = 0
                    tick()
                }
                else -> {
                    ensureHero(p.tab)
                    leaveToBar(p)
                }
            }
            Dir.Down -> if (r + 1 < rowCount(p)) focusRow(p, r + 1) else nudge(dir)
        }
    }

    private fun focusRow(p: TabPage, row: Int) {
        val col = p.col(rowId(p, row))
        col.intValue = col.intValue.coerceIn(0, (rowSize(p, row) - 1).coerceAtLeast(0))
        p.row = row
        tick()
    }

    private fun moveApp(dir: Dir) {
        val p = pages.getValue(Tab.Apps)
        val target = GridNav.move(p.gridFocus, apps.size, dir) ?: return nudge(dir)
        apps = GridNav.reorder(apps, p.gridFocus, target)
        p.gridFocus = target
        tick()
    }

    private fun moveSheet(dir: Dir) {
        val s = sheet ?: return
        val next = s.focus + dir.dy
        if (dir.dy != 0 && next in s.actions.indices) {
            sheet = s.copy(focus = next)
            tick()
        }
    }

    private fun tick() {
        _ticks.tryEmit(Unit)
    }

    private fun nudge(dir: Dir) {
        nudge = Nudge(dir, ++nudgeSeq)
    }

    // ── Selection ────────────────────────────────────────────────────────────────────────────

    private fun selectInBar(p: TabPage) {
        val app = getApplication<Application>()
        when (barSlot) {
            Bar.SEARCH -> launch(barKey(Bar.SEARCH), Intent(app, SearchActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            Bar.SETTINGS -> launch(barKey(Bar.SETTINGS), Intent(app, SettingsActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            Bar.WEATHER -> openWeather()
            Bar.STATUS -> openWifiSettings()
            Bar.BLUETOOTH -> openBluetoothSettings()
            else -> enterContent(p)
        }
    }

    /** Opens the full Weather screen (also reachable by tapping or clicking the pill). */
    fun openWeather() {
        if (weather == null) return
        val app = getApplication<Application>()
        launch(barKey(Bar.WEATHER), Intent(app, WeatherActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }

    /** Opens the system Wi-Fi settings (also reachable by tapping or clicking the Wi-Fi pill). */
    fun openWifiSettings() {
        val app = getApplication<Application>()
        val intent = listOf(
            Intent(android.provider.Settings.ACTION_WIFI_SETTINGS),
            Intent(android.provider.Settings.ACTION_WIRELESS_SETTINGS),
            Intent(android.provider.Settings.ACTION_SETTINGS),
        ).firstOrNull { app.packageManager.resolveActivity(it, 0) != null } ?: return
        launch(barKey(Bar.STATUS), intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }

    /** Opens the system Bluetooth settings (also reachable by tapping or clicking the Bluetooth pill). */
    fun openBluetoothSettings() {
        val app = getApplication<Application>()
        val intent = listOf(
            Intent(android.provider.Settings.ACTION_BLUETOOTH_SETTINGS),
            Intent(android.provider.Settings.ACTION_SETTINGS),
        ).firstOrNull { app.packageManager.resolveActivity(it, 0) != null } ?: return
        launch(barKey(Bar.BLUETOOTH), intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }

    private fun selectHero(p: TabPage) {
        // What the viewer sees is what plays: the shown art's item, even mid-crossfade.
        val item = p.shownHero ?: p.heroItem ?: return
        if (p.heroButton == ShelfNav.MORE_INFO) launch(KEY_MORE_INFO, productPage(item.title)) else play(item)
    }

    private fun selectInRows(p: TabPage) {
        val r = p.row
        val col = p.col(rowId(p, r)).intValue
        if (showsAppsRow(p) && r == 0) {
            apps.getOrNull(col)?.let { launch(it.key, it.launchIntent) }
            return
        }
        val title = titleAt(p, r, col) ?: return
        // Home plays straight away; Movies and TV Shows open the page with the Open in Castle button.
        if (p.tab == Tab.Home) {
            Streamer.pick(getApplication(), allApps)?.let { return streamIn(cardKey(rowId(p, r), title.id), it, title.name) }
        }
        launch(cardKey(rowId(p, r), title.id), productPage(title))
    }

    /** What a screen reader should say for the current focus (focus here is virtual). */
    fun spokenFocus(): String {
        sheet?.let { return it.actions[it.focus].label }
        val p = page
        return when (p.row) {
            Zone.BAR -> when (barSlot) {
                Bar.SEARCH -> "Search"
                Bar.SETTINGS -> "Settings"
                Bar.STATUS -> "Wi-Fi settings"
                Bar.BLUETOOTH -> "Bluetooth settings"
                Bar.WEATHER -> weather?.let { "Weather, ${it.city.name}, ${it.temp} degrees, ${com.hamad.tvhome.weather.WeatherCodes.label(it.code, it.isDay)}" }.orEmpty()
                else -> Bar.tabAt(barSlot)?.label.orEmpty()
            }
            Zone.HERO -> (p.shownHero ?: p.heroItem)?.let {
                "${it.title.name}, ${if (p.heroButton == ShelfNav.MORE_INFO) "More info" else "Play"}"
            }.orEmpty()
            else -> if (tab == Tab.Apps) apps.getOrNull(p.gridFocus)?.label.orEmpty() else {
                val col = p.col(rowId(p, p.row)).intValue
                focusedApp(p)?.label ?: titleAt(p, p.row, col)?.name.orEmpty()
            }
        }
    }

    private fun focusedApp(p: TabPage): AppEntry? =
        if (showsAppsRow(p) && p.row == 0) apps.getOrNull(p.col(APPS_ROW).intValue) else null

    /** Play opens the streaming app it's featured on, else one that carries it, else its trailer. */
    private fun play(item: HeroItem) {
        Streamer.pick(getApplication(), allApps)?.let { return streamIn(KEY_PLAY, it, item.title.name) }
        // No movie app installed: fall through to the featured provider / trailer.
        installedApp(item.providerPackage)?.let { return launch(KEY_PLAY, it.launchIntent) }
        pressedKey = KEY_PLAY
        viewModelScope.launch {
            val t = item.title
            val ids = tmdb.watchProviders(t.tmdbId, t.mediaType, region)
                .ifEmpty { if (region != FALLBACK_REGION) tmdb.watchProviders(t.tmdbId, t.mediaType, FALLBACK_REGION) else emptyList() }
            val carrier = ids.firstNotNullOfOrNull { installedApp(Providers.packageFor(it)) }
            launch(KEY_PLAY, carrier?.launchIntent ?: trailer(t))
        }
    }

    /** Opens the app, then has it search for the title. */
    private fun streamIn(key: String, app: AppEntry, name: String) {
        val (intent, typed) = Streamer.intentFor(getApplication(), app.packageName, name, app.launchIntent)
        launch(key, intent)
        if (typed) viewModelScope.launch {
            delay(600)
            Streamer.requestSearch(getApplication(), app.packageName, name)
        }
    }

    private fun installedApp(pkg: String?): AppEntry? = pkg?.let { p -> allApps.firstOrNull { it.packageName == p } }

    /**
     * The title's trailer search on YouTube: its search intent if the installed YouTube takes one,
     * else the results URL in YouTube, else the browser, else just YouTube itself.
     */
    private fun trailer(t: Title): Intent {
        val query = "${t.name} trailer"
        val url = Uri.parse("https://www.youtube.com/results?search_query=" + Uri.encode(query))
        val youTube = installedApp(Providers.YOUTUBE_PACKAGE)
        val candidates = listOfNotNull(
            youTube?.let { Intent(Intent.ACTION_SEARCH).setPackage(it.packageName).putExtra(SearchManager.QUERY, query) },
            youTube?.let { Intent(Intent.ACTION_VIEW, url).setPackage(it.packageName) },
            Intent(Intent.ACTION_VIEW, url),
        )
        val pm = getApplication<Application>().packageManager
        val pick = candidates.firstOrNull { it.resolveActivity(pm) != null } ?: youTube?.launchIntent ?: candidates.last()
        return Intent(pick).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    }

    private fun productPage(t: Title): Intent =
        Intent(getApplication(), SearchActivity::class.java)
            .putExtra(EXTRA_TMDB_ID, t.tmdbId)
            .putExtra(EXTRA_TMDB_TYPE, t.mediaType)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)

    // ── Editing & the action sheet ───────────────────────────────────────────────────────────

    private fun finishEditing() {
        persistOrder(apps)
        editing = false
    }

    /** Saves the visible order; hidden apps keep their relative order after it. */
    private fun persistOrder(visible: List<AppEntry>) {
        val visibleKeys = visible.mapTo(HashSet()) { it.key }
        allApps = visible + allApps.filter { it.key !in visibleKeys }
        order.save(allApps)
    }

    private fun openSheet(app: AppEntry?, fromEditing: Boolean) {
        app ?: return
        val actions = buildList {
            if (!fromEditing) add(SheetAction.Move)
            if (!app.isPseudo) add(SheetAction.Hide)
            if (!app.isPseudo) add(SheetAction.Info)
            if (!app.isPseudo) {
                val locked = com.hamad.tvhome.lock.AppLockStore(getApplication()).isLocked(app.packageName)
                add(if (locked) SheetAction.Unlock else SheetAction.Lock)
            }
            if (app.isRemovable) add(SheetAction.Uninstall)
            add(SheetAction.Cancel)
        }
        sheet = Sheet(app, actions)
    }

    private fun runSheetAction(action: SheetAction, app: AppEntry) {
        sheet = null
        when (action) {
            SheetAction.Move -> startMoving(app)
            SheetAction.Hide -> {
                if (editing) finishEditing()
                prefs.update { it.copy(hiddenApps = it.hiddenApps + app.key) }
            }
            SheetAction.Info -> _intents.tryEmit(
                Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:${app.packageName}"))
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            )
            SheetAction.Uninstall -> {
                if (editing) finishEditing()
                _intents.tryEmit(
                    Intent(Intent.ACTION_DELETE, Uri.parse("package:${app.packageName}"))
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                )
            }
            SheetAction.Lock -> _intents.tryEmit(com.hamad.tvhome.lock.AppLockActivity.lock(getApplication(), app.packageName))
            SheetAction.Unlock -> _intents.tryEmit(com.hamad.tvhome.lock.AppLockActivity.remove(getApplication(), app.packageName))
            SheetAction.Cancel -> Unit
        }
    }

    /** Moving happens in the Apps grid; from the Home row it jumps there with the app picked up. */
    private fun startMoving(app: AppEntry) {
        val index = apps.indexOfFirst { it.key == app.key }
        if (index < 0) return
        switchTab(Tab.Apps)
        barSlot = Bar.slotOf(Tab.Apps)
        val grid = pages.getValue(Tab.Apps)
        grid.gridFocus = index
        grid.row = 0
        editing = true
    }

    /** tvOS's highlighted state: the target dips and brightens for a beat, then the app opens. */
    private fun launch(pressKey: String, intent: Intent) {
        pressedKey = pressKey
        viewModelScope.launch {
            delay(PRESS_MS)
            _intents.emit(intent)
            delay(PRESS_MS)
            if (pressedKey == pressKey) pressedKey = null
        }
    }

    companion object {
        /** Away from Home this long (or the TV slept) → a fresh hero and rows. */
        const val FRESH_AFTER_MS = 30_000L
        const val APPS_ROW = "apps"
        const val KEY_PLAY = "hero:play"
        const val KEY_MORE_INFO = "hero:info"
        const val EXTRA_TMDB_ID = "tmdb_id"
        const val EXTRA_TMDB_TYPE = "tmdb_type"
        private const val FALLBACK_REGION = "US"
        private const val PRESS_MS = 120L
        private const val PREFETCH_DELAY_MS = 4_000L
        private const val WEATHER_REFRESH_MS = 20L * 60 * 1000
        private val CONTENT_TABS = listOf(Tab.Home, Tab.Movies, Tab.Shows)
        /** How often a waiting lineup checks whether it may go in. */
        private const val SWAP_TICK_MS = 1_000L
        /** Remote still this long with focus on the hero: the new lineup may crossfade in. */
        private const val HERO_IDLE_SWAP_MS = 4_000L
        /** Remote still this long with focus on the bar or the apps row. */
        private const val ROW_IDLE_SWAP_MS = 1_500L
        /** Autoplay normally brings the lineup within one turn; this is the backstop. */
        private const val HERO_PENDING_MAX_MS = 15_000L
        private const val HERO_KEEP_PARALLEL = 3
        /** A fresh row set this complete (vs. the rows the tab asks for) counts as a full lineup. */
        private const val ROWS_FULL_SHARE = 0.75
        private const val NETWORK_SETTLE_MS = 1_500L
        /** Retry schedule while a tab is on saved or short content. */
        private val STALE_RETRY_MS = listOf(20_000L, 40_000L, 60_000L, 120_000L, 180_000L)

        fun barKey(slot: Int) = "bar:$slot"
        fun cardKey(rowId: String, titleId: String) = "card:$rowId/$titleId"
    }
}
