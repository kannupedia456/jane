package com.jane.assistant.voice

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import androidx.core.content.ContextCompat
import android.os.Bundle
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import org.json.JSONObject

/**
 * Wraps Android's native SpeechRecognizer.
 *
 * It mirrors the frontend's internal recognition lifecycle
 * (IDLE -> STARTING -> ACTIVE -> STOPPING -> IDLE) so that:
 *  - a second session can never start while one is starting/active, and
 *  - the microphone is only ever activated after an explicit user interaction
 *    (the frontend calls startListening), never on app launch.
 *
 * Events are pushed to the WebView bridge via [onEvent] as structured JSON.
 */
class SpeechRecognitionManager(
    private val context: Context,
    private val onEvent: (JSONObject) -> Unit,
    private val onIdle: () -> Unit = {},
) {

    private enum class Lifecycle { IDLE, STARTING, ACTIVE, STOPPING }

    private var recognizer: SpeechRecognizer? = null
    private var lifecycle = Lifecycle.IDLE
    private var latestPartialTranscript: String = ""

    private val listener = object : RecognitionListener {
        override fun onReadyForSpeech(params: Bundle?) {
            lifecycle = Lifecycle.ACTIVE
            sendState("listening")
        }

        override fun onBeginningOfSpeech() {
            sendState("listening")
        }

        override fun onRmsChanged(rmsdB: Float) {
            // Map speech RMS to a 0..1 audio level for the orb.
            val level = ((rmsdB + 20f) / 40f).coerceIn(0f, 1f)
            sendAudioLevel(level)
        }

        override fun onBufferReceived(buffer: ByteArray?) {
            // no-op
        }

        override fun onEndOfSpeech() {
            // no-op
        }

        override fun onResults(results: Bundle?) {
            val matches = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
            val text = matches?.firstOrNull()?.trim().orEmpty().ifEmpty { latestPartialTranscript }
            if (text.isNotEmpty()) {
                sendTranscript(text)
            } else {
                sendError("I couldn’t hear that clearly. Please try again.")
            }
            // Recognition is complete; release the recognizer. The frontend
            // continues the UI transition (thinking -> speaking -> listening)
            // on its own timers.
            releaseRecognizer()
        }

        override fun onPartialResults(partialResults: Bundle?) {
            val matches = partialResults?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
            val text = matches?.firstOrNull()?.trim().orEmpty()
            if (text.isNotEmpty()) {
                latestPartialTranscript = text
                sendPartialTranscript(text)
            }
        }

        override fun onEvent(eventType: Int, params: Bundle?) {
            // no-op
        }

        override fun onError(error: Int) {
            handleError(error)
        }
    }

    /**
     * Starts a recognition session. No-op if a session is already starting or
     * active (prevents duplicates). The microphone is only turned on here,
     * after an explicit user interaction.
     */
    fun startListening() {
        if (lifecycle != Lifecycle.IDLE) return
        latestPartialTranscript = ""
        if (ContextCompat.checkSelfPermission(context.applicationContext, Manifest.permission.RECORD_AUDIO) !=
            PackageManager.PERMISSION_GRANTED
        ) {
            sendError("Microphone permission denied. Re-enable microphone access in Android app settings.")
            onIdle()
            return
        }

        lifecycle = Lifecycle.STARTING

        val sr = try {
            SpeechRecognizer.createSpeechRecognizer(context)
        } catch (e: Exception) {
            null
        }
        if (sr == null) {
            lifecycle = Lifecycle.IDLE
            sendError("Speech recognition service is unavailable.")
            onIdle()
            return
        }

    recognizer = sr
    sr.setRecognitionListener(listener)

    // Keep the app foregrounded so the SpeechRecognizer can access the
    // microphone while the activity is backgrounded behind the widget.
    SpeechService.start(context)

    val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            putExtra(RecognizerIntent.EXTRA_LANGUAGE, context.resources.configuration.locales[0].toLanguageTag())
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_PREFERENCE, context.resources.configuration.locales[0].toLanguageTag())
            putExtra(RecognizerIntent.EXTRA_ONLY_RETURN_LANGUAGE_PREFERENCE, false)
            putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
            putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 3)
        }

        try {
            sr.startListening(intent)
        } catch (e: Exception) {
            lifecycle = Lifecycle.IDLE
            sr.destroy()
            recognizer = null
            SpeechService.stop(context)
            sendError("Speech recognition could not start.")
            onIdle()
        }
    }

    /** Stops an in-progress session. No-op if none is active. */
    fun stopListening() {
        if (lifecycle == Lifecycle.IDLE || lifecycle == Lifecycle.STOPPING) return
        lifecycle = Lifecycle.STOPPING
        try {
            recognizer?.stopListening()
        } catch (e: Exception) {
            releaseRecognizer()
        }
    }

    private fun handleError(error: Int) {
        when (error) {
            SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS ->
                sendError("Microphone permission denied.")
            SpeechRecognizer.ERROR_RECOGNIZER_BUSY ->
                sendError("Speech recognition is busy.")
            SpeechRecognizer.ERROR_NETWORK,
            SpeechRecognizer.ERROR_NETWORK_TIMEOUT ->
                sendError("Network error. Check your connection.")
            SpeechRecognizer.ERROR_NO_MATCH,
            SpeechRecognizer.ERROR_SPEECH_TIMEOUT ->
                sendError(if (latestPartialTranscript.isNotEmpty()) "Finishing your words…" else "Didn’t catch that. Tap to try again.")
            SpeechRecognizer.ERROR_AUDIO ->
                sendError("No microphone was found.")
            SpeechRecognizer.ERROR_SERVER,
            SpeechRecognizer.ERROR_CLIENT ->
                sendError("Speech recognition service is unavailable.")
            else ->
                sendError("Speech recognition stopped unexpectedly.")
        }
        releaseRecognizer()
    }

    private fun releaseRecognizer() {
        recognizer?.destroy()
        recognizer = null
        lifecycle = Lifecycle.IDLE
        SpeechService.stop(context)
        // The session is fully closed; anything waiting on idle (e.g. wake-word
        // detection) may resume now.
        onIdle()
    }

    /** Release all resources. Called once when the activity is destroyed. */
    fun release() {
        releaseRecognizer()
    }

    private fun sendState(state: String) =
        onEvent(JSONObject().put("type", "state").put("state", state))

    private fun sendTranscript(text: String) =
        onEvent(JSONObject().put("type", "transcript").put("text", text))

    private fun sendPartialTranscript(text: String) =
        onEvent(JSONObject().put("type", "partialTranscript").put("text", text))

    private fun sendAudioLevel(level: Float) =
        onEvent(JSONObject().put("type", "audioLevel").put("level", level.toDouble()))

    private fun sendError(message: String) =
        onEvent(JSONObject().put("type", "error").put("message", message))
}
