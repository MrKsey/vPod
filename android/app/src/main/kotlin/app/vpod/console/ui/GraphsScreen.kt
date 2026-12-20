package app.vpod.console.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.vpod.console.R
import app.vpod.console.data.db.SamplePoint

/**
 * Этап 6 (раздел 9 ТЗ): графики и история поверх Room — диапазоны
 * 1 ч / 24 ч / 7 дн / 30 дн, выбор метрики, разрывы на пропусках.
 * Этап 7: экран работает и для ВМ (маршрут graphs/{hostId}?metric=...&vm=...).
 * Жесты: касание — ближайшая к пальцу точка, длительное нажатие с
 * перетаскиванием — динамический выбор точки под пальцем (время и значение
 * обновляются на карточке и подсказкой на полотне). Масштабирования нет.
 * Данные читаются только из Room — работает и в офлайн-режиме.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun GraphsScreen(
    state: MainUiState,
    viewModel: MainViewModel,
    hostId: String,
    initialMetric: String,
    vmMor: String = "",
    onBack: () -> Unit,
) {
    LaunchedEffect(hostId, initialMetric, vmMor) {
        viewModel.openGraphs(hostId, initialMetric.ifBlank { null }, vmMor.ifBlank { null })
    }
    val g = state.graph?.takeIf { it.hostId == hostId }
    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Column {
                        Text(stringResource(R.string.graphs_title))
                        if (g != null && g.found && g.title.isNotBlank()) {
                            Text(
                                g.title,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(
                            painterResource(R.drawable.ic_arrow_back),
                            contentDescription = stringResource(R.string.cd_back),
                        )
                    }
                },
                actions = {
                    IconButton(onClick = viewModel::refreshGraphs) {
                        Icon(
                            painterResource(R.drawable.ic_refresh),
                            contentDescription = stringResource(R.string.cd_refresh),
                        )
                    }
                },
            )
        },
    ) { padding ->
        if (g == null) {
            Box(
                modifier = Modifier.fillMaxSize().padding(padding),
                contentAlignment = Alignment.Center,
            ) {
                CircularProgressIndicator()
            }
            return@Scaffold
        }
        if (!g.found) {
            Box(
                modifier = Modifier.fillMaxSize().padding(padding),
                contentAlignment = Alignment.Center,
            ) {
                Text(stringResource(R.string.dashboard_not_found))
            }
            return@Scaffold
        }
        PullToRefreshBox(
            isRefreshing = g.refreshing,
            onRefresh = viewModel::refreshGraphs,
            modifier = Modifier.fillMaxSize().padding(padding),
        ) {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .testTag("graphs_content")
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 16.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                if (!state.online) {
                    OfflineBanner()
                }
                // Диапазон: 1 ч / 24 ч / 7 дн / 30 дн.
                Row(
                    modifier = Modifier.horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    GraphRange.entries.forEach { r ->
                        FilterChip(
                            selected = g.range == r,
                            onClick = { viewModel.selectGraphRange(r) },
                            label = { Text(stringResource(r.labelRes)) },
                            modifier = Modifier.testTag("graph_range_${r.name}"),
                        )
                    }
                }
                // Выбор метрики из собранных metric_def хоста.
                Text(
                    stringResource(R.string.graphs_metric),
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                if (g.metrics.isEmpty()) {
                    Text(
                        stringResource(R.string.graphs_no_metrics),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                } else {
                    Row(
                        modifier = Modifier.horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        g.metrics.forEach { m ->
                            FilterChip(
                                selected = g.metricKey == m.key,
                                onClick = { viewModel.selectGraphMetric(m.key) },
                                label = { Text(metricLabel(m.key)) },
                                modifier = Modifier.testTag("graph_metric_${m.key}"),
                            )
                        }
                    }
                }
                GraphCard(g, viewModel)
                state.error?.let { err ->
                    ErrorCard(err)
                }
                state.infoMessage?.let { message ->
                    Text(message, style = MaterialTheme.typography.bodySmall)
                }
                Spacer(Modifier.height(24.dp))
            }
        }
    }
}

@Composable
private fun metricLabel(key: String): String {
    val res = GraphMath.metricLabelRes(key)
    return if (res != null) stringResource(res) else key
}

/** Карточка графика: заголовок, число точек/разрешение/пропуски, легенда сети, полотно, подсказка точки. */
@Composable
private fun GraphCard(g: GraphUi, viewModel: MainViewModel) {
    // Этап 15: для метрики «Network» рисуем две серии (received/transmitted) на одном полотне.
    val dualNet = g.metricKey == GraphMath.NETWORK_METRIC_KEY &&
        (g.rxPoints.isNotEmpty() || g.txPoints.isNotEmpty())
    // RX/TX — килобайты в секунду, а не проценты net.usage.average.
    val unit = if (dualNet) "kbps" else g.unit
    val hasData = g.points.isNotEmpty() || dualNet
    Card(modifier = Modifier.fillMaxWidth()) {
        Column(
            Modifier.padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Column(Modifier.fillMaxWidth()) {
                Text(
                    metricLabel(g.metricKey.ifBlank { "—" }),
                    style = MaterialTheme.typography.titleSmall,
                )
                val gaps = stringResource(
                    if (g.hasGaps) R.string.graphs_gaps else R.string.graphs_no_gaps,
                )
                Text(
                    stringResource(R.string.graphs_points, g.points.size, g.resolution.ifBlank { "—" }) +
                        " · " + gaps,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.testTag("graph_stats"),
                )
                if (dualNet) {
                    val rxLast = DashboardMath.lastValue(g.rxPoints)
                    val txLast = DashboardMath.lastValue(g.txPoints)
                    Row(
                        modifier = Modifier.padding(top = 4.dp),
                        horizontalArrangement = Arrangement.spacedBy(16.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        LegendEntry(
                            color = MaterialTheme.colorScheme.primary,
                            label = stringResource(R.string.graphs_net_received),
                            value = rxLast?.let { GraphMath.formatValue(it, unit) } ?: "—",
                        )
                        LegendEntry(
                            color = MaterialTheme.colorScheme.tertiary,
                            label = stringResource(R.string.graphs_net_transmitted),
                            value = txLast?.let { GraphMath.formatValue(it, unit) } ?: "—",
                        )
                    }
                }
            }
            if (g.loading) {
                LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
            }
            if (!hasData) {
                Box(
                    modifier = Modifier.fillMaxWidth().height(200.dp).testTag("graph_empty"),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        stringResource(R.string.graphs_no_data),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            } else {
                GraphCanvas(g, viewModel)
                g.selectedTs?.let { ts ->
                    if (dualNet) {
                        val rx = GraphMath.nearestPointIndex(g.rxPoints, ts, g.fromMs, g.toMs)
                            ?.let { g.rxPoints[it] }
                        val tx = GraphMath.nearestPointIndex(g.txPoints, ts, g.fromMs, g.toMs)
                            ?.let { g.txPoints[it] }
                        if (rx != null || tx != null) {
                            SelectedPointCard(
                                time = GraphMath.formatPointTime(ts, g.toMs - g.fromMs),
                                valueLine = stringResource(
                                    R.string.graphs_net_selected,
                                    rx?.let { GraphMath.formatValue(it.value, unit) } ?: "—",
                                    tx?.let { GraphMath.formatValue(it.value, unit) } ?: "—",
                                ),
                            )
                        }
                    } else {
                        val p = g.points.firstOrNull { it.ts == ts }
                        if (p != null) {
                            SelectedPointCard(
                                time = GraphMath.formatPointTime(p.ts, g.toMs - g.fromMs),
                                valueLine = stringResource(
                                    R.string.graphs_point_value,
                                    GraphMath.formatValue(p.value, unit),
                                ),
                            )
                        }
                    }
                }
                Text(
                    stringResource(R.string.graphs_touch_hint),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

/** Легенда серии: цветной маркер, подпись и последнее значение. */
@Composable
private fun LegendEntry(color: Color, label: String, value: String) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(10.dp).clip(CircleShape).background(color))
        Spacer(Modifier.width(4.dp))
        Text(
            "$label $value",
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

/** Карточка выбранной точки: время и строка значения (для сети — оба значения). */
@Composable
private fun SelectedPointCard(time: String, valueLine: String) {
    Card(
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.secondaryContainer,
        ),
        modifier = Modifier.fillMaxWidth().testTag("graph_selected"),
    ) {
        Column(Modifier.padding(10.dp)) {
            Text(
                stringResource(R.string.graphs_selected),
                style = MaterialTheme.typography.labelMedium,
            )
            Text(
                stringResource(R.string.graphs_point_time, time),
                style = MaterialTheme.typography.bodySmall,
                modifier = Modifier.testTag("graph_selected_time"),
            )
            Text(
                valueLine,
                style = MaterialTheme.typography.bodyMedium,
                modifier = Modifier.testTag("graph_selected_value"),
            )
        }
    }
}

/**
 * Полотно графика: сетка и подписи осей, серии с разрывами (сегменты не
 * соединяются), выделенная точка с подсказкой «время + значение».
 * Жесты: касание — выбор ближайшей точки; длительное нажатие с перетаскиванием —
 * динамический выбор точки под пальцем. Доля X считается от области построения
 * (после левого отступа подписей оси Y), поэтому точка совпадает с пальцем.
 */
@Composable
private fun GraphCanvas(g: GraphUi, viewModel: MainViewModel) {
    val textMeasurer = rememberTextMeasurer()
    val lineColor = MaterialTheme.colorScheme.primary
    val txColor = MaterialTheme.colorScheme.tertiary
    val gridColor = MaterialTheme.colorScheme.outlineVariant
    val axisTextColor = MaterialTheme.colorScheme.onSurfaceVariant
    val surfaceColor = MaterialTheme.colorScheme.surface
    val tooltipBg = MaterialTheme.colorScheme.inverseSurface
    val tooltipFg = MaterialTheme.colorScheme.inverseOnSurface
    val labelStyle = TextStyle(fontSize = 10.sp, color = axisTextColor)
    val tooltipStyle = TextStyle(fontSize = 11.sp, color = tooltipFg)

    // Этап 15: совмещённый график сети — две серии на общем Y-масштабе.
    val dualNet = g.metricKey == GraphMath.NETWORK_METRIC_KEY &&
        (g.rxPoints.isNotEmpty() || g.txPoints.isNotEmpty())
    // RX/TX — килобайты в секунду, а не проценты net.usage.average.
    val unit = if (dualNet) "kbps" else g.unit
    val rxSegments = remember(g.rxPoints, g.resolution, dualNet) {
        if (dualNet) GraphMath.segments(g.rxPoints, g.resolution) else emptyList()
    }
    val txSegments = remember(g.txPoints, g.resolution, dualNet) {
        if (dualNet) GraphMath.segments(g.txPoints, g.resolution) else emptyList()
    }

    val bounds = remember(g.points, g.rxPoints, g.txPoints, unit, dualNet) {
        val values = if (dualNet) {
            g.rxPoints.map { it.value } + g.txPoints.map { it.value }
        } else {
            g.points.map { it.value }
        }
        GraphMath.yBounds(values, GraphMath.isPercent(unit))
    }
    val selected = remember(g.points, g.selectedTs) {
        g.selectedTs?.let { ts -> g.points.firstOrNull { it.ts == ts } }
    }
    val rxSelected = remember(g.rxPoints, g.selectedTs, g.fromMs, g.toMs, dualNet) {
        if (!dualNet) {
            null
        } else {
            g.selectedTs?.let { ts ->
                GraphMath.nearestPointIndex(g.rxPoints, ts, g.fromMs, g.toMs)?.let { g.rxPoints[it] }
            }
        }
    }
    val txSelected = remember(g.txPoints, g.selectedTs, g.fromMs, g.toMs, dualNet) {
        if (!dualNet) {
            null
        } else {
            g.selectedTs?.let { ts ->
                GraphMath.nearestPointIndex(g.txPoints, ts, g.fromMs, g.toMs)?.let { g.txPoints[it] }
            }
        }
    }
    val dualTipValues = if (dualNet) {
        stringResource(
            R.string.graphs_net_selected,
            rxSelected?.let { GraphMath.formatValue(it.value, unit) } ?: "—",
            txSelected?.let { GraphMath.formatValue(it.value, unit) } ?: "—",
        )
    } else {
        ""
    }

    Canvas(
        modifier = Modifier
            .fillMaxWidth()
            .height(260.dp)
            .testTag("graph_canvas")
            // key = Unit: обновление серии тикером не прерывает удерживание/перетаскивание.
            .pointerInput(Unit) {
                val leftPx = 64.dp.toPx()
                val rightPx = 8.dp.toPx()
                detectTapGestures(onTap = { offset ->
                    val plotW = (size.width - leftPx - rightPx).coerceAtLeast(1f)
                    viewModel.selectGraphPointAtFraction(
                        GraphMath.plotFraction(offset.x, leftPx, plotW),
                    )
                })
            }
            .pointerInput(Unit) {
                val leftPx = 64.dp.toPx()
                val rightPx = 8.dp.toPx()
                fun fractionAt(xPx: Float): Float {
                    val plotW = (size.width - leftPx - rightPx).coerceAtLeast(1f)
                    return GraphMath.plotFraction(xPx, leftPx, plotW)
                }
                detectDragGesturesAfterLongPress(
                    onDragStart = { offset ->
                        viewModel.selectGraphPointAtFraction(fractionAt(offset.x))
                    },
                    onDrag = { change, _ ->
                        change.consume()
                        viewModel.selectGraphPointAtFraction(fractionAt(change.position.x))
                    },
                )
            },
    ) {
        val left = 64.dp.toPx()
        val right = 8.dp.toPx()
        val top = 8.dp.toPx()
        val bottom = 24.dp.toPx()
        val plotW = (size.width - left - right).coerceAtLeast(1f)
        val plotH = (size.height - top - bottom).coerceAtLeast(1f)
        val b = bounds ?: return@Canvas
        val vFrom = g.fromMs
        val vTo = g.toMs
        val span = (vTo - vFrom).coerceAtLeast(1L)
        fun xOf(ts: Long): Float =
            left + ((ts - vFrom).toDouble() / span * plotW).toFloat().coerceIn(0f, plotW)

        fun yOf(value: Double): Float = top + (1f - b.fraction(value)) * plotH

        // Горизонтальная сетка и подписи Y (4 линии).
        val ySteps = 4
        for (i in 0..ySteps) {
            val frac = i.toFloat() / ySteps
            val y = top + (1f - frac) * plotH
            drawLine(gridColor, Offset(left, y), Offset(left + plotW, y), strokeWidth = 1.dp.toPx())
            val label = GraphMath.formatAxisValue(b.min + b.span * frac, unit, b.span)
            val layout = textMeasurer.measure(label, labelStyle)
            drawText(
                layout,
                topLeft = Offset(
                    (left - layout.size.width - 4.dp.toPx()).coerceAtLeast(0f),
                    (y - layout.size.height / 2f).coerceIn(0f, size.height - layout.size.height),
                ),
            )
        }
        // Вертикальная сетка и подписи X: для длинных подписей «dd.MM HH:mm»
        // (суточное окно) — 3 метки, иначе 4.
        val xSteps = if (span > 6 * 3_600_000L && span <= 48 * 3_600_000L) 2 else 3
        for (i in 0..xSteps) {
            val frac = i.toFloat() / xSteps
            val x = left + frac * plotW
            drawLine(gridColor, Offset(x, top), Offset(x, top + plotH), strokeWidth = 1.dp.toPx())
            val ts = vFrom + (span * frac).toLong()
            val label = GraphMath.formatAxisTime(ts, span)
            val layout = textMeasurer.measure(label, labelStyle)
            val lx = (x - layout.size.width / 2f).coerceIn(0f, (size.width - layout.size.width).coerceAtLeast(0f))
            drawText(layout, topLeft = Offset(lx, top + plotH + 4.dp.toPx()))
        }
        // Серии: каждый непрерывный сегмент рисуется отдельно (разрыв — не линия).
        fun drawSegs(segs: List<List<SamplePoint>>, color: Color) {
            for (seg in segs) {
                if (seg.size == 1) {
                    drawCircle(
                        color = color,
                        radius = 3.dp.toPx(),
                        center = Offset(xOf(seg[0].ts), yOf(seg[0].value)),
                    )
                    continue
                }
                val path = Path()
                seg.forEachIndexed { i, p ->
                    val px = xOf(p.ts)
                    val py = yOf(p.value)
                    if (i == 0) path.moveTo(px, py) else path.lineTo(px, py)
                }
                drawPath(
                    path,
                    color = color,
                    style = Stroke(
                        width = 2.dp.toPx(),
                        cap = StrokeCap.Round,
                        join = StrokeJoin.Round,
                    ),
                )
            }
        }
        if (dualNet) {
            drawSegs(rxSegments, lineColor)
            drawSegs(txSegments, txColor)
        } else {
            drawSegs(g.segments, lineColor)
        }
        // Выделенная точка: вертикальная линия, маркер(ы) и подсказка «время + значение».
        val selTs = g.selectedTs
        if (selTs != null && selTs in vFrom..vTo) {
            val anchorValue: Double? = if (dualNet) {
                (rxSelected ?: txSelected)?.value
            } else {
                selected?.takeIf { it.ts == selTs }?.value
            }
            if (anchorValue != null) {
                val sx = xOf(selTs)
                val sy = yOf(anchorValue)
                drawLine(
                    lineColor.copy(alpha = 0.5f),
                    Offset(sx, top),
                    Offset(sx, top + plotH),
                    strokeWidth = 1.dp.toPx(),
                )
                if (dualNet) {
                    rxSelected?.let { p ->
                        val ry = yOf(p.value)
                        drawCircle(surfaceColor, radius = 6.dp.toPx(), center = Offset(sx, ry))
                        drawCircle(lineColor, radius = 4.dp.toPx(), center = Offset(sx, ry))
                    }
                    txSelected?.let { p ->
                        val ty = yOf(p.value)
                        drawCircle(surfaceColor, radius = 6.dp.toPx(), center = Offset(sx, ty))
                        drawCircle(txColor, radius = 4.dp.toPx(), center = Offset(sx, ty))
                    }
                } else {
                    drawCircle(surfaceColor, radius = 6.dp.toPx(), center = Offset(sx, sy))
                    drawCircle(lineColor, radius = 4.dp.toPx(), center = Offset(sx, sy))
                }

                val tipValue = if (dualNet) dualTipValues else GraphMath.formatValue(anchorValue, unit)
                val tip = GraphMath.formatPointTime(selTs, span) + "  " + tipValue
                val tipLayout = textMeasurer.measure(tip, tooltipStyle)
                val padH = 6.dp.toPx()
                val padV = 3.dp.toPx()
                val boxW = tipLayout.size.width + padH * 2
                val boxH = tipLayout.size.height + padV * 2
                val bx = (sx - boxW / 2f).coerceIn(left, (left + plotW - boxW).coerceAtLeast(left))
                var by = sy - 12.dp.toPx() - boxH
                if (by < top) by = (sy + 12.dp.toPx()).coerceAtMost(top + plotH - boxH)
                drawRoundRect(
                    color = tooltipBg,
                    topLeft = Offset(bx, by),
                    size = Size(boxW, boxH),
                    cornerRadius = CornerRadius(4.dp.toPx()),
                )
                drawText(tipLayout, topLeft = Offset(bx + padH, by + padV))
            }
        }
    }
}
