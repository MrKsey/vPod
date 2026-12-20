package app.vpod.console.data.db

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Transaction
import androidx.room.Update
import kotlinx.coroutines.flow.Flow

@Dao
interface HostDao {
    @Query("SELECT * FROM hosts WHERE id = :hostId")
    suspend fun get(hostId: String): HostEntity?

    @Query("SELECT * FROM hosts ORDER BY sortOrder ASC, createdAt ASC")
    suspend fun getAll(): List<HostEntity>

    @Query("SELECT * FROM hosts ORDER BY sortOrder ASC, createdAt ASC")
    fun observeAll(): Flow<List<HostEntity>>

    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insert(host: HostEntity)

    @Update
    suspend fun update(host: HostEntity)

    /**
     * Без INSERT OR REPLACE: REPLACE на hosts = DELETE + INSERT и каскадно
     * удалил бы все дочерние таблицы хоста.
     */
    @Transaction
    suspend fun save(host: HostEntity) {
        if (get(host.id) == null) insert(host) else update(host)
    }

    @Query("DELETE FROM hosts WHERE id = :hostId")
    suspend fun deleteById(hostId: String)

    @Query("UPDATE hosts SET alias = :alias WHERE id = :hostId")
    suspend fun setAlias(hostId: String, alias: String)

    @Query("UPDATE hosts SET enabled = :enabled WHERE id = :hostId")
    suspend fun setEnabled(hostId: String, enabled: Int)

    @Query("UPDATE hosts SET apiVersion = :apiVersion, productVersion = :productVersion, build = :build WHERE id = :hostId")
    suspend fun updateVersions(hostId: String, apiVersion: String?, productVersion: String?, build: String?)

    @Query("UPDATE hosts SET tlsMode = :tlsMode, pinSha256 = :pinSha256 WHERE id = :hostId")
    suspend fun updateTls(hostId: String, tlsMode: String?, pinSha256: String?)

    @Query("UPDATE hosts SET lastConnectedAt = :ts WHERE id = :hostId")
    suspend fun markConnected(hostId: String, ts: Long)

    @Query("UPDATE hosts SET lastSuccessAt = :ts, lastErrorCode = NULL WHERE id = :hostId")
    suspend fun markSuccess(hostId: String, ts: Long)

    @Query("UPDATE hosts SET lastErrorCode = :code WHERE id = :hostId")
    suspend fun markError(hostId: String, code: String?)

    @Query("UPDATE hosts SET isFree = :isFree, role = :role, canWriteApi = :canWrite, sshEnabled = :sshEnabled WHERE id = :hostId")
    suspend fun updateCapabilities(hostId: String, isFree: Int?, role: String?, canWrite: Int?, sshEnabled: Int?)

    @Query("UPDATE hosts SET pollIntervalSec = :intervalSec WHERE id = :hostId")
    suspend fun setPollInterval(hostId: String, intervalSec: Int)

    @Query("UPDATE hosts SET accentColor = :color WHERE id = :hostId")
    suspend fun setAccentColor(hostId: String, color: Int)

    @Query("UPDATE hosts SET sortOrder = :order WHERE id = :hostId")
    suspend fun setSortOrder(hostId: String, order: Int)

    /** host.summary: hardware и runtime.inMaintenanceMode (этап 15, Overview). */
    @Query(
        "UPDATE hosts SET vendor = :vendor, model = :model, cpuModel = :cpuModel, cpuMhz = :cpuMhz, " +
            "numCpuCores = :cores, numCpuThreads = :threads, numNics = :nics, " +
            "inMaintenanceMode = :inMaintenance, memorySizeBytes = :memoryBytes WHERE id = :hostId",
    )
    suspend fun updateSummary(
        hostId: String,
        vendor: String?,
        model: String?,
        cpuModel: String?,
        cpuMhz: Double?,
        cores: Int?,
        threads: Int?,
        nics: Int?,
        inMaintenance: Int?,
        memoryBytes: Long?,
    )

    /** Редактирование подключения: адрес, логин, TLS-режим, пин, имя и цвет карточки. */
    @Query(
        "UPDATE hosts SET url = :url, user = :user, tlsMode = :tlsMode, pinSha256 = :pinSha256, " +
            "alias = :alias, accentColor = :accent WHERE id = :hostId",
    )
    suspend fun updateConnection(
        hostId: String,
        url: String,
        user: String,
        tlsMode: String?,
        pinSha256: String?,
        alias: String,
        accent: Int,
    )
}

@Dao
interface CapabilityDao {
    @Query("SELECT * FROM host_capabilities WHERE hostId = :hostId")
    suspend fun get(hostId: String): HostCapabilityEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(cap: HostCapabilityEntity)
}

@Dao
interface PollStateDao {
    @Query("SELECT * FROM poll_state WHERE hostId = :hostId")
    suspend fun get(hostId: String): PollStateEntity?

    @Query("SELECT * FROM poll_state ORDER BY hostId")
    suspend fun getAll(): List<PollStateEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(state: PollStateEntity)

    @Query("UPDATE poll_state SET lastEventKey = :key WHERE hostId = :hostId")
    suspend fun setLastEventKey(hostId: String, key: String?)

    @Query("UPDATE poll_state SET lastPerfTs = :ts WHERE hostId = :hostId")
    suspend fun setLastPerfTs(hostId: String, ts: Long?)

    /** Успешный опрос: lastPollAt, сброс failCount/backoff. lastInventoryAt — отдельно (раз в 5 мин). */
    @Query("UPDATE poll_state SET lastPollAt = :ts, failCount = 0, backoffUntil = 0 WHERE hostId = :hostId")
    suspend fun markPollSuccess(hostId: String, ts: Long)

    @Query("UPDATE poll_state SET lastInventoryAt = :ts WHERE hostId = :hostId")
    suspend fun markInventoryDone(hostId: String, ts: Long)

    @Query("UPDATE poll_state SET backoffUntil = 0 WHERE hostId = :hostId")
    suspend fun clearBackoff(hostId: String)

    @Query("UPDATE poll_state SET lastPollAt = :ts, failCount = failCount + 1, backoffUntil = :backoffUntil WHERE hostId = :hostId")
    suspend fun markPollFailure(hostId: String, ts: Long, backoffUntil: Long)

    @Query("DELETE FROM poll_state WHERE hostId = :hostId")
    suspend fun delete(hostId: String)
}
