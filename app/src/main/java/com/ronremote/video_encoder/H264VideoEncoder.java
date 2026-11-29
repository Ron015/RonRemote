package com.ronremote.video_encoder;

import android.media.MediaCodec;
import android.media.MediaCodecInfo;
import android.media.MediaFormat;
import android.os.Bundle;
import android.view.Surface;

import com.ronremote.security.CompatUtils;

import java.nio.ByteBuffer;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Hardware-accelerated H.264 (video/avc) MediaCodec encoder reading from a VirtualDisplay Surface.
 * Features:
 * - Hardware encoder preference on API 23-35
 * - Dynamic runtime bitrate adjustment & keyframe requests
 * - Adaptive Quality Controller reacting to RTT latency, bandwidth, and dropped frames
 * - Clean reconfiguration on screen orientation changes
 */
public class H264VideoEncoder {

    public static class TelemetrySnapshot {
        public final int width;
        public final int height;
        public final int targetFps;
        public final int actualFps;
        public final int bitrateKbps;
        public final int latencyMs;
        public final int droppedFrames;
        public final boolean hardwareAccelerated;

        public TelemetrySnapshot(
                int width, int height, int targetFps, int actualFps,
                int bitrateKbps, int latencyMs, int droppedFrames, boolean hardwareAccelerated
        ) {
            this.width = width;
            this.height = height;
            this.targetFps = targetFps;
            this.actualFps = actualFps;
            this.bitrateKbps = bitrateKbps;
            this.latencyMs = latencyMs;
            this.droppedFrames = droppedFrames;
            this.hardwareAccelerated = hardwareAccelerated;
        }
    }

    public interface EncodedFrameListener {
        void onEncodedNalUnit(byte[] nalPacket, boolean isConfig, boolean isKeyFrame, long presentationTimeUs);
        void onTelemetryUpdated(TelemetrySnapshot telemetry);
    }

    private final ExecutorService drainExecutor = Executors.newSingleThreadExecutor();
    private final AtomicBoolean encoding = new AtomicBoolean(false);

    private MediaCodec mediaCodec;
    private Surface inputSurface;
    private EncodedFrameListener listener;

    private int width;
    private int height;
    private int targetFps;
    private int currentBitrateBps;
    private int minBitrateBps = 450_000;
    private int maxBitrateBps = 14_000_000;
    private boolean adaptiveEnabled = true;
    private boolean hardwareAccelerated = false;

    private volatile int lastLatencyMs = 0;
    private volatile byte[] cachedCodecConfig = null;
    private int framesInWindow = 0;
    private int droppedFramesTotal = 0;
    private long bytesInWindow = 0;
    private long windowStartMs = 0;

    public Surface start(QualityPreset.StreamConfig config, EncodedFrameListener listener) throws Exception {
        stop();
        this.listener = listener;
        this.width = config.customWidth;
        this.height = config.customHeight;
        this.targetFps = config.fps;
        this.currentBitrateBps = config.bitrateBps;
        this.adaptiveEnabled = config.adaptiveQualityEnabled;
        this.cachedCodecConfig = null;

        MediaFormat format = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, width, height);
        format.setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface);
        format.setInteger(MediaFormat.KEY_BIT_RATE, currentBitrateBps);
        format.setInteger(MediaFormat.KEY_FRAME_RATE, targetFps);
        format.setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 2);
        format.setInteger(MediaFormat.KEY_REPEAT_PREVIOUS_FRAME_AFTER, 1_000_000 / Math.max(1, targetFps));

        String hwEncoder = CompatUtils.findHardwareAvcEncoderName();
        if (hwEncoder != null) {
            mediaCodec = MediaCodec.createByCodecName(hwEncoder);
            hardwareAccelerated = true;
        } else {
            mediaCodec = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_VIDEO_AVC);
            hardwareAccelerated = false;
        }

        mediaCodec.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE);
        inputSurface = mediaCodec.createInputSurface();
        mediaCodec.start();

        encoding.set(true);
        windowStartMs = System.currentTimeMillis();
        framesInWindow = 0;
        bytesInWindow = 0;
        drainExecutor.execute(this::drainLoop);
        return inputSurface;
    }

    private void drainLoop() {
        MediaCodec.BufferInfo info = new MediaCodec.BufferInfo();
        while (encoding.get()) {
            try {
                int outIndex = mediaCodec.dequeueOutputBuffer(info, 10_000);
                if (outIndex >= 0) {
                    ByteBuffer outBuf = mediaCodec.getOutputBuffer(outIndex);
                    if (outBuf != null && info.size > 0) {
                        outBuf.position(info.offset);
                        outBuf.limit(info.offset + info.size);
                        byte[] packet = new byte[info.size];
                        outBuf.get(packet);

                        boolean isConfig = (info.flags & MediaCodec.BUFFER_FLAG_CODEC_CONFIG) != 0;
                        boolean isKey = (info.flags & MediaCodec.BUFFER_FLAG_KEY_FRAME) != 0;
                        if (isConfig) {
                            cachedCodecConfig = packet.clone();
                        } else {
                            framesInWindow++;
                            bytesInWindow += info.size;
                        }
                        if (listener != null) {
                            listener.onEncodedNalUnit(packet, isConfig, isKey, info.presentationTimeUs);
                        }
                    }
                    mediaCodec.releaseOutputBuffer(outIndex, false);
                    maybePublishTelemetry();
                }
            } catch (Exception e) {
                if (encoding.get()) {
                    droppedFramesTotal++;
                }
            }
        }
    }

    private void maybePublishTelemetry() {
        long now = System.currentTimeMillis();
        long elapsed = now - windowStartMs;
        if (elapsed >= 1000) {
            int actualFps = Math.round((framesInWindow * 1000f) / elapsed);
            int measuredKbps = Math.round((bytesInWindow * 8f) / elapsed);
            if (actualFps < targetFps - 3) {
                droppedFramesTotal += Math.max(0, targetFps - actualFps);
            }
            if (listener != null) {
                listener.onTelemetryUpdated(new TelemetrySnapshot(
                        width, height, targetFps, actualFps,
                        measuredKbps, lastLatencyMs, droppedFramesTotal, hardwareAccelerated
                ));
            }
            framesInWindow = 0;
            bytesInWindow = 0;
            windowStartMs = now;
        }
    }

    /**
     * Adaptive Bitrate (ABR) controller responding to live WebRTC RTT measurements.
     */
    public void onNetworkLatencySample(int rttMs) {
        this.lastLatencyMs = rttMs;
        if (!adaptiveEnabled || mediaCodec == null || !encoding.get()) {
            return;
        }
        int nextBitrate = currentBitrateBps;
        if (rttMs > 180) {
            nextBitrate = Math.max(minBitrateBps, (int) (currentBitrateBps * 0.75f));
        } else if (rttMs > 110) {
            nextBitrate = Math.max(minBitrateBps, (int) (currentBitrateBps * 0.90f));
        } else if (rttMs < 55) {
            nextBitrate = Math.min(maxBitrateBps, (int) (currentBitrateBps * 1.10f));
        }
        if (Math.abs(nextBitrate - currentBitrateBps) > 150_000) {
            updateBitrate(nextBitrate);
        }
    }

    public void updateBitrate(int newBitrateBps) {
        if (mediaCodec == null || !encoding.get()) return;
        currentBitrateBps = Math.max(minBitrateBps, Math.min(maxBitrateBps, newBitrateBps));
        Bundle params = new Bundle();
        params.putInt(MediaCodec.PARAMETER_KEY_VIDEO_BITRATE, currentBitrateBps);
        mediaCodec.setParameters(params);
    }

    public void requestKeyFrame() {
        if (mediaCodec == null || !encoding.get()) return;
        Bundle params = new Bundle();
        params.putInt(MediaCodec.PARAMETER_KEY_REQUEST_SYNC_FRAME, 0);
        mediaCodec.setParameters(params);
    }

    /**
     * Immediately re-emits cached H.264 SPS/PPS headers followed by an IDR sync frame request
     * so a newly attached RemoteViewerActivity decoder starts rendering without waiting.
     */
    public void resendConfigAndKeyFrame() {
        if (!encoding.get()) return;
        byte[] configCopy = cachedCodecConfig;
        if (configCopy != null && listener != null) {
            listener.onEncodedNalUnit(configCopy, true, false, System.nanoTime() / 1000L);
        }
        requestKeyFrame();
    }

    public void stop() {
        encoding.set(false);
        if (mediaCodec != null) {
            try {
                mediaCodec.stop();
            } catch (Exception ignored) {}
            try {
                mediaCodec.release();
            } catch (Exception ignored) {}
            mediaCodec = null;
        }
        if (inputSurface != null) {
            inputSurface.release();
            inputSurface = null;
        }
    }
}
