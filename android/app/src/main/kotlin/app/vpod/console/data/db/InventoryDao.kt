package app.vpod.console.data.db

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query

/** Снимки инвентаря: vm / datastore / network / sensor (1:1 к entity). */
@Dao
interface SnapshotDao {
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertVms(items: List<VmSnapshotEntity>)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertDatastores(items: List<DatastoreSnapshotEntity>)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertNetworks(items: List<NetworkSnapshotEntity>)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertSensors(items: List<SensorSnapshotEntity>)

    @Query("SELECT * FROM vm_snapshot WHERE entityId = :entityId")
    suspend fun getVm(entityId: Long): VmSnapshotEntity?

    @Query("SELECT * FROM datastore_snapshot WHERE entityId = :entityId")
    suspend fun getDatastore(entityId: Long): DatastoreSnapshotEntity?

    @Query("SELECT * FROM network_snapshot WHERE entityId = :entityId")
    suspend fun getNetwork(entityId: Long): NetworkSnapshotEntity?

    @Query("SELECT * FROM sensor_snapshot WHERE entityId = :entityId")
    suspend fun getSensor(entityId: Long): SensorSnapshotEntity?

    @Query("SELECT * FROM vm_snapshot WHERE entityId IN (SELECT id FROM entity WHERE hostId = :hostId) ORDER BY entityId")
    suspend fun listVms(hostId: String): List<VmSnapshotEntity>

    @Query("SELECT * FROM datastore_snapshot WHERE entityId IN (SELECT id FROM entity WHERE hostId = :hostId) ORDER BY entityId")
    suspend fun listDatastores(hostId: String): List<DatastoreSnapshotEntity>

    @Query("SELECT * FROM network_snapshot WHERE entityId IN (SELECT id FROM entity WHERE hostId = :hostId) ORDER BY entityId")
    suspend fun listNetworks(hostId: String): List<NetworkSnapshotEntity>

    @Query("SELECT * FROM sensor_snapshot WHERE entityId IN (SELECT id FROM entity WHERE hostId = :hostId) ORDER BY entityId")
    suspend fun listSensors(hostId: String): List<SensorSnapshotEntity>
}
