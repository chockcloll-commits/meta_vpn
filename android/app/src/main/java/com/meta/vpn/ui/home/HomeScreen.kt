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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ChevronLeft
import androidx.compose.material.icons.filled.CloudOff
import androidx.compose.material.icons.filled.Person
import androidx.compose.material.icons.filled.PowerSettingsNew
import androidx.compose.material.icons.filled.Schedule
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material3.Button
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
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.NavGraphBuilder
import androidx.navigation.compose.composable
import com.meta.vpn.data.api.AuthUser
import com.meta.vpn.di.AppContainer
import com.meta.vpn.ui.MLogo
import com.meta.vpn.ui.messages.HomeBanner
import com.meta.vpn.ui.messages.MessagesViewModel
import com.meta.vpn.ui.navigation.Routes
import com.meta.vpn.ui.theme.mix
import com.meta.vpn.ui.theme.relativeLuminance
import com.meta.vpn.ui.tour.TourAnchor
import com.meta.vpn.ui.tour.tourAnchor
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.StateFlow

/**
 * Home graph extension for the coordinator's NavHost — the NavHost /
 * MainActivity file itself is NOT edited by this screen builder.
 * Pass a shared [homeViewModel] when the Servers screen should route
 * row taps through the same instance's [HomeViewModel.connectToServer];
 * otherwise one is created here. Pass the shared [messagesViewModel]
 * so the Home banner reads the same inbox state as the Messages
 * screen and the dialog overlay.
 */
fun NavGraphBuilder.homeGraph(
    container: AppContainer,
    onNavigateToServers: () -> Unit,
    onNavigateToProfile: () -> Unit,
    onNavigateToSettings: () -> Unit,
    homeViewModel: HomeViewModel? = null,
    messagesViewModel: MessagesViewModel? = null,
    /** App-level session profile (carries `expiry_date` for the banner). */
    profile: StateFlow<AuthUser?>? = null,
) {
    composable(Routes.HOME) {
        HomeScreen(
            container = container,
            onNavigateToServers = onNavigateToServers,
            onNavigateToProfile = onNavigateToProfile,
            onNavigateToSettings = onNavigateToSettings,
            homeViewModel = homeViewModel,
            messagesViewModel = messagesViewModel,
            profile = profile,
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
    messagesViewModel: MessagesViewModel? = null,
    /** App-level session profile (carries `expiry_date` for the banner). */
    profile: StateFlow<AuthUser?>? = null,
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
    // Bug-3 (2026-12-10): this ViewModel is created once, at app
    // launch — before login on a fresh install — so its `init` load
    // runs with no token and the panel 401s it. Every entry to Home
    // re-ensures a list is loaded (a no-op once one exists); without
    // this the card shows the false empty state forever after login.
    LaunchedEffect(viewModel) {
        viewModel.ensureServersLoaded()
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

    // testTag "homeContent": BottomNavInsetsTest measures this root's
    // bottom edge to prove Scaffold's innerPadding does not double-apply
    // the navigationBars inset (content bottom == root bottom minus
    // exactly the bottom-bar height).
    Box(modifier = modifier.fillMaxSize().testTag("homeContent")) {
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
                // Narrow-width error-state compaction (visual gate 38,
                // 2026-12-10): at 360dp the taller Home (stat cards +
                // server area) pushed the error card + «تلاش دوباره»
                // button behind the floating bottom nav. Only when
                // narrow (< 380dp) AND in the error state (fetch failed,
                // no server loaded): tighten the vertical gaps and
                // compact the error card so the whole card + button fit
                // above the nav, as in round 37. 393dp/411dp and every
                // other state keep the exact current spacing.
                //
                // Issue A (2026-12-11, Arshia: «جمع و جور ترش کن»):
                // the stat cards + server card themselves are now
                // compact at EVERY width (smaller padding, tighter
                // gaps, smaller flag tile) — see StatCard and
                // SelectedServerSection. The extra `compact` tightening
                // below still applies on top in the narrow error state,
                // so the e12a14e Retry-button fix is preserved.
                val narrow = LocalConfiguration.current.screenWidthDp < 380
                val errorState = ui.serversLoadError && ui.selectedServer == null
                val compact = narrow && errorState
                Spacer(Modifier.height(if (compact) 8.dp else 12.dp))

                // 1. Home banner (only when a kind=banner notification is active).
                // Owned by the Messages agent (`HomeBanner` over the shared
                // MessagesViewModel); renders nothing when no banner is active.
                messagesViewModel?.let { mvm ->
                    val messagesState by mvm.state.collectAsState()
                    if (messagesState.currentBanner != null) {
                        HomeBanner(mvm)
                        Spacer(Modifier.height(16.dp))
                    }
                }

                // 1b. Subscription-expiry banner: ONLY when the session
                // profile carries an expiry_date within 3 days (real
                // days remaining, Persian digits). No expiry / far off
                // → nothing renders here at all. Tap shows the
                // reseller note as a toast — Meta never sells
                // directly, so there is no payment / top-up action.
                val profileValue = profile?.collectAsState()?.value
                val daysRemaining = profileValue?.expiryDate?.let(::daysUntilExpiry)
                if (shouldShowExpiryBanner(daysRemaining)) {
                    ExpiryBanner(
                        daysRemaining = daysRemaining!!,
                        onClick = { toast = MSG_RESELLER_RENEW },
                    )
                    Spacer(Modifier.height(16.dp))
                }

                // 2. Status pill: dot + text + • + timer. The timer is
                // collected INSIDE StatusPill (its own StateFlow) so the
                // 1 s tick recomposes the pill only, never this screen.
                StatusPill(
                    connection = ui.connection,
                    timerText = viewModel.timerText,
                )
                Spacer(Modifier.height(if (compact) 8.dp else 16.dp))

                // 3. Title + subtitle (per-state copy, SPEC §2.3; www: 22sp bold title, 13sp subtitle).
                val copy = homeCopy(ui.connection)
                Text(
                    text = copy.title,
                    style = MaterialTheme.typography.headlineMedium.copy(
                        fontSize = 22.sp,
                        fontWeight = FontWeight.Bold,
                    ),
                    color = homeTitleColor(ui.connection),
                    textAlign = TextAlign.Center,
                )
                if (copy.subtitle.isNotEmpty()) {
                    Spacer(Modifier.height(4.dp))
                    Text(
                        text = copy.subtitle,
                        style = MaterialTheme.typography.bodyMedium.copy(fontSize = 13.sp),
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        textAlign = TextAlign.Center,
                    )
                }
                Spacer(Modifier.height(if (compact) 10.dp else 16.dp))

                // 4. Power button (144dp) with 3 concentric rings (192/240/288dp).
                PowerButton(
                    connection = ui.connection,
                    buttonLabel = copy.buttonLabel,
                    onClick = viewModel::onPowerButton,
                )
                Spacer(Modifier.height(if (compact) 10.dp else 16.dp))

                // 5. Selected-server section. The speed/ping chip is
                // collected INSIDE the section (its own StateFlow) so the
                // 1 s bridge tick recomposes the chip only, never this screen.
                SelectedServerSection(
                    selectedServer = ui.selectedServer,
                    serversLoading = ui.serversLoading,
                    serversLoadError = ui.serversLoadError,
                    stats = viewModel.stats,
                    onCardClick = onNavigateToServers,
                    onRetryServers = { viewModel.retryServers() },
                    compact = compact,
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

                // Clearance above the floating bottom nav (the Scaffold
                // innerPadding already accounts for the nav itself).
                Spacer(Modifier.height(24.dp))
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
        // No subtitle under «متصل» (removed 2026-12-10, Arshia).
        subtitle = "",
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
    // www: fixed 64dp header, frosted surface (80%), hairline bottom
    // border, 20dp side padding, round bordered 40dp buttons.
    Column(modifier = Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .height(64.dp)
                .background(MaterialTheme.colorScheme.surface.copy(alpha = 0.8f))
                .padding(horizontal = 20.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            HeaderRoundButton(onClick = onProfileClick, contentDescription = "حساب کاربری") {
                Icon(
                    imageVector = Icons.Filled.Person,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(20.dp),
                )
            }
            Row(
                modifier = Modifier.weight(1f),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.Center,
            ) {
                MLogo(logoSize = 20.dp, color = MaterialTheme.colorScheme.primary)
                Text(
                    text = "صفحه اصلی",
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier.padding(start = 8.dp),
                )
            }
            HeaderRoundButton(onClick = onSettingsClick, contentDescription = "تنظیمات شبکه") {
                Icon(
                    imageVector = Icons.Filled.Tune,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(20.dp),
                )
            }
        }
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(1.dp)
                .background(MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f)),
        )
    }
}

/** Round 40dp bordered header button (www). */
@Composable
private fun HeaderRoundButton(
    onClick: () -> Unit,
    contentDescription: String,
    content: @Composable () -> Unit,
) {
    Box(
        modifier = Modifier
            .size(40.dp)
            .background(MaterialTheme.colorScheme.surfaceContainerLowest, CircleShape)
            .border(
                width = 1.dp,
                color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f),
                shape = CircleShape,
            )
            .clickable(onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        content()
    }
}

@Composable
private fun StatusPill(
    connection: HomeConnectionState,
    timerText: kotlinx.coroutines.flow.StateFlow<String>,
) {
    // Collected here (not in HomeScreen) so the 1 s timer tick
    // recomposes this pill only.
    val timer by timerText.collectAsState()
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
    // www #home-pill: a bordered pill (white bg, hairline border,
    // soft shadow) — the old bare Row looked unfinished next to it.
    Surface(
        color = MaterialTheme.colorScheme.surfaceContainerLowest,
        shape = CircleShape,
        border = androidx.compose.foundation.BorderStroke(
            1.dp,
            MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f),
        ),
        shadowElevation = 1.dp,
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp),
        ) {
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
                modifier = Modifier.size(14.dp),
            )
            Text(
                text = timer,
                // www: 12sp timer.
                style = MaterialTheme.typography.labelLarge.copy(fontSize = 12.sp),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(start = 4.dp),
            )
        }
    }
}

/**
 * Power button (www, styles.css .mv-btn-*): a 144dp outer disc with a
 * per-state gradient + 2dp border + shadow, an 80dp inner disc holding
 * the 44dp icon, and the label BELOW the inner disc. Rings are 3
 * concentric circles (192/240/288dp) centred exactly on the button.
 *
 * The old Compose version put the icon AND the label inside one flat
 * 144dp disc with no inner disc, no border and no gradient — visibly
 * different from the build Arshia liked.
 */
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
    val grey = if (isDark) Color(0xFF94A3B8) else Color(0xFF6C7A72)

    // Outer-disc gradient + border per state (www .mv-btn-*).
    val discBrush: Brush = remember(connection, accent, isDark) {
        when (connection) {
            HomeConnectionState.DISCONNECTED -> if (isDark) {
                Brush.linearGradient(listOf(Color(0xFF13231E), Color(0xFF0C1914)))
            } else {
                Brush.linearGradient(
                    listOf(Color.White, Color.White.mix(accent, 0.08f)),
                )
            }
            HomeConnectionState.CONNECTING -> if (isDark) {
                Brush.linearGradient(listOf(Color(0xFF1D1A10), Color(0xFF141109)))
            } else {
                Brush.linearGradient(listOf(Color.White, Color(0xFFFDF6E8)))
            }
            HomeConnectionState.CONNECTED -> Brush.linearGradient(listOf(accent, accent))
        }
    }
    val discBorder: Color = when (connection) {
        HomeConnectionState.DISCONNECTED ->
            if (isDark) Color.White.copy(alpha = 0.12f) else scheme.primary.copy(alpha = 0.3f)
        HomeConnectionState.CONNECTING -> amber.copy(alpha = 0.55f)
        HomeConnectionState.CONNECTED -> accent
    }
    // Icon: grey / amber while connecting (www: amber, not white) /
    // white on the accent disc (dark: dark text).
    val iconColor = when (connection) {
        HomeConnectionState.DISCONNECTED -> grey
        HomeConnectionState.CONNECTING -> amber
        HomeConnectionState.CONNECTED -> if (isDark) Color(0xFF0F1715) else Color.White
    }
    // Label: grey medium, except connected (semibold, same as the icon).
    val labelColor = when (connection) {
        HomeConnectionState.CONNECTED -> iconColor
        else -> grey
    }
    val labelWeight = if (connection == HomeConnectionState.CONNECTED) {
        FontWeight.SemiBold
    } else {
        FontWeight.Medium
    }
    // Inner 80dp disc: white (light) / faint white (dark) with a hairline
    // border — transparent when connected (BUG 21: never white-on-white).
    val innerDiscColor = when (connection) {
        HomeConnectionState.CONNECTED -> Color.Transparent
        else -> if (isDark) Color.White.copy(alpha = 0.03f) else scheme.surfaceContainerLowest
    }
    val innerDiscBorder = when (connection) {
        HomeConnectionState.CONNECTED -> Color.Transparent
        else -> if (isDark) Color.White.copy(alpha = 0.06f) else scheme.primary.copy(alpha = 0.25f)
    }

    Box(
        // Tour target (SPEC §2.11): the overlay's highlight ring is
        // drawn around these bounds — the LAST tour step (power).
        modifier = Modifier.size(288.dp).tourAnchor(TourAnchor.POWER),
        contentAlignment = Alignment.Center,
    ) {
        // 3 concentric rings (192/240/288dp), centred exactly on the
        // button. Disconnected: static www rings (primary-tinted
        // borders + faint container fill). Connected/connecting: the
        // rippling 68% rings.
        if (connection == HomeConnectionState.DISCONNECTED) {
            for ((ringSize, borderAlpha, fillAlpha) in listOf(
                Triple(288.dp, 0.22f, 0.07f),
                Triple(240.dp, 0.30f, 0.10f),
                Triple(192.dp, 0.40f, 0.14f),
            )) {
                Box(
                    modifier = Modifier
                        .size(ringSize)
                        .background(accent.copy(alpha = fillAlpha), CircleShape)
                        .border(
                            width = 1.dp,
                            color = scheme.primary.copy(alpha = borderAlpha),
                            shape = CircleShape,
                        ),
                )
            }
        } else {
            val ringColor = if (connection == HomeConnectionState.CONNECTING) amber else accent
            RippleRings(color = ringColor, animate = animationsOn)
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
                .shadow(
                    elevation = if (connection == HomeConnectionState.CONNECTED) 12.dp else 8.dp,
                    shape = CircleShape,
                    spotColor = if (connection == HomeConnectionState.CONNECTED) {
                        accent.copy(alpha = 0.35f)
                    } else {
                        scheme.primary.copy(alpha = 0.15f)
                    },
                )
                .clip(CircleShape)
                .background(discBrush)
                .border(width = 2.dp, color = discBorder, shape = CircleShape)
                .clickable(onClick = onClick),
            contentAlignment = Alignment.Center,
        ) {
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Box(
                    modifier = Modifier
                        .size(80.dp)
                        .background(innerDiscColor, CircleShape)
                        .border(1.dp, innerDiscBorder, CircleShape),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        imageVector = Icons.Filled.PowerSettingsNew,
                        contentDescription = null,
                        tint = iconColor,
                        modifier = Modifier.size(44.dp),
                    )
                }
                Spacer(Modifier.height(4.dp))
                Text(
                    text = buttonLabel,
                    fontSize = 11.sp,
                    fontWeight = labelWeight,
                    color = labelColor,
                    textAlign = TextAlign.Center,
                )
            }
        }
    }
}

/**
 * 3 bordered circles rippling outward (2.4 s staggered) — no blur, no shadow animation.
 *
 * Perf (2026-12-09): this used to be 3 Boxes × 2 infinite animateFloat
 * values (6 animated values) driving graphicsLayer scale + alpha, i.e.
 * 6 layout passes + 3 layer re-rasterizations per frame, forever, while
 * connected. It is now ONE animated progress float driving a single
 * Canvas that strokes the 3 circles — same sizes (192/240/288dp),
 * same 800 ms stagger, same 2.4 s cycle, same 0.68→0 alpha, same
 * 1dp stroke (scaled with the ring, as the old border was). No visual
 * change, ~6× fewer per-frame animation values and no graphicsLayers.
 */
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
    val progress by transition.animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(
            tween(2400, easing = LinearEasing),
            RepeatMode.Restart,
        ),
        label = "ring-progress",
    )
    Canvas(modifier = Modifier.size(288.dp)) {
        val center = androidx.compose.ui.geometry.Offset(size.width / 2f, size.height / 2f)
        val maxRadius = size.width / 2f
        val oneDpPx = 1.dp.toPx()
        // Ring i starts at (192 + 48i)dp and grows to 288dp; the
        // staggered phase is the old delayMillis = index * 800
        // (pure helpers in HomeFormat.kt, unit-tested).
        for (index in 0..2) {
            val phase = rippleRingPhase(progress, index)
            val scale = rippleRingScale(phase, index)
            drawCircle(
                color = color,
                radius = maxRadius * scale,
                center = center,
                alpha = 0.68f * (1f - phase),
                style = androidx.compose.ui.graphics.drawscope.Stroke(width = oneDpPx * scale),
            )
        }
    }
}

/** Pulsing 6dp accent dot (www `animate-pulse` on the suggested chip). */
@Composable
private fun PulsingDot() {
    val transition = rememberInfiniteTransition(label = "suggested-dot")
    val alpha by transition.animateFloat(
        initialValue = 1f,
        targetValue = 0.35f,
        animationSpec = infiniteRepeatable(
            tween(1000, easing = LinearEasing),
            RepeatMode.Reverse,
        ),
        label = "suggested-dot-alpha",
    )
    Box(
        modifier = Modifier
            .size(6.dp)
            .alpha(alpha)
            .background(MaterialTheme.colorScheme.primary, CircleShape),
    )
}

@Composable
private fun SelectedServerSection(
    selectedServer: SelectedServer?,
    serversLoading: Boolean,
    serversLoadError: Boolean,
    stats: kotlinx.coroutines.flow.StateFlow<HomeStats>,
    onCardClick: () -> Unit,
    onRetryServers: () -> Unit,
    compact: Boolean = false,
) {
    // Collected here (not in HomeScreen) so the 1 s bridge tick
    // recomposes this section's values only.
    val statsValue by stats.collectAsState()
    Column(modifier = Modifier.fillMaxWidth()) {
        // 1. Two large stat cards: download / upload, big readable
        // numbers. Live speed only while connected — otherwise «—»,
        // never a fake number.
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            StatCard(
                label = "دانلود ↓",
                value = statsValue.download ?: "—",
                modifier = Modifier.weight(1f),
            )
            StatCard(
                label = "آپلود ↑",
                value = statsValue.upload ?: "—",
                modifier = Modifier.weight(1f),
            )
        }
        Spacer(Modifier.height(if (compact) 6.dp else 8.dp))
        // 2. «سرور انتخابی» label (+ suggested / your-pick tag).
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = "سرور انتخابی",
                // www: 12sp medium.
                style = MaterialTheme.typography.labelLarge.copy(fontSize = 12.sp),
                color = MaterialTheme.colorScheme.onSurface,
                modifier = Modifier.weight(1f),
            )
            if (selectedServer != null) {
                // www: no pill background — pulsing accent dot + primary text.
                Row(verticalAlignment = Alignment.CenterVertically) {
                    PulsingDot()
                    Text(
                        text = if (selectedServer.isSuggested) "پیشنهادی متا" else "انتخاب شما",
                        style = MaterialTheme.typography.labelMedium.copy(fontSize = 11.sp),
                        color = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.padding(start = 6.dp),
                    )
                }
            }
        }
        Spacer(Modifier.height(if (compact) 4.dp else 6.dp))
        // 3. Server card: flag tile + FULL name + ping chip + chevron.
        // The name wraps onto as many lines as it needs — it is never
        // truncated or squeezed (the old single-row layout clipped it
        // to «انگلیس – ان...» at 360dp). No subtitle line: the
        // «تونل مستقیم ابری» line was identical for every server
        // (removed 2026-12-10, Arshia).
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
            if (serversLoadError && selectedServer == null) {
                // Bug-3 (2026-12-10): the fetch failed with no list at
                // all — an honest error state with retry. The empty
                // text below must ONLY show when the panel truly
                // returns zero servers, never for a failed fetch.
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(if (compact) 12.dp else 20.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Icon(
                        imageVector = Icons.Filled.CloudOff,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(if (compact) 24.dp else 28.dp),
                    )
                    Spacer(Modifier.height(if (compact) 6.dp else 8.dp))
                    Text(
                        text = "به سرور متصل نشد؛ اینترنت را بررسی کنید",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurface,
                        textAlign = TextAlign.Center,
                    )
                    Spacer(Modifier.height(if (compact) 8.dp else 12.dp))
                    Button(onClick = onRetryServers) {
                        Text(text = "تلاش دوباره")
                    }
                }
                return@Card
            }
            // Issue A compaction (2026-12-11): card padding 14→10dp,
            // flag tile 44→40dp, name 15→14sp, ping gap 10→8dp — the
            // name still wraps onto as many lines as it needs and is
            // never truncated (gate 1: «انگلیس – England 2 – London»
            // fits at 360dp).
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(10.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    // Flag tile (40dp, www: gradient tile).
                    Box(
                        modifier = Modifier
                            .size(40.dp)
                            .background(
                                Brush.verticalGradient(
                                    listOf(
                                        MaterialTheme.colorScheme.surfaceContainer,
                                        MaterialTheme.colorScheme.surfaceContainerHighest,
                                    ),
                                ),
                                RoundedCornerShape(10.dp),
                            ),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            text = selectedServer?.flag ?: "—",
                            fontSize = 20.sp,
                            textAlign = TextAlign.Center,
                        )
                    }
                    Text(
                        text = selectedServer?.displayName ?: "سروری در دسترس نیست",
                        style = MaterialTheme.typography.titleMedium,
                        fontSize = 14.sp,
                        color = MaterialTheme.colorScheme.onSurface,
                        modifier = Modifier
                            .weight(1f)
                            .padding(start = 12.dp, end = 8.dp),
                    )
                    Icon(
                        imageVector = Icons.Filled.ChevronLeft,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(20.dp),
                    )
                }
                // Ping chip: the measured ping only — shown whenever a
                // measurement exists (connected or not), hidden when
                // nothing was ever measured. Never a fake number.
                val pingValue = statsValue.ping
                if (pingValue != null) {
                    Spacer(Modifier.height(8.dp))
                    Surface(
                        color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.10f),
                        shape = RoundedCornerShape(8.dp),
                        border = androidx.compose.foundation.BorderStroke(
                            1.dp,
                            MaterialTheme.colorScheme.primary.copy(alpha = 0.20f),
                        ),
                    ) {
                        Text(
                            text = pingValue,
                            style = MaterialTheme.typography.labelMedium.copy(
                                fontSize = 12.sp,
                                fontWeight = FontWeight.SemiBold,
                            ),
                            color = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                        )
                    }
                }
            }
        }
    }
}

/** One large stat card (download / upload): label + big value.
 * Issue A compaction (2026-12-11): padding 14→10dp, label/value gap
 * 6→4dp, value 18→16sp — still a big readable number, just less air. */
@Composable
private fun StatCard(
    label: String,
    value: String,
    modifier: Modifier = Modifier,
) {
    Card(
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surfaceContainerLowest,
        ),
        shape = RoundedCornerShape(16.dp),
        modifier = modifier,
    ) {
        Column(modifier = Modifier.padding(10.dp)) {
            Text(
                text = label,
                style = MaterialTheme.typography.labelMedium.copy(fontSize = 11.sp),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(Modifier.height(4.dp))
            Text(
                text = value,
                style = MaterialTheme.typography.titleMedium.copy(
                    fontSize = 16.sp,
                    fontWeight = FontWeight.Bold,
                ),
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 1,
            )
        }
    }
}

/**
 * Subscription-expiry banner (2026-12-10): a pretty accent-themed
 * strip shown ONLY when the subscription expires within 3 days.
 * Tap shows the reseller note — Meta never sells directly, so there
 * is no payment / top-up action.
 */
@Composable
private fun ExpiryBanner(
    daysRemaining: Int,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Surface(
        onClick = onClick,
        color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.14f),
        shape = RoundedCornerShape(12.dp),
        border = androidx.compose.foundation.BorderStroke(
            1.dp,
            MaterialTheme.colorScheme.primary.copy(alpha = 0.35f),
        ),
        modifier = modifier
            .fillMaxWidth()
            .testTag("expiryBanner"),
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.Center,
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 10.dp),
        ) {
            Icon(
                imageVector = Icons.Filled.Schedule,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(16.dp),
            )
            Text(
                text = expiryBannerText(daysRemaining),
                style = MaterialTheme.typography.labelLarge.copy(
                    fontSize = 13.sp,
                    fontWeight = FontWeight.SemiBold,
                ),
                color = MaterialTheme.colorScheme.primary,
                modifier = Modifier.padding(start = 8.dp),
            )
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

private const val MSG_RESELLER_RENEW = "برای تمدید اشتراک با فروشندهٔ خود تماس بگیرید"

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
