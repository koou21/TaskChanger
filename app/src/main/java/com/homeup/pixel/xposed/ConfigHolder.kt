package com.homeup.pixel.xposed

import android.content.Intent
import com.homeup.pixel.model.PrefsConstants
import com.homeup.pixel.model.TaskChangerConfig
import de.robv.android.xposed.XSharedPreferences
import de.robv.android.xposed.XposedBridge

object ConfigHolder {
    private const val TAG = "HomeUpPixel"

    @Volatile
    private var xPrefs: XSharedPreferences? = null

    @Volatile
    var current: TaskChangerConfig = TaskChangerConfig()
        private set

    @Volatile
    private var lastDiskReloadMs: Long = 0L

    @Volatile
    private var hasBroadcastOverride: Boolean = false

    fun initFromXPrefs() {
        try {
            val prefs = XSharedPreferences(PrefsConstants.PACKAGE_NAME, PrefsConstants.PREFS_NAME)
            prefs.makeWorldReadable()
            prefs.reload()
            xPrefs = prefs
            current = TaskChangerConfig.fromPrefs(prefs)
            lastDiskReloadMs = System.currentTimeMillis()
            XposedBridge.log("$TAG: Loaded initial config -> $current")
        } catch (t: Throwable) {
            XposedBridge.log("$TAG: Failed reading XSharedPreferences (using defaults): ${t.message}")
        }
    }

    fun reloadFromDiskIfStale(minIntervalMs: Long = 1500L) {
        if (hasBroadcastOverride) return
        val now = System.currentTimeMillis()
        if (now - lastDiskReloadMs < minIntervalMs) return
        lastDiskReloadMs = now
        try {
            val prefs = xPrefs ?: XSharedPreferences(
                PrefsConstants.PACKAGE_NAME,
                PrefsConstants.PREFS_NAME
            ).also {
                it.makeWorldReadable()
                xPrefs = it
            }
            if (prefs.hasFileChanged()) {
                prefs.reload()
                current = TaskChangerConfig.fromPrefs(prefs)
            }
        } catch (_: Throwable) {
            // Ignore transient reload errors
        }
    }

    fun updateFromBroadcast(intent: Intent) {
        hasBroadcastOverride = true
        current = TaskChangerConfig.fromIntent(intent, current)
        XposedBridge.log("$TAG: Live config updated -> $current")
    }
}
