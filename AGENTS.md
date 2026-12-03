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
- Wake-word detection ("Hey Nova") is native: the `wakeword/` package (AudioRecord → log-mel 96 bins → 16-frame window → ONNX classifier via `com.microsoft.onnxruntime:onnxruntime-android:1.20.0`). Model at `assets/models/hey_nova.onnx`. Runs in `WakeWordService` (foreground service, microphone type); opt-in via bridge `setWakeWordEnabled` (persisted). Detection triggers the existing speech flow and resumes on speech idle.
- The ONNX classifier input is `[1,16,96]` (frames × mel bins). Feature-extraction params (n_fft=2048, hop=1024 → 16 frames ≈ 1.02 s, n_mels=96, 50–8000 Hz) are best-match OpenWakeWord defaults; tune `WakeWordDetector.N_FFT`/`HOP_SAMPLES`/`MelFilterbank` and the threshold if detection accuracy needs adjusting on a real device. Confidence is logged to logcat (tag `JaneWakeWord`) at ≥0.15 for diagnostics.
- During the confidence-debug phase the launcher shows the overlay visibly (MainActivity `startWakeMode` uses `overlayManager.show()` with no hidden flag) and the live confidence is streamed to the UI via the `wakeWordConfidence` event (shown in OverlayWidget). Restore hidden-until-trigger once detection is verified.
- Inference diagnostics: `WakeWordModel.predict()` now throws on unreadable/NaN output (no silent 0). Service runs a `selfTest()` (zero input → expected ~0.004) at start and reports it in the `wakeWordStatus` event; the `wakeWordConfidence` event carries feature mean/min/max. OverlayWidget shows self-test, feature stats, and any inference error. NOTE (verified in Python): the Hey Nova model outputs ~0.98 for essentially all non-zero inputs including silence, so it is degenerate with the current log-mel features — it will not reject non-keyword audio.
- Android build is CI-only (no local JDK/Gradle), so Kotlin changes are verified by review, not compilation.
