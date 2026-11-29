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
        this.authorized = authorized;
        this.online = online;
        this.lastSeen = lastSeen;
    }
}
