package com.ronremote.user_interface;

import android.Manifest;
import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.media.projection.MediaProjectionManager;
import android.os.Build;
import android.os.Bundle;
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
import com.ronremote.ipv6_network.Ipv6DirectTransport;
import com.ronremote.screen_capture.ScreenCaptureService;
import com.ronremote.security.CompatUtils;
import com.ronremote.session_management.HostKeepAliveService;
import com.ronremote.session_management.SessionManager;

/**
 * Screen 3: Central RonRemote Dashboard displaying saved custom device identity, Firebase signaling
 * readiness, background service & auto-approve status, QR quick connect, and incoming consent flow.
 */
public class DashboardActivity extends AppCompatActivity {

    private static final int REQ_MEDIA_PROJECTION = 5001;
    private static final int REQ_NOTIFICATIONS = 5002;

    private AuthRepository authRepository;
    private DeviceRepository deviceRepository;
    private FirebaseSignalingRepository signalingRepo;
    private ChildEventListener incomingRequestListener;

    private TextView txtLocalDevice;
    private TextView txtLocalSignaling;
    private TextView txtBackgroundStatus;
    private TextView txtAccessibility;
    private FirebaseSignalingRepository.SessionRequest pendingHostRequest;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_dashboard);

        authRepository = new AuthRepository();
        deviceRepository = new DeviceRepository();
        signalingRepo = new FirebaseSignalingRepository();

        txtLocalDevice = findViewById(R.id.txt_local_device_name);
        txtLocalSignaling = findViewById(R.id.txt_local_ipv6);
        txtBackgroundStatus = findViewById(R.id.txt_background_status);
        txtAccessibility = findViewById(R.id.txt_accessibility_status);

        findViewById(R.id.btn_sign_out).setOnClickListener(v -> {
            SessionManager.getInstance().disconnectActiveSession("User signed out");
            startService(HostKeepAliveService.createStopIntent(this));
            authRepository.signOut();
            Intent intent = new Intent(this, LoginActivity.class);
            intent.setFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TASK);
            startActivity(intent);
            finish();
        });

        findViewById(R.id.btn_start_host_mode).setOnClickListener(v -> requestMediaProjectionConsent());
        findViewById(R.id.btn_nav_qr_pairing).setOnClickListener(v -> startActivity(new Intent(this, QrPairingActivity.class)));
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

        publishDeviceRecordWithSavedName();
        ensureBackgroundServiceState();
        listenForIncomingConnections();
    }

    @Override
    protected void onResume() {
        super.onResume();
        refreshStatusCard();
    }

    private void refreshStatusCard() {
        String savedName = deviceRepository.getSavedLocalDeviceName();
        txtLocalDevice.setText(savedName + " (API " + Build.VERSION.SDK_INT + ")");

        boolean autoApprove = SessionManager.getInstance().isAutoApproveEnabled();
        txtLocalSignaling.setText("Firebase Signaling: Online · Auto-Approve: " + (autoApprove ? "ON" : "OFF"));

        boolean bgActive = HostKeepAliveService.isRunning();
        boolean batteryExempt = CompatUtils.isIgnoringBatteryOptimizations(this);
        boolean fullFiles = CompatUtils.hasFullStoragePermission(this);
        txtBackgroundStatus.setText(
                "Background Service: " + (bgActive ? "Running" : "Stopped")
                        + " · Battery: " + (batteryExempt ? "Unrestricted" : "Optimized")
                        + " · Files: " + (fullFiles ? "Full Access" : "Limited")
        );

        boolean accEnabled = CompatUtils.isAccessibilityServiceEnabled(this);
        txtAccessibility.setText(accEnabled
                ? "Accessibility Control: Enabled (active during sessions)"
                : "Accessibility Control: Disabled (view-only until enabled in Security Settings)");
        txtAccessibility.setTextColor(getResources().getColor(
                accEnabled ? R.color.status_nominal : R.color.status_warning));
    }

    private void ensureBackgroundServiceState() {
        if (SessionManager.getInstance().isAutoStartBackgroundEnabled()
                && authRepository.getCurrentUser() != null) {
            CompatUtils.startForegroundServiceCompat(this, HostKeepAliveService.createStartIntent(this));
        }
    }

    private void publishDeviceRecordWithSavedName() {
        FirebaseUser user = authRepository.getCurrentUser();
        if (user == null) return;
        String savedName = deviceRepository.getSavedLocalDeviceName();
        DeviceEntity local = deviceRepository.buildLocalDeviceRecord(
                savedName,
                user.getUid(),
                "",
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
                        runOnUiThread(() -> handleIncomingRequest(request));
                    }

                    @Override
                    public void onRequestStatusChanged(FirebaseSignalingRepository.SessionRequest request) {}
                });
    }

    private void handleIncomingRequest(FirebaseSignalingRepository.SessionRequest request) {
        if (isFinishing() || isDestroyed()) {
            return;
        }
        if (SessionManager.getInstance().isAutoApproveEnabled()) {
            if (SessionManager.getInstance().markIncomingRequestHandled(request.sessionId)) {
                pendingHostRequest = request;
                SessionManager.getInstance().acceptIncomingHostSession(request);
                Toast.makeText(this, "Auto-approved connection from " + request.controllerName, Toast.LENGTH_SHORT).show();
                if (!ScreenCaptureService.isCapturing()) {
                    requestMediaProjectionConsent();
                }
            }
            return;
        }

        if (!SessionManager.getInstance().markIncomingRequestHandled(request.sessionId)) {
            return;
        }
        new AlertDialog.Builder(this)
                .setTitle("Incoming Remote Access Request")
                .setMessage("Authorized device '" + request.controllerName
                        + "' requests remote control & file access via Firebase Signaling.\n\n"
                        + "An active notification with a Disconnect button will remain visible.")
                .setCancelable(false)
                .setPositiveButton("Approve & Share Screen", (dialog, which) -> {
                    pendingHostRequest = request;
                    SessionManager.getInstance().acceptIncomingHostSession(request);
                    if (!ScreenCaptureService.isCapturing()) {
                        requestMediaProjectionConsent();
                    } else {
                        Toast.makeText(this, "Approved. Streaming active screen.", Toast.LENGTH_SHORT).show();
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
        signalingRepo.removeSessionRequestsListener(incomingRequestListener);
        super.onDestroy();
    }
}
