@file:OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)

package app.vpod.console.ui

import android.graphics.BitmapFactory
import android.util.Base64
import androidx.compose.foundation.Image
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Checkbox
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
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.vpod.console.R
import java.util.Locale

/**
 * Этапы 10–13 ТЗ: экран управления ВМ — питание, снапшоты, конфигурация
 * (CPU/память, extra config, устройства, добавление диска), консоль
 * (скриншот и логи vmware.log). Только отображение состояния и вызов
 * колбэков [VmManageActions]; сетевых/репозиторных вызовов здесь нет.
 */
@Composable
fun VmManageScreen(
    ui: VmManageUi?,
    online: Boolean,
    actions: VmManageActions,
    onBack: () -> Unit,
) {
    var tab by rememberSaveable { mutableIntStateOf(0) }
    Scaffold(
        modifier = Modifier.testTag("vm_manage_screen"),
        topBar = {
            TopAppBar(
                title = {
                    Column {
                        Text(
                            ui?.vmName?.takeIf { it.isNotBlank() }
                                ?: stringResource(R.string.vm_manage_title),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        if (ui != null && ui.found) {
                            Text(
                                stringResource(
                                    R.string.vm_manage_state_line,
                                    powerStateLabel(ui.powerState),
                                    toolsStatusLabel(ui.toolsStatus),
                                ),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                },
                navigationIcon = {
                    IconButton(onClick = onBack, modifier = Modifier.testTag("vm_manage_back")) {
                        Icon(
                            painterResource(R.drawable.ic_arrow_back),
                            contentDescription = stringResource(R.string.cd_back),
                        )
                    }
                },
                actions = {
                    IconButton(onClick = actions.refresh, modifier = Modifier.testTag("vm_manage_refresh")) {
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
                Text(stringResource(R.string.vm_not_found))
            }
            return@Scaffold
        }
        // Ленивая загрузка данных вкладок: конфигурация (2) и логи (3).
        LaunchedEffect(tab, ui.config == null, ui.logs == null) {
            if (tab == 2 && ui.config == null) actions.loadConfig()
            if (tab == 3 && ui.logs == null) actions.logsLoad(ui.logsLines)
        }
        PullToRefreshBox(
            isRefreshing = ui.refreshing,
            onRefresh = actions.refresh,
            modifier = Modifier.fillMaxSize().padding(padding),
        ) {
            // Вкладка Console занимает всю высоту: поле лога растягивается до низа
            // экрана (без внешней прокрутки), как в Host management → Logs.
            val consoleTab = tab == 3
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .testTag("vm_manage_content")
                    .then(if (consoleTab) Modifier else Modifier.verticalScroll(rememberScrollState()))
                    .padding(
                        start = 16.dp,
                        end = 16.dp,
                        top = 8.dp,
                        bottom = if (consoleTab) 0.dp else 8.dp,
                    ),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                if (!online) {
                    OfflineBanner()
                }
                if (ui.loading) {
                    LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                }
                ui.busyAction?.let { action ->
                    LinearProgressIndicator(
                        modifier = Modifier.fillMaxWidth().testTag("vm_busy_progress"),
                    )
                    Text(
                        stringResource(R.string.vm_manage_running, action),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.tertiary,
                        modifier = Modifier.testTag("vm_busy_text"),
                    )
                }
                ui.error?.let { err ->
                    ErrorCard(err, Modifier.testTag("vm_manage_error"))
                }
                ui.message?.let { msg ->
                    Card(
                        colors = CardDefaults.cardColors(
                            containerColor = MaterialTheme.colorScheme.secondaryContainer,
                        ),
                        modifier = Modifier.fillMaxWidth().testTag("vm_manage_message"),
                    ) {
                        Row(
                            modifier = Modifier.padding(12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                msg,
                                style = MaterialTheme.typography.bodyMedium,
                                modifier = Modifier.weight(1f),
                            )
                            IconButton(
                                onClick = actions.clearMessage,
                                modifier = Modifier.testTag("vm_manage_message_close"),
                            ) {
                                Icon(
                                    painterResource(R.drawable.ic_close),
                                    contentDescription = stringResource(R.string.cancel),
                                )
                            }
                        }
                    }
                }
                // Этап 15: подписи вкладок в одну строку (без переноса «Snapshots»).
                PrimaryTabRow(selectedTabIndex = tab, modifier = Modifier.testTag("vm_manage_tabs")) {
                    Tab(
                        selected = tab == 0,
                        onClick = { tab = 0 },
                        text = {
                            Text(
                                stringResource(R.string.vm_manage_tab_power),
                                fontSize = 13.sp,
                                maxLines = 1,
                                softWrap = false,
                            )
                        },
                        modifier = Modifier.testTag("vm_power_tab"),
                    )
                    Tab(
                        selected = tab == 1,
                        onClick = { tab = 1 },
                        text = {
                            Text(
                                stringResource(R.string.vm_manage_tab_snapshots),
                                fontSize = 13.sp,
                                maxLines = 1,
                                softWrap = false,
                            )
                        },
                        modifier = Modifier.testTag("vm_snapshots_tab"),
                    )
                    Tab(
                        selected = tab == 2,
                        onClick = { tab = 2 },
                        text = {
                            Text(
                                stringResource(R.string.vm_manage_tab_config),
                                fontSize = 13.sp,
                                maxLines = 1,
                                softWrap = false,
                            )
                        },
                        modifier = Modifier.testTag("vm_config_tab"),
                    )
                    Tab(
                        selected = tab == 3,
                        onClick = { tab = 3 },
                        text = {
                            Text(
                                stringResource(R.string.vm_manage_tab_console),
                                fontSize = 13.sp,
                                maxLines = 1,
                                softWrap = false,
                            )
                        },
                        modifier = Modifier.testTag("vm_console_tab"),
                    )
                }
                when (tab) {
                    0 -> PowerTab(ui, actions)
                    1 -> SnapshotsTab(ui, actions)
                    2 -> ConfigTab(ui, actions)
                    else -> ConsoleTab(ui, actions, Modifier.weight(1f).fillMaxWidth())
                }
                if (!consoleTab) {
                    Spacer(Modifier.height(24.dp))
                }
            }
        }
    }
}

// ------------------------------------------------------------ общие элементы

@Composable
private fun powerStateLabel(state: String): String = when (state.trim().lowercase(Locale.ROOT)) {
    "poweredon" -> stringResource(R.string.vm_powered_on)
    "poweredoff" -> stringResource(R.string.vm_powered_off)
    "suspended" -> stringResource(R.string.vm_suspended)
    else -> if (state.isBlank()) "—" else state
}

@Composable
private fun powerStateColor(state: String): Color = when (state.trim().lowercase(Locale.ROOT)) {
    "poweredon" -> MaterialTheme.colorScheme.primary
    "suspended" -> MaterialTheme.colorScheme.tertiary
    else -> MaterialTheme.colorScheme.outline
}

/** Подпись VMware Tools из toolsStatus (toolsOk/toolsOld/toolsNotRunning/...). */
@Composable
private fun toolsStatusLabel(status: String): String = when (Stage7Math.toolsState(status)) {
    Stage7Math.ToolsState.OK -> stringResource(R.string.vm_tools_ok)
    Stage7Math.ToolsState.OLD -> stringResource(R.string.vm_tools_old)
    Stage7Math.ToolsState.NOT_RUNNING -> stringResource(R.string.vm_tools_not_running)
    Stage7Math.ToolsState.NOT_INSTALLED -> stringResource(R.string.vm_tools_not_installed)
    Stage7Math.ToolsState.UNMANAGED -> stringResource(R.string.vm_tools_unmanaged)
    Stage7Math.ToolsState.UNKNOWN ->
        if (status.isBlank()) "—" else stringResource(R.string.vm_tools_unknown, status)
}

@Composable
private fun VmInfoRow(label: String, value: String, valueColor: Color = Color.Unspecified) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.Top,
    ) {
        Text(
            label,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.weight(1f),
        )
        Spacer(Modifier.width(12.dp))
        Text(
            value,
            style = MaterialTheme.typography.bodyMedium,
            color = valueColor,
            textAlign = TextAlign.End,
            modifier = Modifier.weight(1.4f),
        )
    }
}

@Composable
private fun LabeledCheckbox(
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    label: String,
    modifier: Modifier = Modifier,
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Checkbox(checked = checked, onCheckedChange = onCheckedChange, modifier = modifier)
        Spacer(Modifier.width(4.dp))
        Text(label, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
    }
}

/** Первый диалог подтверждения (Cancel / Continue). */
@Composable
private fun ConfirmDialog(
    tag: String,
    title: String,
    body: String,
    confirmTag: String,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        modifier = Modifier.testTag(tag),
        title = { Text(title) },
        text = { Text(body) },
        confirmButton = {
            TextButton(onClick = onConfirm, modifier = Modifier.testTag(confirmTag)) {
                Text(stringResource(R.string.vm_manage_continue))
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text(stringResource(R.string.cancel))
            }
        },
    )
}

/** Второй (финальный) диалог разрушающего действия с красной кнопкой. */
@Composable
private fun FinalConfirmDialog(
    tag: String,
    actionLabel: String,
    confirmTag: String,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        modifier = Modifier.testTag(tag),
        title = { Text(stringResource(R.string.vm_manage_confirm_title, actionLabel)) },
        text = { Text(stringResource(R.string.vm_manage_confirm_irreversible)) },
        confirmButton = {
            Button(
                onClick = onConfirm,
                colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error),
                modifier = Modifier.testTag(confirmTag),
            ) {
                Text(stringResource(R.string.vm_manage_confirm))
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text(stringResource(R.string.cancel))
            }
        },
    )
}

/** Размер в B/KB/MB/GB/TB (локально, чтобы поддержать крупные хранилища). */
private fun vmFormatBytes(bytes: Long): String = when {
    bytes <= 0 -> "—"
    bytes < 1024 -> "$bytes B"
    bytes < 1024L * 1024 -> String.format(Locale.US, "%.1f KB", bytes / 1024.0)
    bytes < 1024L * 1024 * 1024 -> String.format(Locale.US, "%.2f MB", bytes / 1048576.0)
    bytes < 1024L * 1024 * 1024 * 1024 -> String.format(Locale.US, "%.2f GB", bytes / 1073741824.0)
    else -> String.format(Locale.US, "%.2f TB", bytes / 1099511627776.0)
}

// ------------------------------------------------------------------- питание

/** Внутренние отступы кнопок питания в мобильной сетке 2 колонки. */
private val PowerButtonPadding = PaddingValues(horizontal = 8.dp, vertical = 8.dp)

/** Подпись кнопки питания: одна строка, 13 sp, чтобы помещалась в колонку ~160 dp. */
@Composable
private fun PowerButtonText(text: String) {
    Text(
        text,
        fontSize = 13.sp,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
    )
}

private enum class PowerAction(val labelRes: Int) {
    POWER_ON(R.string.vm_power_btn_on),
    POWER_OFF(R.string.vm_power_btn_off),
    SUSPEND(R.string.vm_power_btn_suspend),
    RESET(R.string.vm_power_btn_reset),
    SHUTDOWN(R.string.vm_power_btn_shutdown),
    REBOOT(R.string.vm_power_btn_reboot),
}

@Composable
private fun PowerTab(ui: VmManageUi, actions: VmManageActions) {
    val busy = ui.busyAction != null
    val poweredOn = ui.powerState.trim().equals("poweredOn", ignoreCase = true)
    val poweredOff = ui.powerState.trim().equals("poweredOff", ignoreCase = true)
    var pendingAction by remember { mutableStateOf<PowerAction?>(null) }
    var stage by remember { mutableIntStateOf(0) }

    Card(modifier = Modifier.fillMaxWidth().testTag("vm_power_status")) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            VmInfoRow(
                stringResource(R.string.vm_manage_field_power),
                powerStateLabel(ui.powerState),
                powerStateColor(ui.powerState),
            )
            VmInfoRow(
                stringResource(R.string.vm_manage_field_tools),
                toolsStatusLabel(ui.toolsStatus),
            )
        }
    }
    ui.task?.let { task ->
        TaskCard(task)
    }

    SectionTitle(stringResource(R.string.vm_manage_section_actions))
    Column(
        modifier = Modifier.fillMaxWidth().testTag("vm_power_actions"),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        // Сетка 2×3: кнопки одинаковой высоты, подписи в одну строку.
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Button(
                onClick = actions.powerOn,
                enabled = poweredOff && !busy,
                contentPadding = PowerButtonPadding,
                modifier = Modifier.weight(1f).height(48.dp).testTag("vm_power_on"),
            ) {
                PowerButtonText(stringResource(R.string.vm_power_btn_on))
            }
            OutlinedButton(
                onClick = actions.suspendVm,
                enabled = poweredOn && !busy,
                contentPadding = PowerButtonPadding,
                modifier = Modifier.weight(1f).height(48.dp).testTag("vm_suspend"),
            ) {
                PowerButtonText(stringResource(R.string.vm_power_btn_suspend))
            }
        }
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Button(
                onClick = { pendingAction = PowerAction.POWER_OFF; stage = 0 },
                enabled = poweredOn && !busy,
                contentPadding = PowerButtonPadding,
                colors = ButtonDefaults.buttonColors(
                    containerColor = MaterialTheme.colorScheme.error,
                ),
                modifier = Modifier.weight(1f).height(48.dp).testTag("vm_power_off"),
            ) {
                PowerButtonText(stringResource(R.string.vm_power_btn_off))
            }
            OutlinedButton(
                onClick = { pendingAction = PowerAction.RESET; stage = 0 },
                enabled = poweredOn && !busy,
                contentPadding = PowerButtonPadding,
                colors = ButtonDefaults.outlinedButtonColors(
                    contentColor = MaterialTheme.colorScheme.error,
                ),
                modifier = Modifier.weight(1f).height(48.dp).testTag("vm_reset"),
            ) {
                PowerButtonText(stringResource(R.string.vm_power_btn_reset))
            }
        }
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            OutlinedButton(
                onClick = { pendingAction = PowerAction.SHUTDOWN; stage = 0 },
                enabled = poweredOn && !busy,
                contentPadding = PowerButtonPadding,
                modifier = Modifier.weight(1f).height(48.dp).testTag("vm_shutdown_guest"),
            ) {
                PowerButtonText(stringResource(R.string.vm_power_btn_shutdown))
            }
            OutlinedButton(
                onClick = { pendingAction = PowerAction.REBOOT; stage = 0 },
                enabled = poweredOn && !busy,
                contentPadding = PowerButtonPadding,
                modifier = Modifier.weight(1f).height(48.dp).testTag("vm_reboot_guest"),
            ) {
                PowerButtonText(stringResource(R.string.vm_power_btn_reboot))
            }
        }
    }

    val pending = pendingAction
    if (pending != null) {
        val dismiss = {
            pendingAction = null
            stage = 0
        }
        when (pending) {
            PowerAction.POWER_OFF, PowerAction.RESET -> {
                if (stage == 0) {
                    ConfirmDialog(
                        tag = "vm_power_confirm_dialog",
                        title = stringResource(
                            if (pending == PowerAction.POWER_OFF) {
                                R.string.vm_power_confirm_off_title
                            } else {
                                R.string.vm_power_confirm_reset_title
                            },
                        ),
                        body = stringResource(
                            if (pending == PowerAction.POWER_OFF) {
                                R.string.vm_power_confirm_off_body
                            } else {
                                R.string.vm_power_confirm_reset_body
                            },
                        ),
                        confirmTag = "vm_power_confirm_continue",
                        onConfirm = { stage = 1 },
                        onDismiss = dismiss,
                    )
                } else {
                    FinalConfirmDialog(
                        tag = "vm_power_final_dialog",
                        actionLabel = stringResource(pending.labelRes),
                        confirmTag = "vm_power_confirm_final",
                        onConfirm = {
                            pendingAction = null
                            stage = 0
                            if (pending == PowerAction.POWER_OFF) {
                                actions.powerOff()
                            } else {
                                actions.resetVm()
                            }
                        },
                        onDismiss = dismiss,
                    )
                }
            }
            PowerAction.SHUTDOWN, PowerAction.REBOOT -> {
                ConfirmDialog(
                    tag = "vm_power_guest_dialog",
                    title = stringResource(
                        if (pending == PowerAction.SHUTDOWN) {
                            R.string.vm_power_confirm_shutdown_title
                        } else {
                            R.string.vm_power_confirm_reboot_title
                        },
                    ),
                    body = stringResource(
                        if (pending == PowerAction.SHUTDOWN) {
                            R.string.vm_power_confirm_shutdown_body
                        } else {
                            R.string.vm_power_confirm_reboot_body
                        },
                    ),
                    confirmTag = "vm_power_guest_confirm",
                    onConfirm = {
                        pendingAction = null
                        stage = 0
                        if (pending == PowerAction.SHUTDOWN) {
                            actions.shutdownGuest()
                        } else {
                            actions.rebootGuest()
                        }
                    },
                    onDismiss = dismiss,
                )
            }
            else -> Unit
        }
    }
}

@Composable
private fun TaskCard(task: TaskUi) {
    Card(modifier = Modifier.fillMaxWidth().testTag("vm_power_task")) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(
                stringResource(R.string.vm_manage_task_title),
                style = MaterialTheme.typography.titleSmall,
            )
            if (task.state.isNotBlank()) {
                Text(
                    stringResource(R.string.vm_manage_task_state, task.state),
                    style = MaterialTheme.typography.bodySmall,
                )
            }
            if (task.action.isNotBlank()) {
                Text(
                    task.action,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            if (task.state.isNotBlank() && task.progress in 0..100) {
                LinearProgressIndicator(
                    progress = { task.progress / 100f },
                    modifier = Modifier.fillMaxWidth(),
                )
                Text(
                    stringResource(R.string.vm_manage_task_progress, task.progress),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            if (task.durationMs > 0) {
                Text(
                    stringResource(R.string.vm_manage_task_duration, task.durationMs),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            if (task.errorMsg.isNotBlank()) {
                Text(
                    task.errorMsg,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                )
            }
        }
    }
}

// ------------------------------------------------------------------ снапшоты

private enum class SnapKind { REVERT, REMOVE, REMOVE_ALL }

private data class SnapPending(val kind: SnapKind, val id: String, val name: String)

@Composable
private fun SnapshotsTab(ui: VmManageUi, actions: VmManageActions) {
    var selectedId by remember { mutableStateOf<String?>(null) }
    var showCreate by remember { mutableStateOf(false) }
    var pending by remember { mutableStateOf<SnapPending?>(null) }
    var stage by remember { mutableIntStateOf(0) }
    var removeChildren by remember { mutableStateOf(false) }

    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Button(
            onClick = { showCreate = true },
            modifier = Modifier.testTag("vm_snap_create"),
        ) {
            Text(stringResource(R.string.vm_snap_create))
        }
        OutlinedButton(
            onClick = actions.loadSnapshots,
            enabled = !ui.snapshotsLoading,
            modifier = Modifier.testTag("vm_snap_refresh"),
        ) {
            Text(stringResource(R.string.vm_snap_refresh))
        }
    }
    if (ui.snapshotsLoading) {
        LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
    }
    val selected = ui.snapshots.firstOrNull { it.id == selectedId }
    if (ui.snapshots.isEmpty()) {
        if (!ui.snapshotsLoading) {
            Text(
                stringResource(R.string.vm_snap_empty),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.testTag("vm_snap_empty"),
            )
        }
    } else {
        Column(
            modifier = Modifier.fillMaxWidth().testTag("vm_snap_list"),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            ui.snapshots.forEach { snap ->
                SnapshotCard(
                    snap = snap,
                    selected = snap.id == selectedId,
                    onClick = { selectedId = snap.id },
                )
            }
        }
    }
    if (selected != null) {
        Text(
            stringResource(R.string.vm_snap_selected, selected.name.ifBlank { selected.id }),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.testTag("vm_snap_selected"),
        )
        FlowRow(
            modifier = Modifier.fillMaxWidth().testTag("vm_snap_selected_actions"),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Button(
                onClick = {
                    pending = SnapPending(SnapKind.REVERT, selected.id, selected.name)
                    stage = 0
                },
                modifier = Modifier.testTag("vm_snap_revert"),
            ) {
                Text(stringResource(R.string.vm_snap_revert))
            }
            OutlinedButton(
                onClick = {
                    removeChildren = false
                    pending = SnapPending(SnapKind.REMOVE, selected.id, selected.name)
                    stage = 0
                },
                colors = ButtonDefaults.outlinedButtonColors(
                    contentColor = MaterialTheme.colorScheme.error,
                ),
                modifier = Modifier.testTag("vm_snap_remove"),
            ) {
                Text(stringResource(R.string.vm_snap_remove))
            }
        }
    } else if (ui.snapshots.isNotEmpty()) {
        Text(
            stringResource(R.string.vm_snap_none_selected),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
    if (ui.snapshots.isNotEmpty()) {
        OutlinedButton(
            onClick = {
                pending = SnapPending(SnapKind.REMOVE_ALL, "", "")
                stage = 0
            },
            colors = ButtonDefaults.outlinedButtonColors(
                contentColor = MaterialTheme.colorScheme.error,
            ),
            modifier = Modifier.testTag("vm_snap_remove_all"),
        ) {
            Text(stringResource(R.string.vm_snap_remove_all))
        }
    }
    if (showCreate) {
        CreateSnapshotDialog(
            onDismiss = { showCreate = false },
            onCreate = { name, description, memory, quiesce ->
                showCreate = false
                actions.snapshotCreate(name, description, memory, quiesce)
            },
        )
    }

    val p = pending
    if (p != null) {
        val dismiss = {
            pending = null
            stage = 0
        }
        when (p.kind) {
            SnapKind.REVERT -> {
                if (stage == 0) {
                    ConfirmDialog(
                        tag = "vm_snap_revert_dialog",
                        title = stringResource(R.string.vm_snap_confirm_revert_title),
                        body = stringResource(R.string.vm_snap_confirm_revert_body),
                        confirmTag = "vm_snap_revert_continue",
                        onConfirm = { stage = 1 },
                        onDismiss = dismiss,
                    )
                } else {
                    FinalConfirmDialog(
                        tag = "vm_snap_revert_final_dialog",
                        actionLabel = stringResource(R.string.vm_snap_revert),
                        confirmTag = "vm_snap_revert_confirm",
                        onConfirm = {
                            pending = null
                            stage = 0
                            actions.snapshotRevert(p.id)
                        },
                        onDismiss = dismiss,
                    )
                }
            }
            SnapKind.REMOVE -> {
                if (stage == 0) {
                    AlertDialog(
                        onDismissRequest = dismiss,
                        modifier = Modifier.testTag("vm_snap_remove_dialog"),
                        title = { Text(stringResource(R.string.vm_snap_confirm_remove_title)) },
                        text = {
                            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                Text(stringResource(R.string.vm_snap_confirm_remove_body))
                                LabeledCheckbox(
                                    checked = removeChildren,
                                    onCheckedChange = { removeChildren = it },
                                    label = stringResource(R.string.vm_snap_remove_children),
                                    modifier = Modifier.testTag("vm_snap_remove_children"),
                                )
                            }
                        },
                        confirmButton = {
                            TextButton(
                                onClick = { stage = 1 },
                                modifier = Modifier.testTag("vm_snap_remove_continue"),
                            ) {
                                Text(stringResource(R.string.vm_manage_continue))
                            }
                        },
                        dismissButton = {
                            TextButton(
                                onClick = dismiss,
                                modifier = Modifier.testTag("vm_snap_remove_cancel"),
                            ) {
                                Text(stringResource(R.string.cancel))
                            }
                        },
                    )
                } else {
                    FinalConfirmDialog(
                        tag = "vm_snap_remove_final_dialog",
                        actionLabel = stringResource(R.string.vm_snap_remove),
                        confirmTag = "vm_snap_remove_confirm",
                        onConfirm = {
                            pending = null
                            stage = 0
                            actions.snapshotRemove(p.id, removeChildren)
                        },
                        onDismiss = dismiss,
                    )
                }
            }
            SnapKind.REMOVE_ALL -> {
                if (stage == 0) {
                    ConfirmDialog(
                        tag = "vm_snap_remove_all_dialog",
                        title = stringResource(R.string.vm_snap_confirm_remove_all_title),
                        body = stringResource(R.string.vm_snap_confirm_remove_all_body),
                        confirmTag = "vm_snap_remove_all_continue",
                        onConfirm = { stage = 1 },
                        onDismiss = dismiss,
                    )
                } else {
                    FinalConfirmDialog(
                        tag = "vm_snap_remove_all_final_dialog",
                        actionLabel = stringResource(R.string.vm_snap_remove_all),
                        confirmTag = "vm_snap_remove_all_confirm",
                        onConfirm = {
                            pending = null
                            stage = 0
                            actions.snapshotRemoveAll()
                        },
                        onDismiss = dismiss,
                    )
                }
            }
        }
    }
}

@Composable
private fun SnapshotCard(snap: SnapshotRowUi, selected: Boolean, onClick: () -> Unit) {
    val indent = (snap.depth.coerceAtLeast(0) * 16).dp
    Card(
        onClick = onClick,
        colors = if (selected) {
            CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.secondaryContainer)
        } else {
            CardDefaults.cardColors()
        },
        modifier = Modifier
            .fillMaxWidth()
            .padding(start = indent)
            .testTag("vm_snap_row_${snap.id}"),
    ) {
        Row(Modifier.padding(12.dp), verticalAlignment = Alignment.Top) {
            StatusDot(
                if (snap.current) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outline,
                Modifier.padding(top = 5.dp),
            )
            Spacer(Modifier.width(8.dp))
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        snap.name.ifBlank { snap.id },
                        style = MaterialTheme.typography.titleSmall,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f),
                    )
                    if (snap.current) {
                        Spacer(Modifier.width(8.dp))
                        Text(
                            stringResource(R.string.vm_snap_current),
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.primary,
                        )
                    }
                }
                if (snap.description.isNotBlank()) {
                    Text(snap.description, style = MaterialTheme.typography.bodySmall)
                }
                val meta = buildList {
                    add(formatTs(snap.createTimeMs))
                    if (snap.state.isNotBlank()) {
                        add(stringResource(R.string.vm_snap_meta_state, snap.state))
                    }
                    if (snap.quiesced) {
                        add(stringResource(R.string.vm_snap_quiesced))
                    }
                }.joinToString(" · ")
                Text(
                    meta,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

@Composable
private fun CreateSnapshotDialog(
    onDismiss: () -> Unit,
    onCreate: (String, String, Boolean, Boolean) -> Unit,
) {
    var name by remember { mutableStateOf("") }
    var description by remember { mutableStateOf("") }
    var memory by remember { mutableStateOf(false) }
    var quiesce by remember { mutableStateOf(false) }
    var showNameError by remember { mutableStateOf(false) }
    AlertDialog(
        onDismissRequest = onDismiss,
        modifier = Modifier.testTag("vm_snap_create_dialog"),
        title = { Text(stringResource(R.string.vm_snap_create_title)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(
                    value = name,
                    onValueChange = {
                        name = it
                        if (it.isNotBlank()) showNameError = false
                    },
                    label = { Text(stringResource(R.string.vm_snap_field_name)) },
                    singleLine = true,
                    isError = showNameError,
                    modifier = Modifier.fillMaxWidth().testTag("vm_snap_dialog_name"),
                )
                if (showNameError) {
                    Text(
                        stringResource(R.string.vm_snap_name_required),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                        modifier = Modifier.testTag("vm_snap_dialog_name_error"),
                    )
                }
                OutlinedTextField(
                    value = description,
                    onValueChange = { description = it },
                    label = { Text(stringResource(R.string.vm_snap_field_description)) },
                    modifier = Modifier.fillMaxWidth().testTag("vm_snap_dialog_desc"),
                )
                LabeledCheckbox(
                    checked = memory,
                    onCheckedChange = { memory = it },
                    label = stringResource(R.string.vm_snap_opt_memory),
                    modifier = Modifier.testTag("vm_snap_dialog_memory"),
                )
                LabeledCheckbox(
                    checked = quiesce,
                    onCheckedChange = { quiesce = it },
                    label = stringResource(R.string.vm_snap_opt_quiesce),
                    modifier = Modifier.testTag("vm_snap_dialog_quiesce"),
                )
            }
        },
        confirmButton = {
            Button(
                onClick = {
                    if (name.isBlank()) {
                        showNameError = true
                    } else {
                        onCreate(name.trim(), description.trim(), memory, quiesce)
                    }
                },
                modifier = Modifier.testTag("vm_snap_dialog_submit"),
            ) {
                Text(stringResource(R.string.vm_snap_create_submit))
            }
        },
        dismissButton = {
            TextButton(
                onClick = onDismiss,
                modifier = Modifier.testTag("vm_snap_dialog_cancel"),
            ) {
                Text(stringResource(R.string.cancel))
            }
        },
    )
}

// --------------------------------------------------------------- конфигурация

@Composable
private fun ConfigTab(ui: VmManageUi, actions: VmManageActions) {
    val cfg = ui.config
    if (cfg == null) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(vertical = 24.dp)
                .testTag("vm_cfg_loading"),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            if (ui.configLoading) {
                CircularProgressIndicator()
            }
            Text(
                stringResource(R.string.vm_cfg_loading),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            if (!ui.configLoading) {
                OutlinedButton(
                    onClick = actions.loadConfig,
                    modifier = Modifier.testTag("vm_cfg_retry"),
                ) {
                    Text(stringResource(R.string.vm_snap_refresh))
                }
            }
        }
        return
    }
    ConfigContent(cfg, ui.powerState, ui.datastores, actions)
}

@Composable
private fun datastoreOptionText(ds: DatastoreOptionUi): String = stringResource(
    R.string.vm_cfg_datastore_line,
    ds.name,
    DashboardMath.formatBytes(ds.freeBytes),
    DashboardMath.formatBytes(ds.capacityBytes),
)

@Composable
private fun ConfigContent(
    cfg: VmConfigUi,
    powerState: String,
    datastores: List<DatastoreOptionUi>,
    actions: VmManageActions,
) {
    val poweredOn = powerState.trim().equals("poweredOn", ignoreCase = true)

    // --- сводка
    SectionTitle(stringResource(R.string.vm_cfg_section_summary))
    val datastoreLine = if (cfg.datastoreName.isBlank()) {
        "—"
    } else {
        stringResource(
            R.string.vm_cfg_datastore_line,
            cfg.datastoreName,
            vmFormatBytes(cfg.datastoreFreeBytes),
            vmFormatBytes(cfg.datastoreCapacityBytes),
        )
    }
    Card(modifier = Modifier.fillMaxWidth().testTag("vm_cfg_summary")) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            VmInfoRow(stringResource(R.string.vm_cfg_field_vcpu), cfg.numCpus.toString())
            VmInfoRow(stringResource(R.string.vm_cfg_field_memory), cfg.memoryMB.toString())
            VmInfoRow(
                stringResource(R.string.vm_cfg_field_cpu_hot_add),
                stringResource(if (cfg.cpuHotAddEnabled) R.string.vm_cfg_yes else R.string.vm_cfg_no),
            )
            VmInfoRow(
                stringResource(R.string.vm_cfg_field_mem_hot_add),
                stringResource(if (cfg.memoryHotAddEnabled) R.string.vm_cfg_yes else R.string.vm_cfg_no),
            )
            VmInfoRow(stringResource(R.string.vm_cfg_field_guest), cfg.guestFullName.ifBlank { "—" })
            VmInfoRow(stringResource(R.string.vm_cfg_field_datastore), datastoreLine)
        }
    }

    // --- CPU и память
    var cpusText by remember(cfg) { mutableStateOf(cfg.numCpus.toString()) }
    var memText by remember(cfg) { mutableStateOf(cfg.memoryMB.toString()) }
    var cpuMemErrorRes by remember(cfg) { mutableStateOf<Int?>(null) }

    SectionTitle(stringResource(R.string.vm_cfg_section_edit))
    Card(modifier = Modifier.fillMaxWidth().testTag("vm_cfg_edit")) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            if (poweredOn && (!cfg.cpuHotAddEnabled || !cfg.memoryHotAddEnabled)) {
                Text(
                    stringResource(R.string.vm_cfg_hot_add_warning),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.tertiary,
                    modifier = Modifier.testTag("vm_cfg_hot_add_warning"),
                )
            }
            OutlinedTextField(
                value = cpusText,
                onValueChange = { cpusText = it.filter { ch -> ch.isDigit() } },
                label = { Text(stringResource(R.string.vm_cfg_field_cpus)) },
                singleLine = true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                modifier = Modifier.fillMaxWidth().testTag("vm_cfg_cpus"),
            )
            OutlinedTextField(
                value = memText,
                onValueChange = { memText = it.filter { ch -> ch.isDigit() } },
                label = { Text(stringResource(R.string.vm_cfg_field_memory)) },
                singleLine = true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                modifier = Modifier.fillMaxWidth().testTag("vm_cfg_memory"),
            )
            cpuMemErrorRes?.let { res ->
                Text(
                    stringResource(res),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                    modifier = Modifier.testTag("vm_cfg_edit_error"),
                )
            }
            Button(
                onClick = {
                    val cpus = cpusText.trim().toIntOrNull()
                    val mem = memText.trim().toLongOrNull()
                    val errRes = when {
                        cpus == null || cpus !in 1..1024 -> R.string.vm_cfg_err_cpus
                        mem == null || mem !in 4L..4194304L || mem % 4L != 0L ->
                            R.string.vm_cfg_err_memory
                        else -> null
                    }
                    cpuMemErrorRes = errRes
                    if (errRes == null && cpus != null && mem != null) {
                        actions.configSet(cpus, mem, emptyMap(), emptyList())
                    }
                },
                modifier = Modifier.testTag("vm_cfg_apply"),
            ) {
                Text(stringResource(R.string.vm_cfg_apply))
            }
        }
    }

    // --- добавление диска
    var diskGb by remember(cfg) { mutableStateOf("") }
    var diskThin by remember(cfg) { mutableStateOf(true) }
    val defaultDatastore = cfg.datastoreName.ifBlank { datastores.firstOrNull()?.name.orEmpty() }
    var diskDatastore by remember(cfg, datastores) { mutableStateOf(defaultDatastore) }
    var diskErrorRes by remember(cfg) { mutableStateOf<Int?>(null) }
    var diskMenuExpanded by remember(cfg) { mutableStateOf(false) }

    SectionTitle(stringResource(R.string.vm_cfg_section_disk))
    Card(modifier = Modifier.fillMaxWidth().testTag("vm_cfg_disk")) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedTextField(
                value = diskGb,
                onValueChange = { diskGb = it.filter { ch -> ch.isDigit() } },
                label = { Text(stringResource(R.string.vm_cfg_disk_capacity)) },
                singleLine = true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                modifier = Modifier.fillMaxWidth().testTag("vm_cfg_disk_capacity"),
            )
            LabeledCheckbox(
                checked = diskThin,
                onCheckedChange = { diskThin = it },
                label = stringResource(R.string.vm_cfg_disk_thin),
                modifier = Modifier.testTag("vm_cfg_disk_thin"),
            )
            if (datastores.isNotEmpty()) {
                val selectedOption = datastores.firstOrNull { it.name == diskDatastore.trim() }
                ExposedDropdownMenuBox(
                    expanded = diskMenuExpanded,
                    onExpandedChange = { diskMenuExpanded = !diskMenuExpanded },
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    OutlinedTextField(
                        value = selectedOption?.let { datastoreOptionText(it) } ?: diskDatastore,
                        onValueChange = {},
                        readOnly = true,
                        label = { Text(stringResource(R.string.vm_cfg_disk_datastore)) },
                        trailingIcon = {
                            ExposedDropdownMenuDefaults.TrailingIcon(expanded = diskMenuExpanded)
                        },
                        modifier = Modifier
                            .fillMaxWidth()
                            .menuAnchor(ExposedDropdownMenuAnchorType.PrimaryNotEditable)
                            .testTag("vm_cfg_disk_datastore"),
                    )
                    ExposedDropdownMenu(
                        expanded = diskMenuExpanded,
                        onDismissRequest = { diskMenuExpanded = false },
                    ) {
                        datastores.forEach { ds ->
                            DropdownMenuItem(
                                text = { Text(datastoreOptionText(ds)) },
                                onClick = {
                                    diskDatastore = ds.name
                                    diskMenuExpanded = false
                                },
                                modifier = Modifier.testTag("vm_cfg_disk_datastore_${ds.name}"),
                            )
                        }
                    }
                }
            } else {
                // Fallback: список datastore из Room пуст — ручной ввод.
                OutlinedTextField(
                    value = diskDatastore,
                    onValueChange = { diskDatastore = it },
                    label = { Text(stringResource(R.string.vm_cfg_disk_datastore)) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth().testTag("vm_cfg_disk_datastore"),
                )
            }
            val selectedDs = datastores.firstOrNull { it.name == diskDatastore.trim() }
            val hintFreeBytes = selectedDs?.freeBytes ?: cfg.datastoreFreeBytes
            val hintCapacityBytes = selectedDs?.capacityBytes ?: cfg.datastoreCapacityBytes
            if (hintFreeBytes > 0 || hintCapacityBytes > 0) {
                val dsName = diskDatastore.trim().ifBlank { cfg.datastoreName }
                Text(
                    stringResource(
                        R.string.vm_cfg_disk_hint,
                        dsName.ifBlank { "—" },
                        DashboardMath.formatBytes(hintFreeBytes),
                    ),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.testTag("vm_cfg_disk_hint"),
                )
            }
            diskErrorRes?.let { res ->
                Text(
                    stringResource(res),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                    modifier = Modifier.testTag("vm_cfg_disk_error"),
                )
            }
            Button(
                onClick = {
                    val gb = diskGb.trim().toLongOrNull()
                    val errRes = when {
                        gb == null || gb !in 1L..60000L -> R.string.vm_cfg_disk_err_capacity
                        diskDatastore.isBlank() -> R.string.vm_cfg_disk_err_datastore
                        else -> null
                    }
                    diskErrorRes = errRes
                    if (errRes == null && gb != null) {
                        actions.diskAdd(gb, diskThin, diskDatastore.trim())
                    }
                },
                modifier = Modifier.testTag("vm_cfg_disk_add"),
            ) {
                Text(stringResource(R.string.vm_cfg_disk_add))
            }
        }
    }

    // --- устройства
    var pendingRemoveDevice by remember(cfg) { mutableStateOf<VmDeviceUi?>(null) }

    SectionTitle(stringResource(R.string.vm_cfg_section_devices))
    Card(modifier = Modifier.fillMaxWidth().testTag("vm_cfg_devices")) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            if (cfg.devices.isEmpty()) {
                Text(
                    stringResource(R.string.vm_cfg_devices_empty),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            } else {
                cfg.devices.forEach { dev ->
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.fillMaxWidth().testTag("vm_cfg_device_${dev.key}"),
                    ) {
                        Column(Modifier.weight(1f)) {
                            Text(
                                dev.label.ifBlank { dev.kind },
                                style = MaterialTheme.typography.bodyMedium,
                            )
                            val sub = listOf(dev.kind, dev.summary)
                                .filter { it.isNotBlank() }
                                .joinToString(" · ")
                            if (sub.isNotEmpty()) {
                                Text(
                                    sub,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                        if (dev.removable) {
                            IconButton(
                                onClick = { pendingRemoveDevice = dev },
                                modifier = Modifier.testTag("vm_cfg_device_remove_${dev.key}"),
                            ) {
                                Icon(
                                    painterResource(R.drawable.ic_delete),
                                    contentDescription = stringResource(R.string.vm_manage_delete_cd),
                                    tint = MaterialTheme.colorScheme.error,
                                )
                            }
                        }
                    }
                }
            }
        }
    }
    pendingRemoveDevice?.let { dev ->
        AlertDialog(
            onDismissRequest = { pendingRemoveDevice = null },
            modifier = Modifier.testTag("vm_cfg_device_dialog"),
            title = { Text(stringResource(R.string.vm_cfg_device_confirm_title)) },
            text = {
                Text(
                    stringResource(
                        R.string.vm_cfg_device_confirm_body,
                        dev.label.ifBlank { dev.kind },
                    ),
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        pendingRemoveDevice = null
                        actions.deviceRemove(dev.key)
                    },
                    colors = ButtonDefaults.buttonColors(
                        containerColor = MaterialTheme.colorScheme.error,
                    ),
                    modifier = Modifier.testTag("vm_cfg_device_confirm"),
                ) {
                    Text(stringResource(R.string.vm_manage_confirm))
                }
            },
            dismissButton = {
                TextButton(
                    onClick = { pendingRemoveDevice = null },
                    modifier = Modifier.testTag("vm_cfg_device_cancel"),
                ) {
                    Text(stringResource(R.string.cancel))
                }
            },
        )
    }
}

// -------------------------------------------------------------------- консоль

@Composable
private fun screenshotErrorText(err: String): String =
    if (err.contains("UNSUPPORTED_VERSION")) {
        stringResource(R.string.vm_console_screenshot_unsupported)
    } else {
        err
    }

@Composable
private fun ConsoleTab(ui: VmManageUi, actions: VmManageActions, modifier: Modifier = Modifier) {
    val shot = ui.screenshot
    val bitmap = remember(shot?.dataBase64) {
        if (shot == null || shot.dataBase64.isBlank()) {
            null
        } else {
            try {
                val raw = Base64.decode(shot.dataBase64, Base64.DEFAULT)
                BitmapFactory.decodeByteArray(raw, 0, raw.size)
            } catch (e: Exception) {
                null
            }
        }
    }

    Column(modifier = modifier, verticalArrangement = Arrangement.spacedBy(12.dp)) {
    // --- скриншот
    SectionTitle(stringResource(R.string.vm_console_section_screenshot))
    Card(modifier = Modifier.fillMaxWidth().testTag("vm_console_screenshot_card")) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Button(
                    onClick = actions.screenshotRefresh,
                    modifier = Modifier.testTag("vm_console_capture"),
                ) {
                    Text(stringResource(R.string.vm_console_capture))
                }
                Text(
                    stringResource(R.string.vm_console_auto),
                    style = MaterialTheme.typography.bodySmall,
                    modifier = Modifier.weight(1f),
                )
                Switch(
                    checked = ui.screenshotAuto,
                    onCheckedChange = actions.screenshotSetAuto,
                    modifier = Modifier.testTag("vm_console_auto"),
                )
            }
            if (ui.screenshotAuto) {
                Text(
                    stringResource(R.string.vm_console_auto_hint),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.testTag("vm_console_auto_hint"),
                )
            }
            if (ui.screenshotLoading) {
                LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
            }
            ui.screenshotError?.let { err ->
                Card(
                    colors = CardDefaults.cardColors(
                        containerColor = MaterialTheme.colorScheme.errorContainer,
                    ),
                    modifier = Modifier.fillMaxWidth().testTag("vm_console_screenshot_error"),
                ) {
                    Column(Modifier.padding(12.dp)) {
                        Text(
                            stringResource(R.string.vm_console_screenshot_error),
                            style = MaterialTheme.typography.titleSmall,
                            color = MaterialTheme.colorScheme.onErrorContainer,
                        )
                        Text(
                            screenshotErrorText(err),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onErrorContainer,
                        )
                    }
                }
            }
            if (shot != null) {
                if (bitmap != null) {
                    Image(
                        bitmap = bitmap.asImageBitmap(),
                        contentDescription = stringResource(R.string.vm_console_screenshot_cd),
                        modifier = Modifier.fillMaxWidth().heightIn(max = 220.dp).testTag("vm_console_screenshot_image"),
                        contentScale = ContentScale.Fit,
                    )
                } else {
                    Text(
                        stringResource(R.string.vm_console_screenshot_invalid),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                    )
                }
                Text(
                    stringResource(
                        R.string.vm_console_screenshot_meta,
                        shot.width,
                        shot.height,
                        formatTs(shot.capturedAt),
                    ),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            } else if (ui.screenshotError.isNullOrBlank() && !ui.screenshotLoading) {
                Text(
                    stringResource(R.string.vm_console_no_screenshot),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.testTag("vm_console_no_screenshot"),
                )
            }
        }
    }

    // --- логи vmware.log
    SectionTitle(stringResource(R.string.vm_console_section_logs))
    // Карточка лога растягивается до низа экрана (weight 1f).
    Card(modifier = Modifier.fillMaxWidth().weight(1f).testTag("vm_console_logs_card")) {
        Column(Modifier.fillMaxSize().padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(
                modifier = Modifier.horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                listOf(200, 500, 1000).forEach { n ->
                    FilterChip(
                        selected = ui.logsLines == n,
                        onClick = { actions.logsLoad(n) },
                        label = { Text(n.toString()) },
                        modifier = Modifier.testTag("vm_console_logs_lines_$n"),
                    )
                }
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                OutlinedButton(
                    onClick = { actions.logsLoad(ui.logsLines) },
                    modifier = Modifier.testTag("vm_console_logs_refresh"),
                ) {
                    Text(stringResource(R.string.vm_console_logs_refresh))
                }
                ui.logs?.file?.takeIf { it.isNotBlank() }?.let { file ->
                    Text(
                        stringResource(R.string.vm_console_logs_file, file),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f).testTag("vm_console_logs_file"),
                    )
                }
            }
            if (ui.logsLoading) {
                LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
            }
            ui.logsError?.let { err ->
                Text(
                    err,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                    modifier = Modifier.testTag("vm_console_logs_error"),
                )
            }
            val logs = ui.logs
            if (logs != null) {
                if (logs.truncated) {
                    Text(
                        stringResource(R.string.vm_console_logs_truncated, ui.logsLines),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.tertiary,
                        modifier = Modifier.testTag("vm_console_logs_truncated"),
                    )
                }
                if (logs.lines.isEmpty()) {
                    Text(
                        stringResource(R.string.vm_console_logs_empty),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                } else {
                    val logScroll = rememberScrollState()
                    SelectionContainer(modifier = Modifier.fillMaxWidth().weight(1f)) {
                        Column(
                            modifier = Modifier
                                .fillMaxSize()
                                .verticalScroll(logScroll)
                                .testTag("vm_console_logs"),
                        ) {
                            logs.lines.forEach { line ->
                                Text(
                                    line,
                                    fontFamily = FontFamily.Monospace,
                                    fontSize = 10.sp,
                                )
                            }
                        }
                    }
                }
                if (logs.loadedAt > 0) {
                    Text(
                        stringResource(R.string.vm_console_logs_loaded, formatTs(logs.loadedAt)),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            } else if (!ui.logsLoading && ui.logsError == null) {
                Text(
                    stringResource(R.string.vm_console_logs_loading),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.testTag("vm_console_logs_loading"),
                )
            }
        }
    }
    }
}
