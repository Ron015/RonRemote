package com.ronremote.webrtc_signaling;

/**
 * Shared channel framing constants and connection diagnostics for Firebase-signaled WebRTC sessions.
 */
public final class ChannelProtocol {

    private ChannelProtocol() {}

    public static final byte CHANNEL_VIDEO = 0x01;
    public static final byte CHANNEL_INPUT = 0x02;
    public static final byte CHANNEL_FILE = 0x03;
    public static final byte CHANNEL_AUDIO = 0x04;
    public static final byte CHANNEL_CONTROL = 0x05;
    public static final byte CHANNEL_HEARTBEAT = 0x06;

    public enum DiagnosticCode {
        CONNECTED,
        ICE_NEGOTIATION_FAILED,
        CONNECTION_TIMEOUT,
        PEER_AUTH_FAILED,
        SESSION_EXPIRED,
        SIGNALING_ERROR,
        DISCONNECTED
    }

    public static final class DiagnosticResult {
        public final DiagnosticCode code;
        public final String summary;
        public final String remediation;

        public DiagnosticResult(DiagnosticCode code, String summary, String remediation) {
            this.code = code;
            this.summary = summary;
            this.remediation = remediation;
        }
    }
}
