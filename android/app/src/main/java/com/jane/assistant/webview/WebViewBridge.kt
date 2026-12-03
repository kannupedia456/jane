package com.jane.assistant.webview

import com.jane.assistant.permissions.PermissionManager
import com.jane.assistant.voice.SpeechOutput
import com.jane.assistant.voice.SpeechRecognitionManager
import com.jane.assistant.wakeword.WakeWordDetector
import com.jane.assistant.wakeword.WakeWordService
import com.jane.assistant.wakeword.WakeWordSettings
import org.json.JSONObject

/**
 * Restricted JavaScript <-> Kotlin bridge.
 *
 * JS -> Kotlin: `window.JaneAndroid.postMessage(jsonString)`
 * Kotlin -> JS: `window.receiveFromAndroid(jsonString)`
 *
 * Security model:
 *  - Only two methods are exposed via @JavascriptInterface: [postMessage] and
 *    [getPlatform]. No other native capability is reachable from JS.
 *  - [postMessage] validates every command: unknown types are ignored and
 *    malformed JSON is swallowed, so a bad message can never crash the app.
 *  - All WebView JavaScript is evaluated on the main thread.
 */
class WebViewBridge(
    private val webView: android.webkit.WebView,
    private val speechManager: SpeechRecognitionManager,
    private val speechOutput: SpeechOutput,
    private val permissionManager: PermissionManager,
) {

    @android.webkit.JavascriptInterface
    fun postMessage(message: String) {
        // @JavascriptInterface methods run on a background thread; hop to the
        // main thread before touching the WebView or native services.
        webView.post { handleCommand(message) }
    }

    @android.webkit.JavascriptInterface
    fun getPlatform(): String = "android"

    private fun handleCommand(message: String) {
        val json = try {
            JSONObject(message)
        } catch (e: Exception) {
            return // malformed input: ignore safely
        }

        when (json.optString("type")) {
            "startListening" -> {
                if (permissionManager.hasRecordAudioPermission()) {
                    speechManager.startListening()
                } else {
                    permissionManager.requestRecordAudio { granted ->
                        if (granted) {
                            speechManager.startListening()
                        } else if (permissionManager.isRecordAudioPermanentlyDenied()) {
                            sendError("Microphone permission is permanently denied. Enable it in Settings.")
                        } else {
                            sendError("Microphone permission denied.")
                        }
                    }
                }
            }
            "stopListening" -> speechManager.stopListening()
            "speak" -> {
                val text = json.optString("text").trim()
                if (text.isNotEmpty()) speechOutput.speak(text)
            }
            "setWakeWordEnabled" -> {
                val enabled = json.optBoolean("enabled", false)
                WakeWordService.setEnabled(webView.context, enabled)
            }
            "setWakeWordThreshold" -> {
                val threshold = json.optDouble(
                    "threshold",
                    WakeWordDetector.DEFAULT_THRESHOLD.toDouble(),
                ).toFloat()
                WakeWordService.setThreshold(webView.context, threshold)
            }
            "getWakeWordStatus" -> {
                val enabled = WakeWordSettings.isEnabled(webView.context)
                val threshold = WakeWordSettings.getThreshold(webView.context)
                sendEvent(
                    JSONObject()
                        .put("type", "wakeWordStatus")
                        .put("enabled", enabled)
                        .put("threshold", threshold.toDouble())
                        .put("modelLoaded", WakeWordService.modelLoaded),
                )
            }
            else -> Unit // ignore unknown commands
        }
    }

    /** Push a structured event into React. Safe to call from any thread. */
    fun sendEvent(event: JSONObject) {
        webView.post {
            // The overlay may have been torn down while this runnable was
            // queued; touching a destroyed WebView throws and would crash the
            // app, so guard both cases.
            if (webView.isDestroyed) return@post
            try {
                val script = "window.receiveFromAndroid(${JSONObject.quote(event.toString())})"
                webView.evaluateJavascript(script, null)
            } catch (_: Exception) {
                // WebView was destroyed between the check and the call.
            }
        }
    }

    fun sendState(state: String) =
        sendEvent(JSONObject().put("type", "state").put("state", state))

    fun sendTranscript(text: String) =
        sendEvent(JSONObject().put("type", "transcript").put("text", text))

    fun sendResponse(text: String) =
        sendEvent(JSONObject().put("type", "response").put("text", text))

    fun sendAudioLevel(level: Float) =
        sendEvent(JSONObject().put("type", "audioLevel").put("level", level.toDouble()))

    fun sendError(message: String) =
        sendEvent(JSONObject().put("type", "error").put("message", message))
}
