package app.vpod.console.data

import app.vpod.console.data.db.SamplePoint
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** JVM-тесты чистой политики этапа 3 (Приложение Е): backoff, свежесть, выборка, ретеншен. */
class MonitorPolicyTest {

    // ------------------------------------------------------------- backoff

    @Test
    fun backoffStepsFollowSpecAndCapAt30Minutes() {
        assertEquals(60_000L, MonitorPolicy.backoffMs(1))
        assertEquals(120_000L, MonitorPolicy.backoffMs(2))
        assertEquals(300_000L, MonitorPolicy.backoffMs(3))
        assertEquals(600_000L, MonitorPolicy.backoffMs(4))
        assertEquals(1_200_000L, MonitorPolicy.backoffMs(5))
        assertEquals(1_800_000L, MonitorPolicy.backoffMs(6))
        assertEquals(1_800_000L, MonitorPolicy.backoffMs(7))
        assertEquals(1_800_000L, MonitorPolicy.backoffMs(100))
        // failCount <= 0 трактуется как первая ступень.
        assertEquals(60_000L, MonitorPolicy.backoffMs(0))
    }

    // ------------------------------------------------------------- свежесть

    @Test
    fun staleAfterThreePollIntervals() {
        val now = 10_000_000L
        assertTrue(MonitorPolicy.isStale(now, null, 60))
        // ровно 3 × 60 с — ещё не устарело, на 1 мс больше — устарело.
        assertFalse(MonitorPolicy.isStale(now, now - 180_000L, 60))
        assertTrue(MonitorPolicy.isStale(now, now - 180_001L, 60))
        // интервал 20 с (быстрый опрос при открытом экране).
        assertFalse(MonitorPolicy.isStale(now, now - 60_000L, 20))
        assertTrue(MonitorPolicy.isStale(now, now - 60_001L, 20))
        // защита от нулевого интервала.
        assertFalse(MonitorPolicy.isStale(now, now - 3_000L, 0))
        assertTrue(MonitorPolicy.isStale(now, now - 3_001L, 0))
    }

    // ------------------------------------------------------------- выборка

    @Test
    fun resolutionChosenByRange() {
        val hour = MonitorPolicy.HOUR_MS
        val day = MonitorPolicy.DAY_MS
        assertEquals(MonitorPolicy.Resolution.RAW, MonitorPolicy.chooseResolution(hour))
        assertEquals(MonitorPolicy.Resolution.RAW, MonitorPolicy.chooseResolution(6 * hour))
        assertEquals(MonitorPolicy.Resolution.FIVE_MIN, MonitorPolicy.chooseResolution(6 * hour + 1))
        assertEquals(MonitorPolicy.Resolution.FIVE_MIN, MonitorPolicy.chooseResolution(14 * day))
        assertEquals(MonitorPolicy.Resolution.ONE_HOUR, MonitorPolicy.chooseResolution(14 * day + 1))
        assertEquals("raw", MonitorPolicy.Resolution.RAW.wire)
        assertEquals("5m", MonitorPolicy.Resolution.FIVE_MIN.wire)
        assertEquals("1h", MonitorPolicy.Resolution.ONE_HOUR.wire)
        assertEquals(60_000L, MonitorPolicy.expectedStepMs(MonitorPolicy.Resolution.RAW))
        assertEquals(300_000L, MonitorPolicy.expectedStepMs(MonitorPolicy.Resolution.FIVE_MIN))
        assertEquals(3_600_000L, MonitorPolicy.expectedStepMs(MonitorPolicy.Resolution.ONE_HOUR))
    }

    @Test
    fun retentionCutoffsDefaultAndCustom() {
        val now = 1_000L * MonitorPolicy.DAY_MS
        val c = MonitorPolicy.retentionCutoffs(now)
        assertEquals(now - 48 * MonitorPolicy.HOUR_MS, c.rawBefore)
        assertEquals(now - 30 * MonitorPolicy.DAY_MS, c.rollup5mBefore)
        assertEquals(now - 365 * MonitorPolicy.DAY_MS, c.rollup1hBefore)
        assertEquals(now - 30 * MonitorPolicy.DAY_MS, c.eventBefore)
        assertEquals(now - 30 * MonitorPolicy.DAY_MS, c.taskBefore)
        assertEquals(now - 90 * MonitorPolicy.DAY_MS, c.auditBefore)
        assertEquals(now - 7 * MonitorPolicy.DAY_MS, c.rawPayloadBefore)

        val custom = RetentionConfig(
            rawHours = 12,
            rollup5mDays = 7,
            rollup1hDays = 90,
            eventDays = 10,
            taskDays = 11,
            auditDays = 20,
            rawPayloadDays = 2,
            dbSizeLimitBytes = 100L * 1024 * 1024,
        )
        val cc = MonitorPolicy.retentionCutoffs(now, custom)
        assertEquals(now - 12 * MonitorPolicy.HOUR_MS, cc.rawBefore)
        assertEquals(now - 7 * MonitorPolicy.DAY_MS, cc.rollup5mBefore)
        assertEquals(now - 90 * MonitorPolicy.DAY_MS, cc.rollup1hBefore)
        assertEquals(now - 10 * MonitorPolicy.DAY_MS, cc.eventBefore)
        assertEquals(now - 11 * MonitorPolicy.DAY_MS, cc.taskBefore)
        assertEquals(now - 20 * MonitorPolicy.DAY_MS, cc.auditBefore)
        assertEquals(now - 2 * MonitorPolicy.DAY_MS, cc.rawPayloadBefore)
    }

    // ------------------------------------------------------------- aggregate

    @Test
    fun aggregateKeepsShortSeriesAsIs() {
        val pts = listOf(SamplePoint(0, 1.0), SamplePoint(60_000, 2.0), SamplePoint(120_000, 3.0))
        assertEquals(pts, MonitorPolicy.aggregate(pts, 0, 180_000, maxPoints = 400))
        assertEquals(pts, MonitorPolicy.aggregate(pts, 0, 180_000, maxPoints = 3))
        assertTrue(MonitorPolicy.aggregate(emptyList(), 0, 1000).isEmpty())
        assertTrue(MonitorPolicy.aggregate(pts, 0, 1000, maxPoints = 0).isEmpty())
    }

    @Test
    fun aggregateBucketsAverages() {
        // 6 точек, диапазон 6 единиц, maxPoints=2 -> бакет = ceil(6/2) = 3.
        val pts = (0 until 6).map { SamplePoint(it.toLong(), it.toDouble()) }
        val out = MonitorPolicy.aggregate(pts, 0, 6, maxPoints = 2)
        assertEquals(2, out.size)
        // бакет 0: точки 0,1,2 -> avg 1.0, ts первой точки 0.
        assertEquals(0L, out[0].ts)
        assertEquals(1.0, out[0].value, 1e-9)
        // бакет 1: точки 3,4,5 -> avg 4.0, ts первой точки 3.
        assertEquals(3L, out[1].ts)
        assertEquals(4.0, out[1].value, 1e-9)
    }

    @Test
    fun aggregateNeverExceedsMaxPoints() {
        val n = 10_000
        val from = 0L
        val to = n * 1_000L
        val pts = (0 until n).map { SamplePoint(it * 1_000L, (it % 100).toDouble()) }
        val out = MonitorPolicy.aggregate(pts, from, to, maxPoints = 400)
        assertTrue("точек ${out.size}", out.size <= 400)
        assertTrue(out.size >= 350)
        // Сумма средних × размер бакета примерно равна сумме исходных значений:
        // проверяем среднее всего ряда.
        val avgAll = pts.sumOf { it.value } / pts.size
        val avgOut = out.sumOf { it.value } / out.size
        assertEquals(avgAll, avgOut, 1.0)
        // ts строго возрастают.
        for (i in 1 until out.size) assertTrue(out[i].ts > out[i - 1].ts)
    }

    // ------------------------------------------------------------- hasGaps

    @Test
    fun gapsDetectedForEmptyAndIrregularSeries() {
        val hour = MonitorPolicy.HOUR_MS
        // Пустой ряд — всегда пропуск.
        assertTrue(MonitorPolicy.hasGaps(emptyList(), MonitorPolicy.Resolution.RAW, 0, hour))

        // Ровный ряд 5m: 12 точек по 5 минут (час) — без пропусков.
        val even5m = (0 until 12).map { SamplePoint(it * 300_000L, 1.0) }
        assertFalse(
            MonitorPolicy.hasGaps(even5m, MonitorPolicy.Resolution.FIVE_MIN, 0, 12 * 300_000L),
        )
        // Пропуск ровно одного 5-минутного бакета (delta = 2 × expected) — есть пропуск.
        val gap5m = even5m.filterIndexed { i, _ -> i != 6 }
        assertTrue(
            MonitorPolicy.hasGaps(gap5m, MonitorPolicy.Resolution.FIVE_MIN, 0, 12 * 300_000L),
        )
        // Пропуск в начале диапазона.
        assertTrue(
            MonitorPolicy.hasGaps(
                even5m.drop(4),
                MonitorPolicy.Resolution.FIVE_MIN,
                0,
                12 * 300_000L,
            ),
        )
        // Пропуск в конце диапазона.
        assertTrue(
            MonitorPolicy.hasGaps(
                even5m.take(4),
                MonitorPolicy.Resolution.FIVE_MIN,
                0,
                12 * 300_000L,
            ),
        )

        // Ровный raw-ряд с шагом 20 с (реальный интервал сбора) — без пропусков.
        val raw = (0 until 60).map { SamplePoint(it * 20_000L, 1.0) }
        assertFalse(
            MonitorPolicy.hasGaps(raw, MonitorPolicy.Resolution.RAW, 0, 59 * 20_000L),
        )
        // Пропуск 5 минут в raw-ряду.
        val rawGap = raw.filterIndexed { i, _ -> i < 10 || i > 25 }
        assertTrue(
            MonitorPolicy.hasGaps(rawGap, MonitorPolicy.Resolution.RAW, 0, 59 * 20_000L),
        )
        // Одна точка на коротком диапазоне — не считаем пропуском.
        assertFalse(
            MonitorPolicy.hasGaps(
                listOf(SamplePoint(0, 1.0)),
                MonitorPolicy.Resolution.RAW,
                0,
                60_000L,
            ),
        )
    }

    // ------------------------------------------------- этап 4: политика сбора

    @Test
    fun intervalsFollowSpec() {
        assertEquals(60, MonitorPolicy.DEFAULT_POLL_INTERVAL_SEC)
        assertEquals(20, MonitorPolicy.FAST_POLL_INTERVAL_SEC)
        assertEquals(20_000L, MonitorPolicy.fastTickIntervalMs())
        assertEquals(60_000L, MonitorPolicy.FAST_PERF_WINDOW_MS)
        assertEquals(
            listOf(
                "cpu.usage.average",
                "mem.usage.average",
                "net.usage.average",
                "net.received.average",
                "net.transmitted.average",
            ),
            MonitorPolicy.FAST_COUNTERS,
        )
    }

    @Test
    fun inventoryDueEveryFiveMinutes() {
        val now = 10_000_000L
        assertTrue("первый инвентарь", MonitorPolicy.isInventoryDue(now, null))
        assertTrue("ровно 5 минут", MonitorPolicy.isInventoryDue(now, now - 300_000L))
        assertFalse("4:59 — ещё рано", MonitorPolicy.isInventoryDue(now, now - 299_999L))
        assertTrue("давно не было", MonitorPolicy.isInventoryDue(now, now - 3_600_000L))
    }

    @Test
    fun eventsSinceUsesCursorWithOverlapAndFloor() {
        val now = 100 * MonitorPolicy.HOUR_MS
        // Без курсора — последние 24 часа.
        assertEquals(now - 24 * MonitorPolicy.HOUR_MS, MonitorPolicy.eventsSinceMs(now, null))
        assertEquals(now - 24 * MonitorPolicy.HOUR_MS, MonitorPolicy.eventsSinceMs(now, 0L))
        // Свежий курсор: от последнего события минус перекрытие 5 минут.
        val last = now - 10 * 60_000L
        assertEquals(last - 5 * 60_000L, MonitorPolicy.eventsSinceMs(now, last))
        // Курсор старше 24 ч — окно не расширяем дальше 24 ч.
        assertEquals(now - 24 * MonitorPolicy.HOUR_MS, MonitorPolicy.eventsSinceMs(now, now - 30 * MonitorPolicy.HOUR_MS))
    }

    @Test
    fun fastPerfWindowIsLastSixtySeconds() {
        val now = 5_000_000L
        assertEquals(now - 60_000L, MonitorPolicy.fastPerfStartMs(now))
        // Окно 60 с при interval 20 с даёт 3 точки (ts=start, start+20, start+40) + перекрытие.
        val points = listOf(now - 60_000L, now - 40_000L, now - 20_000L)
        assertEquals(3, points.size)
        assertTrue(points.all { it >= MonitorPolicy.fastPerfStartMs(now) && it <= now })
    }
}
