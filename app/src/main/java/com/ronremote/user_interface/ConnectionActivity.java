package com.ronremote.user_interface;

import android.content.Intent;
import android.os.Bundle;
import android.widget.Button;
import android.widget.TextView;

import androidx.appcompat.app.AppCompatActivity;

import com.ronremote.R;
import com.ronremote.device_management.DeviceEntity;
import com.ronremote.ipv6_network.Ipv6DirectTransport;
import com.ronremote.session_management.SessionManager;
import com.ronremote.video_encoder.H264VideoEncoder;

/**
 * Screen 6: Firebase Signaling & WebRTC Peer Connection Screen (works on IPv4, IPv6, Wi-Fi & Cellular).
 */
public class ConnectionActivity extends AppCompatActivity implements SessionManager.SessionObserver {

    public static final String EXTRA_DEVICE_ID = "extra_device_id";
    public static final String EXTRA_DEVICE_NAME = "extra_device_name";
    public static final String EXTRA_DEVICE_IPV6 = "extra_device_ipv6";
    public static final String EXTRA_DEVICE_PORT = "extra_device_port";

    private TextView txtState;
    private TextView txtDiagnostic;
    private Button btnOpenViewer;
    private Button btnOpenFiles;
    private Button btnRetry;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_connection);

        TextView txtPeerName = findViewById(R.id.txt_conn_peer_name);
        TextView txtPeerIpv6 = findViewById(R.id.txt_conn_peer_ipv6);
        txtState = findViewById(R.id.txt_conn_state);
        txtDiagnostic = findViewById(R.id.txt_conn_diagnostic);
        btnOpenViewer = findViewById(R.id.btn_conn_open_viewer);
        btnOpenFiles = findViewById(R.id.btn_conn_open_files);
        btnRetry = findViewById(R.id.btn_conn_retry);

        DeviceEntity target = new DeviceEntity();
        target.deviceId = getIntent().getStringExtra(EXTRA_DEVICE_ID);
        target.deviceName = getIntent().getStringExtra(EXTRA_DEVICE_NAME);
        target.ipv6Address = getIntent().getStringExtra(EXTRA_DEVICE_IPV6);
        target.ipv6Port = getIntent().getIntExtra(EXTRA_DEVICE_PORT, Ipv6DirectTransport.DEFAULT_LISTEN_PORT);

        txtPeerName.setText(target.deviceName != null ? target.deviceName : "Target Device");
        txtPeerIpv6.setText("Firebase Signaling · Peer ID: " + target.deviceId);

        btnOpenViewer.setOnClickListener(v ->
                startActivity(new Intent(ConnectionActivity.this, RemoteViewerActivity.class)));

        btnOpenFiles.setOnClickListener(v ->
                startActivity(new Intent(ConnectionActivity.this, FileManagerActivity.class)));

        btnRetry.setOnClickListener(v -> {
            btnRetry.setEnabled(false);
            SessionManager.getInstance().retryFirebaseWebRtcConnection();
        });

        findViewById(R.id.btn_conn_disconnect).setOnClickListener(v -> {
            SessionManager.getInstance().disconnectActiveSession("Cancelled from Connection screen");
            finish();
        });

        SessionManager.getInstance().setObserver(this);
        SessionManager.getInstance().initiateControllerSession(target);
    }

    @Override
    public void onStateChanged(String stateLabel, String detail) {
        runOnUiThread(() -> {
            txtState.setText(stateLabel);
            txtDiagnostic.setText(detail);
            boolean ready = stateLabel.startsWith("Connected");
            btnOpenViewer.setEnabled(ready);
            btnOpenFiles.setEnabled(ready);
            if (stateLabel.startsWith("Connecting") || stateLabel.startsWith("Retrying")) {
                btnRetry.setEnabled(true);
            }
            if (ready) {
                btnRetry.setEnabled(false);
            }
        });
    }

    @Override
    public void onDiagnosticFailure(Ipv6DirectTransport.DiagnosticResult diagnostic) {
        runOnUiThread(() -> {
            txtState.setText("Connection Issue: " + diagnostic.code.name());
            txtDiagnostic.setText(diagnostic.summary + "\n\nNext Step: " + diagnostic.remediation);
            btnOpenViewer.setEnabled(false);
            btnOpenFiles.setEnabled(false);
            btnRetry.setEnabled(true);
        });
    }

    @Override
    public void onSessionEnded(String reason) {
        runOnUiThread(() -> {
            txtState.setText("Disconnected");
            txtDiagnostic.setText(reason);
            btnOpenViewer.setEnabled(false);
            btnOpenFiles.setEnabled(false);
            btnRetry.setEnabled(false);
        });
    }

    @Override public void onVideoFrameReceived(byte[] packet) {}
    @Override public void onTelemetryUpdated(H264VideoEncoder.TelemetrySnapshot telemetry) {}
    @Override public void onLatencyUpdated(int rttMs) {}
    @Override public void onClipboardOfferReceived(String text) {}
}
