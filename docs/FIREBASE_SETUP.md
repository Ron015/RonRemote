# RonRemote — Firebase Configuration Instructions

Firebase is used strictly for **Authentication**, **Device Discovery**, **IPv6 Address Exchange**, **Session Requests**, and **WebRTC SDP/ICE Signaling**. No screen media, audio, or file payload passes through Firebase.

## 1. Create a Firebase Project
1. Open the [Firebase Console](https://console.firebase.google.com/) and create a new project (e.g., `ronremote-prod`).
2. Add an Android app with package name **`com.ronremote`**.
3. Obtain your debug/release SHA-1 signing certificate:
   ```bash
   keytool -list -v -keystore ~/.android/debug.keystore -alias androiddebugkey -storepass android -keypass android
   ```
4. Download `google-services.json` and place it at:
   `RonRemote/app/google-services.json` (replacing `google-services.json.template`).

## 2. Enable Firebase Authentication
1. Navigate to **Build → Authentication → Sign-in method**.
2. Enable **Email/Password**.
   - `AuthRepository.java` deterministically maps unique usernames (`^[a-z0-9_]{3,24}$`) to `<username>@users.ronremote.app` and reserves `/usernames/<username>` atomically so two users can never claim the same username.

## 3. Provision Firebase Realtime Database
1. Navigate to **Build → Realtime Database → Create Database**.
2. Select a region closest to your devices and start in **Locked mode**.
3. Deploy the provided security rules from `firebase/database.rules.json`:
   ```bash
   firebase login
   firebase use <your-project-id>
   firebase deploy --only database
   ```
   Or paste `firebase/database.rules.json` directly into the Firebase Console **Rules** tab.

## 4. Security Rules Guarantees
- Root `.read` and `.write` are `false`.
- `/usernames/$username` enforces one-time atomic registration (`!data.exists() && newData.val() === auth.uid`).
- `/users/$uid/**` restricts all device IPv6 records, session tokens, and SDP/ICE signaling strictly to the authenticated owner (`auth.uid === $uid`).
- `/users/$uid/sessions/$sessionId` caps session expiration TTL to a maximum of 4 hours (`14400000 ms`).
- `/users/$uid/signaling/$sessionId/iceCandidates` explicitly rejects any candidate string containing `typ relay`, guaranteeing zero silent relay fallback.
