package com.hamad.tvhome.ui

import com.hamad.tvhome.design.LocalGlassBackdrop
import com.kyant.backdrop.backdrops.layerBackdrop
import com.kyant.backdrop.backdrops.rememberLayerBackdrop

import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateListOf
import android.view.KeyEvent
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.hamad.tvhome.Dir
import com.hamad.tvhome.HomeViewModel
import com.hamad.tvhome.home.RowScroll
import com.hamad.tvhome.home.ShelfImages
import com.hamad.tvhome.home.Tab
import com.hamad.tvhome.home.TabPage
import com.hamad.tvhome.home.Zone
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch

private const val LONG_PRESS_MS = 550L
private const val VIEWPORT_DP = 540f
private const val IDLE_AFTER_MS = 4_000L
private const val IDLE_IN_MS = 700
private const val IDLE_OUT_MS = 140
private const val PREFETCH_SETTLE_MS = 80L
/** Build the other tabs after Home is on screen, one per step, so startup never stalls. */
private const val PREWARM_AFTER_MS = 1_500L
private const val PREWARM_STEP_MS = 400L

/**
 * Home, Apple TV app style: full-bleed hero behind a floating Liquid Glass tab bar, rows below.
 * Layering is deliberately flat — one backdrop draw node, one page, the bar — and every animation
 * is one-shot and read in the draw phase, so at rest the screen renders nothing at all.
 */
@Composable
fun HomeScreen(vm: HomeViewModel) {
    val focusRequester = remember { FocusRequester() }
    val scope = rememberCoroutineScope()
    val keys = remember { KeyRouter(vm, scope) }
    LaunchedEffect(Unit) { focusRequester.requestFocus() }
    val view = androidx.compose.ui.platform.LocalView.current
    LaunchedEffect(vm) {
        val am = view.context.getSystemService(android.view.accessibility.AccessibilityManager::class.java)
        androidx.compose.runtime.snapshotFlow { vm.spokenFocus() }.collect { text ->
            val speaking = am.getEnabledAccessibilityServiceList(
                android.accessibilityservice.AccessibilityServiceInfo.FEEDBACK_SPOKEN,
            ).isNotEmpty()
            if (speaking && text.isNotEmpty()) view.announceForAccessibility(text)
        }
    }

    val (shownTab, contentAlpha) = rememberShownTab(vm)
    // Every tab page stays composed once built; a switch only changes which layer is drawn, so it
    // never composes a whole page (hero + rows + images) inside one frame.
    val composed = remember { mutableStateListOf(vm.tab) }
    if (shownTab !in composed) composed += shownTab
    LaunchedEffect(Unit) {
        delay(PREWARM_AFTER_MS)
        vm.prefetchTabs()
        for (t in Tab.entries) {
            if (t !in composed) {
                composed += t
                delay(PREWARM_STEP_MS)
            }
        }
    }
    val scrolls = remember { Tab.entries.associateWith { Animatable(0f) } }
    val page = vm.pages.getValue(shownTab)
    val scroll = scrolls.getValue(shownTab)
    val barShown = remember(page) { derivedStateOf { page.row == Zone.BAR || scrollTarget(vm, page) == 0f } }
    val idle = rememberIdle(vm)

    Box(
        Modifier
            .fillMaxSize()
            .focusRequester(focusRequester)
            .focusable()
            .onPreviewKeyEvent { keys.handle(it.nativeKeyEvent) },
    ) {
        val glassBackdrop = rememberLayerBackdrop()
        // The artwork layer is recorded once and refracted by every glass surface drawn over it.
        Box(Modifier.fillMaxSize().layerBackdrop(glassBackdrop)) { HeroBackdrop(vm, page, scroll) }
        CompositionLocalProvider(LocalIdle provides { idle.value }, LocalGlassBackdrop provides glassBackdrop) {
            for (tab in Tab.entries) {
                if (tab !in composed) continue
                key(tab) {
                    PageLayer(vm, vm.pages.getValue(tab), scrolls.getValue(tab), { tab == shownTab }, contentAlpha)
                }
            }
            TabBar(vm, barShown)
        }
        EditHint(vm)
        ActionSheetOverlay(vm.sheet)
        HeroAutoplay(vm, page)
    }
}

/** One tab's content. Hidden layers keep their composition but draw nothing (alpha 0 is skipped). */
@Composable
private fun PageLayer(
    vm: HomeViewModel,
    page: TabPage,
    scroll: Animatable<Float, *>,
    visible: () -> Boolean,
    contentAlpha: Animatable<Float, *>,
) {
    val target = remember(page) { derivedStateOf { scrollTarget(vm, page) } }
    LaunchedEffect(page) {
        scroll.snapTo(target.value)
        snapshotFlow { target.value }.collectLatest { scroll.animateTo(it, Motion.scroll()) }
    }
    Box(
        Modifier
            .fillMaxSize()
            .graphicsLayer {
                alpha = if (visible()) contentAlpha.value else 0f
                compositingStrategy = CompositingStrategy.ModulateAlpha
            },
    ) {
        if (page.tab == Tab.Apps) {
            AppsGrid(vm, page, { scroll.value })
        } else {
            PageContent(vm, page, { scroll.value })
        }
    }
}

/**
 * HIG inactivity: a few seconds after the last press, out-of-focus content dims and the focused
 * item expands — one 700 ms animation, then nothing. Any press restores it at once.
 */
@Composable
private fun rememberIdle(vm: HomeViewModel): Animatable<Float, *> {
    val idle = remember { Animatable(0f) }
    LaunchedEffect(Unit) {
        snapshotFlow { vm.inputSeq }.collectLatest {
            if (idle.value > 0f) idle.animateTo(0f, tween(IDLE_OUT_MS))
            delay(IDLE_AFTER_MS)
            if (!vm.editing && vm.sheet == null) idle.animateTo(1f, tween(IDLE_IN_MS))
        }
    }
    return idle
}

/** Tab switches fade the old page out and the new one in — never both at once (one page drawn). */
@Composable
private fun rememberShownTab(vm: HomeViewModel): Pair<Tab, Animatable<Float, *>> {
    var shown by remember { mutableStateOf(vm.tab) }
    val alpha = remember { Animatable(1f) }
    LaunchedEffect(Unit) {
        snapshotFlow { vm.tab }.collectLatest { next ->
            if (next != shown) {
                alpha.animateTo(0f, tween(Motion.TAB_OUT_MS))
                shown = next
            }
            alpha.animateTo(1f, tween(Motion.TAB_IN_MS))
        }
    }
    return shown to alpha
}

private fun scrollTarget(vm: HomeViewModel, page: TabPage): Float {
    if (page.tab == Tab.Apps) return gridScroll(page)
    // The apps row sits right under the hero: focusing it leaves the screen where it is.
    // The page only scrolls once focus goes down into the rows below.
    if (page.hasHero && vm.showsAppsRow(page) && page.row == 0) return 0f
    val heights = pageRowHeights(vm, page)
    val top = if (page.hasHero) heroHeight(vm, page).value else HomeDims.AppsFirstTop.value
    // Apps-first (no hero): the first row already sits under the bar, so it doesn't scroll.
    val rowTop = if (!page.hasHero && page.row == 0) top else HomeDims.RowTop.value
    return RowScroll.pageScroll(page.row, top, heights, rowTop, VIEWPORT_DP)
}

@Composable
private fun HeroBackdrop(vm: HomeViewModel, page: TabPage, scroll: Animatable<Float, *>) {
    val item = if (page.tab == Tab.Apps) null else page.heroItem
    Backdrop(
        item = item,
        owner = page,
        plain = page.tab == Tab.Apps,
        waiting = page.heroLoading,
        scroll = { if (page.tab == Tab.Apps) 0f else scroll.value },
        heroH = heroHeight(vm, page).value - HomeDims.RowTop.value,
        lifted = vm.showsAppsRow(page),
        onShown = { page.shownHero = it },
        epoch = page.heroEpoch,
    )
    // Warm both neighbours (baked art + logo) once the current crossfade is done, so paging
    // either way never waits and the bake never competes with a running fade. The art is also
    // what the title waits for, so a warm neighbour means words and picture change together.
    val context = LocalContext.current
    val lifted = vm.showsAppsRow(page)
    LaunchedEffect(page, page.heroPage, page.hero, lifted) {
        val hero = page.hero
        if (hero.size < 2) return@LaunchedEffect
        val next = hero[(page.heroPage + 1) % hero.size]
        val prev = hero[(page.heroPage - 1 + hero.size) % hero.size]
        ShelfImages.prefetchLogo(context, next)
        delay(Motion.HERO_FADE_MS.toLong() + PREFETCH_SETTLE_MS)
        for (n in listOf(next, prev).distinct()) {
            val url = n.title.heroUrl ?: continue
            runCatching { HeroArt.get(context, url, lifted) }
                .onFailure { if (it is kotlinx.coroutines.CancellationException) throw it }
        }
        if (prev !== next) ShelfImages.prefetchLogo(context, prev)
    }
}

/** While the hero or bar has focus the carousel pages itself every ~8 s, without end. */
@Composable
private fun HeroAutoplay(vm: HomeViewModel, page: TabPage) {
    val running by remember(page) {
        derivedStateOf {
            vm.autoplay && vm.resumed && vm.sheet == null && vm.tab == page.tab && page.row < 0
                && page.hero.size > 1 && page.autoAdvances < page.hero.size
        }
    }
    LaunchedEffect(page, page.heroPage, page.heroEpoch, running) {
        if (!running) return@LaunchedEffect
        delay(Motion.HERO_AUTOPLAY_MS)
        vm.autoAdvance()
    }
}

@Composable
private fun EditHint(vm: HomeViewModel) {
    val visible = vm.editing && vm.sheet == null
    val alpha by animateFloatAsState(if (visible) 1f else 0f, tween(240), label = "hint")
    if (!visible && alpha == 0f) return
    Box(Modifier.fillMaxSize().padding(bottom = 22.dp), contentAlignment = Alignment.BottomCenter) {
        BasicText(
            "Use the arrows to move  ·  Press OK when done  ·  Hold OK for more options",
            style = Type.Hint,
            modifier = Modifier.graphicsLayer { this.alpha = alpha },
        )
    }
}

/**
 * Remote input. Select is resolved on key-up so that holding it can mean something else (tvOS's
 * jiggle mode) without a stray launch; arrows act on every down, auto-repeat included.
 */
private class KeyRouter(private val vm: HomeViewModel, private val scope: CoroutineScope) {
    private var longJob: Job? = null
    private var longFired = false
    private var selectDown = false

    fun handle(ev: KeyEvent): Boolean {
        val down = ev.action == KeyEvent.ACTION_DOWN
        return when (ev.keyCode) {
            KeyEvent.KEYCODE_DPAD_UP -> arrow(down, Dir.Up)
            KeyEvent.KEYCODE_DPAD_DOWN -> arrow(down, Dir.Down)
            KeyEvent.KEYCODE_DPAD_LEFT -> arrow(down, Dir.Left)
            KeyEvent.KEYCODE_DPAD_RIGHT -> arrow(down, Dir.Right)
            KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER,
            KeyEvent.KEYCODE_NUMPAD_ENTER, KeyEvent.KEYCODE_BUTTON_A -> select(ev, down)
            KeyEvent.KEYCODE_MENU, KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE,
            KeyEvent.KEYCODE_INFO, KeyEvent.KEYCODE_BUTTON_Y -> {
                if (down && ev.repeatCount == 0) vm.onMenu()
                true
            }
            else -> false
        }
    }

    private fun arrow(down: Boolean, dir: Dir): Boolean {
        if (down) vm.onDirection(dir)
        return true
    }

    private fun select(ev: KeyEvent, down: Boolean): Boolean {
        if (down) {
            if (ev.repeatCount == 0) {
                selectDown = true
                longFired = false
                longJob?.cancel()
                longJob = scope.launch {
                    delay(LONG_PRESS_MS)
                    longFired = true
                    vm.onLongSelect()
                }
            } else if (ev.isLongPress && !longFired) {
                longJob?.cancel()
                longFired = true
                vm.onLongSelect()
            }
        } else if (selectDown) {
            selectDown = false
            longJob?.cancel()
            if (!longFired) vm.onSelect()
        }
        return true
    }
}
