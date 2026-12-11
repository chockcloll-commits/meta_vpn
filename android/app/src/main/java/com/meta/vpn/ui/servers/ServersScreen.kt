package com.meta.vpn.ui.servers

import android.content.Intent
import android.net.Uri
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.CloudOff
import androidx.compose.material.icons.filled.Dns
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.FlashOn
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Person
import androidx.compose.material.icons.filled.PowerSettingsNew
import androidx.compose.material.icons.filled.Public
import androidx.compose.material.icons.filled.PushPin
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Speed
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.filled.Verified
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.material3.pulltorefresh.rememberPullToRefreshState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.viewmodel.compose.viewModel
import com.meta.vpn.data.ServerCountry
import com.meta.vpn.data.ServerLeaf
import com.meta.vpn.data.api.AdSlot
import com.meta.vpn.di.AppContainer
import com.meta.vpn.ui.MLogo
import com.meta.vpn.ui.home.HomeViewModel
import com.meta.vpn.ui.tour.TourAnchor
import com.meta.vpn.ui.tour.tourAnchor
import kotlinx.coroutines.delay

/**
 * Servers screen (SPEC §2.4): search, 5 region chips + list refresh,
 * auto-connect card, featured (suggested) server, pinned servers,
 * country groups, per-server real ping, tap-to-connect.
 *
 * The screen is one LazyColumn (keyed items, ~81 servers) — the full
 * list is never composed at once. The header is fixed above the list;
 * the bottom nav comes from the NavHost scaffold. Layout is RTL and
 * the content is capped at 448dp, centred (SPEC §0 / §1.2).
 *
 * Toast: one at a time, top of the screen below the header, dark
 * surface with light text, auto-dismiss after 2200 ms, text + `Meta`
 * label (SPEC §0). It is local to this screen — there is no shared
 * toast system in the scaffold yet.
 */

@Composable
fun ServersRoute(
    container: AppContainer,
    homeViewModel: HomeViewModel,
    onNavigateHome: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val factory = remember(container, homeViewModel) {
        ServersViewModelFactory(container, homeViewModel)
    }
    val viewModel: ServersViewModel = viewModel(factory = factory)
    ServersScreen(viewModel = viewModel, onNavigateHome = onNavigateHome, modifier = modifier)
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ServersScreen(
    viewModel: ServersViewModel,
    onNavigateHome: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val state by viewModel.state.collectAsState()
    var toast by remember { mutableStateOf<String?>(null) }

    LaunchedEffect(viewModel) {
        viewModel.events.collect { event ->
            when (event) {
                is ServersEvent.Toast -> toast = event.message
                ServersEvent.NavigateHome -> onNavigateHome()
            }
        }
    }
    // One toast at a time; a new one replaces the old (timer reset).
    LaunchedEffect(toast) {
        if (toast != null) {
            delay(2_200)
            toast = null
        }
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        ServersHeader(
            pingAllRunning = state.pingAllRunning,
            pingAllDone = state.pingAllDone,
            pingAllTotal = state.pingAllTotal,
            onPingAll = viewModel::pingAll,
            onRefresh = viewModel::refresh,
            modifier = Modifier.fillMaxWidth().widthIn(max = 448.dp),
        )
        Box(
            modifier = Modifier.weight(1f).fillMaxWidth(),
            contentAlignment = Alignment.TopCenter,
        ) {
            when {
                state.isLoading -> LoadingState()
                state.loadError -> LoadErrorState(onRetry = viewModel::retryLoad)
                else -> {
                    val pullState = rememberPullToRefreshState()
                    PullToRefreshBox(
                        isRefreshing = state.isRefreshing,
                        onRefresh = viewModel::refresh,
                        state = pullState,
                        modifier = Modifier.fillMaxHeight().widthIn(max = 448.dp),
                    ) {
                        ServersList(state = state, viewModel = viewModel)
                    }
                }
            }
            // Bug-3 fix: the cached list renders instantly while the
            // background refresh runs — this thin bar says so. (The
            // pull-to-refresh indicator alone only shows during a
            // pull gesture, not during the automatic refresh on open.)
            if (state.isRefreshing) {
                LinearProgressIndicator(
                    modifier = Modifier
                        .align(Alignment.TopCenter)
                        .fillMaxWidth()
                        .widthIn(max = 448.dp),
                )
            }
            if (toast != null) {
                ServersToast(
                    message = toast!!,
                    modifier = Modifier
                        .align(Alignment.TopCenter)
                        .padding(top = 8.dp, start = 20.dp, end = 20.dp),
                )
            }
        }
    }
}

// -- header ------------------------------------------------------------------

/**
 * Fixed 64dp header: M-logo + `Meta` / `سرورها` on the right, and on
 * the LEFT the decorative (non-interactive) person avatar with the
 * two header buttons (ping-all + list refresh) immediately beside
 * it — Arshia 2026-12-11: the buttons used to sit centred in the
 * top bar, far from the avatar. The buttons are the third tour
 * step's target ([TourAnchor.HEADER_BUTTONS] reports its real
 * bounds, so the ring follows the move automatically).
 */
@Composable
private fun ServersHeader(
    pingAllRunning: Boolean,
    pingAllDone: Int,
    pingAllTotal: Int,
    onPingAll: () -> Unit,
    onRefresh: () -> Unit,
    modifier: Modifier = Modifier,
) {
    // www: fixed 64dp header; the servers header carries a soft shadow
    // (Home's carries a hairline border) — a hairline border is the
    // Compose equivalent in both cases.
    Column(modifier = modifier) {
        Row(
            modifier = Modifier.fillMaxWidth().height(64.dp).padding(horizontal = 20.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            MLogo(logoSize = 32.dp, color = MaterialTheme.colorScheme.primary)
            Column(Modifier.padding(start = 8.dp)) {
                Text(
                    text = "Meta",
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.onSurface,
                )
                Text(
                    text = "سرورها",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        // The middle gap is empty now: the spacer pushes the buttons
        // + avatar group to the far left (end in RTL), buttons
        // immediately beside the avatar.
        Spacer(Modifier.weight(1f))
        // Ping-all + refresh. While a ping-all run is in flight the
        // ping button shows a spinner instead of its icon, is
        // disabled (a second tap does nothing), and the live `n/m`
        // count sits under the buttons.
        Column(
            modifier = Modifier.tourAnchor(TourAnchor.HEADER_BUTTONS),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                IconButton(
                    onClick = onPingAll,
                    enabled = !pingAllRunning,
                    modifier = Modifier.size(40.dp),
                ) {
                    if (pingAllRunning) {
                        CircularProgressIndicator(
                            color = MaterialTheme.colorScheme.primary,
                            strokeWidth = 2.dp,
                            modifier = Modifier.size(20.dp),
                        )
                    } else {
                        Icon(
                            imageVector = Icons.Filled.Speed,
                            contentDescription = "پینگ همهٔ سرورها",
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(22.dp),
                        )
                    }
                }
                IconButton(
                    onClick = onRefresh,
                    modifier = Modifier.size(40.dp),
                ) {
                    Icon(
                        imageVector = Icons.Filled.Refresh,
                        contentDescription = "به‌روزرسانی لیست سرورها",
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(22.dp),
                    )
                }
            }
            if (pingAllRunning && pingAllTotal > 0) {
                Text(
                    text = "در حال پینگ… ${faNum(pingAllDone)}/${faNum(pingAllTotal)}",
                    style = MaterialTheme.typography.labelSmall.copy(fontSize = 10.sp),
                    color = MaterialTheme.colorScheme.primary,
                )
            }
        }
        Spacer(Modifier.width(8.dp))
        Box(
            modifier = Modifier
                .size(36.dp)
                .background(MaterialTheme.colorScheme.primary, CircleShape),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                imageVector = Icons.Filled.Person,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onPrimary,
                modifier = Modifier.size(18.dp),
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

// -- list --------------------------------------------------------------------

@Composable
private fun ServersList(state: ServersUiState, viewModel: ServersViewModel) {
    val countriesById = remember(state.countries) { state.countries.associateBy { it.id } }
    val groups = remember(state.countries, state.leaves, state.search, state.region, state.starredIds) {
        visibleGroups(state.countries, state.leaves, state.search, state.region, state.starredIds)
    }
    val suggested = state.suggestedLeaf
    val suggestedCountry = suggested?.let { countriesById[it.countryId] }
    val pinned = state.pinnedLeaves
    // Servers exist but no country group renders under the current
    // filters (web: the empty card replaces the country list).
    val noMatch = state.leaves.isNotEmpty() && groups.isEmpty()

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(start = 20.dp, end = 20.dp, top = 4.dp, bottom = 24.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        item(key = "search", contentType = "search") {
            SearchField(value = state.search, onValueChange = viewModel::setSearch)
        }
        item(key = "chips", contentType = "chips") {
            RegionChipsRow(region = state.region, onRegion = viewModel::setRegion, onRefresh = viewModel::refresh)
        }
        item(key = "autoconnect", contentType = "card") {
            AutoConnectCard(
                smartConnect = state.smartConnect,
                onClick = {
                    if (state.smartConnect != null) viewModel.cancelSmartConnect()
                    else viewModel.smartConnect()
                },
            )
        }
        if (state.adSlot != null) {
            item(key = "ad", contentType = "card") {
                AdSlotCard(slot = state.adSlot)
            }
        }
        item(key = "featured", contentType = "card") {
            FeaturedCard(
                suggested = suggested,
                country = suggestedCountry,
                // The suggested server's measured ping (null = not
                // measured yet: nothing shown, never a fake number).
                pingMs = suggested?.let { state.pings[it.id] },
                onConnect = { suggested?.let { viewModel.connectToServer(it.id) } },
            )
        }
        item(key = "pinned-header", contentType = "section-header") {
            SectionHeader(
                icon = { Icon(Icons.Filled.PushPin, null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(16.dp)) },
                title = "سرورهای سنجاق‌شده",
                end = "${faNum(pinned.size)} نود • دسترسی سریع",
            )
        }
        if (pinned.isEmpty()) {
            item(key = "pinned-empty", contentType = "empty-line") {
                Text(
                    text = "سرور سنجاق‌شده‌ای با این فیلتر نیست",
                    // www: 12sp.
                    style = MaterialTheme.typography.bodyMedium.copy(fontSize = 12.sp),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.fillMaxWidth().padding(vertical = 8.dp),
                )
            }
        } else {
            items(
                items = pinned,
                key = { "pinned-${it.id}" },
                contentType = { "leaf" },
            ) { leaf ->
                ServerRow(
                    leaf = leaf,
                    country = countriesById[leaf.countryId],
                    pingMs = state.pings[leaf.id],
                    isSelected = leaf.id == state.selectedServerId,
                    isConnected = state.isConnected,
                    starred = leaf.id in state.starredIds,
                    onClick = { viewModel.connectToServer(leaf.id) },
                    onStarClick = { viewModel.toggleStar(leaf.id) },
                    // Tour target (SPEC §2.11): the first pinned row
                    // (second tour step).
                    modifier = if (leaf.id == pinned.firstOrNull()?.id) {
                        Modifier.tourAnchor(TourAnchor.SERVERS_ROW)
                    } else {
                        Modifier
                    },
                )
            }
        }
        item(key = "groups-header", contentType = "section-header") {
            Column {
                SectionHeader(
                    icon = { Icon(Icons.Filled.Public, null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(16.dp)) },
                    title = "دسته‌بندی و پوشه کشورها",
                    end = "${faNum(state.countries.size)} کشور • ${faNum(state.leaves.size)} سرور",
                )
                Text(
                    text = "جهت مشاهده نودها لمس کنید",
                    // www: 11sp.
                    style = MaterialTheme.typography.labelSmall.copy(fontSize = 11.sp),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(start = 4.dp, top = 8.dp),
                )
            }
        }
        if (noMatch) {
            item(key = "empty", contentType = "empty-card") {
                EmptyListCard(
                    title = "سروری با این مشخصات یافت نشد",
                    subtitle = "لطفاً نام کشور، شهر یا اختصار دیگری را امتحان کنید.",
                )
            }
        } else {
            groups.forEach { group ->
                item(key = "country-${group.country.id}", contentType = "country") {
                    CountryGroupCard(
                        group = group,
                        open = group.country.id in state.expandedIds,
                        pings = state.pings,
                        selectedServerId = state.selectedServerId,
                        isConnected = state.isConnected,
                        starredIds = state.starredIds,
                        onToggle = { viewModel.toggleCountry(group.country.id) },
                        onServerClick = viewModel::connectToServer,
                        onStarClick = viewModel::toggleStar,
                    )
                }
            }
        }
        if (state.leaves.isEmpty()) {
            item(key = "empty-all", contentType = "empty-card") {
                EmptyListCard(
                    title = "هنوز سروری از سمت متا اضافه نشده است",
                    subtitle = "به‌محض اضافه شدن سرورها، اینجا نمایش داده می‌شوند.",
                )
            }
        }
        item(key = "footer", contentType = "footer") {
            Row(
                modifier = Modifier.fillMaxWidth().padding(top = 4.dp),
                horizontalArrangement = Arrangement.Center,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(
                    imageVector = Icons.Filled.Info,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(14.dp),
                )
                Text(
                    text = "گزارش مشکل سرور یا افزودن به علاقه‌مندی‌ها",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(start = 6.dp),
                )
            }
        }
    }
}

@Composable
private fun SearchField(value: String, onValueChange: (String) -> Unit) {
    // BasicTextField (not Material3 TextField): the M3 field enforces
    // a 56dp minimum height, but the spec field is 44dp — a fixed
    // 44dp M3 field would clip its text vertically.
    BasicTextField(
        value = value,
        onValueChange = onValueChange,
        singleLine = true,
        textStyle = MaterialTheme.typography.bodyMedium.copy(
            color = MaterialTheme.colorScheme.onSurface,
        ),
        cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
        modifier = Modifier
            .fillMaxWidth()
            .height(44.dp)
            .background(
                MaterialTheme.colorScheme.surfaceContainerLow,
                RoundedCornerShape(12.dp),
            )
            .padding(horizontal = 14.dp),
        decorationBox = { innerTextField ->
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(
                    imageVector = Icons.Filled.Search,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(20.dp),
                )
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .padding(start = 10.dp),
                    contentAlignment = Alignment.CenterStart,
                ) {
                    if (value.isEmpty()) {
                        Text(
                            text = "جستجوی کشور یا شهر...",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.6f),
                        )
                    }
                    innerTextField()
                }
            }
        },
    )
}

@Composable
private fun RegionChipsRow(
    region: ServerRegion,
    onRegion: (ServerRegion) -> Unit,
    onRefresh: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .horizontalScroll(rememberScrollState()),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        val chips = listOf(
            ServerRegion.ALL to "همه کشورها",
            ServerRegion.FAVORITES to "محبوب‌ترین‌ها",
            ServerRegion.EUROPE to "اروپا",
            ServerRegion.ASIA to "آسیا و خاورمیانه",
            ServerRegion.AMERICA to "آمریکا",
        )
        for ((key, label) in chips) {
            RegionChip(label = label, selected = region == key, onClick = { onRegion(key) })
        }
        // Refreshes the list (SPEC §2.4.2) — it does NOT ping servers.
        // www: bordered chip, primary semibold 12sp text.
        Surface(
            onClick = onRefresh,
            shape = CircleShape,
            color = MaterialTheme.colorScheme.surfaceContainerLowest,
            contentColor = MaterialTheme.colorScheme.primary,
            border = androidx.compose.foundation.BorderStroke(
                1.dp,
                MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f),
            ),
            modifier = Modifier,
        ) {
            Row(
                modifier = Modifier.padding(horizontal = 14.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(Icons.Filled.Refresh, contentDescription = null, modifier = Modifier.size(16.dp))
                Text(
                    text = "به‌روزرسانی لیست",
                    style = MaterialTheme.typography.labelMedium.copy(
                        fontWeight = androidx.compose.ui.text.font.FontWeight.SemiBold,
                    ),
                    modifier = Modifier.padding(start = 4.dp),
                )
            }
        }
    }
}

@Composable
private fun RegionChip(label: String, selected: Boolean, onClick: () -> Unit) {
    // www .mv-chip-active: SOLID primary bg + onPrimary text + primary
    // border. The old primaryContainer tint looked washed out next to it.
    Surface(
        onClick = onClick,
        shape = CircleShape,
        color = if (selected) {
            MaterialTheme.colorScheme.primary
        } else {
            MaterialTheme.colorScheme.surfaceContainerLowest
        },
        contentColor = if (selected) {
            MaterialTheme.colorScheme.onPrimary
        } else {
            MaterialTheme.colorScheme.onSurface
        },
        border = androidx.compose.foundation.BorderStroke(
            1.dp,
            if (selected) {
                MaterialTheme.colorScheme.primary
            } else {
                MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f)
            },
        ),
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelMedium,
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 6.dp),
        )
    }
}

/**
 * Auto-connect card (SPEC §2.4.3): one compact row. Tap → SMART
 * auto-connect: batches of 5, lowest ping first, first server with a
 * REAL verified connection wins (2026-12-10 — the old instant
 * connect to the suggested server is kept as
 * [ServersViewModel.connectSuggested] for other callers only).
 * While a run is in flight the card shows live progress (which
 * server is being tested) and a tap on it CANCELS the run.
 */
@Composable
private fun AutoConnectCard(
    smartConnect: SmartConnectUiState?,
    onClick: () -> Unit,
) {
    Surface(
        onClick = onClick,
        shape = RoundedCornerShape(16.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLowest,
        shadowElevation = 1.dp,
    ) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(
                modifier = Modifier
                    .size(40.dp)
                    .background(
                        MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.2f),
                        RoundedCornerShape(12.dp),
                    ),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = Icons.Filled.FlashOn,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(20.dp),
                )
            }
            Column(
                modifier = Modifier
                    .weight(1f)
                    .padding(start = 12.dp, end = 8.dp),
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        // www: 14sp semibold (the old bodyMedium was regular weight).
                        text = "اتصال خودکار",
                        style = MaterialTheme.typography.bodyMedium.copy(
                            fontWeight = androidx.compose.ui.text.font.FontWeight.SemiBold,
                        ),
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                    Text(
                        text = "هوشمند",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSecondaryContainer,
                        modifier = Modifier
                            .padding(start = 6.dp)
                            .background(
                                MaterialTheme.colorScheme.secondaryContainer,
                                RoundedCornerShape(10.dp),
                            )
                            .padding(horizontal = 6.dp, vertical = 2.dp),
                    )
                }
                Text(
                    text = smartConnectProgressText(smartConnect),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (smartConnect != null) {
                    CircularProgressIndicator(
                        color = MaterialTheme.colorScheme.primary,
                        strokeWidth = 2.dp,
                        modifier = Modifier.size(16.dp),
                    )
                    Text(
                        text = "لغو",
                        // www: 12sp bold.
                        style = MaterialTheme.typography.labelMedium.copy(
                            fontWeight = androidx.compose.ui.text.font.FontWeight.Bold,
                        ),
                        color = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.padding(start = 8.dp),
                    )
                } else {
                    Text(
                        text = "اتصال فوری",
                        // www: 12sp bold.
                        style = MaterialTheme.typography.labelMedium.copy(
                            fontWeight = androidx.compose.ui.text.font.FontWeight.Bold,
                        ),
                        color = MaterialTheme.colorScheme.primary,
                    )
                    Icon(
                        imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(18.dp),
                    )
                }
            }
        }
    }
}

/** Card subtitle: idle copy, or live smart-connect progress. */
private fun smartConnectProgressText(smartConnect: SmartConnectUiState?): String {
    if (smartConnect == null) return "سریع‌ترین نود، بر اساس اختلالات شبکه"
    return when (smartConnect.phase) {
        SmartConnectPhase.MEASURING -> "در حال سنجش پینگ سرورها…"
        SmartConnectPhase.CONNECTING, SmartConnectPhase.VERIFYING -> {
            val n = faNum(smartConnect.testedInBatch + 1)
            val total = faNum(smartConnect.batchSize)
            "در حال تست $n از $total… ${smartConnect.currentServerName}"
        }
    }
}

/** House ad slot (SPEC §2.7.4) — hidden with zero height when empty. */
@Composable
private fun AdSlotCard(slot: AdSlot) {
    val context = LocalContext.current
    Surface(
        onClick = {
            val link = slot.link
            if (!link.isNullOrBlank()) {
                runCatching {
                    context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(link)))
                }
            }
        },
        shape = RoundedCornerShape(16.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLowest,
    ) {
        Column(Modifier.fillMaxWidth().padding(12.dp)) {
            Text(
                text = "تبلیغات",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            if (!slot.title.isNullOrBlank()) {
                Text(
                    text = slot.title,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier.padding(top = 4.dp),
                )
            }
            if (!slot.text.isNullOrBlank()) {
                Text(
                    text = slot.text,
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(top = 2.dp),
                )
            }
        }
    }
}

/**
 * Featured card: the panel's suggested server. Subtitle is effectively
 * always «پیشنهاد رسمی متا» — the panel never sends a label
 * (SPEC §9.5). No servers → the honest empty state. [pingMs] is the
 * server's measured ping (from [ServersUiState.pings], filled by
 * ping-all / select / smart-connect); null shows nothing.
 */
@Composable
private fun FeaturedCard(
    suggested: ServerLeaf?,
    country: ServerCountry?,
    pingMs: Long?,
    onConnect: () -> Unit,
) {
    Surface(
        shape = RoundedCornerShape(16.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLowest,
        shadowElevation = 1.dp,
    ) {
        if (suggested == null || country == null) {
            Column(Modifier.fillMaxWidth().padding(14.dp)) {
                Text(
                    text = "هنوز سروری اضافه نشده است",
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.onSurface,
                )
                Text(
                    text = "به‌محض اضافه شدن سرورها از سمت متا، اینجا نمایش داده می‌شوند",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(top = 4.dp),
                )
            }
        } else {
            Row(
                modifier = Modifier.fillMaxWidth().padding(14.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Column(Modifier.weight(1f).padding(end = 8.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(
                            imageVector = Icons.Filled.Verified,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(14.dp),
                        )
                        Text(
                            text = "پیشنهادی ویژه Meta",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.padding(start = 4.dp),
                        )
                    }
                    Text(
                        text = featuredTitle(country.name, country.flag, suggested.city),
                        // www: 15sp bold (the old 17sp titleMedium was too big).
                        style = MaterialTheme.typography.titleMedium.copy(
                            fontSize = 15.sp,
                            fontWeight = androidx.compose.ui.text.font.FontWeight.Bold,
                        ),
                        color = MaterialTheme.colorScheme.onSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.padding(top = 4.dp),
                    )
                    Text(
                        text = "پیشنهاد رسمی متا",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(top = 2.dp),
                    )
                    if (pingMs != null) {
                        // Measured ping only — never a fake number.
                        // LTR isolate so «۴۲ms» orders correctly in
                        // RTL text; same 11sp semibold as the rows.
                        Text(
                            text = "\u2066${faNum(pingMs)}ms\u2069",
                            style = MaterialTheme.typography.labelSmall.copy(
                                fontSize = 11.sp,
                                fontWeight = androidx.compose.ui.text.font.FontWeight.SemiBold,
                            ),
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(top = 2.dp),
                        )
                    }
                }
                Button(
                    onClick = onConnect,
                    shape = RoundedCornerShape(12.dp),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = MaterialTheme.colorScheme.primaryContainer,
                        contentColor = Color.White,
                    ),
                    contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp),
                ) {
                    Icon(
                        imageVector = Icons.Filled.PowerSettingsNew,
                        contentDescription = null,
                        modifier = Modifier.size(16.dp),
                    )
                    Text(
                        text = "اتصال",
                        style = MaterialTheme.typography.labelMedium,
                        modifier = Modifier.padding(start = 6.dp),
                    )
                }
            }
        }
    }
}

@Composable
private fun SectionHeader(
    icon: @Composable () -> Unit,
    title: String,
    end: String,
) {
    Row(
        modifier = Modifier.fillMaxWidth().padding(start = 4.dp, end = 4.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            icon()
            Text(
                text = title,
                // www: 13sp semibold.
                style = MaterialTheme.typography.bodyMedium.copy(
                    fontSize = 13.sp,
                    fontWeight = androidx.compose.ui.text.font.FontWeight.SemiBold,
                ),
                color = MaterialTheme.colorScheme.onSurface,
                modifier = Modifier.padding(start = 6.dp),
            )
        }
        Text(
            text = end,
            // www: 11sp.
            style = MaterialTheme.typography.labelSmall.copy(fontSize = 11.sp),
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

/** One server row (SPEC §2.4): tap anywhere except the star connects. */
@Composable
private fun ServerRow(
    leaf: ServerLeaf,
    country: ServerCountry?,
    pingMs: Long?,
    isSelected: Boolean,
    isConnected: Boolean,
    starred: Boolean,
    onClick: () -> Unit,
    onStarClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = MaterialTheme.colorScheme
    Surface(
        onClick = onClick,
        shape = RoundedCornerShape(12.dp),
        // www: selected row is #eaf7f0 (light) / #172421 (dark) — the
        // surfaceContainerLow token — with a 40% primary border.
        color = if (isSelected) colors.surfaceContainerLow else colors.surfaceContainerLowest,
        border = androidx.compose.foundation.BorderStroke(
            1.dp,
            if (isSelected) colors.primary.copy(alpha = 0.4f) else colors.outlineVariant.copy(alpha = 0.5f),
        ),
        modifier = modifier.fillMaxWidth(),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Row(
                modifier = Modifier.weight(1f),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(
                    modifier = Modifier
                        .size(40.dp)
                        .background(colors.surfaceContainer, RoundedCornerShape(12.dp)),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(text = country?.flag ?: "🌐", fontSize = 18.sp)
                }
                Column(
                    modifier = Modifier
                        .weight(1f)
                        .padding(start = 12.dp),
                ) {
                    Text(
                        text = leaf.city,
                        // www: 14sp semibold.
                        style = MaterialTheme.typography.bodyMedium.copy(
                            fontWeight = androidx.compose.ui.text.font.FontWeight.SemiBold,
                        ),
                        color = colors.onSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    // Subtitle is the country; load/tag render only
                    // when the panel sends them — it never does
                    // (SPEC §9.4), so nothing else is shown here.
                    Text(
                        text = country?.name.orEmpty(),
                        // www: 11sp.
                        style = MaterialTheme.typography.labelSmall.copy(fontSize = 11.sp),
                        color = colors.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (isSelected && isConnected) {
                    Text(
                        text = "متصل",
                        // www: 11sp semibold.
                        style = MaterialTheme.typography.labelSmall.copy(
                            fontSize = 11.sp,
                            fontWeight = androidx.compose.ui.text.font.FontWeight.SemiBold,
                        ),
                        color = colors.primary,
                        modifier = Modifier.padding(end = 8.dp),
                    )
                }
                if (pingMs != null) {
                    // Measured ping only — never a fake number. LTR
                    // isolate so «۴۲ms» orders correctly in RTL text.
                    // www: 11sp semibold.
                    Text(
                        text = "\u2066${faNum(pingMs)}ms\u2069",
                        style = MaterialTheme.typography.labelSmall.copy(
                            fontSize = 11.sp,
                            fontWeight = androidx.compose.ui.text.font.FontWeight.SemiBold,
                        ),
                        color = colors.onSurfaceVariant,
                        modifier = Modifier.padding(end = 8.dp),
                    )
                }
                IconButton(onClick = onStarClick, modifier = Modifier.size(32.dp)) {
                    Icon(
                        imageVector = Icons.Filled.Star,
                        contentDescription = if (starred) "حذف از علاقه‌مندی‌ها" else "افزودن به علاقه‌مندی‌ها",
                        tint = if (starred) Color(0xFFD99B26) else colors.outlineVariant,
                        modifier = Modifier.size(18.dp),
                    )
                }
            }
        }
    }
}

@Composable
private fun CountryGroupCard(
    group: VisibleCountryGroup,
    open: Boolean,
    pings: Map<String, Long>,
    selectedServerId: String?,
    isConnected: Boolean,
    starredIds: Set<String>,
    onToggle: () -> Unit,
    onServerClick: (String) -> Unit,
    onStarClick: (String) -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val chevronRotation by animateFloatAsState(
        targetValue = if (open) 180f else 0f,
        label = "country-chevron",
    )
    Surface(
        shape = RoundedCornerShape(16.dp),
        color = colors.surfaceContainerLowest,
        // www: country cards carry a hairline border.
        border = androidx.compose.foundation.BorderStroke(
            1.dp,
            colors.outlineVariant.copy(alpha = 0.5f),
        ),
    ) {
        Column {
            // FUNCTIONAL FIX: the whole header row toggles the group
            // (www: the header is one big button; SPEC §2.4.7). The old
            // code only toggled on the 24dp chevron — most taps on the
            // header did nothing.
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable(onClick = onToggle)
                    .padding(14.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(
                    modifier = Modifier
                        .size(40.dp)
                        .background(colors.surfaceContainer, RoundedCornerShape(12.dp)),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(text = group.country.flag, fontSize = 18.sp)
                }
                Column(
                    modifier = Modifier
                        .weight(1f)
                        .padding(start = 12.dp),
                ) {
                    Text(
                        text = group.country.name,
                        // www: 14sp semibold.
                        style = MaterialTheme.typography.bodyMedium.copy(
                            fontWeight = androidx.compose.ui.text.font.FontWeight.SemiBold,
                        ),
                        color = colors.onSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        text = "${faNum(group.totalCount)} سرور",
                        // www: 11sp.
                        style = MaterialTheme.typography.labelSmall.copy(fontSize = 11.sp),
                        color = colors.onSurfaceVariant,
                    )
                }
                Icon(
                    imageVector = Icons.Filled.ExpandMore,
                    contentDescription = null,
                    tint = colors.onSurfaceVariant,
                    modifier = Modifier.size(20.dp).rotate(chevronRotation),
                )
            }
            if (open) {
                Column(
                    modifier = Modifier.padding(start = 12.dp, end = 12.dp, bottom = 12.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    if (group.visibleLeaves.isEmpty()) {
                        Text(
                            text = "سروری با این مشخصات یافت نشد",
                            style = MaterialTheme.typography.labelMedium,
                            color = colors.onSurfaceVariant,
                            textAlign = TextAlign.Center,
                            modifier = Modifier.fillMaxWidth().padding(vertical = 12.dp),
                        )
                    } else {
                        for (leaf in group.visibleLeaves) {
                            ServerRow(
                                leaf = leaf,
                                country = group.country,
                                pingMs = pings[leaf.id],
                                isSelected = leaf.id == selectedServerId,
                                isConnected = isConnected,
                                starred = leaf.id in starredIds,
                                onClick = { onServerClick(leaf.id) },
                                onStarClick = { onStarClick(leaf.id) },
                            )
                        }
                    }
                }
            }
        }
    }
}

// -- states ------------------------------------------------------------------

@Composable
private fun LoadingState() {
    Box(
        modifier = Modifier.fillMaxSize().widthIn(max = 448.dp),
        contentAlignment = Alignment.Center,
    ) {
        CircularProgressIndicator(color = MaterialTheme.colorScheme.primary)
    }
}

@Composable
private fun LoadErrorState(onRetry: () -> Unit) {
    Box(
        modifier = Modifier.fillMaxSize().widthIn(max = 448.dp),
        contentAlignment = Alignment.Center,
    ) {
        Column(
            modifier = Modifier.padding(24.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Box(
                modifier = Modifier
                    .size(64.dp)
                    .background(MaterialTheme.colorScheme.surfaceContainer, CircleShape),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = Icons.Filled.CloudOff,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(32.dp),
                )
            }
            Spacer(Modifier.height(16.dp))
            Text(
                text = "به سرور متصل نشد؛ اینترنت را بررسی کنید",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurface,
                textAlign = TextAlign.Center,
            )
            Spacer(Modifier.height(16.dp))
            Button(onClick = onRetry) {
                Text(text = "تلاش دوباره")
            }
        }
    }
}

@Composable
private fun EmptyListCard(title: String, subtitle: String) {
    Surface(
        shape = RoundedCornerShape(16.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLowest,
    ) {
        Column(
            modifier = Modifier.fillMaxWidth().padding(24.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Icon(
                imageVector = Icons.Filled.Dns,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(32.dp),
            )
            Text(
                text = title,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurface,
                textAlign = TextAlign.Center,
                modifier = Modifier.padding(top = 8.dp),
            )
            Text(
                text = subtitle,
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
                modifier = Modifier.padding(top = 4.dp),
            )
        }
    }
}

/** Top toast (SPEC §0): dark surface, light text, `Meta` label. */
@Composable
private fun ServersToast(message: String, modifier: Modifier = Modifier) {
    Surface(
        color = MaterialTheme.colorScheme.inverseSurface,
        contentColor = MaterialTheme.colorScheme.inverseOnSurface,
        shape = RoundedCornerShape(12.dp),
        shadowElevation = 4.dp,
        modifier = modifier,
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = message,
                style = MaterialTheme.typography.bodyMedium,
                modifier = Modifier.weight(1f, fill = false),
            )
            Text(
                text = "Meta",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.inversePrimary,
                modifier = Modifier.padding(start = 12.dp),
            )
        }
    }
}
