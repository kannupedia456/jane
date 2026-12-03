package com.jane.assistant.wakeword

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import com.jane.assistant.MainActivity
import com.jane.assistant.R
import org.json.JSONObject

/**
 * Foreground service that keeps "Hey Nova" wake-word audio capture alive while
 * the app is backgrounded behind the floating widget.
 *
 * Android 9+ restricts microphone access for background apps; a foreground
 * service with the `microphone` type is required for reliable background
 * detection. The service owns the [WakeWordDetector] (and therefore the
 * AudioRecord) and exposes a small command surface via [start]/[stop]/
 * [setEnabled]/[setThreshold]/[resume].
 */
class WakeWordService : Service() {

    private var detector: WakeWordDetector? = null
    private var lastConfidenceSentMs = 0L

    override fun onCreate() {
        super.onCreate()
        createNotificationChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        try {
            startForegroundInternal()
        } catch (e: Exception) {
            statusListener?.invoke(
                JSONObject()
                    .put("type", "wakeWordStatus")
                    .put("enabled", WakeWordSettings.isEnabled(this))
                    .put("modelLoaded", false)
                    .put("error", e.message ?: "Android blocked background microphone access."),
            )
            stopSelf(startId)
            return START_NOT_STICKY
        }
        when (intent?.action) {
            null -> if (WakeWordSettings.isEnabled(this)) ensureDetector()
            ACTION_SET_ENABLED -> {
                val enabled = intent.getBooleanExtra(EXTRA_ENABLED, true)
                WakeWordSettings.setEnabled(this, enabled)
                if (enabled) {
                    ensureDetector()
                } else {
                    stopDetector()
                    stopSelf()
                }
            }
            ACTION_SET_THRESHOLD -> {
                val value = intent.getFloatExtra(EXTRA_THRESHOLD, WakeWordDetector.DEFAULT_THRESHOLD)
                WakeWordSettings.setThreshold(this, value)
                detector?.setThreshold(value)
            }
            ACTION_RESUME -> detector?.resume()
        }
        return if (WakeWordSettings.isEnabled(this)) START_STICKY else START_NOT_STICKY
    }

    override fun onBind(intent: Intent?): IBinder? = null

    private fun ensureDetector() {
        if (detector != null) return

        // Load the three-model OpenWakeWord pipeline.
        val melModel = try {
            MelspectrogramModel.load(this)
        } catch (e: Exception) {
            statusListener?.invoke(
                JSONObject()
                    .put("type", "wakeWordStatus")
                    .put("enabled", true)
                    .put("modelLoaded", false)
                    .put("error", e.message ?: "Failed to load melspectrogram model."),
            )
            return
        }
        val embeddingModel = try {
            EmbeddingModel.load(this)
        } catch (e: Exception) {
            statusListener?.invoke(
                JSONObject()
                    .put("type", "wakeWordStatus")
                    .put("enabled", true)
                    .put("modelLoaded", false)
                    .put("error", e.message ?: "Failed to load embedding model."),
            )
            return
        }
        val classifier = try {
            WakeWordModel.load(this)
        } catch (e: Exception) {
            statusListener?.invoke(
                JSONObject()
                    .put("type", "wakeWordStatus")
                    .put("enabled", true)
                    .put("modelLoaded", false)
                    .put("error", e.message ?: "Failed to load wake-word classifier."),
            )
            return
        }

        // Self-test: feed a known all-zero embedding window. A healthy classifier
        // returns a small positive value (~0.004). 0.0 or NaN means inference is
        // broken.
        val selfTest = try {
            classifier.selfTest()
        } catch (e: Exception) {
            Float.NaN
        }

        val d = WakeWordDetector(
            melModel,
            embeddingModel,
            classifier,
            onDetected = {
                val listener = detectionListener
                if (listener != null) {
                    listener.invoke()
                } else {
                    // If Android recreated the service after process death, no
                    // OverlayManager listener exists yet. Bring up the launcher
                    // so it can reattach and reveal the assistant.
                    runCatching {
                        startActivity(
                            Intent(this, MainActivity::class.java)
                                .putExtra(com.jane.assistant.overlay.OverlayManager.EXTRA_OPEN_ASSISTANT, true)
                                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP),
                        )
                    }
                }
            },
            onConfidence = { sample ->
                // Throttle UI updates: the detector produces a confidence every
                // ~80 ms, and posting all of them to the WebView floods the main
                // thread (ANR/jank). Update the UI at most ~10x/sec.
                val now = System.currentTimeMillis()
                if (now - lastConfidenceSentMs >= CONFIDENCE_THROTTLE_MS) {
                    lastConfidenceSentMs = now
                    statusListener?.invoke(
                        JSONObject()
                            .put("type", "wakeWordConfidence")
                            .put("value", sample.confidence.toDouble())
                            .put("featureMean", sample.featureMean.toDouble())
                            .put("featureMin", sample.featureMin.toDouble())
                            .put("featureMax", sample.featureMax.toDouble())
                            .put("featureStd", sample.featureStd.toDouble())
                            .put("melMean", sample.melMean.toDouble())
                            .put("melMin", sample.melMin.toDouble())
                            .put("melMax", sample.melMax.toDouble())
                            .put("embMean", sample.embMean.toDouble())
                            .put("embMin", sample.embMin.toDouble())
                            .put("embMax", sample.embMax.toDouble())
                            .put("error", sample.error),
                    )
                }
            },
            onAudioRms = { rms ->
                val now = System.currentTimeMillis()
                if (now - lastConfidenceSentMs >= CONFIDENCE_THROTTLE_MS) {
                    lastConfidenceSentMs = now
                    statusListener?.invoke(
                        JSONObject()
                            .put("type", "wakeWordAudioLevel")
                            .put("rms", rms.toDouble()),
                    )
                }
            },
        )
        d.setThreshold(WakeWordSettings.getThreshold(this))
        if (!d.start()) {
            d.close()
            statusListener?.invoke(
                JSONObject()
                    .put("type", "wakeWordStatus")
                    .put("enabled", true)
                    .put("modelLoaded", false)
                    .put("error", "Jane could not open the microphone. Check microphone permission and close other apps using it."),
            )
            modelLoaded = false
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf()
            return
        }
        detector = d
        modelLoaded = true
        statusListener?.invoke(
            JSONObject()
                .put("type", "wakeWordStatus")
                .put("enabled", true)
                .put("threshold", WakeWordSettings.getThreshold(this).toDouble())
                .put("modelLoaded", true)
                .put("selfTest", selfTest.toDouble()),
        )
    }

    private fun stopDetector() {
        detector?.stop()
        detector?.let { runCatching { it.close() } }
        detector = null
        modelLoaded = false
    }

    override fun onDestroy() {
        stopDetector()
        super.onDestroy()
    }

    private fun startForegroundInternal() {
        val notification = buildNotification()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(
                NOTIFICATION_ID,
                notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE,
            )
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                getString(R.string.wakeword_notification_channel),
                NotificationManager.IMPORTANCE_LOW,
            )
            getSystemService(NotificationManager::class.java).createNotificationChannel(channel)
        }
    }

    private fun buildNotification(): Notification {
        val contentIntent = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val builder = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            Notification.Builder(this, CHANNEL_ID)
        } else {
            @Suppress("DEPRECATION")
            Notification.Builder(this)
        }
        return builder
            .setContentTitle(getString(R.string.wakeword_notification_title))
            .setContentText(getString(R.string.wakeword_notification_text))
            .setSmallIcon(R.drawable.ic_launcher_foreground)
            .setOngoing(true)
            .setContentIntent(contentIntent)
            .build()
    }

    companion object {
        const val ACTION_SET_ENABLED = "com.jane.assistant.wakeword.SET_ENABLED"
        const val ACTION_SET_THRESHOLD = "com.jane.assistant.wakeword.SET_THRESHOLD"
        const val ACTION_RESUME = "com.jane.assistant.wakeword.RESUME"

        private const val EXTRA_ENABLED = "enabled"
        private const val EXTRA_THRESHOLD = "threshold"
        private const val CHANNEL_ID = "jane_wakeword"
        private const val NOTIFICATION_ID = 1002

        /** Minimum interval between confidence UI updates (ms). */
        private const val CONFIDENCE_THROTTLE_MS = 100L

        /** Set by the overlay to receive detections (posts to main thread). */
        @Volatile var detectionListener: (() -> Unit)? = null

        /** Set by the overlay to receive model/status events. */
        @Volatile var statusListener: ((JSONObject) -> Unit)? = null

        /** True once the ONNX model is loaded and detection is running. */
        @Volatile var modelLoaded: Boolean = false

        fun start(context: Context) {
            val intent = Intent(context, WakeWordService::class.java)
            try {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    context.startForegroundService(intent)
                } else {
                    context.startService(intent)
                }
            } catch (e: Exception) {
                // ForegroundServiceStartNotAllowedException (Android 12+) or a
                // SecurityException must never crash the app when invoked from
                // the background.
                android.util.Log.w("JaneWakeWord", "start() failed: ${e.message}")
            }
        }

        fun stop(context: Context) {
            runCatching { context.stopService(Intent(context, WakeWordService::class.java)) }
        }

        fun setEnabled(context: Context, enabled: Boolean) {
            val intent = Intent(context, WakeWordService::class.java)
                .setAction(ACTION_SET_ENABLED)
                .putExtra(EXTRA_ENABLED, enabled)
            try {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    context.startForegroundService(intent)
                } else {
                    context.startService(intent)
                }
            } catch (e: Exception) {
                android.util.Log.w("JaneWakeWord", "setEnabled() failed: ${e.message}")
            }
        }

        fun setThreshold(context: Context, threshold: Float) {
            val intent = Intent(context, WakeWordService::class.java)
                .setAction(ACTION_SET_THRESHOLD)
                .putExtra(EXTRA_THRESHOLD, threshold)
            try {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    context.startForegroundService(intent)
                } else {
                    context.startService(intent)
                }
            } catch (e: Exception) {
                android.util.Log.w("JaneWakeWord", "setThreshold() failed: ${e.message}")
            }
        }

        fun resume(context: Context) {
            val intent = Intent(context, WakeWordService::class.java).setAction(ACTION_RESUME)
            try {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    context.startForegroundService(intent)
                } else {
                    context.startService(intent)
                }
            } catch (_: Exception) {
                // Service may have been stopped; ignore.
            }
        }
    }
}
