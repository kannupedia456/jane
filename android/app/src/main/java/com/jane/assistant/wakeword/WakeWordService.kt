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
 * Foreground service that keeps "Hey Jane" wake-word audio capture alive while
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

    override fun onCreate() {
        super.onCreate()
        createNotificationChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        startForegroundInternal()
        when (intent?.action) {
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
        return START_NOT_STICKY
    }

    override fun onBind(intent: Intent?): IBinder? = null

    private fun ensureDetector() {
        if (detector != null) return

        val model = try {
            WakeWordModel.load(this)
        } catch (e: Exception) {
            statusListener?.invoke(
                JSONObject()
                    .put("type", "wakeWordStatus")
                    .put("enabled", true)
                    .put("modelLoaded", false)
                    .put("error", e.message ?: "Failed to load wake-word model."),
            )
            return
        }

        statusListener?.invoke(
            JSONObject()
                .put("type", "wakeWordStatus")
                .put("enabled", true)
                .put("modelLoaded", true),
        )
        modelLoaded = true

        val d = WakeWordDetector(model) { detectionListener?.invoke() }
        d.setThreshold(WakeWordSettings.getThreshold(this))
        detector = d
        d.start()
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

        /** Set by the overlay to receive detections (posts to main thread). */
        @Volatile var detectionListener: (() -> Unit)? = null

        /** Set by the overlay to receive model/status events. */
        @Volatile var statusListener: ((JSONObject) -> Unit)? = null

        /** True once the ONNX model is loaded and detection is running. */
        @Volatile var modelLoaded: Boolean = false

        fun start(context: Context) {
            val intent = Intent(context, WakeWordService::class.java)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                context.startForegroundService(intent)
            } else {
                context.startService(intent)
            }
        }

        fun stop(context: Context) {
            runCatching { context.stopService(Intent(context, WakeWordService::class.java)) }
        }

        fun setEnabled(context: Context, enabled: Boolean) {
            val intent = Intent(context, WakeWordService::class.java)
                .setAction(ACTION_SET_ENABLED)
                .putExtra(EXTRA_ENABLED, enabled)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                context.startForegroundService(intent)
            } else {
                context.startService(intent)
            }
        }

        fun setThreshold(context: Context, threshold: Float) {
            val intent = Intent(context, WakeWordService::class.java)
                .setAction(ACTION_SET_THRESHOLD)
                .putExtra(EXTRA_THRESHOLD, threshold)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                context.startForegroundService(intent)
            } else {
                context.startService(intent)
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
