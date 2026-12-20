package com.hamad.tvhome.lock

/**
 * Recognises system pages that could undo App Lock: a Settings App-info page of a locked app (Open,
 * Force stop, Clear data, Uninstall), the package installer's uninstall dialog, and the
 * Accessibility page that switches off the guard. Pure logic over the window's visible texts, so
 * it is unit tested and costs nothing outside those packages.
 */
object SettingsGuard {
    val INSTALLER_PACKAGES = setOf(
        "com.android.packageinstaller",
        "com.google.android.packageinstaller",
    )

    /** Only these packages' windows are read. */
    fun watches(pkg: String): Boolean = pkg in AppLock.SETTINGS_PACKAGES || pkg in INSTALLER_PACKAGES

    /**
     * Words that only appear on an app's own details page. English and Arabic (the box's locale);
     * matched as lower-case substrings so "Force stop" and "FORCE STOP" both count.
     */
    private val APP_INFO_WORDS = listOf(
        "force stop", "uninstall", "clear data", "clear storage", "clear cache", "app info",
        "storage & cache", "open by default",
        "إيقاف إجباري", "فرض الإيقاف", "إلغاء التثبيت", "محو البيانات", "مسح البيانات",
        "محو ذاكرة التخزين المؤقت", "مسح ذاكرة التخزين المؤقت", "معلومات التطبيق",
    )

    /**
     * The package this page belongs to when it must be covered, or null.
     *
     * [labels] maps each protected app's label (as the system shows it) to its package;
     * [guardLabel] is the accessibility service's own label, which only the Accessibility pages show.
     */
    fun protectedTarget(
        texts: Collection<String>,
        installer: Boolean,
        labels: Map<String, String>,
        guardLabel: String?,
        ownPackage: String,
    ): String? {
        if (texts.isEmpty()) return null
        val shown = texts.mapTo(HashSet()) { it.trim() }
        if (guardLabel != null && !installer && guardLabel in shown) return ownPackage
        val hit = labels.entries.firstOrNull { it.key.isNotBlank() && it.key in shown } ?: return null
        if (installer) return hit.value
        val lower = shown.map { it.lowercase() }
        return if (APP_INFO_WORDS.any { w -> lower.any { it.contains(w) } }) hit.value else null
    }
}
