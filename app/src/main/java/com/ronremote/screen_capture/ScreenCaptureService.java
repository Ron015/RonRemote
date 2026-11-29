package com.ronremote.screen_capture;

import android.app.Notification;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.res.Configuration;
import android.hardware.display.DisplayManager;
import android.hardware.display.VirtualDisplay;
import android.media.projection.MediaProjection;
import android.media.projection.MediaProjectionManager;
import android.os.Build;
import android.os.IBinder;
import android.util.DisplayMetrics;
import android.view.Surface;
import android.view.WindowManager;

import androidx.annotation.Nullable;
import androidx.core.app.NotificationCompat;

import com.ronremote.R;
import com.ronremote.RonRemoteApplication;
import com.ronremote.security.CompatUtils;
import com.ronremote.session_management.SessionManager;
import com.ronremote.video_encoder.H264VideoEncoder;
import com.ronremote.video_encoder.QualityPreset;

import java.nio.ByteBuffer;

/**
 * Android Foreground Service managing MediaProjection screen capture, VirtualDisplay lifecycle,
 * H.264 hardware encoding, screen rotation reconfiguration, and visible active-session notifications
 * with one-tap Disconnect controls. Fully compliant with Android 6.0 (API 23) through Android 15 (API 35).
 */
public class ScreenCaptureService extends Service {

    public static final String ACTION_START_CAPTURE = "com.ronremote.action.START_CAPTURE";
    public static final String ACTION_STOP_CAPTURE = "com.ronremote.action.STOP_CAPTURE";
    public static final String ACTION_UPDATE_PRESET = "com.ronremote.action.UPDATE_PRESET";
    public static final String EXTRA_RESULT_CODE = "extra_result_code";
    public static final String EXTRA_RESULT_DATA = "extra_result_data";
    public static final String EXTRA_PRESET_NAME = "extra_preset_name";
    public static final String EXTRA_PEER_NAME = "extra_peer_name";

    private static final int NOTIFICATION_ID = 4102;
    private static volatile boolean capturing = false;

    public static boolean isCapturing() {
        return capturing;
    }

    private MediaProjection mediaProjection;
    private VirtualDisplay virtualDisplay;
    private H264VideoEncoder encoder;
    private QualityPreset activePreset = QualityPreset.BALANCED;
    private String peerName = "Remote Peer";
    private int lastOrientation = Configuration.ORIENTATION_UNDEFINED;

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        if (intent == null) {
            stopSelf();
            return START_NOT_STICKY;
        }
        String action = intent.getAction();
        if (ACTION_STOP_CAPTURE.equals(action)) {
            SessionManager.getInstance().disconnectActiveSession("User tapped Disconnect in notification");
            tearDownCapture();
            stopForeground(true);
            stopSelf();
            return START_NOT_STICKY;
        }

        if (ACTION_UPDATE_PRESET.equals(action)) {
            String presetStr = intent.getStringExtra(EXTRA_PRESET_NAME);
            if (presetStr != null) {
                activePreset = QualityPreset.valueOf(presetStr);
                reconfigurePipeline();
            }
            return START_STICKY;
        }

        if (ACTION_START_CAPTURE.equals(action)) {
            int resultCode = intent.getIntExtra(EXTRA_RESULT_CODE, 0);
            Intent resultData = intent.getParcelableExtra(EXTRA_RESULT_DATA);
            String peer = intent.getStringExtra(EXTRA_PEER_NAME);
            if (peer != null) peerName = peer;
            String presetStr = intent.getStringExtra(EXTRA_PRESET_NAME);
            if (presetStr != null) {
                activePreset = QualityPreset.valueOf(presetStr);
            }

            Notification notification = buildActiveSessionNotification();
            CompatUtils.startForegroundWithTypesCompat(
                    this, NOTIFICATION_ID, notification, true, true
            );

            if (resultData == null) {
                stopSelf();
                return START_NOT_STICKY;
            }
            startMediaProjection(resultCode, resultData);
        }
        return START_STICKY;
    }

    private Notification buildActiveSessionNotification() {
        Intent stopIntent = new Intent(this, ScreenCaptureService.class);
        stopIntent.setAction(ACTION_STOP_CAPTURE);
        int piFlags = PendingIntent.FLAG_UPDATE_CURRENT;
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            piFlags |= PendingIntent.FLAG_IMMUTABLE;
        }
        PendingIntent disconnectPi = PendingIntent.getService(this, 101, stopIntent, piFlags);

        return new NotificationCompat.Builder(this, RonRemoteApplication.CHANNEL_ACTIVE_SESSION)
                .setContentTitle("RonRemote Session Active")
                .setContentText("Encrypted WebRTC screen sharing with " + peerName)
                .setSmallIcon(android.R.drawable.presence_video_online)
                .setOngoing(true)
                .setPriority(NotificationCompat.PRIORITY_HIGH)
                .addAction(android.R.drawable.ic_menu_close_clear_cancel,
                        getString(R.string.action_disconnect), disconnectPi)
                .build();
    }

    private void startMediaProjection(int resultCode, Intent data) {
        MediaProjectionManager mpm = (MediaProjectionManager) getSystemService(Context.MEDIA_PROJECTION_SERVICE);
        if (mpm == null) {
            stopSelf();
            return;
        }
        mediaProjection = mpm.getMediaProjection(resultCode, data);
        if (mediaProjection == null) {
            stopSelf();
            return;
        }
        // Mandatory MediaProjection.Callback (enforced on Android 14 / API 34+)
        mediaProjection.registerCallback(new MediaProjection.Callback() {
            @Override
            public void onStop() {
                tearDownCapture();
                stopForeground(true);
                stopSelf();
            }
        }, null);

        lastOrientation = getResources().getConfiguration().orientation;
        reconfigurePipeline();
    }

    private void reconfigurePipeline() {
        if (mediaProjection == null) return;
        if (virtualDisplay != null) {
            virtualDisplay.release();
            virtualDisplay = null;
        }
        if (encoder != null) {
            encoder.stop();
        }

        DisplayMetrics metrics = new DisplayMetrics();
        WindowManager wm = (WindowManager) getSystemService(Context.WINDOW_SERVICE);
        if (wm != null) {
            wm.getDefaultDisplay().getRealMetrics(metrics);
        } else {
            metrics = getResources().getDisplayMetrics();
        }

        QualityPreset.StreamConfig config = new QualityPreset.StreamConfig(
                activePreset, metrics.widthPixels, metrics.heightPixels
        );

        encoder = new H264VideoEncoder();
        try {
            Surface inputSurface = encoder.start(config, new H264VideoEncoder.EncodedFrameListener() {
                @Override
                public void onEncodedNalUnit(byte[] nalPacket, boolean isConfig, boolean isKeyFrame, long ptsUs) {
                    // Header: 1 byte flags | 8 bytes PTS | 2 bytes width | 2 bytes height | payload
                    ByteBuffer frame = ByteBuffer.allocate(13 + nalPacket.length);
                    byte flags = (byte) ((isConfig ? 1 : 0) | (isKeyFrame ? 2 : 0));
                    frame.put(flags);
                    frame.putLong(ptsUs);
                    frame.putShort((short) config.customWidth);
                    frame.putShort((short) config.customHeight);
                    frame.put(nalPacket);
                    SessionManager.getInstance().sendVideoPacket(frame.array());
                }

                @Override
                public void onTelemetryUpdated(H264VideoEncoder.TelemetrySnapshot telemetry) {
                    SessionManager.getInstance().publishEncoderTelemetry(telemetry);
                }
            });

            virtualDisplay = mediaProjection.createVirtualDisplay(
                    "RonRemote-VirtualDisplay",
                    config.customWidth,
                    config.customHeight,
                    metrics.densityDpi,
                    DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
                    inputSurface,
                    null,
                    null
            );
            capturing = true;
            SessionManager.getInstance().attachActiveEncoder(encoder);
        } catch (Exception e) {
            tearDownCapture();
            stopSelf();
        }
    }

    @Override
    public void onConfigurationChanged(Configuration newConfig) {
        super.onConfigurationChanged(newConfig);
        if (newConfig.orientation != lastOrientation) {
            lastOrientation = newConfig.orientation;
            reconfigurePipeline();
        }
    }

    private void tearDownCapture() {
        capturing = false;
        SessionManager.getInstance().attachActiveEncoder(null);
        if (virtualDisplay != null) {
            virtualDisplay.release();
            virtualDisplay = null;
        }
        if (encoder != null) {
            encoder.stop();
            encoder = null;
        }
        if (mediaProjection != null) {
            try {
                mediaProjection.stop();
            } catch (Exception ignored) {}
            mediaProjection = null;
        }
    }

    @Override
    public void onDestroy() {
        tearDownCapture();
        super.onDestroy();
    }

    @Nullable
    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }
}
