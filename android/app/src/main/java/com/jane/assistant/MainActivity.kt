package com.jane.assistant

import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import com.jane.assistant.overlay.OverlayManager
import com.jane.assistant.permissions.PermissionManager
import com.jane.assistant.wakeword.WakeWordService
import com.jane.assistant.wakeword.WakeWordSettings

/** Launcher entry point: starts background wake-word mode; the orb is revealed only after detection. */
class MainActivity : ComponentActivity() {

    private lateinit var overlayManager: OverlayManager
    private lateinit var permissionManager: PermissionManager
    private var overlayPermissionRequested = false
    private var microphoneRequestInProgress = false
    private var startupHandled = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        permissionManager = PermissionManager(this)
        overlayManager = OverlayManager(applicationContext, permissionManager)
        handleLaunchIntent()
    }

    private fun handleLaunchIntent() {
        if (intent.getBooleanExtra(OverlayManager.EXTRA_OPEN_ASSISTANT, false)) {
            startupHandled = true
            if (overlayManager.canDrawOverlays()) {
                overlayManager.show()
            } else {
                requestOverlayPermission()
            }
            return
        }
        startWakeModeWhenReady()
    }

    private fun startWakeModeWhenReady() {
        if (startupHandled || microphoneRequestInProgress) return
        if (!overlayManager.canDrawOverlays()) {
            requestOverlayPermission()
            return
        }
        if (permissionManager.hasRecordAudioPermission()) {
            startWakeMode()
            return
        }

        microphoneRequestInProgress = true
        permissionManager.requestRecordAudio { granted ->
            microphoneRequestInProgress = false
            if (granted) {
                startWakeMode()
            } else {
                startupHandled = true
                Toast.makeText(
                    this,
                    "Allow microphone access to use Hey Jane voice activation.",
                    Toast.LENGTH_LONG,
                ).show()
            }
        }
    }

    private fun startWakeMode() {
        if (startupHandled) return
        startupHandled = true
        // Create the WebView/assistant bridge before starting capture. The window
        // is shown visibly during the confidence-debug phase so the live score is
        // visible; restore hidden-until-trigger once detection is verified.
        if (!overlayManager.show()) {
            startupHandled = false
            Toast.makeText(this, "Jane could not create the floating assistant.", Toast.LENGTH_LONG).show()
            return
        }
        WakeWordSettings.setEnabled(this, true)
        WakeWordService.setEnabled(this, true)
        window.decorView.post { moveTaskToBack(true) }
    }

    private fun requestOverlayPermission() {
        if (overlayPermissionRequested) return
        overlayPermissionRequested = true
        overlayManager.requestOverlayPermission()
    }

    override fun onResume() {
        super.onResume()
        if (overlayPermissionRequested && overlayManager.canDrawOverlays()) {
            overlayPermissionRequested = false
            if (intent.getBooleanExtra(OverlayManager.EXTRA_OPEN_ASSISTANT, false)) {
                overlayManager.show()
            } else {
                startupHandled = false
                startWakeModeWhenReady()
            }
        }
    }

    override fun onNewIntent(intent: android.content.Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        if (intent.getBooleanExtra(OverlayManager.EXTRA_OPEN_ASSISTANT, false)) {
            startupHandled = true
            if (overlayManager.canDrawOverlays()) {
                overlayManager.show()
                if (WakeWordSettings.isEnabled(this)) WakeWordService.setEnabled(this, true)
            }
        }
    }

    override fun onDestroy() {
        // Moving the launcher task to the background must not tear down the
        // overlay or the microphone service. Clean up only on an explicit finish.
        if (isFinishing) overlayManager.remove()
        super.onDestroy()
    }
}
