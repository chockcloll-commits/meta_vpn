package com.meta.vpn

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.core.content.ContextCompat
import androidx.core.splashscreen.SplashScreen.Companion.installSplashScreen
import androidx.lifecycle.lifecycleScope
import com.meta.vpn.push.MetaFirebaseMessagingService
import com.meta.vpn.ui.AppViewModel
import com.meta.vpn.ui.AppViewModelFactory
import com.meta.vpn.ui.MetaNavHost
import com.meta.vpn.ui.theme.MetaTheme
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * Compose entry point (replaces the Capacitor BridgeActivity).
 *
 * No WebView anywhere in the new UI: the tunnel is reached through
 * TunnelBridge (same package, MetaVpnService public API only) and the
 * panel through MetaRepository (Retrofit). MetaVpnPlugin.java and
 * SystemBarsPlugin.java stay in the repo unused by this Activity —
 * the plugin's Capacitor bridge is gone with BridgeActivity, and the
 * system bars are painted by MetaTheme instead.
 *
 * Splash: the launch theme (AppTheme.NoActionBarLaunch, mint) shows
 * until the Compose splash route takes over; the system splash is kept
 * on screen ~2 s so the launch never flashes white, then the NavHost
 * splash route runs startup and routes onward (~3 s total, same as
 * the old behaviour).
 */
class MainActivity : ComponentActivity() {

    private val container get() = (application as MetaApplication).container

    private val appViewModel: AppViewModel by viewModels { AppViewModelFactory(container) }

    /** System VPN consent result → resumes a pending TunnelBridge.connect(). */
    private val vpnPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult(),
    ) { result ->
        container.tunnelBridge.onVpnPermissionResult(result.resultCode == RESULT_OK)
    }

    /** Android 13+ notification permission (push) — best-effort, once per login. */
    private val notificationPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) { _ -> }

    override fun onCreate(savedInstanceState: Bundle?) {
        val splashScreen = installSplashScreen()
        super.onCreate(savedInstanceState)
        var keepSplash = true
        splashScreen.setKeepOnScreenCondition { keepSplash }
        enableEdgeToEdge()

        container.tunnelBridge.permissionLauncher = vpnPermissionLauncher

        // A tapped push notification: let the FCM event flow refresh the
        // inbox + re-check /splash (same reaction as the web listeners).
        if (intent?.getBooleanExtra(MetaFirebaseMessagingService.EXTRA_PUSH_TAPPED, false) == true) {
            lifecycleScope.launch { container.fcmManager.onMessageTapped() }
        }

        setContent {
            val themeMode by appViewModel.themeMode.collectAsState()
            val accent by appViewModel.accent.collectAsState()
            val customColor by appViewModel.customColor.collectAsState()
            val loggedIn by appViewModel.loggedIn.collectAsState()

            // Release the system splash shortly after first composition;
            // the NavHost splash route carries the branded splash after.
            LaunchedEffect(Unit) {
                delay(SYSTEM_SPLASH_MS)
                keepSplash = false
            }

            // Ask for the notification permission once, when signed in
            // (Android 13+). Denial is fine — inbox polling still works.
            LaunchedEffect(loggedIn) {
                if (loggedIn && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    val granted = ContextCompat.checkSelfPermission(
                        this@MainActivity,
                        Manifest.permission.POST_NOTIFICATIONS,
                    ) == PackageManager.PERMISSION_GRANTED
                    if (!granted) {
                        notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                    }
                }
            }

            MetaTheme(
                themeMode = themeMode,
                accent = accent,
                customColor = customColor,
            ) {
                MetaNavHost(appViewModel = appViewModel, container = container)
            }
        }
    }

    override fun onDestroy() {
        // The bridge's broadcast receiver lives as long as the app
        // process (the service keeps broadcasting while the tunnel is
        // up); do NOT close it here — the Application owns its lifetime.
        super.onDestroy()
    }

    companion object {
        private const val SYSTEM_SPLASH_MS = 2_000L
    }
}
