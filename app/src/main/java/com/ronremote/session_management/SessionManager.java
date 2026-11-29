package com.ronremote.session_management;

import android.content.Context;
import android.content.SharedPreferences;

import com.ronremote.RonRemoteApplication;
import com.ronremote.accessibility.RonRemoteAccessibilityService;
import com.ronremote.audio_communication.AudioCommunicationManager;
import com.ronremote.device_management.DeviceEntity;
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

import java.util.UUID;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Central coordinator for RonRemote remote-control sessions.
 * Orchestrates Firebase session requests, IPv6 direct encrypted transport, WebRTC IPv6 fallback,
 * MediaProjection encoding, AccessibilityService authorization, file transfers, two-way audio,
 * session expiration enforcement, and Room history persistence.
 */
public class SessionManager {

    private static final String PREFS_SETTINGS = "ronremote_session_settings";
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

    private final Context appContext;
    private final KeystoreManager keystoreManager;
    private final FirebaseSignalingRepository signalingRepo;
    private final Ipv6AddressDetector ipv6Detector;
    private final Ipv6DirectTransport directTransport;
    private final FileTransferManager fileTransferManager;
    private final AudioCommunicationManager audioManager;
    private final AtomicLong inputSeq = new AtomicLong(1);

    private WebRtcIpv6Manager webRtcManager;
    private H264VideoEncoder activeEncoder;
    private SessionObserver observer;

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
        this.directTransport = new Ipv6DirectTransport(keystoreManager);
        this.fileTransferManager = new FileTransferManager(appContext);
        this.audioManager = new AudioCommunicationManager(appContext);

        this.fileTransferManager.attachTransport(directTransport);
        this.audioManager.attachTransport(directTransport);
        wireTransportCallbacks();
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

    public boolean isRequireConsentPrompt() {
        return appContext.getSharedPreferences(PREFS_SETTINGS, Context.MODE_PRIVATE)
                .getBoolean("require_consent_prompt", true);
    }

    public void setRequireConsentPrompt(boolean required) {
        appContext.getSharedPreferences(PREFS_SETTINGS, Context.MODE_PRIVATE)
                .edit().putBoolean("require_consent_prompt", required).apply();
    }

    public void initiateControllerSession(DeviceEntity targetDevice) {
        this.peerDevice = targetDevice;
        this.activeRole = "CONTROLLER";
        this.activeSessionId = "sess_" + UUID.randomUUID().toString().replace("-", "").substring(0, 12);
        this.sessionStartedAt = System.currentTimeMillis();
        this.bytesTransferred = 0;

        long expiresAt = sessionStartedAt + (getSessionTimeoutMinutes() * 60_000L);
        String sessionToken = keystoreManager.generateSecureSessionToken();
        String localId = keystoreManager.getOrCreateLocalDeviceId();
        Ipv6AddressDetector.Ipv6Snapshot localSnap = ipv6Detector.detectCurrentSnapshot();

        FirebaseSignalingRepository.SessionRequest req = new FirebaseSignalingRepository.SessionRequest();
        req.sessionId = activeSessionId;
        req.controllerDeviceId = localId;
        req.controllerName = android.os.Build.MODEL;
        req.controllerIpv6 = localSnap.preferredGlobalIpv6;
        req.controllerPort = Ipv6DirectTransport.DEFAULT_LISTEN_PORT;
        req.targetDeviceId = targetDevice.deviceId;
        req.sessionToken = sessionToken;
        req.status = "PENDING";
        req.createdAt = sessionStartedAt;
        req.expiresAt = expiresAt;

        notifyState("Signaling", "Sending authenticated session request via Firebase...");
        signalingRepo.createSessionRequest(req, () -> {
            notifyState("Connecting Direct IPv6",
                    "Connecting to [" + targetDevice.ipv6Address + "]:" + targetDevice.ipv6Port);
            directTransport.connectDirectToHost(
                    localSnap,
                    targetDevice.ipv6Address,
                    targetDevice.ipv6Port > 0 ? targetDevice.ipv6Port : Ipv6DirectTransport.DEFAULT_LISTEN_PORT,
                    localId,
                    targetDevice.deviceId,
                    sessionToken,
                    expiresAt
            );
        });
    }

    public void acceptIncomingHostSession(FirebaseSignalingRepository.SessionRequest request) {
        this.activeSessionId = request.sessionId;
        this.activeRole = "HOST";
        this.sessionStartedAt = System.currentTimeMillis();
        this.bytesTransferred = 0;

        DeviceEntity controller = new DeviceEntity();
        controller.deviceId = request.controllerDeviceId;
        controller.deviceName = request.controllerName;
        controller.ipv6Address = request.controllerIpv6;
        this.peerDevice = controller;

        signalingRepo.updateSessionStatus(request.sessionId, "APPROVED");
        RonRemoteAccessibilityService.setSessionAuthorized(true);

        directTransport.startHostListener(
                Ipv6DirectTransport.DEFAULT_LISTEN_PORT,
                keystoreManager.getOrCreateLocalDeviceId(),
                request.controllerDeviceId,
                request.sessionToken,
                request.expiresAt
        );
        notifyState("Host Ready", "Awaiting encrypted direct IPv6 handshake from " + request.controllerName);
    }

    public void startWebRtcIpv6Attempt(boolean isInitiator) {
        if (activeSessionId == null) return;
        if (webRtcManager == null) {
            webRtcManager = new WebRtcIpv6Manager(appContext, signalingRepo);
        }
        notifyState("WebRTC IPv6 ICE", "Negotiating direct IPv6 WebRTC ICE candidates (no relay)...");
        webRtcManager.startSession(
                activeSessionId,
                keystoreManager.getOrCreateLocalDeviceId(),
                isInitiator,
                new WebRtcIpv6Manager.WebRtcListener() {
                    @Override
                    public void onIceStateChanged(PeerConnection.IceConnectionState state, String diagnostic) {
                        notifyState("WebRTC " + state.name(), diagnostic);
                    }

                    @Override
                    public void onDataChannelMessage(byte[] data) {
                        handleIncomingControlPayload(data);
                    }

                    @Override
                    public void onDataChannelOpen() {
                        notifyState("Connected (WebRTC IPv6)", "Direct IPv6 WebRTC DataChannel active.");
                    }
                });
    }

    private void wireTransportCallbacks() {
        directTransport.setListener(new Ipv6DirectTransport.TransportListener() {
            @Override
            public void onConnected(String remoteIpv6, int remotePort) {
                notifyState("Connected (Direct IPv6)", "AES-256-GCM tunnel active with [" + remoteIpv6 + "]:" + remotePort);
            }

            @Override
            public void onFrameReceived(byte channelType, byte[] payload) {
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
                    default:
                        break;
                }
            }

            @Override
            public void onLatencyMeasured(int rttMs) {
                lastLatencyMs = rttMs;
                if (activeEncoder != null) {
                    activeEncoder.onNetworkLatencySample(rttMs);
                }
                if (observer != null) observer.onLatencyUpdated(rttMs);
            }

            @Override
            public void onDiagnosticFailure(Ipv6DirectTransport.DiagnosticResult diagnostic) {
                if (observer != null) observer.onDiagnosticFailure(diagnostic);
            }

            @Override
            public void onDisconnected(String reason) {
                disconnectActiveSession(reason);
            }
        });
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

    public void sendRemoteInput(RemoteInputEvent event) {
        try {
            event.sequenceId = inputSeq.getAndIncrement();
            byte[] data = event.toBytes();
            if (directTransport.isConnected()) {
                directTransport.sendEncryptedFrame(Ipv6DirectTransport.CHANNEL_INPUT, data);
            } else if (webRtcManager != null) {
                webRtcManager.sendDataChannelBytes(data);
            }
        } catch (Exception ignored) {
        }
    }

    public void sendVideoPacket(byte[] packet) {
        if (directTransport.isConnected()) {
            bytesTransferred += packet.length;
            directTransport.sendEncryptedFrame(Ipv6DirectTransport.CHANNEL_VIDEO, packet);
        }
    }

    public void attachActiveEncoder(H264VideoEncoder encoder) {
        this.activeEncoder = encoder;
    }

    public void publishEncoderTelemetry(H264VideoEncoder.TelemetrySnapshot telemetry) {
        this.lastFps = telemetry.actualFps;
        if (observer != null) observer.onTelemetryUpdated(telemetry);
    }

    public void disconnectActiveSession(String reason) {
        RonRemoteAccessibilityService.setSessionAuthorized(false);
        audioManager.stop();
        directTransport.stop();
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
        entry.peerIpv6 = peerDevice != null ? peerDevice.ipv6Address : "";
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
        return directTransport.isConnected();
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
