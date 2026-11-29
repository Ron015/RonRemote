package com.ronremote.session_management;

import android.app.Notification;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.os.Build;
import android.os.IBinder;

import androidx.annotation.Nullable;
import androidx.core.app.NotificationCompat;

import com.google.firebase.auth.FirebaseAuth;
import com.google.firebase.auth.FirebaseUser;
import com.google.firebase.database.ChildEventListener;
import com.ronremote.RonRemoteApplication;
import com.ronremote.device_management.DeviceEntity;
import com.ronremote.device_management.DeviceRepository;
import com.ronremote.firebase.FirebaseSignalingRepository;
import com.ronremote.ipv6_network.Ipv6DirectTransport;
import com.ronremote.security.CompatUtils;
import com.ronremote.user_interface.DashboardActivity;

/**
 * Persistent Background Foreground Service keeping this Android device online in Firebase
 * and listening for incoming remote connection requests even when the app is minimized or
 * after device reboot (via BootCompletedReceiver).
 */
public class HostKeepAliveService extends Service {

    public static final String ACTION_START = "com.ronremote.action.HOST_SERVICE_START";
    public static final String ACTION_STOP = "com.ronremote.action.HOST_SERVICE_STOP";
    private static final int NOTIFICATION_ID = 4105;
    private static final int ALERT_NOTIFICATION_ID = 4106;

    private static volatile boolean running = false;

    private FirebaseSignalingRepository signalingRepo;
    private ChildEventListener requestListener;

    public static boolean isRunning() {
        return running;
    }

    public static Intent createStartIntent(Context context) {
        Intent i = new Intent(context, HostKeepAliveService.class);
        i.setAction(ACTION_START);
        return i;
    }

    public static Intent createStopIntent(Context context) {
        Intent i = new Intent(context, HostKeepAliveService.class);
        i.setAction(ACTION_STOP);
        return i;
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        String action = intent != null ? intent.getAction() : ACTION_START;
        if (ACTION_STOP.equals(action)) {
            stopListening();
            running = false;
            stopForeground(true);
            stopSelf();
            return START_NOT_STICKY;
        }

        FirebaseUser user = FirebaseAuth.getInstance().getCurrentUser();
        if (user == null) {
            running = false;
            stopSelf();
            return START_NOT_STICKY;
        }

        Notification notif = buildPersistentNotification();
        CompatUtils.startForegroundWithTypesCompat(this, NOTIFICATION_ID, notif, false, false);
        running = true;

        publishPresenceAndListen(user.getUid());
        return START_STICKY;
    }

    private void publishPresenceAndListen(String uid) {
        DeviceRepository deviceRepo = new DeviceRepository();
        DeviceEntity local = deviceRepo.buildLocalDeviceRecord(
                deviceRepo.getSavedLocalDeviceName(),
                uid,
                "",
                Ipv6DirectTransport.DEFAULT_LISTEN_PORT
        );
        deviceRepo.registerLocalDevice(local, null);

        if (signalingRepo == null) {
            signalingRepo = new FirebaseSignalingRepository();
        }
        if (requestListener != null) {
            signalingRepo.removeSessionRequestsListener(requestListener);
        }
        String localDeviceId = RonRemoteApplication.getInstance().getKeystoreManager().getOrCreateLocalDeviceId();
        requestListener = signalingRepo.listenForSessionRequests(localDeviceId,
                new FirebaseSignalingRepository.SessionRequestListener() {
                    @Override
                    public void onIncomingRequest(FirebaseSignalingRepository.SessionRequest request) {
                        handleBackgroundRequest(request);
                    }

                    @Override
                    public void onRequestStatusChanged(FirebaseSignalingRepository.SessionRequest request) {}
                });
    }

    private void handleBackgroundRequest(FirebaseSignalingRepository.SessionRequest request) {
        if (SessionManager.getInstance().isAutoApproveEnabled()) {
            if (SessionManager.getInstance().markIncomingRequestHandled(request.sessionId)) {
                SessionManager.getInstance().acceptIncomingHostSession(request);
                postAlertNotification(
                        "Auto-Approved Remote Session",
                        "Connected with " + request.controllerName + " (tap to manage or start screen capture)."
                );
            }
        } else {
            // Post high-priority alert so user can open Dashboard to approve if app is backgrounded
            postAlertNotification(
                    "Incoming RonRemote Request",
                    request.controllerName + " wants to connect. Tap to open and Approve."
            );
        }
    }

    private Notification buildPersistentNotification() {
        int piFlags = PendingIntent.FLAG_UPDATE_CURRENT;
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            piFlags |= PendingIntent.FLAG_IMMUTABLE;
        }

        Intent openIntent = new Intent(this, DashboardActivity.class);
        openIntent.setFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_SINGLE_TOP);
        PendingIntent openPi = PendingIntent.getActivity(this, 201, openIntent, piFlags);

        PendingIntent stopPi = PendingIntent.getService(this, 202, createStopIntent(this), piFlags);

        String modeText = SessionManager.getInstance().isAutoApproveEnabled()
                ? "Auto-Approve ON · Listening via Firebase"
                : "Manual Approval · Listening via Firebase";

        return new NotificationCompat.Builder(this, RonRemoteApplication.CHANNEL_HOST_BACKGROUND)
                .setContentTitle("RonRemote Host Active")
                .setContentText(modeText)
                .setSmallIcon(android.R.drawable.stat_sys_data_bluetooth)
                .setOngoing(true)
                .setContentIntent(openPi)
                .addAction(android.R.drawable.ic_menu_close_clear_cancel, "Stop", stopPi)
                .build();
    }

    private void postAlertNotification(String title, String body) {
        int piFlags = PendingIntent.FLAG_UPDATE_CURRENT;
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            piFlags |= PendingIntent.FLAG_IMMUTABLE;
        }
        Intent openIntent = new Intent(this, DashboardActivity.class);
        openIntent.setFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_SINGLE_TOP);
        PendingIntent openPi = PendingIntent.getActivity(this, 203, openIntent, piFlags);

        Notification alert = new NotificationCompat.Builder(this, RonRemoteApplication.CHANNEL_CONNECTION_ALERTS)
                .setContentTitle(title)
                .setContentText(body)
                .setSmallIcon(android.R.drawable.presence_online)
                .setAutoCancel(true)
                .setPriority(NotificationCompat.PRIORITY_HIGH)
                .setContentIntent(openPi)
                .build();

        NotificationManager nm = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
        if (nm != null) {
            nm.notify(ALERT_NOTIFICATION_ID, alert);
        }
    }

    private void stopListening() {
        if (signalingRepo != null && requestListener != null) {
            signalingRepo.removeSessionRequestsListener(requestListener);
            requestListener = null;
        }
    }

    @Override
    public void onDestroy() {
        stopListening();
        running = false;
        super.onDestroy();
    }

    @Nullable
    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }
}
