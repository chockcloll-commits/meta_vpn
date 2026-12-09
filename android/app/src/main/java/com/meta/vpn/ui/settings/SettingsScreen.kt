package com.meta.vpn.ui.settings

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.BrightnessAuto
import androidx.compose.material.icons.filled.Campaign
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.ChevronLeft
import androidx.compose.material.icons.filled.DarkMode
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Gavel
import androidx.compose.material.icons.filled.HelpCenter
import androidx.compose.material.icons.filled.Hub
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.LightMode
import androidx.compose.material.icons.filled.Logout
import androidx.compose.material.icons.filled.Palette
import androidx.compose.material.icons.filled.Password
import androidx.compose.material.icons.filled.PhoneAndroid
import androidx.compose.material.icons.filled.Security
import androidx.compose.material.icons.filled.Smartphone
import androidx.compose.material.icons.filled.VerifiedUser
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.NavController
import androidx.navigation.NavGraphBuilder
import androidx.navigation.compose.composable
import com.meta.vpn.di.AppContainer
import com.meta.vpn.ui.AppViewModel
import com.meta.vpn.ui.common.APP_VERSION_FA
import com.meta.vpn.ui.navigation.Routes
import com.meta.vpn.ui.profile.changePasswordRoute
import com.meta.vpn.ui.theme.AccentKey
import com.meta.vpn.ui.theme.ThemeMode
import com.meta.vpn.ui.theme.relativeLuminance
import com.meta.vpn.ui.theme.toMetaColor
import com.meta.vpn.ui.tour.tourAnchor

/**
 * Settings graph (SPEC §1.1, §2.5, §2.10).
 *
 * MERGE NOTE for the coordinator: call [settingsGraph] from MetaNavHost
 * and REMOVE the placeholder `composable(Routes.SETTINGS)` entry there —
 * registering the same route twice crashes navigation at runtime. The
 * Licenses destination lives here too (Settings → «متن‌باز و مجوزها»).
 * Change-password lives in [com.meta.vpn.ui.profile.profileGraph].
 * The bottom nav itself is owned by MetaNavHost (not edited here).
 */
const val LICENSES_ROUTE = "licenses"

fun NavGraphBuilder.settingsGraph(
    appViewModel: AppViewModel,
    container: AppContainer,
    navController: NavController,
) {
    composable(Routes.SETTINGS) {
        val vm: SettingsViewModel = viewModel(
            factory = SettingsViewModelFactory(container, appViewModel),
        )
        SettingsScreen(viewModel = vm, navController = navController)
    }
    composable(LICENSES_ROUTE) {
        LicensesScreen(onBack = { navController.popBackStack() })
    }
}

/** Preset accent dots (SPEC §2.5): dot colour = container hex. */
private val PRESET_DOTS = listOf(
    AccentKey.MINT to "#2dbe8c",
    AccentKey.BLUE to "#3b82f6",
    AccentKey.VIOLET to "#8b5cf6",
    AccentKey.ORANGE to "#f97316",
    AccentKey.ROSE to "#f43f5e",
    AccentKey.TEAL to "#14b8a6",
)

@Composable
fun SettingsScreen(
    viewModel: SettingsViewModel,
    navController: NavController,
    modifier: Modifier = Modifier,
) {
    val themeMode by viewModel.themeMode.collectAsState()
    val accent by viewModel.accent.collectAsState()
    val customColor by viewModel.customColor.collectAsState()
    val toggles by viewModel.toggles.collectAsState()
    val profile by viewModel.profile.collectAsState()
    val deviceId by viewModel.deviceId.collectAsState()
    val loggedIn by viewModel.loggedIn.collectAsState()
    val splitCount by viewModel.splitBypassCount.collectAsState()
    val unreadCount by viewModel.unreadCount.collectAsState()
    val toast by viewModel.toast.message.collectAsState()

    // Toast carried back from the colour picker (savedStateHandle "toast").
    val entry = navController.currentBackStackEntry
    val pendingToast by (entry?.savedStateHandle?.getStateFlow("toast", "")?.collectAsState()
        ?: remember { mutableStateOf("") })
    LaunchedEffect(pendingToast) {
        if (pendingToast.isNotBlank()) {
            viewModel.toast.show(pendingToast)
            entry?.savedStateHandle?.set("toast", "")
        }
    }
    LaunchedEffect(Unit) {
        viewModel.logoutEvent.collect {
            navController.navigate(Routes.LOGIN) {
                popUpTo(navController.graph.startDestinationId) { inclusive = true }
            }
        }
    }

    Column(modifier = modifier.fillMaxSize()) {
        AppHeader(title = "Meta", subtitle = "تنظیمات")
        Box(modifier = Modifier.weight(1f)) {
            LazyColumn(
                modifier = Modifier
                    .fillMaxWidth()
                    .widthIn(max = 448.dp)
                    .align(Alignment.TopCenter),
                contentPadding = androidx.compose.foundation.layout.PaddingValues(
                    start = 20.dp, end = 20.dp, top = 12.dp, bottom = 24.dp,
                ),
                verticalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                // -- 1. Appearance ---------------------------------------
                item {
                    SectionHeader(
                        icon = {
                            Icon(
                                Icons.Filled.Palette,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.size(18.dp),
                            )
                        },
                        title = "ظاهر و تم",
                    )
                    Spacer(Modifier.height(8.dp))
                    SettingsCard {
                        // Theme segmented control. Tour step 2 target
                        // (SPEC §2.11) — nothing reported an anchor
                        // before this fix, so the ring could never appear.
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 16.dp, vertical = 12.dp)
                                .clip(RoundedCornerShape(12.dp))
                                .background(MaterialTheme.colorScheme.surfaceContainer)
                                .tourAnchor(2),
                        ) {
                            for ((mode, label, icon) in listOf(
                                Triple(ThemeMode.SYSTEM, "سیستم", Icons.Filled.BrightnessAuto),
                                Triple(ThemeMode.LIGHT, "روشن", Icons.Filled.LightMode),
                                Triple(ThemeMode.DARK, "تیره", Icons.Filled.DarkMode),
                            )) {
                                val active = themeMode == mode
                                Box(
                                    modifier = Modifier
                                        .weight(1f)
                                        .clip(RoundedCornerShape(12.dp))
                                        .then(
                                            if (active) Modifier.background(
                                                MaterialTheme.colorScheme.surfaceContainerLowest,
                                            ) else Modifier,
                                        )
                                        .clickable { viewModel.setTheme(mode) }
                                        .padding(vertical = 10.dp),
                                    contentAlignment = Alignment.Center,
                                ) {
                                    Row(verticalAlignment = Alignment.CenterVertically) {
                                        Icon(
                                            icon,
                                            contentDescription = null,
                                            tint = if (active) MaterialTheme.colorScheme.primary
                                            else MaterialTheme.colorScheme.onSurfaceVariant,
                                            modifier = Modifier.size(18.dp),
                                        )
                                        Spacer(Modifier.width(6.dp))
                                        Text(
                                            text = label,
                                            style = MaterialTheme.typography.labelLarge,
                                            color = if (active) MaterialTheme.colorScheme.primary
                                            else MaterialTheme.colorScheme.onSurfaceVariant,
                                        )
                                    }
                                }
                            }
                        }
                        HorizontalDivider(
                            modifier = Modifier.padding(horizontal = 16.dp),
                            color = MaterialTheme.colorScheme.outlineVariant,
                        )
                        // Accent picker.
                        Column(modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp)) {
                            Text(
                                text = "رنگ اختصاصی",
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            Spacer(Modifier.height(10.dp))
                            Row(
                                horizontalArrangement = Arrangement.spacedBy(10.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                for ((key, hex) in PRESET_DOTS) {
                                    AccentDot(
                                        color = hex.toMetaColor(),
                                        active = accent == key,
                                        onClick = { viewModel.setAccent(key) },
                                    )
                                }
                                // Custom entry: pencil when inactive, the
                                // picked colour + readable check when active.
                                val customActive = accent == AccentKey.CUSTOM
                                val custom = runCatching { customColor.toMetaColor() }
                                    .getOrDefault("#2dbe8c".toMetaColor())
                                Box(
                                    modifier = Modifier
                                        .size(28.dp)
                                        .clip(CircleShape)
                                        .background(
                                            if (customActive) custom
                                            else MaterialTheme.colorScheme.surfaceContainer,
                                        )
                                        .then(
                                            if (customActive) Modifier.border(
                                                2.dp,
                                                MaterialTheme.colorScheme.primary,
                                                CircleShape,
                                            ) else Modifier,
                                        )
                                        .clickable {
                                            navController.navigate(Routes.COLOR_PICKER)
                                        },
                                    contentAlignment = Alignment.Center,
                                ) {
                                    if (customActive) {
                                        Icon(
                                            Icons.Filled.Check,
                                            contentDescription = null,
                                            tint = if (custom.relativeLuminance() > 0.5) Color.Black
                                            else Color.White,
                                            modifier = Modifier.size(16.dp),
                                        )
                                    } else {
                                        Icon(
                                            Icons.Filled.Edit,
                                            contentDescription = "رنگ دلخواه",
                                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                            modifier = Modifier.size(16.dp),
                                        )
                                    }
                                }
                            }
                        }
                    }
                }

                // -- 2. Connection & tunnel ------------------------------
                item {
                    SectionHeader(
                        icon = {
                            Icon(
                                Icons.Filled.Hub,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.size(18.dp),
                            )
                        },
                        title = "اتصال و تونل",
                    )
                    Spacer(Modifier.height(8.dp))
                    SettingsCard {
                        ToggleRow(
                            title = "اتصال خودکار",
                            subtitle = "اتصال امن در شبکه‌های عمومی و روشن شدن گوشی",
                            checked = toggles.autoConnect,
                            onChange = {
                                viewModel.setToggle(SettingsViewModel.ToggleKey.AUTO_CONNECT, it)
                            },
                        )
                        HorizontalDivider(
                            modifier = Modifier.padding(horizontal = 16.dp),
                            color = MaterialTheme.colorScheme.outlineVariant,
                        )
                        ToggleRow(
                            title = "مسدودسازی تبلیغات",
                            subtitle = "حذف تبلیغات در مرور و اپ‌ها",
                            checked = toggles.adblock,
                            onChange = {
                                viewModel.setToggle(SettingsViewModel.ToggleKey.ADBLOCK, it)
                            },
                        )
                        HorizontalDivider(
                            modifier = Modifier.padding(horizontal = 16.dp),
                            color = MaterialTheme.colorScheme.outlineVariant,
                        )
                        ToggleRow(
                            title = "عبور مستقیم سایت‌های ایرانی",
                            subtitle = "سایت‌های ایرانی (.ir) بدون فیلترشکن باز می‌شوند",
                            checked = toggles.directIr,
                            onChange = {
                                viewModel.setToggle(SettingsViewModel.ToggleKey.DIRECT_IR, it)
                            },
                        )
                        HorizontalDivider(
                            modifier = Modifier.padding(horizontal = 16.dp),
                            color = MaterialTheme.colorScheme.outlineVariant,
                        )
                        ToggleRow(
                            title = "قطع اضطراری (Kill Switch)",
                            titleBadge = "سیستم‌عامل",
                            subtitle = "مسدودسازی کامل اینترنت در صورت قطع اتصال",
                            checked = toggles.killSwitch,
                            onChange = {
                                viewModel.setToggle(SettingsViewModel.ToggleKey.KILL_SWITCH, it)
                            },
                        )
                        HorizontalDivider(
                            modifier = Modifier.padding(horizontal = 16.dp),
                            color = MaterialTheme.colorScheme.outlineVariant,
                        )
                        // Split tunneling — per-APP bypass (different from
                        // the per-domain «عبور مستقیم سایت‌های ایرانی»).
                        SettingsRow(
                            title = "تونل دوگانه (Split Tunneling)",
                            subtitle = if (splitCount > 0) {
                                "دور زدن فیلترشکن برای اپ‌های بانکی و ایرانی (.ir) • ${toFa(splitCount)} اپ انتخاب شده"
                            } else {
                                "دور زدن فیلترشکن برای اپ‌های بانکی و ایرانی (.ir)"
                            },
                            endContent = {
                                Icon(
                                    Icons.Filled.ChevronLeft,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            },
                            onClick = { navController.navigate(Routes.SPLIT_TUNNEL) },
                        )
                    }
                }

                // -- 3. Security & devices -------------------------------
                item {
                    val active = profile?.activeDevices ?: 0
                    val max = profile?.maxDevices ?: 0
                    SectionHeader(
                        icon = {
                            Icon(
                                Icons.Filled.Security,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.size(18.dp),
                            )
                        },
                        title = "امنیت و دستگاه‌های متصل",
                        endText = if (loggedIn) {
                            "${toFa(active)} از ${toFa(max)} دستگاه مجاز"
                        } else {
                            "—"
                        },
                    )
                    Spacer(Modifier.height(8.dp))
                    SettingsCard {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 16.dp, vertical = 12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                text = "دستگاه‌های فعال",
                                style = MaterialTheme.typography.labelLarge,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            Spacer(Modifier.weight(1f))
                            Text(
                                text = if (loggedIn) "سقف مجاز: ${toFa(max)} دستگاه" else "—",
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.primary,
                            )
                        }
                        if (!loggedIn) {
                            Text(
                                text = "پس از ورود، دستگاه‌های فعال شما اینجا نمایش داده می‌شوند",
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.padding(
                                    horizontal = 16.dp, vertical = 8.dp,
                                ),
                            )
                        } else {
                            HorizontalDivider(
                                modifier = Modifier.padding(horizontal = 16.dp),
                                color = MaterialTheme.colorScheme.outlineVariant,
                            )
                            // This device.
                            Column(modifier = Modifier.padding(16.dp)) {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Box(
                                        modifier = Modifier
                                            .size(40.dp)
                                            .clip(RoundedCornerShape(10.dp))
                                            .background(MaterialTheme.colorScheme.surfaceContainer),
                                        contentAlignment = Alignment.Center,
                                    ) {
                                        Icon(
                                            Icons.Filled.PhoneAndroid,
                                            contentDescription = null,
                                            tint = MaterialTheme.colorScheme.primary,
                                            modifier = Modifier.size(22.dp),
                                        )
                                    }
                                    Spacer(Modifier.width(12.dp))
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(
                                            text = "این دستگاه",
                                            style = MaterialTheme.typography.bodyMedium,
                                            color = MaterialTheme.colorScheme.onSurface,
                                        )
                                        Text(
                                            text = deviceId.take(8),
                                            style = MaterialTheme.typography.labelSmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        )
                                    }
                                    Icon(
                                        Icons.Filled.VerifiedUser,
                                        contentDescription = null,
                                        tint = MaterialTheme.colorScheme.primary,
                                        modifier = Modifier.size(20.dp),
                                    )
                                }
                                Spacer(Modifier.height(10.dp))
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Box(
                                        modifier = Modifier
                                            .size(8.dp)
                                            .clip(CircleShape)
                                            .background(MaterialTheme.colorScheme.primary),
                                    )
                                    Spacer(Modifier.width(6.dp))
                                    Text(
                                        text = "هم‌اکنون فعال است",
                                        style = MaterialTheme.typography.labelMedium,
                                        color = MaterialTheme.colorScheme.primary,
                                    )
                                    Spacer(Modifier.weight(1f))
                                    Button(
                                        onClick = { viewModel.logout() },
                                        colors = ButtonDefaults.buttonColors(
                                            containerColor = MaterialTheme.colorScheme.errorContainer,
                                            contentColor = MaterialTheme.colorScheme.onErrorContainer,
                                        ),
                                        shape = RoundedCornerShape(10.dp),
                                        contentPadding = androidx.compose.foundation.layout.PaddingValues(
                                            horizontal = 12.dp, vertical = 6.dp,
                                        ),
                                    ) {
                                        Icon(
                                            Icons.Filled.Logout,
                                            contentDescription = null,
                                            modifier = Modifier.size(14.dp),
                                        )
                                        Spacer(Modifier.width(4.dp))
                                        Text(
                                            text = "خروج از این دستگاه",
                                            style = MaterialTheme.typography.labelMedium,
                                        )
                                    }
                                }
                            }
                            // Other devices: counted honestly, never named.
                            val others = (active - 1).coerceAtLeast(0)
                            if (others > 0) {
                                HorizontalDivider(
                                    modifier = Modifier.padding(horizontal = 16.dp),
                                    color = MaterialTheme.colorScheme.outlineVariant,
                                )
                                Row(
                                    modifier = Modifier.padding(16.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Box(
                                        modifier = Modifier
                                            .size(40.dp)
                                            .clip(RoundedCornerShape(10.dp))
                                            .background(MaterialTheme.colorScheme.surfaceContainer),
                                        contentAlignment = Alignment.Center,
                                    ) {
                                        Icon(
                                            Icons.Filled.Smartphone,
                                            contentDescription = null,
                                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                            modifier = Modifier.size(22.dp),
                                        )
                                    }
                                    Spacer(Modifier.width(12.dp))
                                    Column {
                                        Text(
                                            text = "${toFa(others)} دستگاه دیگر",
                                            style = MaterialTheme.typography.bodyMedium,
                                            color = MaterialTheme.colorScheme.onSurface,
                                        )
                                        Text(
                                            text = "جزئیات دستگاه‌های دیگر هنوز از سمت سرور در دسترس نیست",
                                            style = MaterialTheme.typography.labelMedium,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        )
                                    }
                                }
                            }
                        }
                        HorizontalDivider(
                            modifier = Modifier.padding(horizontal = 16.dp),
                            color = MaterialTheme.colorScheme.outlineVariant,
                        )
                        SettingsRow(
                            title = "تغییر رمز عبور",
                            subtitle = "به‌روزرسانی رمز ورود و کلید اتصال امن",
                            leadingIcon = {
                                Icon(
                                    Icons.Filled.Password,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.size(20.dp),
                                )
                            },
                            endContent = {
                                Icon(
                                    Icons.Filled.ChevronLeft,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            },
                            onClick = { navController.navigate(changePasswordRoute("settings")) },
                        )
                    }
                }

                // -- 4. Help & messages ----------------------------------
                item {
                    SectionHeader(
                        icon = {
                            Icon(
                                Icons.Filled.HelpCenter,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.size(18.dp),
                            )
                        },
                        title = "راهنما و پیام‌ها",
                    )
                    Spacer(Modifier.height(8.dp))
                    SettingsCard {
                        SettingsRow(
                            title = "پیام‌های روز",
                            subtitle = "اطلاع‌رسانی‌های سرور متا",
                            leadingIcon = {
                                Icon(
                                    Icons.Filled.Campaign,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.size(20.dp),
                                )
                            },
                            endContent = {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    if (unreadCount > 0) {
                                        Surface(
                                            color = MaterialTheme.colorScheme.primaryContainer,
                                            shape = CircleShape,
                                        ) {
                                            Text(
                                                text = toFa(unreadCount),
                                                style = MaterialTheme.typography.labelSmall.copy(
                                                    fontWeight = FontWeight.Bold,
                                                ),
                                                color = MaterialTheme.colorScheme.onPrimaryContainer,
                                                modifier = Modifier.padding(
                                                    horizontal = 7.dp, vertical = 3.dp,
                                                ),
                                            )
                                        }
                                        Spacer(Modifier.width(8.dp))
                                    }
                                    Icon(
                                        Icons.Filled.ChevronLeft,
                                        contentDescription = null,
                                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                            },
                            onClick = { navController.navigate(Routes.MESSAGES) },
                        )
                        HorizontalDivider(
                            modifier = Modifier.padding(horizontal = 16.dp),
                            color = MaterialTheme.colorScheme.outlineVariant,
                        )
                        SettingsRow(
                            title = "تور راهنما",
                            subtitle = "آشنایی کوتاه با بخش‌های اصلی برنامه",
                            leadingIcon = {
                                Icon(
                                    Icons.Filled.HelpCenter,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.size(20.dp),
                                )
                            },
                            endContent = {
                                Icon(
                                    Icons.Filled.ChevronLeft,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            },
                            // Replay from step 1. The tour screen owns the
                            // return path (it must come back to Settings
                            // when launched from here, not to Login).
                            onClick = { navController.navigate(Routes.TOUR) },
                        )
                        HorizontalDivider(
                            modifier = Modifier.padding(horizontal = 16.dp),
                            color = MaterialTheme.colorScheme.outlineVariant,
                        )
                        SettingsRow(
                            title = "متن‌باز و مجوزها",
                            subtitle = "Xray-core و سایر اجزای متن‌باز برنامه",
                            leadingIcon = {
                                Icon(
                                    Icons.Filled.Gavel,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.size(20.dp),
                                )
                            },
                            endContent = {
                                Icon(
                                    Icons.Filled.ChevronLeft,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            },
                            onClick = { navController.navigate(LICENSES_ROUTE) },
                        )
                        HorizontalDivider(
                            modifier = Modifier.padding(horizontal = 16.dp),
                            color = MaterialTheme.colorScheme.outlineVariant,
                        )
                        // About — display only, not a button.
                        SettingsRow(
                            title = "درباره Meta VPN",
                            subtitle = "طراحی شده با پروتکل‌های نسل جدید ضد فیلتر",
                            leadingIcon = {
                                Icon(
                                    Icons.Filled.Info,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.size(20.dp),
                                )
                            },
                            endContent = {
                                Text(
                                    text = "نسخه $APP_VERSION_FA",
                                    style = MaterialTheme.typography.labelMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            },
                        )
                    }
                }
            }
            if (toast != null) {
                MetaToast(
                    message = toast!!,
                    modifier = Modifier
                        .align(Alignment.TopCenter)
                        .padding(top = 12.dp),
                )
            }
        }
    }
}

@Composable
private fun AccentDot(color: Color, active: Boolean, onClick: () -> Unit) {
    Box(
        modifier = Modifier
            .size(28.dp)
            .clip(CircleShape)
            .background(color)
            .then(
                if (active) Modifier.border(2.dp, MaterialTheme.colorScheme.primary, CircleShape)
                else Modifier,
            )
            .clickable(onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        if (active) {
            Icon(
                Icons.Filled.Check,
                contentDescription = null,
                tint = Color.White,
                modifier = Modifier.size(16.dp),
            )
        }
    }
}

@Composable
private fun ToggleRow(
    title: String,
    subtitle: String,
    checked: Boolean,
    onChange: (Boolean) -> Unit,
    titleBadge: String? = null,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurface,
                )
                if (titleBadge != null) {
                    Spacer(Modifier.width(8.dp))
                    Surface(
                        color = MaterialTheme.colorScheme.errorContainer,
                        shape = RoundedCornerShape(8.dp),
                    ) {
                        Text(
                            text = titleBadge,
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onErrorContainer,
                            modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                        )
                    }
                }
            }
            Text(
                text = subtitle,
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Spacer(Modifier.width(12.dp))
        Switch(checked = checked, onCheckedChange = onChange)
    }
}
