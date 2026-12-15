package com.hamad.tvhome

import android.content.Context
import android.content.Intent

/** Which app plays movies, and whether to type the title into its search for the viewer. */
object Streamer {
    const val ACTION_SEARCH = "com.hamad.tvhome.AUTO_SEARCH"
    private const val FILE = "streaming"

    @Suppress("DEPRECATION")
    private fun prefs(c: Context) = c.getSharedPreferences(FILE, Context.MODE_MULTI_PROCESS)

    fun savedPackage(c: Context): String? = prefs(c).getString("app", null)
    fun setPackage(c: Context, pkg: String?) = prefs(c).edit().putString("app", pkg).apply()
    fun autoSearch(c: Context) = prefs(c).getBoolean("auto", true)
    fun setAutoSearch(c: Context, on: Boolean) = prefs(c).edit().putBoolean("auto", on).apply()

    /** The chosen app if installed, otherwise a Castle app when there is one. */
    fun pick(c: Context, apps: List<AppEntry>): AppEntry? =
        apps.firstOrNull { it.packageName == savedPackage(c) }
            ?: apps.firstOrNull { it.label.contains("castle", ignoreCase = true) }

    /**
     * What to start for [query] in [pkg]: the app's own search screen when it has one, else its
     * launcher. [typed] is true when the title still has to be typed in by the accessibility
     * service. MEDIA_PLAY_FROM_SEARCH is deliberately excluded: some apps immediately fuzzy-play
     * its best guess instead of presenting search results.
     */
    fun intentFor(c: Context, pkg: String, query: String, launcher: Intent): Pair<Intent, Boolean> {
        val pm = c.packageManager
        val searchIntent = Intent(Intent.ACTION_SEARCH).setPackage(pkg)
        val hit = pm.queryIntentActivities(searchIntent, android.content.pm.PackageManager.MATCH_DEFAULT_ONLY)
            .firstOrNull { it.activityInfo.packageName == pkg && it.activityInfo.exported }
        if (hit != null) {
            return Intent(Intent.ACTION_SEARCH).setClassName(pkg, hit.activityInfo.name)
                .putExtra(android.app.SearchManager.QUERY, query)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK) to false
        }
        return launcher to true
    }

    /** Package and name of the movie app, found without the launcher's app catalogue. */
    fun resolve(c: Context): Pair<String, String>? {
        val pm = c.packageManager
        fun label(pkg: String) = runCatching { pm.getApplicationLabel(pm.getApplicationInfo(pkg, 0)).toString() }.getOrNull()
        savedPackage(c)?.let { pkg ->
            if (pm.getLaunchIntentForPackage(pkg) != null || pm.getLeanbackLaunchIntentForPackage(pkg) != null) {
                label(pkg)?.let { return pkg to it }
            }
        }
        return listOf(Intent.CATEGORY_LEANBACK_LAUNCHER, Intent.CATEGORY_LAUNCHER)
            .flatMap { pm.queryIntentActivities(Intent(Intent.ACTION_MAIN).addCategory(it), 0) }
            .firstOrNull { it.loadLabel(pm).contains("castle", ignoreCase = true) }
            ?.let { it.activityInfo.packageName to it.loadLabel(pm).toString() }
    }

    /** Asks the accessibility service to press Search in [pkg] and type [query]. */
    fun requestSearch(c: Context, pkg: String, query: String) {
        if (!autoSearch(c)) return
        c.sendBroadcast(Intent(ACTION_SEARCH).setPackage(c.packageName).putExtra("pkg", pkg).putExtra("q", query))
    }
}
