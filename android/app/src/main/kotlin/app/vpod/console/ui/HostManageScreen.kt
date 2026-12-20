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
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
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
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.vpod.console.R

/** Файлы журналов из whitelist ssh.logs / host.logs.tail (vspherecore/internal/ssh/ssh.go). */
private val HOST_LOG_FILES = listOf(
    "vmkernel.log", "hostd.log", "vobd.log", "vmkwarning.log", "vmksummary.log",
    "syslog.log", "auth.log", "shell.log", "vpxa.log", "fdm.log", "esxupdate.log",
)

/** Варианты числа строк для хвоста журнала. */
private val HOST_LOG_LINE_OPTIONS = listOf(200, 500, 1000)

private val LIST_SPLIT_RE = Regex("[,\\s]+")

/** Разбор списка через запятую/пробелы (NTP-серверы и т.п.). */
private fun parseList(raw: String): List<String> =
    raw.split(LIST_SPLIT_RE).map { it.trim() }.filter { it.isNotEmpty() }

/**
 * Этап 14 (Приложения В и Д ТЗ): экран управления хостом.
 * Вкладки Power, Services, System, Logs. Сетевых вызовов нет —
 * только колбэки [HostManageActions], которые выполняет ViewModel.
 * Поддержка SSH остаётся внутренним движком и в UI не отображается.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun HostManageScreen(
    ui: HostManageUi?,
    online: Boolean,
    actions: HostManageActions,
    onBack: () -> Unit,
) {
    var tab by rememberSaveable { mutableIntStateOf(0) }
    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Column {
                        Text(stringResource(R.string.host_manage_title))
                        if (ui != null && ui.found && ui.title.isNotBlank()) {
                            Text(
                                ui.title,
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
                    IconButton(onClick = actions.refresh) {
                        Icon(
                            painterResource(R.drawable.ic_refresh),
                            contentDescription = stringResource(R.string.cd_refresh),
                        )
                    }
                },
            )
        },
    ) { padding ->
        if (ui == null) {
            Box(
                modifier = Modifier.fillMaxSize().padding(padding),
                contentAlignment = Alignment.Center,
            ) {
                CircularProgressIndicator()
            }
            return@Scaffold
        }
        if (!ui.found) {
            Box(
                modifier = Modifier.fillMaxSize().padding(padding),
                contentAlignment = Alignment.Center,
            ) {
                Text(stringResource(R.string.dashboard_not_found))
            }
            return@Scaffold
        }
        PullToRefreshBox(
            isRefreshing = ui.refreshing,
            onRefresh = actions.refresh,
            modifier = Modifier.fillMaxSize().padding(padding),
        ) {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .testTag("host_manage_screen")
                    // Вкладка Logs занимает всю высоту: поле вывода лога
                    // расширяется до низа экрана (без внешней прокрутки).
                    .then(if (tab == 3) Modifier else Modifier.verticalScroll(rememberScrollState()))
                    .padding(
                        start = 16.dp,
                        end = 16.dp,
                        top = 8.dp,
                        bottom = if (tab == 3) 0.dp else 8.dp,
                    ),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                if (!online) {
                    OfflineBanner()
                }
                if (ui.loading) {
                    LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                }
                ui.busyAction?.takeIf { it.isNotBlank() }?.let { action ->
                    Text(
                        stringResource(R.string.host_manage_busy, action),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.testTag("host_manage_busy"),
                    )
                }
                ui.message?.takeIf { it.isNotBlank() }?.let { message ->
                    Card(modifier = Modifier.fillMaxWidth().testTag("host_manage_message")) {
                        Row(
                            modifier = Modifier.padding(12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                message,
                                style = MaterialTheme.typography.bodySmall,
                                modifier = Modifier.weight(1f),
                            )
                            IconButton(
                                onClick = actions.clearMessage,
                                modifier = Modifier.testTag("host_manage_message_close"),
                            ) {
                                Icon(
                                    painterResource(R.drawable.ic_close),
                                    contentDescription = stringResource(R.string.host_manage_message_close),
                                )
                            }
                        }
                    }
                }
                PrimaryTabRow(selectedTabIndex = tab, modifier = Modifier.testTag("host_manage_tabs")) {
                    Tab(
                        selected = tab == 0,
                        onClick = { tab = 0 },
                        text = {
                            Text(
                                stringResource(R.string.host_manage_tab_power),
                                fontSize = 13.sp,
                                maxLines = 1,
                                softWrap = false,
                            )
                        },
                        modifier = Modifier.testTag("host_power_tab"),
                    )
                    Tab(
                        selected = tab == 1,
                        onClick = { tab = 1 },
                        text = {
                            Text(
                                stringResource(R.string.host_manage_tab_services),
                                fontSize = 13.sp,
                                maxLines = 1,
                                softWrap = false,
                            )
                        },
                        modifier = Modifier.testTag("host_services_tab"),
                    )
                    Tab(
                        selected = tab == 2,
                        onClick = { tab = 2 },
                        text = {
                            Text(
                                stringResource(R.string.host_manage_tab_system),
                                fontSize = 13.sp,
                                maxLines = 1,
                                softWrap = false,
                            )
                        },
                        modifier = Modifier.testTag("host_system_tab"),
                    )
                    Tab(
                        selected = tab == 3,
                        onClick = { tab = 3 },
                        text = {
                            Text(
                                stringResource(R.string.host_manage_tab_logs),
                                fontSize = 13.sp,
                                maxLines = 1,
                                softWrap = false,
                            )
                        },
                        modifier = Modifier.testTag("host_logs_tab"),
                    )
                }
                when (tab) {
                    0 -> PowerTab(ui, actions)
                    1 -> ServicesTab(ui, actions)
                    2 -> SystemTab(ui, actions)
                    else -> LogsTab(ui, actions, Modifier.weight(1f).fillMaxWidth())
                }
                ui.error?.let { err ->
                    ErrorCard(err)
                }
                // На вкладке Logs поле вывода лога доходит до самого низа экрана.
                if (tab != 3) {
                    Spacer(Modifier.height(24.dp))
                }
            }
        }
    }
}

// ------------------------------------------------------------------ Power

@Composable
private fun PowerTab(ui: HostManageUi, actions: HostManageActions) {
    val busy = ui.busyAction != null
    Column(
        verticalArrangement = Arrangement.spacedBy(10.dp),
        modifier = Modifier.testTag("host_power_panel"),
    ) {
        Card(modifier = Modifier.fillMaxWidth().testTag("host_power_maintenance_card")) {
            Column(
                modifier = Modifier.padding(12.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(
                    stringResource(R.string.host_power_maintenance_title),
                    style = MaterialTheme.typography.titleSmall,
                    color = MaterialTheme.colorScheme.primary,
                )
                val color = when (ui.inMaintenanceMode) {
                    true -> MaterialTheme.colorScheme.tertiary
                    false -> MaterialTheme.colorScheme.primary
                    null -> MaterialTheme.colorScheme.outline
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    StatusDot(color)
                    Spacer(Modifier.width(8.dp))
                    Text(
                        when (ui.inMaintenanceMode) {
                            true -> stringResource(R.string.host_power_in_maintenance)
                            false -> stringResource(R.string.host_power_not_in_maintenance)
                            null -> stringResource(R.string.host_power_maintenance_unknown)
                        },
                        style = MaterialTheme.typography.bodyMedium,
                        color = color,
                        modifier = Modifier.testTag("host_power_maintenance_status"),
                    )
                }
                if (ui.inMaintenanceMode != true) {
                    Button(
                        onClick = actions.enterMaintenance,
                        enabled = !busy,
                        modifier = Modifier.fillMaxWidth().testTag("host_enter_maintenance_button"),
                    ) {
                        Text(stringResource(R.string.host_power_enter))
                    }
                }
                if (ui.inMaintenanceMode == true) {
                    OutlinedButton(
                        onClick = actions.exitMaintenance,
                        enabled = !busy,
                        modifier = Modifier.fillMaxWidth().testTag("host_exit_maintenance_button"),
                    ) {
                        Text(stringResource(R.string.host_power_exit))
                    }
                }
            }
        }
        PowerActionsCard(ui, actions)
        ui.task?.let { task ->
            TaskCard(task)
        }
    }
}

@Composable
private fun PowerActionsCard(ui: HostManageUi, actions: HostManageActions) {
    val busy = ui.busyAction != null
    var rebootStep by remember { mutableIntStateOf(0) }
    var rebootReason by remember { mutableStateOf("") }
    var shutdownStep by remember { mutableIntStateOf(0) }
    Card(modifier = Modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier.padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            OutlinedButton(
                onClick = {
                    rebootReason = ""
                    rebootStep = 1
                },
                enabled = !busy,
                modifier = Modifier.fillMaxWidth().testTag("host_reboot_button"),
            ) {
                Text(stringResource(R.string.host_power_reboot))
            }
            OutlinedButton(
                onClick = { shutdownStep = 1 },
                enabled = !busy,
                modifier = Modifier.fillMaxWidth().testTag("host_shutdown_button"),
            ) {
                Text(stringResource(R.string.host_power_shutdown))
            }
        }
    }
    if (rebootStep == 1) {
        AlertDialog(
            onDismissRequest = { rebootStep = 0 },
            title = { Text(stringResource(R.string.host_power_reboot)) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(stringResource(R.string.host_power_reboot_warning))
                    OutlinedTextField(
                        value = rebootReason,
                        onValueChange = { rebootReason = it },
                        label = { Text(stringResource(R.string.host_power_reboot_reason)) },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth().testTag("host_reboot_reason"),
                    )
                }
            },
            confirmButton = {
                TextButton(
                    onClick = { rebootStep = 2 },
                    modifier = Modifier.testTag("host_reboot_continue_button"),
                ) {
                    Text(stringResource(R.string.host_power_continue))
                }
            },
            dismissButton = {
                TextButton(onClick = { rebootStep = 0 }) {
                    Text(stringResource(R.string.cancel))
                }
            },
        )
    }
    if (rebootStep == 2) {
        AlertDialog(
            onDismissRequest = { rebootStep = 0 },
            title = { Text(stringResource(R.string.host_power_reboot_confirm_title)) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(stringResource(R.string.host_power_reboot_warning))
                    Text(stringResource(R.string.host_power_reboot_confirm_text))
                }
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        val reason = rebootReason.trim()
                        rebootStep = 0
                        actions.rebootHost(reason)
                    },
                    modifier = Modifier.testTag("host_reboot_confirm_button"),
                ) {
                    Text(
                        stringResource(R.string.host_power_reboot),
                        color = MaterialTheme.colorScheme.error,
                    )
                }
            },
            dismissButton = {
                TextButton(onClick = { rebootStep = 0 }) {
                    Text(stringResource(R.string.cancel))
                }
            },
        )
    }
    if (shutdownStep == 1) {
        AlertDialog(
            onDismissRequest = { shutdownStep = 0 },
            title = { Text(stringResource(R.string.host_power_shutdown)) },
            text = { Text(stringResource(R.string.host_power_shutdown_warning)) },
            confirmButton = {
                TextButton(
                    onClick = { shutdownStep = 2 },
                    modifier = Modifier.testTag("host_shutdown_continue_button"),
                ) {
                    Text(stringResource(R.string.host_power_continue))
                }
            },
            dismissButton = {
                TextButton(onClick = { shutdownStep = 0 }) {
                    Text(stringResource(R.string.cancel))
                }
            },
        )
    }
    if (shutdownStep == 2) {
        AlertDialog(
            onDismissRequest = { shutdownStep = 0 },
            title = { Text(stringResource(R.string.host_power_shutdown_confirm_title)) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(stringResource(R.string.host_power_shutdown_warning))
                    Text(stringResource(R.string.host_power_shutdown_confirm_text))
                }
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        shutdownStep = 0
                        actions.shutdownHost()
                    },
                    modifier = Modifier.testTag("host_shutdown_confirm_button"),
                ) {
                    Text(
                        stringResource(R.string.host_power_shutdown),
                        color = MaterialTheme.colorScheme.error,
                    )
                }
            },
            dismissButton = {
                TextButton(onClick = { shutdownStep = 0 }) {
                    Text(stringResource(R.string.cancel))
                }
            },
        )
    }
}

@Composable
private fun TaskCard(task: TaskUi) {
    Card(modifier = Modifier.fillMaxWidth().testTag("host_power_task")) {
        Column(
            modifier = Modifier.padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Text(
                stringResource(R.string.host_power_task_title),
                style = MaterialTheme.typography.titleSmall,
                color = MaterialTheme.colorScheme.primary,
            )
            if (task.action.isNotBlank()) {
                Text(
                    stringResource(R.string.host_power_task_action, task.action),
                    style = MaterialTheme.typography.bodySmall,
                )
            }
            val stateColor = when (task.state.lowercase()) {
                "success" -> MaterialTheme.colorScheme.primary
                "error" -> MaterialTheme.colorScheme.error
                else -> MaterialTheme.colorScheme.tertiary
            }
            Text(
                stringResource(R.string.host_power_task_state, task.state.ifBlank { "—" }),
                style = MaterialTheme.typography.bodySmall,
                color = stateColor,
                modifier = Modifier.testTag("host_power_task_state"),
            )
            if (task.progress > 0 || task.state.equals("running", ignoreCase = true)) {
                LinearProgressIndicator(
                    progress = { task.progress.coerceIn(0, 100) / 100f },
                    modifier = Modifier.fillMaxWidth(),
                )
                Text(
                    stringResource(R.string.host_power_task_progress, task.progress),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            if (task.durationMs > 0) {
                Text(
                    stringResource(R.string.host_power_task_duration, task.durationMs),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            if (task.errorMsg.isNotBlank()) {
                Text(
                    stringResource(R.string.host_power_task_error, task.errorMsg),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                )
            }
        }
    }
}

// --------------------------------------------------------------- Services

@Composable
private fun ServicesTab(ui: HostManageUi, actions: HostManageActions) {
    val busy = ui.busyAction != null
    Column(
        verticalArrangement = Arrangement.spacedBy(10.dp),
        modifier = Modifier.testTag("host_services_panel"),
    ) {
        if (!ui.servicesLoaded) {
            if (busy) {
                LinearProgressIndicator(modifier = Modifier.fillMaxWidth().testTag("host_services_progress"))
            }
            Card(modifier = Modifier.fillMaxWidth()) {
                Column(
                    modifier = Modifier.padding(12.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text(
                        stringResource(R.string.host_svc_not_loaded),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Button(
                        onClick = actions.loadServices,
                        enabled = !busy,
                        modifier = Modifier.fillMaxWidth().testTag("host_services_load_button"),
                    ) {
                        Text(stringResource(R.string.host_svc_load))
                    }
                }
            }
            return@Column
        }
        if (ui.services.isEmpty()) {
            Text(
                stringResource(R.string.host_svc_empty),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.testTag("host_services_empty"),
            )
            return@Column
        }
        ui.services.forEach { svc ->
            Card(modifier = Modifier.fillMaxWidth().testTag("host_service_${svc.id}")) {
                Row(
                    modifier = Modifier.padding(12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(Modifier.weight(1f)) {
                        Text(
                            svc.label.ifBlank { svc.id },
                            style = MaterialTheme.typography.titleSmall,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Text(
                            stringResource(R.string.host_svc_id, svc.id),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    Switch(
                        checked = svc.running,
                        onCheckedChange = { enabled -> actions.setService(svc.id, enabled) },
                        enabled = !busy,
                        modifier = Modifier.testTag("host_service_switch_${svc.id}"),
                    )
                }
            }
        }
    }
}

// ----------------------------------------------------------------- System

@Composable
private fun SystemTab(ui: HostManageUi, actions: HostManageActions) {
    Column(
        verticalArrangement = Arrangement.spacedBy(10.dp),
        modifier = Modifier.testTag("host_system_panel"),
    ) {
        NtpCard(ui, actions)
        StorageRescanCard(ui, actions)
        SnmpCard(ui, actions)
        // Форма добавления локальной учётной записи — в самом низу вкладки.
        AddAccountCard(ui, actions)
    }
}

@Composable
private fun NtpCard(ui: HostManageUi, actions: HostManageActions) {
    val ntp = ui.ntp
    var enabled by rememberSaveable { mutableStateOf(false) }
    var serversRaw by rememberSaveable { mutableStateOf("") }
    var error by remember { mutableStateOf<String?>(null) }
    val errRequired = stringResource(R.string.host_sys_ntp_required)
    val busy = ui.busyAction != null
    // Актуальные значения с хоста (host.datetime.get): заполняем форму при загрузке.
    LaunchedEffect(ui.hostId, ntp) {
        if (ntp.loaded) {
            enabled = ntp.enabled ?: ntp.ntpdRunning ?: false
            serversRaw = ntp.servers.joinToString(", ")
            error = null
        }
    }
    Card(modifier = Modifier.fillMaxWidth().testTag("host_sys_ntp_card")) {
        Column(
            modifier = Modifier.padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(
                stringResource(R.string.host_sys_ntp_title),
                style = MaterialTheme.typography.titleSmall,
                color = MaterialTheme.colorScheme.primary,
            )
            if (!ntp.loaded) {
                Text(
                    stringResource(R.string.host_sys_not_loaded),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.testTag("host_sys_ntp_loading"),
                )
            } else {
                ntp.ntpdRunning?.let { running ->
                    Text(
                        stringResource(
                            R.string.host_sys_ntp_service,
                            stringResource(
                                if (running) R.string.host_sys_ntp_running else R.string.host_sys_ntp_stopped,
                            ),
                        ),
                        style = MaterialTheme.typography.bodySmall,
                        color = statusColor(if (running) HostStatus.OK else HostStatus.ERROR),
                        modifier = Modifier.testTag("host_sys_ntp_service"),
                    )
                }
                if (ntp.timeZone.isNotBlank()) {
                    Text(
                        stringResource(R.string.host_sys_ntp_timezone, ntp.timeZone),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    stringResource(R.string.host_sys_ntp_enabled),
                    style = MaterialTheme.typography.bodyMedium,
                    modifier = Modifier.weight(1f),
                )
                Switch(
                    checked = enabled,
                    onCheckedChange = {
                        enabled = it
                        error = null
                    },
                    enabled = !busy,
                    modifier = Modifier.testTag("host_sys_ntp_enabled"),
                )
            }
            OutlinedTextField(
                value = serversRaw,
                onValueChange = {
                    serversRaw = it
                    error = null
                },
                label = { Text(stringResource(R.string.host_sys_ntp_servers)) },
                singleLine = true,
                enabled = !busy,
                isError = error != null,
                supportingText = error?.let { msg -> { Text(msg) } },
                modifier = Modifier.fillMaxWidth().testTag("host_sys_ntp_servers"),
            )
            Button(
                onClick = {
                    val servers = parseList(serversRaw)
                    if (enabled && servers.isEmpty()) {
                        error = errRequired
                    } else {
                        error = null
                        actions.setNtp(enabled, servers)
                    }
                },
                enabled = !busy,
                modifier = Modifier.fillMaxWidth().testTag("host_sys_ntp_apply"),
            ) {
                Text(stringResource(R.string.host_sys_ntp_apply))
            }
        }
    }
}

@Suppress("DEPRECATION")
@Composable
private fun AddAccountCard(ui: HostManageUi, actions: HostManageActions) {
    var id by rememberSaveable { mutableStateOf("") }
    var password by rememberSaveable { mutableStateOf("") }
    var description by rememberSaveable { mutableStateOf("") }
    var passwordVisible by rememberSaveable { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    val errRequired = stringResource(R.string.host_sys_account_required)
    val busy = ui.busyAction != null
    Card(modifier = Modifier.fillMaxWidth().testTag("host_sys_account_card")) {
        Column(
            modifier = Modifier.padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(
                stringResource(R.string.host_sys_account_title),
                style = MaterialTheme.typography.titleSmall,
                color = MaterialTheme.colorScheme.primary,
            )
            OutlinedTextField(
                value = id,
                onValueChange = {
                    id = it
                    error = null
                },
                label = { Text(stringResource(R.string.host_sys_account_id)) },
                singleLine = true,
                enabled = !busy,
                isError = error != null,
                modifier = Modifier.fillMaxWidth().testTag("host_sys_account_id"),
            )
            OutlinedTextField(
                value = password,
                onValueChange = {
                    password = it
                    error = null
                },
                label = { Text(stringResource(R.string.host_sys_account_password)) },
                singleLine = true,
                enabled = !busy,
                isError = error != null,
                visualTransformation = if (passwordVisible) {
                    VisualTransformation.None
                } else {
                    PasswordVisualTransformation()
                },
                trailingIcon = {
                    IconButton(
                        onClick = { passwordVisible = !passwordVisible },
                        enabled = !busy,
                        modifier = Modifier.testTag("host_sys_account_password_toggle"),
                    ) {
                        Icon(
                            painterResource(
                                if (passwordVisible) R.drawable.ic_visibility_off else R.drawable.ic_visibility,
                            ),
                            contentDescription = stringResource(
                                if (passwordVisible) R.string.cd_hide_password else R.string.cd_show_password,
                            ),
                        )
                    }
                },
                modifier = Modifier.fillMaxWidth().testTag("host_sys_account_password"),
            )
            OutlinedTextField(
                value = description,
                onValueChange = {
                    description = it
                    error = null
                },
                label = { Text(stringResource(R.string.host_sys_account_description)) },
                singleLine = true,
                enabled = !busy,
                isError = error != null,
                supportingText = error?.let { msg -> { Text(msg) } },
                modifier = Modifier.fillMaxWidth().testTag("host_sys_account_desc"),
            )
            Button(
                onClick = {
                    val accountId = id.trim()
                    if (accountId.isEmpty() || password.isEmpty()) {
                        error = errRequired
                    } else {
                        error = null
                        actions.addAccount(accountId, password, description.trim())
                        id = ""
                        password = ""
                        description = ""
                        passwordVisible = false
                    }
                },
                enabled = !busy,
                modifier = Modifier.fillMaxWidth().testTag("host_sys_account_add"),
            ) {
                Text(stringResource(R.string.host_sys_account_add))
            }
        }
    }
}

@Composable
private fun StorageRescanCard(ui: HostManageUi, actions: HostManageActions) {
    val busy = ui.busyAction != null
    Card(modifier = Modifier.fillMaxWidth().testTag("host_sys_rescan_card")) {
        Column(
            modifier = Modifier.padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(
                stringResource(R.string.host_sys_rescan_title),
                style = MaterialTheme.typography.titleSmall,
                color = MaterialTheme.colorScheme.primary,
            )
            Button(
                onClick = actions.storageRescan,
                enabled = !busy,
                modifier = Modifier.fillMaxWidth().testTag("host_sys_rescan_button"),
            ) {
                Text(stringResource(R.string.host_sys_rescan))
            }
        }
    }
}

@Composable
private fun SnmpCard(ui: HostManageUi, actions: HostManageActions) {
    val snmp = ui.snmp
    var enabled by rememberSaveable { mutableStateOf(false) }
    var target by rememberSaveable { mutableStateOf("") }
    val busy = ui.busyAction != null
    // Актуальные значения с хоста (host.snmp.get).
    LaunchedEffect(ui.hostId, snmp) {
        if (snmp.loaded) {
            enabled = snmp.enabled
            target = snmp.trapTargets.joinToString(", ")
        }
    }
    Card(modifier = Modifier.fillMaxWidth().testTag("host_sys_snmp_card")) {
        Column(
            modifier = Modifier.padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(
                stringResource(R.string.host_sys_snmp_title),
                style = MaterialTheme.typography.titleSmall,
                color = MaterialTheme.colorScheme.primary,
            )
            if (!snmp.loaded) {
                Text(
                    stringResource(R.string.host_sys_not_loaded),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.testTag("host_sys_snmp_loading"),
                )
            } else {
                Text(
                    stringResource(R.string.host_sys_snmp_port, snmp.port),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Text(
                    if (snmp.trapTargets.isEmpty()) {
                        stringResource(R.string.host_sys_snmp_no_targets)
                    } else {
                        stringResource(R.string.host_sys_snmp_targets) + ": " + snmp.trapTargets.joinToString(", ")
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.testTag("host_sys_snmp_current"),
                )
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    stringResource(R.string.host_sys_snmp_enabled),
                    style = MaterialTheme.typography.bodyMedium,
                    modifier = Modifier.weight(1f),
                )
                Switch(
                    checked = enabled,
                    onCheckedChange = { enabled = it },
                    enabled = !busy,
                    modifier = Modifier.testTag("host_sys_snmp_enabled"),
                )
            }
            OutlinedTextField(
                value = target,
                onValueChange = { target = it },
                label = { Text(stringResource(R.string.host_sys_snmp_target)) },
                singleLine = true,
                enabled = !busy,
                modifier = Modifier.fillMaxWidth().testTag("host_sys_snmp_target"),
            )
            Button(
                onClick = { actions.setSnmp(enabled, target.trim()) },
                enabled = !busy,
                modifier = Modifier.fillMaxWidth().testTag("host_sys_snmp_apply"),
            ) {
                Text(stringResource(R.string.host_sys_snmp_apply))
            }
        }
    }
}

// ------------------------------------------------------------------- Logs

@Composable
private fun LogsTab(ui: HostManageUi, actions: HostManageActions, modifier: Modifier = Modifier) {
    var file by rememberSaveable { mutableStateOf(ui.logsFile.ifBlank { HOST_LOG_FILES.first() }) }
    var lines by rememberSaveable { mutableIntStateOf(HOST_LOG_LINE_OPTIONS.first()) }
    // При первом открытии вкладки сразу загружаем первый файл (200 строк).
    LaunchedEffect(Unit) {
        if (ui.logsFile.isBlank() && ui.logs.isEmpty() && !ui.logsLoading) {
            actions.loadLogs(HOST_LOG_FILES.first(), HOST_LOG_LINE_OPTIONS.first())
        }
    }
    Column(
        verticalArrangement = Arrangement.spacedBy(10.dp),
        modifier = modifier.testTag("host_logs_panel"),
    ) {
        Card(modifier = Modifier.fillMaxWidth().testTag("host_logs_controls")) {
            Column(
                modifier = Modifier.padding(12.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(
                    stringResource(R.string.host_logs_title),
                    style = MaterialTheme.typography.titleSmall,
                    color = MaterialTheme.colorScheme.primary,
                )
                Row(
                    modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    HOST_LOG_FILES.forEach { name ->
                        FilterChip(
                            selected = file == name,
                            onClick = {
                                file = name
                                actions.loadLogs(name, lines)
                            },
                            label = { Text(name) },
                            modifier = Modifier.testTag("host_logs_file_$name"),
                        )
                    }
                }
                Text(
                    stringResource(R.string.host_logs_lines),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    HOST_LOG_LINE_OPTIONS.forEach { option ->
                        FilterChip(
                            selected = lines == option,
                            onClick = {
                                lines = option
                                actions.loadLogs(file, option)
                            },
                            label = { Text(option.toString()) },
                            modifier = Modifier.testTag("host_logs_lines_$option"),
                        )
                    }
                }
            }
        }
        if (ui.logsLoading) {
            LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
            Text(
                stringResource(R.string.host_logs_loading),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.testTag("host_logs_loading"),
            )
        }
        ui.logsError?.takeIf { it.isNotBlank() }?.let { err ->
            Text(
                stringResource(R.string.host_logs_error, err),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.error,
                modifier = Modifier.testTag("host_logs_error"),
            )
        }
        if (ui.logsFile.isNotBlank()) {
            Text(
                stringResource(R.string.host_logs_file_label, ui.logsFile),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.testTag("host_logs_file_label"),
            )
        }
        if (ui.logs.isNotEmpty()) {
            // Поле вывода лога растягивается до низа экрана.
            Card(modifier = Modifier.fillMaxWidth().weight(1f).testTag("host_logs_output_card")) {
                SelectionContainer {
                    Column(
                        modifier = Modifier
                            .fillMaxSize()
                            .verticalScroll(rememberScrollState())
                            .padding(12.dp)
                            .testTag("host_logs_output"),
                    ) {
                        ui.logs.forEach { line ->
                            Text(
                                line,
                                fontFamily = FontFamily.Monospace,
                                fontSize = 10.sp,
                            )
                        }
                    }
                }
            }
        } else if (!ui.logsLoading && ui.logsError.isNullOrBlank()) {
            Text(
                stringResource(R.string.host_logs_empty),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.testTag("host_logs_empty"),
            )
        }
    }
}
