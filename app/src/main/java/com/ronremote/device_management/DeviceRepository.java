package com.ronremote.device_management;

import android.content.Context;
import android.content.SharedPreferences;
import android.os.Build;

import com.ronremote.RonRemoteApplication;
import com.ronremote.firebase.FirebaseSignalingRepository;
import com.ronremote.security.KeystoreManager;

import java.util.List;
import java.util.concurrent.ExecutorService;

/**
 * Coordinates local Room persistence with Firebase device ownership and authorization,
 * preserving the user's custom registered device alias across restarts and Dashboard refreshes.
 */
public class DeviceRepository {

    private static final String PREFS_DEVICE = "ronremote_device_prefs";
    private static final String KEY_LOCAL_DEVICE_NAME = "local_device_name";

    private final Context appContext;
    private final DeviceDao deviceDao;
    private final FirebaseSignalingRepository firebaseRepo;
    private final KeystoreManager keystoreManager;
    private final ExecutorService ioExecutor;

    public interface DeviceListCallback {
        void onLoaded(List<DeviceEntity> devices);
    }

    public DeviceRepository() {
        RonRemoteApplication app = RonRemoteApplication.getInstance();
        this.appContext = app.getApplicationContext();
        this.deviceDao = app.getDatabase().deviceDao();
        this.firebaseRepo = new FirebaseSignalingRepository();
        this.keystoreManager = app.getKeystoreManager();
        this.ioExecutor = app.getIoExecutor();
    }

    public String getSavedLocalDeviceName() {
        SharedPreferences prefs = appContext.getSharedPreferences(PREFS_DEVICE, Context.MODE_PRIVATE);
        String saved = prefs.getString(KEY_LOCAL_DEVICE_NAME, null);
        if (saved != null && !saved.trim().isEmpty()) {
            return saved.trim();
        }
        return Build.MANUFACTURER + " " + Build.MODEL;
    }

    public void saveLocalDeviceName(String customName) {
        if (customName == null || customName.trim().isEmpty()) {
            return;
        }
        appContext.getSharedPreferences(PREFS_DEVICE, Context.MODE_PRIVATE)
                .edit()
                .putString(KEY_LOCAL_DEVICE_NAME, customName.trim())
                .apply();
    }

    public DeviceEntity buildLocalDeviceRecord(String customName, String uid, String ipv6Address, int port) {
        String deviceId = keystoreManager.getOrCreateLocalDeviceId();
        String name;
        if (customName != null && !customName.trim().isEmpty()) {
            name = customName.trim();
            saveLocalDeviceName(name);
        } else {
            name = getSavedLocalDeviceName();
        }
        return new DeviceEntity(
                deviceId,
                uid,
                name,
                Build.MODEL,
                Build.VERSION.SDK_INT,
                keystoreManager.getPublicKeyFingerprint(),
                ipv6Address == null ? "" : ipv6Address,
                port,
                true,
                true,
                System.currentTimeMillis()
        );
    }

    public void registerLocalDevice(DeviceEntity localDevice, Runnable onDone) {
        if (localDevice != null && localDevice.deviceName != null && !localDevice.deviceName.trim().isEmpty()) {
            saveLocalDeviceName(localDevice.deviceName);
        }
        ioExecutor.execute(() -> deviceDao.upsert(localDevice));
        firebaseRepo.publishLocalDevice(localDevice, onDone);
    }

    public void cacheRemoteDevices(List<DeviceEntity> devices) {
        ioExecutor.execute(() -> {
            for (DeviceEntity d : devices) {
                deviceDao.upsert(d);
            }
        });
    }

    public void loadCachedDevices(DeviceListCallback callback) {
        ioExecutor.execute(() -> {
            List<DeviceEntity> cached = deviceDao.getAllDevices();
            callback.onLoaded(cached);
        });
    }

    public void setDeviceAuthorization(String deviceId, boolean authorized) {
        ioExecutor.execute(() -> deviceDao.setAuthorized(deviceId, authorized));
    }

    public void removeDevice(String deviceId) {
        ioExecutor.execute(() -> deviceDao.deleteById(deviceId));
    }
}
