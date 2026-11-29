package com.ronremote.user_interface;

import android.os.Bundle;
import android.view.SurfaceHolder;
import android.view.View;
import android.widget.TextView;
import android.widget.Toast;

import androidx.annotation.NonNull;
import androidx.appcompat.app.AlertDialog;
import androidx.appcompat.app.AppCompatActivity;

import com.ronremote.R;
import com.ronremote.ipv6_network.Ipv6DirectTransport;
import com.ronremote.session_management.SessionManager;
import com.ronremote.video_decoder.H264VideoDecoder;
import com.ronremote.video_encoder.H264VideoEncoder;

import java.nio.ByteBuffer;

/**
 * Screen 7: Live Hardware H.264 Remote Screen Viewer hosting decoded video Surface,
 * normalized touch/gesture forwarding, live latency/FPS/dropped-frame telemetry,
 * Screen 8 Touch Controls overlay, and consent-gated remote clipboard alerts.
 */
public class RemoteViewerActivity extends AppCompatActivity
        implements SurfaceHolder.Callback, SessionManager.SessionObserver {

    private RemoteSurfaceTouchView surfaceView;
    private TextView txtStats;
    private TouchControlsPanelController touchControlsController;
    private H264VideoDecoder videoDecoder;

    private int currentLatencyMs = 0;
    private int currentFps = 0;
    private int currentDropped = 0;
    private int currentVideoW = 720;
    private int currentVideoH = 1280;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_remote_viewer);

        surfaceView = findViewById(R.id.remote_surface_view);
        txtStats = findViewById(R.id.txt_viewer_stats);
        View controlsRoot = findViewById(R.id.touch_controls_panel);

        touchControlsController = new TouchControlsPanelController(this, controlsRoot, surfaceView);
        surfaceView.setRemoteGestureListener(event -> SessionManager.getInstance().sendRemoteInput(event));
        surfaceView.getHolder().addCallback(this);

        findViewById(R.id.btn_toggle_touch_panel).setOnClickListener(v -> touchControlsController.toggleVisibility());
        findViewById(R.id.btn_viewer_disconnect).setOnClickListener(v -> {
            SessionManager.getInstance().disconnectActiveSession("Controller ended session");
            finish();
        });

        SessionManager.getInstance().setObserver(this);
    }

    @Override
    public void surfaceCreated(@NonNull SurfaceHolder holder) {
        videoDecoder = new H264VideoDecoder();
        try {
            videoDecoder.start(holder.getSurface(), currentVideoW, currentVideoH,
                    (renderedFps, droppedFrames, w, h) -> {
                        currentFps = renderedFps;
                        currentDropped = droppedFrames;
                        currentVideoW = w;
                        currentVideoH = h;
                        surfaceView.setRemoteVideoDimensions(w, h);
                        updateStatsBanner();
                    });
        } catch (Exception e) {
            Toast.makeText(this, "H.264 decoder init failed: " + e.getMessage(), Toast.LENGTH_LONG).show();
        }
    }

    @Override public void surfaceChanged(@NonNull SurfaceHolder holder, int format, int width, int height) {}

    @Override
    public void surfaceDestroyed(@NonNull SurfaceHolder holder) {
        if (videoDecoder != null) {
            videoDecoder.stop();
            videoDecoder = null;
        }
    }

    @Override
    public void onVideoFrameReceived(byte[] packet) {
        if (videoDecoder == null || packet == null || packet.length <= 13) return;
        ByteBuffer buf = ByteBuffer.wrap(packet);
        byte flags = buf.get();
        long ptsUs = buf.getLong();
        int width = buf.getShort() & 0xFFFF;
        int height = buf.getShort() & 0xFFFF;
        byte[] nal = new byte[buf.remaining()];
        buf.get(nal);

        if (width > 0 && height > 0) {
            surfaceView.setRemoteVideoDimensions(width, height);
        }
        boolean isConfig = (flags & 1) != 0;
        videoDecoder.queueNalUnit(nal, ptsUs, isConfig);
    }

    @Override
    public void onLatencyUpdated(int rttMs) {
        currentLatencyMs = rttMs;
        updateStatsBanner();
    }

    @Override
    public void onClipboardOfferReceived(String text) {
        runOnUiThread(() -> new AlertDialog.Builder(this)
                .setTitle("Remote Clipboard Shared")
                .setMessage("Copy text received from remote device to your clipboard?\n\n\"" + text + "\"")
                .setPositiveButton("Copy", (d, w) ->
                        SessionManager.getInstance().getAudioManager()
                                .writeRemoteClipboardWithConsent("RonRemote Peer", text))
                .setNegativeButton("Ignore", null)
                .show());
    }

    @Override
    public void onSessionEnded(String reason) {
        runOnUiThread(() -> {
            Toast.makeText(this, "Session ended: " + reason, Toast.LENGTH_SHORT).show();
            finish();
        });
    }

    private void updateStatsBanner() {
        runOnUiThread(() -> txtStats.setText(
                currentVideoW + "x" + currentVideoH
                        + " · " + currentFps + " fps · "
                        + currentLatencyMs + " ms · "
                        + currentDropped + " dropped"
        ));
    }

    @Override public void onStateChanged(String stateLabel, String detail) {}
    @Override public void onTelemetryUpdated(H264VideoEncoder.TelemetrySnapshot telemetry) {}
    @Override public void onDiagnosticFailure(Ipv6DirectTransport.DiagnosticResult diagnostic) {}
}
