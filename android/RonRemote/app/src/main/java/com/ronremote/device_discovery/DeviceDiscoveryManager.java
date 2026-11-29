package com.ronremote.device_discovery;

import com.google.firebase.database.ValueEventListener;
import com.ronremote.device_management.DeviceEntity;
import com.ronremote.device_management.DeviceRepository;
import com.ronremote.firebase.FirebaseSignalingRepository;
import com.ronremote.ipv6_network.Ipv6AddressDetector;

import java.util.ArrayList;
import java.util.List;

/**
 * Observes authenticated devices registered under the signed-in owner via Firebase,
 * caches them in Room, and evaluates IPv6 direct reachability metadata.
 */
public class DeviceDiscoveryManager {

    public static class DiscoveredDevice {
        public final DeviceEntity entity;
        public final boolean hasGlobalIpv6;
        public final String reachabilityNote;

        public DiscoveredDevice(DeviceEntity entity, boolean hasGlobalIpv6, String reachabilityNote) {
            this.entity = entity;
            this.hasGlobalIpv6 = hasGlobalIpv6;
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
                    boolean hasGua = Ipv6AddressDetector.isGlobalUnicastIpv6(d.ipv6Address);
                    String note;
                    if (!d.online) {
                        note = "Offline";
                    } else if (hasGua) {
                        note = "Global IPv6 ready";
                    } else if (d.ipv6Address != null && !d.ipv6Address.isEmpty()) {
                        note = "Non-global IPv6 (LAN only)";
                    } else {
                        note = "No IPv6 address published";
                    }
                    result.add(new DiscoveredDevice(d, hasGua, note));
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
