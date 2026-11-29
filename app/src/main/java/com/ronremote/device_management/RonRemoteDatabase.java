package com.ronremote.device_management;

import android.content.Context;

import androidx.room.Database;
import androidx.room.Room;
import androidx.room.RoomDatabase;

@Database(
        entities = {
                DeviceEntity.class,
                SessionHistoryEntity.class,
                TransferHistoryEntity.class
        },
        version = 1,
        exportSchema = true
)
public abstract class RonRemoteDatabase extends RoomDatabase {

    private static volatile RonRemoteDatabase INSTANCE;

    public abstract DeviceDao deviceDao();
    public abstract SessionHistoryDao sessionHistoryDao();
    public abstract TransferHistoryDao transferHistoryDao();

    public static RonRemoteDatabase getInstance(Context context) {
        if (INSTANCE == null) {
            synchronized (RonRemoteDatabase.class) {
                if (INSTANCE == null) {
                    INSTANCE = Room.databaseBuilder(
                            context.getApplicationContext(),
                            RonRemoteDatabase.class,
                            "ronremote_local.db"
                    ).fallbackToDestructiveMigration().build();
                }
            }
        }
        return INSTANCE;
    }
}
