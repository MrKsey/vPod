package app.vpod.console.data.db

import androidx.room.Dao
import androidx.room.Query

/** Запросы для отладочного экрана (только debug): счётчики строк и диапазоны дат. */
@Dao
interface DebugDao {
    @Query("SELECT COUNT(*) FROM hosts")
    suspend fun countHosts(): Long

    @Query("SELECT COUNT(*) FROM host_capabilities")
    suspend fun countHostCapabilities(): Long

    @Query("SELECT COUNT(*) FROM metric_def")
    suspend fun countMetricDef(): Long

    @Query("SELECT COUNT(*) FROM entity")
    suspend fun countEntity(): Long

    @Query("SELECT COUNT(*) FROM vm_snapshot")
    suspend fun countVmSnapshot(): Long

    @Query("SELECT COUNT(*) FROM datastore_snapshot")
    suspend fun countDatastoreSnapshot(): Long

    @Query("SELECT COUNT(*) FROM network_snapshot")
    suspend fun countNetworkSnapshot(): Long

    @Query("SELECT COUNT(*) FROM sensor_snapshot")
    suspend fun countSensorSnapshot(): Long

    @Query("SELECT COUNT(*) FROM metric_sample")
    suspend fun countMetricSample(): Long

    @Query("SELECT COUNT(*) FROM metric_rollup_5m")
    suspend fun countRollup5m(): Long

    @Query("SELECT COUNT(*) FROM metric_rollup_1h")
    suspend fun countRollup1h(): Long

    @Query("SELECT COUNT(*) FROM event")
    suspend fun countEvent(): Long

    @Query("SELECT COUNT(*) FROM task")
    suspend fun countTask(): Long

    @Query("SELECT COUNT(*) FROM alert_rule")
    suspend fun countAlertRule(): Long

    @Query("SELECT COUNT(*) FROM alert_event")
    suspend fun countAlertEvent(): Long

    @Query("SELECT COUNT(*) FROM audit_log")
    suspend fun countAuditLog(): Long

    @Query("SELECT COUNT(*) FROM poll_state")
    suspend fun countPollState(): Long

    @Query("SELECT COUNT(*) FROM raw_payload")
    suspend fun countRawPayload(): Long

    @Query("SELECT COUNT(*) FROM maintenance_state")
    suspend fun countMaintenanceState(): Long

    @Query("SELECT MIN(ts) FROM metric_sample")
    suspend fun minSampleTs(): Long?

    @Query("SELECT MAX(ts) FROM metric_sample")
    suspend fun maxSampleTs(): Long?

    @Query("SELECT MIN(ts) FROM metric_rollup_5m")
    suspend fun min5mTs(): Long?

    @Query("SELECT MAX(ts) FROM metric_rollup_5m")
    suspend fun max5mTs(): Long?

    @Query("SELECT MIN(ts) FROM metric_rollup_1h")
    suspend fun min1hTs(): Long?

    @Query("SELECT MAX(ts) FROM metric_rollup_1h")
    suspend fun max1hTs(): Long?

    @Query("SELECT MIN(ts) FROM event")
    suspend fun minEventTs(): Long?

    @Query("SELECT MAX(ts) FROM event")
    suspend fun maxEventTs(): Long?

    @Query("SELECT MIN(ts) FROM task")
    suspend fun minTaskTs(): Long?

    @Query("SELECT MAX(ts) FROM task")
    suspend fun maxTaskTs(): Long?

    @Query("SELECT MIN(ts) FROM audit_log")
    suspend fun minAuditTs(): Long?

    @Query("SELECT MAX(ts) FROM audit_log")
    suspend fun maxAuditTs(): Long?

    @Query("SELECT MIN(ts) FROM raw_payload")
    suspend fun minRawTs(): Long?

    @Query("SELECT MAX(ts) FROM raw_payload")
    suspend fun maxRawTs(): Long?

    @Query("SELECT MIN(createdAt) FROM hosts")
    suspend fun minHostCreatedAt(): Long?

    @Query("SELECT MAX(lastSuccessAt) FROM hosts")
    suspend fun maxHostSuccessAt(): Long?

    @Query("SELECT COUNT(*) FROM (SELECT DISTINCT metricId, entityId FROM metric_sample)")
    suspend fun countSeries(): Long

    @Query("SELECT COUNT(*) FROM (SELECT DISTINCT metricId, entityId FROM metric_sample WHERE metricId IN (SELECT id FROM metric_def WHERE hostId = :hostId))")
    suspend fun countSeriesForHost(hostId: String): Long
}
