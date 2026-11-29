package com.ronremote.device_management;

import androidx.room.Dao;
import androidx.room.Insert;
import androidx.room.OnConflictStrategy;
import androidx.room.Query;

import java.util.List;

@Dao
public interface DeviceDao {
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    void upsert(DeviceEntity device);

    @Query("SELECT * FROM devices ORDER BY online DESC, lastSeen DESC")
    List<DeviceEntity> getAllDevices();

    @Query("SELECT * FROM devices WHERE deviceId = :deviceId LIMIT 1")
    DeviceEntity getById(String deviceId);

    @Query("UPDATE devices SET authorized = :authorized WHERE deviceId = :deviceId")
    void setAuthorized(String deviceId, boolean authorized);

    @Query("DELETE FROM devices WHERE deviceId = :deviceId")
    void deleteById(String deviceId);
}
