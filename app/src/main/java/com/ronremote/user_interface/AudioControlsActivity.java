package com.ronremote.user_interface;

import android.Manifest;
import android.os.Bundle;
import android.widget.Button;
import android.widget.SeekBar;
import android.widget.TextView;
import android.widget.Toast;

import androidx.appcompat.app.AppCompatActivity;
import androidx.core.app.ActivityCompat;

import com.ronremote.R;
import com.ronremote.audio_communication.AudioCommunicationManager;
import com.ronremote.remote_input.RemoteInputEvent;
import com.ronremote.security.CompatUtils;
import com.ronremote.session_management.SessionManager;

/**
 * Screen 10: Two-Way Audio Streaming Controls & Explicit-Consent Clipboard Sharing.
 */
public class AudioControlsActivity extends AppCompatActivity {

    private static final int REQ_RECORD_AUDIO = 6201;

    private AudioCommunicationManager audioManager;
    private Button btnToggleStream;
    private Button btnMute;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_audio_controls);

        audioManager = SessionManager.getInstance().getAudioManager();
        btnToggleStream = findViewById(R.id.btn_audio_toggle_stream);
        btnMute = findViewById(R.id.btn_audio_mute);
        TextView txtVolume = findViewById(R.id.txt_volume_label);
        SeekBar seekVolume = findViewById(R.id.seek_remote_volume);

        updateAudioButtonLabels();

        btnToggleStream.setOnClickListener(v -> {
            if (audioManager.isStreaming()) {
                audioManager.stop();
            } else {
                if (!CompatUtils.hasAudioRecordPermission(this)) {
                    ActivityCompat.requestPermissions(this,
                            new String[]{Manifest.permission.RECORD_AUDIO}, REQ_RECORD_AUDIO);
                    return;
                }
                audioManager.startTwoWayAudio();
            }
            updateAudioButtonLabels();
        });

        btnMute.setOnClickListener(v -> {
            audioManager.setMicMuted(!audioManager.isMicMuted());
            updateAudioButtonLabels();
        });

        seekVolume.setProgress(Math.round(audioManager.getPlaybackVolume() * 100));
        seekVolume.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override
            public void onProgressChanged(SeekBar seekBar, int progress, boolean fromUser) {
                txtVolume.setText("Remote Audio Volume: " + progress + "%");
                audioManager.setPlaybackVolume(progress / 100f);
            }

            @Override public void onStartTrackingTouch(SeekBar seekBar) {}
            @Override public void onStopTrackingTouch(SeekBar seekBar) {}
        });

        findViewById(R.id.btn_send_clipboard).setOnClickListener(v -> {
            String clip = audioManager.readLocalClipboardText();
            if (clip.isEmpty()) {
                Toast.makeText(this, "Local clipboard is empty.", Toast.LENGTH_SHORT).show();
                return;
            }
            SessionManager.getInstance().sendRemoteInput(RemoteInputEvent.clipboardOffer(clip, 0));
            Toast.makeText(this, "Clipboard offer sent to peer (requires peer consent).", Toast.LENGTH_SHORT).show();
        });
    }

    private void updateAudioButtonLabels() {
        btnToggleStream.setText(audioManager.isStreaming() ? "Stop Two-Way Audio" : "Start Two-Way Audio");
        btnMute.setText(audioManager.isMicMuted() ? "Unmute Microphone" : "Mute Microphone");
    }
}
