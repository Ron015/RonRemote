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
import com.ronremote.session_management.SessionManager;
import com.ronremote.video_decoder.H264VideoDecoder;
import com.ronremote.video_encoder.H264VideoEncoder;
import com.ronremote.webrtc_signaling.ChannelProtocol;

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

    private SurfaceHolder activeSurfaceHolder;
    private volatile boolean receivedConfigHeader = false;
    private final Runnable keyframeRetryTask = new Runnable() {
        @Override
        public void run() {
            if (!receivedConfigHeader && activeSurfaceHolder != null && !isFinishing() && !isDestroyed()) {
                SessionManager.getInstance().requestRemoteKeyFrame();
                surfaceView.postDelayed(this, 1500L);
            }
        }
    };

    @Override
    public void surfaceCreated(@NonNull SurfaceHolder holder) {
        this.activeSurfaceHolder = holder;
        txtStats.setText("Connected · Waiting for Host screen stream (approve MediaProjection on Host)...");
        startDecoderForSize(currentVideoW, currentVideoH);
        SessionManager.getInstance().requestRemoteKeyFrame();
        surfaceView.removeCallbacks(keyframeRetryTask);
        surfaceView.postDelayed(keyframeRetryTask, 1000L);
    }

    private synchronized void startDecoderForSize(int width, int height) {
        if (activeSurfaceHolder == null) return;
        if (videoDecoder != null) {
            videoDecoder.stop();
        }
        currentVideoW = width;
        currentVideoH = height;
        receivedConfigHeader = false;
        videoDecoder = new H264VideoDecoder();
        try {
            videoDecoder.start(activeSurfaceHolder.getSurface(), width, height,
                    (renderedFps, droppedFrames, w, h) -> {
                        currentFps = renderedFps;
                        currentDropped = droppedFrames;
                        currentVideoW = w;
                        currentVideoH = h;
                        surfaceView.setRemoteVideoDimensions(w, h);
                        updateStatsBanner();
                    });
        } catch (Exception e) {
            runOnUiThread(() ->
                    Toast.makeText(this, "H.264 decoder init failed: " + e.getMessage(), Toast.LENGTH_LONG).show());
        }
    }

    @Override public void surfaceChanged(@NonNull SurfaceHolder holder, int format, int width, int height) {}

    @Override
    public void surfaceDestroyed(@NonNull SurfaceHolder holder) {
        activeSurfaceHolder = null;
        if (surfaceView != null) {
            surfaceView.removeCallbacks(keyframeRetryTask);
        }
        if (videoDecoder != null) {
            videoDecoder.stop();
            videoDecoder = null;
        }
    }

    @Override
    public void onVideoFrameReceived(byte[] packet) {
        if (packet == null || packet.length <= 13 || activeSurfaceHolder == null) return;
        ByteBuffer buf = ByteBuffer.wrap(packet);
        byte flags = buf.get();
        long ptsUs = buf.getLong();
        int width = buf.getShort() & 0xFFFF;
        int height = buf.getShort() & 0xFFFF;
        byte[] nal = new byte[buf.remaining()];
        buf.get(nal);

        boolean isConfig = (flags & 1) != 0;
        if (width > 0 && height > 0 && (width != currentVideoW || height != currentVideoH)) {
            startDecoderForSize(width, height);
            surfaceView.setRemoteVideoDimensions(width, height);
            if (!isConfig) {
                SessionManager.getInstance().requestRemoteKeyFrame();
                return;
            }
        }
        if (videoDecoder == null) return;
        if (isConfig) {
            receivedConfigHeader = true;
        }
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
    @Override public void onDiagnosticFailure(ChannelProtocol.DiagnosticResult diagnostic) {}
}
