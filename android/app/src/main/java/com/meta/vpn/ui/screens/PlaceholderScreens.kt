package com.meta.vpn.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Build
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.Mail
import androidx.compose.material.icons.filled.Person
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Shield
import androidx.compose.material.icons.filled.Storage
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp

/**
 * Placeholder screens for the Compose scaffold. Each route has a named
 * composable here so the NavHost compiles and runs end-to-end; screen
 * builders replace the body of their route with the real UI and DELETE
 * the placeholder — the route name and the composable name stay.
 *
 * Persian UI copy (the app UI is Persian; the panel UI is English).
 * The note under every placeholder is honest scaffolding text, not a
 * user-facing fake: these screens ship only in the scaffold, never as
 * a release.
 */
@Composable
private fun PlaceholderScreen(
    title: String,
    body: String,
    icon: ImageVector,
    modifier: Modifier = Modifier,
    actions: @Composable (() -> Unit)? = null,
) {
    Surface(modifier = modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(24.dp),
            verticalArrangement = Arrangement.Center,
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(56.dp),
            )
            Spacer(Modifier.height(16.dp))
            Text(
                text = title,
                style = MaterialTheme.typography.headlineMedium,
                color = MaterialTheme.colorScheme.onBackground,
                textAlign = TextAlign.Center,
            )
            Spacer(Modifier.height(8.dp))
            Text(
                text = body,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
            )
            if (actions != null) {
                Spacer(Modifier.height(24.dp))
                actions()
            }
        }
    }
}

@Composable
fun SplashPlaceholder() {
    Surface(modifier = Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.primaryContainer) {
        Column(
            modifier = Modifier.fillMaxSize(),
            verticalArrangement = Arrangement.Center,
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Text(
                text = "Meta VPN",
                style = MaterialTheme.typography.displayLarge,
                color = MaterialTheme.colorScheme.onPrimaryContainer,
            )
            Spacer(Modifier.height(24.dp))
            CircularProgressIndicator(color = MaterialTheme.colorScheme.onPrimaryContainer)
        }
    }
}

@Composable
fun TourPlaceholder(onFinish: () -> Unit) {
    PlaceholderScreen(
        title = "راهنمای شروع",
        body = "تور سه‌مرحله‌ای اولین اجرا — اینجا ساخته می‌شود.",
        icon = Icons.Filled.PlayArrow,
    ) {
        Button(onClick = onFinish) { Text("رد کردن تور") }
    }
}

@Composable
fun LoginPlaceholder(onLoggedIn: () -> Unit) {
    // The scaffold-only "ادامه (نمایشی)" button that skipped auth was
    // DELETED here (login-home build, 2026-12-09) — it must never ship.
    // The real login screen lives in ui/login/LoginScreen.kt
    // (loginGraph); the coordinator wires it into the NavHost and then
    // deletes this placeholder entirely.
    PlaceholderScreen(
        title = "ورود",
        body = "ورود با نام کاربری و رمز عبور پنل — اینجا ساخته می‌شود.",
        icon = Icons.Filled.Lock,
    )
}

@Composable
fun HomePlaceholder() {
    PlaceholderScreen(
        title = "خانه",
        body = "دکمه اتصال، وضعیت تونل و سرعت زنده — اینجا ساخته می‌شود.",
        icon = Icons.Filled.Home,
    )
}

@Composable
fun ServersPlaceholder() {
    PlaceholderScreen(
        title = "سرورها",
        body = "فهرست کشورها و سرورها با پینگ واقعی — اینجا ساخته می‌شود.",
        icon = Icons.Filled.Storage,
    )
}

@Composable
fun SettingsPlaceholder() {
    PlaceholderScreen(
        title = "تنظیمات",
        body = "تم، رنگ، تونل و گزینه‌های اتصال — اینجا ساخته می‌شود.",
        icon = Icons.Filled.Settings,
    )
}

@Composable
fun ProfilePlaceholder() {
    PlaceholderScreen(
        title = "پروفایل",
        body = "حساب کاربری، حجم و روزهای باقی‌مانده — اینجا ساخته می‌شود.",
        icon = Icons.Filled.Person,
    )
}

@Composable
fun MessagesPlaceholder() {
    PlaceholderScreen(
        title = "پیام‌ها",
        body = "اعلان‌ها و پیام‌های روز — اینجا ساخته می‌شود.",
        icon = Icons.Filled.Mail,
    )
}

@Composable
fun ColorPickerPlaceholder() {
    PlaceholderScreen(
        title = "رنگ دلخواه",
        body = "صفحه انتخاب رنگ (مربع SV، نوار رنگ، پیش‌نمایش زنده) — اینجا ساخته می‌شود.",
        icon = Icons.Filled.Tune,
    )
}

@Composable
fun SplitTunnelPlaceholder() {
    PlaceholderScreen(
        title = "تونل مجزا",
        body = "انتخاب برنامه‌ها برای عبور از خارج تونل — اینجا ساخته می‌شود.",
        icon = Icons.Filled.Shield,
    )
}

@Composable
fun ForcedUpdatePlaceholder(updateUrl: String?) {
    PlaceholderScreen(
        title = "به‌روزرسانی اجباری",
        body = "نسخه جدید منتشر شده است. برای ادامه باید اپ را به‌روز کنید." +
            (if (!updateUrl.isNullOrBlank()) "\n$updateUrl" else ""),
        icon = Icons.Filled.Warning,
    )
}

@Composable
fun MaintenancePlaceholder(message: String?) {
    PlaceholderScreen(
        title = "در دست تعمیر",
        body = message?.takeIf { it.isNotBlank() }
            ?: "پنل در حال تعمیر است؛ لطفاً کمی بعد دوباره تلاش کنید.",
        icon = Icons.Filled.Build,
    )
}
