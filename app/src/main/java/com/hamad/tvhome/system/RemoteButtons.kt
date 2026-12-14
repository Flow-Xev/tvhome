package com.hamad.tvhome.system

import android.content.Context
import android.view.KeyEvent

enum class RemoteAction(val label: String) {
    None("Nothing"), Mouse("Mouse cursor"), QuickMenu("Control Center"), Switcher("App switcher"),
    Home("Home"), Back("Back"), Search("Search"), Settings("Settings"),
    OpenApp("Open an app"), PlayPause("Play / Pause"), Mute("Mute"), Sleep("Sleep"), ScreenSaver("Screen saver")
}

/** Button assignments. Read and written only in the :system process. */
class RemoteButtons(context: Context) {
    private val prefs = context.getSharedPreferences("remote", Context.MODE_PRIVATE)

    fun keys(): List<Int> = prefs.all.keys.filter { it.startsWith("press_") }
        .mapNotNull { it.removePrefix("press_").toIntOrNull() }.sorted()
    /** The app an [RemoteAction.OpenApp] assignment opens. */
    fun app(code: Int, hold: Boolean): String? = prefs.getString("app_" + name(code, hold), null)
    fun setApp(code: Int, hold: Boolean, pkg: String) = prefs.edit()
        .putString(name(code, hold), RemoteAction.OpenApp.name)
        .putString("app_" + name(code, hold), pkg)
        .apply()
    fun get(code: Int, hold: Boolean): RemoteAction =
        RemoteAction.entries.firstOrNull { it.name == prefs.getString(name(code, hold), null) } ?: RemoteAction.None
    fun set(code: Int, hold: Boolean, action: RemoteAction) = prefs.edit().putString(name(code, hold), action.name).apply()
    fun remove(code: Int) = prefs.edit().remove(name(code, false)).remove(name(code, true))
        .remove("app_" + name(code, false)).remove("app_" + name(code, true)).apply()
    var largeCursor: Boolean
        get() = prefs.getBoolean("large", true)
        set(v) = prefs.edit().putBoolean("large", v).apply()

    private fun name(code: Int, hold: Boolean) = (if (hold) "hold_" else "press_") + code

    companion object {
        /** Set while the settings screen waits for a button. */
        var capture: ((Int) -> Unit)? = null
        /** Never assignable, so the remote can't be locked out. */
        val RESERVED = setOf(
            KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_DPAD_DOWN, KeyEvent.KEYCODE_DPAD_LEFT,
            KeyEvent.KEYCODE_DPAD_RIGHT, KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER,
            KeyEvent.KEYCODE_BACK, KeyEvent.KEYCODE_HOME, KeyEvent.KEYCODE_POWER,
            KeyEvent.KEYCODE_VOLUME_UP, KeyEvent.KEYCODE_VOLUME_DOWN,
        )
    }
}
