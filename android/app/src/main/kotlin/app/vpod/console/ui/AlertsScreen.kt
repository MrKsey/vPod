package app.vpod.console.ui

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
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExposedDropdownMenu
import androidx.compose.material3.ExposedDropdownMenuAnchorType
import androidx.compose.material3.ExposedDropdownMenuBox
import androidx.compose.material3.ExposedDropdownMenuDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.PrimaryTabRow
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
import androidx.compose.material3.Tab
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.vpod.console.R
import app.vpod.console.data.AlertFormat
import app.vpod.console.data.AlertMath
import app.vpod.console.data.EntityTypes
import java.util.Locale

/** Правило алерта для экрана (этап 8): подписи уже сформированы. */
data class AlertRuleUi(
    val id: Long,
    val entityType: String,
    val metricKey: String,
    val comparator: String,
    val threshold: Double,
    val durationSec: Int,
    val severity: String,
    val enabled: Boolean,
    val system: Boolean,
    val title: String,
    val subtitle: String,
)

/** Срабатывание алерта для экрана (активные и история). */
data class AlertEventUi(
    val id: Long,
    val ruleId: Long,
    val title: String,
    val entityName: String,
    val startedAt: Long,
    val resolvedAt: Long?,
    val peakValue: Double?,
    val state: String,
    val severity: String,
    val active: Boolean,
    val systemRule: Boolean,
)

/** Состояние экрана «Алерты» (этап 8): правила, активные и история из Room. */
data class AlertsUi(
    val hostId: String,
    val found: Boolean = false,
    val loading: Boolean = false,
    val refreshing: Boolean = false,
    val title: String = "",
    val rules: List<AlertRuleUi> = emptyList(),
    val active: List<AlertEventUi> = emptyList(),
    val history: List<AlertEventUi> = emptyList(),
    val metricOptions: List<String> = emptyList(),
    val vmMetricOptions: List<String> = emptyList(),
    val stale: Boolean = false,
    val lastSuccessAt: Long? = null,
    val connected: Boolean = false,
)

/**
 * Этап 8 (разделы 9, 11 ТЗ): локальные алерты хоста — активные срабатывания,
 * история и правила порогов (включая встроенные «Host unreachable» и
 * «Critical event»). Оценка выполняется после каждого опроса; уведомления —
 * локальные, без push и сервера. Данные читаются из Room.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AlertsScreen(
    state: MainUiState,
    viewModel: MainViewModel,
    hostId: String,
    onBack: () -> Unit,
) {
    LaunchedEffect(hostId) { viewModel.openAlerts(hostId) }
    val al = state.alerts?.takeIf { it.hostId == hostId }
    var tab by rememberSaveable { mutableIntStateOf(0) }
    var showAdd by rememberSaveable { mutableStateOf(false) }
    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Column {
                        Text(stringResource(R.string.alerts_title))
                        if (al != null && al.found && al.title.isNotBlank()) {
                            Text(
                                al.title,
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
                    IconButton(onClick = viewModel::refreshAlerts) {
                        Icon(
                            painterResource(R.drawable.ic_refresh),
                            contentDescription = stringResource(R.string.cd_refresh),
                        )
                    }
                },
            )
        },
    ) { padding ->
        if (al == null) {
            Box(
                modifier = Modifier.fillMaxSize().padding(padding),
                contentAlignment = Alignment.Center,
            ) {
                CircularProgressIndicator()
            }
            return@Scaffold
        }
        if (!al.found) {
            Box(
                modifier = Modifier.fillMaxSize().padding(padding),
                contentAlignment = Alignment.Center,
            ) {
                Text(stringResource(R.string.dashboard_not_found))
            }
            return@Scaffold
        }
        PullToRefreshBox(
            isRefreshing = al.refreshing,
            onRefresh = viewModel::refreshAlerts,
            modifier = Modifier.fillMaxSize().padding(padding),
        ) {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .testTag("alerts_content")
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 16.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                if (!state.online) {
                    OfflineBanner()
                }
                if (al.loading) {
                    LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                }
                PrimaryTabRow(selectedTabIndex = tab, modifier = Modifier.testTag("alerts_tabs")) {
                    Tab(
                        selected = tab == 0,
                        onClick = { tab = 0 },
                        text = { Text(stringResource(R.string.alerts_tab_active, al.active.size)) },
                        modifier = Modifier.testTag("alerts_tab_active"),
                    )
                    Tab(
                        selected = tab == 1,
                        onClick = { tab = 1 },
                        text = { Text(stringResource(R.string.alerts_tab_history, al.history.size)) },
                        modifier = Modifier.testTag("alerts_tab_history"),
                    )
                    Tab(
                        selected = tab == 2,
                        onClick = { tab = 2 },
                        text = { Text(stringResource(R.string.alerts_tab_rules, al.rules.size)) },
                        modifier = Modifier.testTag("alerts_tab_rules"),
                    )
                }
                when (tab) {
                    0 -> ActiveList(al.active)
                    1 -> HistoryList(al.history)
                    else -> RulesList(al, viewModel, onAdd = { showAdd = true })
                }
                Text(
                    stringResource(R.string.alerts_note),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                state.error?.let { err ->
                    ErrorCard(err)
                }
                Spacer(Modifier.height(24.dp))
            }
        }
    }
    if (showAdd && al != null) {
        AddRuleDialog(
            hostMetricOptions = al.metricOptions,
            vmMetricOptions = al.vmMetricOptions,
            onDismiss = { showAdd = false },
            onAdd = { entityType, metricKey, comparator, threshold, durationSec, severity ->
                viewModel.addAlertRule(entityType, metricKey, comparator, threshold, durationSec, severity)
                showAdd = false
            },
        )
    }
}

@Composable
private fun alertColor(severity: String): Color = when (severity.trim().lowercase()) {
    "critical" -> MaterialTheme.colorScheme.error
    "warning" -> MaterialTheme.colorScheme.tertiary
    else -> MaterialTheme.colorScheme.primary
}

@Composable
private fun AlertEventCard(ev: AlertEventUi) {
    val ctx = LocalContext.current
    val color = alertColor(ev.severity)
    Card(modifier = Modifier.fillMaxWidth().testTag("alert_event_${ev.id}")) {
        Row(Modifier.padding(12.dp), verticalAlignment = Alignment.Top) {
            StatusDot(color, Modifier.padding(top = 4.dp))
            Spacer(Modifier.width(8.dp))
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(ev.title, style = MaterialTheme.typography.titleSmall, modifier = Modifier.weight(1f))
                    Spacer(Modifier.width(8.dp))
                    Text(
                        AlertFormat.stateLabel(ctx, ev.state),
                        style = MaterialTheme.typography.labelSmall,
                        color = if (ev.active) color else MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                if (ev.entityName.isNotBlank()) {
                    Text(
                        ev.entityName,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                val started = Stage7Math.formatEventTime(ev.startedAt)
                val resolved = ev.resolvedAt?.let { Stage7Math.formatEventTime(it) }
                Text(
                    if (resolved != null) {
                        stringResource(R.string.alerts_resolved_at, started, resolved)
                    } else {
                        stringResource(R.string.alerts_active_since, started)
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                ev.peakValue?.let { peak ->
                    val text = if (ev.systemRule) {
                        if (ev.title == ctx.getString(R.string.alert_rule_event_critical)) {
                            Stage7Math.formatEventTime(peak.toLong())
                        } else {
                            "—"
                        }
                    } else {
                        String.format(Locale.US, "%.2f", peak)
                    }
                    Text(
                        stringResource(R.string.alerts_peak, text),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
    }
}

@Composable
private fun ActiveList(active: List<AlertEventUi>) {
    if (active.isEmpty()) {
        Text(
            stringResource(R.string.alerts_empty_active),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.testTag("alerts_empty_active"),
        )
        return
    }
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        active.forEach { AlertEventCard(it) }
    }
}

@Composable
private fun HistoryList(history: List<AlertEventUi>) {
    if (history.isEmpty()) {
        Text(
            stringResource(R.string.alerts_empty_history),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.testTag("alerts_empty_history"),
        )
        return
    }
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        history.forEach { AlertEventCard(it) }
    }
}

@Composable
private fun RulesList(al: AlertsUi, viewModel: MainViewModel, onAdd: () -> Unit) {
    OutlinedButton(
        onClick = onAdd,
        modifier = Modifier.fillMaxWidth().testTag("alert_add_rule"),
    ) {
        Text(stringResource(R.string.alerts_rule_add))
    }
    if (al.rules.isEmpty()) {
        Text(
            stringResource(R.string.alerts_rules_empty),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        return
    }
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        al.rules.forEach { rule ->
            Card(modifier = Modifier.fillMaxWidth().testTag("alert_rule_${rule.id}")) {
                Row(
                    Modifier.padding(12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Text(rule.title, style = MaterialTheme.typography.titleSmall)
                        Text(
                            rule.subtitle,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    Switch(
                        checked = rule.enabled,
                        onCheckedChange = { viewModel.setAlertRuleEnabled(rule.id, it) },
                        modifier = Modifier.testTag("alert_rule_switch_${rule.id}"),
                    )
                    Spacer(Modifier.width(4.dp))
                    IconButton(
                        onClick = { viewModel.deleteAlertRule(rule.id) },
                        modifier = Modifier.testTag("alert_rule_delete_${rule.id}"),
                    ) {
                        Icon(
                            painterResource(R.drawable.ic_close),
                            contentDescription = stringResource(R.string.alert_rule_delete),
                        )
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun AddRuleDialog(
    hostMetricOptions: List<String>,
    vmMetricOptions: List<String>,
    onDismiss: () -> Unit,
    onAdd: (String, String, String, Double, Int, String) -> Unit,
) {
    var entityType by remember { mutableStateOf(EntityTypes.HOST_SYSTEM) }
    val metricOptions = if (entityType == EntityTypes.VIRTUAL_MACHINE) vmMetricOptions else hostMetricOptions
    var metricKey by remember { mutableStateOf(hostMetricOptions.firstOrNull().orEmpty()) }
    var metricMenu by remember { mutableStateOf(false) }
    var comparator by remember { mutableStateOf("gt") }
    var threshold by remember { mutableStateOf("80") }
    var duration by remember { mutableStateOf("0") }
    var severity by remember { mutableStateOf("warning") }
    var error by remember { mutableStateOf<String?>(null) }
    val requiredFieldError = stringResource(R.string.alert_rule_error_required)
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.alerts_rule_add)) },
        text = {
            Column(
                Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Text(stringResource(R.string.alert_new_entity), style = MaterialTheme.typography.labelLarge)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    listOf(EntityTypes.HOST_SYSTEM to R.string.alert_entity_host, EntityTypes.VIRTUAL_MACHINE to R.string.alert_entity_vm)
                        .forEach { (type, labelRes) ->
                            FilterChip(
                                selected = entityType == type,
                                onClick = {
                                    entityType = type
                                    val list = if (type == EntityTypes.VIRTUAL_MACHINE) vmMetricOptions else hostMetricOptions
                                    if (metricKey !in list) metricKey = list.firstOrNull().orEmpty()
                                },
                                label = { Text(stringResource(labelRes)) },
                            )
                        }
                }
                // Этап 15: выбор метрики из выпадающего списка вместо ручного ввода.
                ExposedDropdownMenuBox(
                    expanded = metricMenu,
                    onExpandedChange = { metricMenu = !metricMenu },
                ) {
                    OutlinedTextField(
                        value = metricKey,
                        onValueChange = {},
                        readOnly = true,
                        label = { Text(stringResource(R.string.alert_new_metric)) },
                        singleLine = true,
                        trailingIcon = { ExposedDropdownMenuDefaults.TrailingIcon(expanded = metricMenu) },
                        modifier = Modifier
                            .menuAnchor(ExposedDropdownMenuAnchorType.PrimaryNotEditable)
                            .fillMaxWidth()
                            .testTag("alert_metric_input"),
                    )
                    ExposedDropdownMenu(
                        expanded = metricMenu,
                        onDismissRequest = { metricMenu = false },
                    ) {
                        if (metricOptions.isEmpty()) {
                            DropdownMenuItem(
                                text = { Text("—", color = MaterialTheme.colorScheme.onSurfaceVariant) },
                                onClick = { metricMenu = false },
                                enabled = false,
                            )
                        }
                        metricOptions.forEach { key ->
                            DropdownMenuItem(
                                text = { Text(key) },
                                onClick = {
                                    metricKey = key
                                    metricMenu = false
                                },
                                modifier = Modifier.testTag("alert_metric_option_$key"),
                            )
                        }
                    }
                }
                Text(stringResource(R.string.alert_new_comparator), style = MaterialTheme.typography.labelLarge)
                Row(
                    modifier = Modifier.horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    AlertMath.COMPARATORS.forEach { c ->
                        FilterChip(
                            selected = comparator == c,
                            onClick = { comparator = c },
                            label = { Text(AlertMath.conditionText(c, 0.0).substringBefore(" ")) },
                        )
                    }
                }
                OutlinedTextField(
                    value = threshold,
                    onValueChange = { threshold = it },
                    label = { Text(stringResource(R.string.alert_new_threshold)) },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                    modifier = Modifier.fillMaxWidth().testTag("alert_threshold_input"),
                )
                OutlinedTextField(
                    value = duration,
                    onValueChange = { s -> if (s.length <= 6 && s.all { it.isDigit() }) duration = s },
                    label = { Text(stringResource(R.string.alert_new_duration)) },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    modifier = Modifier.fillMaxWidth(),
                )
                Text(stringResource(R.string.alert_new_severity), style = MaterialTheme.typography.labelLarge)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    listOf(
                        "info" to R.string.alert_severity_info,
                        "warning" to R.string.alert_severity_warning,
                        "critical" to R.string.alert_severity_critical,
                    ).forEach { (sev, labelRes) ->
                        FilterChip(
                            selected = severity == sev,
                            onClick = { severity = sev },
                            label = { Text(stringResource(labelRes)) },
                        )
                    }
                }
                error?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }
            }
        },
        confirmButton = {
            Button(
                onClick = {
                    val th = threshold.trim().replace(',', '.').toDoubleOrNull()
                    val dur = duration.toIntOrNull() ?: 0
                    if (metricKey.trim().isEmpty() || th == null || th.isNaN()) {
                        error = requiredFieldError
                    } else {
                        onAdd(entityType, metricKey.trim(), comparator, th, dur, severity)
                    }
                },
                modifier = Modifier.testTag("alert_rule_save"),
            ) {
                Text(stringResource(R.string.btn_save))
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text(stringResource(R.string.cancel))
            }
        },
    )
}
