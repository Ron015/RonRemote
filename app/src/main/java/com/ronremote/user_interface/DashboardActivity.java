package com.ronremote.user_interface;

import android.Manifest;
import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.media.projection.MediaProjectionManager;
import android.os.Build;
import android.os.Bundle;
import android.widget.Button;
import android.widget.TextView;
import android.widget.Toast;

import androidx.appcompat.app.AlertDialog;
import androidx.appcompat.app.AppCompatActivity;
import androidx.core.app.ActivityCompat;

import com.google.firebase.auth.FirebaseUser;
import com.google.firebase.database.ChildEventListener;
import com.ronremote.R;
import com.ronremote.RonRemoteApplication;
import com.ronremote.authentication.AuthRepository;
import com.ronremote.device_management.DeviceEntity;
import com.ronremote.device_management.DeviceRepository;
import com.ronremote.firebase.FirebaseSignalingRepository;
import com.ronremote.ipv6_network.Ipv6AddressDetector;
import com.ronremote.ipv6_network.Ipv6DirectTransport;
import com.ronremote.screen_capture.ScreenCaptureService;
import com.ronremote.security.CompatUtils;
import com.ronremote.session_management.SessionManager;

/**
 * Screen 3: Central RonRemote Dashboard displaying local IPv6 status, Keystore device registration,
 * incoming session approval dialogs, MediaProjection host consent, and navigation to all screens.
 */
public class DashboardActivity extends AppCompatActivity {

    private static final int REQ_MEDIA_PROJECTION = 5001;
    private static final int REQ_NOTIFICATIONS = 5002;

    private AuthRepository authRepository;
    private DeviceRepository deviceRepository;
    private FirebaseSignalingRepository signalingRepo;
    private Ipv6AddressDetector ipv6Detector;
    private ChildEventListener incomingRequestListener;

    private TextView txtLocalDevice;
    private TextView txtLocalIpv6;
    private TextView txtAccessibility;
    private FirebaseSignalingRepository.SessionRequest pendingHostRequest;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_dashboard);

        authRepository = new AuthRepository();
        deviceRepository = new DeviceRepository();
        signalingRepo = new FirebaseSignalingRepository();
        ipv6Detector = SessionManager.getInstance().getIpv6Detector();

        txtLocalDevice = findViewById(R.id.txt_local_device_name);
        txtLocalIpv6 = findViewById(R.id.txt_local_ipv6);
        txtAccessibility = findViewById(R.id.txt_accessibility_status);

        txtLocalDevice.setText(Build.MANUFACTURER + " " + Build.MODEL + " (API " + Build.VERSION.SDK_INT + ")");

        findViewById(R.id.btn_sign_out).setOnClickListener(v -> {
            SessionManager.getInstance().disconnectActiveSession("User signed out");
            authRepository.signOut();
            Intent intent = new Intent(this, LoginActivity.class);
            intent.setFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TASK);
            startActivity(intent);
            finish();
        });

        findViewById(R.id.btn_start_host_mode).setOnClickListener(v -> requestMediaProjectionConsent());
        findViewById(R.id.btn_nav_devices).setOnClickListener(v -> startActivity(new Intent(this, DeviceListActivity.class)));
        findViewById(R.id.btn_nav_add_device).setOnClickListener(v -> startActivity(new Intent(this, AddDeviceActivity.class)));
        findViewById(R.id.btn_nav_files).setOnClickListener(v -> startActivity(new Intent(this, FileManagerActivity.class)));
        findViewById(R.id.btn_nav_audio).setOnClickListener(v -> startActivity(new Intent(this, AudioControlsActivity.class)));
        findViewById(R.id.btn_nav_quality).setOnClickListener(v -> startActivity(new Intent(this, QualitySettingsActivity.class)));
        findViewById(R.id.btn_nav_security).setOnClickListener(v -> startActivity(new Intent(this, SecuritySettingsActivity.class)));
        findViewById(R.id.btn_nav_history).setOnClickListener(v -> startActivity(new Intent(this, SessionHistoryActivity.class)));

        if (!CompatUtils.hasNotificationPermission(this) && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            ActivityCompat.requestPermissions(this, new String[]{Manifest.permission.POST_NOTIFICATIONS}, REQ_NOTIFICATIONS);
        }

        startIpv6MonitoringAndPublish();
        listenForIncomingConnections();
    }

    @Override
    protected void onResume() {
        super.onResume();
        boolean accEnabled = CompatUtils.isAccessibilityServiceEnabled(this);
        txtAccessibility.setText(accEnabled
                ? "Accessibility Control: Enabled (active only during approved sessions)"
                : "Accessibility Control: Disabled (view-only until enabled in Security Settings)");
        txtAccessibility.setTextColor(getResources().getColor(
                accEnabled ? R.color.status_nominal : R.color.status_warning));
    }

    private void startIpv6MonitoringAndPublish() {
        Ipv6AddressDetector.Ipv6Snapshot initial = ipv6Detector.detectCurrentSnapshot();
        renderIpv6Snapshot(initial);
        publishDeviceRecord(initial);

        ipv6Detector.startMonitoring(new Ipv6AddressDetector.NetworkChangeListener() {
            @Override
            public void onIpv6Changed(Ipv6AddressDetector.Ipv6Snapshot snapshot) {
                runOnUiThread(() -> renderIpv6Snapshot(snapshot));
                String localId = RonRemoteApplication.getInstance().getKeystoreManager().getOrCreateLocalDeviceId();
                signalingRepo.updateDeviceIpv6(localId, snapshot.preferredGlobalIpv6, Ipv6DirectTransport.DEFAULT_LISTEN_PORT);
            }

            @Override
            public void onNetworkLost() {
                runOnUiThread(() -> txtLocalIpv6.setText("IPv6 Offline — awaiting network recovery"));
            }
        });
    }

    private void renderIpv6Snapshot(Ipv6AddressDetector.Ipv6Snapshot snap) {
        if (snap.hasGlobalIpv6()) {
            txtLocalIpv6.setText("Global IPv6 (" + snap.transportName + "): " + snap.preferredGlobalIpv6);
        } else if (!snap.linkLocalIpv6.isEmpty()) {
            txtLocalIpv6.setText("Link-Local IPv6 only (" + snap.linkLocalIpv6.get(0) + ") — direct WAN unavailable");
        } else {
            txtLocalIpv6.setText("No IPv6 interface detected on active network");
        }
    }

    private void publishDeviceRecord(Ipv6AddressDetector.Ipv6Snapshot snap) {
        FirebaseUser user = authRepository.getCurrentUser();
        if (user == null) return;
        DeviceEntity local = deviceRepository.buildLocalDeviceRecord(
                Build.MANUFACTURER + " " + Build.MODEL,
                user.getUid(),
                snap.preferredGlobalIpv6,
                Ipv6DirectTransport.DEFAULT_LISTEN_PORT
        );
        deviceRepository.registerLocalDevice(local, null);
    }

    private void listenForIncomingConnections() {
        String localId = RonRemoteApplication.getInstance().getKeystoreManager().getOrCreateLocalDeviceId();
        incomingRequestListener = signalingRepo.listenForSessionRequests(localId,
                new FirebaseSignalingRepository.SessionRequestListener() {
                    @Override
                    public void onIncomingRequest(FirebaseSignalingRepository.SessionRequest request) {
                        runOnUiThread(() -> showConsentDialog(request));
                    }

                    @Override
                    public void onRequestStatusChanged(FirebaseSignalingRepository.SessionRequest request) {}
                });
    }

    private void showConsentDialog(FirebaseSignalingRepository.SessionRequest request) {
        if (isFinishing() || isDestroyed()) {
            return;
        }
        new AlertDialog.Builder(this)
                .setTitle("Incoming Remote Access Request")
                .setMessage("Authorized device '" + request.controllerName
                        + "' (" + request.controllerIpv6 + ") requests direct IPv6 remote control.\n\n"
                        + "An active persistent notification with a Disconnect button will remain visible.")
                .setCancelable(false)
                .setPositiveButton("Approve & Share Screen", (dialog, which) -> {
                    pendingHostRequest = request;
                    SessionManager.getInstance().acceptIncomingHostSession(request);
                    if (!ScreenCaptureService.isCapturing()) {
                        requestMediaProjectionConsent();
                    } else {
                        Toast.makeText(this, "Approved. Streaming active screen over IPv6.", Toast.LENGTH_SHORT).show();
                    }
                })
                .setNegativeButton("Reject", (dialog, which) ->
                        signalingRepo.updateSessionStatus(request.sessionId, "REJECTED"))
                .show();
    }

    private void requestMediaProjectionConsent() {
        MediaProjectionManager mpm = (MediaProjectionManager) getSystemService(Context.MEDIA_PROJECTION_SERVICE);
        if (mpm != null) {
            startActivityForResult(mpm.createScreenCaptureIntent(), REQ_MEDIA_PROJECTION);
        }
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode == REQ_MEDIA_PROJECTION && resultCode == Activity.RESULT_OK && data != null) {
            Intent svc = new Intent(this, ScreenCaptureService.class);
            svc.setAction(ScreenCaptureService.ACTION_START_CAPTURE);
            svc.putExtra(ScreenCaptureService.EXTRA_RESULT_CODE, resultCode);
            svc.putExtra(ScreenCaptureService.EXTRA_RESULT_DATA, data);
            svc.putExtra(ScreenCaptureService.EXTRA_PRESET_NAME,
                    SessionManager.getInstance().getPreferredQualityPreset().name());
            svc.putExtra(ScreenCaptureService.EXTRA_PEER_NAME,
                    pendingHostRequest != null ? pendingHostRequest.controllerName : "Authorized Peer");
            CompatUtils.startForegroundServiceCompat(this, svc);
            Toast.makeText(this, "Encrypted screen sharing started", Toast.LENGTH_SHORT).show();
        }
    }

    @Override
    protected void onDestroy() {
        ipv6Detector.stopMonitoring();
        signalingRepo.removeSessionRequestsListener(incomingRequestListener);
        super.onDestroy();
    }
}
