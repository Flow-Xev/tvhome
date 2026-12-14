package com.hamad.tvhome.system

import android.accessibilityservice.AccessibilityService
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.media.AudioManager
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.wifi.WifiManager
import android.os.Build
import android.provider.Settings
import android.util.Log
import androidx.annotation.DrawableRes
import androidx.annotation.StringRes
import com.hamad.tvhome.R
import com.hamad.tvhome.search.SearchActivity
import com.hamad.tvhome.settings.SettingsActivity

/** One Control Center function. Only kinds whose action really works on this box are shown. */
enum class CcKind(@StringRes val label: Int, @DrawableRes val glyph: Int, val wide: Boolean = false) {
    Media(R.string.sys_cc_media, R.drawable.sys_play, wide = true),
    Volume(R.string.sys_cc_volume, R.drawable.sys_speaker, wide = true),
    Network(R.string.sys_cc_wifi, R.drawable.sys_wifi),
    Bluetooth(R.string.sys_cc_bluetooth, R.drawable.sys_bluetooth),
    Mute(R.string.sys_cc_mute, R.drawable.sys_mute),
    Sleep(R.string.sys_cc_sleep, R.drawable.sys_power),
    SleepTimer(R.string.sys_cc_timer, R.drawable.sys_timer),
    ScreenSaver(R.string.sys_cc_screensaver, R.drawable.sys_screensaver),
    FreeRam(R.string.sys_cc_ram, R.drawable.sys_memory),
    Cursor(R.string.sys_cc_cursor, R.drawable.sys_cursor),
    Switcher(R.string.sys_cc_switcher, R.drawable.sys_switcher),
    Home(R.string.sys_cc_home, R.drawable.sys_home),
    Search(R.string.sys_cc_search, R.drawable.sys_search),
    Display(R.string.sys_cc_display, R.drawable.sys_display),
    Settings(R.string.sys_cc_settings, R.drawable.sys_gear),
    Buttons(R.string.sys_cc_buttons, R.drawable.sys_remote),
    Recents(R.string.sys_cc_recents, R.drawable.sys_switcher, wide = true),
}

sealed interface NetworkStatus {
    /** [ssid] is null when the platform redacts it (no location permission). */
    data class Wifi(val ssid: String?) : NetworkStatus
    data object Ethernet : NetworkStatus
    data object Disconnected : NetworkStatus
}

data class VolumeLevel(val index: Int, val max: Int) {
    val fraction: Float get() = if (max <= 0) 0f else index.toFloat() / max
}

/** The real system functions behind the Control Center tiles. */
class SystemControls(private val service: AccessibilityService) {
    private val pm: PackageManager = service.packageManager
    private val audio = service.getSystemService(Context.AUDIO_SERVICE) as AudioManager
    private val connectivity = service.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
    private val wifi = service.applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager

    private val screenSaverIntent = Intent().setComponent(SOMNAMBULATOR).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    private val bluetoothIntent: Intent? = listOf(Settings.ACTION_BLUETOOTH_SETTINGS, ACTION_TV_CONNECT_INPUT)
        .map { Intent(it).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK) }
        .firstOrNull(::resolves)
    private val wifiIntent = Intent(Settings.ACTION_WIFI_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    private val displayIntent: Intent? = listOf(Settings.ACTION_DISPLAY_SETTINGS, Settings.ACTION_SOUND_SETTINGS)
        .map { Intent(it).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK) }
        .firstOrNull(::resolves)

    /** Called with the uptime the box should sleep at (0 = timer off). The service owns the alarm. */
    var onSleepTimer: ((Long) -> Unit)? = null

    fun availableKinds(): List<CcKind> = CcKind.entries.filter(::isAvailable)

    private fun isAvailable(kind: CcKind): Boolean = when (kind) {
        CcKind.Sleep -> Build.VERSION.SDK_INT >= Build.VERSION_CODES.P || resolves(screenSaverIntent)
        CcKind.ScreenSaver -> resolves(screenSaverIntent)
        CcKind.Network -> resolves(wifiIntent)
        CcKind.Bluetooth -> bluetoothIntent != null
        CcKind.Search, CcKind.Settings, CcKind.Buttons, CcKind.Media, CcKind.SleepTimer,
        CcKind.FreeRam, CcKind.Cursor, CcKind.Switcher, CcKind.Home -> true
        CcKind.Display -> displayIntent != null
        CcKind.Recents -> false // shown only when the service passes recent apps
        CcKind.Volume, CcKind.Mute -> !audio.isVolumeFixed && audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC) > 0
    }

    /** Runs the tile's action. Volume is adjusted with [stepVolume] instead. */
    fun perform(kind: CcKind) {
        when (kind) {
            CcKind.Sleep -> sleep()
            CcKind.ScreenSaver -> start(screenSaverIntent)
            CcKind.Network -> start(wifiIntent)
            CcKind.Bluetooth -> bluetoothIntent?.let(::start)
            CcKind.Search -> start(Intent(service, SearchActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            CcKind.Settings -> start(Intent(service, SettingsActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            CcKind.Buttons -> start(Intent(service, ButtonsActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            CcKind.Display -> displayIntent?.let(::start)
            CcKind.Mute -> toggleMute()
            CcKind.SleepTimer -> cycleSleepTimer()
            // Handled by the overlay or the service.
            CcKind.Volume, CcKind.Media, CcKind.FreeRam, CcKind.Cursor, CcKind.Switcher, CcKind.Home, CcKind.Recents -> Unit
        }
    }

    fun sleepNow() {
        sleepAt = 0L
        sleep()
    }

    // ---- Mute & media --------------------------------------------------------------------------

    fun isMuted(): Boolean = runCatching { audio.isStreamMute(AudioManager.STREAM_MUSIC) }.getOrDefault(false)

    /** Returns the new state: true = muted. */
    fun toggleMute(): Boolean {
        runCatching { audio.adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_TOGGLE_MUTE, 0) }
            .onFailure { Log.w(TAG, "toggle mute failed", it) }
        return isMuted()
    }

    fun media(keyCode: Int) {
        runCatching {
            val now = android.os.SystemClock.uptimeMillis()
            audio.dispatchMediaKeyEvent(android.view.KeyEvent(now, now, android.view.KeyEvent.ACTION_DOWN, keyCode, 0))
            audio.dispatchMediaKeyEvent(android.view.KeyEvent(now, now, android.view.KeyEvent.ACTION_UP, keyCode, 0))
        }.onFailure { Log.w(TAG, "media key failed", it) }
    }

    fun isMusicActive(): Boolean = runCatching { audio.isMusicActive }.getOrDefault(false)

    // ---- Sleep timer ---------------------------------------------------------------------------

    /** Minutes left, or 0 when off. */
    fun sleepMinutesLeft(): Int {
        val at = sleepAt
        if (at == 0L) return 0
        val left = at - android.os.SystemClock.uptimeMillis()
        return if (left <= 0) 0 else ((left + 59_999) / 60_000).toInt()
    }

    /** Off → 15 → 30 → 60 → 90 → 120 → Off. Returns the new length in minutes (0 = off). */
    fun cycleSleepTimer(): Int {
        val current = sleepLength
        val next = TIMER_STEPS.firstOrNull { it > current } ?: 0
        sleepLength = next
        sleepAt = if (next == 0) 0L else android.os.SystemClock.uptimeMillis() + next * 60_000L
        onSleepTimer?.invoke(sleepAt)
        return next
    }

    // ---- Memory --------------------------------------------------------------------------------

    data class Memory(val availBytes: Long, val totalBytes: Long)

    fun memory(): Memory {
        val am = service.getSystemService(Context.ACTIVITY_SERVICE) as android.app.ActivityManager
        val info = android.app.ActivityManager.MemoryInfo()
        am.getMemoryInfo(info)
        return Memory(info.availMem, info.totalMem)
    }

    /**
     * Stops background apps (never the launcher, the foreground app or system packages) and
     * returns the bytes the system reports as freed. Blocking: call off the main thread.
     */
    fun freeRam(keep: Set<String>): Long {
        val before = memory().availBytes
        val am = service.getSystemService(Context.ACTIVITY_SERVICE) as android.app.ActivityManager
        val launchable = pm.queryIntentActivities(
            Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LEANBACK_LAUNCHER), 0,
        ) + pm.queryIntentActivities(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER), 0)
        launchable.map { it.activityInfo.packageName }.distinct()
            .filter { it != service.packageName && it !in keep }
            .forEach { pkg -> runCatching { am.killBackgroundProcesses(pkg) } }
        Thread.sleep(700)
        return (memory().availBytes - before).coerceAtLeast(0L)
    }

    /** API 28+ GLOBAL_ACTION_LOCK_SCREEN puts the box to sleep; older builds start the dream. */
    private fun sleep() {
        val slept = Build.VERSION.SDK_INT >= Build.VERSION_CODES.P &&
            service.performGlobalAction(AccessibilityService.GLOBAL_ACTION_LOCK_SCREEN)
        if (!slept) start(screenSaverIntent)
    }

    fun networkStatus(): NetworkStatus {
        val caps = connectivity.activeNetwork?.let(connectivity::getNetworkCapabilities)
            ?: return NetworkStatus.Disconnected
        return when {
            caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) -> NetworkStatus.Ethernet
            caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) -> NetworkStatus.Wifi(currentSsid())
            else -> NetworkStatus.Disconnected
        }
    }

    @Suppress("DEPRECATION")
    private fun currentSsid(): String? {
        val raw = runCatching { wifi?.connectionInfo?.ssid }.getOrNull() ?: return null
        val ssid = raw.removeSurrounding("\"")
        return ssid.takeUnless { it.isBlank() || it == UNKNOWN_SSID }
    }

    fun volume(): VolumeLevel = VolumeLevel(
        index = audio.getStreamVolume(AudioManager.STREAM_MUSIC),
        max = audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC),
    )

    fun stepVolume(direction: Int): VolumeLevel {
        val current = volume()
        val next = (current.index + direction).coerceIn(0, current.max)
        if (next != current.index) {
            runCatching { audio.setStreamVolume(AudioManager.STREAM_MUSIC, next, 0) }
                .onFailure { Log.w(TAG, "setStreamVolume failed", it) }
        }
        return volume()
    }

    private fun resolves(intent: Intent): Boolean = intent.resolveActivity(pm) != null

    private fun start(intent: Intent) {
        runCatching { service.startActivity(intent) }.onFailure { Log.w(TAG, "Cannot start $intent", it) }
    }

    private companion object {
        const val TAG = "SystemUi"
        const val UNKNOWN_SSID = "<unknown ssid>"
        /** Android TV Settings' "Remotes & Accessories" pairing screen. */
        const val ACTION_TV_CONNECT_INPUT = "com.google.android.intent.action.CONNECT_INPUT"
        val SOMNAMBULATOR = ComponentName("com.android.systemui", "com.android.systemui.Somnambulator")
        val TIMER_STEPS = listOf(15, 30, 60, 90, 120)
        /** Shared so the timer survives the Control Center closing and reopening. */
        @Volatile var sleepAt = 0L
        @Volatile var sleepLength = 0
    }
}
