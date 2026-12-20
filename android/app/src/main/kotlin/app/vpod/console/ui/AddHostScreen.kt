package app.vpod.console.ui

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
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import app.vpod.console.R

/**
 * Этап 5 (раздел 9 ТЗ): мастер добавления хоста — адрес, пользователь, пароль
 * (с показом/скрытием и опцией сохранения), legacy TLS, проверка сертификата
 * (TOFU-диалог), тест подключения (session.connect) и сохранение хоста.
 */
// PasswordVisualTransformation помечен deprecated в пользу BasicSecureTextField,
// но связка OutlinedTextField + visualTransformation + состояние ViewModel
// оставлена для единого стиля полей (переключатель показа — иконка глаза).
@Suppress("DEPRECATION")
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AddHostScreen(
    state: MainUiState,
    viewModel: MainViewModel,
    onBack: () -> Unit,
) {
    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Column {
                        Text(stringResource(R.string.add_title))
                        Text(
                            stringResource(R.string.add_subtitle),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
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
            )
        },
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            if (!state.online) {
                OfflineBanner()
            }
            // Порядок полей — как в диалоге редактирования подключения:
            // имя карточки, адрес, логин, пароль, сохранение пароля, legacy TLS, цвет.
            OutlinedTextField(
                value = state.addAlias,
                onValueChange = viewModel::setAddAlias,
                label = { Text(stringResource(R.string.field_alias)) },
                singleLine = true,
                enabled = !state.busy,
                modifier = Modifier.fillMaxWidth().testTag("field_alias"),
            )
            OutlinedTextField(
                value = state.url,
                onValueChange = viewModel::setUrl,
                label = { Text(stringResource(R.string.field_url)) },
                singleLine = true,
                enabled = !state.busy,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
                modifier = Modifier.fillMaxWidth().testTag("field_url"),
            )
            OutlinedTextField(
                value = state.user,
                onValueChange = viewModel::setUser,
                label = { Text(stringResource(R.string.field_user)) },
                singleLine = true,
                enabled = !state.busy,
                modifier = Modifier.fillMaxWidth().testTag("field_user"),
            )
            OutlinedTextField(
                value = state.password,
                onValueChange = viewModel::setPassword,
                label = { Text(stringResource(R.string.field_password)) },
                singleLine = true,
                enabled = !state.busy,
                visualTransformation = if (state.passwordVisible) {
                    VisualTransformation.None
                } else {
                    PasswordVisualTransformation()
                },
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                trailingIcon = {
                    IconButton(onClick = viewModel::togglePasswordVisible) {
                        Icon(
                            painter = painterResource(
                                if (state.passwordVisible) R.drawable.ic_visibility_off else R.drawable.ic_visibility,
                            ),
                            contentDescription = stringResource(
                                if (state.passwordVisible) R.string.cd_hide_password else R.string.cd_show_password,
                            ),
                        )
                    }
                },
                modifier = Modifier.fillMaxWidth().testTag("field_password"),
            )
            // Опция сохранения пароля: только в vpod_secure (EncryptedSharedPreferences).
            Row(verticalAlignment = Alignment.CenterVertically) {
                Checkbox(
                    checked = state.rememberPassword,
                    onCheckedChange = viewModel::setRememberPassword,
                    enabled = !state.busy,
                    modifier = Modifier.testTag("remember_password"),
                )
                Spacer(Modifier.width(4.dp))
                Column {
                    Text(stringResource(R.string.field_remember_password))
                    Text(
                        stringResource(R.string.field_remember_password_hint),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Switch(
                    checked = state.legacyTls,
                    onCheckedChange = viewModel::setLegacyTls,
                    enabled = !state.busy,
                )
                Spacer(Modifier.width(8.dp))
                Column {
                    Text(stringResource(R.string.legacy_tls))
                    Text(
                        stringResource(R.string.legacy_tls_hint),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            Text(stringResource(R.string.field_accent_color), style = MaterialTheme.typography.labelLarge)
            val darkTheme = MaterialTheme.colorScheme.background.luminance() < 0.5f
            AccentColorRow(
                selected = state.addAccentColor,
                darkTheme = darkTheme,
                onSelect = viewModel::setAddAccentColor,
                modifier = Modifier.testTag("add_host_colors"),
            )
            Row(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.fillMaxWidth(),
            ) {
                OutlinedButton(
                    onClick = viewModel::probe,
                    enabled = !state.busy,
                    modifier = Modifier.weight(1f),
                ) {
                    Text(stringResource(R.string.btn_probe))
                }
                OutlinedButton(
                    onClick = viewModel::connect,
                    enabled = !state.busy,
                    modifier = Modifier.weight(1f),
                ) {
                    Text(stringResource(R.string.btn_test_connection))
                }
            }
            Button(
                onClick = viewModel::saveAndOpen,
                enabled = !state.busy,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text(stringResource(R.string.btn_save_and_open))
            }

            if (state.busy) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
                    Spacer(Modifier.width(8.dp))
                    Text(stringResource(R.string.status_busy), style = MaterialTheme.typography.bodySmall)
                }
            }

            state.error?.let { err ->
                ErrorCard(err)
            }

            state.infoMessage?.let { message ->
                Text(message, style = MaterialTheme.typography.bodySmall)
            }
            Spacer(Modifier.height(24.dp))
        }
    }
}
