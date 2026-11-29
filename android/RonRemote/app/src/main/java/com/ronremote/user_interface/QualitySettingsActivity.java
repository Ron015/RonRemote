package com.ronremote.user_interface;

import android.content.Intent;
import android.os.Bundle;
import android.widget.RadioGroup;
import android.widget.SeekBar;
import android.widget.TextView;
import android.widget.Toast;

import androidx.appcompat.app.AppCompatActivity;
import androidx.appcompat.widget.SwitchCompat;

import com.ronremote.R;
import com.ronremote.screen_capture.ScreenCaptureService;
import com.ronremote.session_management.SessionManager;
import com.ronremote.video_encoder.QualityPreset;

import java.util.Locale;

/**
 * Screen 11: H.264 Quality Presets (Low/Balanced/High/Ultra), Adaptive Bitrate toggle,
 * custom bitrate slider, and live BandwidthGraphView.
 */
public class QualitySettingsActivity extends AppCompatActivity {

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_quality_settings);

        RadioGroup radioGroup = findViewById(R.id.radio_quality_presets);
        SwitchCompat switchAdaptive = findViewById(R.id.switch_adaptive_quality);
        TextView txtBitrate = findViewById(R.id.txt_bitrate_label);
        SeekBar seekBitrate = findViewById(R.id.seek_bitrate);
        BandwidthGraphView graphView = findViewById(R.id.view_bandwidth_graph);

        QualityPreset current = SessionManager.getInstance().getPreferredQualityPreset();
        if (current == QualityPreset.LOW) radioGroup.check(R.id.rb_low);
        else if (current == QualityPreset.HIGH) radioGroup.check(R.id.rb_high);
        else if (current == QualityPreset.ULTRA) radioGroup.check(R.id.rb_ultra);
        else radioGroup.check(R.id.rb_balanced);

        seekBitrate.setProgress(current.defaultBitrateBps / 100_000);
        txtBitrate.setText(String.format(Locale.US, "Target Bitrate: %.1f Mbps", current.defaultBitrateBps / 1_000_000f));
        graphView.addBitrateSampleKbps(current.defaultBitrateBps / 1000);
        graphView.addBitrateSampleKbps(current.defaultBitrateBps / 1000);

        seekBitrate.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override
            public void onProgressChanged(SeekBar seekBar, int progress, boolean fromUser) {
                int clamped = Math.max(5, progress);
                float mbps = clamped / 10f;
                txtBitrate.setText(String.format(Locale.US, "Target Bitrate: %.1f Mbps", mbps));
                graphView.addBitrateSampleKbps(clamped * 100);
            }

            @Override public void onStartTrackingTouch(SeekBar seekBar) {}
            @Override public void onStopTrackingTouch(SeekBar seekBar) {}
        });

        findViewById(R.id.btn_save_quality).setOnClickListener(v -> {
            int checked = radioGroup.getCheckedRadioButtonId();
            QualityPreset selected = QualityPreset.BALANCED;
            if (checked == R.id.rb_low) selected = QualityPreset.LOW;
            else if (checked == R.id.rb_high) selected = QualityPreset.HIGH;
            else if (checked == R.id.rb_ultra) selected = QualityPreset.ULTRA;

            SessionManager.getInstance().setPreferredQualityPreset(selected);
            Intent updateIntent = new Intent(this, ScreenCaptureService.class);
            updateIntent.setAction(ScreenCaptureService.ACTION_UPDATE_PRESET);
            updateIntent.putExtra(ScreenCaptureService.EXTRA_PRESET_NAME, selected.name());
            startService(updateIntent);

            Toast.makeText(this, "Saved preset: " + selected.label
                    + " (Adaptive: " + (switchAdaptive.isChecked() ? "On" : "Off") + ")", Toast.LENGTH_SHORT).show();
            finish();
        });
    }
}
