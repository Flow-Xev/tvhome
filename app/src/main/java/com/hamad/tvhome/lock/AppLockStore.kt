package com.hamad.tvhome.lock

import android.content.Context
import android.content.Intent
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.security.MessageDigest
import java.security.SecureRandom

/**
 * App Lock state, kept in one small JSON file so the Home process and the `:system`
 * accessibility process always read the same truth (SharedPreferences caches per process).
 *
 * The passcode is 4 digits, stored only as a salted SHA-256. An app unlocked with the passcode
 * stays open until the user leaves it (Home, or another app comes to the front).
 */
class AppLockStore(context: Context) {
    private val file = File(context.applicationContext.filesDir, "applock.json")

    private data class State(
        val salt: String = "",
        val hash: String = "",
        val locked: Set<String> = emptySet(),
        val unlocked: Set<String> = emptySet(),
        val failures: Int = 0,
        val lockoutUntil: Long = 0L,
    )

    /**
     * The guard reads this on every window change, so the parsed state is kept per process for a
     * moment. Nearly every write happens in the `:system` process (the guard and the passcode
     * screen live there) and refreshes the cache at once; a write from Home shows up within [CACHE_MS].
     */
    private fun read(): State {
        val now = android.os.SystemClock.uptimeMillis()
        synchronized(Cache) {
            Cache.state?.let { if (now - Cache.at < CACHE_MS) return it }
        }
        val s = load()
        synchronized(Cache) { Cache.state = s; Cache.at = now }
        return s
    }

    private object Cache {
        var state: State? = null
        var at = 0L
    }

    @Synchronized private fun load(): State = runCatching {
        if (!file.exists()) return State()
        val o = JSONObject(file.readText())
        State(
            salt = o.optString("salt"),
            hash = o.optString("hash"),
            locked = o.optJSONArray("locked").toSet(),
            unlocked = o.optJSONArray("unlocked").toSet(),
            failures = o.optInt("failures"),
            lockoutUntil = o.optLong("lockoutUntil"),
        )
    }.getOrDefault(State())

    @Synchronized private fun write(s: State) {
        val o = JSONObject()
            .put("salt", s.salt)
            .put("hash", s.hash)
            .put("locked", JSONArray(s.locked.toList()))
            .put("unlocked", JSONArray(s.unlocked.toList()))
            .put("failures", s.failures)
            .put("lockoutUntil", s.lockoutUntil)
        val tmp = File(file.parentFile, "applock.tmp")
        tmp.writeText(o.toString())
        tmp.renameTo(file)
        synchronized(Cache) { Cache.state = s; Cache.at = android.os.SystemClock.uptimeMillis() }
    }

    private fun JSONArray?.toSet(): Set<String> =
        if (this == null) emptySet() else (0 until length()).map { getString(it) }.toSet()

    val hasPasscode: Boolean get() = read().hash.isNotEmpty()
    val lockedApps: Set<String> get() = read().locked

    /** True when App Lock is on and at least one app is locked: the guard does nothing otherwise. */
    val active: Boolean get() = read().let { it.hash.isNotEmpty() && it.locked.isNotEmpty() }

    /** The system Settings apps are locked too, so nobody can open a locked app or switch App Lock off from there. */
    fun settingsProtected(installed: List<String>): Boolean = installed.isNotEmpty() && read().locked.containsAll(installed)

    fun setSettingsProtected(installed: List<String>, on: Boolean) {
        val s = read()
        write(s.copy(locked = if (on) s.locked + installed else s.locked - installed.toSet(), unlocked = s.unlocked - installed.toSet()))
    }

    fun isLocked(pkg: String?): Boolean {
        if (pkg == null) return false
        val s = read()
        return s.hash.isNotEmpty() && pkg in s.locked
    }

    /** Locked and not opened with the passcode in this visit. */
    fun needsPasscode(pkg: String?): Boolean {
        if (pkg == null) return false
        val s = read()
        return s.hash.isNotEmpty() && pkg in s.locked && pkg !in s.unlocked
    }

    fun setLocked(pkg: String, on: Boolean) {
        val s = read()
        write(s.copy(locked = if (on) s.locked + pkg else s.locked - pkg, unlocked = s.unlocked - pkg))
    }

    fun setPasscode(pin: String) {
        val salt = ByteArray(16).also { SecureRandom().nextBytes(it) }.joinToString("") { "%02x".format(it) }
        write(read().copy(salt = salt, hash = hash(salt, pin), failures = 0, lockoutUntil = 0))
    }

    /** Turns App Lock off completely: passcode and every lock removed. */
    fun turnOff() = write(State())

    /** Seconds left in a wrong-passcode lockout, 0 when free to try. */
    fun lockoutSeconds(): Int {
        val left = read().lockoutUntil - System.currentTimeMillis()
        return if (left > 0) ((left + 999) / 1000).toInt() else 0
    }

    fun check(pin: String): Boolean {
        val s = read()
        if (s.hash.isEmpty() || lockoutSeconds() > 0) return false
        if (hash(s.salt, pin) == s.hash) {
            write(s.copy(failures = 0, lockoutUntil = 0))
            return true
        }
        val f = s.failures + 1
        // 5 wrong → 30 s, then +30 s for each further miss (max 5 min)
        val until = if (f >= 5) System.currentTimeMillis() + minOf(300, 30 * (f - 4)) * 1000L else 0L
        write(s.copy(failures = f, lockoutUntil = until))
        return false
    }

    fun markUnlocked(pkg: String) {
        val s = read()
        if (pkg !in s.unlocked) write(s.copy(unlocked = s.unlocked + pkg))
    }

    /**
     * The user moved on: every app that was opened with the passcode locks again, except [keep]
     * and the pages unlocked inside it (a Settings App-info page is keyed "settingsPkg#target").
     */
    fun relockAllExcept(keep: String?) {
        val s = read()
        val next = if (keep == null) emptySet() else s.unlocked.filterTo(HashSet()) { it == keep || it.startsWith("$keep#") }
        if (next != s.unlocked) write(s.copy(unlocked = next))
    }

    /** A protected system page (App info, uninstall, Accessibility) keyed by [key] still needs the passcode. */
    fun pageNeedsPasscode(key: String): Boolean {
        val s = read()
        return s.hash.isNotEmpty() && s.locked.isNotEmpty() && key !in s.unlocked
    }

    private companion object {
        const val CACHE_MS = 1_000L
    }

    private fun hash(salt: String, pin: String): String =
        MessageDigest.getInstance("SHA-256").digest("$salt:$pin".toByteArray())
            .joinToString("") { "%02x".format(it) }
}

/** Entry points used by Home, Search, Settings and the App Switcher. */
object AppLock {
    /**
     * Settings apps a person could use to open a locked app (App info → Open), force-stop Home, or
     * switch off the accessibility service that guards locked apps.
     */
    val SETTINGS_PACKAGES = listOf(
        "com.android.tv.settings",
        "com.android.settings",
        "com.google.android.tv.settings",
    )

    fun installedSettings(context: Context): List<String> = SETTINGS_PACKAGES.filter {
        runCatching { context.packageManager.getApplicationInfo(it, 0) }.isSuccess
    }

    fun packageOf(intent: Intent): String? = intent.component?.packageName ?: intent.`package`

    /**
     * Starts [intent], asking for the passcode first when its app is locked.
     * Returns true when it handled the start (lock screen shown).
     */
    fun interceptStart(context: Context, intent: Intent): Boolean {
        val pkg = packageOf(intent) ?: return false
        if (pkg == context.packageName) return false
        if (!AppLockStore(context).needsPasscode(pkg)) return false
        context.startActivity(AppLockActivity.unlockAndOpen(context, pkg, intent))
        return true
    }
}
