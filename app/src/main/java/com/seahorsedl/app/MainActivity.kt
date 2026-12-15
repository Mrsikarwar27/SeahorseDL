package com.seahorsedl.app

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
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
import com.seahorsedl.app.di.ApplicationScope
import com.seahorsedl.app.engine.UrlValidator
import com.seahorsedl.app.ui.components.SeahorseLogo
import com.seahorsedl.app.ui.navigation.SeahorseRoot
import com.seahorsedl.app.ui.splash.SplashScreen
import com.seahorsedl.app.ui.theme.SeahorseTheme
import com.seahorsedl.app.ui.update.AppUpdateSheet
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import javax.inject.Inject

@AndroidEntryPoint
class MainActivity : ComponentActivity() {

    @Inject
    lateinit var settingsRepository: SettingsRepository

    @Inject
    @ApplicationScope
    lateinit var applicationScope: CoroutineScope

    private var sharedUrl by mutableStateOf<String?>(null)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        enableEdgeToEdge()
        requestLegacyStoragePermissionIfNeeded()
        // A shared link never downloads by itself. It opens the normal sheet.
        sharedUrl = consumeSharedUrl(intent)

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
                darkTheme = darkTheme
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

                        AppUpdateSheet()

                        if (settings.batteryPromptPending && !settings.batteryPromptShown) {
                            BatteryOptimizationDialog(
                                onAllow = {
                                    requestBatteryExemption()
                                    markBatteryPromptShown()
                                },
                                onDismiss = { markBatteryPromptShown() }
                            )
                        }
                    }
                }
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        sharedUrl = consumeSharedUrl(intent)
    }

    /**
     * Reads the shared link once and clears the intent, so rotation or activity
     * recreation cannot trigger the same link again.
     */
    private fun consumeSharedUrl(intent: Intent?): String? {
        val url = extractSharedUrl(intent) ?: return null
        if (intent != null) {
            intent.removeExtra(Intent.EXTRA_TEXT)
            intent.data = null
            intent.action = null
        }
        setIntent(Intent(Intent.ACTION_MAIN))
        return url
    }

    private fun requestLegacyStoragePermissionIfNeeded() {
        if (Build.VERSION.SDK_INT > Build.VERSION_CODES.P) return
        if (ContextCompat.checkSelfPermission(
                this,
                Manifest.permission.WRITE_EXTERNAL_STORAGE
            ) == PackageManager.PERMISSION_GRANTED
        ) {
            return
        }
        runCatching {
            requestPermissions(arrayOf(Manifest.permission.WRITE_EXTERNAL_STORAGE), 200)
        }
    }

    private fun requestBatteryExemption() {
        val intent = Intent(
            Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
            Uri.parse("package:$packageName")
        )
        runCatching { startActivity(intent) }
    }

    private fun markBatteryPromptShown() {
        applicationScope.launch {
            runCatching { settingsRepository.setBatteryPromptShown(true) }
        }
    }

    /**
     * Extracts a link from a share intent (ACTION_SEND text/plain) or a deep link
     * (ACTION_VIEW). Extra words and tracking parameters are stripped by UrlValidator.
     */
    private fun extractSharedUrl(intent: Intent?): String? {
        if (intent == null) return null
        if (intent.action == Intent.ACTION_VIEW) {
            return intent.data?.toString()
                ?.let { UrlValidator.firstUrl(it) ?: it }
                ?.trim()
                ?.takeIf { it.isNotEmpty() }
        }
        if (intent.action != Intent.ACTION_SEND) return null
        if (intent.type?.startsWith("text/") != true) return null
        val text = intent.getStringExtra(Intent.EXTRA_TEXT)?.trim().orEmpty()
        if (text.isEmpty()) return null
        return UrlValidator.firstUrl(text) ?: text
    }
}

@Composable
private fun BatteryOptimizationDialog(
    onAllow: () -> Unit,
    onDismiss: () -> Unit
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Keep long downloads alive") },
        text = {
            Text(
                "Android can pause long downloads when the screen is off. " +
                    "Allowing SeahorseDL to ignore battery optimization keeps them running."
            )
        },
        confirmButton = {
            TextButton(onClick = onAllow) { Text("Allow") }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Not now") }
        }
    )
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
