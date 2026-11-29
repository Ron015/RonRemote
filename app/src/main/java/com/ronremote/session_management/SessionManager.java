package com.ronremote.session_management;

import android.content.Context;
import android.content.SharedPreferences;

import com.google.firebase.database.ValueEventListener;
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
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Central coordinator for RonRemote remote-control sessions.
 * Synchronizes Host approval & ServerSocket binding via Firebase BEFORE Controller connects,
 * coordinates automatic Host WebRTC IPv6 response if direct TCP is blocked, and handles
 * SPS/PPS + IDR Keyframe resynchronization so RemoteViewerActivity renders immediately.
 */
public class SessionManager {

    private static final String PREFS_SETTINGS = "ronremote_session_settings";
    private static final byte CONTROL_REQUEST_KEYFRAME = 0x01;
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
    private final AtomicBoolean controllerDialStarted = new AtomicBoolean(false);
    private final AtomicBoolean webRtcStartedForSession = new AtomicBoolean(false);

    private WebRtcIpv6Manager webRtcManager;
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

    /**
     * Controller-side session initiation.
     * Publishes a PENDING request and waits until the Host approves and confirms its IPv6 ServerSocket
     * is actively bound (status == HOST_READY) before opening the TCP socket, preventing CONNECTION_REFUSED.
     */
    public void initiateControllerSession(DeviceEntity targetDevice) {
        clearSessionStatusListener();
        directTransport.stop();
        controllerDialStarted.set(false);
        webRtcStartedForSession.set(false);
        webRtcDataChannelOpen = false;

        this.peerDevice = targetDevice;
        this.activeRole = "CONTROLLER";
        this.activeSessionId = "sess_" + UUID.randomUUID().toString().replace("-", "").substring(0, 12);
        this.sessionStartedAt = System.currentTimeMillis();
        this.bytesTransferred = 0;

        final long expiresAt = sessionStartedAt + (getSessionTimeoutMinutes() * 60_000L);
        final String sessionToken = keystoreManager.generateSecureSessionToken();
        final String localId = keystoreManager.getOrCreateLocalDeviceId();
        final Ipv6AddressDetector.Ipv6Snapshot localSnap = ipv6Detector.detectCurrentSnapshot();

        FirebaseSignalingRepository.SessionRequest req = new FirebaseSignalingRepository.SessionRequest();
        req.sessionId = activeSessionId;
        req.controllerDeviceId = localId;
        req.controllerName = android.os.Build.MODEL;
        req.controllerIpv6 = localSnap.preferredGlobalIpv6;
        req.controllerPort = Ipv6DirectTransport.DEFAULT_LISTEN_PORT;
        req.targetDeviceId = targetDevice.deviceId;
        req.hostIpv6 = targetDevice.ipv6Address;
        req.hostPort = targetDevice.ipv6Port > 0 ? targetDevice.ipv6Port : Ipv6DirectTransport.DEFAULT_LISTEN_PORT;
        req.sessionToken = sessionToken;
        req.status = "PENDING";
        req.createdAt = sessionStartedAt;
        req.expiresAt = expiresAt;

        notifyState("Signaling", "Sending authenticated session request via Firebase...");
        signalingRepo.createSessionRequest(req, () -> {
            notifyState("Waiting for Host Approval",
                    "Tap 'Approve & Share Screen' on " + targetDevice.deviceName
                            + ". Direct IPv6 connection will start automatically once the Host socket is ready.");

            activeSessionStatusListener = signalingRepo.observeSession(activeSessionId, updated -> {
                if (updated == null || updated.status == null) return;
                if ("HOST_READY".equals(updated.status) || "APPROVED".equals(updated.status)) {
                    if (controllerDialStarted.compareAndSet(false, true)) {
                        String hostIp = (updated.hostIpv6 != null && !updated.hostIpv6.isEmpty())
                                ? updated.hostIpv6
                                : targetDevice.ipv6Address;
                        int hostPort = updated.hostPort > 0
                                ? updated.hostPort
                                : (targetDevice.ipv6Port > 0 ? targetDevice.ipv6Port : Ipv6DirectTransport.DEFAULT_LISTEN_PORT);
                        targetDevice.ipv6Address = hostIp;
                        targetDevice.ipv6Port = hostPort;

                        Ipv6AddressDetector.Ipv6Snapshot freshLocal = ipv6Detector.detectCurrentSnapshot();
                        notifyState("Connecting Direct IPv6",
                                "Host approved. Connecting to [" + hostIp + "]:" + hostPort + "...");
                        directTransport.connectDirectToHost(
                                freshLocal,
                                hostIp,
                                hostPort,
                                localId,
                                targetDevice.deviceId,
                                sessionToken,
                                expiresAt
                        );
                    }
                } else if ("REJECTED".equals(updated.status)) {
                    disconnectActiveSession("Host rejected the remote access request.");
                } else if ("ENDED".equals(updated.status) && directTransport.isConnected()) {
                    disconnectActiveSession("Host ended the session.");
                }
            });
        });
    }

    /**
     * Host-side session acceptance.
     * Binds the IPv6 ServerSocket FIRST, then marks HOST_READY in Firebase with the freshly detected
     * global IPv6 address so the Controller never connects before the port is open.
     */
    public void acceptIncomingHostSession(FirebaseSignalingRepository.SessionRequest request) {
        clearSessionStatusListener();
        webRtcStartedForSession.set(false);
        webRtcDataChannelOpen = false;

        this.activeSessionId = request.sessionId;
        this.activeRole = "HOST";
        this.sessionStartedAt = System.currentTimeMillis();
        this.bytesTransferred = 0;

        DeviceEntity controller = new DeviceEntity();
        controller.deviceId = request.controllerDeviceId;
        controller.deviceName = request.controllerName;
        controller.ipv6Address = request.controllerIpv6;
        this.peerDevice = controller;

        RonRemoteAccessibilityService.setSessionAuthorized(true);

        final String localDeviceId = keystoreManager.getOrCreateLocalDeviceId();
        final Ipv6AddressDetector.Ipv6Snapshot freshHostSnap = ipv6Detector.detectCurrentSnapshot();
        final int listenPort = Ipv6DirectTransport.DEFAULT_LISTEN_PORT;

        notifyState("Starting Host Socket", "Binding IPv6 listener on port " + listenPort + "...");

        directTransport.startHostListener(
                listenPort,
                localDeviceId,
                request.controllerDeviceId,
                request.sessionToken,
                request.expiresAt,
                () -> {
                    signalingRepo.markSessionHostReady(
                            request.sessionId,
                            freshHostSnap.preferredGlobalIpv6,
                            listenPort
                    );
                    notifyState("Host Ready",
                            "Listening on [" + freshHostSnap.preferredGlobalIpv6 + "]:" + listenPort
                                    + " for " + request.controllerName);
                }
        );

        // Observe session so Host automatically answers WebRTC IPv6 ICE if Controller hits a TCP firewall
        activeSessionStatusListener = signalingRepo.observeSession(request.sessionId, updated -> {
            if (updated == null || updated.status == null) return;
            if ("WEBRTC_REQUESTED".equals(updated.status)
                    && webRtcStartedForSession.compareAndSet(false, true)) {
                startWebRtcIpv6Attempt(false);
            } else if ("ENDED".equals(updated.status) && activeSessionId != null) {
                disconnectActiveSession("Controller ended the session.");
            }
        });
    }

    public void retryDirectIpv6Connection() {
        if (!"CONTROLLER".equals(activeRole) || peerDevice == null) {
            return;
        }
        if (!controllerDialStarted.get()) {
            notifyState("Waiting for Host Approval",
                    "Waiting for " + peerDevice.deviceName + " to tap 'Approve & Share Screen'.");
            return;
        }
        Ipv6AddressDetector.Ipv6Snapshot freshLocal = ipv6Detector.detectCurrentSnapshot();
        notifyState("Retrying Direct IPv6",
                "Re-attempting direct IPv6 connection to [" + peerDevice.ipv6Address + "]...");
        directTransport.attemptReconnect(freshLocal, peerDevice.ipv6Address);
    }

    public void startWebRtcIpv6Attempt(boolean isInitiator) {
        if (activeSessionId == null) return;
        if (isInitiator && !controllerDialStarted.get()) {
            notifyState("Waiting for Host Approval",
                    "Please approve the incoming request on the Host device before starting WebRTC IPv6 ICE.");
            return;
        }
        if (!directTransport.isConnected()) {
            directTransport.stop();
        }
        if (isInitiator) {
            signalingRepo.updateSessionStatus(activeSessionId, "WEBRTC_REQUESTED");
        }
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
                        if (data == null || data.length < 2) return;
                        byte channelType = data[0];
                        byte[] payload = new byte[data.length - 1];
                        System.arraycopy(data, 1, payload, 0, payload.length);
                        dispatchIncomingFrame(channelType, payload);
                    }

                    @Override
                    public void onDataChannelOpen() {
                        webRtcDataChannelOpen = true;
                        notifyState("Connected (WebRTC IPv6)", "Direct IPv6 WebRTC DataChannel active.");
                        if ("HOST".equals(activeRole) && activeEncoder != null) {
                            activeEncoder.resendConfigAndKeyFrame();
                        }
                    }
                });
    }

    private void wireTransportCallbacks() {
        directTransport.setListener(new Ipv6DirectTransport.TransportListener() {
            @Override
            public void onConnected(String remoteIpv6, int remotePort) {
                notifyState("Connected (Direct IPv6)", "AES-256-GCM tunnel active with [" + remoteIpv6 + "]:" + remotePort);
                if ("HOST".equals(activeRole) && activeEncoder != null) {
                    activeEncoder.resendConfigAndKeyFrame();
                }
            }

            @Override
            public void onFrameReceived(byte channelType, byte[] payload) {
                dispatchIncomingFrame(channelType, payload);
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
        if (directTransport.isConnected()) {
            bytesTransferred += payload.length;
            directTransport.sendEncryptedFrame(channelType, payload);
        } else if (webRtcDataChannelOpen && webRtcManager != null && payload.length <= 240 * 1024) {
            byte[] wrapped = new byte[1 + payload.length];
            wrapped[0] = channelType;
            System.arraycopy(payload, 0, wrapped, 1, payload.length);
            bytesTransferred += payload.length;
            webRtcManager.sendDataChannelBytes(wrapped);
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
        RonRemoteAccessibilityService.setSessionAuthorized(false);
        audioManager.stop();
        directTransport.stop();
        webRtcDataChannelOpen = false;
        controllerDialStarted.set(false);
        webRtcStartedForSession.set(false);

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
        return directTransport.isConnected() || webRtcDataChannelOpen;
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
