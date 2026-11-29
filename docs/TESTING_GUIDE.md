# RonRemote — Staged Verification & Testing Guide

Test RonRemote incrementally across 6 verifiable stages using two physical Android devices (Host + Controller).

## Stage 1 — Authentication & Device Ownership
1. Launch RonRemote on Device A and register a unique username (e.g., `ops_alpha`) + 8+ character password.
2. Attempt to register `ops_alpha` again on Device B; verify Firebase rejects duplicate username via `/usernames/ops_alpha` rule.
3. Sign in with `ops_alpha` on Device B. Confirm both devices appear in **Device List** with unique Android Keystore ECDSA SHA-256 fingerprints.

## Stage 2 — IPv6 Detection & Firewall Diagnostics
1. Verify **Dashboard** displays a Global Unicast IPv6 (`2000::/3`) on Wi-Fi or 4G/5G cellular.
2. Disable IPv6 on Wi-Fi (link-local `fe80::` only) and attempt a connection; confirm `ConnectionActivity` displays `LINK_LOCAL_ONLY` diagnostics and does **not** fall back to a relay.
3. Re-enable IPv6 on both devices. If an ISP stateful firewall blocks inbound TCP port `48620`, confirm `ISP_FIREWALL_OR_TIMEOUT` is reported clearly and test the **Attempt Direct WebRTC IPv6 ICE (No Relay)** button.
4. Toggle airplane mode briefly on Host to trigger a dynamic IPv6 prefix change; confirm `Ipv6AddressDetector` updates Firebase automatically.

## Stage 3 — Live H.264 Screen Streaming & ABR
1. Approve the incoming connection dialog on Host and grant the Android `MediaProjection` prompt.
2. Confirm the persistent **RonRemote Session Active** notification appears with a working **Disconnect** action.
3. Test all 4 presets in **Quality Settings**: Low (480p/15fps), Balanced (720p/30fps), High (1080p/30fps), Ultra (Device Max/60fps).
4. Rotate Host between portrait and landscape; confirm `ScreenCaptureService.onConfigurationChanged` reconfigures the `VirtualDisplay` and H.264 encoder smoothly.

## Stage 4 — AccessibilityService Remote Control
1. Enable **RonRemote Gesture Control** in Android Accessibility Settings on Host.
2. Verify tap, double tap, long press, swipe, drag mode, scroll up/down, Back, Home, Recents, and remote text entry on a focused EditText.
3. End the session and verify `RonRemoteAccessibilityService.setSessionAuthorized(false)` blocks any further gesture execution.

## Stage 5 — SAF File Manager & Two-Way Audio
1. In **File Manager**, tap **Approve Folder** (`ACTION_OPEN_DOCUMENT_TREE`) on Host and **Upload Files** (multi-select 2+ files) on Controller.
2. Verify real-time progress %, MB/s speed, Pause, Resume, Cancel, and Room `TransferHistoryDao` entries.
3. In **Audio Controls**, grant `RECORD_AUDIO`, start full-duplex voice, toggle Mute, adjust playback volume, and test explicit-consent clipboard offer.

## Stage 6 — Session Expiration & Audit Trail
1. In **Security Settings**, set Session Expiration to `5 min` and confirm transport closes automatically upon expiry (`SESSION_EXPIRED`).
2. Open **Session History** and verify latency, FPS, transferred MB, peer IPv6, and termination reason are persisted in Room SQLite.
