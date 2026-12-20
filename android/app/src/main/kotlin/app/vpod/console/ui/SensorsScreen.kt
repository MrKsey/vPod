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
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.vpod.console.R

/**
 * Этап 7 (раздел 9 ТЗ): датчики оборудования хоста (numericSensorInfo через
 * runtime.healthSystemRuntime — температура, вентиляторы, питание, состояние).
 * На 6.7 без IPMI список пуст — показывается пояснение. Данные из Room.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SensorsScreen(
    state: MainUiState,
    viewModel: MainViewModel,
    hostId: String,
    onBack: () -> Unit,
) {
    LaunchedEffect(hostId) { viewModel.openSensors(hostId) }
    val s = state.sensors?.takeIf { it.hostId == hostId }
    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Column {
                        Text(stringResource(R.string.sensors_title))
                        if (s != null && s.found && s.title.isNotBlank()) {
                            Text(
                                s.title,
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
                    IconButton(onClick = viewModel::refreshSensors) {
                        Icon(
                            painterResource(R.drawable.ic_refresh),
                            contentDescription = stringResource(R.string.cd_refresh),
                        )
                    }
                },
            )
        },
    ) { padding ->
        if (s == null) {
            Box(
                modifier = Modifier.fillMaxSize().padding(padding),
                contentAlignment = Alignment.Center,
            ) {
                CircularProgressIndicator()
            }
            return@Scaffold
        }
        if (!s.found) {
            Box(
                modifier = Modifier.fillMaxSize().padding(padding),
                contentAlignment = Alignment.Center,
            ) {
                Text(stringResource(R.string.dashboard_not_found))
            }
            return@Scaffold
        }
        PullToRefreshBox(
            isRefreshing = s.refreshing,
            onRefresh = viewModel::refreshSensors,
            modifier = Modifier.fillMaxSize().padding(padding),
        ) {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .testTag("sensors_content")
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 16.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                if (!state.online) {
                    OfflineBanner()
                }
                if (s.loading) {
                    LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                }
                if (s.sensors.isEmpty()) {
                    Card(modifier = Modifier.fillMaxWidth().testTag("sensors_empty")) {
                        Column(
                            Modifier.padding(16.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            Text(
                                stringResource(R.string.sensors_empty_title),
                                style = MaterialTheme.typography.titleSmall,
                            )
                            Text(
                                stringResource(R.string.sensors_empty_hint),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                } else {
                    val summary = Stage7Math.sensorSummary(s.sensors)
                    Text(
                        stringResource(
                            R.string.sensors_summary,
                            summary.total,
                            summary.ok,
                            summary.warning,
                            summary.critical,
                        ),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.testTag("sensors_summary"),
                    )
                    // Группировка по типу датчика (Temperature, Fan, Voltage, ...).
                    s.sensors.groupBy { it.sensorType.ifBlank { "—" } }.forEach { (type, list) ->
                        SectionTitle(type)
                        Card(modifier = Modifier.fillMaxWidth()) {
                            Column(
                                Modifier.padding(12.dp),
                                verticalArrangement = Arrangement.spacedBy(10.dp),
                            ) {
                                list.forEach { sensor ->
                                    SensorRow(sensor)
                                }
                            }
                        }
                    }
                }
                state.error?.let { err ->
                    ErrorCard(err)
                }
                Spacer(Modifier.height(24.dp))
            }
        }
    }
}

@Composable
private fun healthColor(kind: Stage7Math.HealthKind): Color = when (kind) {
    Stage7Math.HealthKind.OK -> MaterialTheme.colorScheme.primary
    Stage7Math.HealthKind.WARNING -> MaterialTheme.colorScheme.tertiary
    Stage7Math.HealthKind.CRITICAL -> MaterialTheme.colorScheme.error
    Stage7Math.HealthKind.UNKNOWN -> MaterialTheme.colorScheme.outline
}

@Composable
private fun healthLabel(kind: Stage7Math.HealthKind): String = when (kind) {
    Stage7Math.HealthKind.OK -> stringResource(R.string.sensors_status_ok)
    Stage7Math.HealthKind.WARNING -> stringResource(R.string.sensors_status_warning)
    Stage7Math.HealthKind.CRITICAL -> stringResource(R.string.sensors_status_critical)
    Stage7Math.HealthKind.UNKNOWN -> stringResource(R.string.sensors_status_unknown)
}

@Composable
private fun SensorRow(sensor: SensorRowUi) {
    val color = healthColor(sensor.health)
    Row(
        modifier = Modifier.fillMaxWidth().testTag("sensor_${sensor.sensorId}"),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        StatusDot(color)
        Spacer(Modifier.width(8.dp))
        Column(Modifier.weight(1f)) {
            Text(
                sensor.name.ifBlank { sensor.sensorId },
                style = MaterialTheme.typography.bodyMedium,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                healthLabel(sensor.health),
                style = MaterialTheme.typography.bodySmall,
                color = color,
            )
        }
        Spacer(Modifier.width(8.dp))
        Text(
            Stage7Math.formatSensorValue(sensor.value, sensor.unit),
            style = MaterialTheme.typography.titleSmall,
        )
    }
}
