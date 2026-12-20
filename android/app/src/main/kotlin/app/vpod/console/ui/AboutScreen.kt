package app.vpod.console.ui

import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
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
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.vpod.console.R

/**
 * Этап 15: экран «О программе» с секциями Donate, Update и About
 * (по образцу Y-Node): Donate — иконки криптовалют и копирование адресов
 * по нажатию, Update — переключатель авто-проверки, строка «Check for updates
 * now» с индикатором и диалог доступного обновления, About — версия,
 * govmomi, исходники и лицензия GPL-3.0.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AboutScreen(
    state: MainUiState,
    viewModel: MainViewModel,
    onBack: () -> Unit,
) {
    val snackbarHostState = remember { SnackbarHostState() }
    val u = state.update

    // Итог ручной проверки обновлений (последняя версия / ошибка) — Snackbar.
    // Диалог доступного обновления показывается на корневом уровне (VpodApp).
    LaunchedEffect(u.message, u.error) {
        val text = u.message.ifEmpty { u.error }
        if (text.isNotEmpty()) {
            viewModel.clearUpdateMessage()
            snackbarHostState.showSnackbar(text)
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.about_title)) },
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
        snackbarHost = { SnackbarHost(snackbarHostState) },
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .testTag("about_screen")
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            // --- Donate ---
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                SectionTitle(stringResource(R.string.about_section_donate))
                Text(
                    stringResource(R.string.about_donate_hint),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Card(modifier = Modifier.fillMaxWidth()) {
                Column(Modifier.padding(vertical = 4.dp)) {
                    viewModel.donations().forEach { donation ->
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable { viewModel.copyDonation(donation) }
                                .padding(horizontal = 12.dp, vertical = 8.dp)
                                .testTag("donate_${donation.name.lowercase()}"),
                        ) {
                            if (donation.iconRes != 0) {
                                Image(
                                    painterResource(donation.iconRes),
                                    contentDescription = null,
                                    modifier = Modifier.size(30.dp),
                                )
                            }
                            Spacer(Modifier.width(12.dp))
                            Column(Modifier.weight(1f)) {
                                Text(donation.name, style = MaterialTheme.typography.titleMedium)
                                Text(
                                    donation.address,
                                    fontFamily = FontFamily.Monospace,
                                    fontSize = 12.sp,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                            Spacer(Modifier.width(8.dp))
                            Icon(
                                painterResource(R.drawable.ic_copy),
                                contentDescription = stringResource(R.string.btn_copy),
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.size(18.dp),
                            )
                        }
                    }
                }
            }

            // --- Update ---
            SectionTitle(stringResource(R.string.about_section_update))
            Card(modifier = Modifier.fillMaxWidth()) {
                Column {
                    // SwitchListTile: автоматическая проверка обновлений при запуске.
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { viewModel.setUpdateCheckEnabled(!state.updateCheckEnabled) }
                            .padding(horizontal = 12.dp, vertical = 10.dp),
                    ) {
                        Column(Modifier.weight(1f)) {
                            Text(
                                stringResource(R.string.about_update_auto),
                                style = MaterialTheme.typography.bodyLarge,
                            )
                            Text(
                                stringResource(R.string.about_update_auto_hint),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        Spacer(Modifier.width(8.dp))
                        Switch(
                            checked = state.updateCheckEnabled,
                            onCheckedChange = viewModel::setUpdateCheckEnabled,
                            modifier = Modifier.testTag("about_update_auto"),
                        )
                    }
                    HorizontalDivider()
                    // ListTile: «Check for updates now» с прогрессом справа.
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable(enabled = !u.checking) { viewModel.checkForUpdates() }
                            .padding(horizontal = 12.dp, vertical = 12.dp)
                            .testTag("about_check_updates"),
                    ) {
                        Icon(
                            painterResource(R.drawable.ic_refresh),
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Spacer(Modifier.width(12.dp))
                        Text(
                            if (u.checking) {
                                stringResource(R.string.about_update_checking)
                            } else {
                                stringResource(R.string.about_update_check_now)
                            },
                            style = MaterialTheme.typography.bodyLarge,
                            modifier = Modifier.weight(1f),
                        )
                        if (u.checking) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(18.dp),
                                strokeWidth = 2.dp,
                            )
                        } else {
                            Icon(
                                painterResource(R.drawable.ic_chevron_right),
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                    if (u.availableVersion.isNotEmpty()) {
                        HorizontalDivider()
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable { viewModel.openReleasePage() }
                                .padding(horizontal = 12.dp, vertical = 12.dp)
                                .testTag("about_open_release"),
                        ) {
                            Icon(
                                painterResource(R.drawable.ic_open_in_new),
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            Spacer(Modifier.width(12.dp))
                            Text(
                                stringResource(R.string.about_update_open_for, u.availableVersion),
                                style = MaterialTheme.typography.bodyLarge,
                                modifier = Modifier.weight(1f),
                            )
                            Icon(
                                painterResource(R.drawable.ic_chevron_right),
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }
            }

            // --- About ---
            SectionTitle(stringResource(R.string.about_section_about))
            Card(modifier = Modifier.fillMaxWidth()) {
                Column(Modifier.padding(horizontal = 12.dp, vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    val about = state.about
                    if (about == null) {
                        Text(stringResource(R.string.status_busy), style = MaterialTheme.typography.bodySmall)
                    } else {
                        AboutRow(
                            label = stringResource(R.string.about_version_label),
                            value = about.versionName.ifBlank { "—" },
                        )
                        AboutRow(stringResource(R.string.about_govmomi_version), about.govmomi.ifBlank { "—" })
                    }
                    HorizontalDivider(Modifier.padding(vertical = 4.dp))
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { viewModel.openSourceCode() }
                            .padding(vertical = 6.dp)
                            .testTag("about_source_code"),
                    ) {
                        Text(
                            stringResource(R.string.about_source_code),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.weight(1f),
                        )
                        Text(
                            "github.com/MrKsey/vpod",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.primary,
                        )
                    }
                    AboutRow(
                        stringResource(R.string.about_license),
                        stringResource(R.string.about_license_value),
                    )
                }
            }
            Spacer(Modifier.height(24.dp))
        }
    }

}

@Composable
private fun AboutRow(label: String, value: String) {
    Row(
        modifier = Modifier.fillMaxWidth().padding(vertical = 2.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            label,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Spacer(Modifier.width(12.dp))
        Text(
            value,
            style = MaterialTheme.typography.bodyMedium,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}
