package com.ronremote.device_management;

import androidx.annotation.NonNull;
import androidx.room.Entity;
import androidx.room.PrimaryKey;

@Entity(tableName = "transfer_history")
public class TransferHistoryEntity {

    @PrimaryKey
    @NonNull
    public String transferId;
    public String fileName;
    public String direction; // UPLOAD or DOWNLOAD
    public long totalBytes;
    public long transferredBytes;
    public String status; // COMPLETED, PAUSED, CANCELLED, FAILED
    public long timestamp;

    public TransferHistoryEntity() {
        this.transferId = "";
    }
}
