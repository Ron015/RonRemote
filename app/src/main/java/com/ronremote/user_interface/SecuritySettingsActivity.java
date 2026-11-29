package com.ronremote.user_interface;

import android.content.Intent;
import android.os.Bundle;
import android.provider.Settings;
import android.widget.SeekBar;
import android.widget.TextView;
import android.widget.Toast;

import androidx.appcompat.app.AppCompatActivity;
import androidx.appcompat.widget.SwitchCompat;

import com.ronremote.R;
import com.ronremote.RonRemoteApplication;
import com.ronremote.session_management.SessionManager;

/**
 * Screen 12: Security, Keystore Identity Fingerprint, Session Token Expiration,
 * Explicit Consent Enforcement, and Android Accessibility Settings launcher.
 */
public class SecuritySettingsActivity extends AppCompatActivity {

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_security_settings);

        TextView txtFingerprint = findViewById(R.id.txt_sec_fingerprint);
        SwitchCompat switchConsent = findViewById(R.id.switch_require_consent);
        TextView txtTtl = findViewById(R.id.txt_session_ttl_label);
        SeekBar seekTtl = findViewById(R.id.seek_session_ttl);

        txtFingerprint.setText(RonRemoteApplication.getInstance().getKeystoreManager().getPublicKeyFingerprint());
        switchConsent.setChecked(SessionManager.getInstance().isRequireConsentPrompt());

        int currentTtl = SessionManager.getInstance().getSessionTimeoutMinutes();
        seekTtl.setProgress(currentTtl);
        txtTtl.setText("Session Token Expiration: " + currentTtl + " min");

        seekTtl.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override
            public void onProgressChanged(SeekBar seekBar, int progress, boolean fromUser) {
                int mins = Math.max(5, progress);
                txtTtl.setText("Session Token Expiration: " + mins + " min");
            }

            @Override public void onStartTrackingTouch(SeekBar seekBar) {}
            @Override public void onStopTrackingTouch(SeekBar seekBar) {}
        });

        findViewById(R.id.btn_open_accessibility_settings).setOnClickListener(v ->
                startActivity(new Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)));

        findViewById(R.id.btn_save_security).setOnClickListener(v -> {
            SessionManager.getInstance().setRequireConsentPrompt(switchConsent.isChecked());
            SessionManager.getInstance().setSessionTimeoutMinutes(Math.max(5, seekTtl.getProgress()));
            Toast.makeText(this, "Security policy updated.", Toast.LENGTH_SHORT).show();
            finish();
        });
    }
}
