package com.ronremote.device_management;

import androidx.annotation.NonNull;
import androidx.room.Entity;
import androidx.room.Ignore;
import androidx.room.PrimaryKey;

@Entity(tableName = "devices")
public class DeviceEntity {

    @PrimaryKey
    @NonNull
    public String deviceId;
    public String ownerUid;
    public String deviceName;
    public String modelName;
    public int androidApiLevel;
    public String publicKeyFingerprint;
    public String ipv6Address;
    public int ipv6Port;
    public boolean authorized;
    public boolean online;
    public long lastSeen;

    public DeviceEntity() {
        this.deviceId = "";
    }

    @Ignore
    public DeviceEntity(
            @NonNull String deviceId,
            String ownerUid,
            String deviceName,
            String modelName,
            int androidApiLevel,
            String publicKeyFingerprint,
            String ipv6Address,
            int ipv6Port,
            boolean authorized,
            boolean online,
            long lastSeen
    ) {
        this.deviceId = deviceId;
        this.ownerUid = ownerUid;
        this.deviceName = deviceName;
        this.modelName = modelName;
        this.androidApiLevel = androidApiLevel;
        this.publicKeyFingerprint = publicKeyFingerprint;
        this.ipv6Address = ipv6Address;
        this.ipv6Port = ipv6Port;
        this.authorized = authorized;
        this.online = online;
        this.lastSeen = lastSeen;
    }
}
