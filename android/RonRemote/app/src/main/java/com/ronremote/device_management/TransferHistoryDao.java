package com.ronremote.device_management;

import androidx.room.Dao;
import androidx.room.Insert;
import androidx.room.OnConflictStrategy;
import androidx.room.Query;

import java.util.List;

@Dao
public interface TransferHistoryDao {
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    void upsert(TransferHistoryEntity transfer);

    @Query("SELECT * FROM transfer_history ORDER BY timestamp DESC LIMIT 100")
    List<TransferHistoryEntity> getRecentTransfers();

    @Query("DELETE FROM transfer_history")
    void clearAll();
}
