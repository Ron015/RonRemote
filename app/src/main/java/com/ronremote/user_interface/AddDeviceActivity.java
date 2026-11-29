package com.ronremote.user_interface;

import android.os.Build;
import android.os.Bundle;
import android.widget.EditText;
import android.widget.TextView;
import android.widget.Toast;

import androidx.appcompat.app.AppCompatActivity;

import com.google.firebase.auth.FirebaseAuth;
import com.google.firebase.auth.FirebaseUser;
import com.ronremote.R;
import com.ronremote.RonRemoteApplication;
import com.ronremote.device_management.DeviceEntity;
import com.ronremote.device_management.DeviceRepository;
import com.ronremote.ipv6_network.Ipv6AddressDetector;
import com.ronremote.ipv6_network.Ipv6DirectTransport;
import com.ronremote.session_management.SessionManager;

/**
 * Screen 5: Authenticated Device Registration & Hardware Keystore Fingerprint Binding.
 */
public class AddDeviceActivity extends AppCompatActivity {

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_add_device);

        EditText inputAlias = findViewById(R.id.input_device_alias);
        TextView txtFingerprint = findViewById(R.id.txt_device_fingerprint);
        TextView txtIpv6 = findViewById(R.id.txt_detected_ipv6_add);

        inputAlias.setText(Build.MANUFACTURER + " " + Build.MODEL);
        String fingerprint = RonRemoteApplication.getInstance().getKeystoreManager().getPublicKeyFingerprint();
        txtFingerprint.setText(fingerprint);

        Ipv6AddressDetector.Ipv6Snapshot snap = SessionManager.getInstance().getIpv6Detector().detectCurrentSnapshot();
        txtIpv6.setText(snap.hasGlobalIpv6()
                ? "Detected Global IPv6: " + snap.preferredGlobalIpv6
                : "No Global Unicast IPv6 detected yet (will auto-publish when available).");

        DeviceRepository repo = new DeviceRepository();
        findViewById(R.id.btn_register_device_confirm).setOnClickListener(v -> {
            FirebaseUser user = FirebaseAuth.getInstance().getCurrentUser();
            if (user == null) {
                Toast.makeText(this, "Sign in required.", Toast.LENGTH_SHORT).show();
                return;
            }
            DeviceEntity entity = repo.buildLocalDeviceRecord(
                    inputAlias.getText().toString(),
                    user.getUid(),
                    snap.preferredGlobalIpv6,
                    Ipv6DirectTransport.DEFAULT_LISTEN_PORT
            );
            repo.registerLocalDevice(entity, () -> runOnUiThread(() -> {
                Toast.makeText(this, "Device verified and published to Firebase.", Toast.LENGTH_SHORT).show();
                finish();
            }));
        });
    }
}
