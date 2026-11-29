package com.ronremote;

import android.app.Application;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.os.Build;

import com.ronremote.device_management.RonRemoteDatabase;
import com.ronremote.security.KeystoreManager;

import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Application entry point managing shared ExecutorService pools,
 * Room SQLite database singleton, Keystore initialization, and API 26+ NotificationChannels.
 */
public class RonRemoteApplication extends Application {

    public static final String CHANNEL_ACTIVE_SESSION = "ronremote_active_session";
    public static final String CHANNEL_CONNECTION_ALERTS = "ronremote_connection_alerts";
    public static final String CHANNEL_HOST_BACKGROUND = "ronremote_host_background";

    private static RonRemoteApplication instance;
    private ExecutorService ioExecutor;
    private ExecutorService networkExecutor;
    private RonRemoteDatabase database;
    private KeystoreManager keystoreManager;

    @Override
    public void onCreate() {
        super.onCreate();
        instance = this;
        ioExecutor = Executors.newFixedThreadPool(4);
        networkExecutor = Executors.newCachedThreadPool();
        database = RonRemoteDatabase.getInstance(this);
        keystoreManager = new KeystoreManager(this);
        keystoreManager.ensureDeviceIdentityKey();
        createNotificationChannels();
    }

    public static RonRemoteApplication getInstance() {
        return instance;
    }

    public ExecutorService getIoExecutor() {
        return ioExecutor;
    }

    public ExecutorService getNetworkExecutor() {
        return networkExecutor;
    }

    public RonRemoteDatabase getDatabase() {
        return database;
    }

    public KeystoreManager getKeystoreManager() {
        return keystoreManager;
    }

    private void createNotificationChannels() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            NotificationManager manager = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
            if (manager == null) {
                return;
            }
            NotificationChannel sessionChannel = new NotificationChannel(
                    CHANNEL_ACTIVE_SESSION,
                    getString(R.string.channel_session_name),
                    NotificationManager.IMPORTANCE_HIGH
            );
            sessionChannel.setDescription(getString(R.string.channel_session_desc));
            sessionChannel.setLockscreenVisibility(android.app.Notification.VISIBILITY_PUBLIC);
            manager.createNotificationChannel(sessionChannel);

            NotificationChannel alertChannel = new NotificationChannel(
                    CHANNEL_CONNECTION_ALERTS,
                    "Connection Requests",
                    NotificationManager.IMPORTANCE_HIGH
            );
            alertChannel.setDescription("Alerts when an authorized peer requests remote access.");
            manager.createNotificationChannel(alertChannel);

            NotificationChannel bgChannel = new NotificationChannel(
                    CHANNEL_HOST_BACKGROUND,
                    "Host Background Service",
                    NotificationManager.IMPORTANCE_LOW
            );
            bgChannel.setDescription("Keeps RonRemote listening for Firebase connection requests in the background.");
            manager.createNotificationChannel(bgChannel);
        }
    }
}
