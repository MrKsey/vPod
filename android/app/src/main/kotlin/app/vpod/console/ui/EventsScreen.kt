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
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Card
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.PrimaryTabRow
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Tab
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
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
 * Этап 7 (раздел 9 ТЗ): лента событий хоста (EventManager.QueryEvents →
 * HistoryCollector) и задач (TaskManager.recentTask) из Room. Вкладки
 * «Events» и «Tasks»; фильтр по важности и поиск по сообщению/типу/ВМ/пользователю.
 * Данные читаются только из Room — работает и в офлайн-режиме.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun EventsScreen(
    state: MainUiState,
    viewModel: MainViewModel,
    hostId: String,
    onBack: () -> Unit,
) {
    LaunchedEffect(hostId) { viewModel.openEvents(hostId) }
    val ev = state.events?.takeIf { it.hostId == hostId }
    var tab by rememberSaveable { mutableIntStateOf(0) }
    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Column {
                        Text(stringResource(R.string.events_title))
                        if (ev != null && ev.found && ev.title.isNotBlank()) {
                            Text(
                                ev.title,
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
                    IconButton(onClick = viewModel::refreshEvents) {
                        Icon(
                            painterResource(R.drawable.ic_refresh),
                            contentDescription = stringResource(R.string.cd_refresh),
                        )
                    }
                },
            )
        },
    ) { padding ->
        if (ev == null) {
            Box(
                modifier = Modifier.fillMaxSize().padding(padding),
                contentAlignment = Alignment.Center,
            ) {
                CircularProgressIndicator()
            }
            return@Scaffold
        }
        if (!ev.found) {
            Box(
                modifier = Modifier.fillMaxSize().padding(padding),
                contentAlignment = Alignment.Center,
            ) {
                Text(stringResource(R.string.dashboard_not_found))
            }
            return@Scaffold
        }
        PullToRefreshBox(
            isRefreshing = ev.refreshing,
            onRefresh = viewModel::refreshEvents,
            modifier = Modifier.fillMaxSize().padding(padding),
        ) {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .testTag("events_content")
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 16.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                if (!state.online) {
                    OfflineBanner()
                }
                if (ev.loading) {
                    LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                }
                PrimaryTabRow(selectedTabIndex = tab, modifier = Modifier.testTag("events_tabs")) {
                    Tab(
                        selected = tab == 0,
                        onClick = { tab = 0 },
                        text = { Text(stringResource(R.string.events_tab_events, ev.events.size)) },
                        modifier = Modifier.testTag("events_tab_events"),
                    )
                    Tab(
                        selected = tab == 1,
                        onClick = { tab = 1 },
                        text = { Text(stringResource(R.string.events_tab_tasks, ev.tasks.size)) },
                        modifier = Modifier.testTag("events_tab_tasks"),
                    )
                }
                if (tab == 0) {
                    EventsList(ev, viewModel)
                } else {
                    TasksList(ev.tasks)
                }
                state.error?.let { err ->
                    ErrorCard(err)
                }
                Spacer(Modifier.height(24.dp))
            }
        }
    }
}

// --------------------------------------------------------------- события

@Composable
private fun EventsList(ev: EventsUi, viewModel: MainViewModel) {
    OutlinedTextField(
        value = ev.query,
        onValueChange = viewModel::setEventQuery,
        placeholder = { Text(stringResource(R.string.events_search_hint)) },
        leadingIcon = {
            Icon(painterResource(R.drawable.ic_search), contentDescription = null)
        },
        trailingIcon = if (ev.query.isNotEmpty()) {
            {
                IconButton(onClick = { viewModel.setEventQuery("") }) {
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
        modifier = Modifier.fillMaxWidth().testTag("event_search"),
    )
    Row(
        modifier = Modifier.horizontalScroll(rememberScrollState()),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Stage7Math.EventFilter.entries.forEach { f ->
            FilterChip(
                selected = ev.filter == f,
                onClick = { viewModel.setEventFilter(f) },
                label = { Text(eventFilterLabel(f)) },
                modifier = Modifier.testTag("event_filter_${f.name}"),
            )
        }
    }
    val filtered = remember(ev.events, ev.filter, ev.query) {
        Stage7Math.filterEvents(ev.events, ev.filter, ev.query)
    }
    when {
        ev.events.isEmpty() -> Text(
            stringResource(R.string.events_empty),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.testTag("events_empty"),
        )
        filtered.isEmpty() -> Text(
            stringResource(R.string.events_empty_filtered),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.testTag("events_empty_filtered"),
        )
        else -> Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            filtered.forEach { e ->
                EventCard(e)
            }
        }
    }
}

@Composable
private fun eventFilterLabel(filter: Stage7Math.EventFilter): String = when (filter) {
    Stage7Math.EventFilter.ALL -> stringResource(R.string.filter_all)
    Stage7Math.EventFilter.ERROR -> stringResource(R.string.events_filter_error)
    Stage7Math.EventFilter.WARNING -> stringResource(R.string.events_filter_warning)
    Stage7Math.EventFilter.INFO -> stringResource(R.string.events_filter_info)
}

@Composable
private fun severityColor(severity: Stage7Math.Severity): Color = when (severity) {
    Stage7Math.Severity.ERROR -> MaterialTheme.colorScheme.error
    Stage7Math.Severity.WARNING -> MaterialTheme.colorScheme.tertiary
    Stage7Math.Severity.INFO -> MaterialTheme.colorScheme.primary
}

@Composable
private fun severityLabel(severity: Stage7Math.Severity): String = when (severity) {
    Stage7Math.Severity.ERROR -> stringResource(R.string.events_severity_error)
    Stage7Math.Severity.WARNING -> stringResource(R.string.events_severity_warning)
    Stage7Math.Severity.INFO -> stringResource(R.string.events_severity_info)
}

@Composable
private fun EventCard(e: EventRowUi) {
    val color = severityColor(e.severity)
    Card(modifier = Modifier.fillMaxWidth()) {
        Row(Modifier.padding(12.dp), verticalAlignment = Alignment.Top) {
            StatusDot(color, Modifier.padding(top = 4.dp))
            Spacer(Modifier.width(8.dp))
            Column(
                Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(severityLabel(e.severity), style = MaterialTheme.typography.labelSmall, color = color)
                    Spacer(Modifier.width(8.dp))
                    Text(
                        Stage7Math.formatEventTime(e.ts),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Text(
                    e.message.ifBlank { e.type },
                    style = MaterialTheme.typography.bodyMedium,
                    maxLines = 4,
                    overflow = TextOverflow.Ellipsis,
                )
                val meta = buildList {
                    e.vmName?.takeIf { it.isNotBlank() }?.let { add(stringResource(R.string.events_vm, it)) }
                    if (e.userName.isNotBlank()) add(stringResource(R.string.events_user, e.userName))
                    if (e.type.isNotBlank()) add(e.type)
                }.joinToString(" · ")
                if (meta.isNotEmpty()) {
                    Text(
                        meta,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
    }
}

// --------------------------------------------------------------- задачи

@Composable
private fun taskStateLabel(t: TaskRowUi): String = when (t.state) {
    Stage7Math.TaskState.SUCCESS -> stringResource(R.string.task_state_success)
    Stage7Math.TaskState.ERROR -> stringResource(R.string.task_state_error)
    Stage7Math.TaskState.RUNNING -> stringResource(R.string.task_state_running)
    Stage7Math.TaskState.QUEUED -> stringResource(R.string.task_state_queued)
    Stage7Math.TaskState.UNKNOWN ->
        if (t.rawState.isBlank()) "—" else stringResource(R.string.task_state_unknown, t.rawState)
}

@Composable
private fun taskStateColor(state: Stage7Math.TaskState): Color = when (state) {
    Stage7Math.TaskState.SUCCESS -> MaterialTheme.colorScheme.primary
    Stage7Math.TaskState.ERROR -> MaterialTheme.colorScheme.error
    Stage7Math.TaskState.RUNNING -> MaterialTheme.colorScheme.tertiary
    Stage7Math.TaskState.QUEUED, Stage7Math.TaskState.UNKNOWN -> MaterialTheme.colorScheme.outline
}

@Composable
private fun TasksList(tasks: List<TaskRowUi>) {
    if (tasks.isEmpty()) {
        Text(
            stringResource(R.string.tasks_empty),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.testTag("tasks_empty"),
        )
        return
    }
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        tasks.forEach { t ->
            TaskCard(t)
        }
    }
}

@Composable
private fun TaskCard(t: TaskRowUi) {
    val color = taskStateColor(t.state)
    Card(modifier = Modifier.fillMaxWidth()) {
        Column(
            Modifier.padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    t.description.ifBlank { t.taskKey },
                    style = MaterialTheme.typography.titleSmall,
                    modifier = Modifier.weight(1f),
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                Spacer(Modifier.width(8.dp))
                Text(taskStateLabel(t), style = MaterialTheme.typography.labelMedium, color = color)
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    Stage7Math.formatEventTime(t.ts),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                val progress = t.progress
                if (progress != null && t.state == Stage7Math.TaskState.RUNNING) {
                    Text(
                        stringResource(R.string.task_progress, progress),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            val progress = t.progress
            if (progress != null && t.state == Stage7Math.TaskState.RUNNING) {
                LinearProgressIndicator(
                    progress = { progress / 100f },
                    modifier = Modifier.fillMaxWidth(),
                )
            }
            t.errorMsg?.let { msg ->
                Text(msg, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
            }
        }
    }
}
