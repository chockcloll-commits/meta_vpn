package com.meta.vpn.ui.messages

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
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
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowBack
import androidx.compose.material.icons.filled.Campaign
import androidx.compose.material.icons.filled.Chat
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.CloudOff
import androidx.compose.material.icons.filled.HourglassTop
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.delay

/**
 * Messages inbox («پیام‌های روز», SPEC §2.7.1) + the dialog-message
 * modal (§2.7.2) + the Home banner (§2.7.3).
 *
 * The inbox is a bottom-nav tab (scaffold `Routes.MESSAGES`); its
 * header back button goes to Settings, per SPEC §2.7.1. The dialog
 * modal is an overlay (z 110) — see [DialogOverlayHost] in
 * MessagesGraph.kt for the host-side gate (never over the tour /
 * forced-update / maintenance screens, never over the inbox itself).
 *
 * Home banner import path for the Home agent:
 * `com.meta.vpn.ui.messages.HomeBanner` — drop
 * `HomeBanner(messagesViewModel)` at the top of Home; it renders
 * nothing (zero height) when no banner is active. The stateless
 * [HomeBannerCard] takes an [InboxItem] + callbacks instead.
 */

// -- Inbox screen ---------------------------------------------------------

/**
 * @param onBack navigate to Settings (header back button).
 * @param onNavigateHome navigate to Home (banner tap in the inbox).
 * @param onInboxRefreshed called after a successful refresh so the
 *   coordinator can sync the bottom-nav unread badge
 *   (`AppViewModel.refreshNotifications()`).
 */
@Composable
fun MessagesScreen(
    viewModel: MessagesViewModel,
    onBack: () -> Unit,
    onNavigateHome: () -> Unit,
    onInboxRefreshed: () -> Unit = {},
    modifier: Modifier = Modifier,
) {
    val uiState by viewModel.state.collectAsState()
    val uriHandler = LocalUriHandler.current
    var toast by remember { mutableStateOf<String?>(null) }

    LaunchedEffect(Unit) {
        // Opening the screen always re-fetches. A failed fetch with a
        // stale list keeps the list + shows the retry toast (SPEC §2.7.1);
        // a failed fetch with an empty list shows the error state.
        val ok = viewModel.refresh(allowDialog = false)
        if (ok) {
            onInboxRefreshed()
        } else if (viewModel.state.value.items.isNotEmpty()) {
            toast = "دریافت پیام‌ها ممکن نشد؛ دوباره تلاش کنید"
        }
    }

    LaunchedEffect(viewModel) {
        viewModel.events.collect { event ->
            when (event) {
                is MessagesEvent.OpenUrl -> uriHandler.openUri(event.url)
                is MessagesEvent.GoHomeWithBanner -> onNavigateHome()
            }
        }
    }

    // One toast at a time, auto-dismiss after 2200 ms (SPEC §0).
    LaunchedEffect(toast) {
        if (toast != null) {
            delay(2_200)
            toast = null
        }
    }

    Box(modifier = modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .widthIn(max = 448.dp),
        ) {
            MessagesHeader(onBack = onBack)
            Box(modifier = Modifier.weight(1f)) {
                when {
                    uiState.loading && uiState.items.isEmpty() -> MessagesLoading()
                    uiState.error && uiState.items.isEmpty() -> MessagesError(
                        onRetry = { viewModel.refreshAsync() },
                    )
                    // Empty inbox: the FCM push note still belongs here —
                    // it used to be reachable only when messages existed.
                    uiState.items.isEmpty() -> MessagesEmptyWithPushNote(
                        pushStatus = uiState.pushStatus,
                        onRetryPush = { viewModel.retryPushRegistration() },
                    )
                    else -> MessagesList(
                        items = uiState.items,
                        pushStatus = uiState.pushStatus,
                        onRetryPush = { viewModel.retryPushRegistration() },
                        onItemTap = { viewModel.onItemTap(it) },
                    )
                }
            }
        }
        // Toast: top of screen below the header, dark surface + light text.
        toast?.let { message ->
            Surface(
                modifier = Modifier
                    .padding(top = 72.dp, start = 20.dp, end = 20.dp)
                    .fillMaxWidth(),
                color = MaterialTheme.colorScheme.inverseSurface,
                shape = RoundedCornerShape(10.dp),
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = message,
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.inverseOnSurface,
                        modifier = Modifier.weight(1f),
                    )
                    Spacer(Modifier.width(12.dp))
                    Text(
                        text = "Meta",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.inverseOnSurface.copy(alpha = 0.7f),
                    )
                }
            }
        }
    }
}

/**
 * Header (SPEC §2.7.1): back button at the start, M mark + `Meta` +
 * subtitle `پیام‌های روز` centred, a 40dp spacer at the end — the same
 * centred sub-header shape as the other sub-screens (SubHeader).
 */
@Composable
private fun MessagesHeader(onBack: () -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .height(64.dp)
            .padding(horizontal = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        IconButton(onClick = onBack, modifier = Modifier.size(40.dp)) {
            Icon(
                imageVector = Icons.Filled.ArrowBack,
                contentDescription = "بازگشت به تنظیمات",
                tint = MaterialTheme.colorScheme.onSurface,
            )
        }
        Spacer(Modifier.weight(1f))
        com.meta.vpn.ui.MLogo(
            logoSize = 32.dp,
            color = MaterialTheme.colorScheme.primary,
        )
        Spacer(Modifier.width(8.dp))
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            modifier = Modifier.weight(1f, fill = false),
        ) {
            Text(
                text = "Meta",
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = "پیام‌های روز",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        Spacer(Modifier.weight(1f))
        Spacer(Modifier.size(40.dp))
    }
}

@Composable
private fun MessagesList(
    items: List<InboxItem>,
    pushStatus: PushStatus,
    onRetryPush: () -> Unit,
    onItemTap: (InboxItem) -> Unit,
    modifier: Modifier = Modifier,
) {
    LazyColumn(
        modifier = modifier
            .fillMaxSize()
            .padding(horizontal = 20.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        if (pushStatus == PushStatus.DENIED || pushStatus == PushStatus.FAILED) {
            item(key = "push-note") {
                PushNoteCard(status = pushStatus, onRetry = onRetryPush)
            }
        }
        items(items, key = { it.id.ifEmpty { "item-${it.hashCode()}" } }) { item ->
            MessageCard(item = item, onClick = { onItemTap(item) })
        }
        item { Spacer(Modifier.height(8.dp)) }
    }
}

@Composable
private fun PushNoteCard(
    status: PushStatus,
    onRetry: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Surface(
        modifier = modifier.fillMaxWidth(),
        color = MaterialTheme.colorScheme.surfaceContainerLowest,
        shape = RoundedCornerShape(12.dp),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
    ) {
        Column(modifier = Modifier.padding(14.dp)) {
            Text(
                text = if (status == PushStatus.DENIED) {
                    "اعلان‌های فوری خاموش است — دسترسی اعلان را در تنظیمات گوشی فعال کنید؛ پیام‌ها با باز کردن برنامه به‌روز می‌شوند."
                } else {
                    "ثبت اعلان‌های فوری ناموفق بود؛ پیام‌ها با باز کردن برنامه به‌روز می‌شوند."
                },
                style = MaterialTheme.typography.bodyMedium.copy(lineHeight = 24.sp),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(Modifier.height(8.dp))
            TextButton(onClick = onRetry) {
                Text(
                    text = "تلاش دوباره",
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.primary,
                )
            }
        }
    }
}

@Composable
private fun MessageCard(item: InboxItem, onClick: () -> Unit) {
    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .clickable(onClick = onClick),
        color = MaterialTheme.colorScheme.surfaceContainerLowest,
        shape = RoundedCornerShape(16.dp),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
    ) {
        Column(modifier = Modifier.padding(14.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (!item.read) {
                    Box(
                        modifier = Modifier
                            .size(8.dp)
                            .background(
                                MaterialTheme.colorScheme.primaryContainer,
                                CircleShape,
                            ),
                    )
                    Spacer(Modifier.width(8.dp))
                }
                Text(
                    text = item.title,
                    style = MaterialTheme.typography.titleMedium.copy(fontSize = 14.sp),
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                Spacer(Modifier.width(8.dp))
                // Kind badge: پیام / دیالوگ / بنر.
                Surface(
                    color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.15f),
                    shape = RoundedCornerShape(50),
                ) {
                    Text(
                        text = item.kind.labelFa(),
                        style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
                        color = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                    )
                }
                if (item.dateText.isNotBlank()) {
                    Spacer(Modifier.width(8.dp))
                    CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
                        Text(
                            text = item.dateText,
                            style = MaterialTheme.typography.labelMedium.copy(fontSize = 11.sp),
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
            if (item.body.isNotBlank()) {
                Spacer(Modifier.height(8.dp))
                Text(
                    text = item.body,
                    style = MaterialTheme.typography.bodyMedium.copy(
                        fontSize = 13.sp,
                        lineHeight = 24.sp,
                    ),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            val actionLine = when (item.kind) {
                NotificationKind.DIALOG -> item.buttonText.trim()
                NotificationKind.BANNER -> item.actionLabel.trim()
                NotificationKind.INFO -> ""
            }
            if (actionLine.isNotEmpty()) {
                Spacer(Modifier.height(8.dp))
                Text(
                    text = actionLine,
                    style = MaterialTheme.typography.labelLarge.copy(fontSize = 12.sp),
                    color = MaterialTheme.colorScheme.primary,
                )
            }
        }
    }
}

@Composable
private fun MessagesLoading() {
    CenteredState(
        icon = Icons.Filled.HourglassTop,
        title = "در حال دریافت پیام‌ها…",
        subtitle = null,
    )
}

@Composable
private fun MessagesEmpty() {
    CenteredState(
        icon = Icons.Filled.Campaign,
        title = "هنوز پیامی نرسیده است",
        subtitle = "پیام‌های سرور متا اینجا نمایش داده می‌شوند",
    )
}

/** Empty inbox with the FCM push note above it (SPEC §2.7.1). */
@Composable
private fun MessagesEmptyWithPushNote(
    pushStatus: PushStatus,
    onRetryPush: () -> Unit,
) {
    if (pushStatus != PushStatus.DENIED && pushStatus != PushStatus.FAILED) {
        MessagesEmpty()
        return
    }
    Column(modifier = Modifier.fillMaxSize()) {
        PushNoteCard(
            status = pushStatus,
            onRetry = onRetryPush,
            modifier = Modifier.padding(start = 20.dp, end = 20.dp, top = 12.dp),
        )
        Box(modifier = Modifier.weight(1f)) { MessagesEmpty() }
    }
}

@Composable
private fun MessagesError(onRetry: () -> Unit) {
    // The whole error state is the retry target (SPEC §2.7.1).
    Box(
        modifier = Modifier
            .fillMaxSize()
            .clickable(onClick = onRetry),
        contentAlignment = Alignment.Center,
    ) {
        CenteredState(
            icon = Icons.Filled.CloudOff,
            title = "دریافت پیام‌ها ممکن نشد",
            subtitle = "برای تلاش دوباره ضربه بزنید",
        )
    }
}

@Composable
private fun CenteredState(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    title: String,
    subtitle: String?,
) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(24.dp),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Surface(
            modifier = Modifier.size(64.dp),
            shape = CircleShape,
            color = MaterialTheme.colorScheme.surfaceContainer,
        ) {
            Box(contentAlignment = Alignment.Center) {
                Icon(
                    imageVector = icon,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(32.dp),
                )
            }
        }
        Spacer(Modifier.height(16.dp))
        Text(
            text = title,
            style = MaterialTheme.typography.titleMedium.copy(fontSize = 14.sp),
            color = MaterialTheme.colorScheme.onSurface,
            textAlign = TextAlign.Center,
        )
        if (subtitle != null) {
            Spacer(Modifier.height(8.dp))
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodyMedium.copy(fontSize = 12.sp),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
            )
        }
    }
}

// -- Dialog-message modal (§2.7.2) ----------------------------------------

/**
 * Full-screen dialog modal (z 110): × close, `chat` icon in an 80dp
 * accent-container 20% circle, title (fallback «پیام سرور»), body,
 * action button (text = `button_text`, fallback «باشه»), reseller
 * note (hidden by default — shown instead of the action button when
 * an `update` action has no panel link), «بستن» below.
 */
@Composable
fun DialogMessageDialog(
    item: InboxItem,
    showResellerNote: Boolean,
    onDismiss: () -> Unit,
    onAction: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Surface(
        modifier = modifier.fillMaxSize(),
        color = MaterialTheme.colorScheme.background,
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(24.dp),
            contentAlignment = Alignment.Center,
        ) {
            IconButton(
                onClick = onDismiss,
                modifier = Modifier
                    .align(Alignment.TopStart)
                    .size(40.dp),
            ) {
                Icon(
                    imageVector = Icons.Filled.Close,
                    contentDescription = "بستن",
                    tint = MaterialTheme.colorScheme.onSurface,
                )
            }
            Column(
                modifier = Modifier.widthIn(max = 320.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Surface(
                    modifier = Modifier.size(80.dp),
                    shape = CircleShape,
                    color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.2f),
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Icon(
                            imageVector = Icons.Filled.Chat,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(36.dp),
                        )
                    }
                }
                Spacer(Modifier.height(20.dp))
                Text(
                    text = item.title,
                    style = MaterialTheme.typography.headlineMedium.copy(fontSize = 20.sp),
                    color = MaterialTheme.colorScheme.onSurface,
                    textAlign = TextAlign.Center,
                )
                if (item.body.isNotBlank()) {
                    Spacer(Modifier.height(12.dp))
                    Text(
                        text = item.body,
                        style = MaterialTheme.typography.bodyMedium.copy(
                            fontSize = 14.sp,
                            lineHeight = 28.sp,
                        ),
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        textAlign = TextAlign.Center,
                    )
                }
                Spacer(Modifier.height(24.dp))
                if (showResellerNote) {
                    Text(
                        text = "نسخهٔ جدید را از نمایندهٔ فروش خود دریافت کنید.",
                        style = MaterialTheme.typography.bodyMedium.copy(fontSize = 13.sp),
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        textAlign = TextAlign.Center,
                    )
                } else {
                    Button(
                        onClick = onAction,
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(48.dp),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = MaterialTheme.colorScheme.primary,
                            contentColor = MaterialTheme.colorScheme.onPrimary,
                        ),
                        shape = RoundedCornerShape(10.dp),
                    ) {
                        Text(
                            text = item.buttonText.trim().ifEmpty { "باشه" },
                            style = MaterialTheme.typography.labelLarge.copy(fontSize = 15.sp),
                        )
                    }
                }
                Spacer(Modifier.height(8.dp))
                TextButton(onClick = onDismiss) {
                    Text(
                        text = "بستن",
                        style = MaterialTheme.typography.labelLarge.copy(fontSize = 13.sp),
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
    }
}

// -- Home banner (§2.7.3) ---------------------------------------------------

/**
 * Stateful Home banner: reads the newest unread (or inbox-pinned)
 * banner from [viewModel] and renders it at the top of Home. Renders
 * nothing — zero height — when no banner is active (SPEC §2.3 item 1).
 *
 * Import for the Home agent: `com.meta.vpn.ui.messages.HomeBanner`.
 */
@Composable
fun HomeBanner(
    viewModel: MessagesViewModel,
    modifier: Modifier = Modifier,
) {
    val uiState by viewModel.state.collectAsState()
    val banner = uiState.currentBanner ?: return
    HomeBannerCard(
        item = banner,
        onDismiss = { viewModel.dismissBanner() },
        onBodyClick = { viewModel.openBannerLink() },
        modifier = modifier,
    )
}

/**
 * Stateless banner card: accent-container 15% tint, `campaign` icon,
 * title + body + optional action label, × dismiss. Tapping the body /
 * action opens `action_url` and does NOT mark the banner read (only
 * dismiss does).
 */
@Composable
fun HomeBannerCard(
    item: InboxItem,
    onDismiss: () -> Unit,
    onBodyClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Surface(
        modifier = modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .clickable(onClick = onBodyClick),
        color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.15f),
        shape = RoundedCornerShape(12.dp),
    ) {
        Row(
            modifier = Modifier.padding(12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Surface(
                modifier = Modifier.size(40.dp),
                shape = RoundedCornerShape(10.dp),
                color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.25f),
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Icon(
                        imageVector = Icons.Filled.Campaign,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(24.dp),
                    )
                }
            }
            Spacer(Modifier.width(12.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = item.title,
                    style = MaterialTheme.typography.titleMedium.copy(fontSize = 14.sp),
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                if (item.body.isNotBlank()) {
                    Spacer(Modifier.height(2.dp))
                    Text(
                        text = item.body,
                        style = MaterialTheme.typography.bodyMedium.copy(
                            fontSize = 12.sp,
                            lineHeight = 24.sp,
                        ),
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                if (item.actionLabel.trim().isNotEmpty()) {
                    Spacer(Modifier.height(4.dp))
                    Text(
                        text = item.actionLabel.trim(),
                        style = MaterialTheme.typography.labelLarge.copy(fontSize = 12.sp),
                        color = MaterialTheme.colorScheme.primary,
                    )
                }
            }
            IconButton(onClick = onDismiss, modifier = Modifier.size(40.dp)) {
                Icon(
                    imageVector = Icons.Filled.Close,
                    contentDescription = "بستن بنر",
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}
