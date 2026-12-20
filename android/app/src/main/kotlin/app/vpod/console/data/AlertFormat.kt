package app.vpod.console.data

import android.content.Context
import app.vpod.console.R
import app.vpod.console.data.db.AlertRuleEntity

/** Подписи правил и срабатываний алертов для UI и уведомлений (этап 8). */
object AlertFormat {
    fun severityLabel(context: Context, severity: String): String = when (severity.trim().lowercase()) {
        "critical" -> context.getString(R.string.alert_severity_critical)
        "warning" -> context.getString(R.string.alert_severity_warning)
        "info" -> context.getString(R.string.alert_severity_info)
        else -> severity
    }

    fun entityTypeLabel(context: Context, entityType: String): String = when (entityType) {
        EntityTypes.HOST_SYSTEM -> context.getString(R.string.alert_entity_host)
        EntityTypes.VIRTUAL_MACHINE -> context.getString(R.string.alert_entity_vm)
        "Event" -> context.getString(R.string.alert_entity_event)
        else -> entityType
    }

    fun metricLabel(context: Context, metricKey: String): String = when (metricKey) {
        AlertMath.METRIC_HOST_DOWN -> context.getString(R.string.alert_rule_host_down)
        AlertMath.METRIC_EVENT_CRITICAL -> context.getString(R.string.alert_rule_event_critical)
        "cpu.usage.average" -> context.getString(R.string.metric_cpu)
        "mem.usage.average" -> context.getString(R.string.metric_ram)
        "net.usage.average" -> context.getString(R.string.metric_net)
        "disk.usage.average" -> context.getString(R.string.metric_disk)
        "cpu.capacity.usage.average" -> context.getString(R.string.metric_cpu_capacity)
        "mem.capacity.usage.average" -> context.getString(R.string.metric_mem_capacity)
        "disk.maxTotalLatency.latest" -> context.getString(R.string.metric_disk_latency)
        "sys.uptime.latest" -> context.getString(R.string.metric_uptime)
        else -> metricKey
    }

    /** Заголовок правила: для встроенных — название, для пороговых — сущность · метрика условие. */
    fun ruleTitle(context: Context, rule: AlertRuleEntity): String = when (rule.metricKey) {
        AlertMath.METRIC_HOST_DOWN, AlertMath.METRIC_EVENT_CRITICAL -> metricLabel(context, rule.metricKey)
        else -> context.getString(
            R.string.alert_rule_title,
            entityTypeLabel(context, rule.entityType),
            metricLabel(context, rule.metricKey),
            AlertMath.conditionText(rule.comparator, rule.threshold),
        )
    }

    /** Подпись под правилом: важность, длительность, признак встроенного. */
    fun ruleSubtitle(context: Context, rule: AlertRuleEntity): String {
        val parts = ArrayList<String>(3)
        parts += severityLabel(context, rule.severity)
        if (rule.durationSec > 0) parts += context.getString(R.string.alert_rule_duration, rule.durationSec)
        if (AlertMath.isSystemRule(rule)) parts += context.getString(R.string.alert_rule_system)
        return parts.joinToString(" · ")
    }

    fun stateLabel(context: Context, state: String): String = when (state) {
        AlertMath.STATE_ACTIVE -> context.getString(R.string.alert_state_active)
        AlertMath.STATE_RESOLVED -> context.getString(R.string.alert_state_resolved)
        else -> state
    }
}
