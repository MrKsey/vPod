package app.vpod.console.work

import android.content.Context
import app.vpod.console.R
import app.vpod.console.data.AlertEngine
import app.vpod.console.data.AlertFormat
import app.vpod.console.data.db.AppDatabase
import app.vpod.console.ui.DashboardMath

/**
 * Этап 8: локальная оценка алертов после опроса и уведомления о новых
 * срабатываниях (порог, недоступность хоста, критическое событие).
 * Без push и сервера: уведомления создаются на устройстве.
 */
object AlertNotifier {
    suspend fun process(context: Context, hostId: String, now: Long = System.currentTimeMillis()) {
        val app = context.applicationContext
        val db = AppDatabase.get(app)
        val engine = AlertEngine(db)
        val result = runCatching { engine.evaluate(hostId, now) }.getOrNull() ?: return
        if (result.created.isEmpty()) return
        val host = db.hostDao().get(hostId) ?: return
        val rules = runCatching { db.alertRuleDao().list() }.getOrDefault(emptyList()).associateBy { it.id }
        val names = runCatching { db.entityDao().listAll(hostId) }.getOrDefault(emptyList())
            .associate { it.id to it.name }
        val hostTitle = DashboardMath.hostTitle(host.alias, host.url)
        for (ev in result.created) {
            val rule = rules[ev.ruleId] ?: continue
            val title = app.getString(
                R.string.notif_alert_title,
                AlertFormat.severityLabel(app, rule.severity),
            )
            val text = app.getString(
                R.string.notif_alert_text,
                hostTitle,
                AlertFormat.ruleTitle(app, rule),
                names[ev.entityId] ?: hostTitle,
            )
            VpodNotifications.notifyAlert(app, ev.id.toInt(), title, text)
            runCatching { db.alertEventDao().markNotified(ev.id) }
        }
    }
}
