package app.vpod.console.data.db

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query

@Dao
interface MaintenanceDao {
    @Query("SELECT * FROM maintenance_state WHERE id = 1")
    suspend fun get(): MaintenanceStateEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(state: MaintenanceStateEntity)

    @Query("UPDATE maintenance_state SET lastDownsampleAt = :ts WHERE id = 1")
    suspend fun setLastDownsampleAt(ts: Long)

    @Query("UPDATE maintenance_state SET lastRetentionAt = :ts WHERE id = 1")
    suspend fun setLastRetentionAt(ts: Long)

    @Query("UPDATE maintenance_state SET lastSizeCheckAt = :ts, dbSizeBytes = :sizeBytes, trimmedBySizeLimit = :trimmed, lastTrimAt = COALESCE(:trimAt, lastTrimAt) WHERE id = 1")
    suspend fun setSizeCheck(ts: Long, sizeBytes: Long, trimmed: Int, trimAt: Long?)
}
