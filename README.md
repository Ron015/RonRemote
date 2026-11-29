# RonRemote — Native Android Java Remote Control

Android-to-Android remote-control application written strictly in **Java** with **native Android XML layouts**, **AppCompat**, **Room SQLite**, **MediaProjection H.264**, **AccessibilityService**, **Storage Access Framework**, **two-way PCM audio**, **direct encrypted IPv6 + WebRTC IPv6 ICE** (zero silent relays), and **Firebase** discovery.

- **Minimum SDK**: Android 6.0 (API 23)
- **Target SDK**: Android 15 (API 35)
- **No Kotlin · No Jetpack Compose · No Material 3**

## Automated APK Build & Release (GitHub Actions)

Every push to `main` compiles `RonRemote-debug.apk` and `RonRemote-release-unsigned.apk` via `.github/workflows/android-apk-release.yml`. Pushing a version tag (e.g., `v1.0.0`) or running **Actions → Build & Release RonRemote APK → Run workflow** publishes a GitHub Release with attached APKs and `SHA256SUMS.txt`.

### Optional GitHub Repository Secrets
Add these under **Settings → Secrets and variables → Actions** for production builds:

| Secret Name | Purpose |
| :--- | :--- |
| `GOOGLE_SERVICES_JSON_BASE64` | Base64-encoded real `app/google-services.json` from Firebase Console |
| `KEYSTORE_BASE64` | Base64-encoded `.jks` signing keystore for signed release APKs |
| `KEYSTORE_PASSWORD` | Keystore password |
| `KEY_ALIAS` | Key alias inside the `.jks` keystore |
| `KEY_PASSWORD` | Key password |

### Quick Publish to GitHub
```bash
chmod +x scripts/push-to-github.sh
./scripts/push-to-github.sh RonRemote --public
```

### Local Build
```bash
cp app/google-services.json.template app/google-services.json # replace with real Firebase config
gradle assembleDebug assembleRelease
```

See `docs/FIREBASE_SETUP.md`, `docs/BUILD_AND_INSTALL.md`, and `docs/TESTING_GUIDE.md` for full setup and staged verification steps.
