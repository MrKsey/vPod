package app.vpod.console.ui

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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Card
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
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
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.vpod.console.R

/**
 * Этап 7 (раздел 9 ТЗ): карточка ВМ — состояние, гостевая ОС, vCPU/память, IP,
 * VMware Tools, снапшоты, хост, потребление (последние значения и серии за час).
 * Данные читаются только из Room — работает и в офлайн-режиме; клик по
 * спарклайну или кнопка «Графики» открывают графики ВМ.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun VmDetailScreen(
    state: MainUiState,
    viewModel: MainViewModel,
    hostId: String,
    morId: String,
    onBack: () -> Unit,
    onOpenGraph: (String) -> Unit = {},
    onOpenManage: () -> Unit = {},
) {
    LaunchedEffect(hostId, morId) { viewModel.openVm(hostId, morId) }
    val vm = state.vmDetail?.takeIf { it.hostId == hostId && it.morId == morId }
    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.vm_detail_title)) },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(
                            painterResource(R.drawable.ic_arrow_back),
                            contentDescription = stringResource(R.string.cd_back),
                        )
                    }
                },
                actions = {
                    // Этапы 10–13: управление ВМ (питание, снапшоты, конфигурация, экран и логи).
                    IconButton(
                        onClick = onOpenManage,
                        modifier = Modifier.testTag("vm_btn_manage"),
                    ) {
                        Icon(
                            painterResource(R.drawable.ic_tune),
                            contentDescription = stringResource(R.string.btn_vm_manage),
                        )
                    }
                    // Этап 7: графики ВМ (маршрут graphs/{hostId}?vm=...).
                    IconButton(
                        onClick = { onOpenGraph("") },
                        modifier = Modifier.testTag("vm_btn_graphs"),
                    ) {
                        Icon(
                            painterResource(R.drawable.ic_show_chart),
                            contentDescription = stringResource(R.string.btn_graphs),
                        )
                    }
                    IconButton(onClick = viewModel::refreshVm) {
                        Icon(
                            painterResource(R.drawable.ic_refresh),
                            contentDescription = stringResource(R.string.cd_refresh),
                        )
                    }
                },
            )
        },
    ) { padding ->
        if (vm == null) {
            Box(
                modifier = Modifier.fillMaxSize().padding(padding),
                contentAlignment = Alignment.Center,
            ) {
                CircularProgressIndicator()
            }
            return@Scaffold
        }
        if (!vm.found) {
            Box(
                modifier = Modifier.fillMaxSize().padding(padding),
                contentAlignment = Alignment.Center,
            ) {
                Text(stringResource(R.string.vm_not_found))
            }
            return@Scaffold
        }
        PullToRefreshBox(
            isRefreshing = vm.refreshing,
            onRefresh = viewModel::refreshVm,
            modifier = Modifier.fillMaxSize().padding(padding),
        ) {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .testTag("vm_detail_content")
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 16.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                if (!state.online) {
                    OfflineBanner()
                }
                if (vm.loading) {
                    LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                }
                VmHeaderCard(vm)
                SectionTitle(stringResource(R.string.vm_section_resources))
                VmResourcesCard(vm)
                SectionTitle(stringResource(R.string.vm_section_consumption))
                VmConsumptionCard(vm, onOpenGraph)
                state.error?.let { err ->
                    ErrorCard(err)
                }
                Spacer(Modifier.height(24.dp))
            }
        }
    }
}

@Composable
private fun vmPowerColor(vm: VmDetailUi): Color = when {
    vm.isRunning -> MaterialTheme.colorScheme.primary
    vm.isSuspended -> MaterialTheme.colorScheme.tertiary
    else -> MaterialTheme.colorScheme.outline
}

@Composable
private fun vmPowerLabel(vm: VmDetailUi): String = when {
    vm.isRunning -> stringResource(R.string.vm_powered_on)
    vm.isSuspended -> stringResource(R.string.vm_suspended)
    else -> stringResource(R.string.vm_powered_off)
}

/** Подпись VMware Tools из toolsStatus (toolsOk/toolsOld/toolsNotRunning/...). */
@Composable
private fun vmToolsLabel(status: String): String = when (Stage7Math.toolsState(status)) {
    Stage7Math.ToolsState.OK -> stringResource(R.string.vm_tools_ok)
    Stage7Math.ToolsState.OLD -> stringResource(R.string.vm_tools_old)
    Stage7Math.ToolsState.NOT_RUNNING -> stringResource(R.string.vm_tools_not_running)
    Stage7Math.ToolsState.NOT_INSTALLED -> stringResource(R.string.vm_tools_not_installed)
    Stage7Math.ToolsState.UNMANAGED -> stringResource(R.string.vm_tools_unmanaged)
    Stage7Math.ToolsState.UNKNOWN ->
        if (status.isBlank()) "—" else stringResource(R.string.vm_tools_unknown, status)
}

/** Шапка карточки ВМ: имя, состояние питания, признак устаревания. */
@Composable
private fun VmHeaderCard(vm: VmDetailUi) {
    val color = vmPowerColor(vm)
    Card(modifier = Modifier.fillMaxWidth().testTag("vm_header")) {
        Column(
            Modifier.padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                StatusDot(color)
                Spacer(Modifier.width(8.dp))
                Column(Modifier.weight(1f)) {
                    Text(
                        vm.name.ifBlank { vm.morId },
                        style = MaterialTheme.typography.titleMedium,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                Spacer(Modifier.width(8.dp))
                Text(vmPowerLabel(vm), style = MaterialTheme.typography.labelLarge, color = color)
            }
            if (vm.connecting) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(12.dp),
                        strokeWidth = 2.dp,
                        color = MaterialTheme.colorScheme.primary,
                    )
                    Spacer(Modifier.width(6.dp))
                    Text(
                        stringResource(R.string.host_status_connecting),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.primary,
                    )
                }
            } else if (vm.stale) {
                Text(
                    stringResource(R.string.host_status_stale),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.tertiary,
                )
            }
        }
    }
}

/** Строка «подпись — значение» карточки ресурсов. */
@Composable
private fun InfoRow(label: String, value: String, valueColor: Color = Color.Unspecified) {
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

/** Ресурсы и сведения ВМ: гостевая ОС, IP, Tools, снапшоты, хост (Power state — в шапке). */
@Composable
private fun VmResourcesCard(vm: VmDetailUi) {
    Card(modifier = Modifier.fillMaxWidth().testTag("vm_resources")) {
        Column(
            Modifier.padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            InfoRow(stringResource(R.string.vm_field_guest), vm.guestFullName.ifBlank { "—" })
            InfoRow(stringResource(R.string.vm_field_connection), vm.connectionState.ifBlank { "—" })
            InfoRow(stringResource(R.string.vm_field_ip), vm.guestIp?.takeIf { it.isNotBlank() } ?: "—")
            InfoRow(stringResource(R.string.vm_field_tools), vmToolsLabel(vm.toolsStatus))
            InfoRow(
                stringResource(R.string.vm_field_snapshots),
                when {
                    vm.snapshotCount == null -> "—"
                    vm.snapshotCount == 0 -> stringResource(R.string.vm_snapshots_none)
                    else -> vm.snapshotCount.toString()
                },
            )
            InfoRow(stringResource(R.string.vm_field_host), vm.hostTitle.ifBlank { "—" })
            InfoRow(stringResource(R.string.vm_field_vcpu), vm.numCpu?.toString() ?: "—")
            InfoRow(
                stringResource(R.string.vm_field_memory),
                vm.memoryMB?.let { stringResource(R.string.vm_memory_mb, it) } ?: "—",
            )
        }
    }
}

/** Потребление ВМ: последние значения CPU/RAM/диск/сеть, quickStats и спарклайны. */
@Composable
private fun VmConsumptionCard(vm: VmDetailUi, onOpenGraph: (String) -> Unit) {
    Card(modifier = Modifier.fillMaxWidth().testTag("vm_consumption")) {
        Column(
            Modifier.padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            if (!vm.hasMetrics) {
                Text(
                    stringResource(R.string.vm_not_collected),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.testTag("vm_no_metrics"),
                )
            }
            InfoRow(
                stringResource(R.string.vm_field_cpu_usage),
                vm.cpuPct?.let { GraphMath.formatValue(it, "pct") } ?: "—",
            )
            InfoRow(
                stringResource(R.string.vm_field_mem_usage),
                vm.memPct?.let { GraphMath.formatValue(it, "pct") } ?: "—",
            )
            InfoRow(
                stringResource(R.string.vm_field_disk_usage),
                vm.diskPct?.let { GraphMath.formatValue(it, "pct") } ?: "—",
            )
            InfoRow(
                stringResource(R.string.vm_field_net_usage),
                vm.netKbps?.let { GraphMath.formatValue(it, "kbps") } ?: "—",
            )
            InfoRow(
                stringResource(R.string.vm_field_cpu_mhz),
                vm.cpuMhz?.let { GraphMath.formatValue(it, "mhz") } ?: "—",
            )
            InfoRow(
                stringResource(R.string.vm_field_mem_mb),
                vm.memUsageMb?.let { GraphMath.formatValue(it, "mb") } ?: "—",
            )
            if (vm.cpuSeries.isNotEmpty() || vm.memSeries.isNotEmpty() ||
                vm.diskSeries.isNotEmpty() || vm.netSeries.isNotEmpty()
            ) {
                // Спарклайны за час: клик открывает графики ВМ с этой метрикой.
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    SparkCard(
                        title = stringResource(R.string.metric_cpu),
                        points = vm.cpuSeries,
                        isPct = true,
                        onClick = { onOpenGraph("cpu.usage.average") },
                        modifier = Modifier.weight(1f).testTag("vm_spark_cpu"),
                    )
                    SparkCard(
                        title = stringResource(R.string.metric_ram),
                        points = vm.memSeries,
                        isPct = true,
                        onClick = { onOpenGraph("mem.usage.average") },
                        modifier = Modifier.weight(1f).testTag("vm_spark_mem"),
                    )
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    SparkCard(
                        title = stringResource(R.string.metric_disk),
                        points = vm.diskSeries,
                        isPct = false,
                        onClick = { onOpenGraph("disk.usage.average") },
                        modifier = Modifier.weight(1f).testTag("vm_spark_disk"),
                    )
                    SparkCard(
                        title = stringResource(R.string.metric_net),
                        points = vm.netSeries,
                        isPct = false,
                        onClick = { onOpenGraph("net.usage.average") },
                        modifier = Modifier.weight(1f).testTag("vm_spark_net"),
                    )
                }
                Text(
                    stringResource(R.string.vm_graphs_hint),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}
