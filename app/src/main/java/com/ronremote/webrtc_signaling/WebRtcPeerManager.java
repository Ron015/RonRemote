package com.ronremote.webrtc_signaling;

import android.content.Context;

import com.google.firebase.database.ValueEventListener;
import com.ronremote.firebase.FirebaseSignalingRepository;

import org.webrtc.DataChannel;
import org.webrtc.IceCandidate;
import org.webrtc.PeerConnection;
import org.webrtc.SessionDescription;

import java.util.List;

/**
 * Firebase-signaled WebRTC session coordinator backed by {@link WebRTCManager} and
 * {@link IceServerConfigManager}. Reports every signaling stage and error live to the UI.
 */
public class WebRtcPeerManager {

    public interface WebRtcListener {
        void onSignalingProgress(String stage, String detail);
        void onIceStateChanged(PeerConnection.IceConnectionState state, String diagnostic);
        void onDataChannelMessage(byte[] data);
        void onDataChannelOpen();
        void onWebRtcError(String stage, String error);
    }

    private static final String PRIMARY_DATA_CHANNEL_LABEL = "ronremote-firebase-rtc";

    private final FirebaseSignalingRepository signalingRepo;
    private final IceServerConfigManager iceServerConfigManager;
    private final WebRTCManager webRtcManager;
    private ValueEventListener signalingListener;
    private WebRtcListener listener;

    private volatile String sessionId;
    private volatile String localDeviceId;
    private volatile boolean isInitiator;
    private volatile boolean remoteSdpApplied = false;

    private final WebRTCManager.WebRTCObserver rtcObserver = new WebRTCManager.WebRTCObserver() {
        @Override
        public void onLocalIceCandidate(IceCandidate candidate) {
            String sid = sessionId;
            if (sid == null || candidate == null || candidate.sdp == null) {
                return;
            }
            signalingRepo.publishIceCandidate(
                    sid,
                    new FirebaseSignalingRepository.IceCandidatePayload(
                            candidate.sdpMid != null ? candidate.sdpMid : "0",
                            candidate.sdpMLineIndex,
                            candidate.sdp,
                            localDeviceId
                    ),
                    err -> notifyError("publishIceCandidate", err)
            );
        }

        @Override
        public void onLocalDescriptionCreated(SessionDescription sdp) {
            String sid = sessionId;
            if (sid == null || sdp == null) {
                return;
            }
            if (sdp.type == SessionDescription.Type.OFFER) {
                notifyProgress("Sending Offer", "Publishing WebRTC SDP Offer via Firebase...");
                signalingRepo.publishSdpOffer(
                        sid,
                        localDeviceId,
                        sdp.description,
                        () -> notifyProgress("Waiting for Host Answer",
                                "SDP Offer sent via Firebase. Waiting for Host device to reply with SDP Answer..."),
                        err -> notifyError("publishSdpOffer", err)
                );
            } else if (sdp.type == SessionDescription.Type.ANSWER) {
                notifyProgress("Sending Answer", "Publishing WebRTC SDP Answer via Firebase...");
                signalingRepo.publishSdpAnswer(
                        sid,
                        localDeviceId,
                        sdp.description,
                        () -> notifyProgress("Exchanging ICE",
                                "SDP Answer sent. Negotiating WebRTC ICE candidates..."),
                        err -> notifyError("publishSdpAnswer", err)
                );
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

        @Override
        public void onSdpError(String operation, String error) {
            notifyError(operation, error);
        }
    };

    public WebRtcPeerManager(Context context, FirebaseSignalingRepository signalingRepo) {
        this.signalingRepo = signalingRepo;
        this.iceServerConfigManager = new IceServerConfigManager(context);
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
        this.remoteSdpApplied = false;

        List<PeerConnection.IceServer> iceServers =
                iceServerConfigManager.buildMergedIceServers(firebaseIceCredentials);
        PeerConnection.IceTransportsType transportsType =
                iceServerConfigManager.getEffectiveIceTransportsType(firebaseIceCredentials);

        notifyProgress("Initializing WebRTC",
                "Creating PeerConnection with " + iceServers.size() + " ICE server(s)...");

        webRtcManager.createPeerConnection(iceServers, transportsType, () -> {
            if (isInitiator) {
                notifyProgress("Creating SDP Offer",
                        "Opening encrypted DataChannel & generating WebRTC Offer...");
                webRtcManager.createReliableDataChannel(PRIMARY_DATA_CHANNEL_LABEL);
                webRtcManager.createOffer(false);
            } else {
                notifyProgress("Host WebRTC Ready",
                        "Listening on Firebase for Controller SDP Offer...");
            }

            signalingListener = signalingRepo.observeWebRtcSignaling(
                    sessionId,
                    localDeviceId,
                    new FirebaseSignalingRepository.WebRtcSignalingListener() {
                        @Override
                        public void onRemoteSdpOffer(String sdp) {
                            if (!WebRtcPeerManager.this.isInitiator && !remoteSdpApplied) {
                                remoteSdpApplied = true;
                                notifyProgress("Offer Received",
                                        "Controller SDP Offer received via Firebase. Creating SDP Answer...");
                                SessionDescription offer = new SessionDescription(SessionDescription.Type.OFFER, sdp);
                                webRtcManager.setRemoteDescription(offer, webRtcManager::createAnswer);
                            }
                        }

                        @Override
                        public void onRemoteSdpAnswer(String sdp) {
                            if (WebRtcPeerManager.this.isInitiator && !remoteSdpApplied) {
                                remoteSdpApplied = true;
                                notifyProgress("Answer Received",
                                        "Host SDP Answer received! Exchanging ICE candidates & opening channel...");
                                SessionDescription answer = new SessionDescription(SessionDescription.Type.ANSWER, sdp);
                                webRtcManager.setRemoteDescription(answer, null);
                            }
                        }

                        @Override
                        public void onRemoteIceCandidate(FirebaseSignalingRepository.IceCandidatePayload payload) {
                            if (payload != null && payload.candidate != null) {
                                webRtcManager.addRemoteIceCandidate(new IceCandidate(
                                        payload.sdpMid != null ? payload.sdpMid : "0",
                                        payload.sdpMLineIndex,
                                        payload.candidate
                                ));
                            }
                        }

                        @Override
                        public void onSignalingError(String error) {
                            notifyError("observeWebRtcSignaling", error);
                        }
                    });
        });
    }

    private void notifyProgress(String stage, String detail) {
        WebRtcListener l = this.listener;
        if (l != null) {
            l.onSignalingProgress(stage, detail);
        }
    }

    private void notifyError(String stage, String error) {
        WebRtcListener l = this.listener;
        if (l != null) {
            l.onWebRtcError(stage, error);
        }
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

    public int getLocalCandidateCount() {
        return webRtcManager.getLocalCandidateCount();
    }

    public int getRemoteCandidateCount() {
        return webRtcManager.getRemoteCandidateCount();
    }

    private void closePeerOnly() {
        if (sessionId != null && signalingListener != null) {
            signalingRepo.removeWebRtcSignalingListener(sessionId, signalingListener);
            signalingListener = null;
        }
        remoteSdpApplied = false;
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
