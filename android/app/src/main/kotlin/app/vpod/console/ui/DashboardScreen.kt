package app.vpod.console.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.vpod.console.BuildConfig
import app.vpod.console.R
import app.vpod.console.core.LicenseInfoDto
import app.vpod.console.core.PnicDto
import app.vpod.console.core.VnicDto
import app.vpod.console.core.VswitchDto
import app.vpod.console.data.NetworkData
import app.vpod.console.data.db.SamplePoint
import java.util.Locale
import kotlin.math.abs

/**
 * Этап 5 (раздел 9 ТЗ): дашборд хоста — плитки, кольцевые индикаторы CPU/RAM/дисков,
 * спарклайны за час (из Room), список ВМ с поиском и фильтром, хранилища и действия.
 * На широком экране (планшет) блоки раскладываются в несколько колонок.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DashboardScreen(
    state: MainUiState,
    viewModel: MainViewModel,
    hostId: String,
    onBack: () -> Unit,
    onOpenGraph: (String) -> Unit = {},
    onOpenVm: (String) -> Unit = {},
    onOpenEvents: () -> Unit = {},
    onOpenSensors: () -> Unit = {},
    onOpenAlerts: () -> Unit = {},
    onOpenHostManage: () -> Unit = {},
) {
    LaunchedEffect(hostId) { viewModel.openDashboard(hostId) }
    val dash = state.dashboard?.takeIf { it.hostId == hostId }
    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Text(
                        dash?.title?.takeIf { it.isNotBlank() }
                            ?: stringResource(R.string.dashboard_title),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(
                            painterResource(R.drawable.ic_arrow_back),
                            contentDescription = stringResource(R.string.cd_back),
                        )
                    }
                },
            )
        },
    ) { padding ->
        Column(modifier = Modifier.fillMaxSize().padding(padding)) {
            // Шесть кнопок экрана хоста — отдельной строкой под заголовком,
            // чтобы название карточки в верхней панели было видно целиком.
            DashboardToolbar(
                onOpenHostManage = onOpenHostManage,
                onOpenAlerts = onOpenAlerts,
                onOpenEvents = onOpenEvents,
                onOpenSensors = onOpenSensors,
                onOpenGraphs = { onOpenGraph("") },
                onRefresh = viewModel::refreshDashboard,
            )
            if (dash == null) {
                Box(
                    modifier = Modifier.fillMaxSize(),
                    contentAlignment = Alignment.Center,
                ) {
                    CircularProgressIndicator()
                }
                return@Column
            }
            if (!dash.found) {
                Box(
                    modifier = Modifier.fillMaxSize(),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(stringResource(R.string.dashboard_not_found))
                }
                return@Column
            }
            PullToRefreshBox(
                isRefreshing = dash.refreshing,
                onRefresh = viewModel::refreshDashboard,
                modifier = Modifier.fillMaxSize(),
            ) {
                BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
                    val wide = maxWidth >= 600.dp
                    Column(
                        modifier = Modifier
                            .fillMaxSize()
                            .testTag("dashboard_content")
                            .verticalScroll(rememberScrollState())
                            .padding(horizontal = 16.dp, vertical = 8.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        if (!state.online) {
                            OfflineBanner()
                        }
                        if (state.busy || dash.connecting) {
                            LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                        }
                        HostHeaderCard(dash, state, viewModel)

                        SectionTitle(stringResource(R.string.dashboard_tiles))
                        TilesGrid(dash, columns = if (wide) 3 else 2)

                        // Этап 15: Hardware и лицензия под плитками обзора.
                        HardwareLicenseSection(dash)

                        SectionTitle(stringResource(R.string.dashboard_rings))
                        RingsRow(dash)

                        SectionTitle(stringResource(R.string.dashboard_sparklines))
                        SparklinesGrid(dash, columns = if (wide) 2 else 1, onOpenGraph = onOpenGraph)

                        // Этап 15: Network выше Datastores и Virtual machines.
                        if (dash.hasNetworkData) {
                            SectionTitle(stringResource(R.string.dashboard_network))
                            NetworkCard(dash.networks)
                        }

                        if (dash.datastores.isNotEmpty()) {
                            SectionTitle(stringResource(R.string.dashboard_datastores))
                            DatastoresCard(dash.datastores)
                        }

                        SectionTitle(
                            stringResource(R.string.dashboard_vms) + " (${dash.vms.size})",
                        )
                        VmSection(dash, viewModel, onOpenVm)

                        state.error?.let { err ->
                            ErrorCard(err)
                        }
                        state.infoMessage?.let { message ->
                            Text(message, style = MaterialTheme.typography.bodySmall)
                        }

                        ActionsCard(state, viewModel)
                        state.resultJson?.let { json ->
                            SectionTitle(stringResource(R.string.result_title))
                            ResultCard(json, viewModel)
                        }
                        Spacer(Modifier.height(24.dp))
                    }
                }
            }
        }
    }
}

/** Строка из шести кнопок экрана хоста (управление, алерты, события, датчики, графики, обновление). */
@Composable
private fun DashboardToolbar(
    onOpenHostManage: () -> Unit,
    onOpenAlerts: () -> Unit,
    onOpenEvents: () -> Unit,
    onOpenSensors: () -> Unit,
    onOpenGraphs: () -> Unit,
    onRefresh: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 8.dp),
        horizontalArrangement = Arrangement.SpaceEvenly,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        // Этап 14: управление хостом и SSH-канал.
        IconButton(onClick = onOpenHostManage) {
            Icon(
                painterResource(R.drawable.ic_host_manage),
                contentDescription = stringResource(R.string.btn_host_manage),
            )
        }
        // Этап 8: локальные алерты (пороги, недоступность, критические события).
        IconButton(onClick = onOpenAlerts) {
            Icon(
                painterResource(R.drawable.ic_alerts),
                contentDescription = stringResource(R.string.btn_alerts),
            )
        }
        // Этап 7: события/задачи и датчики оборудования хоста.
        IconButton(onClick = onOpenEvents) {
            Icon(
                painterResource(R.drawable.ic_events),
                contentDescription = stringResource(R.string.btn_events),
            )
        }
        IconButton(onClick = onOpenSensors) {
            Icon(
                painterResource(R.drawable.ic_sensors),
                contentDescription = stringResource(R.string.btn_sensors),
            )
        }
        // Этап 6: переход к экрану графиков и истории хоста.
        IconButton(onClick = onOpenGraphs) {
            Icon(
                painterResource(R.drawable.ic_show_chart),
                contentDescription = stringResource(R.string.btn_graphs),
            )
        }
        IconButton(onClick = onRefresh) {
            Icon(
                painterResource(R.drawable.ic_refresh),
                contentDescription = stringResource(R.string.cd_refresh),
            )
        }
    }
}

/** Шапка дашборда: статус, версия+build, подключение, последний успех, мониторинг. */
@Composable
private fun HostHeaderCard(dash: DashboardUi, state: MainUiState, viewModel: MainViewModel) {
    val status = dash.status.withConnecting(dash.connecting)
    val statusColor = statusColor(status)
    Card(modifier = Modifier.fillMaxWidth()) {
        Column(
            Modifier.padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                StatusIndicator(status)
                Spacer(Modifier.width(8.dp))
                Text(
                    statusLabel(status, dash.errorCode),
                    style = MaterialTheme.typography.titleSmall,
                    color = statusColor,
                    modifier = Modifier.weight(1f),
                )
                // Этап 15: отключение вынесено в шапку рядом со статусом.
                if (dash.connected) {
                    IconButton(
                        onClick = viewModel::disconnect,
                        enabled = !state.busy,
                        modifier = Modifier.testTag("dashboard_disconnect"),
                    ) {
                        Icon(
                            painterResource(R.drawable.ic_disconnect),
                            contentDescription = stringResource(R.string.btn_disconnect),
                        )
                    }
                }
            }
            Text(
                dash.url,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            val api = dash.apiVersion?.let { " · API $it" }.orEmpty()
            Text(
                versionLine(dash.productVersion, dash.build) + api,
                style = MaterialTheme.typography.bodySmall,
            )
            dash.role?.takeIf { it.isNotBlank() }?.let { role ->
                Text(
                    stringResource(R.string.host_role, role),
                    style = MaterialTheme.typography.bodySmall,
                )
            }
            Text(
                stringResource(R.string.host_last_success, formatTs(dash.lastSuccessAt)),
                style = MaterialTheme.typography.bodySmall,
            )
            Text(
                stringResource(
                    R.string.storage_polling,
                    stringResource(
                        if (state.pollingActive) R.string.polling_active else R.string.polling_inactive,
                    ),
                ),
                style = MaterialTheme.typography.bodySmall,
                color = if (state.pollingActive) {
                    MaterialTheme.colorScheme.primary
                } else {
                    MaterialTheme.colorScheme.onSurfaceVariant
                },
            )
            dash.errorCode?.let { code ->
                Text(
                    stringResource(R.string.storage_error, code, dash.failCount),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                )
            }
            dash.backoffUntil?.let { b ->
                Text(
                    stringResource(R.string.storage_backoff, formatTs(b)),
                    style = MaterialTheme.typography.bodySmall,
                )
            }
        }
    }
}

// ------------------------------------------------------------------ плитки

private data class TileData(val title: String, val value: String, val sub: String = "")

@Composable
private fun TilesGrid(dash: DashboardUi, columns: Int) {
    val m = dash.metrics
    val freeSub = if (m.datastoreTotalBytes > 0) {
        stringResource(R.string.tile_of_total, DashboardMath.formatBytes(m.datastoreTotalBytes))
    } else {
        ""
    }
    // Этап 15: CPU — ядра/потоки, RAM-плитка — физические/виртуальные NIC,
    // Disks — количество хранилищ (без дублирования колец CPU/RAM/Disks).
    val coresThreads = if (dash.numCpuCores == null && dash.numCpuThreads == null) {
        "—"
    } else {
        "${dash.numCpuCores ?: "—"} / ${dash.numCpuThreads ?: "—"}"
    }
    val vnicCount = dash.networks.vnics.size
    val nicsValue = if (dash.numNics == null && vnicCount == 0) {
        "—"
    } else {
        "${dash.numNics ?: 0} / $vnicCount"
    }
    val tiles = listOf(
        TileData(stringResource(R.string.tile_cpu_cores_threads), coresThreads),
        TileData(stringResource(R.string.tile_nics), nicsValue),
        TileData(stringResource(R.string.metric_uptime), uptimeText(m.uptimeSec)),
        TileData(
            stringResource(R.string.metric_free_space),
            freeSpaceText(m.datastoreFreeBytes, m.datastoreTotalBytes),
            freeSub,
        ),
        TileData(stringResource(R.string.metric_vms), "${m.vmsRunning} / ${m.vmsTotal}"),
        TileData(stringResource(R.string.tile_datastores), dash.datastores.size.toString()),
    )
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        tiles.chunked(columns).forEach { row ->
            // Плитки в ряду одной высоты (IntrinsicSize.Min + fillMaxHeight).
            Row(
                modifier = Modifier.fillMaxWidth().height(IntrinsicSize.Min),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                row.forEach { t ->
                    TileCard(t, Modifier.weight(1f).fillMaxHeight())
                }
                repeat(columns - row.size) {
                    Spacer(Modifier.weight(1f))
                }
            }
        }
    }
}

@Composable
private fun TileCard(tile: TileData, modifier: Modifier = Modifier) {
    // Все плитки ровно в две строки: заголовок (подпись «of …» — справа в той
    // же строке) и значение. Высота одинаковая, без пустого места.
    Card(modifier = modifier) {
        Column(Modifier.padding(12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    tile.title,
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false),
                )
                if (tile.sub.isNotEmpty()) {
                    Spacer(Modifier.width(4.dp))
                    Text(
                        tile.sub,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            Text(
                tile.value,
                style = MaterialTheme.typography.titleLarge,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

// --------------------------------------------------------- Hardware/License

/** Этап 15: строки Hardware (vendor/model/CPU) и кликабельная строка лицензии. */
@Composable
private fun HardwareLicenseSection(dash: DashboardUi) {
    val vendor = dash.vendor?.takeIf { it.isNotBlank() }
    val model = dash.model?.takeIf { it.isNotBlank() }
    val cpuModel = dash.cpuModel?.takeIf { it.isNotBlank() }
    val cpuMhz = dash.cpuMhz?.takeIf { it > 0.0 }
    val memoryBytes = dash.memorySizeBytes?.takeIf { it > 0L }
    val lic = dash.license
    val licTitle = lic?.let { l ->
        l.name.takeIf { it.isNotBlank() } ?: l.edition.takeIf { it.isNotBlank() }
    }
    val hasHardware = vendor != null || model != null || cpuModel != null || cpuMhz != null || memoryBytes != null
    if (!hasHardware && (lic == null || licTitle == null)) return
    var showLicense by remember { mutableStateOf(false) }
    SectionTitle(stringResource(R.string.dashboard_hardware))
    Card(modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            vendor?.let {
                InfoRow(R.drawable.ic_host_manage, stringResource(R.string.hw_vendor), it)
            }
            model?.let {
                InfoRow(R.drawable.ic_info, stringResource(R.string.hw_model), it)
            }
            cpuModel?.let {
                InfoRow(R.drawable.ic_sensors, stringResource(R.string.hw_cpu_model), it)
            }
            cpuMhz?.let {
                InfoRow(
                    R.drawable.ic_show_chart,
                    stringResource(R.string.hw_cpu_mhz),
                    formatCpuMhz(it),
                )
            }
            memoryBytes?.let {
                InfoRow(
                    R.drawable.ic_memory,
                    stringResource(R.string.hw_memory),
                    DashboardMath.formatBytes(it),
                )
            }
            if (lic != null && licTitle != null) {
                if (hasHardware) {
                    HorizontalDivider(Modifier.padding(vertical = 4.dp))
                }
                InfoRow(
                    iconRes = R.drawable.ic_info,
                    label = stringResource(R.string.hw_license),
                    value = licTitle,
                    onClick = { showLicense = true },
                )
            }
        }
    }
    if (showLicense && lic != null) {
        LicenseDialog(lic) { showLicense = false }
    }
}

/** Строка «иконка · подпись · значение»; при onClick — кликабельная. */
@Composable
private fun InfoRow(
    iconRes: Int,
    label: String,
    value: String,
    onClick: (() -> Unit)? = null,
) {
    val rowModifier = if (onClick != null) {
        Modifier.fillMaxWidth().clickable(onClick = onClick).padding(vertical = 4.dp)
    } else {
        Modifier.fillMaxWidth().padding(vertical = 4.dp)
    }
    // Иконка слева, подпись и значение — колонкой: длинное значение
    // (например, CPU model) переносится на следующую строку аккуратно,
    // от начала колонки, а не в узком остатке одной строки.
    Row(modifier = rowModifier, verticalAlignment = Alignment.CenterVertically) {
        Icon(
            painterResource(iconRes),
            contentDescription = null,
            tint = MaterialTheme.colorScheme.primary,
            modifier = Modifier.size(20.dp),
        )
        Spacer(Modifier.width(8.dp))
        Column(Modifier.weight(1f)) {
            Text(
                label,
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Text(
                value,
                style = MaterialTheme.typography.bodyMedium,
            )
        }
    }
}

/** Частота CPU: «2.40 GHz» для >= 1000 MHz, иначе «2400 MHz». */
private fun formatCpuMhz(mhz: Double): String =
    if (mhz >= 1000.0) {
        String.format(Locale.US, "%.2f GHz", mhz / 1000.0)
    } else {
        String.format(Locale.US, "%.0f MHz", mhz)
    }

/** Диалог лицензии: все непустые поля, единицы, список возможностей и источник. */
@Composable
private fun LicenseDialog(license: LicenseInfoDto, onDismiss: () -> Unit) {
    val rows = ArrayList<Pair<String, String>>()
    if (license.edition.isNotBlank()) {
        rows += stringResource(R.string.license_edition) to license.edition
    }
    if (license.keys.isNotEmpty()) {
        rows += stringResource(R.string.license_keys) to license.keys.joinToString(", ")
    }
    if (license.productName.isNotBlank()) {
        rows += stringResource(R.string.license_product_name) to license.productName
    }
    if (license.productVersion.isNotBlank()) {
        rows += stringResource(R.string.license_product_version) to license.productVersion
    }
    if (license.used.isNotBlank() || license.total.isNotBlank()) {
        val totalText = if (license.total.isBlank() || license.total == "0") {
            stringResource(R.string.license_unlimited)
        } else {
            license.total
        }
        rows += stringResource(R.string.license_units_used) to stringResource(
            R.string.license_used_of,
            license.used.ifBlank { "0" },
            totalText,
        )
    }
    if (license.costUnit.isNotBlank()) {
        rows += stringResource(R.string.license_cost_unit) to license.costUnit
    }
    if (license.countDisabled.isNotBlank()) {
        rows += stringResource(R.string.license_disabled_count) to license.countDisabled
    }
    if (license.fileVersion.isNotBlank()) {
        rows += stringResource(R.string.license_file_version) to license.fileVersion
    }
    license.isFree?.let { free ->
        rows += stringResource(R.string.license_is_free) to stringResource(
            if (free) R.string.license_yes else R.string.license_no,
        )
    }
    rows += stringResource(R.string.license_expires) to (
        license.expiresAt?.takeIf { it > 0 }?.let { formatTs(it) }
            ?: stringResource(R.string.license_never)
    )
    if (license.source.isNotBlank()) {
        val sourceText = when (license.source.lowercase()) {
            "soap" -> stringResource(R.string.license_source_soap)
            "ssh" -> stringResource(R.string.license_source_ssh)
            else -> license.source
        }
        rows += stringResource(R.string.license_source) to sourceText
    }
    // Только полные названия возможностей, без ключей и дефисов.
    val features = license.features
        .map { f -> f.label.ifBlank { f.key } }
        .filter { it.isNotBlank() }
        .distinct()
    val title = license.name.takeIf { it.isNotBlank() } ?: stringResource(R.string.license_title)
    DetailAlertDialog(
        data = DetailDialogData(
            title = title,
            rows = rows,
            listTitle = if (features.isNotEmpty()) {
                stringResource(R.string.license_features, features.size)
            } else {
                null
            },
            listItems = features,
        ),
        onDismiss = onDismiss,
    )
}

/** Данные общего диалога подробностей: заголовок, пары «подпись → значение» и список. */
private data class DetailDialogData(
    val title: String,
    val rows: List<Pair<String, String>>,
    val listTitle: String? = null,
    val listItems: List<String> = emptyList(),
)

@Composable
private fun DetailAlertDialog(data: DetailDialogData, onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(data.title, style = MaterialTheme.typography.titleMedium) },
        text = {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                data.rows.forEach { (label, value) ->
                    Column {
                        Text(
                            label,
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Text(value, style = MaterialTheme.typography.bodyMedium)
                    }
                }
                data.listTitle?.let { title ->
                    Spacer(Modifier.height(4.dp))
                    Text(
                        title,
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    data.listItems.forEach { item ->
                        Text("• $item", style = MaterialTheme.typography.bodySmall)
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) {
                Text(stringResource(R.string.ok))
            }
        },
    )
}

// ------------------------------------------------------------------ кольца

@Composable
private fun RingsRow(dash: DashboardUi) {
    val m = dash.metrics
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        RingIndicator(
            label = stringResource(R.string.metric_cpu),
            value = m.cpuPct,
            color = MaterialTheme.colorScheme.primary,
            modifier = Modifier.weight(1f),
        )
        RingIndicator(
            label = stringResource(R.string.metric_ram),
            value = m.memPct,
            color = MaterialTheme.colorScheme.tertiary,
            modifier = Modifier.weight(1f),
        )
        RingIndicator(
            label = stringResource(R.string.metric_disk),
            value = m.diskPct,
            color = MaterialTheme.colorScheme.secondary,
            modifier = Modifier.weight(1f),
        )
    }
}

/** Кольцевой индикатор Canvas: дуга 0..100 %, в центре процент или «—». */
@Composable
private fun RingIndicator(
    label: String,
    value: Double?,
    color: Color,
    modifier: Modifier = Modifier,
) {
    val track = MaterialTheme.colorScheme.surfaceVariant
    Column(modifier = modifier, horizontalAlignment = Alignment.CenterHorizontally) {
        Box(contentAlignment = Alignment.Center, modifier = Modifier.size(96.dp)) {
            Canvas(modifier = Modifier.size(96.dp)) {
                val stroke = 10.dp.toPx()
                val inset = stroke / 2f
                val arcSize = Size(size.width - stroke, size.height - stroke)
                val topLeft = Offset(inset, inset)
                drawArc(
                    color = track,
                    startAngle = -90f,
                    sweepAngle = 360f,
                    useCenter = false,
                    topLeft = topLeft,
                    size = arcSize,
                    style = Stroke(width = stroke, cap = StrokeCap.Round),
                )
                val v = value?.coerceIn(0.0, 100.0)
                if (v != null) {
                    drawArc(
                        color = color,
                        startAngle = -90f,
                        sweepAngle = (v / 100.0 * 360.0).toFloat(),
                        useCenter = false,
                        topLeft = topLeft,
                        size = arcSize,
                        style = Stroke(width = stroke, cap = StrokeCap.Round),
                    )
                }
            }
            Text(
                DashboardMath.formatPct(value),
                style = MaterialTheme.typography.titleMedium,
            )
        }
        Spacer(Modifier.height(4.dp))
        Text(
            label,
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

// --------------------------------------------------------------- спарклайны

/** Вид спарклайна в сетке «Last hour». */
private enum class SparkKind { CPU, RAM, NET, DISK }

@Composable
private fun SparklinesGrid(dash: DashboardUi, columns: Int, onOpenGraph: (String) -> Unit) {
    // Этап 15: Network — одна карточка с двумя линиями RX/TX вместо трёх метрик.
    val kinds = listOf(SparkKind.CPU, SparkKind.RAM, SparkKind.NET, SparkKind.DISK)
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        kinds.chunked(columns).forEach { row ->
            Row(
                modifier = Modifier.fillMaxWidth().height(IntrinsicSize.Min),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                row.forEach { kind ->
                    val cardModifier = Modifier.weight(1f).fillMaxHeight()
                    when (kind) {
                        SparkKind.CPU -> SparkCard(
                            title = stringResource(R.string.metric_cpu),
                            points = dash.cpuSeries,
                            isPct = true,
                            onClick = { onOpenGraph("cpu.usage.average") },
                            modifier = cardModifier,
                        )
                        SparkKind.RAM -> SparkCard(
                            title = stringResource(R.string.metric_ram),
                            points = dash.memSeries,
                            isPct = true,
                            onClick = { onOpenGraph("mem.usage.average") },
                            modifier = cardModifier,
                        )
                        SparkKind.NET -> SparkCardMulti(
                            title = stringResource(R.string.metric_net),
                            series = listOf(
                                stringResource(R.string.spark_rx) to dash.netRxSeries,
                                stringResource(R.string.spark_tx) to dash.netTxSeries,
                            ),
                            colors = listOf(
                                MaterialTheme.colorScheme.primary,
                                MaterialTheme.colorScheme.tertiary,
                            ),
                            isPct = false,
                            onClick = { onOpenGraph("net.usage.average") },
                            modifier = cardModifier,
                        )
                        SparkKind.DISK -> SparkCard(
                            title = stringResource(R.string.metric_disk),
                            points = dash.diskSeries,
                            isPct = false,
                            onClick = { onOpenGraph("disk.usage.average") },
                            modifier = cardModifier,
                        )
                    }
                }
                repeat(columns - row.size) {
                    Spacer(Modifier.weight(1f))
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun SparkCard(
    title: String,
    points: List<SamplePoint>,
    isPct: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    // Клик по спарклайну открывает экран графиков с этой метрикой.
    Card(onClick = onClick, modifier = modifier) {
        Column(Modifier.padding(12.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    title,
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                val last = DashboardMath.lastValue(points)
                val current = when {
                    last == null -> "—"
                    isPct -> DashboardMath.formatPct(last)
                    else -> DashboardMath.formatBytes((last * 1024).toLong()) + "/s"
                }
                Text(current, style = MaterialTheme.typography.labelLarge)
            }
            Spacer(Modifier.height(6.dp))
            if (points.isEmpty()) {
                Box(
                    modifier = Modifier.fillMaxWidth().height(48.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        stringResource(R.string.no_data),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            } else {
                val norm = remember(points) { DashboardMath.normalizePoints(points) }
                val lineColor = MaterialTheme.colorScheme.primary
                val fillColor = lineColor.copy(alpha = 0.15f)
                Canvas(modifier = Modifier.fillMaxWidth().height(48.dp)) {
                    val w = size.width
                    val h = size.height
                    val pad = 2.dp.toPx()
                    val usableW = (w - pad * 2f).coerceAtLeast(1f)
                    val usableH = (h - pad * 2f).coerceAtLeast(1f)
                    val n = norm.size
                    if (n == 1) {
                        val y = pad + (1f - norm[0]) * usableH
                        drawCircle(color = lineColor, radius = 3.dp.toPx(), center = Offset(w / 2f, y))
                    } else {
                        val line = Path()
                        val fill = Path()
                        norm.forEachIndexed { i, v ->
                            val x = pad + usableW * i / (n - 1)
                            val y = pad + (1f - v) * usableH
                            if (i == 0) {
                                line.moveTo(x, y)
                                fill.moveTo(x, h)
                                fill.lineTo(x, y)
                            } else {
                                line.lineTo(x, y)
                                fill.lineTo(x, y)
                            }
                        }
                        fill.lineTo(w - pad, h)
                        fill.close()
                        drawPath(fill, color = fillColor)
                        drawPath(
                            line,
                            color = lineColor,
                            style = Stroke(
                                width = 2.dp.toPx(),
                                cap = StrokeCap.Round,
                                join = StrokeJoin.Round,
                            ),
                        )
                    }
                }
            }
        }
    }
}

/**
 * Спарклайн с несколькими сериями на общей шкале (этап 15): две линии RX/TX
 * сети в одной карточке, легенда и текущие значения в заголовке.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun SparkCardMulti(
    title: String,
    series: List<Pair<String, List<SamplePoint>>>,
    colors: List<Color>,
    isPct: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Card(onClick = onClick, modifier = modifier) {
        Column(Modifier.padding(12.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    title,
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                val current = series.joinToString(" · ") { (label, pts) ->
                    val last = DashboardMath.lastValue(pts)
                    val text = when {
                        last == null -> "—"
                        isPct -> DashboardMath.formatPct(last)
                        else -> DashboardMath.formatBytes((last * 1024).toLong()) + "/s"
                    }
                    "$label $text"
                }
                Text(current, style = MaterialTheme.typography.labelLarge)
            }
            Spacer(Modifier.height(2.dp))
            // Легенда: цветной маркер и подпись серии (RX/TX).
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                series.forEachIndexed { i, (label, _) ->
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Box(
                            Modifier
                                .size(width = 10.dp, height = 3.dp)
                                .background(colors.getOrElse(i) { MaterialTheme.colorScheme.primary }),
                        )
                        Spacer(Modifier.width(4.dp))
                        Text(
                            label,
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
            Spacer(Modifier.height(4.dp))
            val allValues = remember(series) {
                series.flatMap { it.second }.map { it.value }
            }
            if (allValues.isEmpty()) {
                Box(
                    modifier = Modifier.fillMaxWidth().height(48.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        stringResource(R.string.no_data),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            } else {
                val norms = remember(series) {
                    val min = allValues.min()
                    val max = allValues.max()
                    val range = max - min
                    series.map { (_, pts) ->
                        if (abs(range) < 1e-9) {
                            pts.map { 0.5f }
                        } else {
                            pts.map { ((it.value - min) / range).toFloat().coerceIn(0f, 1f) }
                        }
                    }
                }
                val primary = MaterialTheme.colorScheme.primary
                Canvas(modifier = Modifier.fillMaxWidth().height(48.dp)) {
                    val w = size.width
                    val h = size.height
                    val pad = 2.dp.toPx()
                    val usableW = (w - pad * 2f).coerceAtLeast(1f)
                    val usableH = (h - pad * 2f).coerceAtLeast(1f)
                    norms.forEachIndexed { idx, norm ->
                        if (norm.isEmpty()) return@forEachIndexed
                        val lineColor = colors.getOrElse(idx) { primary }
                        val n = norm.size
                        if (n == 1) {
                            val y = pad + (1f - norm[0]) * usableH
                            drawCircle(
                                color = lineColor,
                                radius = 3.dp.toPx(),
                                center = Offset(w / 2f, y),
                            )
                            return@forEachIndexed
                        }
                        val line = Path()
                        val fill = Path()
                        norm.forEachIndexed { i, v ->
                            val x = pad + usableW * i / (n - 1)
                            val y = pad + (1f - v) * usableH
                            if (i == 0) {
                                line.moveTo(x, y)
                                fill.moveTo(x, h)
                                fill.lineTo(x, y)
                            } else {
                                line.lineTo(x, y)
                                fill.lineTo(x, y)
                            }
                        }
                        fill.lineTo(w - pad, h)
                        fill.close()
                        if (idx == 0) {
                            drawPath(fill, color = lineColor.copy(alpha = 0.15f))
                        }
                        drawPath(
                            line,
                            color = lineColor,
                            style = Stroke(
                                width = 2.dp.toPx(),
                                cap = StrokeCap.Round,
                                join = StrokeJoin.Round,
                            ),
                        )
                    }
                }
            }
        }
    }
}

// --------------------------------------------------------------------- ВМ

@Composable
private fun VmSection(dash: DashboardUi, viewModel: MainViewModel, onOpenVm: (String) -> Unit) {
    OutlinedTextField(
        value = dash.vmQuery,
        onValueChange = viewModel::setVmQuery,
        placeholder = { Text(stringResource(R.string.vm_search_hint)) },
        leadingIcon = {
            Icon(painterResource(R.drawable.ic_search), contentDescription = null)
        },
        trailingIcon = if (dash.vmQuery.isNotEmpty()) {
            {
                IconButton(onClick = { viewModel.setVmQuery("") }) {
                    Icon(
                        painterResource(R.drawable.ic_close),
                        contentDescription = stringResource(R.string.cancel),
                    )
                }
            }
        } else {
            null
        },
        singleLine = true,
        modifier = Modifier.fillMaxWidth().testTag("vm_search"),
    )
    Spacer(Modifier.height(8.dp))
    Row(
        modifier = Modifier.horizontalScroll(rememberScrollState()),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        VmFilter.entries.forEach { f ->
            FilterChip(
                selected = dash.vmFilter == f,
                onClick = { viewModel.setVmFilter(f) },
                label = { Text(vmFilterLabel(f)) },
                modifier = Modifier.testTag("vm_filter_${f.name}"),
            )
        }
    }
    Spacer(Modifier.height(8.dp))
    val filtered = remember(dash.vms, dash.vmQuery, dash.vmFilter) {
        DashboardMath.filterVms(dash.vms, dash.vmQuery, dash.vmFilter)
    }
    if (filtered.isEmpty()) {
        Text(
            stringResource(R.string.dashboard_vms_empty),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    } else {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            filtered.forEach { vm ->
                // Этап 7: клик по карточке ВМ открывает карточку ВМ.
                VmCard(vm, onClick = { onOpenVm(vm.morId) })
            }
        }
    }
}

@Composable
private fun vmFilterLabel(filter: VmFilter): String = when (filter) {
    VmFilter.ALL -> stringResource(R.string.filter_all)
    VmFilter.RUNNING -> stringResource(R.string.filter_running)
    VmFilter.STOPPED -> stringResource(R.string.filter_stopped)
    VmFilter.SUSPENDED -> stringResource(R.string.filter_suspended)
}

@Composable
private fun vmColor(vm: VmRowUi): Color = when {
    vm.isRunning -> MaterialTheme.colorScheme.primary
    vm.isSuspended -> MaterialTheme.colorScheme.tertiary
    else -> MaterialTheme.colorScheme.outline
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun VmCard(vm: VmRowUi, onClick: () -> Unit) {
    val color = vmColor(vm)
    Card(onClick = onClick, modifier = Modifier.fillMaxWidth().testTag("vm_card_${vm.morId}")) {
        Column(Modifier.padding(12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                StatusDot(color)
                Spacer(Modifier.width(8.dp))
                Column(Modifier.weight(1f)) {
                    Text(
                        vm.name,
                        style = MaterialTheme.typography.titleSmall,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    if (vm.guestFullName.isNotBlank()) {
                        Text(
                            vm.guestFullName,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
                val stateText = when {
                    vm.isRunning -> stringResource(R.string.vm_powered_on)
                    vm.isSuspended -> stringResource(R.string.vm_suspended)
                    else -> stringResource(R.string.vm_powered_off)
                }
                Text(stateText, style = MaterialTheme.typography.labelMedium, color = color)
            }
            Spacer(Modifier.height(6.dp))
            val parts = mutableListOf<String>()
            if (vm.numCpu != null && vm.memoryMB != null) {
                parts += stringResource(R.string.vm_cpu_mem, vm.numCpu, vm.memoryMB)
            }
            vm.guestIp?.takeIf { it.isNotBlank() }?.let {
                parts += stringResource(R.string.vm_ip, it)
            }
            if (vm.toolsStatus.isNotBlank()) {
                parts += stringResource(R.string.vm_tools, vm.toolsStatus)
            }
            val snaps = vm.snapshotCount ?: 0
            if (snaps > 0) {
                parts += stringResource(R.string.vm_snapshots, snaps)
            }
            if (parts.isNotEmpty()) {
                Text(
                    parts.joinToString(" · "),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

// ------------------------------------------------------------------- сеть

/** Этап 15: секция Network — PNIC/VNIC/vSwitch, каждая строка кликабельна. */
@Composable
private fun NetworkCard(net: NetworkData) {
    var detail by remember { mutableStateOf<DetailDialogData?>(null) }
    Card(modifier = Modifier.fillMaxWidth()) {
        Column(
            Modifier.padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            if (net.pnics.isNotEmpty()) {
                Text(
                    stringResource(R.string.net_group_pnic),
                    style = MaterialTheme.typography.titleSmall,
                    color = MaterialTheme.colorScheme.primary,
                )
                net.pnics.forEach { p: PnicDto ->
                    val speed = p.linkSpeedMb?.let {
                        stringResource(R.string.net_link_speed_mbps, it)
                    }
                    val summary = listOfNotNull(
                        p.device.takeIf { it.isNotBlank() },
                        p.driver.takeIf { it.isNotBlank() },
                        speed,
                        p.mac.takeIf { it.isNotBlank() },
                    ).joinToString(" · ").ifBlank { "—" }
                    val rows = listOf(
                        stringResource(R.string.field_device) to p.device.ifBlank { "—" },
                        stringResource(R.string.field_mac) to p.mac.ifBlank { "—" },
                        stringResource(R.string.field_driver) to p.driver.ifBlank { "—" },
                        stringResource(R.string.field_pci) to p.pci.ifBlank { "—" },
                        stringResource(R.string.field_link_speed) to (speed ?: "—"),
                        stringResource(R.string.field_duplex) to p.duplex.ifBlank { "—" },
                        stringResource(R.string.field_wol) to stringResource(
                            if (p.wakeOnLanSupported) R.string.license_yes else R.string.license_no,
                        ),
                    )
                    val title = stringResource(R.string.net_group_pnic) + " · " +
                        p.device.ifBlank { "—" }
                    NetworkRow(summary) { detail = DetailDialogData(title, rows) }
                }
            }
            if (net.vnics.isNotEmpty()) {
                Text(
                    stringResource(R.string.net_group_vnic),
                    style = MaterialTheme.typography.titleSmall,
                    color = MaterialTheme.colorScheme.primary,
                )
                net.vnics.forEach { v: VnicDto ->
                    val ipText = v.ipAddress.joinToString(", ")
                    val subnetText = v.subnetMask.joinToString(", ")
                    val mtuText = if (v.mtu > 0) stringResource(R.string.net_mtu_value, v.mtu) else ""
                    val summary = listOfNotNull(
                        v.device.takeIf { it.isNotBlank() },
                        v.portgroup.takeIf { it.isNotBlank() },
                        ipText.takeIf { it.isNotBlank() },
                        v.mac.takeIf { it.isNotBlank() },
                        mtuText.takeIf { it.isNotBlank() },
                    ).joinToString(" · ").ifBlank { "—" }
                    val rows = listOf(
                        stringResource(R.string.field_device) to v.device.ifBlank { "—" },
                        stringResource(R.string.field_portgroup) to v.portgroup.ifBlank { "—" },
                        stringResource(R.string.field_mac) to v.mac.ifBlank { "—" },
                        stringResource(R.string.field_mtu) to v.mtu.toString(),
                        stringResource(R.string.field_dhcp) to stringResource(
                            if (v.dhcp) R.string.license_yes else R.string.license_no,
                        ),
                        stringResource(R.string.field_ip) to ipText.ifBlank { "—" },
                        stringResource(R.string.field_subnet) to subnetText.ifBlank { "—" },
                    )
                    val title = stringResource(R.string.net_group_vnic) + " · " +
                        v.device.ifBlank { "—" }
                    NetworkRow(summary) { detail = DetailDialogData(title, rows) }
                }
            }
            if (net.vswitches.isNotEmpty()) {
                Text(
                    stringResource(R.string.net_group_vswitch),
                    style = MaterialTheme.typography.titleSmall,
                    color = MaterialTheme.colorScheme.primary,
                )
                net.vswitches.forEach { s: VswitchDto ->
                    val uplinks = s.uplinks.joinToString(", ")
                    val portgroups = s.portgroups.joinToString(", ")
                    val mtuText = if (s.mtu > 0) stringResource(R.string.net_mtu_value, s.mtu) else ""
                    val summary = listOfNotNull(
                        s.name.takeIf { it.isNotBlank() },
                        mtuText.takeIf { it.isNotBlank() },
                        uplinks.takeIf { it.isNotBlank() },
                        portgroups.takeIf { it.isNotBlank() },
                    ).joinToString(" · ").ifBlank { "—" }
                    val rows = listOf(
                        stringResource(R.string.field_name) to s.name.ifBlank { "—" },
                        stringResource(R.string.field_mtu) to s.mtu.toString(),
                        stringResource(R.string.field_num_ports) to s.numPorts.toString(),
                        stringResource(R.string.field_num_ports_available) to
                            s.numPortsAvailable.toString(),
                        stringResource(R.string.field_uplinks) to uplinks.ifBlank { "—" },
                        stringResource(R.string.field_portgroups) to portgroups.ifBlank { "—" },
                    )
                    val title = stringResource(R.string.net_group_vswitch) + " · " +
                        s.name.ifBlank { "—" }
                    NetworkRow(summary) { detail = DetailDialogData(title, rows) }
                }
            }
        }
    }
    detail?.let { d -> DetailAlertDialog(d) { detail = null } }
}

/** Кликабельная строка сетевого адаптера/коммутатора. */
@Composable
private fun NetworkRow(summary: String, onClick: () -> Unit) {
    Text(
        summary,
        style = MaterialTheme.typography.bodySmall,
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(vertical = 4.dp),
    )
}

// --------------------------------------------------------------- хранилища

@Composable
private fun DatastoresCard(datastores: List<DatastoreRowUi>) {
    var detail by remember { mutableStateOf<DetailDialogData?>(null) }
    Card(modifier = Modifier.fillMaxWidth()) {
        Column(
            Modifier.padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            datastores.forEachIndexed { index, ds ->
                // Визуальное разделение хранилищ.
                if (index > 0) {
                    HorizontalDivider()
                }
                val typeText = ds.type.ifBlank { "—" }
                val accessibleText = stringResource(
                    if (ds.accessible) R.string.license_yes else R.string.license_no,
                )
                // Для недоступного хранилища usedPct не рассчитываем — показываем 0%.
                val usedText = if (ds.accessible) {
                    ds.usedPct?.let { DashboardMath.formatPct(it) } ?: "—"
                } else {
                    "0%"
                }
                val rows = listOf(
                    stringResource(R.string.field_name) to ds.name,
                    stringResource(R.string.field_type) to typeText,
                    stringResource(R.string.field_capacity) to
                        DashboardMath.formatBytes(ds.capacityBytes),
                    stringResource(R.string.field_free) to DashboardMath.formatBytes(ds.freeBytes),
                    stringResource(R.string.field_used) to usedText,
                    stringResource(R.string.field_accessible) to accessibleText,
                )
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable { detail = DetailDialogData(ds.name, rows) }
                        .padding(vertical = 2.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    Text(
                        stringResource(
                            R.string.datastore_line,
                            ds.name,
                            typeText,
                            DashboardMath.formatBytes(ds.freeBytes),
                            DashboardMath.formatBytes(ds.capacityBytes),
                        ),
                        style = MaterialTheme.typography.bodySmall,
                    )
                    if (!ds.accessible) {
                        // Недоступное хранилище: пустой трек без прогресса.
                        LinearProgressIndicator(
                            progress = { 0f },
                            modifier = Modifier.fillMaxWidth(),
                        )
                        Text(
                            stringResource(R.string.datastore_inaccessible_line),
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.error,
                        )
                    } else {
                        val pct = ds.usedPct
                        if (pct != null) {
                            LinearProgressIndicator(
                                progress = { (pct / 100.0).toFloat() },
                                modifier = Modifier.fillMaxWidth(),
                            )
                        }
                    }
                }
            }
        }
    }
    detail?.let { d -> DetailAlertDialog(d) { detail = null } }
}

// ---------------------------------------------------------------- действия

@Composable
private fun ActionsCard(state: MainUiState, viewModel: MainViewModel) {
    Card(modifier = Modifier.fillMaxWidth()) {
        Column(
            Modifier.padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            // Этап 15: Disconnect — только в шапке, Export CSV убран.
            Row(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Button(
                    onClick = viewModel::collect,
                    enabled = state.connected && !state.busy,
                    modifier = Modifier.weight(1f),
                ) {
                    Text(stringResource(R.string.btn_collect))
                }
                OutlinedButton(
                    onClick = viewModel::exportJson,
                    enabled = state.summary != null && !state.busy,
                    modifier = Modifier.weight(1f),
                ) {
                    Text(stringResource(R.string.btn_export_json))
                }
            }
            if (BuildConfig.DEBUG) {
                OutlinedButton(
                    onClick = viewModel::openDebug,
                    enabled = !state.busy,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text(stringResource(R.string.btn_debug))
                }
            }
        }
    }
}

/** JSON результата «Собрать»: свёрнут по умолчанию, внутри выбор + копирование/шаринг. */
@Composable
private fun ResultCard(json: String, viewModel: MainViewModel) {
    var expanded by remember(json) { mutableStateOf(false) }
    Card(modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("result_toggle")
                    .clickable { expanded = !expanded },
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(
                    painterResource(if (expanded) R.drawable.ic_close else R.drawable.ic_add),
                    contentDescription = null,
                    modifier = Modifier.size(18.dp),
                )
                Spacer(Modifier.width(8.dp))
                Text(
                    stringResource(
                        if (expanded) R.string.result_hide_json else R.string.result_show_json,
                    ),
                    style = MaterialTheme.typography.labelLarge,
                )
            }
            if (expanded) {
                SelectionContainer {
                    Text(
                        json,
                        fontFamily = FontFamily.Monospace,
                        fontSize = 11.sp,
                    )
                }
                Row(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    OutlinedButton(
                        onClick = viewModel::copyResult,
                        modifier = Modifier.weight(1f),
                    ) {
                        Text(stringResource(R.string.btn_copy))
                    }
                    OutlinedButton(
                        onClick = viewModel::shareResult,
                        modifier = Modifier.weight(1f),
                    ) {
                        Text(stringResource(R.string.btn_share))
                    }
                }
            }
        }
    }
}
