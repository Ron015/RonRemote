# ProGuard / R8 rules for RonRemote

# Keep WebRTC native JNI bindings
-keep class org.webrtc.** { *; }
-dontwarn org.webrtc.**

# Keep Room entities & DAOs
-keep class com.ronremote.device_management.** { *; }
-keep class * extends androidx.room.RoomDatabase

# Keep Firebase POJOs for Realtime Database serialization
-keep class com.ronremote.authentication.UserProfile { *; }
-keep class com.ronremote.firebase.FirebaseSignalingRepository$* { *; }

# Keep remote input protocol DTOs
-keep class com.ronremote.remote_input.RemoteInputEvent { *; }
