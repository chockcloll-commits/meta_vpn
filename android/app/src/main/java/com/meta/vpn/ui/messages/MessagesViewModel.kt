package com.meta.vpn.ui.messages

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.content.ContextCompat
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.meta.vpn.data.MetaRepository
import com.meta.vpn.data.NotificationsResult
import com.meta.vpn.data.api.SplashSetting
import com.meta.vpn.di.AppContainer
import com.meta.vpn.push.FcmManager
import com.meta.vpn.ui.BaseViewModel
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/**
 * FCM registration state for the inbox push note (SPEC §2.7.1,
 * §3.6). Inbox polling is the delivery path — push is a bonus, never
 * the only path — so UNKNOWN simply hides the note.
 */
enum class PushStatus {
    UNKNOWN, OK, DENIED, FAILED
}

/** One-shot UI events from the inbox (navigation / browser opens). */
sealed interface MessagesEvent {
    data class OpenUrl(val url: String) : MessagesEvent
    data class GoHomeWithBanner(val item: InboxItem) : MessagesEvent
}

data class MessagesUiState(
    val items: List<InboxItem> = emptyList(),
    val loading: Boolean = false,
    /** Fetch failed AND the list is empty (SPEC §2.7.1 error state). */
    val error: Boolean = false,
    val unreadCount: Int = 0,
    /** Dialog currently open as a modal (null = none). */
    val dialog: InboxItem? = null,
    /** Dialog `update` action with no panel link: hide the action button, show the reseller note. */
    val dialogResellerNote: Boolean = false,
    /** Banner pinned by an inbox tap (shown even after it was marked read). */
    val bannerOverrideId: String? = null,
    val pushStatus: PushStatus = PushStatus.UNKNOWN,
) {
    /** Banner rendered at the top of Home (SPEC §2.7.3). */
    val currentBanner: InboxItem? get() = selectBanner(items, bannerOverrideId)
}

/**
 * Panel access for the inbox. The production implementation wraps
 * [MetaRepository] + [FcmManager]; tests substitute a fake, so the
 * ViewModel logic (optimistic read, dialog queue, banner pinning) is
 * unit-testable without the network.
 */
interface MessagesDataSource {
    suspend fun fetchNotifications(): NotificationsResult
    suspend fun markRead(id: String)
    suspend fun fetchSplash(): SplashSetting
    /** FCM push events (a received/tapped push refreshes the inbox). */
    val fcmEvents: SharedFlow<FcmManager.FcmEvent>
    /** Current push registration status; re-registers when it is not yet OK. */
    suspend fun evaluatePushStatus(): PushStatus
}

class ProductionMessagesDataSource(
    private val repository: MetaRepository,
    private val fcmManager: FcmManager,
    private val context: Context,
) : MessagesDataSource {
    override suspend fun fetchNotifications(): NotificationsResult =
        repository.fetchNotifications()

    override suspend fun markRead(id: String) = repository.markNotificationRead(id)

    override suspend fun fetchSplash(): SplashSetting = repository.fetchSplash()

    override val fcmEvents: SharedFlow<FcmManager.FcmEvent> = fcmManager.events

    override suspend fun evaluatePushStatus(): PushStatus {
        // Android 13+: a denied notification permission means pushes
        // can never arrive — the inbox note says so honestly.
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val granted = ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.POST_NOTIFICATIONS,
            ) == PackageManager.PERMISSION_GRANTED
            if (!granted) return PushStatus.DENIED
        }
        return if (fcmManager.registerTokenIfNeeded()) PushStatus.OK else PushStatus.FAILED
    }
}

/**
 * Messages inbox ViewModel (SPEC §2.7.1–§2.7.3).
 *
 * - Opening the screen always re-fetches (`GET /api/v2/notifications`).
 * - A tap marks THAT item read optimistically (dot + badge clear at
 *   once, reverted if the POST fails — same as `markNotificationRead`
 *   in www/app.js), then by kind: dialog → modal, banner → pin +
 *   go Home, info → nothing more.
 * - The dialog queue shows the newest unread dialog first, one at a
 *   time; dismissing shows the next. The modal must never cover the
 *   tour / forced-update / maintenance screens or the inbox itself —
 *   the host ([DialogOverlayHost]) owns that gate via [dialogAllowed]
 *   and only renders the modal when it is true; this ViewModel only
 *   decides WHICH dialog is next.
 * - The banner tap opens `action_url` WITHOUT marking the banner read
 *   (only dismiss does); dismiss marks it read and the next unread
 *   banner takes its place.
 */
class MessagesViewModel(
    private val dataSource: MessagesDataSource,
) : BaseViewModel() {

    private val _state = MutableStateFlow(MessagesUiState(loading = true))
    val state: StateFlow<MessagesUiState> = _state.asStateFlow()

    private val _events = MutableSharedFlow<MessagesEvent>(extraBufferCapacity = 8)
    val events: SharedFlow<MessagesEvent> = _events.asSharedFlow()

    /**
     * Set by the host ([DialogOverlayHost]): true only while no
     * higher-z overlay (tour / forced update / maintenance) is up and
     * the current route is not the inbox itself. While false the
     * dialog is parked in state (never marked read) and returns when
     * the host flips this back to true.
     */
    var dialogAllowed: Boolean = false
        private set

    init {
        viewModelScope.launch {
            dataSource.fcmEvents.collect { event ->
                when (event) {
                    is FcmManager.FcmEvent.MessageReceived,
                    is FcmManager.FcmEvent.MessageTapped,
                    -> refresh(allowDialog = dialogAllowed)
                    is FcmManager.FcmEvent.TokenRefreshed -> Unit
                }
            }
        }
    }

    /** Called by the host when the dialog gate changes; re-checks the queue when it opens. */
    fun onDialogAllowedChanged(allowed: Boolean) {
        dialogAllowed = allowed
        if (allowed) maybeShowPendingDialog()
    }

    /** Fire-and-forget refresh (error-state retry tap); the state flow re-renders on completion. */
    fun refreshAsync(allowDialog: Boolean = false) {
        viewModelScope.launch { refresh(allowDialog = allowDialog) }
    }

    /**
     * Re-fetches the inbox. Returns false when the fetch failed (the
     * screen then shows the error state, or a toast when stale items
     * are still on screen). Never auto-shows a dialog over the inbox
     * itself — callers pass [allowDialog] = false there.
     */
    suspend fun refresh(allowDialog: Boolean = false): Boolean {
        _state.update { it.copy(loading = it.items.isEmpty(), error = false) }
        return try {
            val result = dataSource.fetchNotifications()
            val items = result.items.map(::normalizeNotification)
            val unread = result.unreadCount ?: items.count { item -> !item.read }
            _state.update {
                it.copy(items = items, loading = false, error = false, unreadCount = unread)
            }
            refreshPushStatusIfNeeded()
            if (allowDialog) maybeShowPendingDialog()
            true
        } catch (_: Exception) {
            _state.update { it.copy(loading = false, error = it.items.isEmpty()) }
            false
        }
    }

    private suspend fun refreshPushStatusIfNeeded() {
        if (_state.value.pushStatus == PushStatus.OK) return
        try {
            _state.update { it.copy(pushStatus = dataSource.evaluatePushStatus()) }
        } catch (_: Exception) {
            // Push status never breaks the inbox.
        }
    }

    /** Push-note «تلاش دوباره»: re-register FCM, then re-render the note from the new status. */
    fun retryPushRegistration() {
        viewModelScope.launch {
            try {
                _state.update { it.copy(pushStatus = dataSource.evaluatePushStatus()) }
            } catch (_: Exception) {
                _state.update { it.copy(pushStatus = PushStatus.FAILED) }
            }
        }
    }

    /** Inbox tap: optimistic mark-read, then the per-kind action. */
    fun onItemTap(item: InboxItem) {
        markReadOptimistic(item.id)
        when (item.kind) {
            NotificationKind.DIALOG -> {
                _state.update { it.copy(dialog = item, dialogResellerNote = false) }
            }
            NotificationKind.BANNER -> {
                _state.update { it.copy(bannerOverrideId = item.id) }
                viewModelScope.launch { _events.emit(MessagesEvent.GoHomeWithBanner(item)) }
            }
            NotificationKind.INFO -> Unit
        }
    }

    /** Shows the newest unread dialog, one at a time; no-op when one is already open. */
    fun maybeShowPendingDialog() {
        _state.update { current ->
            if (current.dialog != null) current
            else {
                val next = newestUnreadDialog(current.items)
                if (next == null) current
                else current.copy(dialog = next, dialogResellerNote = false)
            }
        }
    }

    /** Dismiss (× / «بستن»): mark read + close; the next unread dialog shows, if any. */
    fun dismissDialog() {
        val current = _state.value.dialog ?: return
        markReadOptimistic(current.id)
        _state.update { state ->
            val next = newestUnreadDialog(state.items.filter { it.id != current.id })
            state.copy(dialog = next, dialogResellerNote = false)
        }
    }

    /**
     * Dialog action button (SPEC §2.7.2): `dismiss` closes + marks
     * read; `update` opens the panel's `link_update_app` (fresh splash
     * fetch) — with no link the button hides, the reseller note shows
     * and the dialog stays open; `link` opens `action_url`. Acting on
     * it marks the dialog read.
     */
    fun dialogAction() {
        val item = _state.value.dialog ?: return
        when (item.buttonAction) {
            "update" -> viewModelScope.launch {
                val link = try {
                    dataSource.fetchSplash().linkUpdateApp?.trim().orEmpty()
                } catch (_: Exception) {
                    ""
                }
                if (link.isNotEmpty()) {
                    _events.emit(MessagesEvent.OpenUrl(link))
                    dismissDialog()
                } else {
                    // Never a dead link, never a dead end: keep the
                    // dialog open with the reseller note instead.
                    _state.update { it.copy(dialogResellerNote = true) }
                }
            }
            "link" -> viewModelScope.launch {
                if (item.actionUrl.isNotBlank()) _events.emit(MessagesEvent.OpenUrl(item.actionUrl))
                dismissDialog()
            }
            else -> dismissDialog()
        }
    }

    /** Banner × : mark read + hide; the next unread banner takes its place. */
    fun dismissBanner() {
        val banner = _state.value.currentBanner ?: return
        markReadOptimistic(banner.id)
        _state.update { it.copy(bannerOverrideId = null) }
    }

    /** Banner body / action tap: open `action_url` when set — and do NOT mark the banner read. */
    fun openBannerLink() {
        val banner = _state.value.currentBanner ?: return
        if (banner.actionUrl.isBlank()) return
        viewModelScope.launch { _events.emit(MessagesEvent.OpenUrl(banner.actionUrl)) }
    }

    /**
     * Optimistic mark-read (www/app.js `markNotificationRead`): clear
     * the dot + decrement the badge at once, revert on POST failure.
     * Already-read items are a no-op.
     */
    private fun markReadOptimistic(id: String) {
        if (id.isEmpty()) return
        val before = _state.value
        val target = before.items.firstOrNull { it.id == id } ?: return
        if (target.read) return
        _state.update { state ->
            state.copy(
                items = state.items.map { if (it.id == id) it.copy(read = true) else it },
                unreadCount = (state.unreadCount - 1).coerceAtLeast(0),
            )
        }
        viewModelScope.launch {
            try {
                dataSource.markRead(id)
            } catch (_: Exception) {
                _state.update { state ->
                    state.copy(
                        items = state.items.map { if (it.id == id) it.copy(read = false) else it },
                        unreadCount = state.unreadCount + 1,
                    )
                }
            }
        }
    }
}

class MessagesViewModelFactory(
    private val container: AppContainer,
    private val appContext: Context,
) : ViewModelProvider.Factory {
    @Suppress("UNCHECKED_CAST")
    override fun <T : ViewModel> create(modelClass: Class<T>): T {
        if (modelClass.isAssignableFrom(MessagesViewModel::class.java)) {
            val dataSource = ProductionMessagesDataSource(
                repository = container.repository,
                fcmManager = container.fcmManager,
                context = appContext,
            )
            return MessagesViewModel(dataSource) as T
        }
        throw IllegalArgumentException("Unknown ViewModel class: $modelClass")
    }
}
