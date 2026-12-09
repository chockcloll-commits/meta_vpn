package com.meta.vpn.ui.home

import android.content.Intent
import android.content.Context
import android.net.Uri
import android.provider.Settings
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Campaign
import androidx.compose.material.icons.filled.ChevronLeft
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Person
import androidx.compose.material.icons.filled.PowerSettingsNew
import androidx.compose.material.icons.filled.Schedule
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.NavGraphBuilder
import androidx.navigation.compose.composable
import com.meta.vpn.di.AppContainer
import com.meta.vpn.ui.MLogo
import com.meta.vpn.ui.navigation.Routes
import com.meta.vpn.ui.theme.relativeLuminance
import kotlinx.coroutines.delay

/**
 * Home graph extension for the coordinator's NavHost — the NavHost /
 * MainActivity file itself is NOT edited by this screen builder.
 * Pass a shared [homeViewModel] when the Servers screen should route
 * row taps through the same instance's [HomeViewModel.connectToServer];
 * otherwise one is created here.
 */
fun NavGraphBuilder.homeGraph(
    container: AppContainer,
    onNavigateToServers: () -> Unit,
    onNavigateToProfile: () -> Unit,
    onNavigateToSettings: () -> Unit,
    homeViewModel: HomeViewModel? = null,
) {
    composable(Routes.HOME) {
        HomeScreen(
            container = container,
            onNavigateToServers = onNavigateToServers,
            onNavigateToProfile = onNavigateToProfile,
            onNavigateToSettings = onNavigateToSettings,
            homeViewModel = homeViewModel,
        )
    }
}

@Composable
fun HomeScreen(
    container: AppContainer,
    onNavigateToServers: () -> Unit,
    onNavigateToProfile: () -> Unit,
    onNavigateToSettings: () -> Unit,
    homeViewModel: HomeViewModel? = null,
    modifier: Modifier = Modifier,
) {
    val viewModel: HomeViewModel = homeViewModel
        ?: viewModel(factory = HomeViewModelFactory(container))
    val ui by viewModel.ui.collectAsState()
    val context = LocalContext.current

    // One toast at a time, top of screen, auto-dismiss after 2200 ms (SPEC §0).
    var toast by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(viewModel) {
        viewModel.toast.collect { toast = it }
    }
    LaunchedEffect(toast) {
        if (toast != null) {
            delay(2200)
            toast = null
        }
    }
    // Welcome / settings-sync toast handed off by Login.
    LaunchedEffect(Unit) {
        HomeToastHandoff.pendingToast?.let {
            toast = it
            HomeToastHandoff.pendingToast = null
        }
    }

    Box(modifier = modifier.fillMaxSize()) {
        Column(modifier = Modifier.fillMaxSize()) {
            HomeHeader(
                onProfileClick = onNavigateToProfile,
                onSettingsClick = onNavigateToSettings,
            )
            Column(
                modifier = Modifier
                    .weight(1f)
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 20.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Spacer(Modifier.height(16.dp))

                // 1. Home banner (only when a kind=banner notification is active).
                ui.banner?.let { banner ->
                    HomeBannerCard(
                        banner = banner,
                        onDismiss = viewModel::dismissBanner,
                        onOpenLink = { url -> openUrl(context, url) },
                    )
                    Spacer(Modifier.height(16.dp))
                }

                // 2. Status pill: dot + text + • + timer.
                StatusPill(
                    connection = ui.connection,
                    timerText = ui.timerText,
                )
                Spacer(Modifier.height(16.dp))

                // 3. Title + subtitle (per-state copy, SPEC §2.3).
                val copy = homeCopy(ui.connection)
                Text(
                    text = copy.title,
                    style = MaterialTheme.typography.headlineMedium,
                    color = homeTitleColor(ui.connection),
                    textAlign = TextAlign.Center,
                )
                if (copy.subtitle.isNotEmpty()) {
                    Spacer(Modifier.height(4.dp))
                    Text(
                        text = copy.subtitle,
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        textAlign = TextAlign.Center,
                    )
                }
                Spacer(Modifier.height(24.dp))

                // 4. Power button (144dp) with 3 concentric rings (192/240/288dp).
                PowerButton(
                    connection = ui.connection,
                    buttonLabel = copy.buttonLabel,
                    onClick = viewModel::onPowerButton,
                )
                Spacer(Modifier.height(24.dp))

                // 5. Selected-server section.
                SelectedServerSection(
                    selectedServer = ui.selectedServer,
                    serversLoading = ui.serversLoading,
                    chipText = ui.chipText,
                    onCardClick = onNavigateToServers,
                )

                // 6. House ad slot (hidden with zero height when empty/disabled).
                ui.adSlot?.let { slot ->
                    Spacer(Modifier.height(16.dp))
                    AdSlotCard(
                        title = slot.title,
                        text = slot.text,
                        link = slot.link,
                        onOpenLink = { url -> openUrl(context, url) },
                    )
                }

                // Clearance above the bottom nav.
                Spacer(Modifier.height(96.dp))
            }
        }

        // Toast overlay (top of screen, below the header).
        toast?.let { message ->
            Surface(
                color = MaterialTheme.colorScheme.inverseSurface,
                shape = RoundedCornerShape(10.dp),
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .padding(top = 76.dp, start = 20.dp, end = 20.dp)
                    .fillMaxWidth(),
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = "Meta",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.inversePrimary,
                    )
                    Text(
                        text = message,
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.inverseOnSurface,
                        modifier = Modifier
                            .weight(1f)
                            .padding(start = 8.dp),
                    )
                }
            }
        }
    }
}

private data class HomeCopy(
    val pillText: String,
    val title: String,
    val subtitle: String,
    val buttonLabel: String,
)

private fun homeCopy(connection: HomeConnectionState): HomeCopy = when (connection) {
    HomeConnectionState.DISCONNECTED -> HomeCopy(
        pillText = "آماده اتصال",
        title = "غیرفعال",
        subtitle = "",
        buttonLabel = "لمس برای اتصال",
    )
    HomeConnectionState.CONNECTING -> HomeCopy(
        pillText = "در حال اتصال...",
        title = "در حال اتصال...",
        subtitle = "در حال برقراری تونل امن...",
        buttonLabel = "در حال اتصال...",
    )
    HomeConnectionState.CONNECTED -> HomeCopy(
        pillText = "متصل",
        title = "متصل",
        subtitle = "تونل امن و رمزنگاری‌شده فعال است",
        buttonLabel = "متصل",
    )
}

// Title colour per state (SPEC §2.3): disconnected = on-surface, else accent.
@Composable
private fun homeTitleColor(connection: HomeConnectionState): Color = when (connection) {
    HomeConnectionState.DISCONNECTED -> MaterialTheme.colorScheme.onSurface
    HomeConnectionState.CONNECTING, HomeConnectionState.CONNECTED ->
        MaterialTheme.colorScheme.primary
}

@Composable
private fun HomeHeader(
    onProfileClick: () -> Unit,
    onSettingsClick: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .height(64.dp)
            .padding(horizontal = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        IconButton(onClick = onProfileClick, modifier = Modifier.size(40.dp)) {
            Icon(
                imageVector = Icons.Filled.Person,
                contentDescription = "حساب کاربری",
                tint = MaterialTheme.colorScheme.onSurface,
            )
        }
        Row(
            modifier = Modifier.weight(1f),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            MLogo(logoSize = 20.dp, color = MaterialTheme.colorScheme.primary)
            Text(
                text = "صفحه اصلی",
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.onSurface,
                modifier = Modifier.padding(start = 8.dp),
            )
        }
        IconButton(onClick = onSettingsClick, modifier = Modifier.size(40.dp)) {
            Icon(
                imageVector = Icons.Filled.Tune,
                contentDescription = "تنظیمات شبکه",
                tint = MaterialTheme.colorScheme.onSurface,
            )
        }
    }
}

@Composable
private fun StatusPill(
    connection: HomeConnectionState,
    timerText: String,
) {
    val dotColor = when (connection) {
        HomeConnectionState.DISCONNECTED -> Color(0xFF6C7A72)
        HomeConnectionState.CONNECTING -> Color(0xFFD99B26)
        HomeConnectionState.CONNECTED -> MaterialTheme.colorScheme.primary
    }
    val textColor = when (connection) {
        HomeConnectionState.DISCONNECTED -> MaterialTheme.colorScheme.onSurfaceVariant
        HomeConnectionState.CONNECTING -> MaterialTheme.colorScheme.tertiary
        HomeConnectionState.CONNECTED -> MaterialTheme.colorScheme.primary
    }
    val pillText = when (connection) {
        HomeConnectionState.DISCONNECTED -> "آماده اتصال"
        HomeConnectionState.CONNECTING -> "در حال اتصال..."
        HomeConnectionState.CONNECTED -> "متصل"
    }
    Row(verticalAlignment = Alignment.CenterVertically) {
        Box(
            modifier = Modifier
                .size(8.dp)
                .background(dotColor, CircleShape),
        )
        Text(
            text = pillText,
            style = MaterialTheme.typography.labelLarge,
            color = textColor,
            modifier = Modifier.padding(start = 6.dp),
        )
        Text(
            text = " • ",
            style = MaterialTheme.typography.labelLarge,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Icon(
            imageVector = Icons.Filled.Schedule,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.size(16.dp),
        )
        Text(
            text = timerText,
            style = MaterialTheme.typography.labelLarge,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(start = 4.dp),
        )
    }
}

@Composable
private fun PowerButton(
    connection: HomeConnectionState,
    buttonLabel: String,
    onClick: () -> Unit,
) {
    val animationsOn = animationsEnabled()
    val scheme = MaterialTheme.colorScheme
    val isDark = scheme.background.relativeLuminance() < 0.5
    val accent = scheme.primaryContainer
    val amber = Color(0xFFD99B26)

    val discBrush: Brush? = when (connection) {
        HomeConnectionState.DISCONNECTED -> null
        HomeConnectionState.CONNECTING -> Brush.linearGradient(
            listOf(amber, Color(0xFFB97F14)),
        )
        HomeConnectionState.CONNECTED -> Brush.linearGradient(
            listOf(accent, accent),
        )
    }
    val iconColor = when (connection) {
        HomeConnectionState.DISCONNECTED -> Color(0xFF6C7A72)
        HomeConnectionState.CONNECTING -> Color.White
        HomeConnectionState.CONNECTED -> if (isDark) Color(0xFF0F1715) else Color.White
    }
    val labelColor = when (connection) {
        HomeConnectionState.DISCONNECTED -> Color(0xFF6C7A72)
        HomeConnectionState.CONNECTING -> scheme.tertiary
        HomeConnectionState.CONNECTED -> iconColor
    }

    Box(
        modifier = Modifier.size(288.dp),
        contentAlignment = Alignment.Center,
    ) {
        // 3 concentric rings (192/240/288dp), centred exactly on the button.
        if (connection != HomeConnectionState.DISCONNECTED) {
            val ringColor = if (connection == HomeConnectionState.CONNECTING) amber else accent
            RippleRings(color = ringColor, animate = animationsOn)
        } else {
            // Static faint rings while disconnected (no motion, no fake state).
            for (ringSize in listOf(192.dp, 240.dp)) {
                Box(
                    modifier = Modifier
                        .size(ringSize)
                        .border(
                            width = 1.dp,
                            color = scheme.outlineVariant.copy(alpha = 0.5f),
                            shape = CircleShape,
                        ),
                )
            }
        }

        // Connecting: rotating arc on the disc edge (1.4 s spin).
        if (connection == HomeConnectionState.CONNECTING && animationsOn) {
            val transition = rememberInfiniteTransition(label = "power-arc")
            val rotation by transition.animateFloat(
                initialValue = 0f,
                targetValue = 360f,
                animationSpec = infiniteRepeatable(
                    tween(1400, easing = LinearEasing),
                    RepeatMode.Restart,
                ),
                label = "power-arc-rotation",
            )
            Canvas(modifier = Modifier.size(144.dp)) {
                rotate(rotation) {
                    drawArc(
                        color = amber,
                        startAngle = -90f,
                        sweepAngle = 120f,
                        useCenter = false,
                        style = androidx.compose.ui.graphics.drawscope.Stroke(width = 6.dp.toPx()),
                    )
                }
            }
        }

        Box(
            modifier = Modifier
                .size(144.dp)
                .clip(CircleShape)
                .then(
                    if (discBrush != null) {
                        Modifier.background(discBrush)
                    } else {
                        Modifier.background(scheme.surfaceContainerLowest)
                    },
                )
                .clickable(onClick = onClick),
            contentAlignment = Alignment.Center,
        ) {
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Icon(
                    imageVector = Icons.Filled.PowerSettingsNew,
                    contentDescription = null,
                    tint = iconColor,
                    modifier = Modifier.size(44.dp),
                )
                Spacer(Modifier.height(4.dp))
                Text(
                    text = buttonLabel,
                    fontSize = 11.sp,
                    color = labelColor,
                    textAlign = TextAlign.Center,
                )
            }
        }
    }
}

/** 3 bordered circles rippling outward (2.4 s staggered) — no blur, no shadow animation. */
@Composable
private fun RippleRings(color: Color, animate: Boolean) {
    if (!animate) {
        for (ringSize in listOf(192.dp, 240.dp, 288.dp)) {
            Box(
                modifier = Modifier
                    .size(ringSize)
                    .border(1.dp, color.copy(alpha = 0.45f), CircleShape),
            )
        }
        return
    }
    val transition = rememberInfiniteTransition(label = "power-rings")
    val ringSizes = listOf(192f, 240f, 288f)
    for ((index, ringSize) in ringSizes.withIndex()) {
        val startScale = ringSize / 288f
        val scale by transition.animateFloat(
            initialValue = startScale,
            targetValue = 1f,
            animationSpec = infiniteRepeatable(
                tween(2400, delayMillis = index * 800, easing = LinearEasing),
                RepeatMode.Restart,
            ),
            label = "ring-scale-$index",
        )
        val alpha by transition.animateFloat(
            initialValue = 0.68f,
            targetValue = 0f,
            animationSpec = infiniteRepeatable(
                tween(2400, delayMillis = index * 800, easing = LinearEasing),
                RepeatMode.Restart,
            ),
            label = "ring-alpha-$index",
        )
        Box(
            modifier = Modifier
                .size(288.dp)
                .graphicsLayer(scaleX = scale, scaleY = scale)
                .alpha(alpha)
                .border(1.dp, color, CircleShape),
        )
    }
}

@Composable
private fun SelectedServerSection(
    selectedServer: SelectedServer?,
    serversLoading: Boolean,
    chipText: String?,
    onCardClick: () -> Unit,
) {
    Column(modifier = Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = "موقعیت سرور انتخابی",
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.onSurface,
                modifier = Modifier.weight(1f),
            )
            if (selectedServer != null) {
                Surface(
                    color = MaterialTheme.colorScheme.surfaceContainer,
                    shape = CircleShape,
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
                    ) {
                        Box(
                            modifier = Modifier
                                .size(6.dp)
                                .background(
                                    MaterialTheme.colorScheme.primary,
                                    CircleShape,
                                ),
                        )
                        Text(
                            text = if (selectedServer.isSuggested) "پیشنهادی متا" else "انتخاب شما",
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurface,
                            modifier = Modifier.padding(start = 6.dp),
                        )
                    }
                }
            }
        }
        Spacer(Modifier.height(8.dp))
        Card(
            colors = CardDefaults.cardColors(
                containerColor = MaterialTheme.colorScheme.surfaceContainerLowest,
            ),
            shape = RoundedCornerShape(16.dp),
            modifier = Modifier
                .fillMaxWidth()
                .clickable(onClick = onCardClick),
        ) {
            if (serversLoading && selectedServer == null) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(20.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    CircularProgressIndicator(
                        color = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(28.dp),
                    )
                }
                return@Card
            }
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(14.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                // Flag tile (44dp).
                Box(
                    modifier = Modifier
                        .size(44.dp)
                        .background(
                            MaterialTheme.colorScheme.surfaceContainer,
                            RoundedCornerShape(10.dp),
                        ),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        text = selectedServer?.flag ?: "—",
                        fontSize = 22.sp,
                        textAlign = TextAlign.Center,
                    )
                }
                // Name/subtitle column: min-width 0, ellipsis — the chip
                // must never push the name out (bug-4 rule).
                Column(
                    modifier = Modifier
                        .weight(1f, fill = false)
                        .padding(start = 12.dp, end = 8.dp),
                ) {
                    Text(
                        text = selectedServer?.displayName ?: "سروری در دسترس نیست",
                        style = MaterialTheme.typography.titleMedium,
                        fontSize = 15.sp,
                        color = MaterialTheme.colorScheme.onSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        text = if (selectedServer == null) {
                            "هنوز سروری از سمت متا اضافه نشده است"
                        } else {
                            "تونل مستقیم ابری"
                        },
                        style = MaterialTheme.typography.labelMedium,
                        fontSize = 11.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                // Speed/ping chip (shrink-0, max ~45% of the card width).
                // Shown ONLY: live speed while connected, measured ping
                // while disconnected — never a fake number.
                if (chipText != null) {
                    Surface(
                        color = MaterialTheme.colorScheme.surfaceContainer,
                        shape = CircleShape,
                        modifier = Modifier.widthIn(max = 160.dp),
                    ) {
                        Text(
                            text = chipText,
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
                        )
                    }
                }
                Icon(
                    imageVector = Icons.Filled.ChevronLeft,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(20.dp),
                )
            }
        }
    }
}

@Composable
private fun HomeBannerCard(
    banner: HomeBanner,
    onDismiss: () -> Unit,
    onOpenLink: (String) -> Unit,
) {
    Card(
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.15f),
        ),
        shape = RoundedCornerShape(16.dp),
        modifier = Modifier
            .fillMaxWidth()
            .clickable(enabled = banner.actionUrl != null) {
                banner.actionUrl?.let(onOpenLink)
            },
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(12.dp),
            verticalAlignment = Alignment.Top,
        ) {
            Icon(
                imageVector = Icons.Filled.Campaign,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(24.dp),
            )
            Column(
                modifier = Modifier
                    .weight(1f)
                    .padding(start = 10.dp, end = 4.dp),
            ) {
                Text(
                    text = banner.title,
                    style = MaterialTheme.typography.titleMedium,
                    fontSize = 14.sp,
                    color = MaterialTheme.colorScheme.onSurface,
                )
                if (banner.body.isNotBlank()) {
                    Text(
                        text = banner.body,
                        style = MaterialTheme.typography.bodyMedium,
                        fontSize = 12.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                if (banner.actionLabel != null) {
                    Text(
                        text = banner.actionLabel,
                        style = MaterialTheme.typography.labelLarge,
                        fontSize = 12.sp,
                        color = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.padding(top = 4.dp),
                    )
                }
            }
            IconButton(onClick = onDismiss, modifier = Modifier.size(32.dp)) {
                Icon(
                    imageVector = Icons.Filled.Close,
                    contentDescription = "بستن بنر",
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(18.dp),
                )
            }
        }
    }
}

@Composable
private fun AdSlotCard(
    title: String?,
    text: String?,
    link: String?,
    onOpenLink: (String) -> Unit,
) {
    // NOTE: no image loader is in the dependency set (no Coil), so the
    // slot renders title/text only; the merge step can add Coil for the
    // optional image (max height 128dp, hidden on load error, SPEC §2.7.4).
    Card(
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surfaceContainerLowest,
        ),
        shape = RoundedCornerShape(16.dp),
        modifier = Modifier
            .fillMaxWidth()
            .clickable(enabled = link != null) { link?.let(onOpenLink) },
    ) {
        Column(modifier = Modifier.padding(12.dp)) {
            Text(
                text = "تبلیغات",
                style = MaterialTheme.typography.labelSmall,
                fontSize = 10.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            if (!title.isNullOrBlank()) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.titleMedium,
                    fontSize = 14.sp,
                    color = MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier.padding(top = 4.dp),
                )
            }
            if (!text.isNullOrBlank()) {
                Text(
                    text = text,
                    style = MaterialTheme.typography.bodyMedium,
                    fontSize = 12.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(top = 2.dp),
                )
            }
        }
    }
}

/** Honour reduced motion (SPEC §6): no ripple/spin when the system animation scale is 0. */
@Composable
private fun animationsEnabled(): Boolean {
    val context = LocalContext.current
    return remember {
        Settings.Global.getFloat(
            context.contentResolver,
            Settings.Global.ANIMATOR_DURATION_SCALE,
            1f,
        ) != 0f
    }
}

private fun openUrl(context: Context, url: String) {
    try {
        val intent = Intent(Intent.ACTION_VIEW, Uri.parse(url)).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        context.startActivity(intent)
    } catch (_: Exception) {
        // No browser / bad URL — the tap is simply a no-op.
    }
}
