package com.ronremote.user_interface;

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

/**
 * Screen 5: Authenticated Device Registration, Persistent Custom Device Alias, & Keystore Fingerprint Binding.
 */
public class AddDeviceActivity extends AppCompatActivity {

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_add_device);

        EditText inputAlias = findViewById(R.id.input_device_alias);
        TextView txtFingerprint = findViewById(R.id.txt_device_fingerprint);
        TextView txtSignalingInfo = findViewById(R.id.txt_signaling_status_add);

        DeviceRepository repo = new DeviceRepository();
        inputAlias.setText(repo.getSavedLocalDeviceName());

        String fingerprint = RonRemoteApplication.getInstance().getKeystoreManager().getPublicKeyFingerprint();
        txtFingerprint.setText(fingerprint);
        txtSignalingInfo.setText("Signaling & Credentials: Firebase Realtime Database + WebRTC");

        findViewById(R.id.btn_register_device_confirm).setOnClickListener(v -> {
            FirebaseUser user = FirebaseAuth.getInstance().getCurrentUser();
            if (user == null) {
                Toast.makeText(this, "Sign in required.", Toast.LENGTH_SHORT).show();
                return;
            }
            String alias = inputAlias.getText().toString().trim();
            if (alias.isEmpty()) {
                Toast.makeText(this, "Please enter a device name.", Toast.LENGTH_SHORT).show();
                return;
            }
            repo.saveLocalDeviceName(alias);
            DeviceEntity entity = repo.buildLocalDeviceRecord(alias, user.getUid());
            repo.registerLocalDevice(entity, () -> runOnUiThread(() -> {
                Toast.makeText(this, "Saved device name '" + alias + "' to Firebase.", Toast.LENGTH_SHORT).show();
                finish();
            }));
        });
    }
}
