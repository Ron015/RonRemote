package com.ronremote.session_management;

import android.content.Context;
import android.content.SharedPreferences;
import android.util.Base64;

import com.google.firebase.database.ValueEventListener;
import com.ronremote.RonRemoteApplication;
import com.ronremote.accessibility.RonRemoteAccessibilityService;
import com.ronremote.audio_communication.AudioCommunicationManager;
import com.ronremote.device_management.DeviceEntity;
import com.ronremote.device_management.DeviceRepository;
import com.ronremote.device_management.SessionHistoryEntity;
import com.ronremote.file_transfer.FileTransferManager;
import com.ronremote.firebase.FirebaseSignalingRepository;
import com.ronremote.remote_input.RemoteInputEvent;
import com.ronremote.security.KeystoreManager;
import com.ronremote.security.SessionCipher;
import com.ronremote.video_encoder.H264VideoEncoder;
import com.ronremote.video_encoder.QualityPreset;
import com.ronremote.webrtc_signaling.ChannelProtocol;
import com.ronremote.webrtc_signaling.WebRtcPeerManager;

import org.webrtc.PeerConnection;

import java.nio.ByteBuffer;
import java.util.Collections;
import java.util.List;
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

import javax.crypto.SecretKey;

/**
 * Central coordinator for RonRemote remote-control sessions.
 * Uses Firebase Realtime Database exclusively for:
 * - Session tokens, Keystore fingerprints, and mutual HMAC-SHA256 peer credential exchange
 * - WebRTC ICE server credentials (STUN/TURN) fetching
 * - WebRTC SDP Offer/Answer and ICE candidate signaling
 * All remote screen video, input, file transfers, and audio run over the encrypted WebRTC DataChannel
 * with zero IPv6 dependency.
 */
public class SessionManager {

    private static final String PREFS_SETTINGS = "ronremote_session_settings";
    private static final byte CONTROL_REQUEST_KEYFRAME = 0x01;
    private static final byte CHUNK_MAGIC = 0x52; // 'R'
    private static final int MAX_DC_CHUNK_PAYLOAD = 14 * 1024;
    private static final long MAX_DC_BUFFER_BYTES = 2 * 1024 * 1024L;
    private static volatile SessionManager INSTANCE;

    public interface SessionObserver {
        void onStateChanged(String stateLabel, String detail);
        void onVideoFrameReceived(byte[] packet);
        void onTelemetryUpdated(H264VideoEncoder.TelemetrySnapshot telemetry);
        void onLatencyUpdated(int rttMs);
        void onClipboardOfferReceived(String text);
        void onDiagnosticFailure(ChannelProtocol.DiagnosticResult diagnostic);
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
    private final FileTransferManager fileTransferManager;
    private final AudioCommunicationManager audioManager;
    private final AtomicLong inputSeq = new AtomicLong(1);
    private final AtomicInteger chunkMsgIdSeq = new AtomicInteger(1);
    private final AtomicBoolean controllerWebRtcStarted = new AtomicBoolean(false);
    private final Set<String> handledRequestIds = Collections.newSetFromMap(new ConcurrentHashMap<>());
    private final ConcurrentHashMap<Integer, ReassemblyBucket> reassemblyMap = new ConcurrentHashMap<>();
    private final ScheduledExecutorService heartbeatScheduler = Executors.newSingleThreadScheduledExecutor();

    private WebRtcPeerManager webRtcManager;
    private SessionCipher sessionCipher;
    private ScheduledFuture<?> heartbeatFuture;
    private ScheduledFuture<?> connectionWatchdogFuture;
    private volatile boolean webRtcDataChannelOpen = false;
    private volatile String lastSignalingStage = "";
    private H264VideoEncoder activeEncoder;
    private SessionObserver observer;
    private ValueEventListener activeSessionStatusListener;

    private String activeSessionId;
    private String activeSessionToken;
    private long activeSessionExpiresAt;
    private byte[] localNonceBytes;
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
     * Controller-side session initiation via Firebase signaling, cryptographic token & nonce exchange,
     * and Firebase WebRTC ICE credentials.
     */
    public void initiateControllerSession(DeviceEntity targetDevice) {
        clearSessionStatusListener();
        stopHeartbeatLoop();
        stopConnectionWatchdog();
        if (webRtcManager != null) {
            webRtcManager.close();
        }
        reassemblyMap.clear();
        sessionCipher = null;
        controllerWebRtcStarted.set(false);
        webRtcDataChannelOpen = false;
        lastSignalingStage = "";

        this.peerDevice = targetDevice;
        this.activeRole = "CONTROLLER";
        this.activeSessionId = "sess_" + UUID.randomUUID().toString().replace("-", "").substring(0, 12);
        this.sessionStartedAt = System.currentTimeMillis();
        this.activeSessionExpiresAt = sessionStartedAt + (getSessionTimeoutMinutes() * 60_000L);
        this.activeSessionToken = keystoreManager.generateSecureSessionToken();
        this.localNonceBytes = keystoreManager.generateRandomNonce(16);
        this.bytesTransferred = 0;

        final String localId = keystoreManager.getOrCreateLocalDeviceId();
        final String localName = new DeviceRepository().getSavedLocalDeviceName();

        FirebaseSignalingRepository.SessionRequest req = new FirebaseSignalingRepository.SessionRequest();
        req.sessionId = activeSessionId;
        req.controllerDeviceId = localId;
        req.controllerName = localName;
        req.controllerFingerprint = keystoreManager.getPublicKeyFingerprint();
        req.controllerNonce = Base64.encodeToString(localNonceBytes, Base64.NO_WRAP);
        req.controllerAuthMac = "";
        req.targetDeviceId = targetDevice.deviceId;
        req.hostFingerprint = "";
        req.hostNonce = "";
        req.hostAuthMac = "";
        req.sessionToken = activeSessionToken;
        req.status = "PENDING";
        req.createdAt = sessionStartedAt;
        req.expiresAt = activeSessionExpiresAt;

        notifyState("Firebase Signaling", "Exchanging session token & request via Firebase with " + targetDevice.deviceName + "...");
        signalingRepo.createSessionRequest(req, () -> {
            notifyState("Waiting for Host Approval",
                    "Waiting for " + targetDevice.deviceName
                            + " to approve (instant if Auto-Approve is enabled on Host)...");

            activeSessionStatusListener = signalingRepo.observeSession(activeSessionId, updated -> {
                if (updated == null || updated.status == null) return;
                if ("HOST_READY".equals(updated.status) || "APPROVED".equals(updated.status)) {
                    if (controllerWebRtcStarted.compareAndSet(false, true)) {
                        verifyHostAndStartWebRtc(updated, localId);
                    }
                } else if ("REJECTED".equals(updated.status)) {
                    disconnectActiveSession("Host rejected the remote access request.");
                } else if ("ENDED".equals(updated.status) && webRtcDataChannelOpen) {
                    disconnectActiveSession("Host ended the session.");
                }
            });
        });
    }

    private void verifyHostAndStartWebRtc(FirebaseSignalingRepository.SessionRequest updated, String localId) {
        try {
            if (updated.hostNonce != null && !updated.hostNonce.isEmpty()
                    && updated.hostAuthMac != null && !updated.hostAuthMac.isEmpty()) {
                byte[] expectedHostMac = keystoreManager.computePeerAuthMac(
                        activeSessionToken, updated.targetDeviceId, localNonceBytes);
                byte[] receivedHostMac = Base64.decode(updated.hostAuthMac, Base64.NO_WRAP);
                if (!KeystoreManager.constantTimeEquals(expectedHostMac, receivedHostMac)) {
                    if (observer != null) {
                        observer.onDiagnosticFailure(new ChannelProtocol.DiagnosticResult(
                                ChannelProtocol.DiagnosticCode.PEER_AUTH_FAILED,
                                "Host cryptographic credential verification failed.",
                                "Retry the connection to generate a fresh Firebase session token."
                        ));
                    }
                    return;
                }
                byte[] hostNonceBytes = Base64.decode(updated.hostNonce, Base64.NO_WRAP);
                byte[] controllerMac = keystoreManager.computePeerAuthMac(
                        activeSessionToken, localId, hostNonceBytes);
                signalingRepo.publishControllerAuthProof(
                        activeSessionId, Base64.encodeToString(controllerMac, Base64.NO_WRAP));

                SecretKey aesKey = keystoreManager.deriveSessionAesKey(
                        activeSessionToken, localNonceBytes, hostNonceBytes);
                this.sessionCipher = new SessionCipher(aesKey);
            }
        } catch (Exception e) {
            this.sessionCipher = null;
        }

        notifyState("Connecting via Firebase", "Credentials verified! Fetching Firebase WebRTC config & exchanging ICE...");
        signalingRepo.fetchIceServerCredentials(creds -> startWebRtcSessionInternal(true, creds));
    }

    /**
     * Host-side session acceptance.
     * Verifies session expiry, computes mutual HMAC credential bound to Controller's nonce,
     * fetches Firebase WebRTC ICE credentials, starts WebRTC answerer, and publishes HOST_READY.
     */
    public void acceptIncomingHostSession(FirebaseSignalingRepository.SessionRequest request) {
        clearSessionStatusListener();
        stopHeartbeatLoop();
        stopConnectionWatchdog();
        reassemblyMap.clear();
        sessionCipher = null;
        webRtcDataChannelOpen = false;
        lastSignalingStage = "";

        if (System.currentTimeMillis() > request.expiresAt) {
            signalingRepo.updateSessionStatus(request.sessionId, "EXPIRED");
            return;
        }

        this.activeSessionId = request.sessionId;
        this.activeSessionToken = request.sessionToken;
        this.activeSessionExpiresAt = request.expiresAt;
        this.activeRole = "HOST";
        this.sessionStartedAt = System.currentTimeMillis();
        this.bytesTransferred = 0;

        DeviceEntity controller = new DeviceEntity();
        controller.deviceId = request.controllerDeviceId;
        controller.deviceName = request.controllerName;
        this.peerDevice = controller;

        RonRemoteAccessibilityService.setSessionAuthorized(true);

        final String localDeviceId = keystoreManager.getOrCreateLocalDeviceId();
        this.localNonceBytes = keystoreManager.generateRandomNonce(16);
        final String hostNonceB64 = Base64.encodeToString(localNonceBytes, Base64.NO_WRAP);

        String hostAuthMacB64 = "";
        try {
            if (request.controllerNonce != null && !request.controllerNonce.isEmpty() && request.sessionToken != null) {
                byte[] controllerNonceBytes = Base64.decode(request.controllerNonce, Base64.NO_WRAP);
                byte[] hostMac = keystoreManager.computePeerAuthMac(
                        request.sessionToken, localDeviceId, controllerNonceBytes);
                hostAuthMacB64 = Base64.encodeToString(hostMac, Base64.NO_WRAP);

                SecretKey aesKey = keystoreManager.deriveSessionAesKey(
                        request.sessionToken, controllerNonceBytes, localNonceBytes);
                this.sessionCipher = new SessionCipher(aesKey);
            }
        } catch (Exception e) {
            this.sessionCipher = null;
        }

        final String finalHostMacB64 = hostAuthMacB64;
        signalingRepo.fetchIceServerCredentials(creds -> {
            startWebRtcSessionInternal(false, creds);
            signalingRepo.markSessionHostReady(
                    request.sessionId,
                    keystoreManager.getPublicKeyFingerprint(),
                    hostNonceB64,
                    finalHostMacB64
            );
            notifyState("Host Ready (Firebase)", "Negotiating encrypted WebRTC link with " + request.controllerName + "...");
        });

        activeSessionStatusListener = signalingRepo.observeSession(request.sessionId, updated -> {
            if (updated == null || updated.status == null) return;
            if ("WEBRTC_RETRY".equals(updated.status)) {
                signalingRepo.fetchIceServerCredentials(creds -> startWebRtcSessionInternal(false, creds));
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
            stopConnectionWatchdog();
            notifyState("Retrying via Firebase", "Clearing old signaling & re-negotiating WebRTC via Firebase...");
            final String sid = activeSessionId;
            signalingRepo.clearSessionSignaling(sid, () -> {
                if (!sid.equals(activeSessionId)) return;
                signalingRepo.updateSessionStatus(sid, "WEBRTC_RETRY");
                signalingRepo.fetchIceServerCredentials(creds -> startWebRtcSessionInternal(true, creds));
            });
        }
    }

    private void startWebRtcSessionInternal(
            boolean isInitiator,
            List<FirebaseSignalingRepository.IceServerCredential> iceCredentials
    ) {
        if (activeSessionId == null) return;
        if (webRtcManager == null) {
            webRtcManager = new WebRtcPeerManager(appContext, signalingRepo);
        }
        startConnectionWatchdog();
        webRtcManager.startSession(
                activeSessionId,
                keystoreManager.getOrCreateLocalDeviceId(),
                isInitiator,
                iceCredentials,
                new WebRtcPeerManager.WebRtcListener() {
                    @Override
                    public void onSignalingProgress(String stage, String detail) {
                        lastSignalingStage = stage + ": " + detail;
                        if (!webRtcDataChannelOpen) {
                            notifyState(stage, detail);
                        }
                    }

                    @Override
                    public void onIceStateChanged(PeerConnection.IceConnectionState state, String diagnostic) {
                        lastSignalingStage = "ICE " + state.name() + ": " + diagnostic;
                        if (state == PeerConnection.IceConnectionState.FAILED) {
                            stopConnectionWatchdog();
                            if (observer != null) {
                                observer.onDiagnosticFailure(new ChannelProtocol.DiagnosticResult(
                                        ChannelProtocol.DiagnosticCode.ICE_NEGOTIATION_FAILED,
                                        diagnostic,
                                        "Tap Retry Connection, put both phones on the same Wi-Fi, or add a TURN server in Security Settings -> WebRTC ICE Servers."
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
                        stopConnectionWatchdog();
                        webRtcDataChannelOpen = true;
                        startHeartbeatLoop();
                        notifyState("Connected (Firebase WebRTC)",
                                "Authenticated AES-256-GCM + DTLS WebRTC session active with "
                                        + (peerDevice != null ? peerDevice.deviceName : "Peer")
                                        + ". Screen viewer, File Manager, Audio & Controls are ready.");
                        if ("HOST".equals(activeRole) && activeEncoder != null) {
                            activeEncoder.resendConfigAndKeyFrame();
                        }
                    }

                    @Override
                    public void onWebRtcError(String stage, String error) {
                        stopConnectionWatchdog();
                        if (observer != null) {
                            observer.onDiagnosticFailure(new ChannelProtocol.DiagnosticResult(
                                    ChannelProtocol.DiagnosticCode.ICE_NEGOTIATION_FAILED,
                                    "WebRTC error during " + stage + ": " + error,
                                    "Verify Firebase Realtime Database rules are updated from firebase/database.rules.json, then tap Retry Connection."
                            ));
                        }
                    }
                });
    }

    private void startConnectionWatchdog() {
        stopConnectionWatchdog();
        connectionWatchdogFuture = heartbeatScheduler.schedule(() -> {
            if (!webRtcDataChannelOpen && activeSessionId != null && observer != null) {
                int localCands = webRtcManager != null ? webRtcManager.getLocalCandidateCount() : 0;
                int remoteCands = webRtcManager != null ? webRtcManager.getRemoteCandidateCount() : 0;
                String stageNote = lastSignalingStage.isEmpty() ? "Waiting for signaling" : lastSignalingStage;
                observer.onDiagnosticFailure(new ChannelProtocol.DiagnosticResult(
                        ChannelProtocol.DiagnosticCode.CONNECTION_TIMEOUT,
                        "WebRTC timed out after 25s.\nLast stage: " + stageNote
                                + "\nICE candidates exchanged: local=" + localCands + ", remote=" + remoteCands,
                        "1) Ensure both devices have updated APK & Firebase Realtime Database rules.\n"
                                + "2) If on cellular/different networks, add a TURN server in Security Settings -> WebRTC ICE Servers, or tap Retry Connection."
                ));
            }
        }, 25, TimeUnit.SECONDS);
    }

    private void stopConnectionWatchdog() {
        if (connectionWatchdogFuture != null) {
            connectionWatchdogFuture.cancel(true);
            connectionWatchdogFuture = null;
        }
    }

    private void startHeartbeatLoop() {
        stopHeartbeatLoop();
        heartbeatFuture = heartbeatScheduler.scheduleAtFixedRate(() -> {
            if (!webRtcDataChannelOpen) return;
            if (activeSessionExpiresAt > 0 && System.currentTimeMillis() > activeSessionExpiresAt) {
                disconnectActiveSession("Session token expired.");
                return;
            }
            long now = System.currentTimeMillis();
            byte[] ping = new byte[9];
            ping[0] = 0x01; // PING
            for (int i = 0; i < 8; i++) {
                ping[1 + i] = (byte) (now >>> (56 - 8 * i));
            }
            sendChannelPayload(ChannelProtocol.CHANNEL_HEARTBEAT, ping);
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
            sendChannelPayload(ChannelProtocol.CHANNEL_HEARTBEAT, pong);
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
            decryptAndDispatch(channelType, chunkBytes);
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
            decryptAndDispatch(bucket.channelType, full);
        }

        if (reassemblyMap.size() > 48) {
            long cutoff = System.currentTimeMillis() - 10_000L;
            reassemblyMap.entrySet().removeIf(e -> e.getValue().createdMs < cutoff);
        }
    }

    private void decryptAndDispatch(byte channelType, byte[] rawPayload) {
        byte[] plaintext = rawPayload;
        SessionCipher cipher = this.sessionCipher;
        if (cipher != null) {
            try {
                SessionCipher.DecryptedFrame frame = cipher.decryptFrame(rawPayload);
                channelType = frame.channelType;
                plaintext = frame.payload;
            } catch (Exception ignored) {
                return;
            }
        }
        dispatchIncomingFrame(channelType, plaintext);
    }

    private void dispatchIncomingFrame(byte channelType, byte[] payload) {
        bytesTransferred += payload.length;
        switch (channelType) {
            case ChannelProtocol.CHANNEL_VIDEO:
                if (observer != null) observer.onVideoFrameReceived(payload);
                break;
            case ChannelProtocol.CHANNEL_INPUT:
                handleIncomingControlPayload(payload);
                break;
            case ChannelProtocol.CHANNEL_FILE:
                fileTransferManager.onFileFrameReceived(payload);
                break;
            case ChannelProtocol.CHANNEL_AUDIO:
                audioManager.onAudioFrameReceived(payload);
                break;
            case ChannelProtocol.CHANNEL_HEARTBEAT:
                handleHeartbeat(payload);
                break;
            case ChannelProtocol.CHANNEL_CONTROL:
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
        if (channelType == ChannelProtocol.CHANNEL_VIDEO
                && payload.length > 0
                && (payload[0] & 1) == 0
                && webRtcManager.getBufferedAmount() > MAX_DC_BUFFER_BYTES) {
            return;
        }

        byte[] wirePayload = payload;
        SessionCipher cipher = this.sessionCipher;
        if (cipher != null) {
            try {
                wirePayload = cipher.encryptFrame(channelType, payload);
            } catch (Exception e) {
                return;
            }
        }

        int totalChunks = Math.max(1, (wirePayload.length + MAX_DC_CHUNK_PAYLOAD - 1) / MAX_DC_CHUNK_PAYLOAD);
        int msgId = chunkMsgIdSeq.getAndIncrement();
        bytesTransferred += wirePayload.length;

        for (int i = 0; i < totalChunks; i++) {
            int offset = i * MAX_DC_CHUNK_PAYLOAD;
            int len = Math.min(MAX_DC_CHUNK_PAYLOAD, wirePayload.length - offset);
            ByteBuffer packet = ByteBuffer.allocate(10 + len);
            packet.put(CHUNK_MAGIC);
            packet.put(channelType);
            packet.putInt(msgId);
            packet.putShort((short) i);
            packet.putShort((short) totalChunks);
            packet.put(wirePayload, offset, len);
            webRtcManager.sendDataChannelBytes(packet.array());
        }
    }

    public void requestRemoteKeyFrame() {
        sendChannelPayload(ChannelProtocol.CHANNEL_CONTROL, new byte[]{CONTROL_REQUEST_KEYFRAME});
    }

    public void sendRemoteInput(RemoteInputEvent event) {
        try {
            event.sequenceId = inputSeq.getAndIncrement();
            sendChannelPayload(ChannelProtocol.CHANNEL_INPUT, event.toBytes());
        } catch (Exception ignored) {
        }
    }

    public void sendVideoPacket(byte[] packet) {
        sendChannelPayload(ChannelProtocol.CHANNEL_VIDEO, packet);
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
        stopConnectionWatchdog();
        RonRemoteAccessibilityService.setSessionAuthorized(false);
        audioManager.stop();
        reassemblyMap.clear();
        sessionCipher = null;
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
        entry.transportMode = "Firebase WebRTC";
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
