package com.jane.assistant.wakeword

import android.content.Context

/**
 * Persisted wake-word settings (SharedPreferences). Kept deliberately small so
 * the frontend can toggle detection and sensitivity without a settings screen.
 */
object WakeWordSettings {

    private const val PREFS = "jane_wakeword"
    private const val KEY_ENABLED = "enabled"
    private const val KEY_THRESHOLD = "threshold"

    fun isEnabled(context: Context): Boolean =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getBoolean(KEY_ENABLED, false)

    fun setEnabled(context: Context, enabled: Boolean) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit().putBoolean(KEY_ENABLED, enabled).apply()
    }

    fun getThreshold(context: Context): Float =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getFloat(KEY_THRESHOLD, WakeWordDetector.DEFAULT_THRESHOLD)

    fun setThreshold(context: Context, threshold: Float) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit().putFloat(KEY_THRESHOLD, threshold).apply()
    }
}
