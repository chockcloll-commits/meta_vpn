package com.meta.vpn.ui.profile

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.meta.vpn.data.ApiException
import com.meta.vpn.data.api.AuthUser
import com.meta.vpn.di.AppContainer
import com.meta.vpn.ui.AppViewModel
import com.meta.vpn.ui.BaseViewModel
import com.meta.vpn.ui.settings.ToastState
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

/**
 * Profile ViewModel (SPEC §2.6 + §2.3.4).
 *
 * - Profile comes from the panel (`GET /auth/user` on entering the
 *   screen); the tunnel's live `remainingGb` recomputes `used_gb`
 *   while connected (metered plans only).
 * - The selected server's country name is resolved from the real
 *   server list via the last-connected server id; `—` when unknown.
 * - Redeem posts to the real `POST /off-code-check` (one call validates
 *   AND applies) and updates the profile from the response `auth_user`.
 * - Logout is the real logout: `POST /auth/logout` (best effort) →
 *   clear token + identity + FCM registration → Login.
 */
class ProfileViewModel(
    private val container: AppContainer,
    private val appViewModel: AppViewModel,
) : BaseViewModel() {

    private val prefs = container.preferencesStore
    private val repository = container.repository

    private val _profile = MutableStateFlow<AuthUser?>(null)
    val profile: StateFlow<AuthUser?> = _profile.asStateFlow()

    val identity: StateFlow<String?> = prefs.identity
        .stateIn(viewModelScope, SharingStarted.Eagerly, null)
    val loggedIn: StateFlow<Boolean> = appViewModel.loggedIn

    private val _selectedCountry = MutableStateFlow<String?>(null)
    val selectedCountry: StateFlow<String?> = _selectedCountry.asStateFlow()

    private val _redeemCode = MutableStateFlow("")
    val redeemCode: StateFlow<String> = _redeemCode.asStateFlow()

    private val _redeemSubmitting = MutableStateFlow(false)
    val redeemSubmitting: StateFlow<Boolean> = _redeemSubmitting.asStateFlow()

    // -- Invite friends («دعوت دوستان») ------------------------------------
    // inviteEnabled stays null until GET /api/v2/settings answers:
    // the UI hides the section entirely while it is null (never
    // flashes it) and only shows it when the panel says enabled.
    private val _inviteEnabled = MutableStateFlow<Boolean?>(null)
    val inviteEnabled: StateFlow<Boolean?> = _inviteEnabled.asStateFlow()

    private val _inviteRewardGb = MutableStateFlow(0.0)
    val inviteRewardGb: StateFlow<Double> = _inviteRewardGb.asStateFlow()

    private val _myInviteCode = MutableStateFlow<String?>(null)
    val myInviteCode: StateFlow<String?> = _myInviteCode.asStateFlow()

    private val _inviteCodeLoading = MutableStateFlow(false)
    val inviteCodeLoading: StateFlow<Boolean> = _inviteCodeLoading.asStateFlow()

    private val _inviteRedeemCode = MutableStateFlow("")
    val inviteRedeemCode: StateFlow<String> = _inviteRedeemCode.asStateFlow()

    private val _inviteRedeemSubmitting = MutableStateFlow(false)
    val inviteRedeemSubmitting: StateFlow<Boolean> = _inviteRedeemSubmitting.asStateFlow()

    val toast = ToastState(viewModelScope)

    private val _logoutEvent = MutableSharedFlow<Unit>(extraBufferCapacity = 1)
    val logoutEvent = _logoutEvent.asSharedFlow()

    init {
        refresh()
        loadInvite()
        viewModelScope.launch {
            // Live usage: the tunnel reports remainingGb every tick while
            // connected; recompute used_gb from it (SPEC §2.3.4).
            container.tunnelBridge.status.collect { status ->
                val current = _profile.value ?: return@collect
                val updated = withLiveRemaining(current, status.remainingGb)
                if (updated != current) _profile.value = updated
            }
        }
    }

    /** Re-reads the profile + resolves the selected server's country. */
    fun refresh() {
        viewModelScope.launch {
            _profile.value = appViewModel.profile.value ?: runCatching {
                repository.validateSession()
            }.getOrNull()
            _selectedCountry.value = resolveSelectedCountry()
        }
    }

    private suspend fun resolveSelectedCountry(): String? {
        val lastId = prefs.lastServerId.first() ?: return null
        return try {
            val list = repository.fetchServers()
            val leaf = list.leaves.firstOrNull { it.id == lastId } ?: return null
            list.countries.firstOrNull { it.id == leaf.countryId }?.name
        } catch (_: Exception) {
            null
        }
    }

    fun setRedeemCode(code: String) {
        _redeemCode.value = code
    }

    /** Gift-code redeem (SPEC §2.6): empty → toast; errors by status. */
    fun redeem() {
        val code = _redeemCode.value.trim()
        if (code.isEmpty()) {
            toast.show("اول کد هدیه را وارد کنید")
            return
        }
        if (_redeemSubmitting.value) return
        viewModelScope.launch {
            _redeemSubmitting.value = true
            try {
                val response = repository.redeem(code)
                response.authUser?.let {
                    _profile.value = it
                    appViewModel.setProfile(it)
                }
                _redeemCode.value = ""
                toast.show(response.message?.takeIf { it.isNotBlank() } ?: "کد هدیه با موفقیت اعمال شد")
            } catch (e: ApiException) {
                toast.show(redeemErrorMessage(e.status, e.code))
            } catch (_: Exception) {
                toast.show("ثبت کد ناموفق بود")
            } finally {
                _redeemSubmitting.value = false
            }
        }
    }

    // -- Invite friends ------------------------------------------------------
    /**
     * Loads the invite settings when Profile opens, then the caller's
     * own code when invites are enabled. A settings failure leaves
     * inviteEnabled null → the section stays hidden (never faked).
     * A code failure leaves the code null → «در حال دریافت…» / retry,
     * never a fabricated code.
     */
    fun loadInvite() {
        viewModelScope.launch {
            val settings = runCatching { repository.fetchInviteSettings() }.getOrNull()
                ?: return@launch
            _inviteEnabled.value = settings.enabled
            _inviteRewardGb.value = settings.rewardGb
            if (settings.enabled) fetchMyInviteCode()
        }
    }

    /** (Re)fetches the caller's own invite code; silent on failure. */
    fun fetchMyInviteCode() {
        viewModelScope.launch {
            _inviteCodeLoading.value = true
            try {
                _myInviteCode.value = repository.fetchMyInviteCode()
            } catch (_: Exception) {
                _myInviteCode.value = null
            } finally {
                _inviteCodeLoading.value = false
            }
        }
    }

    fun setInviteRedeemCode(code: String) {
        _inviteRedeemCode.value = code
    }

    /** Invite-code redeem: same error-by-status shape as the gift flow. */
    fun redeemInvite() {
        val code = _inviteRedeemCode.value.trim()
        if (code.isEmpty()) {
            toast.show("اول کد دعوت را وارد کنید")
            return
        }
        if (_inviteRedeemSubmitting.value) return
        viewModelScope.launch {
            _inviteRedeemSubmitting.value = true
            try {
                val response = repository.redeemInvite(code)
                response.authUser?.let {
                    _profile.value = it
                    appViewModel.setProfile(it)
                }
                _inviteRedeemCode.value = ""
                toast.show(response.message?.takeIf { it.isNotBlank() } ?: "کد دعوت با موفقیت ثبت شد")
            } catch (e: ApiException) {
                toast.show(inviteRedeemErrorMessage(e.status, e.code))
            } catch (_: Exception) {
                toast.show("ثبت کد ناموفق بود")
            } finally {
                _inviteRedeemSubmitting.value = false
            }
        }
    }

    /** Real logout (SPEC §2.6) — same flow as the Settings device logout. */
    fun logout() {
        viewModelScope.launch {
            repository.logout()
            prefs.setFcmToken(null)
            appViewModel.logout()
            toast.show("از حساب خارج شدید")
            _logoutEvent.emit(Unit)
        }
    }
}

class ProfileViewModelFactory(
    private val container: AppContainer,
    private val appViewModel: AppViewModel,
) : ViewModelProvider.Factory {
    @Suppress("UNCHECKED_CAST")
    override fun <T : ViewModel> create(modelClass: Class<T>): T {
        if (modelClass.isAssignableFrom(ProfileViewModel::class.java)) {
            return ProfileViewModel(container, appViewModel) as T
        }
        throw IllegalArgumentException("Unknown ViewModel class: $modelClass")
    }
}
