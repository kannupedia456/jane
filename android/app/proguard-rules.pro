# Keep the restricted JavaScript bridge methods so they survive minification.
# Only the @JavascriptInterface-annotated methods are ever exposed to JS.
-keepclassmembers class com.jane.assistant.webview.WebViewBridge {
    @android.webkit.JavascriptInterface <methods>;
}

# WebViewAssetLoader is provided by androidx.webkit; keep its API.
-keep class androidx.webkit.** { *; }

# ONNX Runtime: keep the full Java API and its JNI entry points.
-keep class ai.onnxruntime.** { *; }
-keepclassmembers class ai.onnxruntime.** { *; }
-dontwarn ai.onnxruntime.**
