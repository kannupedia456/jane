package com.jane.assistant.voice

import android.util.Log
import org.json.JSONObject

/**
 * Clean speech-output abstraction.
 *
 * Phase 2 ships the [PlaceholderSpeechOutput]. The real Kokoro TTS
 * (voice "af_heart") plugs in here later — replace the body of [speak] with
 * TTS playback and emit `speaking` state / `audioLevel` events through
 * [onEvent]. Nothing else in the app (bridge, frontend, state flow) changes.
 */
interface SpeechOutput {
    /** Speak the given text. Callers pass already-trimmed text. */
    fun speak(text: String)

    /** Stop any in-progress speech. */
    fun stop()

    /** Release native resources. Called once when the activity is destroyed. */
    fun release()
}

/**
 * Placeholder implementation. No audio is produced yet.
 *
 * It deliberately does NOT emit `speaking` events: the React frontend already
 * drives the thinking -> speaking -> listening UI transition itself, so faking
 * state here would race with the frontend's own timers. When the real Kokoro
 * integration lands it will emit `audioLevel` updates during playback.
 */
class PlaceholderSpeechOutput(
    private val onEvent: (JSONObject) -> Unit,
) : SpeechOutput {

    override fun speak(text: String) {
        // TODO(Kokoro): integrate Kokoro TTS with voice "af_heart".
        Log.d("JaneTTS", "speak(requested, placeholder): $text")
    }

    override fun stop() {
        // no-op
    }

    override fun release() {
        // no-op
    }
}
