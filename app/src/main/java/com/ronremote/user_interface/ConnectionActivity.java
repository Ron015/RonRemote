package com.ronremote.user_interface;

import android.content.Intent;
import android.os.Bundle;
import android.widget.Button;
import android.widget.TextView;

import androidx.appcompat.app.AppCompatActivity;

import com.ronremote.R;
import com.ronremote.device_management.DeviceEntity;
import com.ronremote.session_management.SessionManager;
import com.ronremote.video_encoder.H264VideoEncoder;
import com.ronremote.webrtc_signaling.ChannelProtocol;

/**
 * Screen 6: Firebase Signaling, Credential Token Exchange & WebRTC Peer Connection Screen.
 * Displays live step-by-step WebRTC signaling progress and automatically launches the Remote Screen
 * Viewer as soon as the encrypted WebRTC DataChannel connects.
 */
public class ConnectionActivity extends AppCompatActivity implements SessionManager.SessionObserver {

    public static final String EXTRA_DEVICE_ID = "extra_device_id";
    public static final String EXTRA_DEVICE_NAME = "extra_device_name";

    private TextView txtState;
    private TextView txtDiagnostic;
    private Button btnOpenViewer;
    private Button btnOpenFiles;
    private Button btnRetry;
    private boolean autoOpenedViewer = false;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_connection);

        TextView txtPeerName = findViewById(R.id.txt_conn_peer_name);
        TextView txtPeerMeta = findViewById(R.id.txt_conn_peer_meta);
        txtState = findViewById(R.id.txt_conn_state);
        txtDiagnostic = findViewById(R.id.txt_conn_diagnostic);
        btnOpenViewer = findViewById(R.id.btn_conn_open_viewer);
        btnOpenFiles = findViewById(R.id.btn_conn_open_files);
        btnRetry = findViewById(R.id.btn_conn_retry);

        DeviceEntity target = new DeviceEntity();
        target.deviceId = getIntent().getStringExtra(EXTRA_DEVICE_ID);
        target.deviceName = getIntent().getStringExtra(EXTRA_DEVICE_NAME);

        txtPeerName.setText(target.deviceName != null ? target.deviceName : "Target Device");
        txtPeerMeta.setText("Firebase Signaling & WebRTC · Peer ID: " + target.deviceId);

        btnOpenViewer.setOnClickListener(v ->
                startActivity(new Intent(ConnectionActivity.this, RemoteViewerActivity.class)));

        btnOpenFiles.setOnClickListener(v ->
                startActivity(new Intent(ConnectionActivity.this, FileManagerActivity.class)));

        btnRetry.setOnClickListener(v -> {
            btnRetry.setEnabled(false);
            autoOpenedViewer = false;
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
    protected void onResume() {
        super.onResume();
        SessionManager.getInstance().setObserver(this);
        if (SessionManager.getInstance().isConnected()) {
            btnOpenViewer.setEnabled(true);
            btnOpenFiles.setEnabled(true);
            btnRetry.setEnabled(false);
        }
    }

    @Override
    public void onStateChanged(String stateLabel, String detail) {
        runOnUiThread(() -> {
            txtState.setText(stateLabel);
            txtDiagnostic.setText(detail);
            boolean ready = stateLabel != null && stateLabel.startsWith("Connected");
            btnOpenViewer.setEnabled(ready);
            btnOpenFiles.setEnabled(ready);
            btnRetry.setEnabled(!ready);

            if (ready && !autoOpenedViewer && !isFinishing() && !isDestroyed()) {
                autoOpenedViewer = true;
                startActivity(new Intent(ConnectionActivity.this, RemoteViewerActivity.class));
            }
        });
    }

    @Override
    public void onDiagnosticFailure(ChannelProtocol.DiagnosticResult diagnostic) {
        runOnUiThread(() -> {
            txtState.setText("Connection Issue: " + diagnostic.code.name());
            txtDiagnostic.setText(diagnostic.summary + "\n\nNext Step:\n" + diagnostic.remediation);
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
