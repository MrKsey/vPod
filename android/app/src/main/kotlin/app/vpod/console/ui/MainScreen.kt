package app.vpod.console.ui

import android.net.Uri
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.navigation.NavType
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import androidx.navigation.navArgument
import app.vpod.console.R
import app.vpod.console.data.AppSettings
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

private const val ROUTE_HOSTS = "hosts"
private const val ROUTE_ADD = "add"
private const val ROUTE_DASHBOARD = "dashboard/{hostId}"
private const val ROUTE_GRAPHS = "graphs/{hostId}?metric={metric}&vm={vm}"
private const val ROUTE_VM = "vm/{hostId}/{morId}"
private const val ROUTE_EVENTS = "events/{hostId}"
private const val ROUTE_SENSORS = "sensors/{hostId}"
private const val ROUTE_ALERTS = "alerts/{hostId}"
private const val ROUTE_VM_MANAGE = "vm/manage/{hostId}/{morId}"
private const val ROUTE_HOST_MANAGE = "host/manage/{hostId}"
private const val ROUTE_ABOUT = "about"
private const val ARG_HOST_ID = "hostId"
private const val ARG_METRIC = "metric"
private const val ARG_VM = "vm"
private const val ARG_MOR_ID = "morId"

/**
 * Корень UI (этап 5): навигация Compose — «Хосты» → мастер добавления → дашборд хоста.
 * Диалоги (сертификат TOFU, настройки, «О программе», отладка, удаление хоста)
 * показываются поверх текущего экрана.
 */
@Composable
fun VpodApp(viewModel: MainViewModel) {
    val state = viewModel.state
    val nav = rememberNavController()

    // Проверка обновлений (как в Y-Node): новая версия показывается диалогом
    // поверх любого экрана — и при автопроверке на старте, и по кнопке в About.
    var updateDialogVersion by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(state.update.availableVersion) {
        if (state.update.availableVersion.isNotEmpty()) {
            updateDialogVersion = state.update.availableVersion
        }
    }

    // Навигационное событие ViewModel: «Сохранить и открыть» из мастера.
    LaunchedEffect(state.navigateToDashboard) {
        val id = state.navigateToDashboard ?: return@LaunchedEffect
        viewModel.consumeNavigateToDashboard()
        nav.navigate("dashboard/${Uri.encode(id)}") {
            popUpTo(ROUTE_HOSTS)
            launchSingleTop = true
        }
    }

    NavHost(navController = nav, startDestination = ROUTE_HOSTS) {
        composable(ROUTE_HOSTS) {
            HostsScreen(
                state = state,
                viewModel = viewModel,
                onAddHost = {
                    // Мастер добавления: «https://», legacy TLS и сохранение пароля включены.
                    viewModel.openAddHost()
                    nav.navigate(ROUTE_ADD) { launchSingleTop = true }
                },
                onOpenHost = { id ->
                    viewModel.openDashboard(id)
                    nav.navigate("dashboard/${Uri.encode(id)}") { launchSingleTop = true }
                },
                onOpenAbout = {
                    viewModel.openAboutScreen()
                    nav.navigate(ROUTE_ABOUT) { launchSingleTop = true }
                },
            )
        }
        composable(ROUTE_ADD) {
            AddHostScreen(
                state = state,
                viewModel = viewModel,
                onBack = {
                    viewModel.onLeaveScreen()
                    nav.popBackStack()
                },
            )
        }
        composable(
            route = ROUTE_DASHBOARD,
            arguments = listOf(navArgument(ARG_HOST_ID) { type = NavType.StringType }),
        ) { entry ->
            val hostId = entry.arguments?.getString(ARG_HOST_ID).orEmpty()
            DashboardScreen(
                state = state,
                viewModel = viewModel,
                hostId = hostId,
                onBack = {
                    viewModel.onLeaveScreen()
                    nav.popBackStack()
                },
                onOpenGraph = { metric ->
                    val encodedHost = Uri.encode(hostId)
                    val path = if (metric.isBlank()) {
                        "graphs/$encodedHost"
                    } else {
                        "graphs/$encodedHost?metric=${Uri.encode(metric)}"
                    }
                    nav.navigate(path) { launchSingleTop = true }
                },
                onOpenVm = { mor ->
                    nav.navigate("vm/${Uri.encode(hostId)}/${Uri.encode(mor)}") { launchSingleTop = true }
                },
                onOpenEvents = {
                    nav.navigate("events/${Uri.encode(hostId)}") { launchSingleTop = true }
                },
                onOpenSensors = {
                    nav.navigate("sensors/${Uri.encode(hostId)}") { launchSingleTop = true }
                },
                onOpenAlerts = {
                    nav.navigate("alerts/${Uri.encode(hostId)}") { launchSingleTop = true }
                },
                onOpenHostManage = {
                    nav.navigate("host/manage/${Uri.encode(hostId)}") { launchSingleTop = true }
                },
            )
        }
        // Этап 6: графики и история поверх Room (этап 7: и для ВМ — ?vm=<mor>).
        composable(
            route = ROUTE_GRAPHS,
            arguments = listOf(
                navArgument(ARG_HOST_ID) { type = NavType.StringType },
                navArgument(ARG_METRIC) {
                    type = NavType.StringType
                    defaultValue = ""
                },
                navArgument(ARG_VM) {
                    type = NavType.StringType
                    defaultValue = ""
                },
            ),
        ) { entry ->
            val hostId = entry.arguments?.getString(ARG_HOST_ID).orEmpty()
            val metric = entry.arguments?.getString(ARG_METRIC).orEmpty()
            val vm = entry.arguments?.getString(ARG_VM).orEmpty()
            GraphsScreen(
                state = state,
                viewModel = viewModel,
                hostId = hostId,
                initialMetric = metric,
                vmMor = vm,
                onBack = {
                    viewModel.onLeaveScreen()
                    nav.popBackStack()
                },
            )
        }
        // Этап 7: карточка ВМ.
        composable(
            route = ROUTE_VM,
            arguments = listOf(
                navArgument(ARG_HOST_ID) { type = NavType.StringType },
                navArgument(ARG_MOR_ID) { type = NavType.StringType },
            ),
        ) { entry ->
            val hostId = entry.arguments?.getString(ARG_HOST_ID).orEmpty()
            val morId = entry.arguments?.getString(ARG_MOR_ID).orEmpty()
            VmDetailScreen(
                state = state,
                viewModel = viewModel,
                hostId = hostId,
                morId = morId,
                onBack = {
                    viewModel.onLeaveScreen()
                    nav.popBackStack()
                },
                onOpenGraph = { metric ->
                    val encodedHost = Uri.encode(hostId)
                    val encodedMor = Uri.encode(morId)
                    val path = if (metric.isBlank()) {
                        "graphs/$encodedHost?vm=$encodedMor"
                    } else {
                        "graphs/$encodedHost?metric=${Uri.encode(metric)}&vm=$encodedMor"
                    }
                    nav.navigate(path) { launchSingleTop = true }
                },
                onOpenManage = {
                    nav.navigate("vm/manage/${Uri.encode(hostId)}/${Uri.encode(morId)}") { launchSingleTop = true }
                },
            )
        }
        // Этап 7: события и задачи хоста.
        composable(
            route = ROUTE_EVENTS,
            arguments = listOf(navArgument(ARG_HOST_ID) { type = NavType.StringType }),
        ) { entry ->
            val hostId = entry.arguments?.getString(ARG_HOST_ID).orEmpty()
            EventsScreen(
                state = state,
                viewModel = viewModel,
                hostId = hostId,
                onBack = {
                    viewModel.onLeaveScreen()
                    nav.popBackStack()
                },
            )
        }
        // Этап 7: датчики оборудования хоста.
        composable(
            route = ROUTE_SENSORS,
            arguments = listOf(navArgument(ARG_HOST_ID) { type = NavType.StringType }),
        ) { entry ->
            val hostId = entry.arguments?.getString(ARG_HOST_ID).orEmpty()
            SensorsScreen(
                state = state,
                viewModel = viewModel,
                hostId = hostId,
                onBack = {
                    viewModel.onLeaveScreen()
                    nav.popBackStack()
                },
            )
        }
        // Этап 8: локальные алерты и уведомления.
        composable(
            route = ROUTE_ALERTS,
            arguments = listOf(navArgument(ARG_HOST_ID) { type = NavType.StringType }),
        ) { entry ->
            val hostId = entry.arguments?.getString(ARG_HOST_ID).orEmpty()
            AlertsScreen(
                state = state,
                viewModel = viewModel,
                hostId = hostId,
                onBack = {
                    viewModel.onLeaveScreen()
                    nav.popBackStack()
                },
            )
        }
        // Этапы 10–13: управление ВМ (питание, снапшоты, конфигурация, экран и логи).
        composable(
            route = ROUTE_VM_MANAGE,
            arguments = listOf(
                navArgument(ARG_HOST_ID) { type = NavType.StringType },
                navArgument(ARG_MOR_ID) { type = NavType.StringType },
            ),
        ) { entry ->
            val hostId = entry.arguments?.getString(ARG_HOST_ID).orEmpty()
            val morId = entry.arguments?.getString(ARG_MOR_ID).orEmpty()
            VmManageRoute(
                state = state,
                viewModel = viewModel,
                hostId = hostId,
                morId = morId,
                onBack = {
                    viewModel.onLeaveScreen()
                    nav.popBackStack()
                },
            )
        }
        // Этап 14: управление хостом и SSH-канал.
        composable(
            route = ROUTE_HOST_MANAGE,
            arguments = listOf(navArgument(ARG_HOST_ID) { type = NavType.StringType }),
        ) { entry ->
            val hostId = entry.arguments?.getString(ARG_HOST_ID).orEmpty()
            HostManageRoute(
                state = state,
                viewModel = viewModel,
                hostId = hostId,
                onBack = {
                    viewModel.onLeaveScreen()
                    nav.popBackStack()
                },
            )
        }
        // Этап 15: полноценный экран «О программе» (Donate, Update, About).
        composable(ROUTE_ABOUT) {
            AboutScreen(
                state = state,
                viewModel = viewModel,
                onBack = {
                    viewModel.closeAboutScreen()
                    nav.popBackStack()
                },
            )
        }
    }

    state.probe?.let { probe ->
        ProbeDialog(
            probe = probe,
            busy = state.busy,
            onConfirm = viewModel::confirmProbe,
            onDismiss = viewModel::dismissProbe,
        )
    }

    // Этап 15: результат «Test connection» — всплывающее окно, как у Check certificate.
    state.connectTest?.let { result ->
        ConnectTestDialog(
            result = result,
            onDismiss = viewModel::dismissConnectTest,
            onOpenDashboard = {
                val id = result.hostId
                viewModel.dismissConnectTest()
                if (id != null) {
                    nav.navigate("dashboard/${Uri.encode(id)}") {
                        popUpTo(ROUTE_HOSTS)
                        launchSingleTop = true
                    }
                }
            },
        )
    }

    // Этап 15: редактирование подключения к хосту с главного экрана.
    state.editHost?.let { edit ->
        val darkTheme = MaterialTheme.colorScheme.background.luminance() < 0.5f
        EditHostDialog(
            edit = edit,
            darkTheme = darkTheme,
            onSetAlias = viewModel::editHostSetAlias,
            onSetUrl = viewModel::editHostSetUrl,
            onSetUser = viewModel::editHostSetUser,
            onSetPassword = viewModel::editHostSetPassword,
            onTogglePassword = viewModel::editHostTogglePassword,
            onSetRemember = viewModel::editHostSetRemember,
            onSetLegacy = viewModel::editHostSetLegacy,
            onSetAccent = viewModel::editHostSetAccent,
            onSave = viewModel::saveEditHost,
            onDismiss = viewModel::closeEditHost,
        )
    }

    if (state.showSettings) {
        SettingsDialog(
            settings = state.settings,
            onSave = viewModel::saveSettings,
            onDismiss = viewModel::closeSettings,
        )
    }

    if (state.showDebug) {
        state.debug?.let { debug ->
            DebugDialog(debug = debug, onDismiss = viewModel::closeDebug, onRunWorker = viewModel::runWorkerNow)
        }
    }

    state.pendingDeleteHost?.let { host ->
        DeleteHostDialog(
            host = host,
            onConfirm = viewModel::deleteHost,
            onDismiss = viewModel::cancelDeleteHost,
        )
    }

    // Диалог доступного обновления (как в Y-Node): открывает страницу релиза.
    updateDialogVersion?.let { version ->
        if (state.update.availableVersion.isNotEmpty()) {
            AlertDialog(
                onDismissRequest = { updateDialogVersion = null },
                title = { Text(stringResource(R.string.about_update_available_title)) },
                text = {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(stringResource(R.string.about_update_available_body, version))
                        if (state.update.notes.isNotEmpty()) {
                            Text(
                                state.update.notes,
                                style = MaterialTheme.typography.bodySmall,
                                maxLines = 8,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                },
                confirmButton = {
                    TextButton(
                        onClick = {
                            updateDialogVersion = null
                            viewModel.openReleasePage()
                        },
                        modifier = Modifier.testTag("about_update_open_release"),
                    ) {
                        Text(stringResource(R.string.about_update_open_release))
                    }
                },
                dismissButton = {
                    TextButton(onClick = { updateDialogVersion = null }) {
                        Text(stringResource(R.string.about_update_later))
                    }
                },
            )
        }
    }
}

/** Диалог подтверждения удаления хоста: каскадно удаляются данные и пароль. */
@Composable
private fun DeleteHostDialog(
    host: HostCardUi,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.host_delete_title)) },
        text = { Text(stringResource(R.string.host_delete_text, host.title)) },
        confirmButton = {
            Button(
                onClick = onConfirm,
                colors = ButtonDefaults.buttonColors(
                    containerColor = MaterialTheme.colorScheme.error,
                    contentColor = MaterialTheme.colorScheme.onError,
                ),
            ) {
                Text(stringResource(R.string.btn_delete))
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text(stringResource(R.string.cancel))
            }
        },
    )
}

@Composable
private fun ProbeDialog(
    probe: ProbeUiState,
    busy: Boolean,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
) {
    val info = probe.info
    AlertDialog(
        onDismissRequest = { if (!busy) onDismiss() },
        title = { Text(stringResource(R.string.cert_title)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(
                    stringResource(R.string.cert_sha256),
                    style = MaterialTheme.typography.labelMedium,
                )
                Text(
                    formatSha256Colon(info.sha256),
                    fontFamily = FontFamily.Monospace,
                    fontSize = 12.sp,
                )
                Text("Subject: ${info.subject}", fontSize = 12.sp)
                Text("Issuer: ${info.issuer}", fontSize = 12.sp)
                Text(stringResource(R.string.cert_not_after, info.notAfter), fontSize = 12.sp)
                Text(stringResource(R.string.cert_tls, info.protocol, info.cipher), fontSize = 12.sp)
                Spacer(Modifier.height(8.dp))
                when {
                    probe.matchesSaved -> Text(
                        stringResource(R.string.cert_matches),
                        color = MaterialTheme.colorScheme.primary,
                    )
                    probe.changed -> Text(
                        stringResource(R.string.cert_changed, formatSha256Colon(probe.savedPin ?: "")),
                        color = MaterialTheme.colorScheme.error,
                    )
                    else -> Text(stringResource(R.string.cert_new))
                }
            }
        },
        confirmButton = {
            Button(onClick = onConfirm, enabled = !busy) {
                Text(stringResource(if (probe.changed) R.string.cert_trust_changed else R.string.cert_trust))
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss, enabled = !busy) {
                Text(stringResource(R.string.cancel))
            }
        },
    )
}

/** Всплывающее окно результата «Test connection» (успех или ошибка). */
@Composable
private fun ConnectTestDialog(
    result: ConnectTestUi,
    onDismiss: () -> Unit,
    onOpenDashboard: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Text(
                stringResource(
                    if (result.ok) R.string.test_connection_title else R.string.test_connection_failed,
                ),
            )
        },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                val info = result.info
                if (result.ok && info != null) {
                    Text(
                        stringResource(R.string.add_check_ok),
                        style = MaterialTheme.typography.titleSmall,
                        color = MaterialTheme.colorScheme.primary,
                    )
                    Text(
                        stringResource(R.string.connected_title, info.productVersion, info.build),
                        style = MaterialTheme.typography.bodySmall,
                    )
                    Text(
                        stringResource(
                            R.string.connected_details,
                            info.hostApiVersion,
                            info.role,
                            info.permissions.size,
                        ),
                        style = MaterialTheme.typography.bodySmall,
                    )
                } else {
                    val err = result.error
                    if (err != null) {
                        Text(err.code.wire, style = MaterialTheme.typography.labelMedium)
                        if (err.message.isNotBlank()) {
                            Text(err.message, style = MaterialTheme.typography.bodyMedium)
                        }
                        if (err.hint.isNotBlank()) {
                            Text(
                                err.hint,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    } else {
                        Text(stringResource(R.string.test_connection_failed))
                    }
                }
            }
        },
        confirmButton = {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (result.ok && result.hostId != null) {
                    Button(onClick = onOpenDashboard) {
                        Text(stringResource(R.string.btn_open_dashboard))
                    }
                }
                TextButton(onClick = onDismiss) {
                    Text(stringResource(R.string.ok))
                }
            }
        },
    )
}

@Composable
private fun SettingsDialog(
    settings: AppSettings,
    onSave: (Int, Int, Int, Int, Int, Boolean, String, Boolean) -> Unit,
    onDismiss: () -> Unit,
) {
    var poll by remember(settings) { mutableStateOf(settings.pollIntervalSec.toString()) }
    var rawH by remember(settings) { mutableStateOf(settings.retention.rawHours.toString()) }
    var days5m by remember(settings) { mutableStateOf(settings.retention.rollup5mDays.toString()) }
    var days1h by remember(settings) { mutableStateOf(settings.retention.rollup1hDays.toString()) }
    var sizeMb by remember(settings) {
        mutableStateOf((settings.retention.dbSizeLimitBytes / (1024 * 1024)).toString())
    }
    var readOnly by remember(settings) { mutableStateOf(settings.readOnly) }
    var themeMode by remember(settings) { mutableStateOf(settings.themeMode) }
    var dynamicColor by remember(settings) { mutableStateOf(settings.dynamicColor) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.settings_title)) },
        text = {
            Column(
                Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                NumField(poll, { poll = it }, R.string.settings_poll)
                NumField(rawH, { rawH = it }, R.string.settings_retention_raw)
                NumField(days5m, { days5m = it }, R.string.settings_retention_5m)
                NumField(days1h, { days1h = it }, R.string.settings_retention_1h)
                NumField(sizeMb, { sizeMb = it }, R.string.settings_size_limit)
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Switch(checked = readOnly, onCheckedChange = { readOnly = it })
                    Spacer(Modifier.width(8.dp))
                    Text(stringResource(R.string.settings_read_only))
                }
                Text(
                    stringResource(R.string.settings_read_only_hint),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                // Этап 5 (раздел 9 ТЗ): тема и динамические цвета.
                Text(
                    stringResource(R.string.settings_theme),
                    style = MaterialTheme.typography.labelLarge,
                )
                listOf(
                    THEME_SYSTEM to R.string.theme_system,
                    THEME_LIGHT to R.string.theme_light,
                    THEME_DARK to R.string.theme_dark,
                ).forEach { (mode, labelRes) ->
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { themeMode = mode },
                    ) {
                        RadioButton(
                            selected = themeMode == mode,
                            onClick = { themeMode = mode },
                        )
                        Text(stringResource(labelRes))
                    }
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Switch(checked = dynamicColor, onCheckedChange = { dynamicColor = it })
                    Spacer(Modifier.width(8.dp))
                    Text(stringResource(R.string.settings_dynamic_color))
                }
            }
        },
        confirmButton = {
            Button(
                onClick = {
                    onSave(
                        poll.toIntOrNull() ?: settings.pollIntervalSec,
                        rawH.toIntOrNull() ?: settings.retention.rawHours.toInt(),
                        days5m.toIntOrNull() ?: settings.retention.rollup5mDays.toInt(),
                        days1h.toIntOrNull() ?: settings.retention.rollup1hDays.toInt(),
                        sizeMb.toIntOrNull()
                            ?: (settings.retention.dbSizeLimitBytes / (1024 * 1024)).toInt(),
                        readOnly,
                        themeMode,
                        dynamicColor,
                    )
                },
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

@Composable
private fun NumField(value: String, onChange: (String) -> Unit, labelRes: Int) {
    OutlinedTextField(
        value = value,
        onValueChange = { s -> if (s.length <= 7 && s.all { it.isDigit() }) onChange(s) },
        label = { Text(stringResource(labelRes)) },
        singleLine = true,
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
        modifier = Modifier.fillMaxWidth(),
    )
}

@Composable
private fun DebugDialog(debug: DebugUiState, onDismiss: () -> Unit, onRunWorker: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.debug_title)) },
        text = {
            Column {
                SelectionContainer {
                    Column(
                        Modifier.verticalScroll(rememberScrollState()),
                        verticalArrangement = Arrangement.spacedBy(3.dp),
                    ) {
                        val st = debug.stats
                        Text(
                            stringResource(
                                R.string.debug_size,
                                formatBytes(st.dbSizeBytes),
                                formatBytes(st.dbLogicalBytes),
                            ),
                            fontFamily = FontFamily.Monospace,
                            fontSize = 11.sp,
                        )
                        Text(
                            stringResource(R.string.debug_range, formatTs(st.oldestTs), formatTs(st.newestTs)),
                            fontFamily = FontFamily.Monospace,
                            fontSize = 11.sp,
                        )
                        Text(
                            stringResource(
                                R.string.debug_poll,
                                formatTs(st.lastPollAt),
                                formatTs(st.lastDownsampleAt),
                            ),
                            fontFamily = FontFamily.Monospace,
                            fontSize = 11.sp,
                        )
                        Text(
                            stringResource(R.string.debug_series, st.seriesCount, st.seriesCountForHost ?: 0L),
                            fontFamily = FontFamily.Monospace,
                            fontSize = 11.sp,
                        )
                        if (st.trimmedBySizeLimit) {
                            Text(
                                stringResource(R.string.debug_trimmed),
                                color = MaterialTheme.colorScheme.error,
                                fontSize = 11.sp,
                            )
                        }
                        Spacer(Modifier.height(4.dp))
                        st.tables.forEach { t ->
                            Text("${t.table}: ${t.rows}", fontFamily = FontFamily.Monospace, fontSize = 11.sp)
                        }
                        Spacer(Modifier.height(4.dp))
                        debug.series1h?.let { s ->
                            Text(formatCheck("1h", s), fontFamily = FontFamily.Monospace, fontSize = 11.sp)
                        }
                        debug.series24h?.let { s ->
                            Text(formatCheck("24h", s), fontFamily = FontFamily.Monospace, fontSize = 11.sp)
                        }
                    }
                }
                Spacer(Modifier.height(8.dp))
                OutlinedButton(onClick = onRunWorker, modifier = Modifier.fillMaxWidth()) {
                    Text(stringResource(R.string.btn_run_worker))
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

/** Обёртка экрана управления ВМ: состояние из ViewModel + колбэки (этапы 10–13). */
@Composable
private fun VmManageRoute(
    state: MainUiState,
    viewModel: MainViewModel,
    hostId: String,
    morId: String,
    onBack: () -> Unit,
) {
    LaunchedEffect(hostId, morId) { viewModel.openVmManage(hostId, morId) }
    val ui = state.vmManage?.takeIf { it.hostId == hostId && it.morId == morId }
    val actions = remember(viewModel) {
        VmManageActions(
            refresh = viewModel::refreshVmManage,
            loadSnapshots = viewModel::loadVmSnapshots,
            loadConfig = viewModel::loadVmConfig,
            powerOn = viewModel::vmPowerOn,
            powerOff = viewModel::vmPowerOff,
            suspendVm = viewModel::vmSuspend,
            resetVm = viewModel::vmReset,
            shutdownGuest = viewModel::vmShutdownGuest,
            rebootGuest = viewModel::vmRebootGuest,
            snapshotCreate = viewModel::vmSnapshotCreate,
            snapshotRevert = viewModel::vmSnapshotRevert,
            snapshotRemove = viewModel::vmSnapshotRemove,
            snapshotRemoveAll = viewModel::vmSnapshotRemoveAll,
            configSet = viewModel::vmConfigSet,
            diskAdd = viewModel::vmDiskAdd,
            deviceRemove = viewModel::vmDeviceRemove,
            screenshotRefresh = viewModel::vmScreenshotRefresh,
            screenshotSetAuto = viewModel::vmScreenshotSetAuto,
            logsLoad = viewModel::vmLogsLoad,
            clearMessage = viewModel::vmManageClearMessage,
        )
    }
    VmManageScreen(ui = ui, online = state.online, actions = actions, onBack = onBack)
}

/** Обёртка экрана управления хостом и SSH-канала (этап 14). */
@Composable
private fun HostManageRoute(
    state: MainUiState,
    viewModel: MainViewModel,
    hostId: String,
    onBack: () -> Unit,
) {
    LaunchedEffect(hostId) { viewModel.openHostManage(hostId) }
    val ui = state.hostManage?.takeIf { it.hostId == hostId }
    val actions = remember(viewModel) {
        HostManageActions(
            refresh = viewModel::refreshHostManage,
            loadServices = viewModel::hostLoadServices,
            enterMaintenance = viewModel::hostMaintenanceEnter,
            exitMaintenance = viewModel::hostMaintenanceExit,
            rebootHost = viewModel::hostReboot,
            shutdownHost = viewModel::hostShutdown,
            setService = viewModel::hostServiceSet,
            addVSwitch = viewModel::hostNetworkAddVSwitch,
            addPortgroup = viewModel::hostNetworkAddPortgroup,
            setDns = viewModel::hostNetworkSetDns,
            setNtp = viewModel::hostDatetimeSetNtp,
            addAccount = viewModel::hostAccountAdd,
            storageRescan = viewModel::hostStorageRescan,
            setSnmp = viewModel::hostSnmpSet,
            sshStatus = viewModel::hostSshStatus,
            sshExec = viewModel::hostSshExec,
            loadLogs = viewModel::hostLogsLoad,
            clearMessage = viewModel::hostManageClearMessage,
        )
    }
    HostManageScreen(ui = ui, online = state.online, actions = actions, onBack = onBack)
}

private fun formatCheck(window: String, c: SeriesCheck): String {
    fun num(v: Double?): String = v?.let { String.format(Locale.US, "%.2f", it) } ?: "—"
    return "$window ${c.metricKey} [${c.resolution}]: ${c.points} pts (raw ${c.rawPoints}), " +
        "gaps=${c.hasGaps}, avg=${num(c.avg)}, min=${num(c.min)}, max=${num(c.max)}"
}

/** Метка времени «dd.MM HH:mm:ss» для карточек и дашборда; «—» без данных. */
internal fun formatTs(ts: Long?): String {
    if (ts == null || ts <= 0) return "—"
    return SimpleDateFormat("dd.MM HH:mm:ss", Locale.getDefault()).format(Date(ts))
}

/** Размер в B/KB/MB для журнала вызовов и отладочного диалога. */
internal fun formatBytes(bytes: Long): String = when {
    bytes < 1024 -> "$bytes B"
    bytes < 1024 * 1024 -> String.format(Locale.US, "%.1f KB", bytes / 1024.0)
    else -> String.format(Locale.US, "%.2f MB", bytes / 1048576.0)
}

/** hex отпечаток -> AA:BB:CC:... (формат keytool/README). */
internal fun formatSha256Colon(hex: String): String {
    val clean = hex.replace(":", "").replace(" ", "").uppercase(Locale.US)
    if (clean.length % 2 != 0) return clean
    return clean.chunked(2).joinToString(":")
}
