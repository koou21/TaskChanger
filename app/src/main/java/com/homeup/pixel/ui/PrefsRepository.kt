package com.homeup.pixel.ui

import android.annotation.SuppressLint
import android.content.Context
import android.content.SharedPreferences
import com.homeup.pixel.model.PrefsConstants
import com.homeup.pixel.model.TaskChangerConfig

class PrefsRepository(private val context: Context) {

    @Suppress("DEPRECATION")
    @SuppressLint("WorldReadableFiles")
    private fun openPrefs(): Pair<SharedPreferences, Boolean> {
        return try {
            val prefs = context.getSharedPreferences(
                PrefsConstants.PREFS_NAME,
                Context.MODE_WORLD_READABLE
            )
            prefs to true
        } catch (_: SecurityException) {
            // Before the module is enabled in Vector/LSPosed, MODE_WORLD_READABLE throws SecurityException.
            // Fall back safely to MODE_PRIVATE so the UI stays usable; live broadcasts still work!
            val prefs = context.getSharedPreferences(
                PrefsConstants.PREFS_NAME,
                Context.MODE_PRIVATE
            )
            prefs to false
        }
    }

    fun isWorldReadableSupported(): Boolean = openPrefs().second

    fun load(): TaskChangerConfig {
        val (prefs, _) = openPrefs()
        return TaskChangerConfig.fromPrefs(prefs)
    }

    fun saveAndBroadcast(config: TaskChangerConfig) {
        val (prefs, _) = openPrefs()
        config.saveTo(prefs)
        try {
            context.sendBroadcast(config.toIntent())
        } catch (_: Throwable) {
            // Safe ignore
        }
    }
}
