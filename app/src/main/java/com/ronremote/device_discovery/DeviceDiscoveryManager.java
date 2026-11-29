package com.ronremote.device_discovery;

import com.google.firebase.database.ValueEventListener;
import com.ronremote.device_management.DeviceEntity;
import com.ronremote.device_management.DeviceRepository;
import com.ronremote.firebase.FirebaseSignalingRepository;

import java.util.ArrayList;
import java.util.List;

/**
 * Observes authenticated devices registered under the signed-in owner via Firebase
 * and caches them in Room for rapid WebRTC session initiation.
 */
public class DeviceDiscoveryManager {

    public static class DiscoveredDevice {
        public final DeviceEntity entity;
        public final String reachabilityNote;

        public DiscoveredDevice(DeviceEntity entity, String reachabilityNote) {
            this.entity = entity;
            this.reachabilityNote = reachabilityNote;
        }
    }

    public interface DiscoveryCallback {
        void onDevicesChanged(List<DiscoveredDevice> devices);
        void onDiscoveryError(String message);
    }

    private final FirebaseSignalingRepository signalingRepo;
    private final DeviceRepository deviceRepository;
    private ValueEventListener activeListener;

    public DeviceDiscoveryManager() {
        this.signalingRepo = new FirebaseSignalingRepository();
        this.deviceRepository = new DeviceRepository();
    }

    public void startDiscovery(String localDeviceId, DiscoveryCallback callback) {
        stopDiscovery();
        activeListener = signalingRepo.observeDevices(new FirebaseSignalingRepository.DevicesListener() {
            @Override
            public void onDevicesUpdated(List<DeviceEntity> devices) {
                deviceRepository.cacheRemoteDevices(devices);
                List<DiscoveredDevice> result = new ArrayList<>();
                for (DeviceEntity d : devices) {
                    if (localDeviceId.equals(d.deviceId)) {
                        continue;
                    }
                    String note = d.online
                            ? "Online · Ready via Firebase"
                            : "Offline";
                    result.add(new DiscoveredDevice(d, note));
                }
                callback.onDevicesChanged(result);
            }

            @Override
            public void onError(String message) {
                callback.onDiscoveryError(message);
            }
        });
    }

    public void stopDiscovery() {
        if (activeListener != null) {
            signalingRepo.removeDevicesListener(activeListener);
            activeListener = null;
        }
    }
}
