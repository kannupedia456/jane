package com.jane.assistant.permissions

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.ContextCompat

/** Runtime permission handling for native speech recognition. */
class PermissionManager(private val activity: ComponentActivity) {

    private val preferences = activity.getSharedPreferences(PREFERENCES, Context.MODE_PRIVATE)
    private var pendingCallbacks = mutableListOf<(Boolean) -> Unit>()
    private var requestInFlight = false

    private val recordAudioLauncher =
        activity.registerForActivityResult(ActivityResultContracts.RequestPermission()) { callbackGranted ->
            requestInFlight = false
            val actuallyGranted = hasRecordAudioPermission()
            preferences.edit()
                .putBoolean(KEY_DENIED_PREVIOUSLY, !actuallyGranted)
                .apply()
            val callbacks = pendingCallbacks.toList()
            pendingCallbacks.clear()
            callbacks.forEach { it(actuallyGranted) }
        }

    /** Always checks the current package permission state; no cached grant value. */
    fun hasRecordAudioPermission(): Boolean {
        val granted = ContextCompat.checkSelfPermission(
            activity.applicationContext,
            Manifest.permission.RECORD_AUDIO,
        ) == PackageManager.PERMISSION_GRANTED
        if (granted && preferences.getBoolean(KEY_DENIED_PREVIOUSLY, false)) {
            preferences.edit().putBoolean(KEY_DENIED_PREVIOUSLY, false).apply()
        }
        return granted
    }

    /**
     * This is only permanent denial after a request was previously made and
     * Android will not show its rationale. A first denial is not permanent.
     */
    fun isRecordAudioPermanentlyDenied(): Boolean =
        !hasRecordAudioPermission() &&
            preferences.getBoolean(KEY_DENIED_PREVIOUSLY, false) &&
            !activity.shouldShowRequestPermissionRationale(Manifest.permission.RECORD_AUDIO)

    /** Rechecks current state and coalesces overlapping calls into one dialog. */
    fun requestRecordAudio(callback: (Boolean) -> Unit) {
        if (hasRecordAudioPermission()) {
            callback(true)
            return
        }

        pendingCallbacks += callback
        if (requestInFlight) return

        requestInFlight = true
        recordAudioLauncher.launch(Manifest.permission.RECORD_AUDIO)
    }

    private companion object {
        const val PREFERENCES = "jane_permissions"
        const val KEY_DENIED_PREVIOUSLY = "record_audio_denied_previously"
    }
}
