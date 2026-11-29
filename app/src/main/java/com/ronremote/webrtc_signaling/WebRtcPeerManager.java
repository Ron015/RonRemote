package com.ronremote.webrtc_signaling;

import android.content.Context;

import com.google.firebase.database.ValueEventListener;
import com.ronremote.firebase.FirebaseSignalingRepository;

import org.webrtc.DataChannel;
import org.webrtc.IceCandidate;
import org.webrtc.PeerConnection;
import org.webrtc.SessionDescription;

import java.util.ArrayList;
import java.util.List;

/**
 * Firebase-signaled WebRTC session coordinator backed by {@link WebRTCManager}.
 * - Fetches ICE/STUN/TURN credentials from Firebase Realtime Database (merged with public STUN defaults).
 * - Exchanges SDP Offers, SDP Answers, and ICE candidates strictly via Firebase Realtime Database.
 * - Delegates PeerConnectionFactory initialization, low-latency PeerConnection setup, pending ICE
 *   candidate buffering, and PeerConnection.Observer lifecycle to {@link WebRTCManager}.
 */
public class WebRtcPeerManager {

    public interface WebRtcListener {
        void onIceStateChanged(PeerConnection.IceConnectionState state, String diagnostic);
        void onDataChannelMessage(byte[] data);
        void onDataChannelOpen();
    }

    private static final String PRIMARY_DATA_CHANNEL_LABEL = "ronremote-firebase-rtc";

    private final FirebaseSignalingRepository signalingRepo;
    private final WebRTCManager webRtcManager;
    private ValueEventListener signalingListener;
    private WebRtcListener listener;

    private String sessionId;
    private String localDeviceId;
    private boolean isInitiator;

    private final WebRTCManager.WebRTCObserver rtcObserver = new WebRTCManager.WebRTCObserver() {
        @Override
        public void onLocalIceCandidate(IceCandidate candidate) {
            if (sessionId == null || candidate == null || candidate.sdp == null) {
                return;
            }
            signalingRepo.publishIceCandidate(
                    sessionId,
                    new FirebaseSignalingRepository.IceCandidatePayload(
                            candidate.sdpMid,
                            candidate.sdpMLineIndex,
                            candidate.sdp,
                            localDeviceId
                    )
            );
        }

        @Override
        public void onLocalDescriptionCreated(SessionDescription sdp) {
            if (sessionId == null || sdp == null) {
                return;
            }
            if (sdp.type == SessionDescription.Type.OFFER) {
                signalingRepo.publishSdpOffer(sessionId, localDeviceId, sdp.description);
            } else if (sdp.type == SessionDescription.Type.ANSWER) {
                signalingRepo.publishSdpAnswer(sessionId, localDeviceId, sdp.description);
            }
        }

        @Override
        public void onIceConnectionStateChanged(PeerConnection.IceConnectionState state, String diagnostic) {
            if (listener != null) {
                listener.onIceStateChanged(state, diagnostic);
            }
        }

        @Override
        public void onDataChannelStateChanged(DataChannel dataChannel, DataChannel.State state) {
            if (state == DataChannel.State.OPEN && listener != null) {
                listener.onDataChannelOpen();
            }
        }

        @Override
        public void onDataChannelMessage(DataChannel dataChannel, byte[] data, boolean binary) {
            if (listener != null) {
                listener.onDataChannelMessage(data);
            }
        }
    };

    public WebRtcPeerManager(Context context, FirebaseSignalingRepository signalingRepo) {
        this.signalingRepo = signalingRepo;
        this.webRtcManager = new WebRTCManager(context);
        this.webRtcManager.addObserver(rtcObserver);
    }

    public WebRTCManager getWebRTCManager() {
        return webRtcManager;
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
        this.isInitiator = isInitiator;
        this.listener = listener;

        List<PeerConnection.IceServer> iceServers = buildIceServers(firebaseIceCredentials);
        PeerConnection peerConnection = webRtcManager.createPeerConnection(iceServers);

        if (isInitiator && peerConnection != null) {
            webRtcManager.createReliableDataChannel(PRIMARY_DATA_CHANNEL_LABEL);
            webRtcManager.createOffer(false);
        }

        signalingListener = signalingRepo.observeWebRtcSignaling(
                sessionId,
                localDeviceId,
                new FirebaseSignalingRepository.WebRtcSignalingListener() {
                    @Override
                    public void onRemoteSdpOffer(String sdp) {
                        if (!WebRtcPeerManager.this.isInitiator) {
                            SessionDescription offer = new SessionDescription(SessionDescription.Type.OFFER, sdp);
                            webRtcManager.setRemoteDescription(offer, webRtcManager::createAnswer);
                        }
                    }

                    @Override
                    public void onRemoteSdpAnswer(String sdp) {
                        if (WebRtcPeerManager.this.isInitiator) {
                            SessionDescription answer = new SessionDescription(SessionDescription.Type.ANSWER, sdp);
                            webRtcManager.setRemoteDescription(answer, null);
                        }
                    }

                    @Override
                    public void onRemoteIceCandidate(FirebaseSignalingRepository.IceCandidatePayload payload) {
                        if (payload != null && payload.candidate != null) {
                            webRtcManager.addRemoteIceCandidate(new IceCandidate(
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
        servers.addAll(WebRTCManager.buildDefaultStunServers());
        return servers;
    }

    public boolean sendDataChannelBytes(byte[] data) {
        return webRtcManager.sendPrimaryData(data);
    }

    public long getBufferedAmount() {
        return webRtcManager.getPrimaryBufferedAmount();
    }

    public boolean isDataChannelOpen() {
        return webRtcManager.isPrimaryDataChannelOpen();
    }

    private void closePeerOnly() {
        if (sessionId != null && signalingListener != null) {
            signalingRepo.removeWebRtcSignalingListener(sessionId, signalingListener);
            signalingListener = null;
        }
        webRtcManager.closePeerConnection();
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
        webRtcManager.release();
    }
}
