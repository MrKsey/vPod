package app.vpod.console.data.db

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query

/** Точка временного ряда для графиков: ts (мс UTC) + значение. */
data class SamplePoint(
    val ts: Long,
    val value: Double,
)

@Dao
interface EntityDao {
    @Query("SELECT id FROM entity WHERE hostId = :hostId AND entityType = :entityType AND morId = :morId")
    suspend fun findId(hostId: String, entityType: String, morId: String): Long?

    @Query("SELECT * FROM entity WHERE id = :id")
    suspend fun get(id: Long): EntityEntity?

    @Query("SELECT * FROM entity WHERE hostId = :hostId AND entityType = :entityType ORDER BY id")
    suspend fun list(hostId: String, entityType: String): List<EntityEntity>

    @Query("SELECT * FROM entity WHERE hostId = :hostId ORDER BY entityType, id")
    suspend fun listAll(hostId: String): List<EntityEntity>

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertIgnore(entity: EntityEntity): Long

    @Query("UPDATE entity SET name = :name, lastSeenAt = :ts, missingSince = NULL WHERE id = :id")
    suspend fun touch(id: Long, name: String, ts: Long)

    /** Помечает missing_since для сущностей, которых нет в новом списке (present не пуст). */
    @Query("UPDATE entity SET missingSince = :ts WHERE hostId = :hostId AND entityType = :entityType AND missingSince IS NULL AND morId NOT IN (:present)")
    suspend fun markMissing(hostId: String, entityType: String, present: List<String>, ts: Long)

    /** Помечает missing_since для всех сущностей типа (список present пуст). */
    @Query("UPDATE entity SET missingSince = :ts WHERE hostId = :hostId AND entityType = :entityType AND missingSince IS NULL")
    suspend fun markAllMissing(hostId: String, entityType: String, ts: Long)

    @Query("SELECT COUNT(*) FROM entity WHERE hostId = :hostId")
    suspend fun count(hostId: String): Int
}

@Dao
interface MetricDefDao {
    @Query("SELECT id FROM metric_def WHERE hostId = :hostId AND entityType = :entityType AND metricKey = :metricKey")
    suspend fun findId(hostId: String, entityType: String, metricKey: String): Long?

    @Query("SELECT * FROM metric_def WHERE id = :id")
    suspend fun get(id: Long): MetricDefEntity?

    @Query("SELECT * FROM metric_def WHERE hostId = :hostId ORDER BY entityType, metricKey")
    suspend fun list(hostId: String): List<MetricDefEntity>

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertIgnore(def: MetricDefEntity): Long

    @Query("UPDATE metric_def SET unit = :unit, lastSeenAt = :ts, isAvailable = :available WHERE id = :id")
    suspend fun touch(id: Long, unit: String, ts: Long, available: Int)

    @Query("UPDATE metric_def SET lastSeenAt = :ts, isAvailable = 0 WHERE id = :id")
    suspend fun markUnavailable(id: Long, ts: Long)

    @Query("SELECT COUNT(*) FROM metric_def WHERE hostId = :hostId")
    suspend fun count(hostId: String): Int
}

@Dao
interface MetricSampleDao {
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertAll(samples: List<MetricSampleEntity>)

    @Query("SELECT ts, value FROM metric_sample WHERE metricId = :metricId AND entityId = :entityId AND ts >= :fromMs AND ts <= :toMs ORDER BY ts ASC")
    suspend fun rangeRaw(metricId: Long, entityId: Long, fromMs: Long, toMs: Long): List<SamplePoint>

    @Query("SELECT COUNT(*) FROM metric_sample WHERE metricId = :metricId AND entityId = :entityId AND ts >= :fromMs AND ts <= :toMs")
    suspend fun countRange(metricId: Long, entityId: Long, fromMs: Long, toMs: Long): Int

    /** Последнее значение метрики сущности (плитки и карточки хостов, этап 5). */
    @Query(
        "SELECT s.value FROM metric_sample s " +
            "INNER JOIN metric_def d ON d.id = s.metricId " +
            "INNER JOIN entity e ON e.id = s.entityId " +
            "WHERE d.hostId = :hostId AND d.entityType = :entityType AND d.metricKey = :metricKey " +
            "AND e.hostId = :hostId AND e.entityType = :entityType AND e.morId = :morId " +
            "ORDER BY s.ts DESC LIMIT 1",
    )
    suspend fun lastValue(hostId: String, entityType: String, morId: String, metricKey: String): Double?

    @Query("SELECT COUNT(*) FROM metric_sample")
    suspend fun countAll(): Long

    @Query("SELECT COUNT(*) FROM metric_sample WHERE ts < :cutoff")
    suspend fun countOlderThan(cutoff: Long): Int

    @Query("SELECT MIN(ts) FROM metric_sample")
    suspend fun minTs(): Long?

    @Query("SELECT MAX(ts) FROM metric_sample")
    suspend fun maxTs(): Long?

    @Query("SELECT COUNT(*) FROM (SELECT DISTINCT metricId, entityId FROM metric_sample)")
    suspend fun countSeries(): Long

    @Query("SELECT COUNT(*) FROM (SELECT DISTINCT metricId, entityId FROM metric_sample WHERE metricId IN (SELECT id FROM metric_def WHERE hostId = :hostId))")
    suspend fun countSeriesForHost(hostId: String): Long

    /** Ретеншен: удалить не более :limit самых старых строк (ts < cutoff). */
    @Query("DELETE FROM metric_sample WHERE (metricId, entityId, ts) IN (SELECT metricId, entityId, ts FROM metric_sample WHERE ts < :cutoff LIMIT :limit)")
    suspend fun deleteBefore(cutoff: Long, limit: Int): Int

    /** Предохранитель размера: удалить не более :limit самых старых строк. */
    @Query("DELETE FROM metric_sample WHERE (metricId, entityId, ts) IN (SELECT metricId, entityId, ts FROM metric_sample ORDER BY ts ASC LIMIT :limit)")
    suspend fun deleteOldest(limit: Int): Int
}

@Dao
interface RollupDao {
    /**
     * Даунсэмплинг 5m: AVG/MIN/MAX/COUNT по бакетам ts/300000*300000.
     * Обрабатываются только закрытые бакеты старше 5 минут (ts < cutoff).
     */
    @Query(
        "INSERT OR REPLACE INTO metric_rollup_5m (metricId, entityId, ts, valueAvg, valueMin, valueMax, sampleCount) " +
            "SELECT metricId, entityId, (ts / 300000) * 300000 AS bucket, AVG(value), MIN(value), MAX(value), COUNT(*) " +
            "FROM metric_sample WHERE ts < :cutoff AND ts >= :fromTs GROUP BY metricId, entityId, bucket",
    )
    suspend fun build5m(cutoff: Long, fromTs: Long)

    /**
     * Даунсэмплинг 1h: взвешенное среднее из 5m — SUM(valueAvg*sampleCount)/SUM(sampleCount),
     * min из min, max из max, count — сумма сэмплов. Только часы старше 1 часа.
     */
    @Query(
        "INSERT OR REPLACE INTO metric_rollup_1h (metricId, entityId, ts, valueAvg, valueMin, valueMax, sampleCount) " +
            "SELECT metricId, entityId, (ts / 3600000) * 3600000 AS bucket, " +
            "SUM(valueAvg * sampleCount) / SUM(sampleCount), MIN(valueMin), MAX(valueMax), SUM(sampleCount) " +
            "FROM metric_rollup_5m WHERE ts < :cutoff AND ts >= :fromTs GROUP BY metricId, entityId, bucket",
    )
    suspend fun build1h(cutoff: Long, fromTs: Long)

    @Query("SELECT ts, valueAvg AS value FROM metric_rollup_5m WHERE metricId = :metricId AND entityId = :entityId AND ts >= :fromMs AND ts <= :toMs ORDER BY ts ASC")
    suspend fun range5m(metricId: Long, entityId: Long, fromMs: Long, toMs: Long): List<SamplePoint>

    @Query("SELECT ts, valueAvg AS value FROM metric_rollup_1h WHERE metricId = :metricId AND entityId = :entityId AND ts >= :fromMs AND ts <= :toMs ORDER BY ts ASC")
    suspend fun range1h(metricId: Long, entityId: Long, fromMs: Long, toMs: Long): List<SamplePoint>

    @Query("SELECT * FROM metric_rollup_5m WHERE metricId = :metricId AND entityId = :entityId AND ts = :ts LIMIT 1")
    suspend fun get5m(metricId: Long, entityId: Long, ts: Long): MetricRollup5mEntity?

    @Query("SELECT * FROM metric_rollup_1h WHERE metricId = :metricId AND entityId = :entityId AND ts = :ts LIMIT 1")
    suspend fun get1h(metricId: Long, entityId: Long, ts: Long): MetricRollup1hEntity?

    @Query("SELECT COUNT(*) FROM metric_rollup_5m")
    suspend fun count5m(): Long

    @Query("SELECT COUNT(*) FROM metric_rollup_1h")
    suspend fun count1h(): Long

    @Query("SELECT MIN(ts) FROM metric_rollup_5m")
    suspend fun minTs5m(): Long?

    @Query("SELECT MAX(ts) FROM metric_rollup_5m")
    suspend fun maxTs5m(): Long?

    @Query("SELECT MIN(ts) FROM metric_rollup_1h")
    suspend fun minTs1h(): Long?

    @Query("SELECT MAX(ts) FROM metric_rollup_1h")
    suspend fun maxTs1h(): Long?

    @Query("DELETE FROM metric_rollup_5m WHERE (metricId, entityId, ts) IN (SELECT metricId, entityId, ts FROM metric_rollup_5m WHERE ts < :cutoff LIMIT :limit)")
    suspend fun delete5mBefore(cutoff: Long, limit: Int): Int

    @Query("DELETE FROM metric_rollup_1h WHERE (metricId, entityId, ts) IN (SELECT metricId, entityId, ts FROM metric_rollup_1h WHERE ts < :cutoff LIMIT :limit)")
    suspend fun delete1hBefore(cutoff: Long, limit: Int): Int

    @Query("DELETE FROM metric_rollup_5m WHERE (metricId, entityId, ts) IN (SELECT metricId, entityId, ts FROM metric_rollup_5m ORDER BY ts ASC LIMIT :limit)")
    suspend fun delete5mOldest(limit: Int): Int

    @Query("DELETE FROM metric_rollup_1h WHERE (metricId, entityId, ts) IN (SELECT metricId, entityId, ts FROM metric_rollup_1h ORDER BY ts ASC LIMIT :limit)")
    suspend fun delete1hOldest(limit: Int): Int
}
