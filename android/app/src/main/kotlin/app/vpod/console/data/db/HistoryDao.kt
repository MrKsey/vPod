package app.vpod.console.data.db

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query

@Dao
interface EventDao {
    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertAll(items: List<EventEntity>)

    @Query("SELECT * FROM event WHERE hostId = :hostId ORDER BY ts DESC LIMIT :limit")
    suspend fun recent(hostId: String, limit: Int): List<EventEntity>

    @Query("SELECT * FROM event WHERE hostId = :hostId AND ts >= :fromMs AND ts <= :toMs ORDER BY ts ASC LIMIT :limit")
    suspend fun range(hostId: String, fromMs: Long, toMs: Long, limit: Int): List<EventEntity>

    @Query("SELECT eventKey FROM event WHERE hostId = :hostId ORDER BY ts DESC, eventKey DESC LIMIT 1")
    suspend fun lastEventKey(hostId: String): String?

    /** Курсор инкрементального опроса событий (Е.4): ts последнего сохранённого события хоста. */
    @Query("SELECT MAX(ts) FROM event WHERE hostId = :hostId")
    suspend fun maxTsForHost(hostId: String): Long?

    @Query("SELECT COUNT(*) FROM event WHERE hostId = :hostId")
    suspend fun count(hostId: String): Int

    @Query("SELECT COUNT(*) FROM event")
    suspend fun countAll(): Long

    @Query("SELECT MIN(ts) FROM event")
    suspend fun minTs(): Long?

    @Query("SELECT MAX(ts) FROM event")
    suspend fun maxTs(): Long?

    @Query("DELETE FROM event WHERE (hostId, eventKey) IN (SELECT hostId, eventKey FROM event WHERE ts < :cutoff LIMIT :limit)")
    suspend fun deleteBefore(cutoff: Long, limit: Int): Int

    @Query("DELETE FROM event WHERE (hostId, eventKey) IN (SELECT hostId, eventKey FROM event ORDER BY ts ASC LIMIT :limit)")
    suspend fun deleteOldest(limit: Int): Int
}

@Dao
interface TaskDao {
    // REPLACE: повторный recentTask обновляет state/progress/errorMsg задачи (этап 7).
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertAll(items: List<TaskEntity>)

    @Query("SELECT * FROM task WHERE hostId = :hostId ORDER BY ts DESC LIMIT :limit")
    suspend fun recent(hostId: String, limit: Int): List<TaskEntity>

    @Query("SELECT COUNT(*) FROM task WHERE hostId = :hostId")
    suspend fun count(hostId: String): Int

    @Query("SELECT COUNT(*) FROM task")
    suspend fun countAll(): Long

    @Query("SELECT MIN(ts) FROM task")
    suspend fun minTs(): Long?

    @Query("SELECT MAX(ts) FROM task")
    suspend fun maxTs(): Long?

    @Query("DELETE FROM task WHERE (hostId, taskKey) IN (SELECT hostId, taskKey FROM task WHERE ts < :cutoff LIMIT :limit)")
    suspend fun deleteBefore(cutoff: Long, limit: Int): Int

    @Query("DELETE FROM task WHERE (hostId, taskKey) IN (SELECT hostId, taskKey FROM task ORDER BY ts ASC LIMIT :limit)")
    suspend fun deleteOldest(limit: Int): Int
}

@Dao
interface AuditLogDao {
    @Insert
    suspend fun insert(entry: AuditLogEntity): Long

    @Query("SELECT * FROM audit_log WHERE hostId = :hostId ORDER BY ts DESC LIMIT :limit")
    suspend fun recent(hostId: String, limit: Int): List<AuditLogEntity>

    @Query("SELECT COUNT(*) FROM audit_log")
    suspend fun countAll(): Long

    @Query("SELECT COUNT(*) FROM audit_log WHERE hostId = :hostId")
    suspend fun count(hostId: String): Int

    @Query("SELECT MIN(ts) FROM audit_log")
    suspend fun minTs(): Long?

    @Query("SELECT MAX(ts) FROM audit_log")
    suspend fun maxTs(): Long?

    @Query("DELETE FROM audit_log WHERE id IN (SELECT id FROM audit_log WHERE ts < :cutoff LIMIT :limit)")
    suspend fun deleteBefore(cutoff: Long, limit: Int): Int

    @Query("DELETE FROM audit_log WHERE id IN (SELECT id FROM audit_log ORDER BY ts ASC LIMIT :limit)")
    suspend fun deleteOldest(limit: Int): Int
}

@Dao
interface AlertRuleDao {
    @Query("SELECT * FROM alert_rule WHERE id = :id")
    suspend fun getById(id: Long): AlertRuleEntity?

    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insert(rule: AlertRuleEntity): Long

    @androidx.room.Update
    suspend fun update(rule: AlertRuleEntity)

    /** Без INSERT OR REPLACE: REPLACE на alert_rule каскадно удалил бы alert_event. */
    @androidx.room.Transaction
    suspend fun save(rule: AlertRuleEntity): Long {
        if (rule.id == 0L) return insert(rule)
        return if (getById(rule.id) == null) {
            insert(rule)
        } else {
            update(rule)
            rule.id
        }
    }

    @Query("SELECT * FROM alert_rule ORDER BY id")
    suspend fun list(): List<AlertRuleEntity>

    @Query("SELECT * FROM alert_rule WHERE hostId = :hostId OR hostId IS NULL ORDER BY id")
    suspend fun forHost(hostId: String): List<AlertRuleEntity>

    /** Встроенное правило хоста по ключу метрики (этап 8: host down / critical event). */
    @Query("SELECT * FROM alert_rule WHERE hostId = :hostId AND metricKey = :metricKey LIMIT 1")
    suspend fun findByHostMetric(hostId: String, metricKey: String): AlertRuleEntity?

    @Query("DELETE FROM alert_rule WHERE id = :id")
    suspend fun deleteById(id: Long)

    @Query("SELECT COUNT(*) FROM alert_rule")
    suspend fun count(): Long
}

@Dao
interface AlertEventDao {
    @Insert
    suspend fun insert(event: AlertEventEntity): Long

    @Query("SELECT * FROM alert_event WHERE hostId = :hostId ORDER BY startedAt DESC LIMIT :limit")
    suspend fun recent(hostId: String, limit: Int): List<AlertEventEntity>

    @Query("SELECT * FROM alert_event WHERE hostId = :hostId AND state = 'ACTIVE' ORDER BY startedAt DESC")
    suspend fun active(hostId: String): List<AlertEventEntity>

    /** Активное срабатывание правила для сущности (entityId = NULL — алерт уровня хоста). */
    @Query(
        "SELECT * FROM alert_event WHERE ruleId = :ruleId AND state = 'ACTIVE' " +
            "AND ((:entityId IS NULL AND entityId IS NULL) OR entityId = :entityId) LIMIT 1",
    )
    suspend fun activeFor(ruleId: Long, entityId: Long?): AlertEventEntity?

    @Query("UPDATE alert_event SET peakValue = :peakValue WHERE id = :id")
    suspend fun updatePeak(id: Long, peakValue: Double?)

    @Query("UPDATE alert_event SET state = :state, resolvedAt = :resolvedAt, peakValue = :peakValue WHERE id = :id")
    suspend fun resolve(id: Long, state: String, resolvedAt: Long, peakValue: Double?)

    @Query("UPDATE alert_event SET notified = 1 WHERE id = :id")
    suspend fun markNotified(id: Long)

    /** Число записей правила с данным пиком (для дедупликации событийных алертов). */
    @Query("SELECT COUNT(*) FROM alert_event WHERE ruleId = :ruleId AND peakValue = :peak")
    suspend fun countByPeak(ruleId: Long, peak: Double): Int

    @Query("SELECT COUNT(*) FROM alert_event WHERE hostId = :hostId AND state = 'ACTIVE'")
    suspend fun countActive(hostId: String): Int

    @Query("SELECT COUNT(*) FROM alert_event")
    suspend fun count(): Long
}

@Dao
interface RawPayloadDao {
    @Insert
    suspend fun insert(item: RawPayloadEntity): Long

    @Query("SELECT * FROM raw_payload WHERE hostId = :hostId AND ts >= :fromMs ORDER BY ts DESC LIMIT :limit")
    suspend fun recent(hostId: String, fromMs: Long, limit: Int): List<RawPayloadEntity>

    @Query("SELECT COUNT(*) FROM raw_payload WHERE hostId = :hostId")
    suspend fun count(hostId: String): Int

    @Query("SELECT COUNT(*) FROM raw_payload")
    suspend fun countAll(): Long

    @Query("SELECT MIN(ts) FROM raw_payload")
    suspend fun minTs(): Long?

    @Query("SELECT MAX(ts) FROM raw_payload")
    suspend fun maxTs(): Long?

    @Query("DELETE FROM raw_payload WHERE id IN (SELECT id FROM raw_payload WHERE ts < :cutoff LIMIT :limit)")
    suspend fun deleteBefore(cutoff: Long, limit: Int): Int

    @Query("DELETE FROM raw_payload WHERE id IN (SELECT id FROM raw_payload ORDER BY ts ASC LIMIT :limit)")
    suspend fun deleteOldest(limit: Int): Int
}
