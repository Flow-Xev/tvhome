package com.hamad.tvhome.system

import android.content.Context

/**
 * Which quick-settings buttons the owner chose, in order. Edited from the panel's Edit mode and
 * kept in SharedPreferences (multi-process: the panel runs in the `:system` service process).
 */
object QsTiles {
    private const val FILE = "quick_settings"
    private const val KEY = "tiles"

    /** Shown until the owner edits: the everyday set. The rest wait in "Add buttons". */
    val DEFAULT_HIDDEN = setOf(CcKind.Storage, CcKind.Keyboard, CcKind.Accessibility, CcKind.Developer, CcKind.DateTime)

    /**
     * The buttons to show: the saved order filtered to what still works on this box, or the
     * default set when nothing is saved (or the save is unreadable). Header buttons are always
     * shown separately and never appear here.
     */
    fun resolve(saved: String?, available: List<CcKind>): List<CcKind> {
        val editable = available.filter { it.editable }
        if (saved == null) return editable.filter { it !in DEFAULT_HIDDEN }
        val byName = CcKind.entries.associateBy { it.name }
        return saved.split(',').mapNotNull { byName[it.trim()] }.distinct().filter { it in editable }
    }

    /** Buttons that could be added: available, editable, not already shown. */
    fun addable(shown: List<CcKind>, available: List<CcKind>): List<CcKind> =
        available.filter { it.editable && it !in shown }

    fun encode(kinds: List<CcKind>): String = kinds.joinToString(",") { it.name }

    @Suppress("DEPRECATION")
    private fun prefs(context: Context) = context.getSharedPreferences(FILE, Context.MODE_MULTI_PROCESS)

    fun load(context: Context, available: List<CcKind>): List<CcKind> =
        resolve(prefs(context).getString(KEY, null), available)

    fun save(context: Context, kinds: List<CcKind>) {
        prefs(context).edit().putString(KEY, encode(kinds)).apply()
    }
}
