package com.ronremote.session_management;

import android.content.Context;
import android.content.SharedPreferences;

import com.google.firebase.database.ValueEventListener;
import com.ronremote.RonRemoteApplication;
import com.ronremote.accessibility.RonRemoteAccessibilityService;
import com.ronremote.audio_communication.AudioCommunicationManager;
import com.ronremote.device_management.DeviceEntity;
import com.ronremote.device_management.DeviceRepository;
import com.ronremote.device_management.SessionHistoryEntity;
import com.ronremote.file_transfer.FileTransferManager;
import com.ronremote.firebase.FirebaseSignalingRepository;
import com.ronremote.ipv6_network.Ipv6AddressDetector;
import com.ronremote.ipv6_network.Ipv6DirectTransport;
import com.ronremote.ipv6_network.WebRtcIpv6Manager;
import com.ronremote.remote_input.RemoteInputEvent;
import com.ronremote.security.KeystoreManager;
import com.ronremote.video_encoder.H264VideoEncoder;
import com.ronremote.video_encoder.QualityPreset;

import org.webrtc.PeerConnection;

import java.nio.ByteBuffer;
import java.util.Collections;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Central coordinator for RonRemote remote-control sessions.
 * Uses Firebase Realtime Database for signaling + WebRTC PeerConnection DataChannel across
 * ALL IP networks (IPv4 Wi-Fi, 4G/5G, IPv6 — no IPv6 requirement!), with transparent SCTP
 * message chunking/reassembly for large H.264 keyframes & file transfers, auto-approval
 * policy, background keep-alive coordination, and SPS/PPS keyframe sync.
 */
public class SessionManager {

    private static final String PREFS_SETTINGS = "ronremote_session_settings";
    private static final byte CONTROL_REQUEST_KEYFRAME = 0x01;
    private static final byte CHUNK_MAGIC = 0x52; // 'R'
    private static final int MAX_DC_CHUNK_PAYLOAD = 14 * 1024; // 14 KB safe SCTP payload
    private static final long MAX_DC_BUFFER_BYTES = 2 * 1024 * 1024L;
    private static volatile SessionManager INSTANCE;

    public interface SessionObserver {
        void onStateChanged(String stateLabel, String detail);
        void onVideoFrameReceived(byte[] packet);
        void onTelemetryUpdated(H264VideoEncoder.TelemetrySnapshot telemetry);
        void onLatencyUpdated(int rttMs);
        void onClipboardOfferReceived(String text);
        void onDiagnosticFailure(Ipv6DirectTransport.DiagnosticResult diagnostic);
        void onSessionEnded(String reason);
    }

    private static final class ReassemblyBucket {
        final byte channelType;
        final byte[][] parts;
        int receivedCount = 0;
        int totalLength = 0;
        final long createdMs = System.currentTimeMillis();

        ReassemblyBucket(byte channelType, int totalChunks) {
            this.channelType = channelType;
            this.parts = new byte[totalChunks][];
        }
    }

    private final Context appContext;
    private final KeystoreManager keystoreManager;
    private final FirebaseSignalingRepository signalingRepo;
    private final Ipv6AddressDetector ipv6Detector;
    private final FileTransferManager fileTransferManager;
    private final AudioCommunicationManager audioManager;
    private final AtomicLong inputSeq = new AtomicLong(1);
    private final AtomicInteger chunkMsgIdSeq = new AtomicInteger(1);
    private final AtomicBoolean controllerWebRtcStarted = new AtomicBoolean(false);
    private final Set<String> handledRequestIds = Collections.newSetFromMap(new ConcurrentHashMap<>());
    private final ConcurrentHashMap<Integer, ReassemblyBucket> reassemblyMap = new ConcurrentHashMap<>();
    private final ScheduledExecutorService heartbeatScheduler = Executors.newSingleThreadScheduledExecutor();

    private WebRtcIpv6Manager webRtcManager;
    private ScheduledFuture<?> heartbeatFuture;
    private volatile boolean webRtcDataChannelOpen = false;
    private H264VideoEncoder activeEncoder;
    private SessionObserver observer;
    private ValueEventListener activeSessionStatusListener;

    private String activeSessionId;
    private String activeRole = "IDLE"; // CONTROLLER or HOST
    private DeviceEntity peerDevice;
    private long sessionStartedAt;
    private long bytesTransferred;
    private int lastLatencyMs;
    private int lastFps;

    private SessionManager() {
        RonRemoteApplication app = RonRemoteApplication.getInstance();
        this.appContext = app.getApplicationContext();
        this.keystoreManager = app.getKeystoreManager();
        this.signalingRepo = new FirebaseSignalingRepository();
        this.ipv6Detector = new Ipv6AddressDetector(appContext);
        this.fileTransferManager = new FileTransferManager(appContext);
        this.audioManager = new AudioCommunicationManager(appContext);

        ChannelSender unifiedSender = new ChannelSender() {
            @Override
            public boolean isConnected() {
                return SessionManager.this.isConnected();
            }

            @Override
            public void sendFrame(byte channelType, byte[] payload) {
                SessionManager.this.sendChannelPayload(channelType, payload);
            }

            @Override
            public boolean isBackpressured() {
                return webRtcManager != null && webRtcManager.getBufferedAmount() > MAX_DC_BUFFER_BYTES;
            }
        };

        this.fileTransferManager.attachChannelSender(unifiedSender);
        this.audioManager.attachChannelSender(unifiedSender);
    }

    public static SessionManager getInstance() {
        if (INSTANCE == null) {
            synchronized (SessionManager.class) {
                if (INSTANCE == null) {
                    INSTANCE = new SessionManager();
                }
            }
        }
        return INSTANCE;
    }

    public void setObserver(SessionObserver observer) {
        this.observer = observer;
    }

    public FileTransferManager getFileTransferManager() {
        return fileTransferManager;
    }

    public AudioCommunicationManager getAudioManager() {
        return audioManager;
    }

    public Ipv6AddressDetector getIpv6Detector() {
        return ipv6Detector;
    }

    public boolean markIncomingRequestHandled(String sessionId) {
        if (sessionId == null) return false;
        return handledRequestIds.add(sessionId);
    }

    public QualityPreset getPreferredQualityPreset() {
        SharedPreferences prefs = appContext.getSharedPreferences(PREFS_SETTINGS, Context.MODE_PRIVATE);
        String name = prefs.getString("quality_preset", QualityPreset.BALANCED.name());
        try {
            return QualityPreset.valueOf(name);
        } catch (Exception e) {
            return QualityPreset.BALANCED;
        }
    }

    public void setPreferredQualityPreset(QualityPreset preset) {
        appContext.getSharedPreferences(PREFS_SETTINGS, Context.MODE_PRIVATE)
                .edit().putString("quality_preset", preset.name()).apply();
    }

    public int getSessionTimeoutMinutes() {
        return appContext.getSharedPreferences(PREFS_SETTINGS, Context.MODE_PRIVATE)
                .getInt("session_timeout_min", 60);
    }

    public void setSessionTimeoutMinutes(int minutes) {
        int clamped = Math.max(5, Math.min(240, minutes));
        appContext.getSharedPreferences(PREFS_SETTINGS, Context.MODE_PRIVATE)
                .edit().putInt("session_timeout_min", clamped).apply();
    }

    public boolean isAutoApproveEnabled() {
        return appContext.getSharedPreferences(PREFS_SETTINGS, Context.MODE_PRIVATE)
                .getBoolean("auto_approve_requests", false);
    }

    public void setAutoApproveEnabled(boolean enabled) {
        appContext.getSharedPreferences(PREFS_SETTINGS, Context.MODE_PRIVATE)
                .edit()
                .putBoolean("auto_approve_requests", enabled)
                .putBoolean("require_consent_prompt", !enabled)
                .apply();
    }

    public boolean isRequireConsentPrompt() {
        return !isAutoApproveEnabled();
    }

    public void setRequireConsentPrompt(boolean required) {
        setAutoApproveEnabled(!required);
    }

    public boolean isAutoStartBackgroundEnabled() {
        return appContext.getSharedPreferences(PREFS_SETTINGS, Context.MODE_PRIVATE)
                .getBoolean("auto_start_background", true);
    }

    public void setAutoStartBackgroundEnabled(boolean enabled) {
        appContext.getSharedPreferences(PREFS_SETTINGS, Context.MODE_PRIVATE)
                .edit().putBoolean("auto_start_background", enabled).apply();
    }

    /**
     * Controller-side session initiation strictly using Firebase signaling + WebRTC (IPv4 & IPv6).
     * No global IPv6 required!
     */
    public void initiateControllerSession(DeviceEntity targetDevice) {
        clearSessionStatusListener();
        stopHeartbeatLoop();
        if (webRtcManager != null) {
            webRtcManager.close();
        }
        reassemblyMap.clear();
        controllerWebRtcStarted.set(false);
        webRtcDataChannelOpen = false;

        this.peerDevice = targetDevice;
        this.activeRole = "CONTROLLER";
        this.activeSessionId = "sess_" + UUID.randomUUID().toString().replace("-", "").substring(0, 12);
        this.sessionStartedAt = System.currentTimeMillis();
        this.bytesTransferred = 0;

        final long expiresAt = sessionStartedAt + (getSessionTimeoutMinutes() * 60_000L);
        final String sessionToken = keystoreManager.generateSecureSessionToken();
        final String localId = keystoreManager.getOrCreateLocalDeviceId();
        final String localName = new DeviceRepository().getSavedLocalDeviceName();

        FirebaseSignalingRepository.SessionRequest req = new FirebaseSignalingRepository.SessionRequest();
        req.sessionId = activeSessionId;
        req.controllerDeviceId = localId;
        req.controllerName = localName;
        req.controllerIpv6 = "";
        req.controllerPort = Ipv6DirectTransport.DEFAULT_LISTEN_PORT;
        req.targetDeviceId = targetDevice.deviceId;
        req.hostIpv6 = "";
        req.hostPort = Ipv6DirectTransport.DEFAULT_LISTEN_PORT;
        req.sessionToken = sessionToken;
        req.status = "PENDING";
        req.createdAt = sessionStartedAt;
        req.expiresAt = expiresAt;

        notifyState("Firebase Signaling", "Sending authenticated connection request to " + targetDevice.deviceName + "...");
        signalingRepo.createSessionRequest(req, () -> {
            notifyState("Waiting for Host Approval",
                    "Waiting for " + targetDevice.deviceName
                            + " to approve (instant if Auto-Approve is enabled on Host)...");

            activeSessionStatusListener = signalingRepo.observeSession(activeSessionId, updated -> {
                if (updated == null || updated.status == null) return;
                if ("HOST_READY".equals(updated.status) || "APPROVED".equals(updated.status)) {
                    if (controllerWebRtcStarted.compareAndSet(false, true)) {
                        notifyState("Connecting via Firebase",
                                "Host approved! Exchanging WebRTC SDP & ICE via Firebase...");
                        startWebRtcSessionInternal(true);
                    }
                } else if ("REJECTED".equals(updated.status)) {
                    disconnectActiveSession("Host rejected the remote access request.");
                } else if ("ENDED".equals(updated.status) && webRtcDataChannelOpen) {
                    disconnectActiveSession("Host ended the session.");
                }
            });
        });
    }

    /**
     * Host-side session acceptance.
     * Starts the WebRTC answerer listening on Firebase FIRST, then writes HOST_READY
     * so Controller's SDP Offer is guaranteed to be received immediately.
     */
    public void acceptIncomingHostSession(FirebaseSignalingRepository.SessionRequest request) {
        clearSessionStatusListener();
        stopHeartbeatLoop();
        reassemblyMap.clear();
        webRtcDataChannelOpen = false;

        this.activeSessionId = request.sessionId;
        this.activeRole = "HOST";
        this.sessionStartedAt = System.currentTimeMillis();
        this.bytesTransferred = 0;

        DeviceEntity controller = new DeviceEntity();
        controller.deviceId = request.controllerDeviceId;
        controller.deviceName = request.controllerName;
        controller.ipv6Address = "";
        this.peerDevice = controller;

        RonRemoteAccessibilityService.setSessionAuthorized(true);

        // Start WebRTC answerer listening on Firebase signaling BEFORE announcing HOST_READY
        startWebRtcSessionInternal(false);
        signalingRepo.markSessionHostReady(request.sessionId, "", Ipv6DirectTransport.DEFAULT_LISTEN_PORT);
        notifyState("Host Ready (Firebase)", "Negotiating WebRTC link with " + request.controllerName + "...");

        activeSessionStatusListener = signalingRepo.observeSession(request.sessionId, updated -> {
            if (updated == null || updated.status == null) return;
            if ("WEBRTC_RETRY".equals(updated.status)) {
                startWebRtcSessionInternal(false);
            } else if ("ENDED".equals(updated.status) && activeSessionId != null) {
                disconnectActiveSession("Controller ended the session.");
            }
        });
    }

    public void retryFirebaseWebRtcConnection() {
        if (activeSessionId == null || peerDevice == null) return;
        if ("CONTROLLER".equals(activeRole)) {
            if (!controllerWebRtcStarted.get()) {
                notifyState("Waiting for Host Approval",
                        "Waiting for " + peerDevice.deviceName + " to approve...");
                return;
            }
            signalingRepo.clearSessionSignaling(activeSessionId);
            signalingRepo.updateSessionStatus(activeSessionId, "WEBRTC_RETRY");
            notifyState("Retrying via Firebase", "Re-negotiating WebRTC peer connection via Firebase...");
            startWebRtcSessionInternal(true);
        }
    }

    public void startWebRtcIpv6Attempt(boolean isInitiator) {
        if (isInitiator) {
            retryFirebaseWebRtcConnection();
        } else {
            startWebRtcSessionInternal(false);
        }
    }

    private void startWebRtcSessionInternal(boolean isInitiator) {
        if (activeSessionId == null) return;
        if (webRtcManager == null) {
            webRtcManager = new WebRtcIpv6Manager(appContext, signalingRepo);
        }
        webRtcManager.startSession(
                activeSessionId,
                keystoreManager.getOrCreateLocalDeviceId(),
                isInitiator,
                new WebRtcIpv6Manager.WebRtcListener() {
                    @Override
                    public void onIceStateChanged(PeerConnection.IceConnectionState state, String diagnostic) {
                        if (state == PeerConnection.IceConnectionState.FAILED) {
                            if (observer != null) {
                                observer.onDiagnosticFailure(new Ipv6DirectTransport.DiagnosticResult(
                                        Ipv6DirectTransport.DiagnosticCode.ISP_FIREWALL_OR_TIMEOUT,
                                        diagnostic,
                                        "Tap Retry Connection below or switch Wi-Fi/Cellular network if your carrier uses strict symmetric NAT."
                                ));
                            }
                        } else if (!webRtcDataChannelOpen) {
                            notifyState("Connecting (" + state.name() + ")", diagnostic);
                        }
                    }

                    @Override
                    public void onDataChannelMessage(byte[] data) {
                        handleIncomingDataChannelPacket(data);
                    }

                    @Override
                    public void onDataChannelOpen() {
                        webRtcDataChannelOpen = true;
                        startHeartbeatLoop();
                        notifyState("Connected (Firebase WebRTC)",
                                "Encrypted P2P session active with "
                                        + (peerDevice != null ? peerDevice.deviceName : "Peer")
                                        + ". Screen viewer, File Manager, Audio & Controls are ready.");
                        if ("HOST".equals(activeRole) && activeEncoder != null) {
                            activeEncoder.resendConfigAndKeyFrame();
                        }
                    }
                });
    }

    private void startHeartbeatLoop() {
        stopHeartbeatLoop();
        heartbeatFuture = heartbeatScheduler.scheduleAtFixedRate(() -> {
            if (!webRtcDataChannelOpen) return;
            long now = System.currentTimeMillis();
            byte[] ping = new byte[9];
            ping[0] = 0x01; // PING
            for (int i = 0; i < 8; i++) {
                ping[1 + i] = (byte) (now >>> (56 - 8 * i));
            }
            sendChannelPayload(Ipv6DirectTransport.CHANNEL_HEARTBEAT, ping);
        }, 2, 3, TimeUnit.SECONDS);
    }

    private void stopHeartbeatLoop() {
        if (heartbeatFuture != null) {
            heartbeatFuture.cancel(true);
            heartbeatFuture = null;
        }
    }

    private void handleHeartbeat(byte[] payload) {
        if (payload == null || payload.length < 9) return;
        byte type = payload[0];
        long ts = 0;
        for (int i = 0; i < 8; i++) {
            ts = (ts << 8) | (payload[1 + i] & 0xFFL);
        }
        if (type == 0x01) {
            byte[] pong = payload.clone();
            pong[0] = 0x02;
            sendChannelPayload(Ipv6DirectTransport.CHANNEL_HEARTBEAT, pong);
        } else if (type == 0x02) {
            int rtt = (int) Math.max(1, System.currentTimeMillis() - ts);
            lastLatencyMs = rtt;
            if (activeEncoder != null) {
                activeEncoder.onNetworkLatencySample(rtt);
            }
            if (observer != null) {
                observer.onLatencyUpdated(rtt);
            }
        }
    }

    private void handleIncomingDataChannelPacket(byte[] data) {
        if (data == null || data.length < 10 || data[0] != CHUNK_MAGIC) {
            return;
        }
        ByteBuffer buf = ByteBuffer.wrap(data);
        buf.get(); // magic
        byte channelType = buf.get();
        int msgId = buf.getInt();
        int chunkIdx = buf.getShort() & 0xFFFF;
        int totalChunks = buf.getShort() & 0xFFFF;
        byte[] chunkBytes = new byte[buf.remaining()];
        buf.get(chunkBytes);

        if (totalChunks <= 1) {
            dispatchIncomingFrame(channelType, chunkBytes);
            return;
        }

        ReassemblyBucket bucket = reassemblyMap.get(msgId);
        if (bucket == null) {
            bucket = new ReassemblyBucket(channelType, totalChunks);
            reassemblyMap.put(msgId, bucket);
        }
        if (chunkIdx < bucket.parts.length && bucket.parts[chunkIdx] == null) {
            bucket.parts[chunkIdx] = chunkBytes;
            bucket.receivedCount++;
            bucket.totalLength += chunkBytes.length;
        }
        if (bucket.receivedCount == bucket.parts.length) {
            reassemblyMap.remove(msgId);
            byte[] full = new byte[bucket.totalLength];
            int pos = 0;
            for (byte[] p : bucket.parts) {
                System.arraycopy(p, 0, full, pos, p.length);
                pos += p.length;
            }
            dispatchIncomingFrame(bucket.channelType, full);
        }

        // Prevent stale incomplete buckets from leaking memory
        if (reassemblyMap.size() > 48) {
            long cutoff = System.currentTimeMillis() - 10_000L;
            reassemblyMap.entrySet().removeIf(e -> e.getValue().createdMs < cutoff);
        }
    }

    private void dispatchIncomingFrame(byte channelType, byte[] payload) {
        bytesTransferred += payload.length;
        switch (channelType) {
            case Ipv6DirectTransport.CHANNEL_VIDEO:
                if (observer != null) observer.onVideoFrameReceived(payload);
                break;
            case Ipv6DirectTransport.CHANNEL_INPUT:
                handleIncomingControlPayload(payload);
                break;
            case Ipv6DirectTransport.CHANNEL_FILE:
                fileTransferManager.onFileFrameReceived(payload);
                break;
            case Ipv6DirectTransport.CHANNEL_AUDIO:
                audioManager.onAudioFrameReceived(payload);
                break;
            case Ipv6DirectTransport.CHANNEL_HEARTBEAT:
                handleHeartbeat(payload);
                break;
            case Ipv6DirectTransport.CHANNEL_CONTROL:
                if (payload.length > 0 && payload[0] == CONTROL_REQUEST_KEYFRAME && activeEncoder != null) {
                    activeEncoder.resendConfigAndKeyFrame();
                }
                break;
            default:
                break;
        }
    }

    private void handleIncomingControlPayload(byte[] payload) {
        try {
            RemoteInputEvent event = RemoteInputEvent.fromBytes(payload);
            if (event.type == RemoteInputEvent.ActionType.CLIPBOARD_OFFER) {
                if (observer != null) observer.onClipboardOfferReceived(event.textPayload);
                return;
            }
            RonRemoteAccessibilityService svc = RonRemoteAccessibilityService.getInstance();
            if (svc != null) {
                svc.executeRemoteEvent(event);
            }
        } catch (Exception ignored) {
        }
    }

    private void sendChannelPayload(byte channelType, byte[] payload) {
        if (!webRtcDataChannelOpen || webRtcManager == null || payload == null) {
            return;
        }
        // Drop non-config video frames if WebRTC DataChannel buffer is saturated so audio/files stay smooth
        if (channelType == Ipv6DirectTransport.CHANNEL_VIDEO
                && payload.length > 0
                && (payload[0] & 1) == 0
                && webRtcManager.getBufferedAmount() > MAX_DC_BUFFER_BYTES) {
            return;
        }

        int totalChunks = Math.max(1, (payload.length + MAX_DC_CHUNK_PAYLOAD - 1) / MAX_DC_CHUNK_PAYLOAD);
        int msgId = chunkMsgIdSeq.getAndIncrement();
        bytesTransferred += payload.length;

        for (int i = 0; i < totalChunks; i++) {
            int offset = i * MAX_DC_CHUNK_PAYLOAD;
            int len = Math.min(MAX_DC_CHUNK_PAYLOAD, payload.length - offset);
            ByteBuffer packet = ByteBuffer.allocate(10 + len);
            packet.put(CHUNK_MAGIC);
            packet.put(channelType);
            packet.putInt(msgId);
            packet.putShort((short) i);
            packet.putShort((short) totalChunks);
            packet.put(payload, offset, len);
            webRtcManager.sendDataChannelBytes(packet.array());
        }
    }

    public void requestRemoteKeyFrame() {
        sendChannelPayload(Ipv6DirectTransport.CHANNEL_CONTROL, new byte[]{CONTROL_REQUEST_KEYFRAME});
    }

    public void sendRemoteInput(RemoteInputEvent event) {
        try {
            event.sequenceId = inputSeq.getAndIncrement();
            sendChannelPayload(Ipv6DirectTransport.CHANNEL_INPUT, event.toBytes());
        } catch (Exception ignored) {
        }
    }

    public void sendVideoPacket(byte[] packet) {
        sendChannelPayload(Ipv6DirectTransport.CHANNEL_VIDEO, packet);
    }

    public void attachActiveEncoder(H264VideoEncoder encoder) {
        this.activeEncoder = encoder;
        if (encoder != null && isConnected()) {
            encoder.resendConfigAndKeyFrame();
        }
    }

    public void publishEncoderTelemetry(H264VideoEncoder.TelemetrySnapshot telemetry) {
        this.lastFps = telemetry.actualFps;
        if (observer != null) observer.onTelemetryUpdated(telemetry);
    }

    private void clearSessionStatusListener() {
        if (activeSessionId != null && activeSessionStatusListener != null) {
            signalingRepo.removeSessionListener(activeSessionId, activeSessionStatusListener);
        }
        activeSessionStatusListener = null;
    }

    public void disconnectActiveSession(String reason) {
        clearSessionStatusListener();
        stopHeartbeatLoop();
        RonRemoteAccessibilityService.setSessionAuthorized(false);
        audioManager.stop();
        reassemblyMap.clear();
        webRtcDataChannelOpen = false;
        controllerWebRtcStarted.set(false);

        if (webRtcManager != null) {
            webRtcManager.close();
        }
        if (activeSessionId != null) {
            signalingRepo.updateSessionStatus(activeSessionId, "ENDED");
            persistSessionHistory(reason);
            activeSessionId = null;
        }
        activeRole = "IDLE";
        if (observer != null) {
            observer.onSessionEnded(reason);
        }
    }

    private void persistSessionHistory(String reason) {
        final SessionHistoryEntity entry = new SessionHistoryEntity();
        entry.sessionId = activeSessionId;
        entry.peerDeviceId = peerDevice != null ? peerDevice.deviceId : "unknown";
        entry.peerDeviceName = peerDevice != null ? peerDevice.deviceName : "Unknown Device";
        entry.peerIpv6 = "Firebase WebRTC";
        entry.role = activeRole;
        entry.startedAt = sessionStartedAt;
        entry.endedAt = System.currentTimeMillis();
        entry.terminationReason = reason;
        entry.avgLatencyMs = lastLatencyMs;
        entry.avgFps = lastFps;
        entry.bytesTransferred = bytesTransferred;

        RonRemoteApplication.getInstance().getIoExecutor().execute(() ->
                RonRemoteApplication.getInstance().getDatabase().sessionHistoryDao().upsert(entry));
    }

    public boolean isConnected() {
        return webRtcDataChannelOpen && webRtcManager != null && webRtcManager.isDataChannelOpen();
    }

    public DeviceEntity getPeerDevice() {
        return peerDevice;
    }

    private void notifyState(String state, String detail) {
        if (observer != null) {
            observer.onStateChanged(state, detail);
        }
    }
}
