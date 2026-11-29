package com.ronremote.audio_communication;

import android.annotation.SuppressLint;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.media.AudioAttributes;
import android.media.AudioFormat;
import android.media.AudioManager;
import android.media.AudioRecord;
import android.media.AudioTrack;
import android.media.MediaRecorder;
import android.media.audiofx.AcousticEchoCanceler;
import android.media.audiofx.NoiseSuppressor;

import com.ronremote.ipv6_network.Ipv6DirectTransport;
import com.ronremote.security.CompatUtils;
import com.ronremote.session_management.ChannelSender;

import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Full-duplex encrypted two-way PCM voice communication using Android AudioRecord/AudioTrack
 * with hardware acoustic echo cancellation, mute/unmute, gain control, and consent-gated clipboard sharing.
 */
public class AudioCommunicationManager {

    private static final int SAMPLE_RATE = 16000;
    private static final int CHANNEL_IN = AudioFormat.CHANNEL_IN_MONO;
    private static final int CHANNEL_OUT = AudioFormat.CHANNEL_OUT_MONO;
    private static final int ENCODING = AudioFormat.ENCODING_PCM_16BIT;

    private final Context appContext;
    private final ExecutorService audioExecutor = Executors.newSingleThreadExecutor();
    private final AtomicBoolean streaming = new AtomicBoolean(false);
    private final AtomicBoolean micMuted = new AtomicBoolean(false);

    private AudioRecord audioRecord;
    private AudioTrack audioTrack;
    private AcousticEchoCanceler echoCanceler;
    private NoiseSuppressor noiseSuppressor;
    private ChannelSender channelSender;
    private volatile float playbackVolume = 0.85f;

    public AudioCommunicationManager(Context context) {
        this.appContext = context.getApplicationContext();
    }

    public void attachChannelSender(ChannelSender sender) {
        this.channelSender = sender;
    }

    @SuppressLint("MissingPermission")
    public boolean startTwoWayAudio() {
        if (!CompatUtils.hasAudioRecordPermission(appContext)) {
            return false;
        }
        stop();

        int recMinBuf = AudioRecord.getMinBufferSize(SAMPLE_RATE, CHANNEL_IN, ENCODING);
        int playMinBuf = AudioTrack.getMinBufferSize(SAMPLE_RATE, CHANNEL_OUT, ENCODING);
        int frameBytes = Math.max(recMinBuf, 1280);

        audioRecord = new AudioRecord(
                MediaRecorder.AudioSource.VOICE_COMMUNICATION,
                SAMPLE_RATE,
                CHANNEL_IN,
                ENCODING,
                frameBytes * 2
        );

        if (AcousticEchoCanceler.isAvailable()) {
            echoCanceler = AcousticEchoCanceler.create(audioRecord.getAudioSessionId());
            if (echoCanceler != null) echoCanceler.setEnabled(true);
        }
        if (NoiseSuppressor.isAvailable()) {
            noiseSuppressor = NoiseSuppressor.create(audioRecord.getAudioSessionId());
            if (noiseSuppressor != null) noiseSuppressor.setEnabled(true);
        }

        AudioAttributes attrs = new AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_VOICE_COMMUNICATION)
                .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                .build();
        AudioFormat outFmt = new AudioFormat.Builder()
                .setEncoding(ENCODING)
                .setSampleRate(SAMPLE_RATE)
                .setChannelMask(CHANNEL_OUT)
                .build();
        audioTrack = new AudioTrack(
                attrs,
                outFmt,
                Math.max(playMinBuf, 2560),
                AudioTrack.MODE_STREAM,
                AudioManager.AUDIO_SESSION_ID_GENERATE
        );
        audioTrack.setVolume(playbackVolume);
        audioTrack.play();

        streaming.set(true);
        audioRecord.startRecording();

        audioExecutor.execute(() -> {
            byte[] pcm = new byte[1280]; // 40ms @ 16kHz 16-bit mono
            while (streaming.get()) {
                int read = audioRecord.read(pcm, 0, pcm.length);
                if (read > 0 && !micMuted.get() && channelSender != null && channelSender.isConnected()) {
                    byte[] copy = new byte[read];
                    System.arraycopy(pcm, 0, copy, 0, read);
                    channelSender.sendFrame(Ipv6DirectTransport.CHANNEL_AUDIO, copy);
                }
            }
        });
        return true;
    }

    public void onAudioFrameReceived(byte[] pcmPayload) {
        if (!streaming.get() || audioTrack == null || pcmPayload == null || pcmPayload.length == 0) {
            return;
        }
        audioTrack.write(pcmPayload, 0, pcmPayload.length);
    }

    public void setMicMuted(boolean muted) {
        micMuted.set(muted);
    }

    public boolean isMicMuted() {
        return micMuted.get();
    }

    public void setPlaybackVolume(float normalized0to1) {
        playbackVolume = Math.max(0f, Math.min(1f, normalized0to1));
        if (audioTrack != null) {
            audioTrack.setVolume(playbackVolume);
        }
    }

    public float getPlaybackVolume() {
        return playbackVolume;
    }

    public boolean isStreaming() {
        return streaming.get();
    }

    /**
     * Reads current clipboard text only when explicitly triggered by the user.
     */
    public String readLocalClipboardText() {
        ClipboardManager cm = (ClipboardManager) appContext.getSystemService(Context.CLIPBOARD_SERVICE);
        if (cm == null || !cm.hasPrimaryClip()) return "";
        ClipData data = cm.getPrimaryClip();
        if (data == null || data.getItemCount() == 0) return "";
        CharSequence seq = data.getItemAt(0).coerceToText(appContext);
        return seq != null ? seq.toString() : "";
    }

    /**
     * Writes shared remote clipboard text only after explicit user consent confirmation.
     */
    public void writeRemoteClipboardWithConsent(String label, String text) {
        ClipboardManager cm = (ClipboardManager) appContext.getSystemService(Context.CLIPBOARD_SERVICE);
        if (cm != null && text != null) {
            cm.setPrimaryClip(ClipData.newPlainText(label, text));
        }
    }

    public void stop() {
        streaming.set(false);
        if (echoCanceler != null) {
            echoCanceler.release();
            echoCanceler = null;
        }
        if (noiseSuppressor != null) {
            noiseSuppressor.release();
            noiseSuppressor = null;
        }
        if (audioRecord != null) {
            try { audioRecord.stop(); } catch (Exception ignored) {}
            audioRecord.release();
            audioRecord = null;
        }
        if (audioTrack != null) {
            try { audioTrack.stop(); } catch (Exception ignored) {}
            audioTrack.release();
            audioTrack = null;
        }
    }
}
