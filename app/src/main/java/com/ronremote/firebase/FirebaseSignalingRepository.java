package com.ronremote.firebase;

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

/**
 * Firebase Realtime Database repository strictly for:
 * - Authenticated device registration & ownership verification
 * - Device availability & live global IPv6 address exchange
 * - Explicit user-consented connection requests & session metadata
 * - WebRTC SDP & IPv6 ICE candidate exchange (never relays media or control traffic)
 */
public class FirebaseSignalingRepository {

    public static class SessionRequest {
        public String sessionId;
        public String controllerDeviceId;
        public String controllerName;
        public String controllerIpv6;
        public int controllerPort;
        public String targetDeviceId;
        public String hostIpv6;
        public int hostPort;
        public String sessionToken;
        public String status; // PENDING, HOST_READY, APPROVED, WEBRTC_REQUESTED, REJECTED, EXPIRED, ENDED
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

    public interface WebRtcSignalingListener {
        void onRemoteSdpOffer(String sdp);
        void onRemoteSdpAnswer(String sdp);
        void onRemoteIceCandidate(IceCandidatePayload candidate);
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
        payload.put("ipv6Address", device.ipv6Address == null ? "" : device.ipv6Address);
        payload.put("ipv6Port", device.ipv6Port);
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

    public void updateDeviceIpv6(String deviceId, String ipv6Address, int port) {
        FirebaseUser user = FirebaseAuth.getInstance().getCurrentUser();
        if (user == null) {
            return;
        }
        DatabaseReference devRef = rootRef.child("users").child(user.getUid()).child("devices").child(deviceId);
        Map<String, Object> updates = new HashMap<>();
        updates.put("ipv6Address", ipv6Address == null ? "" : ipv6Address);
        updates.put("ipv6Port", port);
        updates.put("online", true);
        updates.put("lastSeen", System.currentTimeMillis());
        devRef.updateChildren(updates);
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

    public void createSessionRequest(SessionRequest request, Runnable onSent) {
        String uid = requireUid();
        rootRef.child("users").child(uid).child("sessions").child(request.sessionId)
                .setValue(request)
                .addOnSuccessListener(unused -> {
                    if (onSent != null) onSent.run();
                });
    }

    public void markSessionHostReady(String sessionId, String hostIpv6, int hostPort) {
        FirebaseUser user = FirebaseAuth.getInstance().getCurrentUser();
        if (user == null) return;
        Map<String, Object> updates = new HashMap<>();
        updates.put("status", "HOST_READY");
        updates.put("hostIpv6", hostIpv6 == null ? "" : hostIpv6);
        updates.put("hostPort", hostPort);
        rootRef.child("users").child(user.getUid()).child("sessions").child(sessionId)
                .updateChildren(updates);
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

    public void publishSdpOffer(String sessionId, String senderDeviceId, String sdp) {
        String uid = requireUid();
        DatabaseReference ref = rootRef.child("users").child(uid).child("signaling").child(sessionId);
        Map<String, Object> updates = new HashMap<>();
        updates.put("senderDeviceId", senderDeviceId);
        updates.put("sdpOffer", sdp);
        updates.put("updatedAt", System.currentTimeMillis());
        ref.updateChildren(updates);
    }

    public void publishSdpAnswer(String sessionId, String senderDeviceId, String sdp) {
        String uid = requireUid();
        DatabaseReference ref = rootRef.child("users").child(uid).child("signaling").child(sessionId);
        Map<String, Object> updates = new HashMap<>();
        updates.put("senderDeviceId", senderDeviceId);
        updates.put("sdpAnswer", sdp);
        updates.put("updatedAt", System.currentTimeMillis());
        ref.updateChildren(updates);
    }

    public void publishIceCandidate(String sessionId, IceCandidatePayload candidate) {
        // Hard guard: never publish relay candidates
        if (candidate.candidate != null && candidate.candidate.contains("typ relay")) {
            return;
        }
        String uid = requireUid();
        DatabaseReference ref = rootRef.child("users").child(uid).child("signaling").child(sessionId);
        ref.child("senderDeviceId").setValue(candidate.senderDeviceId);
        ref.child("updatedAt").setValue(System.currentTimeMillis());
        ref.child("iceCandidates").push().setValue(candidate);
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

            @Override public void onCancelled(@NonNull DatabaseError error) {}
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
        FirebaseUser user = FirebaseAuth.getInstance().getCurrentUser();
        if (user == null) return;
        rootRef.child("users").child(user.getUid()).child("signaling").child(sessionId).removeValue();
    }
}
