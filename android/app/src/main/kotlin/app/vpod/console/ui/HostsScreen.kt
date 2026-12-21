package app.vpod.console.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material3.Button
import androidx.compose.material3.ElevatedCard
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExtendedFloatingActionButton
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
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import app.vpod.console.R

/**
 * Этап 5 (раздел 9 ТЗ): экран «Хосты» — карточки хостов (статус, версия и build,
 * CPU %, RAM %, аптайм, свободное место), свайп-обновление, FAB «+» (мастер).
 * Этап 15: акцентный цвет карточки, редактирование подключения, отключение,
 * перетаскивание карточек долгим нажатием, полноценный экран «О программе».
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun HostsScreen(
    state: MainUiState,
    viewModel: MainViewModel,
    onAddHost: () -> Unit,
    onOpenHost: (String) -> Unit,
    onOpenAbout: () -> Unit = {},
) {
    LaunchedEffect(Unit) { viewModel.onHostsScreenShown() }
    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.app_name)) },
                actions = {
                    IconButton(onClick = viewModel::refreshHosts) {
                        Icon(
                            painterResource(R.drawable.ic_refresh),
                            contentDescription = stringResource(R.string.cd_refresh),
                        )
                    }
                    IconButton(onClick = viewModel::openSettings) {
                        Icon(
                            painterResource(R.drawable.ic_settings),
                            contentDescription = stringResource(R.string.btn_settings),
                        )
                    }
                    // Этап 15: полноценный экран «О программе» (Donate, Update, About).
                    IconButton(onClick = onOpenAbout, modifier = Modifier.testTag("open_about")) {
                        Icon(
                            painterResource(R.drawable.ic_info),
                            contentDescription = stringResource(R.string.about),
                        )
                    }
                },
            )
        },
        floatingActionButton = {
            ExtendedFloatingActionButton(
                onClick = onAddHost,
                icon = { Icon(painterResource(R.drawable.ic_add), contentDescription = null) },
                text = { Text(stringResource(R.string.btn_add_host)) },
            )
        },
    ) { padding ->
        Column(modifier = Modifier.fillMaxSize().padding(padding)) {
            if (!state.online) {
                OfflineBanner(Modifier.padding(horizontal = 16.dp, vertical = 4.dp))
            }
            state.error?.let { err ->
                ErrorCard(err, Modifier.padding(horizontal = 16.dp, vertical = 4.dp))
            }
            if (state.busy) {
                LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
            }
            BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
                val wide = maxWidth >= 600.dp
                PullToRefreshBox(
                    isRefreshing = state.hostsRefreshing,
                    onRefresh = viewModel::refreshHosts,
                    modifier = Modifier.fillMaxSize(),
                ) {
                    if (state.hosts.isEmpty()) {
                        LazyColumn(modifier = Modifier.fillMaxSize()) {
                            item {
                                EmptyHosts(
                                    modifier = Modifier.fillParentMaxSize(),
                                    onAddHost = onAddHost,
                                )
                            }
                        }
                    } else if (wide) {
                        LazyVerticalGrid(
                            columns = GridCells.Adaptive(minSize = 340.dp),
                            modifier = Modifier.fillMaxSize(),
                            contentPadding = PaddingValues(
                                start = 16.dp,
                                end = 16.dp,
                                top = 8.dp,
                                bottom = 96.dp,
                            ),
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                            verticalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            items(state.hosts, key = { it.hostId }) { card ->
                                HostCard(
                                    card = card,
                                    onClick = { onOpenHost(card.hostId) },
                                    onEdit = { viewModel.openEditHost(card) },
                                    onDisconnect = { viewModel.disconnectHost(card.hostId) },
                                    onDelete = { viewModel.askDeleteHost(card) },
                                    modifier = Modifier.fillMaxWidth().testTag("host_card_${card.hostId}"),
                                )
                            }
                        }
                    } else {
                        // Телефон: перетаскивание карточек долгим нажатием (этап 15).
                        val density = LocalDensity.current
                        val thresholdPx = with(density) { 110.dp.toPx() }
                        val hostsNow by rememberUpdatedState(state.hosts)
                        var draggingId by remember { mutableStateOf<String?>(null) }
                        var dragOffset by remember { mutableFloatStateOf(0f) }
                        LazyColumn(
                            modifier = Modifier.fillMaxSize(),
                            contentPadding = PaddingValues(
                                start = 16.dp,
                                end = 16.dp,
                                top = 8.dp,
                                bottom = 96.dp,
                            ),
                            verticalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            itemsIndexed(state.hosts, key = { _, it -> it.hostId }) { _, card ->
                                val isDragging = draggingId == card.hostId
                                HostCard(
                                    card = card,
                                    onClick = { onOpenHost(card.hostId) },
                                    onEdit = { viewModel.openEditHost(card) },
                                    onDisconnect = { viewModel.disconnectHost(card.hostId) },
                                    onDelete = { viewModel.askDeleteHost(card) },
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .zIndex(if (isDragging) 1f else 0f)
                                        .graphicsLayer {
                                            translationY = if (isDragging) dragOffset else 0f
                                        }
                                        .testTag("host_card_${card.hostId}")
                                        .pointerInput(card.hostId) {
                                            detectDragGesturesAfterLongPress(
                                                onDragStart = {
                                                    draggingId = card.hostId
                                                    dragOffset = 0f
                                                },
                                                onDrag = { change, amount ->
                                                    change.consume()
                                                    dragOffset += amount.y
                                                    val cur = hostsNow.indexOfFirst { it.hostId == card.hostId }
                                                    if (cur < 0) return@detectDragGesturesAfterLongPress
                                                    if (dragOffset > thresholdPx && cur < hostsNow.size - 1) {
                                                        viewModel.moveHost(cur, cur + 1)
                                                        dragOffset -= thresholdPx
                                                    } else if (dragOffset < -thresholdPx && cur > 0) {
                                                        viewModel.moveHost(cur, cur - 1)
                                                        dragOffset += thresholdPx
                                                    }
                                                },
                                                onDragEnd = {
                                                    draggingId = null
                                                    dragOffset = 0f
                                                    viewModel.saveHostOrder()
                                                },
                                                onDragCancel = {
                                                    draggingId = null
                                                    dragOffset = 0f
                                                    viewModel.saveHostOrder()
                                                },
                                            )
                                        },
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun EmptyHosts(modifier: Modifier = Modifier, onAddHost: () -> Unit) {
    Column(
        modifier = modifier.padding(32.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Text(
            stringResource(R.string.hosts_empty_title),
            style = MaterialTheme.typography.titleMedium,
            textAlign = TextAlign.Center,
        )
        Spacer(Modifier.height(8.dp))
        Text(
            stringResource(R.string.hosts_empty_hint),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
        )
        Spacer(Modifier.height(16.dp))
        Button(onClick = onAddHost) {
            Icon(painterResource(R.drawable.ic_add), contentDescription = null)
            Spacer(Modifier.width(8.dp))
            Text(stringResource(R.string.btn_add_host))
        }
    }
}

/**
 * Карточка хоста: акцентная полоса слева (16 цветов, подстраиваются под тему),
 * статус (зелёный/оранжевый/красный), версия+build, CPU %, RAM %, аптайм,
 * свободное место; кнопки редактирования, отключения и удаления в шапке.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun HostCard(
    card: HostCardUi,
    onClick: () -> Unit,
    onEdit: () -> Unit,
    onDisconnect: () -> Unit,
    onDelete: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val status = card.status.withConnecting(card.connecting)
    val color = statusColor(status)
    val accent = accentColorFor(card.accentColor)
    ElevatedCard(
        onClick = onClick,
        modifier = modifier,
    ) {
        Row(modifier = Modifier.fillMaxWidth().height(IntrinsicSize.Min)) {
            // Акцентная полоса слева (цвет карточки).
            Box(
                modifier = Modifier
                    .width(6.dp)
                    .fillMaxHeight()
                    .background(accent),
            )
            Column(Modifier.padding(16.dp).weight(1f)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    StatusIndicator(status)
                    Spacer(Modifier.width(8.dp))
                    Column(Modifier.weight(1f)) {
                        Text(
                            card.title,
                            style = MaterialTheme.typography.titleMedium,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Text(
                            card.url,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    // Этап 15: редактирование подключения.
                    IconButton(
                        onClick = onEdit,
                        modifier = Modifier.testTag("host_edit_${card.hostId}"),
                    ) {
                        Icon(
                            painterResource(R.drawable.ic_edit),
                            contentDescription = stringResource(R.string.cd_edit_host),
                        )
                    }
                    // Этап 15: отключение (между редактированием и удалением).
                    if (card.connected) {
                        IconButton(
                            onClick = onDisconnect,
                            modifier = Modifier.testTag("host_disconnect_${card.hostId}"),
                        ) {
                            Icon(
                                painterResource(R.drawable.ic_disconnect),
                                contentDescription = stringResource(R.string.cd_disconnect_host),
                            )
                        }
                    }
                    IconButton(onClick = onDelete) {
                        Icon(
                            painterResource(R.drawable.ic_delete),
                            contentDescription = stringResource(R.string.cd_delete_host),
                        )
                    }
                }
                Spacer(Modifier.height(4.dp))
                Text(
                    versionLine(card.productVersion, card.build),
                    style = MaterialTheme.typography.bodyMedium,
                )
                Spacer(Modifier.height(2.dp))
                // Статус: зелёный/оранжевый/красный/акцентный (подключение).
                Text(
                    statusLabel(status, card.errorCode),
                    style = MaterialTheme.typography.labelLarge,
                    color = color,
                )
                Spacer(Modifier.height(10.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    MetricCell(
                        label = stringResource(R.string.metric_cpu),
                        value = DashboardMath.formatPct(card.cpuPct),
                        modifier = Modifier.weight(1f),
                    )
                    MetricCell(
                        label = stringResource(R.string.metric_ram),
                        value = DashboardMath.formatPct(card.memPct),
                        modifier = Modifier.weight(1f),
                    )
                    MetricCell(
                        label = stringResource(R.string.metric_uptime),
                        value = uptimeText(card.uptimeSec),
                        modifier = Modifier.weight(1f),
                    )
                    MetricCell(
                        label = stringResource(R.string.metric_free_space),
                        value = freeSpaceText(card.datastoreFreeBytes, card.datastoreTotalBytes),
                        modifier = Modifier.weight(1f),
                    )
                }
                Spacer(Modifier.height(10.dp))
                Text(
                    stringResource(R.string.host_last_success, formatTs(card.lastSuccessAt)) +
                        " · " + stringResource(R.string.metric_vms) + " ${card.vmsRunning}/${card.vmsTotal}",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

/** Ячейка метрики на карточке: подпись + значение (цвета темы). */
@Composable
private fun MetricCell(label: String, value: String, modifier: Modifier = Modifier) {
    Column(modifier = modifier) {
        Text(
            label,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        Text(
            value,
            style = MaterialTheme.typography.bodyMedium,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}
