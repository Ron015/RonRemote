package com.ronremote.webrtc_signaling;

import android.content.Context;
import android.content.Intent;
import android.media.projection.MediaProjection;
import android.util.Log;

import org.webrtc.CandidatePairChangeEvent;
import org.webrtc.DataChannel;
import org.webrtc.DefaultVideoDecoderFactory;
import org.webrtc.DefaultVideoEncoderFactory;
import org.webrtc.EglBase;
import org.webrtc.IceCandidate;
import org.webrtc.MediaConstraints;
import org.webrtc.MediaStream;
import org.webrtc.MediaStreamTrack;
import org.webrtc.PeerConnection;
import org.webrtc.PeerConnectionFactory;
import org.webrtc.RTCStatsCollectorCallback;
import org.webrtc.RtpParameters;
import org.webrtc.RtpReceiver;
import org.webrtc.RtpSender;
import org.webrtc.RtpTransceiver;
import org.webrtc.ScreenCapturerAndroid;
import org.webrtc.SdpObserver;
import org.webrtc.SessionDescription;
import org.webrtc.SurfaceTextureHelper;
import org.webrtc.VideoCapturer;
import org.webrtc.VideoSource;
import org.webrtc.VideoTrack;

import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Pure-Java WebRTC core manager responsible for:
 * - One-time thread-safe initialization of {@link PeerConnectionFactory} with low-latency H.264
 *   hardware acceleration and shared {@link EglBase} OpenGL context.
 * - Creating and configuring low-latency {@link PeerConnection} instances (Unified Plan,
 *   MAXBUNDLE, RTCP-MUX, continual ICE gathering, pre-allocated ICE candidate pool).
 * - Managing multi-subscriber {@link PeerConnection.Observer} callbacks, SDP lifecycle,
 *   pending remote ICE candidate buffering (flushed automatically once remote SDP is set),
 *   low-latency DataChannels, and optional native MediaProjection {@link VideoTrack} capture.
 */
public class WebRTCManager {

    private static final String TAG = "WebRTCManager";
    private static final String LOW_LATENCY_FIELD_TRIALS =
            "WebRTC-H264HighProfile/Enabled/"
                    + "WebRTC-FlexFEC-03-Advertised/Enabled/"
                    + "WebRTC-ZeroPlayoutDelay/min_pacing:0ms,max_decode_queue_size:5/";

    private static final String SCREEN_TRACK_ID = "ronremote_screen_video";
    private static final String SCREEN_STREAM_ID = "ronremote_screen_stream";

    private static final AtomicBoolean FACTORY_GLOBALS_INITIALIZED = new AtomicBoolean(false);

    /**
     * Observer interface receiving normalized PeerConnection, ICE, track, and DataChannel events.
     */
    public interface WebRTCObserver {
        default void onSignalingStateChanged(PeerConnection.SignalingState state) {}
        default void onIceConnectionStateChanged(PeerConnection.IceConnectionState state, String diagnostic) {}
        default void onConnectionStateChanged(PeerConnection.PeerConnectionState state) {}
        default void onIceGatheringStateChanged(PeerConnection.IceGatheringState state) {}
        default void onLocalIceCandidate(IceCandidate candidate) {}
        default void onIceCandidatesRemoved(IceCandidate[] candidates) {}
        default void onSelectedCandidatePairChanged(CandidatePairChangeEvent event) {}
        default void onRenegotiationNeeded() {}
        default void onRemoteVideoTrackReceived(VideoTrack videoTrack) {}
        default void onDataChannelReceived(DataChannel dataChannel) {}
        default void onDataChannelStateChanged(DataChannel dataChannel, DataChannel.State state) {}
        default void onDataChannelMessage(DataChannel dataChannel, byte[] data, boolean binary) {}
        default void onLocalDescriptionCreated(SessionDescription sdp) {}
        default void onSdpError(String operation, String error) {}
    }

    private final Context appContext;
    private final CopyOnWriteArrayList<WebRTCObserver> observers = new CopyOnWriteArrayList<>();
    private final CopyOnWriteArrayList<IceCandidate> pendingRemoteCandidates = new CopyOnWriteArrayList<>();

    private EglBase eglBase;
    private PeerConnectionFactory peerConnectionFactory;
    private PeerConnection peerConnection;
    private DataChannel primaryDataChannel;

    // Optional native screen-mirroring VideoTrack pipeline
    private SurfaceTextureHelper surfaceTextureHelper;
    private VideoCapturer screenCapturer;
    private VideoSource screenVideoSource;
    private VideoTrack localScreenVideoTrack;
    private RtpSender screenVideoSender;

    private volatile boolean remoteDescriptionSet = false;
    private volatile boolean disposed = false;
    private int localCandidateCount = 0;

    public WebRTCManager(Context context) {
        this.appContext = context.getApplicationContext();
        initializePeerConnectionFactory();
    }

    /**
     * Initializes global WebRTC native libraries once and creates a hardware-accelerated
     * {@link PeerConnectionFactory} tuned for low-latency Android screen mirroring.
     */
    public synchronized void initializePeerConnectionFactory() {
        if (peerConnectionFactory != null) {
            return;
        }
        disposed = false;

        if (FACTORY_GLOBALS_INITIALIZED.compareAndSet(false, true)) {
            PeerConnectionFactory.InitializationOptions initOptions =
                    PeerConnectionFactory.InitializationOptions.builder(appContext)
                            .setFieldTrials(LOW_LATENCY_FIELD_TRIALS)
                            .setEnableInternalTracer(false)
                            .createInitializationOptions();
            PeerConnectionFactory.initialize(initOptions);
        }

        if (eglBase == null) {
            eglBase = EglBase.create();
        }

        DefaultVideoEncoderFactory encoderFactory = new DefaultVideoEncoderFactory(
                eglBase.getEglBaseContext(),
                /* enableIntelVp8Encoder= */ true,
                /* enableH264HighProfile= */ true
        );
        DefaultVideoDecoderFactory decoderFactory = new DefaultVideoDecoderFactory(
                eglBase.getEglBaseContext()
        );

        PeerConnectionFactory.Options factoryOptions = new PeerConnectionFactory.Options();
        factoryOptions.disableEncryption = false;
        factoryOptions.disableNetworkMonitor = false;

        peerConnectionFactory = PeerConnectionFactory.builder()
                .setOptions(factoryOptions)
                .setVideoEncoderFactory(encoderFactory)
                .setVideoDecoderFactory(decoderFactory)
                .createPeerConnectionFactory();
    }

    public void addObserver(WebRTCObserver observer) {
        if (observer != null) {
            observers.addIfAbsent(observer);
        }
    }

    public void removeObserver(WebRTCObserver observer) {
        if (observer != null) {
            observers.remove(observer);
        }
    }

    public void clearObservers() {
        observers.clear();
    }

    public EglBase.Context getEglBaseContext() {
        return eglBase != null ? eglBase.getEglBaseContext() : null;
    }

    public PeerConnectionFactory getPeerConnectionFactory() {
        return peerConnectionFactory;
    }

    public PeerConnection getPeerConnection() {
        return peerConnection;
    }

    /**
     * Creates a new low-latency {@link PeerConnection} using the provided ICE servers and registers
     * the centralized {@link PeerConnection.Observer}. Any previous PeerConnection is closed first.
     */
    public synchronized PeerConnection createPeerConnection(List<PeerConnection.IceServer> iceServers) {
        if (disposed || peerConnectionFactory == null) {
            initializePeerConnectionFactory();
        }
        closePeerConnection();

        List<PeerConnection.IceServer> resolvedServers =
                (iceServers != null && !iceServers.isEmpty()) ? iceServers : buildDefaultStunServers();

        PeerConnection.RTCConfiguration rtcConfig = new PeerConnection.RTCConfiguration(resolvedServers);
        rtcConfig.sdpSemantics = PeerConnection.SdpSemantics.UNIFIED_PLAN;
        rtcConfig.bundlePolicy = PeerConnection.BundlePolicy.MAXBUNDLE;
        rtcConfig.rtcpMuxPolicy = PeerConnection.RtcpMuxPolicy.REQUIRE;
        rtcConfig.iceTransportsType = PeerConnection.IceTransportsType.ALL;
        rtcConfig.continualGatheringPolicy = PeerConnection.ContinualGatheringPolicy.GATHER_CONTINUALLY;
        rtcConfig.keyType = PeerConnection.KeyType.ECDSA;
        rtcConfig.iceCandidatePoolSize = 2;

        remoteDescriptionSet = false;
        localCandidateCount = 0;
        pendingRemoteCandidates.clear();

        peerConnection = peerConnectionFactory.createPeerConnection(rtcConfig, new InternalPeerConnectionObserver());
        if (peerConnection == null) {
            notifySdpError("createPeerConnection", "PeerConnectionFactory returned null PeerConnection");
        }
        return peerConnection;
    }

    /**
     * Creates an ordered reliable DataChannel (for control, input, file transfers, and encrypted frames).
     */
    public synchronized DataChannel createReliableDataChannel(String label) {
        if (peerConnection == null) {
            return null;
        }
        DataChannel.Init init = new DataChannel.Init();
        init.ordered = true;
        DataChannel dc = peerConnection.createDataChannel(label, init);
        if (dc != null) {
            bindDataChannel(dc, true);
        }
        return dc;
    }

    /**
     * Creates an unordered, low-latency DataChannel (no head-of-line blocking) suitable for
     * real-time screen mirroring packets or telemetry updates.
     */
    public synchronized DataChannel createLowLatencyDataChannel(String label, int maxRetransmits) {
        if (peerConnection == null) {
            return null;
        }
        DataChannel.Init init = new DataChannel.Init();
        init.ordered = false;
        init.maxRetransmits = Math.max(0, maxRetransmits);
        DataChannel dc = peerConnection.createDataChannel(label, init);
        if (dc != null) {
            bindDataChannel(dc, false);
        }
        return dc;
    }

    /**
     * Attaches a MediaProjection-backed {@link ScreenCapturerAndroid} as a native WebRTC
     * {@link VideoTrack} with low-latency framerate-preservation encoding parameters.
     */
    public synchronized VideoTrack attachScreenCaptureTrack(
            Intent mediaProjectionPermissionResultData,
            int width,
            int height,
            int fps,
            int maxBitrateBps,
            MediaProjection.Callback projectionCallback
    ) {
        if (peerConnectionFactory == null || peerConnection == null || mediaProjectionPermissionResultData == null) {
            return null;
        }
        releaseScreenCaptureTrack();

        MediaProjection.Callback safeCallback = projectionCallback != null
                ? projectionCallback
                : new MediaProjection.Callback() {
                    @Override
                    public void onStop() {
                        releaseScreenCaptureTrack();
                    }
                };

        screenCapturer = new ScreenCapturerAndroid(mediaProjectionPermissionResultData, safeCallback);
        surfaceTextureHelper = SurfaceTextureHelper.create("RonRemoteScreenCapture", eglBase.getEglBaseContext());
        screenVideoSource = peerConnectionFactory.createVideoSource(/* isScreencast= */ true);
        screenCapturer.initialize(surfaceTextureHelper, appContext, screenVideoSource.getCapturerObserver());
        screenCapturer.startCapture(width, height, fps);

        localScreenVideoTrack = peerConnectionFactory.createVideoTrack(SCREEN_TRACK_ID, screenVideoSource);
        localScreenVideoTrack.setEnabled(true);
        screenVideoSender = peerConnection.addTrack(
                localScreenVideoTrack,
                Collections.singletonList(SCREEN_STREAM_ID)
        );
        applyLowLatencyVideoBitrate(Math.max(300_000, maxBitrateBps / 4), maxBitrateBps, fps);
        return localScreenVideoTrack;
    }

    /**
     * Dynamically updates resolution/framerate of an active screen capture track without renegotiation.
     */
    public synchronized void updateScreenCaptureFormat(int width, int height, int fps) {
        if (screenCapturer != null) {
            screenCapturer.changeCaptureFormat(width, height, fps);
        }
    }

    /**
     * Applies low-latency bitrate and framerate-priority parameters on the active video {@link RtpSender}.
     */
    public synchronized void applyLowLatencyVideoBitrate(int minBitrateBps, int maxBitrateBps, int maxFramerate) {
        if (screenVideoSender == null) {
            return;
        }
        RtpParameters params = screenVideoSender.getParameters();
        if (params == null || params.encodings == null || params.encodings.isEmpty()) {
            return;
        }
        params.degradationPreference = RtpParameters.DegradationPreference.MAINTAIN_FRAMERATE;
        for (RtpParameters.Encoding encoding : params.encodings) {
            encoding.minBitrateBps = minBitrateBps;
            encoding.maxBitrateBps = maxBitrateBps;
            encoding.maxFramerate = maxFramerate;
        }
        screenVideoSender.setParameters(params);
    }

    public synchronized void createOffer(boolean iceRestart) {
        if (peerConnection == null) {
            notifySdpError("createOffer", "PeerConnection is not initialized");
            return;
        }
        MediaConstraints constraints = buildSdpConstraints(iceRestart);
        peerConnection.createOffer(new SimpleSdpObserver("createOffer") {
            @Override
            public void onCreateSuccess(SessionDescription sdp) {
                setLocalDescriptionInternal(sdp);
            }
        }, constraints);
    }

    public synchronized void createAnswer() {
        if (peerConnection == null) {
            notifySdpError("createAnswer", "PeerConnection is not initialized");
            return;
        }
        MediaConstraints constraints = buildSdpConstraints(false);
        peerConnection.createAnswer(new SimpleSdpObserver("createAnswer") {
            @Override
            public void onCreateSuccess(SessionDescription sdp) {
                setLocalDescriptionInternal(sdp);
            }
        }, constraints);
    }

    private synchronized void setLocalDescriptionInternal(SessionDescription sdp) {
        if (peerConnection == null) {
            return;
        }
        peerConnection.setLocalDescription(new SimpleSdpObserver("setLocalDescription") {
            @Override
            public void onSetSuccess() {
                for (WebRTCObserver observer : observers) {
                    observer.onLocalDescriptionCreated(sdp);
                }
            }
        }, sdp);
    }

    public synchronized void setRemoteDescription(SessionDescription remoteSdp, Runnable onSuccess) {
        if (peerConnection == null || remoteSdp == null) {
            notifySdpError("setRemoteDescription", "PeerConnection or remote SDP is null");
            return;
        }
        peerConnection.setRemoteDescription(new SimpleSdpObserver("setRemoteDescription") {
            @Override
            public void onSetSuccess() {
                remoteDescriptionSet = true;
                flushPendingRemoteCandidates();
                if (onSuccess != null) {
                    onSuccess.run();
                }
            }
        }, remoteSdp);
    }

    /**
     * Adds a remote ICE candidate immediately if remote SDP is already applied, or buffers it
     * until {@link #setRemoteDescription(SessionDescription, Runnable)} completes.
     */
    public synchronized void addRemoteIceCandidate(IceCandidate candidate) {
        if (candidate == null || candidate.sdp == null) {
            return;
        }
        if (peerConnection != null && remoteDescriptionSet) {
            peerConnection.addIceCandidate(candidate);
        } else {
            pendingRemoteCandidates.add(candidate);
        }
    }

    private synchronized void flushPendingRemoteCandidates() {
        if (peerConnection == null || pendingRemoteCandidates.isEmpty()) {
            return;
        }
        for (IceCandidate candidate : pendingRemoteCandidates) {
            peerConnection.addIceCandidate(candidate);
        }
        pendingRemoteCandidates.clear();
    }

    public synchronized void restartIce() {
        if (peerConnection != null) {
            peerConnection.restartIce();
            createOffer(true);
        }
    }

    public void getConnectionStats(RTCStatsCollectorCallback callback) {
        PeerConnection pc = this.peerConnection;
        if (pc != null && callback != null) {
            pc.getStats(callback);
        }
    }

    public synchronized boolean sendPrimaryData(byte[] data) {
        if (primaryDataChannel == null || primaryDataChannel.state() != DataChannel.State.OPEN || data == null) {
            return false;
        }
        return primaryDataChannel.send(new DataChannel.Buffer(ByteBuffer.wrap(data), true));
    }

    public long getPrimaryBufferedAmount() {
        DataChannel dc = this.primaryDataChannel;
        return dc != null ? dc.bufferedAmount() : 0L;
    }

    public boolean isPrimaryDataChannelOpen() {
        DataChannel dc = this.primaryDataChannel;
        return dc != null && dc.state() == DataChannel.State.OPEN;
    }

    public int getLocalCandidateCount() {
        return localCandidateCount;
    }

    private void bindDataChannel(DataChannel dc, boolean setAsPrimary) {
        if (setAsPrimary || primaryDataChannel == null) {
            primaryDataChannel = dc;
        }
        dc.registerObserver(new DataChannel.Observer() {
            @Override
            public void onBufferedAmountChange(long previousAmount) {}

            @Override
            public void onStateChange() {
                DataChannel.State state = dc.state();
                for (WebRTCObserver observer : observers) {
                    observer.onDataChannelStateChanged(dc, state);
                }
            }

            @Override
            public void onMessage(DataChannel.Buffer buffer) {
                ByteBuffer dataBuffer = buffer.data;
                byte[] bytes = new byte[dataBuffer.remaining()];
                dataBuffer.get(bytes);
                for (WebRTCObserver observer : observers) {
                    observer.onDataChannelMessage(dc, bytes, buffer.binary);
                }
            }
        });
        if (dc.state() == DataChannel.State.OPEN) {
            for (WebRTCObserver observer : observers) {
                observer.onDataChannelStateChanged(dc, DataChannel.State.OPEN);
            }
        }
    }

    private MediaConstraints buildSdpConstraints(boolean iceRestart) {
        MediaConstraints constraints = new MediaConstraints();
        if (iceRestart) {
            constraints.mandatory.add(new MediaConstraints.KeyValuePair("IceRestart", "true"));
        }
        return constraints;
    }

    public static List<PeerConnection.IceServer> buildDefaultStunServers() {
        List<PeerConnection.IceServer> servers = new ArrayList<>();
        servers.add(PeerConnection.IceServer.builder("stun:stun.l.google.com:19302").createIceServer());
        servers.add(PeerConnection.IceServer.builder("stun:stun1.l.google.com:19302").createIceServer());
        servers.add(PeerConnection.IceServer.builder("stun:stun2.l.google.com:19302").createIceServer());
        servers.add(PeerConnection.IceServer.builder("stun:stun.cloudflare.com:3478").createIceServer());
        return servers;
    }

    public synchronized void releaseScreenCaptureTrack() {
        if (screenCapturer != null) {
            try {
                screenCapturer.stopCapture();
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            } catch (Exception ignored) {
            }
            screenCapturer.dispose();
            screenCapturer = null;
        }
        if (localScreenVideoTrack != null) {
            localScreenVideoTrack.dispose();
            localScreenVideoTrack = null;
        }
        if (screenVideoSource != null) {
            screenVideoSource.dispose();
            screenVideoSource = null;
        }
        if (surfaceTextureHelper != null) {
            surfaceTextureHelper.dispose();
            surfaceTextureHelper = null;
        }
        screenVideoSender = null;
    }

    /**
     * Closes the active PeerConnection, DataChannel, and capture track while keeping
     * {@link PeerConnectionFactory} and {@link EglBase} warm for immediate reconnection.
     */
    public synchronized void closePeerConnection() {
        remoteDescriptionSet = false;
        pendingRemoteCandidates.clear();
        releaseScreenCaptureTrack();

        if (primaryDataChannel != null) {
            try {
                primaryDataChannel.unregisterObserver();
                primaryDataChannel.close();
            } catch (Exception ignored) {
            }
            primaryDataChannel = null;
        }
        if (peerConnection != null) {
            try {
                peerConnection.close();
            } catch (Exception ignored) {
            }
            peerConnection = null;
        }
    }

    /**
     * Completely disposes the PeerConnection, PeerConnectionFactory, and shared EglBase.
     */
    public synchronized void release() {
        disposed = true;
        closePeerConnection();
        clearObservers();
        if (peerConnectionFactory != null) {
            peerConnectionFactory.dispose();
            peerConnectionFactory = null;
        }
        if (eglBase != null) {
            eglBase.release();
            eglBase = null;
        }
    }

    private void notifySdpError(String operation, String error) {
        Log.e(TAG, operation + " failed: " + error);
        for (WebRTCObserver observer : observers) {
            observer.onSdpError(operation, error);
        }
    }

    private class InternalPeerConnectionObserver implements PeerConnection.Observer {
        @Override
        public void onSignalingChange(PeerConnection.SignalingState signalingState) {
            for (WebRTCObserver observer : observers) {
                observer.onSignalingStateChanged(signalingState);
            }
        }

        @Override
        public void onIceConnectionChange(PeerConnection.IceConnectionState newState) {
            String diagnostic;
            if (newState == PeerConnection.IceConnectionState.CONNECTED
                    || newState == PeerConnection.IceConnectionState.COMPLETED) {
                diagnostic = "WebRTC link established via Firebase signaling (" + localCandidateCount + " ICE candidates).";
            } else if (newState == PeerConnection.IceConnectionState.FAILED) {
                diagnostic = "WebRTC ICE negotiation failed. Add TURN credentials in Firebase webrtcConfig/iceServers or tap Retry.";
            } else if (newState == PeerConnection.IceConnectionState.DISCONNECTED) {
                diagnostic = "WebRTC peer disconnected; awaiting ICE recovery...";
            } else {
                diagnostic = "Firebase WebRTC ICE state: " + newState.name();
            }
            for (WebRTCObserver observer : observers) {
                observer.onIceConnectionStateChanged(newState, diagnostic);
            }
        }

        @Override
        public void onConnectionChange(PeerConnection.PeerConnectionState newState) {
            for (WebRTCObserver observer : observers) {
                observer.onConnectionStateChanged(newState);
            }
        }

        @Override
        public void onIceConnectionReceivingChange(boolean receiving) {}

        @Override
        public void onIceGatheringChange(PeerConnection.IceGatheringState iceGatheringState) {
            for (WebRTCObserver observer : observers) {
                observer.onIceGatheringStateChanged(iceGatheringState);
            }
        }

        @Override
        public void onIceCandidate(IceCandidate iceCandidate) {
            if (iceCandidate == null || iceCandidate.sdp == null) {
                return;
            }
            localCandidateCount++;
            for (WebRTCObserver observer : observers) {
                observer.onLocalIceCandidate(iceCandidate);
            }
        }

        @Override
        public void onIceCandidatesRemoved(IceCandidate[] iceCandidates) {
            for (WebRTCObserver observer : observers) {
                observer.onIceCandidatesRemoved(iceCandidates);
            }
        }

        @Override
        public void onSelectedCandidatePairChanged(CandidatePairChangeEvent event) {
            for (WebRTCObserver observer : observers) {
                observer.onSelectedCandidatePairChanged(event);
            }
        }

        @Override
        public void onAddStream(MediaStream mediaStream) {
            if (mediaStream != null && mediaStream.videoTracks != null && !mediaStream.videoTracks.isEmpty()) {
                VideoTrack track = mediaStream.videoTracks.get(0);
                for (WebRTCObserver observer : observers) {
                    observer.onRemoteVideoTrackReceived(track);
                }
            }
        }

        @Override
        public void onRemoveStream(MediaStream mediaStream) {}

        @Override
        public void onDataChannel(DataChannel dataChannel) {
            bindDataChannel(dataChannel, true);
            for (WebRTCObserver observer : observers) {
                observer.onDataChannelReceived(dataChannel);
            }
        }

        @Override
        public void onRenegotiationNeeded() {
            for (WebRTCObserver observer : observers) {
                observer.onRenegotiationNeeded();
            }
        }

        @Override
        public void onAddTrack(RtpReceiver receiver, MediaStream[] mediaStreams) {
            if (receiver != null) {
                MediaStreamTrack track = receiver.track();
                if (track instanceof VideoTrack) {
                    for (WebRTCObserver observer : observers) {
                        observer.onRemoteVideoTrackReceived((VideoTrack) track);
                    }
                }
            }
        }

        @Override
        public void onTrack(RtpTransceiver transceiver) {
            if (transceiver != null && transceiver.getReceiver() != null) {
                MediaStreamTrack track = transceiver.getReceiver().track();
                if (track instanceof VideoTrack) {
                    for (WebRTCObserver observer : observers) {
                        observer.onRemoteVideoTrackReceived((VideoTrack) track);
                    }
                }
            }
        }
    }

    private class SimpleSdpObserver implements SdpObserver {
        private final String operation;

        SimpleSdpObserver(String operation) {
            this.operation = operation;
        }

        @Override
        public void onCreateSuccess(SessionDescription sdp) {}

        @Override
        public void onSetSuccess() {}

        @Override
        public void onCreateFailure(String error) {
            notifySdpError(operation, error);
        }

        @Override
        public void onSetFailure(String error) {
            notifySdpError(operation, error);
        }
    }
}
