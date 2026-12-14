package com.hamad.tvhome.player

import android.app.SearchManager
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.provider.Settings
import android.util.Log
import android.widget.Toast
import com.hamad.tvhome.prefs.LauncherPrefs
import com.hamad.tvhome.prefs.LauncherSettings

/**
 * "Play" for a movie or show: opens the user's player app (Castle or any app they pick) and has
 * the accessibility service find its search box and type the title.
 *
 * Order of attempts:
 *  1. The app's own ACTION_SEARCH activity with the query (instant when the app supports it).
 *  2. Otherwise its launcher activity; the service then opens search and types the title.
 * Either way the title is also put on the clipboard, so it can be pasted if all else fails.
 */
object PlayerLauncher {
    const val ACTION_AUTO_SEARCH = "com.hamad.tvhome.action.AUTO_SEARCH"
    const val EXTRA_PACKAGE = "pkg"
    const val EXTRA_QUERY = "query"
    const val EXTRA_SUBMIT = "submit"
    private const val TAG = "PlayerLauncher"
    private val YEAR = Regex("""\b(19|20)\d{2}\b""")

    /** Words that identify a player app when the user hasn't picked one. */
    private val AUTO_NAMES = listOf("castle")

    /** The package Play will open, or null for the trailer fallback. */
    fun resolvePlayer(context: Context, s: LauncherSettings = LauncherPrefs.get(context).state.value): String? {
        val chosen = s.playerPackage
        if (chosen == LauncherSettings.TRAILER_ONLY) return null
        if (chosen != null && launchIntent(context, chosen) != null) return chosen
        return autoDetect(context)
    }

    /** First installed app whose name contains one of [AUTO_NAMES] (e.g. "Castle"). */
    fun autoDetect(context: Context): String? {
        val pm = context.packageManager
        val main = listOf(
            Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LEANBACK_LAUNCHER),
            Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER),
        )
        val infos = main.flatMap { runCatching { pm.queryIntentActivities(it, 0) }.getOrDefault(emptyList()) }
        return infos.firstOrNull { ri ->
            val label = ri.loadLabel(pm).toString().lowercase()
            val pkg = ri.activityInfo.packageName.lowercase()
            ri.activityInfo.packageName != context.packageName &&
                AUTO_NAMES.any { label.contains(it) || pkg.contains(it) }
        }?.activityInfo?.packageName
    }

    fun label(context: Context, pkg: String): String = runCatching {
        val pm = context.packageManager
        pm.getApplicationLabel(pm.getApplicationInfo(pkg, 0)).toString()
    }.getOrDefault(pkg)

    fun launchIntent(context: Context, pkg: String): Intent? {
        val pm = context.packageManager
        return (pm.getLeanbackLaunchIntentForPackage(pkg) ?: pm.getLaunchIntentForPackage(pkg))
            ?.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED)
    }

    /**
     * Arms the auto-search and returns the intent to start, or null when no player app is set up
     * (callers then fall back to the trailer). [meta] may carry a year ("Movie · 2024 · Drama").
     */
    fun prepare(context: Context, title: String, meta: String? = null): Intent? {
        val s = LauncherPrefs.get(context).state.value
        val pkg = resolvePlayer(context, s) ?: return null
        val year = meta?.let { YEAR.find(it)?.value }
        val query = if (s.searchWithYear && year != null) "$title $year" else title
        copy(context, query)

        val search = Intent(Intent.ACTION_SEARCH)
            .setPackage(pkg)
            .putExtra(SearchManager.QUERY, query)
            .putExtra("query", query)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        val direct = search.takeIf { s.autoSearch && it.resolveActivity(context.packageManager) != null }
        val intent = direct ?: launchIntent(context, pkg) ?: return null

        if (s.autoSearch) {
            if (isServiceEnabled(context)) {
                context.sendBroadcast(
                    Intent(ACTION_AUTO_SEARCH)
                        .setPackage(context.packageName)
                        .putExtra(EXTRA_PACKAGE, pkg)
                        .putExtra(EXTRA_QUERY, query)
                        .putExtra(EXTRA_SUBMIT, s.autoSubmit),
                )
            } else if (direct == null) {
                toast(context, "Turn on \"Apple TV Controls\" in Accessibility so Play can type \"$query\" for you. It's copied — paste it in search.")
            }
        }
        return intent
    }

    /** Starts [prepare]'s intent right away (used outside Home, e.g. the product page). */
    fun play(context: Context, title: String, meta: String? = null): Boolean {
        val intent = prepare(context, title, meta) ?: return false
        return runCatching { context.startActivity(intent) }
            .onFailure { Log.w(TAG, "Cannot start player", it) }
            .isSuccess
    }

    fun isServiceEnabled(context: Context): Boolean {
        val enabled = Settings.Secure.getString(context.contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES)
            ?: return false
        val pkg = context.packageName
        return enabled.split(':').any {
            it.startsWith("$pkg/") && it.endsWith("SystemUiService")
        }
    }

    fun isInstalled(context: Context, pkg: String): Boolean = runCatching {
        context.packageManager.getApplicationInfo(pkg, 0); true
    }.getOrElse { it !is PackageManager.NameNotFoundException && false }

    private fun copy(context: Context, text: String) {
        runCatching {
            val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            cm.setPrimaryClip(ClipData.newPlainText("title", text))
        }
    }

    private fun toast(context: Context, text: String) =
        Toast.makeText(context, text, Toast.LENGTH_LONG).show()
}
