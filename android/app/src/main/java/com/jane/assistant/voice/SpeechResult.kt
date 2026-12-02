package com.jane.assistant.voice

/**
 * A single speech-recognition result produced by the native SpeechRecognizer.
 */
data class SpeechResult(
    val transcript: String,
    val confidence: Float? = null,
)
