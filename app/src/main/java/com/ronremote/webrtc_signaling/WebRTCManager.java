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
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Pure-Java WebRTC core manager responsible for:
 * - Thread-safe initialization of {@link PeerConnectionFactory} with H.264 hardware acceleration
 *   and shared {@link EglBase} OpenGL context.
 * - Deadlock-free serialized execution of all {@link PeerConnection} JNI operations on a dedicated
 *   single-threaded executor (never holding Java monitors across native signaling_thread calls).
 * - Multi-subscriber {@link PeerConnection.Observer} callbacks, SDP lifecycle, pending remote ICE
 *   candidate buffering, low-latency DataChannels, and optional MediaProjection {@link VideoTrack}.
 */
public class WebRTCManager {

    private static final String TAG = "WebRTCManager";
    private static final String STABLE_FIELD_TRIALS = "WebRTC-H264HighProfile/Enabled/";
    private static final String SCREEN_TRACK_ID = "ronremote_screen_video";
    private static final String SCREEN_STREAM_ID = "ronremote_screen_stream";

    private static final AtomicBoolean FACTORY_GLOBALS_INITIALIZED = new AtomicBoolean(false);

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
    private final ExecutorService rtcExecutor = Executors.newSingleThreadExecutor();
    private final CopyOnWriteArrayList<WebRTCObserver> observers = new CopyOnWriteArrayList<>();
    private final CopyOnWriteArrayList<IceCandidate> pendingRemoteCandidates = new CopyOnWriteArrayList<>();
    private final AtomicInteger localCandidateCount = new AtomicInteger(0);
    private final AtomicInteger remoteCandidateCount = new AtomicInteger(0);

    private volatile EglBase eglBase;
    private volatile PeerConnectionFactory peerConnectionFactory;
    private volatile PeerConnection peerConnection;
    private volatile DataChannel primaryDataChannel;

    // Optional native screen-mirroring VideoTrack pipeline
    private SurfaceTextureHelper surfaceTextureHelper;
    private VideoCapturer screenCapturer;
    private VideoSource screenVideoSource;
    private VideoTrack localScreenVideoTrack;
    private RtpSender screenVideoSender;

    private volatile boolean remoteDescriptionSet = false;
    private volatile boolean disposed = false;

    public WebRTCManager(Context context) {
        this.appContext = context.getApplicationContext();
        rtcExecutor.execute(this::initializePeerConnectionFactoryInternal);
    }

    /**
     * Initializes global WebRTC native libraries once and creates a hardware-accelerated
     * {@link PeerConnectionFactory}. Runs safely on the serialized RTC executor.
     */
    public void initializePeerConnectionFactory() {
        rtcExecutor.execute(this::initializePeerConnectionFactoryInternal);
    }

    private void initializePeerConnectionFactoryInternal() {
        if (peerConnectionFactory != null) {
            return;
        }
        try {
            disposed = false;
            if (FACTORY_GLOBALS_INITIALIZED.compareAndSet(false, true)) {
                PeerConnectionFactory.InitializationOptions initOptions =
                        PeerConnectionFactory.InitializationOptions.builder(appContext)
                                .setFieldTrials(STABLE_FIELD_TRIALS)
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
        } catch (Throwable t) {
            notifySdpError("initializePeerConnectionFactory",
                    t.getClass().getSimpleName() + ": " + t.getMessage());
        }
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
        EglBase eb = this.eglBase;
        return eb != null ? eb.getEglBaseContext() : null;
    }

    public PeerConnectionFactory getPeerConnectionFactory() {
        return peerConnectionFactory;
    }

    public PeerConnection getPeerConnection() {
        return peerConnection;
    }

    public void createPeerConnection(List<PeerConnection.IceServer> iceServers) {
        createPeerConnection(iceServers, PeerConnection.IceTransportsType.ALL, null);
    }

    public void createPeerConnection(
            List<PeerConnection.IceServer> iceServers,
            PeerConnection.IceTransportsType iceTransportsType
    ) {
        createPeerConnection(iceServers, iceTransportsType, null);
    }

    /**
     * Creates a new low-latency {@link PeerConnection} on the serialized RTC executor and invokes
     * {@code onCreated} once the peer connection is ready.
     */
    public void createPeerConnection(
            List<PeerConnection.IceServer> iceServers,
            PeerConnection.IceTransportsType iceTransportsType,
            Runnable onCreated
    ) {
        rtcExecutor.execute(() -> {
            try {
                if (disposed || peerConnectionFactory == null) {
                    initializePeerConnectionFactoryInternal();
                }
                if (peerConnectionFactory == null) {
                    notifySdpError("createPeerConnection", "PeerConnectionFactory failed to initialize.");
                    return;
                }
                closePeerConnectionInternal();

                List<PeerConnection.IceServer> resolvedServers =
                        (iceServers != null && !iceServers.isEmpty()) ? iceServers : buildDefaultStunServers();

                PeerConnection.RTCConfiguration rtcConfig = new PeerConnection.RTCConfiguration(resolvedServers);
                rtcConfig.sdpSemantics = PeerConnection.SdpSemantics.UNIFIED_PLAN;
                rtcConfig.bundlePolicy = PeerConnection.BundlePolicy.MAXBUNDLE;
                rtcConfig.rtcpMuxPolicy = PeerConnection.RtcpMuxPolicy.REQUIRE;
                rtcConfig.iceTransportsType = iceTransportsType != null
                        ? iceTransportsType
                        : PeerConnection.IceTransportsType.ALL;
                rtcConfig.continualGatheringPolicy = PeerConnection.ContinualGatheringPolicy.GATHER_CONTINUALLY;
                rtcConfig.keyType = PeerConnection.KeyType.ECDSA;
                rtcConfig.iceCandidatePoolSize = 2;

                remoteDescriptionSet = false;
                localCandidateCount.set(0);
                remoteCandidateCount.set(0);
                pendingRemoteCandidates.clear();

                peerConnection = peerConnectionFactory.createPeerConnection(
                        rtcConfig,
                        new InternalPeerConnectionObserver()
                );
                if (peerConnection == null) {
                    notifySdpError("createPeerConnection", "PeerConnectionFactory returned null PeerConnection");
                    return;
                }
                if (onCreated != null) {
                    onCreated.run();
                }
            } catch (Throwable t) {
                notifySdpError("createPeerConnection",
                        t.getClass().getSimpleName() + ": " + t.getMessage());
            }
        });
    }

    public void createReliableDataChannel(String label) {
        rtcExecutor.execute(() -> {
            PeerConnection pc = this.peerConnection;
            if (pc == null) {
                notifySdpError("createReliableDataChannel", "PeerConnection is null");
                return;
            }
            DataChannel.Init init = new DataChannel.Init();
            init.ordered = true;
            DataChannel dc = pc.createDataChannel(label, init);
            if (dc != null) {
                bindDataChannel(dc, true);
            } else {
                notifySdpError("createReliableDataChannel", "createDataChannel returned null");
            }
        });
    }

    public void createLowLatencyDataChannel(String label, int maxRetransmits) {
        rtcExecutor.execute(() -> {
            PeerConnection pc = this.peerConnection;
            if (pc == null) return;
            DataChannel.Init init = new DataChannel.Init();
            init.ordered = false;
            init.maxRetransmits = Math.max(0, maxRetransmits);
            DataChannel dc = pc.createDataChannel(label, init);
            if (dc != null) {
                bindDataChannel(dc, false);
            }
        });
    }

    public void attachScreenCaptureTrack(
            Intent mediaProjectionPermissionResultData,
            int width,
            int height,
            int fps,
            int maxBitrateBps,
            MediaProjection.Callback projectionCallback
    ) {
        rtcExecutor.execute(() -> {
            if (peerConnectionFactory == null || peerConnection == null || mediaProjectionPermissionResultData == null) {
                return;
            }
            releaseScreenCaptureTrackInternal();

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
            applyLowLatencyVideoBitrateInternal(Math.max(300_000, maxBitrateBps / 4), maxBitrateBps, fps);
        });
    }

    public void updateScreenCaptureFormat(int width, int height, int fps) {
        rtcExecutor.execute(() -> {
            if (screenCapturer != null) {
                screenCapturer.changeCaptureFormat(width, height, fps);
            }
        });
    }

    public void applyLowLatencyVideoBitrate(int minBitrateBps, int maxBitrateBps, int maxFramerate) {
        rtcExecutor.execute(() -> applyLowLatencyVideoBitrateInternal(minBitrateBps, maxBitrateBps, maxFramerate));
    }

    private void applyLowLatencyVideoBitrateInternal(int minBitrateBps, int maxBitrateBps, int maxFramerate) {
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

    public void createOffer(boolean iceRestart) {
        rtcExecutor.execute(() -> {
            PeerConnection pc = this.peerConnection;
            if (pc == null) {
                notifySdpError("createOffer", "PeerConnection is not initialized");
                return;
            }
            MediaConstraints constraints = buildSdpConstraints(iceRestart);
            pc.createOffer(new SimpleSdpObserver("createOffer") {
                @Override
                public void onCreateSuccess(SessionDescription sdp) {
                    setLocalDescriptionInternal(sdp);
                }
            }, constraints);
        });
    }

    public void createAnswer() {
        rtcExecutor.execute(() -> {
            PeerConnection pc = this.peerConnection;
            if (pc == null) {
                notifySdpError("createAnswer", "PeerConnection is not initialized");
                return;
            }
            MediaConstraints constraints = buildSdpConstraints(false);
            pc.createAnswer(new SimpleSdpObserver("createAnswer") {
                @Override
                public void onCreateSuccess(SessionDescription sdp) {
                    setLocalDescriptionInternal(sdp);
                }
            }, constraints);
        });
    }

    private void setLocalDescriptionInternal(SessionDescription sdp) {
        rtcExecutor.execute(() -> {
            PeerConnection pc = this.peerConnection;
            if (pc == null) {
                return;
            }
            pc.setLocalDescription(new SimpleSdpObserver("setLocalDescription") {
                @Override
                public void onSetSuccess() {
                    for (WebRTCObserver observer : observers) {
                        observer.onLocalDescriptionCreated(sdp);
                    }
                }
            }, sdp);
        });
    }

    public void setRemoteDescription(SessionDescription remoteSdp, Runnable onSuccess) {
        rtcExecutor.execute(() -> {
            PeerConnection pc = this.peerConnection;
            if (pc == null || remoteSdp == null) {
                notifySdpError("setRemoteDescription", "PeerConnection or remote SDP is null");
                return;
            }
            pc.setRemoteDescription(new SimpleSdpObserver("setRemoteDescription") {
                @Override
                public void onSetSuccess() {
                    remoteDescriptionSet = true;
                    flushPendingRemoteCandidates();
                    if (onSuccess != null) {
                        onSuccess.run();
                    }
                }
            }, remoteSdp);
        });
    }

    public void addRemoteIceCandidate(IceCandidate candidate) {
        if (candidate == null || candidate.sdp == null) {
            return;
        }
        rtcExecutor.execute(() -> {
            PeerConnection pc = this.peerConnection;
            if (pc != null && remoteDescriptionSet) {
                pc.addIceCandidate(candidate);
                remoteCandidateCount.incrementAndGet();
            } else {
                pendingRemoteCandidates.add(candidate);
            }
        });
    }

    private void flushPendingRemoteCandidates() {
        rtcExecutor.execute(() -> {
            PeerConnection pc = this.peerConnection;
            if (pc == null || pendingRemoteCandidates.isEmpty()) {
                return;
            }
            for (IceCandidate candidate : pendingRemoteCandidates) {
                pc.addIceCandidate(candidate);
                remoteCandidateCount.incrementAndGet();
            }
            pendingRemoteCandidates.clear();
        });
    }

    public void restartIce() {
        rtcExecutor.execute(() -> {
            PeerConnection pc = this.peerConnection;
            if (pc != null) {
                pc.restartIce();
                createOffer(true);
            }
        });
    }

    public void getConnectionStats(RTCStatsCollectorCallback callback) {
        rtcExecutor.execute(() -> {
            PeerConnection pc = this.peerConnection;
            if (pc != null && callback != null) {
                pc.getStats(callback);
            }
        });
    }

    public boolean sendPrimaryData(byte[] data) {
        DataChannel dc = this.primaryDataChannel;
        if (dc == null || dc.state() != DataChannel.State.OPEN || data == null) {
            return false;
        }
        try {
            return dc.send(new DataChannel.Buffer(ByteBuffer.wrap(data), true));
        } catch (Exception e) {
            return false;
        }
    }

    public long getPrimaryBufferedAmount() {
        DataChannel dc = this.primaryDataChannel;
        if (dc == null) return 0L;
        try {
            return dc.bufferedAmount();
        } catch (Exception e) {
            return 0L;
        }
    }

    public boolean isPrimaryDataChannelOpen() {
        DataChannel dc = this.primaryDataChannel;
        try {
            return dc != null && dc.state() == DataChannel.State.OPEN;
        } catch (Exception e) {
            return false;
        }
    }

    public int getLocalCandidateCount() {
        return localCandidateCount.get();
    }

    public int getRemoteCandidateCount() {
        return remoteCandidateCount.get();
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
        for (String url : IceServerConfigManager.DEFAULT_STUN_URLS) {
            servers.add(PeerConnection.IceServer.builder(url).createIceServer());
        }
        return servers;
    }

    public void releaseScreenCaptureTrack() {
        rtcExecutor.execute(this::releaseScreenCaptureTrackInternal);
    }

    private void releaseScreenCaptureTrackInternal() {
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

    public void closePeerConnection() {
        rtcExecutor.execute(this::closePeerConnectionInternal);
    }

    private void closePeerConnectionInternal() {
        remoteDescriptionSet = false;
        pendingRemoteCandidates.clear();
        releaseScreenCaptureTrackInternal();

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

    public void release() {
        rtcExecutor.execute(() -> {
            disposed = true;
            closePeerConnectionInternal();
            clearObservers();
            if (peerConnectionFactory != null) {
                peerConnectionFactory.dispose();
                peerConnectionFactory = null;
            }
            if (eglBase != null) {
                eglBase.release();
                eglBase = null;
            }
        });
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
            int localCount = localCandidateCount.get();
            int remoteCount = remoteCandidateCount.get();
            if (newState == PeerConnection.IceConnectionState.CONNECTED
                    || newState == PeerConnection.IceConnectionState.COMPLETED) {
                diagnostic = "WebRTC link established (ICE local=" + localCount + ", remote=" + remoteCount + ").";
            } else if (newState == PeerConnection.IceConnectionState.FAILED) {
                diagnostic = "WebRTC ICE negotiation failed (local=" + localCount + ", remote=" + remoteCount
                        + "). Configure a TURN server in Security Settings or connect both phones on Wi-Fi.";
            } else if (newState == PeerConnection.IceConnectionState.DISCONNECTED) {
                diagnostic = "WebRTC peer disconnected; awaiting ICE recovery...";
            } else {
                diagnostic = "WebRTC ICE: " + newState.name()
                        + " (candidates local=" + localCount + ", remote=" + remoteCount + ")";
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
            localCandidateCount.incrementAndGet();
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
