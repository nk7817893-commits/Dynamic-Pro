package com.custom.islandpro.data

import android.content.Context
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.os.Build
import android.provider.Telephony
import android.telecom.TelecomManager

class IslandPrefs(context: Context) {

    private val prefs: SharedPreferences = context.applicationContext
        .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    var xOffsetDp: Float
        get() = prefs.getFloat(KEY_X_OFFSET_DP, DEFAULT_X_OFFSET_DP)
        set(value) = prefs.edit().putFloat(KEY_X_OFFSET_DP, value.coerceIn(-120f, 120f)).apply()

    var yOffsetDp: Float
        get() = prefs.getFloat(KEY_Y_OFFSET_DP, DEFAULT_Y_OFFSET_DP)
        set(value) = prefs.edit().putFloat(KEY_Y_OFFSET_DP, value.coerceIn(0f, 80f)).apply()

    var pillWidthDp: Float
        get() = prefs.getFloat(KEY_PILL_WIDTH_DP, DEFAULT_WIDTH_DP)
        set(value) = prefs.edit().putFloat(KEY_PILL_WIDTH_DP, value.coerceIn(120f, 340f)).apply()

    var pillHeightDp: Float
        get() = prefs.getFloat(KEY_PILL_HEIGHT_DP, DEFAULT_HEIGHT_DP)
        set(value) = prefs.edit().putFloat(KEY_PILL_HEIGHT_DP, value.coerceIn(28f, 64f)).apply()

    var notificationDurationSec: Int
        get() = prefs.getInt(KEY_NOTIF_DURATION_SEC, DEFAULT_DURATION_SEC).coerceIn(5, 60)
        set(value) = prefs.edit().putInt(KEY_NOTIF_DURATION_SEC, value.coerceIn(5, 60)).apply()

    fun getAllowedPackages(): Set<String> {
        val stored = prefs.getStringSet(KEY_ALLOWED_PACKAGES, emptySet()) ?: emptySet()
        return HashSet(stored)
    }

    fun setAllowedPackages(packages: Set<String>) {
        prefs.edit().putStringSet(KEY_ALLOWED_PACKAGES, HashSet(packages)).apply()
    }

    fun isAppAllowed(packageName: String): Boolean {
        return getAllowedPackages().contains(packageName)
    }

    fun setAppAllowed(packageName: String, allowed: Boolean) {
        val updated = getAllowedPackages().toMutableSet()
        if (allowed) {
            updated.add(packageName)
        } else {
            updated.remove(packageName)
        }
        setAllowedPackages(updated)
    }

    fun resetGeometry() {
        prefs.edit()
            .putFloat(KEY_X_OFFSET_DP, DEFAULT_X_OFFSET_DP)
            .putFloat(KEY_Y_OFFSET_DP, DEFAULT_Y_OFFSET_DP)
            .putFloat(KEY_PILL_WIDTH_DP, DEFAULT_WIDTH_DP)
            .putFloat(KEY_PILL_HEIGHT_DP, DEFAULT_HEIGHT_DP)
            .apply()
    }

    fun ensureDefaultAppsInitialized(context: Context) {
        if (prefs.getBoolean(KEY_DEFAULTS_INITIALIZED, false)) return
        val enabled = findCommonInstalledPackages(context)
        prefs.edit()
            .putStringSet(KEY_ALLOWED_PACKAGES, enabled)
            .putBoolean(KEY_DEFAULTS_INITIALIZED, true)
            .apply()
    }

    fun findCommonInstalledPackages(context: Context): MutableSet<String> {
        val pm = context.packageManager
        val matched = HashSet<String>()

        for (pkg in COMMON_DEFAULT_PACKAGES) {
            if (isPackageInstalled(pm, pkg)) {
                matched.add(pkg)
            }
        }

        runCatching {
            Telephony.Sms.getDefaultSmsPackage(context)?.let { matched.add(it) }
        }
        runCatching {
            val telecom = context.getSystemService(Context.TELECOM_SERVICE) as? TelecomManager
            telecom?.defaultDialerPackage?.let { matched.add(it) }
        }

        return matched
    }

    fun registerListener(listener: SharedPreferences.OnSharedPreferenceChangeListener) {
        prefs.registerOnSharedPreferenceChangeListener(listener)
    }

    fun unregisterListener(listener: SharedPreferences.OnSharedPreferenceChangeListener) {
        prefs.unregisterOnSharedPreferenceChangeListener(listener)
    }

    private fun isPackageInstalled(pm: PackageManager, packageName: String): Boolean {
        return try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                pm.getPackageInfo(packageName, PackageManager.PackageInfoFlags.of(0L))
            } else {
                @Suppress("DEPRECATION")
                pm.getPackageInfo(packageName, 0)
            }
            true
        } catch (_: PackageManager.NameNotFoundException) {
            false
        }
    }

    companion object {
        private const val PREFS_NAME = "island_pro_prefs"

        const val KEY_X_OFFSET_DP = "x_offset_dp"
        const val KEY_Y_OFFSET_DP = "y_offset_dp"
        const val KEY_PILL_WIDTH_DP = "pill_width_dp"
        const val KEY_PILL_HEIGHT_DP = "pill_height_dp"
        const val KEY_NOTIF_DURATION_SEC = "notif_duration_sec"
        const val KEY_ALLOWED_PACKAGES = "allowed_packages"
        private const val KEY_DEFAULTS_INITIALIZED = "defaults_initialized"

        const val DEFAULT_X_OFFSET_DP = 0f
        const val DEFAULT_Y_OFFSET_DP = 8f
        const val DEFAULT_WIDTH_DP = 180f
        const val DEFAULT_HEIGHT_DP = 36f
        const val DEFAULT_DURATION_SEC = 10

        private val COMMON_DEFAULT_PACKAGES = listOf(
            "com.whatsapp",
            "com.whatsapp.w4b",
            "org.telegram.messenger",
            "org.thoughtcrime.securesms",
            "com.google.android.apps.messaging",
            "com.android.mms",
            "com.samsung.android.messaging",
            "com.google.android.dialer",
            "com.android.dialer",
            "com.samsung.android.dialer",
            "com.android.incallui",
            "com.android.server.telecom",
            "com.spotify.music",
            "com.google.android.apps.youtube.music",
            "com.google.android.youtube",
            "com.apple.android.music",
            "com.miui.player",
            "org.videolan.vlc",
            "com.maxmpz.audioplayer",
            "com.google.android.gm",
            "com.instagram.android"
        )
    }
}
