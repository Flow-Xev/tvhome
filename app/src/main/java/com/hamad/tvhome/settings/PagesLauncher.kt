package com.hamad.tvhome.settings

import com.hamad.tvhome.Streamer

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import com.hamad.tvhome.R
import com.hamad.tvhome.ambient.AmbientWidget
import com.hamad.tvhome.prefs.LauncherSettings
import com.hamad.tvhome.weather.WeatherCities
import java.util.Locale

private val TIMEOUT_MINUTES = listOf(2, 5, 10, 15, 30)
private const val MINUTE_MS = 60_000

/** Common Top Shelf regions; the current one is added if it isn't listed. */
private val REGIONS = listOf(
    "IQ", "US", "GB", "AE", "SA", "KW", "QA", "JO", "EG", "TR",
    "DE", "FR", "ES", "IT", "NL", "SE", "IN", "CA", "AU", "JP", "KR", "BR", "MX",
)

internal fun appsPage(c: SettingsController, p: LauncherSettings): PageSpec {
    val apps = c.apps
    val entries: List<Entry> = when {
        apps == null -> listOf(Note("loading", c.s(R.string.settings_apps_loading)))
        else -> apps.map { app ->
            Item(
                "app:${app.packageName}",
                app.label,
                value = c.s(R.string.settings_hidden).takeIf { app.packageName in p.hiddenApps },
                chevron = true,
                icon = app.tile,
                onClick = { c.push(Dest.App(app.packageName)) },
            )
        }
    }
    return PageSpec(c.s(R.string.settings_apps), Art.AppGrid, entries)
}

internal fun appPage(c: SettingsController, p: LauncherSettings, pkg: String): PageSpec {
    val app = c.apps?.firstOrNull { it.packageName == pkg }
    val hidden = pkg in p.hiddenApps
    val pkgUri = Uri.fromParts("package", pkg, null)
    return PageSpec(
        app?.label ?: pkg,
        app?.let { Art.Tile(it.tile) } ?: Art.AppGrid,
        listOfNotNull(
            app?.let { Item("open", c.s(R.string.settings_app_open), onClick = { c.open(Intent(it.launchIntent)) }) },
            Item(
                "stream",
                "Play movies in this app",
                c.onOff(Streamer.savedPackage(c.context) == pkg),
                footer = "Movies on Home open here and the title is searched for you.",
                onClick = {
                    Streamer.setPackage(c.context, if (Streamer.savedPackage(c.context) == pkg) null else pkg)
                    c.refresh()
                },
            ),
            com.hamad.tvhome.lock.AppLockStore(c.context).isLocked(pkg).let { locked ->
                Item(
                    "lock",
                    "Lock App",
                    c.onOff(locked),
                    footer = "Ask for the App Lock passcode every time this app opens.",
                    onClick = {
                        c.open(
                            if (locked) com.hamad.tvhome.lock.AppLockActivity.remove(c.context, pkg)
                            else com.hamad.tvhome.lock.AppLockActivity.lock(c.context, pkg),
                        )
                    },
                )
            },
            Item(
                "hide",
                c.s(R.string.settings_app_hide),
                c.onOff(hidden),
                footer = c.s(R.string.settings_app_hide_footer),
                onClick = {
                    c.prefs.update { s -> s.copy(hiddenApps = if (hidden) s.hiddenApps - pkg else s.hiddenApps + pkg) }
                },
            ),
            c.linkRow(
                "info",
                c.s(R.string.settings_app_info),
                Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, pkgUri),
                footer = c.s(R.string.settings_app_info_footer),
            ),
            app?.takeIf { it.isRemovable }?.let {
                Item(
                    "uninstall",
                    c.s(R.string.settings_app_uninstall),
                    onClick = { c.open(Intent(Intent.ACTION_DELETE, pkgUri)) },
                )
            },
            Header("h.ver", c.s(R.string.settings_about)),
            c.info.versionName(pkg)?.let { Item("version", c.s(R.string.settings_app_version), it) },
            Item("pkg", c.s(R.string.settings_app_package), pkg),
        ),
    )
}

internal fun videoAudioPage(c: SettingsController, p: LauncherSettings): PageSpec {
    val mode = c.info.displayMode()
    val sound = Intent(Settings.ACTION_SOUND_SETTINGS)
    // Android TV 12+ merges display into "Display & Sound"; use it when there is no display screen.
    val display = c.firstResolvable(Intent(Settings.ACTION_DISPLAY_SETTINGS))
        ?: sound.takeIf { c.resolverClass(it)?.contains("displaysound", ignoreCase = true) == true }
    return PageSpec(
        c.s(R.string.settings_video_audio),
        Art.Display,
        listOfNotNull(
            Header("h.video", c.s(R.string.settings_header_video)),
            mode?.let {
                Item(
                    "format",
                    c.s(R.string.settings_format),
                    Fmt.format(it),
                    chevron = display != null,
                    onClick = display?.let { intent -> { c.open(intent) } },
                )
            },
            Header("h.audio", c.s(R.string.settings_header_audio)),
            c.linkRow("audio", c.s(R.string.settings_audio_output), sound),
            Item(
                "clicks",
                c.s(R.string.settings_nav_clicks),
                c.onOff(p.clickSounds),
                footer = c.s(R.string.settings_nav_clicks_footer),
                onClick = { c.prefs.update { it.copy(clickSounds = !it.clickSounds) } },
            ),
        ).dropOrphanHeaders(),
    )
}

/** Every known way into the system screen-saver screen, tried in order (TV builds differ a lot). */
private fun dreamSettingsCandidates(): Array<Intent> = arrayOf(
    Intent(Settings.ACTION_DREAM_SETTINGS),
    Intent("com.google.android.tv.settings.ambient"),
    Intent().setClassName("com.android.tv.settings", "com.android.tv.settings.device.display.daydream.DaydreamActivity"),
    Intent().setClassName("com.android.tv.settings", "com.android.tv.settings.device.display.DisplayActivity"),
    Intent().setClassName("com.google.android.tv.settings", "com.google.android.tv.settings.device.display.daydream.DaydreamActivity"),
    Intent(Settings.ACTION_DISPLAY_SETTINGS),
    Intent(Settings.ACTION_SETTINGS),
)

/** Shown when Android won't let the launcher change the screen saver itself. */
private fun needsSystemAlert(c: SettingsController, what: String, choice: String, intents: Array<Intent>) = AlertSpec(
    title = "Set $what in Android Settings",
    message = "Android only lets its own Settings change the $what on this TV. Pick \"$choice\" there.\n\n" +
        "To change it right here next time, run once from a computer:\n" +
        "adb shell pm grant ${c.context.packageName} android.permission.WRITE_SECURE_SETTINGS",
    buttons = listOf(
        AlertButton("Open Settings") { c.openFirst(*intents) },
        AlertButton(c.s(R.string.settings_cancel)),
    ),
)

internal fun screenSaverPage(c: SettingsController, p: LauncherSettings): PageSpec {
    val i = c.info
    val current = i.currentDream()?.takeIf { i.screensaverEnabled() }
    val typeLabel = when {
        current == null -> c.s(R.string.settings_none)
        current == i.aerialComponent -> c.s(R.string.settings_aerial)
        // A configured dream that is no longer installed never starts: report it as none.
        else -> i.dreamLabel(current) ?: c.s(R.string.settings_none)
    }
    // Both rows always open their own list; a choice Android won't let us save falls back to
    // the system screen (see the pages). They used to do nothing when no system screen resolved.
    val typeAction: () -> Unit = { c.push(Dest.ScreenSaverType) }
    val startAction: () -> Unit = { c.push(Dest.StartAfter) }
    val preview = Intent(Intent.ACTION_MAIN).setComponent(SOMNAMBULATOR).takeIf { current != null && c.resolves(it) }
    return PageSpec(
        c.s(R.string.settings_screen_saver),
        Art.Landscape,
        listOfNotNull(
            Item("type", c.s(R.string.settings_type), typeLabel, chevron = true, footer = c.s(R.string.settings_type_footer), onClick = typeAction),
            i.screenOffTimeoutMs()?.let {
                Item(
                    "start",
                    c.s(R.string.settings_start_after),
                    timeoutLabel(c, it),
                    chevron = true,
                    footer = c.s(R.string.settings_start_after_footer),
                    onClick = startAction,
                )
            },
            preview?.let { Item("preview", c.s(R.string.settings_preview), onClick = { c.open(Intent(it)) }) },
            Header("h.aerial", c.s(R.string.settings_header_aerial)),
            Item(
                "location",
                c.s(R.string.settings_show_location),
                c.onOff(p.aerialShowLocation),
                onClick = { c.prefs.update { it.copy(aerialShowLocation = !it.aerialShowLocation) } },
            ),
            Item(
                "clock",
                c.s(R.string.settings_show_clock),
                c.onOff(p.aerialShowClock),
                onClick = { c.prefs.update { it.copy(aerialShowClock = !it.aerialShowClock) } },
            ),
            Item(
                "prayer",
                "Prayer Times",
                c.onOff(p.aerialShowPrayerTimes),
                footer = "Shia (Jafari) method for ${WeatherCities.byId(p.weatherCity).name} (the screen saver city) — shown on the screen saver.",
                onClick = { c.prefs.update { it.copy(aerialShowPrayerTimes = !it.aerialShowPrayerTimes) } },
            ),
            Item(
                "4k",
                c.s(R.string.settings_aerial_4k),
                c.onOff(p.aerialQuality4k),
                footer = c.s(R.string.settings_4k_footer),
                onClick = { c.prefs.update { it.copy(aerialQuality4k = !it.aerialQuality4k) } },
            ),
            Header("h.weather", "Weather Screen Saver"),
            Item(
                "wcity",
                "City",
                WeatherCities.byId(p.weatherCity).name,
                chevron = true,
                footer = "Used by the Home weather pill, the Weather screen and the Weather screen saver.",
                onClick = { c.push(Dest.WeatherCity) },
            ),
            Item(
                "wwidgets",
                "Widgets",
                "${AmbientWidget.entries.count { it.id !in p.ambientHidden }} of ${AmbientWidget.entries.size}",
                chevron = true,
                footer = "Choose which of the ten floating widgets appear. Pick Weather as the screen saver type to see them.",
                onClick = { c.push(Dest.ScreenSaverWidgets) },
            ),
        ),
    )
}

/** The ten floating widgets, each switched on or off. */
internal fun screenSaverWidgetsPage(c: SettingsController, p: LauncherSettings): PageSpec = PageSpec(
    "Widgets",
    Art.Landscape,
    AmbientWidget.entries.map { w ->
        val on = w.id !in p.ambientHidden
        Item(
            "w:${w.id}",
            w.title,
            c.onOff(on),
            footer = w.blurb,
            onClick = {
                c.prefs.update {
                    it.copy(ambientHidden = if (on) it.ambientHidden + w.id else it.ambientHidden - w.id)
                }
            },
        )
    },
)

internal fun weatherCityPage(c: SettingsController, p: LauncherSettings): PageSpec = PageSpec(
    "City",
    Art.Landscape,
    WeatherCities.all.map { city ->
        Item(
            "c:${city.id}",
            city.name,
            checked = city.id == p.weatherCity,
            onClick = {
                c.prefs.update { it.copy(weatherCity = city.id) }
                c.pop()
            },
        )
    },
)

internal fun screenSaverTypePage(c: SettingsController): PageSpec {
    val i = c.info
    val current = i.currentDream()?.takeIf { i.screensaverEnabled() }
    val dreams = i.dreams()
    val ours = c.context.packageName
    // This launcher's own screen savers first, then the rest alphabetically.
    val sorted = dreams.sortedBy { if (it.component.packageName == ours) 0 else 1 }
    return PageSpec(
        c.s(R.string.settings_type),
        Art.Landscape,
        sorted.map { d ->
            val label = if (d.component == i.aerialComponent) c.s(R.string.settings_aerial) else d.label
            Item(
                "dream:${d.component.flattenToShortString()}",
                label,
                checked = d.component == current,
                onClick = {
                    if (i.canWriteSecure() && i.setDream(d.component)) {
                        c.refresh()
                        c.pop()
                    } else {
                        c.alert = needsSystemAlert(c, "screen saver", label, dreamSettingsCandidates())
                    }
                },
            )
        } + Item(
            "system",
            "Android Screen Saver Settings",
            chevron = true,
            footer = if (i.canWriteSecure()) null else "This TV may need its own Settings to switch screen savers.",
            onClick = { c.openFirst(*dreamSettingsCandidates()) },
        ),
    )
}

internal fun startAfterPage(c: SettingsController): PageSpec {
    val current = c.info.screenOffTimeoutMs()
    val options = listOf(SystemInfo.NEVER_TIMEOUT) + TIMEOUT_MINUTES.map { it * MINUTE_MS }
    return PageSpec(
        c.s(R.string.settings_start_after),
        Art.Landscape,
        options.map { ms ->
            Item(
                "t:$ms",
                timeoutLabel(c, ms),
                checked = ms == current,
                onClick = {
                    if (c.info.canWriteSystem() && c.info.setScreenOffTimeout(ms)) {
                        c.refresh()
                        c.pop()
                    } else {
                        // Ask once for "Modify system settings"; fall back to the system screen.
                        c.openFirst(manageWriteSettings(c.context), *dreamSettingsCandidates())
                    }
                },
            )
        },
    )
}

internal fun homeScreenPage(c: SettingsController, p: LauncherSettings): PageSpec = PageSpec(
    c.s(R.string.settings_home_screen),
    Art.HomeGrid,
    listOfNotNull(
        Header("h.shelf", c.s(R.string.settings_header_top_shelf)),
        Item(
            "autoplay",
            c.s(R.string.settings_top_shelf_autoplay),
            c.onOff(p.topShelfAutoplay),
            footer = c.s(R.string.settings_autoplay_footer),
            onClick = { c.prefs.update { it.copy(topShelfAutoplay = !it.topShelfAutoplay) } },
        ),
        Item(
            "region",
            c.s(R.string.settings_top_shelf_region),
            countryName(p.contentRegion),
            chevron = true,
            footer = c.s(R.string.settings_region_footer),
            onClick = { c.push(Dest.Region) },
        ),
        Header("h.play", "Playing movies"),
        Item(
            "streamapp",
            "Play movies in",
            Streamer.pick(c.context, c.apps.orEmpty())?.label ?: c.s(R.string.settings_none),
            chevron = true,
            footer = "Every movie you pick on Home opens in this app. Castle is chosen automatically if installed.",
            onClick = { c.push(Dest.StreamApp) },
        ),
        Item(
            "autosearch",
            "Search for me",
            c.onOff(Streamer.autoSearch(c.context)),
            footer = "Presses Search in that app and types the title. Needs the Quick Menu accessibility service.",
            onClick = { Streamer.setAutoSearch(c.context, !Streamer.autoSearch(c.context)); c.refresh() },
        ),
        Header("h.layout", c.s(R.string.settings_header_layout)),
        Item(
            "reset",
            c.s(R.string.settings_reset_layout),
            footer = c.s(R.string.settings_reset_footer),
            onClick = { c.alert = resetAlert(c) },
        ),
        homeAppRow(c),
    ),
)

private fun homeAppRow(c: SettingsController): Item {
    val chooser = Intent(Settings.ACTION_HOME_SETTINGS).takeIf(c::resolves)
    return Item(
        "defaulthome",
        c.s(R.string.settings_default_home),
        c.info.defaultHomeLabel() ?: c.s(R.string.settings_none),
        chevron = chooser != null,
        footer = c.s(R.string.settings_default_home_footer),
        onClick = chooser?.let { { c.open(it) } },
    )
}

private fun resetAlert(c: SettingsController) = AlertSpec(
    title = c.s(R.string.settings_reset_title),
    message = c.s(R.string.settings_reset_message),
    buttons = listOf(
        AlertButton(c.s(R.string.settings_reset_confirm), destructive = true) {
            // OrderStore's file: dropping it makes Home fall back to its default arrangement.
            c.context.getSharedPreferences(HOME_ORDER_PREFS, Context.MODE_PRIVATE).edit().clear().apply()
        },
        AlertButton(c.s(R.string.settings_cancel)),
    ),
    focusIndex = 1,
)

/** Pick the one app every movie opens in. */
internal fun streamAppPage(c: SettingsController): PageSpec {
    val current = Streamer.pick(c.context, c.apps.orEmpty())?.packageName
    val apps = c.apps.orEmpty().sortedWith(
        compareByDescending<com.hamad.tvhome.AppEntry> { it.packageName == current }
            .thenByDescending { it.label.contains("castle", ignoreCase = true) }
            .thenBy { it.label.lowercase() },
    )
    return PageSpec(
        "Play movies in",
        Art.AppGrid,
        if (apps.isEmpty()) listOf(Note("none", c.s(R.string.settings_apps_loading)))
        else apps.map { app ->
            Item(
                "stream:${app.packageName}",
                app.label,
                checked = app.packageName == current,
                icon = app.tile,
                onClick = {
                    Streamer.setPackage(c.context, app.packageName)
                    c.refresh()
                    c.pop()
                },
            )
        },
    )
}

internal fun regionPage(c: SettingsController, p: LauncherSettings): PageSpec {
    val codes = (REGIONS + p.contentRegion).distinct().sortedBy { countryName(it) }
    return PageSpec(
        c.s(R.string.settings_top_shelf_region),
        Art.HomeGrid,
        codes.map { code ->
            Item(
                "r:$code",
                countryName(code),
                checked = code == p.contentRegion,
                onClick = {
                    c.prefs.update { it.copy(contentRegion = code) }
                    c.pop()
                },
            )
        },
    )
}

private fun countryName(code: String): String =
    Locale("", code).getDisplayCountry(Locale.US).ifBlank { code }

private fun timeoutLabel(c: SettingsController, ms: Int): String = when {
    ms >= SystemInfo.NEVER_TIMEOUT || ms < 0 -> c.s(R.string.settings_never)
    ms == MINUTE_MS -> c.s(R.string.settings_minute)
    ms % MINUTE_MS == 0 -> c.s(R.string.settings_minutes, ms / MINUTE_MS)
    else -> c.s(R.string.settings_seconds, ms / 1000)
}

private fun manageWriteSettings(context: Context) =
    Intent(Settings.ACTION_MANAGE_WRITE_SETTINGS, Uri.parse("package:${context.packageName}"))

private const val HOME_ORDER_PREFS = "home"
