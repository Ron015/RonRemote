# RonRemote — Build, Installation & Android API 23–35 Compatibility Guide

## 1. Prerequisites
- **Android Studio**: Ladybug (2024.2.1) or newer.
- **JDK**: Java 17 (bundled with Android Studio).
- **Android SDK Platforms**: API 35 (`compileSdk 35`, `targetSdk 35`) with Build-Tools `35.0.0`.
- **Strict Compliance**: Zero Kotlin plugins, zero Jetpack Compose, zero Material 3. All source files are Java (`com.ronremote.*`) and XML (`res/layout/*.xml`).

## 2. Build & Install Steps
1. Unzip `RonRemote-AndroidStudio.zip` and open the `RonRemote/` folder in Android Studio.
2. Add your real `google-services.json` into `RonRemote/app/google-services.json`.
3. Run Gradle sync and build a debug APK:
   ```bash
   ./gradlew assembleDebug
   ```
4. Install on two Android devices (Android 6.0 / API 23 or newer) via ADB:
   ```bash
   adb -s <DEVICE_A_SERIAL> install -r app/build/outputs/apk/debug/app-debug.apk
   adb -s <DEVICE_B_SERIAL> install -r app/build/outputs/apk/debug/app-debug.apk
   ```

## 3. Android 6.0 (API 23) → Android 15 (API 35) Platform Limitations & Handling
| Android API | Subsystem | Handling in RonRemote |
| :--- | :--- | :--- |
| **API 23 (Android 6.0)** | `AccessibilityService` | `dispatchGesture` was introduced in API 24. `RonRemoteAccessibilityService` automatically falls back to `AccessibilityNodeInfo` `ACTION_CLICK` / `ACTION_LONG_CLICK` / `ACTION_SCROLL_*` and global nav (`BACK`/`HOME`/`RECENTS`). |
| **API 24+ (Android 7.0+)** | `AccessibilityService` | Full arbitrary coordinate gestures via `GestureDescription.Builder` (tap, double tap, long press, swipe, scroll, drag). |
| **API 26+ (Android 8.0+)** | Notifications & Services | `CompatUtils.startForegroundServiceCompat` + high-importance `NotificationChannel` in `RonRemoteApplication`. |
| **API 29+ (Android 10+)** | Foreground Service & Scoped Storage | Declares `foregroundServiceType="mediaProjection\|microphone\|dataSync"`. File manager strictly uses Storage Access Framework (`ACTION_OPEN_DOCUMENT_TREE` + `DocumentFile`). |
| **API 33+ (Android 13+)** | Runtime Notifications | Prompts for `POST_NOTIFICATIONS` at runtime before active-session notification display. |
| **API 34+ (Android 14+)** | `MediaProjection` | Registers mandatory `MediaProjection.Callback`, requests fresh user consent per session (single-use tokens), and passes typed foreground service bitmasks. |
| **Android Security Policy** | Secure Flag (`FLAG_SECURE`) | Android OS intentionally blacks out banking/DRM `FLAG_SECURE` windows during `MediaProjection`. No bypass is attempted. |
