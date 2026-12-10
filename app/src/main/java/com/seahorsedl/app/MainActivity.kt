package com.seahorsedl.app

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.seahorsedl.app.data.datastore.AppSettings
import com.seahorsedl.app.data.datastore.SettingsRepository
import com.seahorsedl.app.data.datastore.ThemeMode
import com.seahorsedl.app.engine.UrlValidator
import com.seahorsedl.app.ui.navigation.SeahorseRoot
import com.seahorsedl.app.ui.splash.SplashScreen
import com.seahorsedl.app.ui.theme.SeahorseTheme
import dagger.hilt.android.AndroidEntryPoint
import javax.inject.Inject

@AndroidEntryPoint
class MainActivity : ComponentActivity() {

    @Inject
    lateinit var settingsRepository: SettingsRepository

    private var sharedUrl by mutableStateOf<String?>(null)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        sharedUrl = extractSharedUrl(intent)

        setContent {
            val settingsState by settingsRepository.settings.collectAsStateWithLifecycle(
                initialValue = null
            )
            val settings = settingsState ?: AppSettings()

            val darkTheme = when (settings.themeMode) {
                ThemeMode.SYSTEM -> isSystemInDarkTheme()
                ThemeMode.LIGHT -> false
                ThemeMode.DARK -> true
            }

            SeahorseTheme(
                darkTheme = darkTheme,
                dynamicColor = settings.dynamicColor
            ) {
                var showSplash by rememberSaveable { mutableStateOf(true) }

                if (showSplash) {
                    SplashScreen(onFinished = { showSplash = false })
                } else {
                    Box(modifier = Modifier.fillMaxSize()) {
                        NotificationPermissionEffect(
                            settings = settingsState,
                            markPromptShown = { settingsRepository.setNotificationPromptShown(true) }
                        )

                        SeahorseRoot(
                            sharedUrl = sharedUrl,
                            onSharedUrlConsumed = { sharedUrl = null }
                        )
                    }
                }
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        sharedUrl = extractSharedUrl(intent)
    }

    private fun extractSharedUrl(intent: Intent?): String? {
        if (intent?.action != Intent.ACTION_SEND) return null
        if (intent.type?.startsWith("text/") != true) return null
        val text = intent.getStringExtra(Intent.EXTRA_TEXT)?.trim().orEmpty()
        if (text.isEmpty()) return null
        return UrlValidator.firstUrl(text) ?: text
    }
}

/**
 * Android 13+ notification permission. Asked exactly once; afterwards the Settings
 * screen exposes a manual "Allow notifications" action.
 */
@Composable
private fun NotificationPermissionEffect(
    settings: AppSettings?,
    markPromptShown: suspend () -> Unit
) {
    val context = LocalContext.current
    val launcher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { /* Result is reflected by areNotificationsEnabled() in Settings. */ }

    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return
    if (settings == null || settings.notificationPromptShown) return

    LaunchedEffect(settings.notificationPromptShown) {
        if (settings.notificationPromptShown) return@LaunchedEffect
        val granted = ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.POST_NOTIFICATIONS
        ) == PackageManager.PERMISSION_GRANTED
        // Launch first; persisting the flag can recompose/cancel this effect.
        if (!granted) {
            launcher.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
        markPromptShown()
    }
}
