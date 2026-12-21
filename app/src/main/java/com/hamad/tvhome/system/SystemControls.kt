package com.hamad.tvhome.system

import android.accessibilityservice.AccessibilityService
import android.bluetooth.BluetoothAdapter
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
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

/**
 * One quick-settings function. Only kinds whose action really works on this box are shown.
 * [wide] = the volume slider row, [pill] = the big connection pills, [header] = the fixed round
 * buttons beside the clock, [staysOpen] = toggles that change state without closing the panel.
 */
enum class CcKind(
    @StringRes val label: Int,
    @DrawableRes val glyph: Int,
    val wide: Boolean = false,
    val pill: Boolean = false,
    val header: Boolean = false,
    val staysOpen: Boolean = false,
) {
    Edit(R.string.qs_edit, R.drawable.sys_edit, header = true),
    Settings(R.string.sys_cc_settings, R.drawable.sys_gear, header = true),
    Sleep(R.string.sys_cc_sleep, R.drawable.sys_power, header = true),
    Network(R.string.sys_cc_wifi, R.drawable.sys_wifi, pill = true),
    Bluetooth(R.string.sys_cc_bluetooth, R.drawable.sys_bluetooth, pill = true),
    SleepTimer(R.string.qs_sleep_timer, R.drawable.sys_timer, pill = true, staysOpen = true),
    Mute(R.string.qs_mute, R.drawable.sys_mute, staysOpen = true),
    Screenshot(R.string.qs_screenshot, R.drawable.sys_screenshot),
    ScreenSaver(R.string.sys_cc_screensaver, R.drawable.sys_screensaver),
    Search(R.string.sys_cc_search, R.drawable.sys_search),
    Recents(R.string.sys_cc_recents, R.drawable.sys_apps),
    Stream(R.string.sys_cc_stream, R.drawable.sys_play),
    Cursor(R.string.sys_cc_cursor, R.drawable.sys_cursor),
    Buttons(R.string.sys_cc_buttons, R.drawable.sys_gear),
    Display(R.string.qs_display, R.drawable.sys_display),
    Sound(R.string.qs_sound, R.drawable.sys_sound),
    PowerMenu(R.string.qs_power_menu, R.drawable.sys_powermenu),
    Apps(R.string.qs_apps, R.drawable.sys_apps),
    DateTime(R.string.qs_date_time, R.drawable.sys_calendar),
    Storage(R.string.qs_storage, R.drawable.sys_storage),
    Keyboard(R.string.qs_keyboard, R.drawable.sys_keyboard),
    Accessibility(R.string.qs_accessibility, R.drawable.sys_accessibility),
    Developer(R.string.qs_developer, R.drawable.sys_developer),
    Volume(R.string.sys_cc_volume, R.drawable.sys_speaker, wide = true),
    ;

    /** Header buttons are fixed; everything else can be added or removed in Edit. */
    val editable: Boolean get() = !header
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
    private val main = Handler(Looper.getMainLooper())

    /** System settings screens a tile can open directly, when the box ships them. */
    private val settingsActions = mapOf(
        CcKind.Display to Settings.ACTION_DISPLAY_SETTINGS,
        CcKind.Sound to Settings.ACTION_SOUND_SETTINGS,
        CcKind.Apps to Settings.ACTION_APPLICATION_SETTINGS,
        CcKind.DateTime to Settings.ACTION_DATE_SETTINGS,
        CcKind.Storage to Settings.ACTION_INTERNAL_STORAGE_SETTINGS,
        CcKind.Keyboard to Settings.ACTION_INPUT_METHOD_SETTINGS,
        CcKind.Accessibility to Settings.ACTION_ACCESSIBILITY_SETTINGS,
        CcKind.Developer to Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS,
    ).mapValues { Intent(it.value).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK) }

    /** Sleep timer: when the box goes to sleep, as uptime millis; null when off. */
    private var sleepAt: Long? = null
    private val sleepRunnable = Runnable {
        sleepAt = null
        sleep()
    }

    fun availableKinds(): List<CcKind> = CcKind.entries.filter(::isAvailable)

    private fun isAvailable(kind: CcKind): Boolean = when (kind) {
        CcKind.Sleep -> Build.VERSION.SDK_INT >= Build.VERSION_CODES.P || resolves(screenSaverIntent)
        CcKind.ScreenSaver -> resolves(screenSaverIntent)
        CcKind.Network -> resolves(wifiIntent)
        CcKind.Bluetooth -> bluetoothIntent != null
        CcKind.Search, CcKind.Settings, CcKind.Buttons, CcKind.Recents, CcKind.Cursor -> true
        CcKind.Stream -> streamIntent() != null
        CcKind.Volume, CcKind.Mute -> !audio.isVolumeFixed && audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC) > 0
        CcKind.Edit, CcKind.PowerMenu, CcKind.SleepTimer -> true
        CcKind.Screenshot -> Build.VERSION.SDK_INT >= Build.VERSION_CODES.P
        else -> settingsActions[kind]?.let(::resolves) ?: false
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
            CcKind.Stream -> streamIntent()?.let(::start)
            CcKind.Screenshot -> if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                service.performGlobalAction(AccessibilityService.GLOBAL_ACTION_TAKE_SCREENSHOT)
            }
            CcKind.PowerMenu -> service.performGlobalAction(AccessibilityService.GLOBAL_ACTION_POWER_DIALOG)
            CcKind.Mute -> toggleMute()
            CcKind.SleepTimer -> cycleSleepTimer()
            CcKind.Recents, CcKind.Cursor, CcKind.Volume, CcKind.Edit -> Unit
            else -> settingsActions[kind]?.let(::start)
        }
    }

    fun isMuted(): Boolean = runCatching { audio.isStreamMute(AudioManager.STREAM_MUSIC) }.getOrDefault(false)

    private fun toggleMute() {
        runCatching { audio.adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_TOGGLE_MUTE, 0) }
            .onFailure { Log.w(TAG, "Mute failed", it) }
    }

    /** Bluetooth radio state, or null when the box can't tell us. */
    @Suppress("DEPRECATION", "MissingPermission")
    fun bluetoothOn(): Boolean? = runCatching { BluetoothAdapter.getDefaultAdapter()?.isEnabled }.getOrNull()

    /** Minutes until the sleep timer fires (rounded up), or null when it is off. */
    fun sleepMinutesLeft(): Int? {
        val at = sleepAt ?: return null
        val left = at - SystemClock.uptimeMillis()
        return if (left <= 0) null else ((left + 59_999) / 60_000).toInt()
    }

    /** Off → 15 → 30 → 60 → 90 → Off, like a TV remote's sleep button. */
    private fun cycleSleepTimer() {
        val next = SleepTimerSteps.next(sleepMinutesLeft())
        main.removeCallbacks(sleepRunnable)
        sleepAt = next?.let { SystemClock.uptimeMillis() + it * 60_000L }
        if (next != null) main.postDelayed(sleepRunnable, next * 60_000L)
    }

    /** The movie app chosen in Settings, else a Castle app. */
    private fun streamIntent(): Intent? {
        val saved = service.getSharedPreferences("streaming", Context.MODE_MULTI_PROCESS).getString("app", null)
        val pkg = saved ?: pm.queryIntentActivities(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER), 0)
            .firstOrNull { it.loadLabel(pm).contains("castle", ignoreCase = true) }?.activityInfo?.packageName
        return pkg?.let { pm.getLeanbackLaunchIntentForPackage(it) ?: pm.getLaunchIntentForPackage(it) }
            ?.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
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
    }
}

/** The sleep-timer steps, kept pure so the cycle is unit-tested. */
object SleepTimerSteps {
    val STEPS = listOf(15, 30, 60, 90)

    /** The next setting after [minutesLeft] remaining (null = off). Past the last step turns it off. */
    fun next(minutesLeft: Int?): Int? {
        if (minutesLeft == null) return STEPS.first()
        return STEPS.firstOrNull { it > minutesLeft }
    }
}
