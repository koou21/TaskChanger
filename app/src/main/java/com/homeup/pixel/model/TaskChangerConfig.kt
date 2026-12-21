package com.homeup.pixel.model

import android.content.Intent
import android.content.SharedPreferences

data class TaskChangerConfig(
    val enabled: Boolean = true,
    val layoutType: TaskLayoutType = TaskLayoutType.STACK,
    val centerRunningApp: Boolean = true,
    val quickClearAll: Boolean = true,
    val hideOverviewActions: Boolean = false,
    val circularScroll: Boolean = false,
    val cardScale: Float = 1.0f,
    val cardSpacing: Float = 0.0f,
    val cornerRadiusDp: Int = -1
) {
    fun saveTo(prefs: SharedPreferences) {
        prefs.edit()
            .putBoolean(PrefsConstants.KEY_ENABLED, enabled)
            .putString(PrefsConstants.KEY_LAYOUT_TYPE, layoutType.id)
            .putBoolean(PrefsConstants.KEY_CENTER_RUNNING_APP, centerRunningApp)
            .putBoolean(PrefsConstants.KEY_QUICK_CLEAR_ALL, quickClearAll)
            .putBoolean(PrefsConstants.KEY_HIDE_OVERVIEW_ACTIONS, hideOverviewActions)
            .putBoolean(PrefsConstants.KEY_CIRCULAR_SCROLL, circularScroll)
            .putFloat(PrefsConstants.KEY_CARD_SCALE, cardScale)
            .putFloat(PrefsConstants.KEY_CARD_SPACING, cardSpacing)
            .putInt(PrefsConstants.KEY_CORNER_RADIUS_DP, cornerRadiusDp)
            .apply()
    }

    fun toIntent(): Intent = Intent(PrefsConstants.ACTION_CONFIG_UPDATED).apply {
        putExtra(PrefsConstants.KEY_ENABLED, enabled)
        putExtra(PrefsConstants.KEY_LAYOUT_TYPE, layoutType.id)
        putExtra(PrefsConstants.KEY_CENTER_RUNNING_APP, centerRunningApp)
        putExtra(PrefsConstants.KEY_QUICK_CLEAR_ALL, quickClearAll)
        putExtra(PrefsConstants.KEY_HIDE_OVERVIEW_ACTIONS, hideOverviewActions)
        putExtra(PrefsConstants.KEY_CIRCULAR_SCROLL, circularScroll)
        putExtra(PrefsConstants.KEY_CARD_SCALE, cardScale)
        putExtra(PrefsConstants.KEY_CARD_SPACING, cardSpacing)
        putExtra(PrefsConstants.KEY_CORNER_RADIUS_DP, cornerRadiusDp)
    }

    companion object {
        fun fromPrefs(prefs: SharedPreferences): TaskChangerConfig = TaskChangerConfig(
            enabled = prefs.getBoolean(PrefsConstants.KEY_ENABLED, true),
            layoutType = TaskLayoutType.fromId(
                prefs.getString(PrefsConstants.KEY_LAYOUT_TYPE, TaskLayoutType.STACK.id)
            ),
            centerRunningApp = prefs.getBoolean(PrefsConstants.KEY_CENTER_RUNNING_APP, true),
            quickClearAll = prefs.getBoolean(PrefsConstants.KEY_QUICK_CLEAR_ALL, true),
            hideOverviewActions = prefs.getBoolean(PrefsConstants.KEY_HIDE_OVERVIEW_ACTIONS, false),
            circularScroll = prefs.getBoolean(PrefsConstants.KEY_CIRCULAR_SCROLL, false),
            cardScale = prefs.getFloat(PrefsConstants.KEY_CARD_SCALE, 1.0f).coerceIn(0.70f, 1.15f),
            cardSpacing = prefs.getFloat(PrefsConstants.KEY_CARD_SPACING, 0.0f).coerceIn(-0.30f, 0.40f),
            cornerRadiusDp = prefs.getInt(PrefsConstants.KEY_CORNER_RADIUS_DP, -1).coerceIn(-1, 40)
        )

        fun fromIntent(intent: Intent, fallback: TaskChangerConfig = TaskChangerConfig()): TaskChangerConfig =
            TaskChangerConfig(
                enabled = intent.getBooleanExtra(PrefsConstants.KEY_ENABLED, fallback.enabled),
                layoutType = TaskLayoutType.fromId(
                    intent.getStringExtra(PrefsConstants.KEY_LAYOUT_TYPE) ?: fallback.layoutType.id
                ),
                centerRunningApp = intent.getBooleanExtra(
                    PrefsConstants.KEY_CENTER_RUNNING_APP,
                    fallback.centerRunningApp
                ),
                quickClearAll = intent.getBooleanExtra(
                    PrefsConstants.KEY_QUICK_CLEAR_ALL,
                    fallback.quickClearAll
                ),
                hideOverviewActions = intent.getBooleanExtra(
                    PrefsConstants.KEY_HIDE_OVERVIEW_ACTIONS,
                    fallback.hideOverviewActions
                ),
                circularScroll = intent.getBooleanExtra(
                    PrefsConstants.KEY_CIRCULAR_SCROLL,
                    fallback.circularScroll
                ),
                cardScale = intent.getFloatExtra(
                    PrefsConstants.KEY_CARD_SCALE,
                    fallback.cardScale
                ).coerceIn(0.70f, 1.15f),
                cardSpacing = intent.getFloatExtra(
                    PrefsConstants.KEY_CARD_SPACING,
                    fallback.cardSpacing
                ).coerceIn(-0.30f, 0.40f),
                cornerRadiusDp = intent.getIntExtra(
                    PrefsConstants.KEY_CORNER_RADIUS_DP,
                    fallback.cornerRadiusDp
                ).coerceIn(-1, 40)
            )
    }
}
