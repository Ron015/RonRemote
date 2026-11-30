package com.ronremote.video_decoder;

import android.media.MediaCodec;
import android.media.MediaFormat;
import android.view.Surface;

import java.nio.ByteBuffer;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Hardware-accelerated H.264 MediaCodec decoder rendering received frames directly onto a SurfaceView.
 * Synchronizes codec lifecycle and guards buffer capacity so network resizes or late joins never stall.
 */
public class H264VideoDecoder {

    public interface DecoderStatsListener {
        void onFrameRendered(int renderedFps, int droppedFrames, int videoWidth, int videoHeight);
    }

    private final ExecutorService outputExecutor = Executors.newSingleThreadExecutor();
    private final AtomicBoolean running = new AtomicBoolean(false);
    private final Object codecLock = new Object();

    private MediaCodec decoder;
    private DecoderStatsListener statsListener;
    private int videoWidth;
    private int videoHeight;
    private int renderedInWindow = 0;
    private int droppedFrames = 0;
    private long windowStartMs = 0;
    private volatile boolean configReceived = false;

    public void start(Surface outputSurface, int width, int height, DecoderStatsListener listener) throws Exception {
        stop();
        synchronized (codecLock) {
            this.videoWidth = width;
            this.videoHeight = height;
            this.statsListener = listener;
            this.configReceived = false;

            MediaFormat format = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, width, height);
            format.setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, Math.max(width * height, 1024 * 1024));
            decoder = MediaCodec.createDecoderByType(MediaFormat.MIMETYPE_VIDEO_AVC);
            decoder.configure(format, outputSurface, null, 0);
            decoder.start();

            running.set(true);
            windowStartMs = System.currentTimeMillis();
            outputExecutor.execute(this::renderOutputLoop);
        }
    }

    public void queueNalUnit(byte[] nalData, long presentationTimeUs, boolean isConfig) {
        if (!running.get() || nalData == null || nalData.length == 0) {
            return;
        }
        if (isConfig) {
            configReceived = true;
        } else if (!configReceived) {
            return;
        }
        synchronized (codecLock) {
            if (!running.get() || decoder == null) {
                return;
            }
            try {
                int inIdx = decoder.dequeueInputBuffer(8_000);
                if (inIdx >= 0) {
                    ByteBuffer inputBuf = decoder.getInputBuffer(inIdx);
                    if (inputBuf != null) {
                        inputBuf.clear();
                        if (nalData.length <= inputBuf.remaining()) {
                            inputBuf.put(nalData);
                            int flags = isConfig ? MediaCodec.BUFFER_FLAG_CODEC_CONFIG : 0;
                            decoder.queueInputBuffer(inIdx, 0, nalData.length, presentationTimeUs, flags);
                        } else {
                            decoder.queueInputBuffer(inIdx, 0, 0, presentationTimeUs, 0);
                            droppedFrames++;
                        }
                    }
                } else {
                    droppedFrames++;
                }
            } catch (Exception e) {
                droppedFrames++;
            }
        }
    }

    private void renderOutputLoop() {
        MediaCodec.BufferInfo info = new MediaCodec.BufferInfo();
        while (running.get()) {
            try {
                MediaCodec codec;
                synchronized (codecLock) {
                    codec = this.decoder;
                }
                if (codec == null) break;

                int outIdx = codec.dequeueOutputBuffer(info, 10_000);
                if (outIdx >= 0) {
                    codec.releaseOutputBuffer(outIdx, true);
                    renderedInWindow++;
                    long now = System.currentTimeMillis();
                    long elapsed = now - windowStartMs;
                    if (elapsed >= 1000) {
                        int fps = Math.round((renderedInWindow * 1000f) / elapsed);
                        if (statsListener != null) {
                            statsListener.onFrameRendered(fps, droppedFrames, videoWidth, videoHeight);
                        }
                        renderedInWindow = 0;
                        windowStartMs = now;
                    }
                } else if (outIdx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                    MediaFormat outFmt = codec.getOutputFormat();
                    if (outFmt.containsKey(MediaFormat.KEY_WIDTH)) {
                        videoWidth = outFmt.getInteger(MediaFormat.KEY_WIDTH);
                    }
                    if (outFmt.containsKey(MediaFormat.KEY_HEIGHT)) {
                        videoHeight = outFmt.getInteger(MediaFormat.KEY_HEIGHT);
                    }
                }
            } catch (Exception ignored) {
            }
        }
    }

    public void stop() {
        running.set(false);
        synchronized (codecLock) {
            configReceived = false;
            if (decoder != null) {
                try {
                    decoder.stop();
                } catch (Exception ignored) {}
                try {
                    decoder.release();
                } catch (Exception ignored) {}
                decoder = null;
            }
        }
    }
}
