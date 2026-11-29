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
import com.ronremote.security.CompatUtils;
import com.ronremote.session_management.HostKeepAliveService;
import com.ronremote.session_management.SessionManager;

/**
 * Screen 12: Security Policy, Auto-Approve Requests, Auto-Start Background Foreground Service,
 * Battery Optimization Exemption, Full File Management Access, and Accessibility Service settings.
 */
public class SecuritySettingsActivity extends AppCompatActivity {

    private static final int REQ_STORAGE_SEC = 7201;

    private TextView txtBatteryStatus;
    private TextView txtStorageStatus;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_security_settings);

        TextView txtFingerprint = findViewById(R.id.txt_sec_fingerprint);
        SwitchCompat switchAutoApprove = findViewById(R.id.switch_auto_approve);
        SwitchCompat switchConsent = findViewById(R.id.switch_require_consent);
        SwitchCompat switchAutoStartBg = findViewById(R.id.switch_auto_start_bg);
        TextView txtTtl = findViewById(R.id.txt_session_ttl_label);
        SeekBar seekTtl = findViewById(R.id.seek_session_ttl);
        txtBatteryStatus = findViewById(R.id.txt_battery_opt_status);
        txtStorageStatus = findViewById(R.id.txt_storage_perm_status);

        txtFingerprint.setText(RonRemoteApplication.getInstance().getKeystoreManager().getPublicKeyFingerprint());

        boolean autoApprove = SessionManager.getInstance().isAutoApproveEnabled();
        switchAutoApprove.setChecked(autoApprove);
        switchConsent.setChecked(!autoApprove);
        switchAutoStartBg.setChecked(SessionManager.getInstance().isAutoStartBackgroundEnabled());

        switchAutoApprove.setOnCheckedChangeListener((buttonView, isChecked) -> {
            if (switchConsent.isChecked() == isChecked) {
                switchConsent.setChecked(!isChecked);
            }
        });
        switchConsent.setOnCheckedChangeListener((buttonView, isChecked) -> {
            if (switchAutoApprove.isChecked() == isChecked) {
                switchAutoApprove.setChecked(!isChecked);
            }
        });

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

        findViewById(R.id.btn_disable_battery_opt).setOnClickListener(v ->
                CompatUtils.requestIgnoreBatteryOptimizations(this));

        findViewById(R.id.btn_oem_autostart).setOnClickListener(v ->
                CompatUtils.openOemAutoStartSettings(this));

        findViewById(R.id.btn_grant_full_storage_sec).setOnClickListener(v ->
                CompatUtils.requestFullStoragePermission(this, REQ_STORAGE_SEC));

        findViewById(R.id.btn_open_accessibility_settings).setOnClickListener(v ->
                startActivity(new Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)));

        findViewById(R.id.btn_save_security).setOnClickListener(v -> {
            boolean nextAutoApprove = switchAutoApprove.isChecked();
            boolean nextAutoBg = switchAutoStartBg.isChecked();
            SessionManager.getInstance().setAutoApproveEnabled(nextAutoApprove);
            SessionManager.getInstance().setAutoStartBackgroundEnabled(nextAutoBg);
            SessionManager.getInstance().setSessionTimeoutMinutes(Math.max(5, seekTtl.getProgress()));

            if (nextAutoBg) {
                CompatUtils.startForegroundServiceCompat(this, HostKeepAliveService.createStartIntent(this));
            } else {
                startService(HostKeepAliveService.createStopIntent(this));
            }
            Toast.makeText(this, "Settings saved.", Toast.LENGTH_SHORT).show();
            finish();
        });
    }

    @Override
    protected void onResume() {
        super.onResume();
        boolean batteryOk = CompatUtils.isIgnoringBatteryOptimizations(this);
        txtBatteryStatus.setText(batteryOk
                ? "Battery Optimization: Disabled (Unrestricted)"
                : "Battery Optimization: Enabled (Tap below to exempt RonRemote)");
        txtBatteryStatus.setTextColor(getResources().getColor(
                batteryOk ? R.color.status_nominal : R.color.status_warning));

        boolean storageOk = CompatUtils.hasFullStoragePermission(this);
        txtStorageStatus.setText(storageOk
                ? "Full File Access: Granted (All Files)"
                : "Full File Access: Not Granted (Required for Remote File Manager)");
        txtStorageStatus.setTextColor(getResources().getColor(
                storageOk ? R.color.status_nominal : R.color.status_warning));
    }
}
