package app.vpod.console.data

import app.vpod.console.data.db.AlertEventEntity
import app.vpod.console.data.db.AlertRuleEntity
import app.vpod.console.data.db.AppDatabase
import app.vpod.console.data.db.SamplePoint

/**
 * Движок локальных алертов (этап 8, раздел 11 ТЗ): пороговые правила по метрикам
 * хоста/ВМ, недоступность хоста (встроенное правило __host_down__) и критические
 * события (встроенное правило __event_critical__). Без push и сервера.
 *
 * Правила и срабатывания хранятся в alert_rule / alert_event (схема v3, без
 * миграции). Активное срабатывание одно на (правило, сущность); при возврате
 * в норму оно разрешается (state=RESOLVED, resolvedAt), пик обновляется на лету.
 */
class AlertEngine(
    private val db: AppDatabase,
    private val clock: () -> Long = System::currentTimeMillis,
) {
    /** Результат одного прохода: новые, разрешённые и все активные срабатывания. */
    data class Evaluation(
        val created: List<AlertEventEntity> = emptyList(),
        val resolved: List<AlertEventEntity> = emptyList(),
        val active: List<AlertEventEntity> = emptyList(),
    )

    /** Создаёт встроенные правила хоста (host down, critical event), если их ещё нет. */
    suspend fun ensureSystemRules(hostId: String, now: Long = clock()) {
        if (db.alertRuleDao().findByHostMetric(hostId, AlertMath.METRIC_HOST_DOWN) == null) {
            db.alertRuleDao().insert(
                AlertRuleEntity(
                    hostId = hostId,
                    entityType = EntityTypes.HOST_SYSTEM,
                    metricKey = AlertMath.METRIC_HOST_DOWN,
                    comparator = "eq",
                    threshold = 1.0,
                    durationSec = 0,
                    severity = "critical",
                    enabled = 1,
                    createdAt = now,
                ),
            )
        }
        if (db.alertRuleDao().findByHostMetric(hostId, AlertMath.METRIC_EVENT_CRITICAL) == null) {
            db.alertRuleDao().insert(
                AlertRuleEntity(
                    hostId = hostId,
                    entityType = "Event",
                    metricKey = AlertMath.METRIC_EVENT_CRITICAL,
                    comparator = "eq",
                    threshold = 1.0,
                    durationSec = 0,
                    severity = "critical",
                    enabled = 1,
                    createdAt = now,
                ),
            )
        }
    }

    /**
     * Оценка всех включённых правил хоста. Вызывается после каждого опроса
     * (PollingService/VpodWorker) и при обновлении экрана алертов.
     */
    suspend fun evaluate(hostId: String, now: Long = clock()): Evaluation {
        val host = db.hostDao().get(hostId) ?: return Evaluation()
        ensureSystemRules(hostId, now)
        val rules = db.alertRuleDao().forHost(hostId).filter { it.enabled != 0 }
        val created = ArrayList<AlertEventEntity>()
        val resolved = ArrayList<AlertEventEntity>()

        val hostEntities = db.entityDao().list(hostId, EntityTypes.HOST_SYSTEM)
        val hostEntityId = hostEntities.firstOrNull()?.id
        val hostMor = hostEntities.firstOrNull()?.morId
        val vms = db.entityDao().list(hostId, EntityTypes.VIRTUAL_MACHINE)
        val poll = db.pollStateDao().get(hostId)

        for (rule in rules) {
            when (rule.metricKey) {
                AlertMath.METRIC_HOST_DOWN -> {
                    val down = host.lastErrorCode?.let { it in AlertMath.DOWN_CODES } == true &&
                        (poll?.failCount ?: 0) >= 1
                    val value = if (down) 1.0 else 0.0
                    handleThreshold(
                        rule = rule,
                        hostId = hostId,
                        entityId = null,
                        satisfied = down,
                        value = value,
                        now = now,
                        created = created,
                        resolved = resolved,
                    )
                }

                AlertMath.METRIC_EVENT_CRITICAL -> {
                    // Критические события за последнее окно, ещё не превращённые в алерты.
                    val since = now - AlertMath.CRITICAL_EVENT_WINDOW_MS
                    val events = db.eventDao().recent(hostId, 200)
                        .filter { it.ts >= since && AlertMath.isCriticalEvent(it.severity) }
                    for (e in events) {
                        val peak = e.ts.toDouble()
                        if (db.alertEventDao().countByPeak(rule.id, peak) > 0) continue
                        val entityId = e.vmMor?.let { mor -> vms.firstOrNull { it.morId == mor }?.id }
                        val row = AlertEventEntity(
                            ruleId = rule.id,
                            hostId = hostId,
                            entityId = entityId,
                            startedAt = now,
                            resolvedAt = null,
                            peakValue = peak,
                            state = AlertMath.STATE_ACTIVE,
                            notified = 0,
                        )
                        val id = db.alertEventDao().insert(row)
                        created.add(row.copy(id = id))
                    }
                }

                else -> {
                    // Пороговые правила: HostSystem — одна цель (хост), VirtualMachine — все ВМ.
                    val targets: List<Pair<Long?, String>> = when (rule.entityType) {
                        EntityTypes.VIRTUAL_MACHINE -> vms.map { it.id to it.morId }
                        EntityTypes.HOST_SYSTEM -> if (hostMor != null) listOf(hostEntityId to hostMor) else emptyList()
                        else -> emptyList()
                    }
                    for ((entityId, morId) in targets) {
                        val last = db.metricSampleDao().lastValue(hostId, rule.entityType, morId, rule.metricKey)
                            ?: continue
                        val satisfied = if (rule.durationSec <= 0) {
                            AlertMath.compare(last, rule.comparator, rule.threshold)
                        } else {
                            val metricId = db.metricDefDao().findId(hostId, rule.entityType, rule.metricKey)
                            val samples: List<SamplePoint> = if (metricId != null && entityId != null) {
                                db.metricSampleDao().rangeRaw(metricId, entityId, now - rule.durationSec * 1000L, now)
                            } else {
                                emptyList()
                            }
                            AlertMath.durationSatisfied(samples, rule.comparator, rule.threshold, now, rule.durationSec)
                        }
                        handleThreshold(
                            rule = rule,
                            hostId = hostId,
                            entityId = entityId,
                            satisfied = satisfied,
                            value = last,
                            now = now,
                            created = created,
                            resolved = resolved,
                        )
                    }
                }
            }
        }
        return Evaluation(
            created = created,
            resolved = resolved,
            active = db.alertEventDao().active(hostId),
        )
    }

    private suspend fun handleThreshold(
        rule: AlertRuleEntity,
        hostId: String,
        entityId: Long?,
        satisfied: Boolean,
        value: Double,
        now: Long,
        created: MutableList<AlertEventEntity>,
        resolved: MutableList<AlertEventEntity>,
    ) {
        val active = db.alertEventDao().activeFor(rule.id, entityId)
        if (satisfied) {
            if (active == null) {
                val row = AlertEventEntity(
                    ruleId = rule.id,
                    hostId = hostId,
                    entityId = entityId,
                    startedAt = now,
                    resolvedAt = null,
                    peakValue = value,
                    state = AlertMath.STATE_ACTIVE,
                    notified = 0,
                )
                val id = db.alertEventDao().insert(row)
                created.add(row.copy(id = id))
            } else {
                val peak = AlertMath.peakValue(active.peakValue, value, rule.comparator)
                if (peak != active.peakValue) db.alertEventDao().updatePeak(active.id, peak)
            }
        } else if (active != null) {
            db.alertEventDao().resolve(active.id, AlertMath.STATE_RESOLVED, now, active.peakValue)
            resolved.add(active.copy(state = AlertMath.STATE_RESOLVED, resolvedAt = now))
        }
    }

    /** Правила хоста (включая глобальные) и история срабатываний для UI. */
    suspend fun rules(hostId: String): List<AlertRuleEntity> = db.alertRuleDao().forHost(hostId)

    suspend fun events(hostId: String, limit: Int = 200): List<AlertEventEntity> =
        db.alertEventDao().recent(hostId, limit)

    suspend fun active(hostId: String): List<AlertEventEntity> = db.alertEventDao().active(hostId)

    suspend fun addRule(
        hostId: String,
        entityType: String,
        metricKey: String,
        comparator: String,
        threshold: Double,
        durationSec: Int,
        severity: String,
    ): Long {
        val now = clock()
        val metric = metricKey.trim()
        require(metric.isNotEmpty()) { "metricKey is empty" }
        require(!metric.startsWith("__")) { "system rules cannot be added manually" }
        val dur = durationSec.coerceIn(0, 86_400)
        return db.alertRuleDao().insert(
            AlertRuleEntity(
                hostId = hostId,
                entityType = entityType,
                metricKey = metric,
                comparator = AlertMath.normalizeComparator(comparator),
                threshold = threshold,
                durationSec = dur,
                severity = severity.lowercase().takeIf { it in AlertMath.SEVERITIES } ?: "warning",
                enabled = 1,
                createdAt = now,
            ),
        )
    }

    suspend fun setRuleEnabled(ruleId: Long, enabled: Boolean) {
        val rule = db.alertRuleDao().getById(ruleId) ?: return
        db.alertRuleDao().update(rule.copy(enabled = if (enabled) 1 else 0))
    }

    suspend fun deleteRule(ruleId: Long) {
        db.alertRuleDao().deleteById(ruleId)
    }
}
