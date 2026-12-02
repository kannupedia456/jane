package com.jane.assistant

import android.os.Bundle
import androidx.activity.ComponentActivity
import com.jane.assistant.overlay.OverlayManager
import com.jane.assistant.permissions.PermissionManager

/**
 * Application entry point.
 *
 * The full-screen assistant UI has been removed: this activity is a minimal
 * launcher that requests overlay permission and shows the floating widget,
 * which is now the primary interface (it hosts the assistant WebView and its
 * native speech bridge).
 */
class MainActivity : ComponentActivity() {

    private lateinit var overlayManager: OverlayManager
    private lateinit var permissionManager: PermissionManager

    /** Guards against requesting overlay permission more than once per session. */
    private var overlayRequested = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        permissionManager = PermissionManager(this)
        overlayManager = OverlayManager(applicationContext, permissionManager)

        handleOverlayMode()
    }

    private fun handleOverlayMode() {
        if (overlayManager.canDrawOverlays()) {
            val shown = overlayManager.show()
            if (shown && !intent.getBooleanExtra(OverlayManager.EXTRA_OPEN_ASSISTANT, false)) {
                sendToBackground()
            }
        } else if (!overlayRequested) {
            overlayRequested = true
            overlayManager.requestOverlayPermission()
        }
    }

    private fun sendToBackground() {
        window.decorView.post { moveTaskToBack(true) }
    }

    override fun onResume() {
        super.onResume()
        // Returning from the overlay-permission settings screen: if the user
        // granted it, show the widget and enter overlay mode.
        if (overlayRequested && overlayManager.canDrawOverlays()) {
            val shown = overlayManager.show()
            if (shown && !intent.getBooleanExtra(OverlayManager.EXTRA_OPEN_ASSISTANT, false)) {
                sendToBackground()
            }
        }
    }

    override fun onNewIntent(intent: android.content.Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
    }

    override fun onDestroy() {
        overlayManager.remove()
        super.onDestroy()
    }
}
