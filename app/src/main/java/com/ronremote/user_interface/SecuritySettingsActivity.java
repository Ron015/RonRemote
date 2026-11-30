package com.ronremote.user_interface;

import android.content.Intent;
import android.os.Bundle;
import android.provider.Settings;
import android.widget.EditText;
import android.widget.SeekBar;
import android.widget.TextView;
import android.widget.Toast;

import androidx.appcompat.app.AppCompatActivity;
import androidx.appcompat.widget.SwitchCompat;

import com.ronremote.R;
import com.ronremote.RonRemoteApplication;
import com.ronremote.firebase.FirebaseSignalingRepository;
import com.ronremote.security.CompatUtils;
import com.ronremote.session_management.HostKeepAliveService;
import com.ronremote.session_management.SessionManager;
import com.ronremote.webrtc_signaling.IceServerConfigManager;

import java.util.Collections;
import java.util.List;

/**
 * Screen 12: Security Policy, Auto-Approve Requests, Auto-Start Background Foreground Service,
 * Battery Optimization Exemption, Full File Management Access, Accessibility Service,
 * and WebRTC ICE (STUN/TURN) Server Configuration with Firebase sync.
 */
public class SecuritySettingsActivity extends AppCompatActivity {

    private static final int REQ_STORAGE_SEC = 7201;

    private TextView txtBatteryStatus;
    private TextView txtStorageStatus;
    private TextView txtIceSummary;
    private EditText inputIceUrl;
    private EditText inputIceUsername;
    private EditText inputIceCredential;
    private SwitchCompat switchForceRelay;

    private IceServerConfigManager iceConfigManager;
    private FirebaseSignalingRepository signalingRepo;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_security_settings);

        iceConfigManager = new IceServerConfigManager(this);
        signalingRepo = new FirebaseSignalingRepository();

        TextView txtFingerprint = findViewById(R.id.txt_sec_fingerprint);
        SwitchCompat switchAutoApprove = findViewById(R.id.switch_auto_approve);
        SwitchCompat switchConsent = findViewById(R.id.switch_require_consent);
        SwitchCompat switchAutoStartBg = findViewById(R.id.switch_auto_start_bg);
        TextView txtTtl = findViewById(R.id.txt_session_ttl_label);
        SeekBar seekTtl = findViewById(R.id.seek_session_ttl);
        txtBatteryStatus = findViewById(R.id.txt_battery_opt_status);
        txtStorageStatus = findViewById(R.id.txt_storage_perm_status);

        txtIceSummary = findViewById(R.id.txt_ice_server_summary);
        inputIceUrl = findViewById(R.id.input_ice_server_url);
        inputIceUsername = findViewById(R.id.input_ice_username);
        inputIceCredential = findViewById(R.id.input_ice_credential);
        switchForceRelay = findViewById(R.id.switch_force_turn_relay);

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

        loadIceServerFields();

        findViewById(R.id.btn_disable_battery_opt).setOnClickListener(v ->
                CompatUtils.requestIgnoreBatteryOptimizations(this));

        findViewById(R.id.btn_oem_autostart).setOnClickListener(v ->
                CompatUtils.openOemAutoStartSettings(this));

        findViewById(R.id.btn_grant_full_storage_sec).setOnClickListener(v ->
                CompatUtils.requestFullStoragePermission(this, REQ_STORAGE_SEC));

        findViewById(R.id.btn_open_accessibility_settings).setOnClickListener(v ->
                startActivity(new Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)));

        findViewById(R.id.btn_sync_ice_servers).setOnClickListener(v -> saveAndSyncIceServer());

        findViewById(R.id.btn_reset_ice_servers).setOnClickListener(v -> {
            iceConfigManager.clearLocalCustomServers();
            inputIceUrl.setText("");
            inputIceUsername.setText("");
            inputIceCredential.setText("");
            switchForceRelay.setChecked(false);
            txtIceSummary.setText(iceConfigManager.getSummaryLabel());
            signalingRepo.saveIceServerCredentials(
                    Collections.emptyList(),
                    () -> runOnUiThread(() ->
                            Toast.makeText(this, "Reset to default STUN servers (synced).", Toast.LENGTH_SHORT).show()),
                    () -> runOnUiThread(() ->
                            Toast.makeText(this, "Reset locally (Firebase sync skipped).", Toast.LENGTH_SHORT).show())
            );
        });

        findViewById(R.id.btn_save_security).setOnClickListener(v -> {
            boolean nextAutoApprove = switchAutoApprove.isChecked();
            boolean nextAutoBg = switchAutoStartBg.isChecked();
            SessionManager.getInstance().setAutoApproveEnabled(nextAutoApprove);
            SessionManager.getInstance().setAutoStartBackgroundEnabled(nextAutoBg);
            SessionManager.getInstance().setSessionTimeoutMinutes(Math.max(5, seekTtl.getProgress()));
            iceConfigManager.setForceRelayOnly(switchForceRelay.isChecked());

            String iceUrl = inputIceUrl.getText().toString().trim();
            if (!iceUrl.isEmpty()) {
                if (!IceServerConfigManager.isValidIceUrl(iceUrl)) {
                    Toast.makeText(this, "Invalid ICE URL. Use stun:, stuns:, turn:, or turns:.", Toast.LENGTH_LONG).show();
                    return;
                }
                FirebaseSignalingRepository.IceServerCredential cred =
                        new FirebaseSignalingRepository.IceServerCredential(
                                iceUrl,
                                inputIceUsername.getText().toString().trim(),
                                inputIceCredential.getText().toString()
                        );
                List<FirebaseSignalingRepository.IceServerCredential> list = Collections.singletonList(cred);
                iceConfigManager.saveLocalCustomServers(list);
                signalingRepo.saveIceServerCredentials(list, null, null);
            }

            if (nextAutoBg) {
                CompatUtils.startForegroundServiceCompat(this, HostKeepAliveService.createStartIntent(this));
            } else {
                startService(HostKeepAliveService.createStopIntent(this));
            }
            Toast.makeText(this, "Settings saved.", Toast.LENGTH_SHORT).show();
            finish();
        });
    }

    private void loadIceServerFields() {
        switchForceRelay.setChecked(iceConfigManager.isForceRelayOnly());
        List<FirebaseSignalingRepository.IceServerCredential> local = iceConfigManager.getLocalCustomServers();
        if (!local.isEmpty()) {
            populateIceInputs(local.get(0));
        }
        txtIceSummary.setText(iceConfigManager.getSummaryLabel());

        // Also pull latest ICE server config from Firebase so devices stay in sync
        signalingRepo.fetchIceServerCredentials(creds -> runOnUiThread(() -> {
            if (creds != null && !creds.isEmpty()) {
                iceConfigManager.saveLocalCustomServers(creds);
                populateIceInputs(creds.get(0));
                txtIceSummary.setText(iceConfigManager.getSummaryLabel());
            }
        }));
    }

    private void populateIceInputs(FirebaseSignalingRepository.IceServerCredential cred) {
        if (cred == null) return;
        inputIceUrl.setText(cred.url != null ? cred.url : "");
        inputIceUsername.setText(cred.username != null ? cred.username : "");
        inputIceCredential.setText(cred.credential != null ? cred.credential : "");
    }

    private void saveAndSyncIceServer() {
        String url = inputIceUrl.getText().toString().trim();
        if (!IceServerConfigManager.isValidIceUrl(url)) {
            Toast.makeText(this, "Enter a valid STUN/TURN URL (e.g. turn:host:3478).", Toast.LENGTH_LONG).show();
            return;
        }
        String username = inputIceUsername.getText().toString().trim();
        String credential = inputIceCredential.getText().toString();
        iceConfigManager.setForceRelayOnly(switchForceRelay.isChecked());

        FirebaseSignalingRepository.IceServerCredential item =
                new FirebaseSignalingRepository.IceServerCredential(url, username, credential);
        List<FirebaseSignalingRepository.IceServerCredential> list = Collections.singletonList(item);
        iceConfigManager.saveLocalCustomServers(list);
        txtIceSummary.setText(iceConfigManager.getSummaryLabel());

        signalingRepo.saveIceServerCredentials(
                list,
                () -> runOnUiThread(() ->
                        Toast.makeText(this, "ICE server saved & synced to Firebase.", Toast.LENGTH_SHORT).show()),
                () -> runOnUiThread(() ->
                        Toast.makeText(this, "ICE server saved locally (check Firebase rules/network).", Toast.LENGTH_LONG).show())
        );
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

        if (txtIceSummary != null && iceConfigManager != null) {
            txtIceSummary.setText(iceConfigManager.getSummaryLabel());
        }
    }
}
