package com.ronremote.device_management;

import androidx.room.Dao;
import androidx.room.Insert;
import androidx.room.OnConflictStrategy;
import androidx.room.Query;

import java.util.List;

@Dao
public interface SessionHistoryDao {
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    void upsert(SessionHistoryEntity entry);

    @Query("SELECT * FROM session_history ORDER BY startedAt DESC LIMIT 100")
    List<SessionHistoryEntity> getRecentSessions();

    @Query("DELETE FROM session_history")
    void clearAll();
}
