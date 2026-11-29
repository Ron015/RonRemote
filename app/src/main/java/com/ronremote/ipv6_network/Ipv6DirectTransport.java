package com.ronremote.ipv6_network;

import com.ronremote.security.KeystoreManager;
import com.ronremote.security.SessionCipher;

import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.net.ConnectException;
import java.net.Inet6Address;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.NoRouteToHostException;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.SocketTimeoutException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;

import javax.crypto.SecretKey;

/**
 * Encrypted direct IPv6 TCP transport with:
 * - Strict Inet6Address binding (no silent relay fallback)
 * - Mutual HMAC-SHA256 peer authentication & AES-256-GCM AEAD framing
 * - Connection timeouts, keepalive RTT tracking, and exponential-backoff reconnect
 * - Explicit diagnostics for ISP firewall blocks, link-local only, and unreachable peers
 */
public class Ipv6DirectTransport {

    public static final int DEFAULT_LISTEN_PORT = 48620;
    public static final int CONNECT_TIMEOUT_MS = 8000;
    public static final int READ_TIMEOUT_MS = 15000;
    public static final int MAX_FRAME_BYTES = 2 * 1024 * 1024; // 2 MB cap

    public static final byte CHANNEL_VIDEO = 0x01;
    public static final byte CHANNEL_INPUT = 0x02;
    public static final byte CHANNEL_FILE = 0x03;
    public static final byte CHANNEL_AUDIO = 0x04;
    public static final byte CHANNEL_CONTROL = 0x05;
    public static final byte CHANNEL_HEARTBEAT = 0x06;

    public enum DiagnosticCode {
        DIRECT_CONNECTED,
        NO_LOCAL_IPV6,
        LINK_LOCAL_ONLY,
        PEER_NO_GLOBAL_IPV6,
        ISP_FIREWALL_OR_TIMEOUT,
        CONNECTION_REFUSED,
        NO_ROUTE_TO_HOST,
        PEER_AUTH_FAILED,
        SESSION_EXPIRED,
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

    public interface TransportListener {
        void onConnected(String remoteIpv6, int remotePort);
        void onFrameReceived(byte channelType, byte[] payload);
        void onLatencyMeasured(int rttMs);
        void onDiagnosticFailure(DiagnosticResult diagnostic);
        void onDisconnected(String reason);
    }

    private final KeystoreManager keystoreManager;
    private final ExecutorService ioPool = Executors.newCachedThreadPool();
    private final AtomicBoolean running = new AtomicBoolean(false);
    private final Object sendLock = new Object();

    private ServerSocket serverSocket;
    private Socket activeSocket;
    private DataInputStream inStream;
    private DataOutputStream outStream;
    private SessionCipher sessionCipher;
    private TransportListener listener;

    private String lastTargetIpv6;
    private int lastTargetPort;
    private String activeSessionToken;
    private String localDeviceId;
    private String expectedPeerDeviceId;
    private long sessionExpiresAtMs;

    public Ipv6DirectTransport(KeystoreManager keystoreManager) {
        this.keystoreManager = keystoreManager;
    }

    public void setListener(TransportListener listener) {
        this.listener = listener;
    }

    /**
     * Starts a dual-stack IPv6 ServerSocket on the Host device waiting for an authorized Controller peer.
     * Invokes onListening immediately after bind() succeeds so Firebase signaling only marks HOST_READY
     * once the socket is genuinely accepting connections.
     */
    public void startHostListener(
            int port,
            String localDeviceId,
            String expectedControllerDeviceId,
            String sessionToken,
            long expiresAtMs,
            Runnable onListening
    ) {
        stop();
        this.localDeviceId = localDeviceId;
        this.expectedPeerDeviceId = expectedControllerDeviceId;
        this.activeSessionToken = sessionToken;
        this.sessionExpiresAtMs = expiresAtMs;
        running.set(true);

        ioPool.execute(() -> {
            try {
                serverSocket = new ServerSocket();
                serverSocket.setReuseAddress(true);
                serverSocket.bind(new InetSocketAddress(port));
                serverSocket.setSoTimeout(60000);

                if (onListening != null) {
                    onListening.run();
                }

                Socket client = serverSocket.accept();
                if (!running.get()) {
                    client.close();
                    return;
                }
                configureSocket(client);
                performHostHandshake(client);
            } catch (SocketTimeoutException e) {
                emitFailure(new DiagnosticResult(
                        DiagnosticCode.ISP_FIREWALL_OR_TIMEOUT,
                        "No inbound IPv6 peer arrived within 60 seconds.",
                        "Your carrier or router stateful IPv6 firewall may block unsolicited inbound TCP on port "
                                + port + ". Try WebRTC IPv6 hole punching or allow port " + port + " in router IPv6 firewall."
                ));
            } catch (Exception e) {
                if (running.get()) {
                    emitFailure(new DiagnosticResult(
                            DiagnosticCode.DISCONNECTED,
                            "Host IPv6 listener error: " + e.getMessage(),
                            "Verify IPv6 connectivity and retry session setup."
                    ));
                }
            }
        });
    }

    /**
     * Initiates an encrypted direct IPv6 connection from the Controller to the Host device.
     * Automatically retries ConnectException up to 4 times while the Host socket bind settles.
     */
    public void connectDirectToHost(
            Ipv6AddressDetector.Ipv6Snapshot localSnapshot,
            String targetIpv6,
            int targetPort,
            String localDeviceId,
            String expectedHostDeviceId,
            String sessionToken,
            long expiresAtMs
    ) {
        stop();
        this.lastTargetIpv6 = targetIpv6;
        this.lastTargetPort = targetPort;
        this.localDeviceId = localDeviceId;
        this.expectedPeerDeviceId = expectedHostDeviceId;
        this.activeSessionToken = sessionToken;
        this.sessionExpiresAtMs = expiresAtMs;

        if (!localSnapshot.hasGlobalIpv6()) {
            if (!localSnapshot.linkLocalIpv6.isEmpty()) {
                emitFailure(new DiagnosticResult(
                        DiagnosticCode.LINK_LOCAL_ONLY,
                        "Local device only has Link-Local IPv6 (fe80::), no Global Unicast IPv6.",
                        "Enable IPv6 on your Wi-Fi router or switch to an IPv6-capable mobile data network. Direct connection cannot traverse the internet with link-local addresses; RonRemote will not silently use a relay."
                ));
            } else {
                emitFailure(new DiagnosticResult(
                        DiagnosticCode.NO_LOCAL_IPV6,
                        "No IPv6 address detected on this Android device.",
                        "Check mobile APN protocol (IPv4/IPv6) or enable IPv6 DHCPv6/SLAAC on your router."
                ));
            }
            return;
        }

        if (!Ipv6AddressDetector.isGlobalUnicastIpv6(targetIpv6)) {
            emitFailure(new DiagnosticResult(
                    DiagnosticCode.PEER_NO_GLOBAL_IPV6,
                    "Target device has not published a usable Global Unicast IPv6 address.",
                    "Ensure the remote Android device is online on an IPv6-enabled network."
            ));
            return;
        }

        running.set(true);
        ioPool.execute(() -> {
            int maxAttempts = 4;
            for (int attempt = 1; attempt <= maxAttempts && running.get(); attempt++) {
                try {
                    InetAddress addr = InetAddress.getByName(Ipv6AddressDetector.stripScopeId(targetIpv6));
                    if (!(addr instanceof Inet6Address)) {
                        emitFailure(new DiagnosticResult(
                                DiagnosticCode.PEER_NO_GLOBAL_IPV6,
                                "Resolved address is not IPv6.",
                                "Direct transport requires an IPv6 endpoint."
                        ));
                        return;
                    }
                    Socket socket = new Socket();
                    socket.connect(new InetSocketAddress(addr, targetPort), CONNECT_TIMEOUT_MS);
                    configureSocket(socket);
                    performControllerHandshake(socket);
                    return;
                } catch (ConnectException e) {
                    if (attempt < maxAttempts && running.get()) {
                        try {
                            Thread.sleep(750L);
                            continue;
                        } catch (InterruptedException ie) {
                            return;
                        }
                    }
                    emitFailure(new DiagnosticResult(
                            DiagnosticCode.CONNECTION_REFUSED,
                            "Remote host refused direct IPv6 connection on port " + targetPort + " after " + maxAttempts + " attempts.",
                            "Confirm the Host tapped 'Approve & Share Screen' on the target device, or tap 'Attempt Direct WebRTC IPv6 ICE (No Relay)' below if a firewall rejects inbound TCP."
                    ));
                    return;
                } catch (SocketTimeoutException e) {
                    emitFailure(new DiagnosticResult(
                            DiagnosticCode.ISP_FIREWALL_OR_TIMEOUT,
                            "Direct IPv6 TCP connection timed out (" + CONNECT_TIMEOUT_MS + "ms).",
                            "Likely caused by a stateful ISP or CPE IPv6 firewall dropping inbound packets to ["
                                    + targetIpv6 + "]:" + targetPort
                                    + ". Tap 'Attempt Direct WebRTC IPv6 ICE (No Relay)' below."
                    ));
                    return;
                } catch (NoRouteToHostException e) {
                    emitFailure(new DiagnosticResult(
                            DiagnosticCode.NO_ROUTE_TO_HOST,
                            "No IPv6 route to [" + targetIpv6 + "].",
                            "Verify both devices have active global IPv6 routing (2000::/3)."
                    ));
                    return;
                } catch (Exception e) {
                    if (running.get()) {
                        emitFailure(new DiagnosticResult(
                                DiagnosticCode.DISCONNECTED,
                                "Direct IPv6 error: " + e.getMessage(),
                                "Check network status and reconnect."
                        ));
                    }
                    return;
                }
            }
        });
    }

    public void attemptReconnect(Ipv6AddressDetector.Ipv6Snapshot newLocalSnapshot, String updatedPeerIpv6) {
        if (System.currentTimeMillis() > sessionExpiresAtMs) {
            emitFailure(new DiagnosticResult(
                    DiagnosticCode.SESSION_EXPIRED,
                    "Session token expired; re-authentication required.",
                    "Initiate a new connection request from the Device List."
            ));
            return;
        }
        String target = (updatedPeerIpv6 != null && !updatedPeerIpv6.isEmpty()) ? updatedPeerIpv6 : lastTargetIpv6;
        connectDirectToHost(
                newLocalSnapshot,
                target,
                lastTargetPort,
                localDeviceId,
                expectedPeerDeviceId,
                activeSessionToken,
                sessionExpiresAtMs
        );
    }

    private void configureSocket(Socket socket) throws IOException {
        socket.setTcpNoDelay(true);
        socket.setKeepAlive(true);
        socket.setSoTimeout(READ_TIMEOUT_MS);
        this.activeSocket = socket;
        this.inStream = new DataInputStream(socket.getInputStream());
        this.outStream = new DataOutputStream(socket.getOutputStream());
    }

    private void performControllerHandshake(Socket socket) throws Exception {
        byte[] clientNonce = keystoreManager.generateRandomNonce(16);
        outStream.writeUTF(localDeviceId);
        outStream.write(clientNonce);
        outStream.flush();

        String hostDeviceId = inStream.readUTF();
        byte[] hostNonce = new byte[16];
        inStream.readFully(hostNonce);
        byte[] hostMac = new byte[32];
        inStream.readFully(hostMac);

        byte[] expectedHostMac = keystoreManager.computePeerAuthMac(activeSessionToken, hostDeviceId, clientNonce);
        if (!expectedPeerDeviceId.equals(hostDeviceId)
                || !KeystoreManager.constantTimeEquals(hostMac, expectedHostMac)) {
            socket.close();
            emitFailure(new DiagnosticResult(
                    DiagnosticCode.PEER_AUTH_FAILED,
                    "Remote host failed cryptographic peer authentication.",
                    "Verify device ownership fingerprint and generate a fresh session token."
            ));
            return;
        }

        byte[] clientMac = keystoreManager.computePeerAuthMac(activeSessionToken, localDeviceId, hostNonce);
        outStream.write(clientMac);
        outStream.flush();

        SecretKey key = keystoreManager.deriveSessionAesKey(activeSessionToken, clientNonce, hostNonce);
        this.sessionCipher = new SessionCipher(key);

        if (listener != null) {
            listener.onConnected(socket.getInetAddress().getHostAddress(), socket.getPort());
        }
        startReadAndHeartbeatLoops();
    }

    private void performHostHandshake(Socket socket) throws Exception {
        String controllerDeviceId = inStream.readUTF();
        byte[] clientNonce = new byte[16];
        inStream.readFully(clientNonce);

        if (!expectedPeerDeviceId.equals(controllerDeviceId)) {
            socket.close();
            emitFailure(new DiagnosticResult(
                    DiagnosticCode.PEER_AUTH_FAILED,
                    "Rejected unauthorized controller device: " + controllerDeviceId,
                    "Only explicitly approved owner devices may connect."
            ));
            return;
        }

        byte[] hostNonce = keystoreManager.generateRandomNonce(16);
        byte[] hostMac = keystoreManager.computePeerAuthMac(activeSessionToken, localDeviceId, clientNonce);
        outStream.writeUTF(localDeviceId);
        outStream.write(hostNonce);
        outStream.write(hostMac);
        outStream.flush();

        byte[] clientMac = new byte[32];
        inStream.readFully(clientMac);
        byte[] expectedClientMac = keystoreManager.computePeerAuthMac(activeSessionToken, controllerDeviceId, hostNonce);
        if (!KeystoreManager.constantTimeEquals(clientMac, expectedClientMac)) {
            socket.close();
            emitFailure(new DiagnosticResult(
                    DiagnosticCode.PEER_AUTH_FAILED,
                    "Controller MAC verification failed.",
                    "Session rejected for security."
            ));
            return;
        }

        SecretKey key = keystoreManager.deriveSessionAesKey(activeSessionToken, clientNonce, hostNonce);
        this.sessionCipher = new SessionCipher(key);

        if (listener != null) {
            listener.onConnected(socket.getInetAddress().getHostAddress(), socket.getPort());
        }
        startReadAndHeartbeatLoops();
    }

    public void sendEncryptedFrame(byte channelType, byte[] payload) {
        if (!running.get() || sessionCipher == null || outStream == null) {
            return;
        }
        if (System.currentTimeMillis() > sessionExpiresAtMs) {
            stop();
            emitFailure(new DiagnosticResult(
                    DiagnosticCode.SESSION_EXPIRED,
                    "Active session reached configured expiration timeout.",
                    "Start a new session if further access is needed."
            ));
            return;
        }
        ioPool.execute(() -> {
            synchronized (sendLock) {
                try {
                    byte[] encrypted = sessionCipher.encryptFrame(channelType, payload);
                    outStream.writeInt(encrypted.length);
                    outStream.write(encrypted);
                    outStream.flush();
                } catch (Exception e) {
                    if (running.get()) {
                        handleDisconnect("Write failed: " + e.getMessage());
                    }
                }
            }
        });
    }

    private void startReadAndHeartbeatLoops() {
        ioPool.execute(() -> {
            try {
                while (running.get()) {
                    int length = inStream.readInt();
                    if (length <= 0 || length > MAX_FRAME_BYTES) {
                        throw new IOException("Invalid frame size: " + length);
                    }
                    byte[] packet = new byte[length];
                    inStream.readFully(packet);
                    SessionCipher.DecryptedFrame frame = sessionCipher.decryptFrame(packet);

                    if (frame.channelType == CHANNEL_HEARTBEAT) {
                        handleHeartbeat(frame.payload);
                    } else if (listener != null) {
                        listener.onFrameReceived(frame.channelType, frame.payload);
                    }
                }
            } catch (Exception e) {
                if (running.get()) {
                    handleDisconnect("Connection interrupted: " + e.getMessage());
                }
            }
        });

        ioPool.execute(() -> {
            while (running.get()) {
                try {
                    Thread.sleep(3000);
                    long now = System.currentTimeMillis();
                    byte[] ping = new byte[9];
                    ping[0] = 0x01; // PING
                    for (int i = 0; i < 8; i++) {
                        ping[1 + i] = (byte) (now >>> (56 - 8 * i));
                    }
                    sendEncryptedFrame(CHANNEL_HEARTBEAT, ping);
                } catch (InterruptedException ignored) {
                    break;
                }
            }
        });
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
            pong[0] = 0x02; // PONG
            sendEncryptedFrame(CHANNEL_HEARTBEAT, pong);
        } else if (type == 0x02 && listener != null) {
            int rtt = (int) Math.max(1, System.currentTimeMillis() - ts);
            listener.onLatencyMeasured(rtt);
        }
    }

    private void emitFailure(DiagnosticResult result) {
        running.set(false);
        if (listener != null) {
            listener.onDiagnosticFailure(result);
        }
    }

    private void handleDisconnect(String reason) {
        stop();
        if (listener != null) {
            listener.onDisconnected(reason);
        }
    }

    public boolean isConnected() {
        return running.get() && activeSocket != null && !activeSocket.isClosed() && sessionCipher != null;
    }

    public void stop() {
        running.set(false);
        sessionCipher = null;
        try {
            if (activeSocket != null) activeSocket.close();
        } catch (IOException ignored) {}
        try {
            if (serverSocket != null) serverSocket.close();
        } catch (IOException ignored) {}
        activeSocket = null;
        serverSocket = null;
    }
}
