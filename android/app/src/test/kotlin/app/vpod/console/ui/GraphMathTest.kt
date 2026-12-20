package app.vpod.console.ui

import app.vpod.console.R
import app.vpod.console.data.db.SamplePoint
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * JVM-тесты чистых функций этапа 6 (GraphMath): разрывы и сегменты серии,
 * границы оси Y, ближайшая точка, выбор точки по координате касания,
 * форматирование значений и времени, порядок и подписи метрик.
 */
class GraphMathTest {

    private fun pt(ts: Long, value: Double = 1.0) = SamplePoint(ts, value)

    // ----------------------------------------------------- разрывы и сегменты

    @Test
    fun segments_emptyAndSinglePoint() {
        assertTrue(GraphMath.segments(emptyList(), "raw").isEmpty())
        val one = listOf(pt(0L))
        val segs = GraphMath.segments(one, "raw")
        assertEquals(1, segs.size)
        assertEquals(one, segs[0])
    }

    @Test
    fun segments_splitOnGapAndKeepDenseSeriesTogether() {
        // Шаг 60 с, затем пропуск 8 минут — разрыв.
        val dense = (0 until 10).map { pt(it * 60_000L) }
        assertEquals(1, GraphMath.segments(dense, "raw").size)

        val withGap = listOf(
            pt(0L), pt(60_000L), pt(120_000L),
            pt(600_000L), pt(660_000L),
        )
        val segs = GraphMath.segments(withGap, "raw")
        assertEquals(2, segs.size)
        assertEquals(listOf(0L, 60_000L, 120_000L), segs[0].map { it.ts })
        assertEquals(listOf(600_000L, 660_000L), segs[1].map { it.ts })
    }

    @Test
    fun segments_gapAtTheVeryEndStartsNewSegment() {
        // Три плотные точки задают медианный шаг 60 с, затем пропуск 6 минут.
        val points = listOf(pt(0L), pt(60_000L), pt(120_000L), pt(480_000L))
        val segs = GraphMath.segments(points, "raw")
        assertEquals(2, segs.size)
        assertEquals(listOf(0L, 60_000L, 120_000L), segs[0].map { it.ts })
        assertEquals(1, segs[1].size)
        assertEquals(480_000L, segs[1][0].ts)
    }

    @Test
    fun gapThresholdMs_usesMaxOfMedianAndExpected() {
        // Пустая серия — 1.5 × ожидаемого шага разрешения.
        assertEquals(90_000L, GraphMath.gapThresholdMs(emptyList(), "raw"))
        assertEquals(450_000L, GraphMath.gapThresholdMs(emptyList(), "5m"))
        assertEquals(5_400_000L, GraphMath.gapThresholdMs(emptyList(), "1h"))
        // Медиана 60 с, ожидаемый шаг 5m (300 с) больше — порог 450 с.
        val raw = listOf(pt(0L), pt(60_000L), pt(120_000L))
        assertEquals(450_000L, GraphMath.gapThresholdMs(raw, "5m"))
        assertEquals(90_000L, GraphMath.gapThresholdMs(raw, "raw"))
        // Медиана 120 с больше ожидаемого шага raw (60 с) — порог 180 с.
        val slow = listOf(pt(0L), pt(120_000L), pt(240_000L))
        assertEquals(180_000L, GraphMath.gapThresholdMs(slow, "raw"))
    }

    // ----------------------------------------------------------- ось Y

    @Test
    fun yBounds_emptyAndInvalid() {
        assertNull(GraphMath.yBounds(emptyList(), false))
        assertNull(GraphMath.yBounds(listOf(Double.NaN), false))
        assertNull(GraphMath.yBounds(listOf(1.0, Double.POSITIVE_INFINITY), false))
    }

    @Test
    fun yBounds_flatSeriesGetsWindowAroundValue() {
        val pct = GraphMath.yBounds(listOf(50.0, 50.0), true)!!
        assertTrue(pct.min < 50.0 && pct.max > 50.0)
        assertTrue(pct.min >= 0.0 && pct.max <= 100.0)

        // Плоский ноль в процентах: окно не схлопывается и не уходит ниже нуля.
        val zero = GraphMath.yBounds(listOf(0.0), true)!!
        assertEquals(0.0, zero.min, 1e-9)
        assertTrue(zero.max > 0.0 && zero.max <= 100.0)

        val raw = GraphMath.yBounds(listOf(10.0), false)!!
        assertEquals(9.0, raw.min, 1e-9)
        assertEquals(11.0, raw.max, 1e-9)
    }

    @Test
    fun yBounds_percentClampedTo0And100() {
        val wide = GraphMath.yBounds(listOf(2.0, 98.0), true)!!
        assertEquals(0.0, wide.min, 1e-9)
        assertEquals(100.0, wide.max, 1e-9)

        val mid = GraphMath.yBounds(listOf(40.0, 60.0), true)!!
        assertEquals(38.0, mid.min, 1e-9)
        assertEquals(62.0, mid.max, 1e-9)
    }

    @Test
    fun yBounds_nonPercentPositiveDoesNotGoBelowZero() {
        // Отступ 10 % от размаха: [1, 2] → 0.9..2.1.
        val b = GraphMath.yBounds(listOf(1.0, 2.0), false)!!
        assertEquals(0.9, b.min, 1e-9)
        assertEquals(2.1, b.max, 1e-9)
        // Нижний отступ у нуля обрезается: [0, 1] → 0..1.1.
        val z = GraphMath.yBounds(listOf(0.0, 1.0), false)!!
        assertEquals(0.0, z.min, 1e-9)
        assertEquals(1.1, z.max, 1e-9)
    }

    @Test
    fun yBounds_fractionScalesAndClamps() {
        val b = YBounds(0.0, 100.0)
        assertEquals(0.5f, b.fraction(50.0), 1e-6f)
        assertEquals(0f, b.fraction(-10.0), 0f)
        assertEquals(1f, b.fraction(200.0), 0f)
        assertEquals(100.0, b.span, 1e-9)
    }

    // ----------------------------------------------------- ближайшая точка

    @Test
    fun nearestPointIndex_picksClosestWithinWindow() {
        val points = listOf(pt(0L), pt(60_000L), pt(120_000L), pt(180_000L))
        // Ближе к 120 с (20 с), чем к 60 с (40 с).
        assertEquals(2, GraphMath.nearestPointIndex(points, 100_000L, 0L, 180_000L))
        // Точное совпадение.
        assertEquals(1, GraphMath.nearestPointIndex(points, 60_000L, 0L, 180_000L))
        // Точки вне окна не рассматриваются.
        assertEquals(2, GraphMath.nearestPointIndex(points, 70_000L, 120_000L, 180_000L))
        // В окне нет точек / пустой список.
        assertNull(GraphMath.nearestPointIndex(points, 70_000L, 190_000L, 200_000L))
        assertNull(GraphMath.nearestPointIndex(emptyList(), 0L, 0L, 100L))
    }

    // -------------------------------------------- выбор точки по координате

    @Test
    fun plotFraction_mapsXToPlotAreaAndClamps() {
        // Полотно начинается с отступа 64 px и имеет ширину 300 px.
        assertEquals(0f, GraphMath.plotFraction(64f, 64f, 300f), 1e-6f)
        assertEquals(0.5f, GraphMath.plotFraction(214f, 64f, 300f), 1e-6f)
        assertEquals(1f, GraphMath.plotFraction(364f, 64f, 300f), 1e-6f)
        // Нажатие левее/правее области построения зажимается в 0..1.
        assertEquals(0f, GraphMath.plotFraction(10f, 64f, 300f), 1e-6f)
        assertEquals(1f, GraphMath.plotFraction(500f, 64f, 300f), 1e-6f)
        // Невалидные значения не приводят к NaN.
        assertEquals(0f, GraphMath.plotFraction(Float.NaN, 64f, 300f), 1e-6f)
        assertEquals(0f, GraphMath.plotFraction(100f, 64f, 0f), 1e-6f)
        assertEquals(0f, GraphMath.plotFraction(100f, Float.NaN, 300f), 1e-6f)
        // Смещение на 20 px вправо от левого края — это уже ~0.067, а не 20/ширина всего Canvas.
        assertEquals(0.0667f, GraphMath.plotFraction(84f, 64f, 300f), 1e-3f)
    }

    @Test
    fun timeAtFraction_interpolatesAndClamps() {
        assertEquals(1_000L, GraphMath.timeAtFraction(1_000L, 2_000L, 0f))
        assertEquals(1_500L, GraphMath.timeAtFraction(1_000L, 2_000L, 0.5f))
        assertEquals(2_000L, GraphMath.timeAtFraction(1_000L, 2_000L, 1f))
        assertEquals(1_000L, GraphMath.timeAtFraction(1_000L, 2_000L, -1f))
        assertEquals(2_000L, GraphMath.timeAtFraction(1_000L, 2_000L, 2f))
        assertEquals(1_000L, GraphMath.timeAtFraction(1_000L, 2_000L, Float.NaN))
        // Нулевое или инвертированное окно — возвращается начало.
        assertEquals(1_000L, GraphMath.timeAtFraction(1_000L, 1_000L, 0.5f))
        assertEquals(2_000L, GraphMath.timeAtFraction(2_000L, 1_000L, 0.5f))
    }

    @Test
    fun nearestPointIndexAtFraction_accountsForPlotOffset() {
        val points = listOf(pt(0L), pt(60_000L), pt(120_000L), pt(180_000L))
        // 0.25 окна = 45 с — ближе к точке 60 с.
        assertEquals(1, GraphMath.nearestPointIndexAtFraction(points, 0.25f, 0L, 180_000L))
        // 0.7 окна = 126 с — ближе к точке 120 с.
        assertEquals(2, GraphMath.nearestPointIndexAtFraction(points, 0.7f, 0L, 180_000L))
        // Края окна выбирают первую и последнюю точки.
        assertEquals(0, GraphMath.nearestPointIndexAtFraction(points, 0f, 0L, 180_000L))
        assertEquals(3, GraphMath.nearestPointIndexAtFraction(points, 1f, 0L, 180_000L))
        // Невалидная доля трактуется как начало окна.
        assertEquals(0, GraphMath.nearestPointIndexAtFraction(points, Float.NaN, 0L, 180_000L))
        // Пустой список и вырожденное окно — null.
        assertNull(GraphMath.nearestPointIndexAtFraction(emptyList(), 0.5f, 0L, 180_000L))
        assertNull(GraphMath.nearestPointIndexAtFraction(points, 0.5f, 180_000L, 180_000L))
        // Окно без точек — null.
        assertNull(GraphMath.nearestPointIndexAtFraction(points, 0.5f, 1_000_000L, 2_000_000L))
    }

    // ------------------------------------------------- форматирование

    @Test
    fun formatValue_percentAndRates() {
        assertEquals("12.3%", GraphMath.formatValue(12.34, "pct"))
        // Исходное имя единицы счётчика из metric_def тоже понимается как проценты.
        assertEquals("12.3%", GraphMath.formatValue(12.34, "percent"))
        assertEquals("—", GraphMath.formatValue(Double.NaN, "pct"))
        assertEquals("—", GraphMath.formatValue(Double.NEGATIVE_INFINITY, "pct"))
        // kiloBytesPerSecond: 2.0 → 2048 B/s → «2.0 KB/s».
        assertEquals("2.0 KB/s", GraphMath.formatValue(2.0, "kbps"))
        assertEquals("1.0 MB/s", GraphMath.formatValue(1.0, "mbps"))
        assertEquals("512 B/s", GraphMath.formatValue(512.0, "bps"))
    }

    @Test
    fun formatValue_otherUnits() {
        assertEquals("1.3 ms", GraphMath.formatValue(1.26, "ms"))
        assertEquals("500 us", GraphMath.formatValue(500.0, "us"))
        assertEquals("2400 MHz", GraphMath.formatValue(2400.4, "mhz"))
        assertEquals("1 kHz", GraphMath.formatValue(1.0, "khz"))
        assertEquals("60 Hz", GraphMath.formatValue(60.0, "hz"))
        assertEquals("1.5 MB", GraphMath.formatValue(1.5, "mb"))
        assertEquals("2.0 KB", GraphMath.formatValue(2.0, "kb"))
        assertEquals("2.0 KB", GraphMath.formatValue(2048.0, "bytes"))
        assertEquals("12.5 W", GraphMath.formatValue(12.5, "w"))
        assertEquals("45.0 °C", GraphMath.formatValue(45.0, "c"))
        assertEquals("1.50 A", GraphMath.formatValue(1.5, "a"))
        assertEquals("12.00 V", GraphMath.formatValue(12.0, "v"))
        assertEquals("3000 rpm", GraphMath.formatValue(3000.0, "rpm"))
        assertEquals("2.5 J", GraphMath.formatValue(2.5, "j"))
        assertEquals("4", GraphMath.formatValue(3.6, "count"))
        assertEquals("1.50", GraphMath.formatValue(1.5, "unknown"))
    }

    @Test
    fun formatSeconds_compactUnits() {
        assertEquals("45s", GraphMath.formatValue(45.0, "s"))
        assertEquals("45m 12s", GraphMath.formatSeconds(2712.0))
        assertEquals("3h 12m", GraphMath.formatSeconds(3 * 3600.0 + 12 * 60.0))
        assertEquals("58d 21h", GraphMath.formatSeconds(58 * 86_400.0 + 21 * 3600.0))
        assertEquals("1d 0h", GraphMath.formatSeconds(86_400.0))
        assertEquals("—", GraphMath.formatSeconds(-1.0))
        assertEquals("—", GraphMath.formatSeconds(Double.NaN))
    }

    @Test
    fun formatAxisValue_adaptsPercentPrecisionToSpan() {
        // Узкий размах RAM (0.09 %) — два знака, подписи различимы.
        assertEquals("80.81%", GraphMath.formatAxisValue(80.812, "pct", 0.09))
        assertEquals("80.78%", GraphMath.formatAxisValue(80.781, "percent", 0.09))
        // Размах CPU 1.4 % — один знак.
        assertEquals("3.4%", GraphMath.formatAxisValue(3.4, "pct", 1.4))
        // Широкая шкала 0..100 — целые проценты.
        assertEquals("75%", GraphMath.formatAxisValue(75.0, "pct", 100.0))
        // Не проценты — обычное форматирование значения.
        assertEquals("2.0 KB/s", GraphMath.formatAxisValue(2.0, "kbps", 10.0))
        assertEquals("—", GraphMath.formatAxisValue(Double.NaN, "pct", 1.0))
    }

    @Test
    fun formatTime_formatsDependOnRange() {
        val ts = 1_700_000_000_000L
        val axisHour = GraphMath.formatAxisTime(ts, 3_600_000L)
        assertTrue(axisHour, Regex("^\\d{2}:\\d{2}$").matches(axisHour))
        val axisShort = GraphMath.formatAxisTime(ts, 5 * 60_000L)
        assertTrue(axisShort, Regex("^\\d{2}:\\d{2}:\\d{2}$").matches(axisShort))
        // Суточное окно: дата + время, иначе края дают одинаковые «HH:mm».
        val axisDay = GraphMath.formatAxisTime(ts, 24 * 3_600_000L)
        assertTrue(axisDay, Regex("^\\d{2}\\.\\d{2} \\d{2}:\\d{2}$").matches(axisDay))
        val axisMonth = GraphMath.formatAxisTime(ts, 30 * 86_400_000L)
        assertTrue(axisMonth, Regex("^\\d{2}\\.\\d{2}$").matches(axisMonth))

        val pointHour = GraphMath.formatPointTime(ts, 3_600_000L)
        assertTrue(pointHour, Regex("^\\d{2}\\.\\d{2} \\d{2}:\\d{2}:\\d{2}$").matches(pointHour))
        val pointWeek = GraphMath.formatPointTime(ts, 7 * 86_400_000L)
        assertTrue(pointWeek, Regex("^\\d{2}\\.\\d{2} \\d{2}:\\d{2}$").matches(pointWeek))
    }

    // -------------------------------------------------- метрики и GraphUi

    @Test
    fun orderMetricKeys_preferredFirstThenAlphabetical() {
        val ordered = GraphMath.orderMetricKeys(
            listOf("z.custom", "mem.usage.average", "a.custom", "cpu.usage.average", "sys.uptime.latest"),
        )
        assertEquals(
            listOf(
                "cpu.usage.average",
                "mem.usage.average",
                "a.custom",
                "z.custom",
            ),
            ordered,
        )
        assertTrue(GraphMath.orderMetricKeys(emptyList()).isEmpty())
    }

    @Test
    fun orderMetricKeys_hidesCapacityAndRxTxCounters() {
        // Этап 15: capacity-метрики скрыты, rx/tx объединены в одну метрику «Network».
        val ordered = GraphMath.orderMetricKeys(
            listOf(
                "cpu.capacity.usage.average",
                "mem.capacity.usage.average",
                "cpu.usage.average",
                "disk.usage.average",
                "sys.uptime.latest",
            ),
        )
        assertEquals(listOf("cpu.usage.average", "disk.usage.average"), ordered)

        // Только rx/tx сети: добавляется одна объединённая метрика net.usage.average.
        val netOnly = GraphMath.orderMetricKeys(listOf("net.received.average", "net.transmitted.average"))
        assertEquals(listOf(GraphMath.NETWORK_METRIC_KEY), netOnly)

        // rx/tx вместе с net.usage.average — без дублирования.
        val withNet = GraphMath.orderMetricKeys(
            listOf("net.received.average", "net.transmitted.average", GraphMath.NETWORK_METRIC_KEY),
        )
        assertEquals(listOf(GraphMath.NETWORK_METRIC_KEY), withNet)

        // Все скрытые счётчики перечислены в HIDDEN_METRICS.
        assertTrue(GraphMath.HIDDEN_METRICS.containsAll(
            listOf(
                "cpu.capacity.usage.average",
                "mem.capacity.usage.average",
                "net.received.average",
                "net.transmitted.average",
                "sys.uptime.latest",
            ),
        ))
    }

    @Test
    fun metricLabelRes_knownAndUnknownKeys() {
        assertEquals(R.string.metric_cpu, GraphMath.metricLabelRes("cpu.usage.average"))
        assertEquals(R.string.metric_ram, GraphMath.metricLabelRes("mem.usage.average"))
        assertEquals(R.string.metric_net, GraphMath.metricLabelRes("net.usage.average"))
        assertEquals(R.string.metric_disk, GraphMath.metricLabelRes("disk.usage.average"))
        assertEquals(R.string.metric_disk_latency, GraphMath.metricLabelRes("disk.maxTotalLatency.latest"))
        assertNull(GraphMath.metricLabelRes("custom.metric"))
        // Этап 15: скрытые счётчики (capacity, rx/tx, uptime) подписей не имеют.
        assertNull(GraphMath.metricLabelRes("sys.uptime.latest"))
        assertNull(GraphMath.metricLabelRes("cpu.capacity.usage.average"))
        assertNull(GraphMath.metricLabelRes("mem.capacity.usage.average"))
        assertNull(GraphMath.metricLabelRes("net.received.average"))
        assertNull(GraphMath.metricLabelRes("net.transmitted.average"))
        // Все ключевые метрики имеют человекочитаемую подпись.
        GraphMath.PREFERRED_METRICS.forEach { assertNotNull(it, GraphMath.metricLabelRes(it)) }
    }

    @Test
    fun isPercent_onlyPctUnit() {
        assertTrue(GraphMath.isPercent("pct"))
        assertTrue(GraphMath.isPercent("percent"))
        assertFalse(GraphMath.isPercent("kbps"))
        assertFalse(GraphMath.isPercent(""))
    }

    @Test
    fun graphUi_defaultsAndRanges() {
        val points = listOf(pt(1_000L), pt(1_500L), pt(2_000L))
        val g = GraphUi(hostId = "h", found = true, fromMs = 1_000L, toMs = 2_000L, points = points)
        assertEquals("", g.entityType)
        assertEquals("", g.entityMorId)
        assertNull(g.selectedTs)
        assertEquals(points, g.points)
        // Этап 15: раздельные серии сети для совмещённого графика «Network».
        assertTrue(g.rxPoints.isEmpty())
        assertTrue(g.txPoints.isEmpty())
        assertEquals(GraphRange.HOUR, g.range)
        assertEquals("", g.resolution)
        assertEquals(0, g.rawPoints)
        assertFalse(g.hasGaps)

        // Выделение хранится по метке времени точки.
        val selected = g.copy(selectedTs = 1_500L)
        assertEquals(1_500L, selected.points.firstOrNull { it.ts == selected.selectedTs }?.ts)

        // Диапазоны: 1 ч / 24 ч / 7 дн / 30 дн.
        assertEquals(3_600_000L, GraphRange.HOUR.durationMs)
        assertEquals(24 * 3_600_000L, GraphRange.DAY.durationMs)
        assertEquals(7 * 24 * 3_600_000L, GraphRange.WEEK.durationMs)
        assertEquals(30 * 24 * 3_600_000L, GraphRange.MONTH.durationMs)
        assertEquals(listOf(GraphRange.HOUR, GraphRange.DAY, GraphRange.WEEK, GraphRange.MONTH), GraphRange.entries)
    }
}
