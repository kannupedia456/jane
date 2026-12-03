package com.jane.assistant.overlay

import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.PixelFormat
import android.net.Uri
import android.os.Build
import android.provider.Settings
import android.view.Gravity
import android.view.LayoutInflater
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.webkit.WebViewAssetLoader
import com.jane.assistant.R
import com.jane.assistant.permissions.PermissionManager
import com.jane.assistant.voice.PlaceholderSpeechOutput
import com.jane.assistant.voice.SpeechOutput
import com.jane.assistant.voice.SpeechRecognitionManager
import com.jane.assistant.wakeword.WakeWordService
import com.jane.assistant.wakeword.WakeWordSettings
import com.jane.assistant.webview.WebViewBridge

/**
 * Floating assistant overlay backed by the bundled React UI.
 *
 * This is now the primary interface: it hosts the assistant's WebView with the
 * same native bridge used by the full-screen UI, so voice recognition works
 * from the widget. The window is explicitly sized to the compact card
 * dimensions.
 *
 * The overlay requires SYSTEM_ALERT_WINDOW, displays only one instance, and
 * uses no AccessibilityService.
 */
class OverlayManager(
    private val context: Context,
    private val permissionManager: PermissionManager,
) {

    companion object {
        const val EXTRA_OPEN_ASSISTANT = "com.jane.assistant.OPEN_ASSISTANT"
    }

    private val windowManager = context.getSystemService(Context.WINDOW_SERVICE) as WindowManager
    private val mainHandler = android.os.Handler(android.os.Looper.getMainLooper())
    private var overlayView: View? = null
    private var overlayWebView: WebView? = null
    private var bridge: WebViewBridge? = null
    private var speechManager: SpeechRecognitionManager? = null
    private var speechOutput: SpeechOutput? = null

    fun canDrawOverlays(): Boolean = Settings.canDrawOverlays(context)

    /** Opens the system screen where the user grants overlay permission. */
    fun requestOverlayPermission() {
        val intent = Intent(
            Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
            Uri.parse("package:${context.packageName}"),
        ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        context.startActivity(intent)
    }

    @SuppressLint("ClickableViewAccessibility")
    fun show(initiallyHidden: Boolean = false): Boolean {
        if (overlayView != null) {
            if (!initiallyHidden) reveal()
            return true // avoid duplicates
        }
        if (!canDrawOverlays()) return false

        val layoutParams = buildLayoutParams(initiallyHidden)
        val view = LayoutInflater.from(context).inflate(R.layout.view_orb_overlay, null)
        if (initiallyHidden) view.visibility = View.INVISIBLE
        val assetLoader = WebViewAssetLoader.Builder()
            .addPathHandler("/assets/", WebViewAssetLoader.AssetsPathHandler(context))
            .build()

        val spManager = SpeechRecognitionManager(
            context,
            { event -> bridge?.sendEvent(event) },
            // When a speech session fully closes, resume wake-word detection.
            { if (WakeWordSettings.isEnabled(context)) WakeWordService.resume(context) },
        )
        val spOutput = PlaceholderSpeechOutput { event -> bridge?.sendEvent(event) }
        speechManager = spManager
        speechOutput = spOutput

        // Wake-word detection -> activate the existing listening flow.
        WakeWordService.detectionListener = {
            mainHandler.post {
                reveal()
                spManager.startListening()
            }
        }
        WakeWordService.statusListener = { event -> bridge?.sendEvent(event) }

        val overlayWebView = view.findViewById<WebView>(R.id.orb_overlay_webview).apply {
            setBackgroundColor(Color.TRANSPARENT)
            setLayerType(android.view.View.LAYER_TYPE_HARDWARE, null)
            settings.javaScriptEnabled = true
            settings.domStorageEnabled = true
            settings.allowFileAccess = false
            settings.allowContentAccess = false
            settings.javaScriptCanOpenWindowsAutomatically = false
            settings.setSupportMultipleWindows(false)
            isVerticalScrollBarEnabled = false
            isHorizontalScrollBarEnabled = false

            val overlayBridge = WebViewBridge(this, spManager, spOutput, permissionManager)
            bridge = overlayBridge
            addJavascriptInterface(overlayBridge, "JaneAndroid")

            webViewClient = object : WebViewClient() {
                override fun shouldInterceptRequest(
                    view: WebView,
                    request: WebResourceRequest,
                ): WebResourceResponse? = assetLoader.shouldInterceptRequest(request.url)

                override fun onReceivedError(
                    view: WebView,
                    request: WebResourceRequest,
                    error: android.webkit.WebResourceError,
                ) {
                    if (request.isForMainFrame) {
                        val html = """
                            <html>
                            <body style="background:transparent;color:#111b31;font-family:sans-serif;
                              display:flex;align-items:center;justify-content:center;
                              height:100vh;margin:0;text-align:center;">
                              <div style="background:#fff;border-radius:34px;padding:24px 20px;">
                                <p style="font-weight:700;margin:0;font-size:15px;">Jane</p>
                                <p style="opacity:.72;margin:8px 0 0;font-size:13px;">Could not load the assistant.</p>
                              </div>
                            </body>
                            </html>
                        """.trimIndent()
                        loadDataWithBaseURL(null, html, "text/html", "utf-8", null)
                    }
                }
            }
        }
        this.overlayWebView = overlayWebView

        var initialX = 0f
        var initialY = 0f
        var touchX = 0f
        var touchY = 0f
        var dragging = false

        overlayWebView.setOnTouchListener { _, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    initialX = layoutParams.x.toFloat()
                    initialY = layoutParams.y.toFloat()
                    touchX = event.rawX
                    touchY = event.rawY
                    dragging = false
                    false // allow the WebView to receive the tap
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = event.rawX - touchX
                    val dy = event.rawY - touchY
                    if (!dragging && Math.hypot(dx.toDouble(), dy.toDouble()) > 10.0) {
                        dragging = true
                    }
                    if (dragging) {
                        layoutParams.x = (initialX + dx).toInt()
                        layoutParams.y = (initialY + dy).toInt()
                        windowManager.updateViewLayout(view, layoutParams)
                    }
                    dragging
                }
                MotionEvent.ACTION_UP -> {
                    val wasDragging = dragging
                    dragging = false
                    if (wasDragging) true else false // consume drags only; preserve WebView clicks
                }
                else -> false
            }
        }

        return runCatching {
            windowManager.addView(view, layoutParams)
            overlayView = view
            overlayWebView.loadUrl("https://appassets.androidplatform.net/assets/jane/index.html?overlay=1")
            true
        }.getOrElse {
            runCatching { overlayWebView.stopLoading() }
            runCatching { overlayWebView.destroy() }
            this.overlayWebView = null
            bridge = null
            spManager.release()
            spOutput.release()
            speechManager = null
            speechOutput = null
            false
        }
    }

    /** Make the dormant overlay visible and interactive after a wake-word hit. */
    fun reveal() {
        val view = overlayView ?: return
        view.visibility = View.VISIBLE
        val params = view.layoutParams as? WindowManager.LayoutParams ?: return
        params.flags = params.flags and WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE.inv()
        runCatching { windowManager.updateViewLayout(view, params) }
    }

    fun remove() {
        // Detach wake-word listeners FIRST so the audio thread can no longer
        // push events into this WebView while we are tearing it down. Otherwise
        // an in-flight confidence event hits a destroyed WebView and crashes.
        WakeWordService.detectionListener = null
        WakeWordService.statusListener = null
        WakeWordService.stop(context)
        bridge = null
        overlayWebView?.let { webView ->
            runCatching {
                webView.stopLoading()
                webView.destroy()
            }
            overlayWebView = null
        }
        overlayView?.let { view ->
            runCatching { windowManager.removeView(view) }
            overlayView = null
        }
        speechManager?.release()
        speechManager = null
        speechOutput?.release()
        speechOutput = null
    }

    private fun buildLayoutParams(initiallyHidden: Boolean): WindowManager.LayoutParams {
        val type = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
        } else {
            @Suppress("DEPRECATION")
            WindowManager.LayoutParams.TYPE_PHONE
        }
        val density = context.resources.displayMetrics.density
        val width = (204 * density).toInt()
        val height = (296 * density).toInt()
        return WindowManager.LayoutParams(
            width,
            height,
            type,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                (if (initiallyHidden) WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE else 0),
            PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            val screen = context.resources.displayMetrics
            x = ((screen.widthPixels - width) / 2).coerceAtLeast(0)
            y = ((screen.heightPixels - height) / 2).coerceAtLeast(0)
        }
    }
}
