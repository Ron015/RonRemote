package com.ronremote.webrtc_signaling;

import android.content.Context;

import com.google.firebase.database.ValueEventListener;
import com.ronremote.firebase.FirebaseSignalingRepository;

import org.webrtc.DataChannel;
import org.webrtc.DefaultVideoDecoderFactory;
import org.webrtc.DefaultVideoEncoderFactory;
import org.webrtc.EglBase;
import org.webrtc.IceCandidate;
import org.webrtc.MediaConstraints;
import org.webrtc.MediaStream;
import org.webrtc.PeerConnection;
import org.webrtc.PeerConnectionFactory;
import org.webrtc.RtpReceiver;
import org.webrtc.SdpObserver;
import org.webrtc.SessionDescription;

import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.List;

/**
 * Pure Firebase-signaled WebRTC PeerConnection & DataChannel manager.
 * - Fetches ICE/STUN/TURN credentials from Firebase Realtime Database (merged with public STUN defaults).
 * - Exchanges SDP Offers, SDP Answers, and ICE candidates strictly via Firebase Realtime Database.
 * - Zero IPv6 dependency: works seamlessly across Wi-Fi, 4G/5G cellular, NAT, IPv4, and dual-stack networks.
 */
public class WebRtcPeerManager {

    public interface WebRtcListener {
        void onIceStateChanged(PeerConnection.IceConnectionState state, String diagnostic);
        void onDataChannelMessage(byte[] data);
        void onDataChannelOpen();
    }

    private final Context appContext;
    private final FirebaseSignalingRepository signalingRepo;
    private final EglBase eglBase;
    private PeerConnectionFactory factory;
    private PeerConnection peerConnection;
    private DataChannel dataChannel;
    private ValueEventListener signalingListener;
    private WebRtcListener listener;

    private String sessionId;
    private String localDeviceId;
    private int candidateCount = 0;

    public WebRtcPeerManager(Context context, FirebaseSignalingRepository signalingRepo) {
        this.appContext = context.getApplicationContext();
        this.signalingRepo = signalingRepo;
        this.eglBase = EglBase.create();
        initFactory();
    }

    private void initFactory() {
        PeerConnectionFactory.InitializationOptions initOptions =
                PeerConnectionFactory.InitializationOptions.builder(appContext)
                        .setEnableInternalTracer(false)
                        .createInitializationOptions();
        PeerConnectionFactory.initialize(initOptions);

        DefaultVideoEncoderFactory encoderFactory =
                new DefaultVideoEncoderFactory(eglBase.getEglBaseContext(), true, true);
        DefaultVideoDecoderFactory decoderFactory =
                new DefaultVideoDecoderFactory(eglBase.getEglBaseContext());

        factory = PeerConnectionFactory.builder()
                .setVideoEncoderFactory(encoderFactory)
                .setVideoDecoderFactory(decoderFactory)
                .createPeerConnectionFactory();
    }

    public void startSession(
            String sessionId,
            String localDeviceId,
            boolean isInitiator,
            List<FirebaseSignalingRepository.IceServerCredential> firebaseIceCredentials,
            WebRtcListener listener
    ) {
        closePeerOnly();
        this.sessionId = sessionId;
        this.localDeviceId = localDeviceId;
        this.listener = listener;
        this.candidateCount = 0;

        List<PeerConnection.IceServer> iceServers = buildIceServers(firebaseIceCredentials);

        PeerConnection.RTCConfiguration rtcConfig = new PeerConnection.RTCConfiguration(iceServers);
        rtcConfig.sdpSemantics = PeerConnection.SdpSemantics.UNIFIED_PLAN;
        rtcConfig.iceTransportsType = PeerConnection.IceTransportsType.ALL;
        rtcConfig.continualGatheringPolicy = PeerConnection.ContinualGatheringPolicy.GATHER_CONTINUALLY;

        peerConnection = factory.createPeerConnection(rtcConfig, new PeerConnection.Observer() {
            @Override
            public void onIceCandidate(IceCandidate candidate) {
                if (candidate == null || candidate.sdp == null) return;
                candidateCount++;
                signalingRepo.publishIceCandidate(sessionId,
                        new FirebaseSignalingRepository.IceCandidatePayload(
                                candidate.sdpMid,
                                candidate.sdpMLineIndex,
                                candidate.sdp,
                                localDeviceId
                        ));
            }

            @Override
            public void onIceConnectionChange(PeerConnection.IceConnectionState newState) {
                if (listener == null) return;
                String diag;
                if (newState == PeerConnection.IceConnectionState.CONNECTED
                        || newState == PeerConnection.IceConnectionState.COMPLETED) {
                    diag = "WebRTC link established via Firebase signaling (" + candidateCount + " ICE candidates).";
                } else if (newState == PeerConnection.IceConnectionState.FAILED) {
                    diag = "WebRTC ICE negotiation failed. Add TURN credentials in Firebase webrtcConfig/iceServers or tap Retry.";
                } else if (newState == PeerConnection.IceConnectionState.DISCONNECTED) {
                    diag = "WebRTC peer disconnected; awaiting ICE recovery...";
                } else {
                    diag = "Firebase WebRTC ICE state: " + newState.name();
                }
                listener.onIceStateChanged(newState, diag);
            }

            @Override
            public void onDataChannel(DataChannel dc) {
                bindDataChannel(dc);
            }

            @Override public void onSignalingChange(PeerConnection.SignalingState s) {}
            @Override public void onIceConnectionReceivingChange(boolean b) {}
            @Override public void onIceGatheringChange(PeerConnection.IceGatheringState s) {}
            @Override public void onIceCandidatesRemoved(IceCandidate[] candidates) {}
            @Override public void onAddStream(MediaStream stream) {}
            @Override public void onRemoveStream(MediaStream stream) {}
            @Override public void onRenegotiationNeeded() {}
            @Override public void onAddTrack(RtpReceiver receiver, MediaStream[] streams) {}
        });

        if (isInitiator && peerConnection != null) {
            DataChannel.Init dcInit = new DataChannel.Init();
            dcInit.ordered = true;
            dataChannel = peerConnection.createDataChannel("ronremote-firebase-rtc", dcInit);
            bindDataChannel(dataChannel);
            createOffer();
        }

        signalingListener = signalingRepo.observeWebRtcSignaling(
                sessionId,
                localDeviceId,
                new FirebaseSignalingRepository.WebRtcSignalingListener() {
                    @Override
                    public void onRemoteSdpOffer(String sdp) {
                        if (!isInitiator && peerConnection != null) {
                            SessionDescription offer = new SessionDescription(SessionDescription.Type.OFFER, sdp);
                            peerConnection.setRemoteDescription(new SimpleSdpObserver() {
                                @Override
                                public void onSetSuccess() {
                                    createAnswer();
                                }
                            }, offer);
                        }
                    }

                    @Override
                    public void onRemoteSdpAnswer(String sdp) {
                        if (isInitiator && peerConnection != null) {
                            SessionDescription answer = new SessionDescription(SessionDescription.Type.ANSWER, sdp);
                            peerConnection.setRemoteDescription(new SimpleSdpObserver(), answer);
                        }
                    }

                    @Override
                    public void onRemoteIceCandidate(FirebaseSignalingRepository.IceCandidatePayload payload) {
                        if (peerConnection != null && payload.candidate != null) {
                            peerConnection.addIceCandidate(new IceCandidate(
                                    payload.sdpMid, payload.sdpMLineIndex, payload.candidate));
                        }
                    }
                });
    }

    private List<PeerConnection.IceServer> buildIceServers(
            List<FirebaseSignalingRepository.IceServerCredential> firebaseCreds
    ) {
        List<PeerConnection.IceServer> servers = new ArrayList<>();
        if (firebaseCreds != null) {
            for (FirebaseSignalingRepository.IceServerCredential cred : firebaseCreds) {
                if (cred == null || cred.url == null || cred.url.trim().isEmpty()) continue;
                PeerConnection.IceServer.Builder builder = PeerConnection.IceServer.builder(cred.url.trim());
                if (cred.username != null && !cred.username.isEmpty()) {
                    builder.setUsername(cred.username);
                }
                if (cred.credential != null && !cred.credential.isEmpty()) {
                    builder.setPassword(cred.credential);
                }
                servers.add(builder.createIceServer());
            }
        }
        // Always include reliable public STUN servers as baseline defaults
        servers.add(PeerConnection.IceServer.builder("stun:stun.l.google.com:19302").createIceServer());
        servers.add(PeerConnection.IceServer.builder("stun:stun1.l.google.com:19302").createIceServer());
        servers.add(PeerConnection.IceServer.builder("stun:stun2.l.google.com:19302").createIceServer());
        servers.add(PeerConnection.IceServer.builder("stun:stun.cloudflare.com:3478").createIceServer());
        return servers;
    }

    private void bindDataChannel(DataChannel dc) {
        this.dataChannel = dc;
        dc.registerObserver(new DataChannel.Observer() {
            @Override
            public void onBufferedAmountChange(long previousAmount) {}

            @Override
            public void onStateChange() {
                if (dc.state() == DataChannel.State.OPEN && listener != null) {
                    listener.onDataChannelOpen();
                }
            }

            @Override
            public void onMessage(DataChannel.Buffer buffer) {
                byte[] bytes = new byte[buffer.data.remaining()];
                buffer.data.get(bytes);
                if (listener != null) {
                    listener.onDataChannelMessage(bytes);
                }
            }
        });
        if (dc.state() == DataChannel.State.OPEN && listener != null) {
            listener.onDataChannelOpen();
        }
    }

    private void createOffer() {
        MediaConstraints constraints = new MediaConstraints();
        peerConnection.createOffer(new SimpleSdpObserver() {
            @Override
            public void onCreateSuccess(SessionDescription sdp) {
                peerConnection.setLocalDescription(new SimpleSdpObserver(), sdp);
                signalingRepo.publishSdpOffer(sessionId, localDeviceId, sdp.description);
            }
        }, constraints);
    }

    private void createAnswer() {
        MediaConstraints constraints = new MediaConstraints();
        peerConnection.createAnswer(new SimpleSdpObserver() {
            @Override
            public void onCreateSuccess(SessionDescription sdp) {
                peerConnection.setLocalDescription(new SimpleSdpObserver(), sdp);
                signalingRepo.publishSdpAnswer(sessionId, localDeviceId, sdp.description);
            }
        }, constraints);
    }

    public synchronized boolean sendDataChannelBytes(byte[] data) {
        if (dataChannel == null || dataChannel.state() != DataChannel.State.OPEN) {
            return false;
        }
        return dataChannel.send(new DataChannel.Buffer(ByteBuffer.wrap(data), true));
    }

    public long getBufferedAmount() {
        if (dataChannel == null) return 0L;
        return dataChannel.bufferedAmount();
    }

    public boolean isDataChannelOpen() {
        return dataChannel != null && dataChannel.state() == DataChannel.State.OPEN;
    }

    private void closePeerOnly() {
        if (sessionId != null && signalingListener != null) {
            signalingRepo.removeWebRtcSignalingListener(sessionId, signalingListener);
            signalingListener = null;
        }
        if (dataChannel != null) {
            dataChannel.close();
            dataChannel = null;
        }
        if (peerConnection != null) {
            peerConnection.close();
            peerConnection = null;
        }
    }

    public void close() {
        String oldSessionId = this.sessionId;
        closePeerOnly();
        if (oldSessionId != null) {
            signalingRepo.clearSessionSignaling(oldSessionId);
        }
        this.sessionId = null;
    }

    public void release() {
        close();
        if (factory != null) {
            factory.dispose();
            factory = null;
        }
        eglBase.release();
    }

    private static class SimpleSdpObserver implements SdpObserver {
        @Override public void onCreateSuccess(SessionDescription sdp) {}
        @Override public void onSetSuccess() {}
        @Override public void onCreateFailure(String error) {}
        @Override public void onSetFailure(String error) {}
    }
}
