package app.vpod.console

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import app.vpod.console.ui.MainViewModel
import app.vpod.console.ui.VpodApp
import app.vpod.console.ui.VpodTheme

class MainActivity : ComponentActivity() {
    private val viewModel: MainViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        // Android 13+: уведомление foreground-сервиса мониторинга (канал vpod_monitoring).
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) !=
            PackageManager.PERMISSION_GRANTED
        ) {
            ActivityCompat.requestPermissions(this, arrayOf(Manifest.permission.POST_NOTIFICATIONS), REQ_NOTIFICATIONS)
        }
        setContent {
            // Этап 5: тема из настроек (system/light/dark) + динамические цвета Android 12+.
            val state = viewModel.state
            VpodTheme(themeMode = state.themeMode, dynamicColor = state.dynamicColor) {
                VpodApp(viewModel)
            }
        }
    }

    // Экран хоста открыт — PollingService (60 с базовый, 20 с ключевые серии);
    // экран свёрнут — сервис останавливается, в фоне работает VpodWorker.
    override fun onStart() {
        super.onStart()
        viewModel.onScreenVisible()
    }

    override fun onStop() {
        viewModel.onScreenHidden()
        super.onStop()
    }

    companion object {
        private const val REQ_NOTIFICATIONS = 1001
    }
}
