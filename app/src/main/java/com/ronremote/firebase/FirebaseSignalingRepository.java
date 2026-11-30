package com.ronremote.firebase;

import android.os.Handler;
import android.os.Looper;

import androidx.annotation.NonNull;

import com.google.firebase.auth.FirebaseAuth;
import com.google.firebase.auth.FirebaseUser;
import com.google.firebase.database.ChildEventListener;
import com.google.firebase.database.DataSnapshot;
import com.google.firebase.database.DatabaseError;
import com.google.firebase.database.DatabaseReference;
import com.google.firebase.database.FirebaseDatabase;
import com.google.firebase.database.ServerValue;
import com.google.firebase.database.ValueEventListener;
import com.ronremote.device_management.DeviceEntity;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Firebase Realtime Database repository handling:
 * - Authenticated device registration & ownership presence
 * - Session tokens, Keystore identity fingerprints, and mutual HMAC auth credentials exchange
 * - WebRTC ICE server credentials (STUN/TURN config from Firebase webrtcConfig/iceServers)
 * - WebRTC SDP Offer/Answer and ICE candidate signaling
 */
public class FirebaseSignalingRepository {

    public static class IceServerCredential {
        public String url;
        public String username;
        public String credential;

        public IceServerCredential() {}

        public IceServerCredential(String url, String username, String credential) {
            this.url = url;
            this.username = username;
            this.credential = credential;
        }
    }

    public static class SessionRequest {
        public String sessionId;
        public String controllerDeviceId;
        public String controllerName;
        public String controllerFingerprint;
        public String controllerNonce;
        public String controllerAuthMac;
        public String targetDeviceId;
        public String hostFingerprint;
        public String hostNonce;
        public String hostAuthMac;
        public String sessionToken;
        public String status; // PENDING, HOST_READY, APPROVED, WEBRTC_RETRY, REJECTED, EXPIRED, ENDED
        public long createdAt;
        public long expiresAt;

        public SessionRequest() {}
    }

    public static class IceCandidatePayload {
        public String sdpMid;
        public int sdpMLineIndex;
        public String candidate;
        public String senderDeviceId;

        public IceCandidatePayload() {}

        public IceCandidatePayload(String sdpMid, int sdpMLineIndex, String candidate, String senderDeviceId) {
            this.sdpMid = sdpMid;
            this.sdpMLineIndex = sdpMLineIndex;
            this.candidate = candidate;
            this.senderDeviceId = senderDeviceId;
        }
    }

    public interface DevicesListener {
        void onDevicesUpdated(List<DeviceEntity> devices);
        void onError(String message);
    }

    public interface SessionRequestListener {
        void onIncomingRequest(SessionRequest request);
        void onRequestStatusChanged(SessionRequest request);
    }

    public interface SingleSessionListener {
        void onSessionUpdated(SessionRequest request);
    }

    public interface IceCredentialsCallback {
        void onLoaded(List<IceServerCredential> credentials);
    }

    public interface WebRtcSignalingListener {
        void onRemoteSdpOffer(String sdp);
        void onRemoteSdpAnswer(String sdp);
        void onRemoteIceCandidate(IceCandidatePayload candidate);
        default void onSignalingError(String error) {}
    }

    public interface SignalingErrorCallback {
        void onError(String message);
    }

    private final DatabaseReference rootRef;

    public FirebaseSignalingRepository() {
        this.rootRef = FirebaseDatabase.getInstance().getReference();
    }

    private String requireUid() {
        FirebaseUser user = FirebaseAuth.getInstance().getCurrentUser();
        if (user == null) {
            throw new IllegalStateException("User must be authenticated before signaling.");
        }
        return user.getUid();
    }

    public void publishLocalDevice(DeviceEntity device, Runnable onComplete) {
        String uid = requireUid();
        DatabaseReference devRef = rootRef.child("users").child(uid).child("devices").child(device.deviceId);
        Map<String, Object> payload = new HashMap<>();
        payload.put("deviceId", device.deviceId);
        payload.put("ownerUid", uid);
        payload.put("deviceName", device.deviceName);
        payload.put("modelName", device.modelName);
        payload.put("androidApiLevel", device.androidApiLevel);
        payload.put("publicKeyFingerprint", device.publicKeyFingerprint);
        payload.put("authorized", true);
        payload.put("online", true);
        payload.put("lastSeen", System.currentTimeMillis());

        devRef.setValue(payload).addOnCompleteListener(task -> {
            devRef.child("online").onDisconnect().setValue(false);
            devRef.child("lastSeen").onDisconnect().setValue(ServerValue.TIMESTAMP);
            if (onComplete != null) {
                onComplete.run();
            }
        });
    }

    public ValueEventListener observeDevices(DevicesListener listener) {
        String uid = requireUid();
        DatabaseReference devicesRef = rootRef.child("users").child(uid).child("devices");
        ValueEventListener eventListener = new ValueEventListener() {
            @Override
            public void onDataChange(@NonNull DataSnapshot snapshot) {
                List<DeviceEntity> list = new ArrayList<>();
                for (DataSnapshot child : snapshot.getChildren()) {
                    DeviceEntity dev = child.getValue(DeviceEntity.class);
                    if (dev != null && uid.equals(dev.ownerUid)) {
                        list.add(dev);
                    }
                }
                listener.onDevicesUpdated(list);
            }

            @Override
            public void onCancelled(@NonNull DatabaseError error) {
                listener.onError(error.getMessage());
            }
        };
        devicesRef.addValueEventListener(eventListener);
        return eventListener;
    }

    public void removeDevicesListener(ValueEventListener listener) {
        FirebaseUser user = FirebaseAuth.getInstance().getCurrentUser();
        if (user != null && listener != null) {
            rootRef.child("users").child(user.getUid()).child("devices").removeEventListener(listener);
        }
    }

    /**
     * Fetches optional user-configured WebRTC STUN/TURN ICE server credentials from Firebase
     * with a strict 2-second timeout fallback so WebRTC setup can never hang waiting for config.
     */
    public void fetchIceServerCredentials(IceCredentialsCallback callback) {
        FirebaseUser user = FirebaseAuth.getInstance().getCurrentUser();
        if (user == null) {
            callback.onLoaded(new ArrayList<>());
            return;
        }
        final AtomicBoolean completed = new AtomicBoolean(false);
        final Handler timeoutHandler = new Handler(Looper.getMainLooper());
        final Runnable timeoutTask = () -> {
            if (completed.compareAndSet(false, true)) {
                callback.onLoaded(new ArrayList<>());
            }
        };
        timeoutHandler.postDelayed(timeoutTask, 2_000L);

        rootRef.child("users").child(user.getUid()).child("webrtcConfig").child("iceServers")
                .addListenerForSingleValueEvent(new ValueEventListener() {
                    @Override
                    public void onDataChange(@NonNull DataSnapshot snapshot) {
                        timeoutHandler.removeCallbacks(timeoutTask);
                        if (completed.compareAndSet(false, true)) {
                            callback.onLoaded(parseIceCredentials(snapshot));
                        }
                    }

                    @Override
                    public void onCancelled(@NonNull DatabaseError error) {
                        timeoutHandler.removeCallbacks(timeoutTask);
                        if (completed.compareAndSet(false, true)) {
                            callback.onLoaded(new ArrayList<>());
                        }
                    }
                });
    }

    private List<IceServerCredential> parseIceCredentials(DataSnapshot snapshot) {
        List<IceServerCredential> list = new ArrayList<>();
        if (snapshot == null || !snapshot.exists()) return list;
        for (DataSnapshot child : snapshot.getChildren()) {
            IceServerCredential cred = child.getValue(IceServerCredential.class);
            if (cred != null && cred.url != null && !cred.url.trim().isEmpty()) {
                list.add(cred);
            }
        }
        return list;
    }

    /**
     * Saves user-configured STUN/TURN ICE server credentials to Firebase Realtime Database
     * under users/$uid/webrtcConfig/iceServers so all devices on the account share them.
     */
    public void saveIceServerCredentials(
            List<IceServerCredential> credentials,
            Runnable onSuccess,
            Runnable onError
    ) {
        FirebaseUser user = FirebaseAuth.getInstance().getCurrentUser();
        if (user == null) {
            if (onError != null) onError.run();
            return;
        }
        DatabaseReference ref = rootRef.child("users").child(user.getUid())
                .child("webrtcConfig").child("iceServers");
        if (credentials == null || credentials.isEmpty()) {
            ref.removeValue()
                    .addOnSuccessListener(unused -> {
                        if (onSuccess != null) onSuccess.run();
                    })
                    .addOnFailureListener(e -> {
                        if (onError != null) onError.run();
                    });
            return;
        }
        ref.setValue(credentials)
                .addOnSuccessListener(unused -> {
                    if (onSuccess != null) onSuccess.run();
                })
                .addOnFailureListener(e -> {
                    if (onError != null) onError.run();
                });
    }

    public void createSessionRequest(SessionRequest request, Runnable onSent) {
        String uid = requireUid();
        rootRef.child("users").child(uid).child("sessions").child(request.sessionId)
                .setValue(request)
                .addOnSuccessListener(unused -> {
                    if (onSent != null) onSent.run();
                });
    }

    /**
     * Host publishes its cryptographic peer authentication credentials (fingerprint, nonce, HMAC proof)
     * and marks the session HOST_READY so the Controller can verify Host identity and initiate WebRTC.
     */
    public void markSessionHostReady(
            String sessionId,
            String hostFingerprint,
            String hostNonce,
            String hostAuthMac
    ) {
        FirebaseUser user = FirebaseAuth.getInstance().getCurrentUser();
        if (user == null) return;
        Map<String, Object> updates = new HashMap<>();
        updates.put("status", "HOST_READY");
        updates.put("hostFingerprint", hostFingerprint == null ? "" : hostFingerprint);
        updates.put("hostNonce", hostNonce == null ? "" : hostNonce);
        updates.put("hostAuthMac", hostAuthMac == null ? "" : hostAuthMac);
        rootRef.child("users").child(user.getUid()).child("sessions").child(sessionId)
                .updateChildren(updates);
    }

    /**
     * Controller publishes its mutual HMAC authentication proof bound to the Host's nonce.
     */
    public void publishControllerAuthProof(String sessionId, String controllerAuthMac) {
        FirebaseUser user = FirebaseAuth.getInstance().getCurrentUser();
        if (user == null) return;
        rootRef.child("users").child(user.getUid()).child("sessions").child(sessionId)
                .child("controllerAuthMac").setValue(controllerAuthMac);
    }

    public void updateSessionStatus(String sessionId, String status) {
        FirebaseUser user = FirebaseAuth.getInstance().getCurrentUser();
        if (user == null) return;
        rootRef.child("users").child(user.getUid()).child("sessions").child(sessionId)
                .child("status").setValue(status);
    }

    public ValueEventListener observeSession(String sessionId, SingleSessionListener listener) {
        String uid = requireUid();
        DatabaseReference sessionRef = rootRef.child("users").child(uid).child("sessions").child(sessionId);
        ValueEventListener eventListener = new ValueEventListener() {
            @Override
            public void onDataChange(@NonNull DataSnapshot snapshot) {
                SessionRequest req = snapshot.getValue(SessionRequest.class);
                if (req != null) {
                    listener.onSessionUpdated(req);
                }
            }

            @Override
            public void onCancelled(@NonNull DatabaseError error) {}
        };
        sessionRef.addValueEventListener(eventListener);
        return eventListener;
    }

    public void removeSessionListener(String sessionId, ValueEventListener listener) {
        FirebaseUser user = FirebaseAuth.getInstance().getCurrentUser();
        if (user != null && sessionId != null && listener != null) {
            rootRef.child("users").child(user.getUid()).child("sessions").child(sessionId)
                    .removeEventListener(listener);
        }
    }

    public ChildEventListener listenForSessionRequests(String localDeviceId, SessionRequestListener listener) {
        String uid = requireUid();
        DatabaseReference sessionsRef = rootRef.child("users").child(uid).child("sessions");
        ChildEventListener childListener = new ChildEventListener() {
            @Override
            public void onChildAdded(@NonNull DataSnapshot snapshot, String previousChildName) {
                SessionRequest req = snapshot.getValue(SessionRequest.class);
                if (req == null) return;
                long now = System.currentTimeMillis();
                if (now > req.expiresAt || (now - req.createdAt) > 90_000L) return;
                if (localDeviceId.equals(req.targetDeviceId) && "PENDING".equals(req.status)) {
                    listener.onIncomingRequest(req);
                }
            }

            @Override
            public void onChildChanged(@NonNull DataSnapshot snapshot, String previousChildName) {
                SessionRequest req = snapshot.getValue(SessionRequest.class);
                if (req != null) {
                    listener.onRequestStatusChanged(req);
                }
            }

            @Override public void onChildRemoved(@NonNull DataSnapshot snapshot) {}
            @Override public void onChildMoved(@NonNull DataSnapshot snapshot, String previousChildName) {}
            @Override public void onCancelled(@NonNull DatabaseError error) {}
        };
        sessionsRef.addChildEventListener(childListener);
        return childListener;
    }

    public void removeSessionRequestsListener(ChildEventListener listener) {
        FirebaseUser user = FirebaseAuth.getInstance().getCurrentUser();
        if (user != null && listener != null) {
            rootRef.child("users").child(user.getUid()).child("sessions").removeEventListener(listener);
        }
    }

    public void publishSdpOffer(
            String sessionId,
            String senderDeviceId,
            String sdp,
            Runnable onSuccess,
            SignalingErrorCallback onError
    ) {
        String uid = requireUid();
        DatabaseReference ref = rootRef.child("users").child(uid).child("signaling").child(sessionId);
        Map<String, Object> updates = new HashMap<>();
        updates.put("senderDeviceId", senderDeviceId);
        updates.put("sdpOffer", sdp);
        updates.put("updatedAt", System.currentTimeMillis());
        ref.updateChildren(updates)
                .addOnSuccessListener(unused -> {
                    if (onSuccess != null) onSuccess.run();
                })
                .addOnFailureListener(e -> {
                    if (onError != null) onError.onError("Firebase rejected SDP Offer: " + e.getMessage());
                });
    }

    public void publishSdpAnswer(
            String sessionId,
            String senderDeviceId,
            String sdp,
            Runnable onSuccess,
            SignalingErrorCallback onError
    ) {
        String uid = requireUid();
        DatabaseReference ref = rootRef.child("users").child(uid).child("signaling").child(sessionId);
        Map<String, Object> updates = new HashMap<>();
        updates.put("senderDeviceId", senderDeviceId);
        updates.put("sdpAnswer", sdp);
        updates.put("updatedAt", System.currentTimeMillis());
        ref.updateChildren(updates)
                .addOnSuccessListener(unused -> {
                    if (onSuccess != null) onSuccess.run();
                })
                .addOnFailureListener(e -> {
                    if (onError != null) onError.onError("Firebase rejected SDP Answer: " + e.getMessage());
                });
    }

    /**
     * Publishes an ICE candidate atomically alongside senderDeviceId & updatedAt so Firebase
     * Realtime Database validation rules always pass even if ICE fires before SDP completes.
     */
    public void publishIceCandidate(
            String sessionId,
            IceCandidatePayload candidate,
            SignalingErrorCallback onError
    ) {
        if (candidate == null || candidate.candidate == null) {
            return;
        }
        String uid = requireUid();
        DatabaseReference ref = rootRef.child("users").child(uid).child("signaling").child(sessionId);
        String candKey = ref.child("iceCandidates").push().getKey();
        if (candKey == null) {
            return;
        }
        if (candidate.sdpMid == null) {
            candidate.sdpMid = "0";
        }
        Map<String, Object> updates = new HashMap<>();
        updates.put("senderDeviceId", candidate.senderDeviceId);
        updates.put("updatedAt", System.currentTimeMillis());
        updates.put("iceCandidates/" + candKey, candidate);
        ref.updateChildren(updates)
                .addOnFailureListener(e -> {
                    if (onError != null) onError.onError("Firebase rejected ICE candidate: " + e.getMessage());
                });
    }

    public ValueEventListener observeWebRtcSignaling(
            String sessionId,
            String localDeviceId,
            WebRtcSignalingListener listener
    ) {
        String uid = requireUid();
        DatabaseReference ref = rootRef.child("users").child(uid).child("signaling").child(sessionId);
        ValueEventListener valueListener = new ValueEventListener() {
            private String lastOffer;
            private String lastAnswer;
            private final List<String> seenCandidateKeys = new ArrayList<>();

            @Override
            public void onDataChange(@NonNull DataSnapshot snapshot) {
                String offer = snapshot.child("sdpOffer").getValue(String.class);
                if (offer != null && !offer.equals(lastOffer)) {
                    lastOffer = offer;
                    listener.onRemoteSdpOffer(offer);
                }
                String answer = snapshot.child("sdpAnswer").getValue(String.class);
                if (answer != null && !answer.equals(lastAnswer)) {
                    lastAnswer = answer;
                    listener.onRemoteSdpAnswer(answer);
                }
                for (DataSnapshot candSnap : snapshot.child("iceCandidates").getChildren()) {
                    String key = candSnap.getKey();
                    if (key == null || seenCandidateKeys.contains(key)) continue;
                    seenCandidateKeys.add(key);
                    IceCandidatePayload payload = candSnap.getValue(IceCandidatePayload.class);
                    if (payload != null && !localDeviceId.equals(payload.senderDeviceId)) {
                        listener.onRemoteIceCandidate(payload);
                    }
                }
            }

            @Override
            public void onCancelled(@NonNull DatabaseError error) {
                listener.onSignalingError("Firebase signaling read error: " + error.getMessage());
            }
        };
        ref.addValueEventListener(valueListener);
        return valueListener;
    }

    public void removeWebRtcSignalingListener(String sessionId, ValueEventListener listener) {
        FirebaseUser user = FirebaseAuth.getInstance().getCurrentUser();
        if (user != null && sessionId != null && listener != null) {
            rootRef.child("users").child(user.getUid()).child("signaling").child(sessionId)
                    .removeEventListener(listener);
        }
    }

    public void clearSessionSignaling(String sessionId) {
        clearSessionSignaling(sessionId, null);
    }

    public void clearSessionSignaling(String sessionId, Runnable onComplete) {
        FirebaseUser user = FirebaseAuth.getInstance().getCurrentUser();
        if (user == null) {
            if (onComplete != null) onComplete.run();
            return;
        }
        rootRef.child("users").child(user.getUid()).child("signaling").child(sessionId)
                .removeValue()
                .addOnCompleteListener(task -> {
                    if (onComplete != null) onComplete.run();
                });
    }
}
