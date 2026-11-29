package com.ronremote.ipv6_network;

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
 * WebRTC PeerConnection manager configured exclusively for direct IPv6 ICE candidates.
 * - Uses Firebase Realtime Database strictly for SDP and IPv6 ICE exchange.
 * - Enforces ZERO silent TURN relays (no TURN servers configured, relay candidates dropped).
 * - Provides clear ICE failure diagnostics when stateful firewalls block UDP/TCP hole punching.
 */
public class WebRtcIpv6Manager {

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
    private DataChannel controlDataChannel;
    private ValueEventListener signalingListener;
    private WebRtcListener listener;

    private String sessionId;
    private String localDeviceId;
    private int ipv6CandidateCount = 0;

    public WebRtcIpv6Manager(Context context, FirebaseSignalingRepository signalingRepo) {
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
            WebRtcListener listener
    ) {
        closePeerOnly();
        this.sessionId = sessionId;
        this.localDeviceId = localDeviceId;
        this.listener = listener;
        this.ipv6CandidateCount = 0;

        // STUN only for reflexive address discovery; NO TURN relay servers permitted.
        List<PeerConnection.IceServer> iceServers = new ArrayList<>();
        iceServers.add(PeerConnection.IceServer.builder("stun:stun.l.google.com:19302").createIceServer());

        PeerConnection.RTCConfiguration rtcConfig = new PeerConnection.RTCConfiguration(iceServers);
        rtcConfig.sdpSemantics = PeerConnection.SdpSemantics.UNIFIED_PLAN;
        rtcConfig.iceTransportsType = PeerConnection.IceTransportsType.ALL;
        rtcConfig.continualGatheringPolicy = PeerConnection.ContinualGatheringPolicy.GATHER_CONTINUALLY;

        peerConnection = factory.createPeerConnection(rtcConfig, new PeerConnection.Observer() {
            @Override
            public void onIceCandidate(IceCandidate candidate) {
                if (candidate == null || candidate.sdp == null) return;
                // Strictly reject relay candidates and prioritize IPv6 candidates
                if (candidate.sdp.contains("typ relay")) {
                    return;
                }
                if (isIpv6IceCandidate(candidate.sdp)) {
                    ipv6CandidateCount++;
                    signalingRepo.publishIceCandidate(sessionId,
                            new FirebaseSignalingRepository.IceCandidatePayload(
                                    candidate.sdpMid,
                                    candidate.sdpMLineIndex,
                                    candidate.sdp,
                                    localDeviceId
                            ));
                }
            }

            @Override
            public void onIceConnectionChange(PeerConnection.IceConnectionState newState) {
                if (listener == null) return;
                String diag;
                if (newState == PeerConnection.IceConnectionState.CONNECTED
                        || newState == PeerConnection.IceConnectionState.COMPLETED) {
                    diag = "Direct IPv6 WebRTC ICE link established (" + ipv6CandidateCount + " IPv6 candidates).";
                } else if (newState == PeerConnection.IceConnectionState.FAILED) {
                    diag = "Direct IPv6 ICE negotiation failed. ISP/router stateful firewall blocked direct P2P hole punching. Relay fallback is intentionally disabled.";
                } else if (newState == PeerConnection.IceConnectionState.DISCONNECTED) {
                    diag = "IPv6 WebRTC peer disconnected; awaiting network recovery or reconnect.";
                } else {
                    diag = "WebRTC ICE state: " + newState.name();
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
            controlDataChannel = peerConnection.createDataChannel("ronremote-ipv6-channel", dcInit);
            bindDataChannel(controlDataChannel);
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
                        if (peerConnection != null && payload.candidate != null
                                && !payload.candidate.contains("typ relay")
                                && isIpv6IceCandidate(payload.candidate)) {
                            peerConnection.addIceCandidate(new IceCandidate(
                                    payload.sdpMid, payload.sdpMLineIndex, payload.candidate));
                        }
                    }
                });
    }

    private void bindDataChannel(DataChannel dc) {
        this.controlDataChannel = dc;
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

    public boolean sendDataChannelBytes(byte[] data) {
        if (controlDataChannel == null || controlDataChannel.state() != DataChannel.State.OPEN) {
            return false;
        }
        return controlDataChannel.send(new DataChannel.Buffer(ByteBuffer.wrap(data), true));
    }

    /**
     * Checks whether a WebRTC ICE candidate line carries an IPv6 address (contains ':' in IP field).
     */
    public static boolean isIpv6IceCandidate(String candidateSdp) {
        if (candidateSdp == null) return false;
        String[] parts = candidateSdp.trim().split("\\s+");
        // Standard RFC 5245 layout: candidate:<foundation> <component> <protocol> <priority> <ip> <port> typ <type>
        if (parts.length < 6) return false;
        String ipField = parts[4];
        return ipField.contains(":") && !ipField.startsWith("fe80:");
    }

    private void closePeerOnly() {
        if (sessionId != null && signalingListener != null) {
            signalingRepo.removeWebRtcSignalingListener(sessionId, signalingListener);
            signalingListener = null;
        }
        if (controlDataChannel != null) {
            controlDataChannel.close();
            controlDataChannel = null;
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
