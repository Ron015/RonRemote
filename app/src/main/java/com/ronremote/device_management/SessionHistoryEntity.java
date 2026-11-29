package com.ronremote.device_management;

import androidx.annotation.NonNull;
import androidx.room.Entity;
import androidx.room.PrimaryKey;

@Entity(tableName = "session_history")
public class SessionHistoryEntity {

    @PrimaryKey
    @NonNull
    public String sessionId;
    public String peerDeviceId;
    public String peerDeviceName;
    public String transportMode;
    public String role; // CONTROLLER or HOST
    public long startedAt;
    public long endedAt;
    public String terminationReason;
    public int avgLatencyMs;
    public int avgFps;
    public long bytesTransferred;

    public SessionHistoryEntity() {
        this.sessionId = "";
    }
}
