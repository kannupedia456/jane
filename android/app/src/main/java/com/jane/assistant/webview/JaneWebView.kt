package com.jane.assistant.webview

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Color
import android.util.AttributeSet
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.webkit.WebViewAssetLoader

/**
 * Hosts the existing React frontend. The production build of the frontend is
 * bundled under assets/jane and served locally via [WebViewAssetLoader], so
 * the app works fully offline and no remote content is ever loaded.
 */
class JaneWebView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
) : WebView(context, attrs) {

    private val assetLoader = WebViewAssetLoader.Builder()
        .addPathHandler("/assets/", WebViewAssetLoader.AssetsPathHandler(context))
        .build()

    @SuppressLint("SetJavaScriptEnabled")
    fun setup(bridge: WebViewBridge) {
        settings.javaScriptEnabled = true
        settings.domStorageEnabled = true
        settings.mediaPlaybackRequiresUserGesture = false
        settings.allowFileAccess = false
        settings.allowContentAccess = false
        settings.javaScriptCanOpenWindowsAutomatically = false
        settings.setSupportMultipleWindows(false)

        setBackgroundColor(Color.TRANSPARENT)
        setLayerType(android.view.View.LAYER_TYPE_HARDWARE, null)
        isVerticalScrollBarEnabled = false
        isHorizontalScrollBarEnabled = false

        // Expose the restricted bridge as window.JaneAndroid.
        addJavascriptInterface(bridge, "JaneAndroid")

        webViewClient = object : WebViewClient() {
            override fun shouldInterceptRequest(
                view: WebView,
                request: WebResourceRequest,
            ): WebResourceResponse? {
                return assetLoader.shouldInterceptRequest(request.url)
            }

            override fun onReceivedError(
                view: WebView,
                request: WebResourceRequest,
                error: WebResourceError,
            ) {
                if (request.isForMainFrame) {
                    showErrorPage()
                }
            }
        }

        loadUrl("https://appassets.androidplatform.net/assets/jane/index.html")
    }

    /** Handles Android back navigation: WebView history first, then app exit. */
    fun goBackIfPossible(): Boolean {
        return if (canGoBack()) {
            goBack()
            true
        } else {
            false
        }
    }

    private fun showErrorPage() {
        val html = """
            <html>
            <body style="background:transparent;color:#111b31;font-family:sans-serif;
              display:flex;align-items:center;justify-content:center;
              height:100vh;margin:0;text-align:center;">
              <div style="background:#fff;border-radius:40px;padding:48px 36px;">
                <h2 style="font-weight:700;margin:0 0 8px;">Jane</h2>
                <p style="opacity:.72;margin:0;">Could not load the assistant.</p>
              </div>
            </body>
            </html>
        """.trimIndent()
        loadDataWithBaseURL(null, html, "text/html", "utf-8", null)
    }
}
