package app.vpod.console.data.db

import androidx.room.Dao
import androidx.room.Query
import kotlinx.serialization.Serializable

/** Строка выгрузки временного ряда (экспорт CSV/JSON, Е.8). */
@Serializable
data class ExportSampleRow(
    val ts: Long,
    val value: Double,
    val metricKey: String,
    val entityType: String,
    val unit: String,
    val morId: String,
    val entityName: String,
)

@Dao
interface ExportDao {
    @Query(
        "SELECT s.ts AS ts, s.value AS value, md.metricKey AS metricKey, md.entityType AS entityType, " +
            "md.unit AS unit, e.morId AS morId, e.name AS entityName " +
            "FROM metric_sample s JOIN metric_def md ON md.id = s.metricId JOIN entity e ON e.id = s.entityId " +
            "WHERE md.hostId = :hostId AND s.ts >= :fromMs AND s.ts <= :toMs ORDER BY s.ts ASC",
    )
    suspend fun samples(hostId: String, fromMs: Long, toMs: Long): List<ExportSampleRow>

    @Query(
        "SELECT r.ts AS ts, r.valueAvg AS value, md.metricKey AS metricKey, md.entityType AS entityType, " +
            "md.unit AS unit, e.morId AS morId, e.name AS entityName " +
            "FROM metric_rollup_5m r JOIN metric_def md ON md.id = r.metricId JOIN entity e ON e.id = r.entityId " +
            "WHERE md.hostId = :hostId AND r.ts >= :fromMs AND r.ts <= :toMs ORDER BY r.ts ASC",
    )
    suspend fun rollups5m(hostId: String, fromMs: Long, toMs: Long): List<ExportSampleRow>

    @Query(
        "SELECT r.ts AS ts, r.valueAvg AS value, md.metricKey AS metricKey, md.entityType AS entityType, " +
            "md.unit AS unit, e.morId AS morId, e.name AS entityName " +
            "FROM metric_rollup_1h r JOIN metric_def md ON md.id = r.metricId JOIN entity e ON e.id = r.entityId " +
            "WHERE md.hostId = :hostId AND r.ts >= :fromMs AND r.ts <= :toMs ORDER BY r.ts ASC",
    )
    suspend fun rollups1h(hostId: String, fromMs: Long, toMs: Long): List<ExportSampleRow>

    @Query("SELECT * FROM event WHERE hostId = :hostId AND ts >= :fromMs AND ts <= :toMs ORDER BY ts ASC")
    suspend fun events(hostId: String, fromMs: Long, toMs: Long): List<EventEntity>

    @Query("SELECT * FROM task WHERE hostId = :hostId AND ts >= :fromMs AND ts <= :toMs ORDER BY ts ASC")
    suspend fun tasks(hostId: String, fromMs: Long, toMs: Long): List<TaskEntity>

    @Query("SELECT * FROM raw_payload WHERE hostId = :hostId AND ts >= :fromMs AND ts <= :toMs ORDER BY ts ASC")
    suspend fun rawPayloads(hostId: String, fromMs: Long, toMs: Long): List<RawPayloadEntity>
}
