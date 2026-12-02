# Jane — Native Android App

Native Android wrapper for the existing **Jane** React assistant. The React
frontend (the single source of UI) is built with Vite and bundled into the APK,
then rendered inside an Android WebView. All speech recognition is native
(Android `SpeechRecognizer`); the browser `SpeechRecognition` API is **not**
used inside the app.

## Project layout

```
android/
├── settings.gradle.kts
├── build.gradle.kts
├── gradle.properties
├── gradlew / gradlew.bat          # wrapper scripts (JAR generated on first sync)
├── gradle/wrapper/gradle-wrapper.properties
├── app/
│   ├── build.gradle.kts
│   ├── proguard-rules.pro
│   └── src/main/
│       ├── AndroidManifest.xml
│       ├── assets/jennie/         # built React frontend (Vite output)
│       ├── java/com/jennie/assistant/
│       │   ├── MainActivity.kt            # entry point, lifecycle wiring
│       │   ├── webview/JaneWebView.kt   # WebView + WebViewAssetLoader
│       │   ├── webview/WebViewBridge.kt   # restricted JS <-> Kotlin bridge
│       │   ├── voice/SpeechRecognitionManager.kt
│       │   ├── voice/SpeechResult.kt
│       │   ├── voice/SpeechOutput.kt       # interface + Kokoro placeholder
│       │   ├── overlay/OverlayManager.kt   # floating orb
│       │   └── permissions/PermissionManager.kt
│       └── res/                   # themes, layouts, icons, drawables
```

## Requirements

- **Android Studio** (Ladybug or newer), or a shell with **JDK 17** and
  **Gradle 8.9+**.
- The React frontend is built with **Node 20+** (only needed to regenerate the
  bundled assets).

## Setup

1. **Open the project** in Android Studio (`File > Open…` → select the
   `android/` folder). Android Studio will generate the Gradle wrapper JAR on
   first sync.
2. If you're not using Android Studio, generate the wrapper once:
   ```bash
   cd android
   gradle wrapper
   ```
3. The bundled frontend assets are already committed under
   `app/src/main/assets/jennie/`. To rebuild them from the React source:
   ```bash
   # from the repository root
   npm ci
   npm run build
   rm -rf android/app/src/main/assets/jennie
   mkdir -p android/app/src/main/assets/jennie
   cp -r dist/* android/app/src/main/assets/jennie/
   ```

## Build

```bash
cd android
./gradlew assembleDebug        # debug APK
./gradlew assembleRelease      # release APK (minified)
```

The debug APK is written to
`app/build/outputs/apk/debug/app-debug.apk`.

> The Gradle wrapper JAR is a binary artifact and is **not** committed. CI
> (see `.github/workflows/android-build.yml`) uses the `setup-gradle` action
> and runs `gradle assembleDebug` directly, so it does not need the wrapper.

## Install

Connect a device/emulator with USB debugging enabled, then:

```bash
adb install -r app/build/outputs/apk/debug/app-debug.apk
```

Or open the project in Android Studio and press **Run**.

## Architecture & security

- **WebView** loads the frontend from bundled assets via `WebViewAssetLoader`
  (`https://appassets.androidplatform.net/...`), so the app works fully offline
  and loads no remote content.
- **Bridge** exposes exactly two methods to JS (`window.JaneAndroid.postMessage`
  and `window.JaneAndroid.getPlatform`). Commands are validated; unknown or
  malformed messages are ignored. Kotlin pushes events into React through
  `window.receiveFromAndroid` on the main thread.
- **Speech recognition** uses native `SpeechRecognizer`. The microphone is only
  activated after the user taps the orb (explicit interaction). Duplicate
  sessions are prevented by a lifecycle guard mirroring the frontend's
  idle → starting → active → stopping → idle flow.
- **Permissions**: `RECORD_AUDIO` is requested at runtime, on demand.
  `SYSTEM_ALERT_WINDOW` is requested explicitly through the system settings
  screen for the floating overlay. No permission is requested on launch.
- **Voice output**: a clean `SpeechOutput` interface is provided with a clearly
  separated placeholder. Kokoro TTS (voice `af_heart`) plugs in there later.
- **Overlay**: a lightweight native orb (not a second frontend) that can be
  dragged and tapped to open the app. Single instance enforced; removed on
  activity destroy. No AccessibilityService is used.

## Testing

Automated tests cover the frontend lifecycle and build (`npm test`,
`npm run typecheck`, `npm run build`). The following require a **physical
Android device** (or emulator with a microphone) and are not run in CI:

1. App launches and the React frontend renders.
2. Orb animations run; background is pure black.
3. WebView works offline with local assets (airplane mode).
4. JS can call `window.JaneAndroid.postMessage`; Kotlin events reach React.
5. Microphone permission prompt appears on first orb tap.
6. Native speech recognition returns transcripts (thinking → speaking → idle).
7. Duplicate recognition sessions are prevented (rapid taps).
8. Idle state never activates the microphone on launch.
9. Android back navigation: WebView history first, then app exit.
10. WebView recreation does not create duplicate recognition sessions.
11. Overlay permission flow, drag, and lifecycle.

## Completed features

- Native Android project (Kotlin, Gradle, Material 3, view binding).
- Existing React frontend built and bundled into the APK (offline, relative
  asset paths).
- Restricted JS ↔ Kotlin bridge with validation and main-thread JS execution.
- Native `SpeechRecognizer` integration with runtime permission flow, error
  handling, and duplicate-session prevention.
- Clean `SpeechOutput` interface + clearly separated Kokoro placeholder.
- Floating orb overlay architecture (permission flow, drag, single instance,
  config-change safe).
- GitHub Actions workflow that builds and uploads the debug APK.

## Remaining limitations

- **Kokoro TTS is not yet integrated** — `PlaceholderSpeechOutput` is a stub.
  The interface is ready; wire `af_heart` into `speak()`.
- **No physical-device tests have been run** in this environment; see the
  device-test list above.
- The Gradle wrapper JAR is not committed (binary); generate it on first sync.
- The overlay is a native indicator; embedding the full React orb in the
  overlay is future work.
