# Project Notes — Jane

## Run / verify
- Dev: `npm run dev` (serves on http://127.0.0.1:5173/).
- Typecheck: `npm run typecheck` · Build: `npm run build` · Tests: `npm test` (node:test; compiles src to tests/.build and runs tests/lifecycle.test.mjs against a mocked SpeechRecognition).
- `check_preview` must use the dev-server URL, never the local `index.html` path (MIME error).

## Pitfalls
- If the Vite dev server won't restart with "Found another Vite dev process", the lock in `node_modules/.vite/lock/` is stale — delete that directory and retry `start_dev_server`.
- Speech recognition is browser-only; Android bridge is a no-op without `window.JaneAndroid`. The internal recognition lifecycle (`idle→starting→active→stopping→idle`) is separate from the three UI states.

## Android app (android/)
- Native Kotlin app wrapping the same React frontend. Build: `npm run build` then copy `dist/*` → `android/app/src/main/assets/jane/` (Vite `base: './'` is required for WebView relative paths).
- Android build runs in CI (`.github/workflows/android-build.yml`) via `gradle assembleDebug`; no local JDK/Gradle needed. The Gradle wrapper JAR is a binary and is intentionally not committed — generate with `gradle wrapper` or Android Studio sync.
- Repo is pushed to `github.com/kannupedia456/Jane` (branch `main`); CI pushes produce the `jane-debug-apk` artifact (debug APK).
- Frontend bridge contract: JS → native via `window.JaneAndroid.postMessage(json)`; native → React via `window.receiveFromAndroid(json)` (installed by `installNativeEventHook` in `src/main.tsx`). Native mode activates only when `window.JaneAndroid` exists; browser mock mode and tests are unaffected.
- Speech recognition is native (`SpeechRecognizer`); the frontend's `startListening`/`stopListening` delegate to the bridge when `isAndroidBridgeAvailable()`. Native transcript events drive the frontend's thinking→speaking→listening UI transition.
- Wake-word detection ("Hey Nova") is native and follows the full OpenWakeWord pipeline. The `wakeword/` package runs **three** ONNX models via `com.microsoft.onnxruntime:onnxruntime-android:1.20.0`: `melspectrogram.onnx` (STFT kernel=512, stride=160, 32 mels; input `[1,N]` int16-as-float32 samples → `[time,32]`, transform `spec/10+2`), `embedding_model.onnx` (Google speech_embedding CNN; `[1,76,32,1]` → `[1,96]` embedding), and `hey_nova.onnx` (classifier; `[1,16,96]` embeddings → sigmoid). The classifier input is **16×96-dim embeddings**, NOT raw log-mel.
- Streaming state machine (mirrors `openwakeword/utils.py::_streaming_features`): `AudioCapture` (16 kHz int16) → 1280-sample (80 ms) chunks with 480-sample overlap → melspectrogram → one 96-dim embedding per chunk from the trailing 76-frame mel window → feature buffer → last 16 embeddings → classifier. `WakeWordDetector` holds the constants (`CHUNK_SAMPLES=1280`, `MEL_OVERLAP_SAMPLES=480`, `MEL_FRAMES_PER_CHUNK=8`, `WINDOW_FRAMES=76`).
- During the confidence-debug phase the launcher shows the overlay visibly (MainActivity `startWakeMode` uses `overlayManager.show()` with no hidden flag) and the live confidence is streamed to the UI via the `wakeWordConfidence` event (shown in OverlayWidget). Restore hidden-until-trigger once detection is verified.
- Inference diagnostics: `WakeWordModel.predict()` throws on unreadable/NaN output (no silent 0). Service runs a `selfTest()` (zero-embedding input → expected ~0.004) at start and reports it in `wakeWordStatus`; `wakeWordConfidence` carries feature/mel/embedding mean-min-max stats. OverlayWidget shows self-test, mel/emb/feat stats, and any inference error.
- Verification status: the streaming logic and melspectrogram forward were validated in numpy (`tmp/ref_streaming.py`, `tmp/ref_mel.py`); the embedding CNN and end-to-end "Hey Nova" detection still require on-device APK testing (no local onnxruntime and no real "Hey Nova" recordings available).
- Android build is CI-only (no local JDK/Gradle), so Kotlin changes are verified by review, not compilation.
- Crash-hardening: the wake-word audio thread must never let an exception escape (uncaught background-thread exceptions crash the whole process) — `AudioCapture`'s capture loop and `WakeWordDetector.onSamples` both wrap processing in try/catch. `WebViewBridge.sendEvent` guards against a destroyed WebView (`isDestroyed` + try/catch); `OverlayManager.remove()` detaches wake-word listeners BEFORE destroying the WebView to avoid in-flight confidence events hitting a destroyed view. `WakeWordService` throttles confidence/RMS UI events to ~10x/sec (100 ms) to avoid flooding the WebView main thread, and wraps all `startForegroundService` calls (Android 12+ `ForegroundServiceStartNotAllowedException`).
