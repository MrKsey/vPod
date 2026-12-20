package app.vpod.console.data

import app.vpod.console.data.db.AlertEventEntity
import app.vpod.console.data.db.AlertRuleEntity
import app.vpod.console.data.db.SamplePoint
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Этап 8: чистые функции движка алертов (JVM-тесты). */
class AlertMathTest {

    @Test
    fun normalizeComparator_acceptsSymbolsAndNames() {
        assertEquals("gt", AlertMath.normalizeComparator(">"))
        assertEquals("gt", AlertMath.normalizeComparator("GT"))
        assertEquals("gte", AlertMath.normalizeComparator(">="))
        assertEquals("lt", AlertMath.normalizeComparator("<"))
        assertEquals("lte", AlertMath.normalizeComparator("<="))
        assertEquals("eq", AlertMath.normalizeComparator("=="))
        assertEquals("ne", AlertMath.normalizeComparator("!="))
        assertEquals("gt", AlertMath.normalizeComparator("unknown"))
    }

    @Test
    fun compare_allComparators() {
        assertTrue(AlertMath.compare(86.0, "gt", 85.0))
        assertFalse(AlertMath.compare(85.0, "gt", 85.0))
        assertTrue(AlertMath.compare(85.0, "gte", 85.0))
        assertTrue(AlertMath.compare(9.0, "lt", 10.0))
        assertTrue(AlertMath.compare(10.0, "lte", 10.0))
        assertTrue(AlertMath.compare(1.0, "eq", 1.0))
        assertTrue(AlertMath.compare(2.0, "ne", 1.0))
        assertFalse(AlertMath.compare(Double.NaN, "gt", 1.0))
    }

    @Test
    fun peakValue_maxForGt_minForLt_lastForEq() {
        assertEquals(90.0, AlertMath.peakValue(null, 90.0, "gt")!!, 1e-9)
        assertEquals(95.0, AlertMath.peakValue(90.0, 95.0, "gt")!!, 1e-9)
        assertEquals(90.0, AlertMath.peakValue(90.0, 80.0, "gt")!!, 1e-9)
        assertEquals(4.0, AlertMath.peakValue(5.0, 4.0, "lt")!!, 1e-9)
        assertEquals(5.0, AlertMath.peakValue(5.0, 6.0, "lt")!!, 1e-9)
        assertEquals(7.0, AlertMath.peakValue(5.0, 7.0, "eq")!!, 1e-9)
    }

    @Test
    fun durationSatisfied_requiresFullWindow() {
        val now = 1_000_000L
        // 5 минут данных с шагом 60 с, все выше 80 → окно 300 с закрыто.
        val samples = (0..5).map { i -> SamplePoint(now - (5 - i) * 60_000L, 90.0) }
        assertTrue(AlertMath.durationSatisfied(samples, "gt", 80.0, now, 300))
        // Окно 600 с не закрыто (самая ранняя точка позже начала окна + допуск).
        assertFalse(AlertMath.durationSatisfied(samples, "gt", 80.0, now, 600))
        // Одна точка ниже порога в окне → условие не выполнено.
        val withDip = samples.mapIndexed { i, p -> if (i == 2) p.copy(value = 50.0) else p }
        assertFalse(AlertMath.durationSatisfied(withDip, "gt", 80.0, now, 300))
        // durationSec <= 0 — достаточно последнего значения.
        assertTrue(AlertMath.durationSatisfied(withDip, "gt", 80.0, now, 0))
        assertFalse(AlertMath.durationSatisfied(emptyList(), "gt", 80.0, now, 0))
    }

    @Test
    fun isCriticalEvent_errorOrCriticalOnly() {
        assertTrue(AlertMath.isCriticalEvent("error"))
        assertTrue(AlertMath.isCriticalEvent("CRITICAL"))
        assertFalse(AlertMath.isCriticalEvent("warning"))
        assertFalse(AlertMath.isCriticalEvent("info"))
    }

    @Test
    fun conditionText_formatsOperatorsAndNumbers() {
        assertEquals("> 85", AlertMath.conditionText("gt", 85.0))
        assertEquals("<= 10", AlertMath.conditionText("lte", 10.0))
        assertEquals("= 0.50", AlertMath.conditionText("eq", 0.5))
        assertEquals("!= 1.25", AlertMath.conditionText("ne", 1.25))
    }

    @Test
    fun severityRank_ordersByImportance() {
        assertTrue(AlertMath.severityRank("critical") > AlertMath.severityRank("warning"))
        assertTrue(AlertMath.severityRank("warning") > AlertMath.severityRank("info"))
        assertEquals(0, AlertMath.severityRank("other"))
    }

    @Test
    fun isSystemRule_detectsBuiltInMetrics() {
        assertTrue(AlertMath.isSystemRule(rule(AlertMath.METRIC_HOST_DOWN)))
        assertTrue(AlertMath.isSystemRule(rule(AlertMath.METRIC_EVENT_CRITICAL)))
        assertFalse(AlertMath.isSystemRule(rule("cpu.usage.average")))
    }

    @Test
    fun activeFirst_putsActiveBeforeResolved() {
        val active = event(1, AlertMath.STATE_ACTIVE, 100)
        val resolvedNew = event(2, AlertMath.STATE_RESOLVED, 300)
        val resolvedOld = event(3, AlertMath.STATE_RESOLVED, 200)
        val ordered = AlertMath.activeFirst(listOf(resolvedOld, active, resolvedNew))
        assertEquals(listOf(1L, 2L, 3L), ordered.map { it.id })
    }

    private fun rule(metric: String) = AlertRuleEntity(
        id = 1,
        hostId = "h",
        entityType = EntityTypes.HOST_SYSTEM,
        metricKey = metric,
        comparator = "gt",
        threshold = 1.0,
        durationSec = 0,
        severity = "critical",
        enabled = 1,
        createdAt = 0,
    )

    private fun event(id: Long, state: String, startedAt: Long) = AlertEventEntity(
        id = id,
        ruleId = 1,
        hostId = "h",
        entityId = null,
        startedAt = startedAt,
        resolvedAt = if (state == AlertMath.STATE_RESOLVED) startedAt + 1000 else null,
        peakValue = null,
        state = state,
        notified = 1,
    )
}
