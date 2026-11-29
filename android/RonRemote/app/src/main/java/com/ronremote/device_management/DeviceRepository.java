package com.ronremote.device_management;

import android.os.Build;

import com.ronremote.RonRemoteApplication;
import com.ronremote.firebase.FirebaseSignalingRepository;
import com.ronremote.security.KeystoreManager;

import java.util.List;
import java.util.concurrent.ExecutorService;

/**
 * Coordinates local Room persistence with Firebase device ownership and authorization.
 */
public class DeviceRepository {

    private final DeviceDao deviceDao;
    private final FirebaseSignalingRepository firebaseRepo;
    private final KeystoreManager keystoreManager;
    private final ExecutorService ioExecutor;

    public interface DeviceListCallback {
        void onLoaded(List<DeviceEntity> devices);
    }

    public DeviceRepository() {
        RonRemoteApplication app = RonRemoteApplication.getInstance();
        this.deviceDao = app.getDatabase().deviceDao();
        this.firebaseRepo = new FirebaseSignalingRepository();
        this.keystoreManager = app.getKeystoreManager();
        this.ioExecutor = app.getIoExecutor();
    }

    public DeviceEntity buildLocalDeviceRecord(String customName, String uid, String ipv6Address, int port) {
        String deviceId = keystoreManager.getOrCreateLocalDeviceId();
        String name = (customName == null || customName.trim().isEmpty())
                ? Build.MANUFACTURER + " " + Build.MODEL
                : customName.trim();
        return new DeviceEntity(
                deviceId,
                uid,
                name,
                Build.MODEL,
                Build.VERSION.SDK_INT,
                keystoreManager.getPublicKeyFingerprint(),
                ipv6Address,
                port,
                true,
                true,
                System.currentTimeMillis()
        );
    }

    public void registerLocalDevice(DeviceEntity localDevice, Runnable onDone) {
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
