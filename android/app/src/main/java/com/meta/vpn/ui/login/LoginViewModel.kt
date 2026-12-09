package com.meta.vpn.ui.login

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.meta.vpn.data.ApiException
import com.meta.vpn.di.AppContainer
import com.meta.vpn.ui.AppViewModel
import com.meta.vpn.ui.BaseViewModel
import com.meta.vpn.ui.home.loginErrorMessage
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/**
 * Login screen state machine (SPEC §2.2 + §3.1).
 *
 * Username + password only — no guest entry, no 6-digit code flow.
 * Client-side validation before any request: empty username →
 * `نام کاربری را وارد کنید`; password < 4 chars →
 * `رمز عبور را کامل وارد کنید`. On `device_locked` (422) the
 * force-login button appears and retries with `force: true`.
 *
 * Post-auth sequence (SPEC §1.3 step 5, login half): maintenance check
 * then forced-update check (both AFTER auth, before the main UI — a
 * blocking screen stops the flow with NO welcome toast), then settings
 * sync (server wins; failure keeps local settings + an honest toast),
 * notification refresh and FCM registration. Servers refresh /
 * auto-connect / tour run from Home, after navigation.
 *
 * NOTE (scaffold gap, for the merge step): [AppViewModel] has no public
 * `onLogin(profile)` — [AppViewModel.refreshNotifications] is a no-op
 * until its `_loggedIn` is set, so the post-login inbox refresh only
 * takes effect once the coordinator adds that setter. The login itself
 * (token + identity) is fully persisted by [com.meta.vpn.data.MetaRepository.login].
 */
enum class LoginOutcome {
    HOME,
    FORCED_UPDATE,
    MAINTENANCE,
}

data class LoginUiState(
    val username: String = "",
    val password: String = "",
    val passwordVisible: Boolean = false,
    val submitting: Boolean = false,
    val error: String? = null,
    val showForceLogin: Boolean = false,
    /** Set once the post-auth sequence finishes; the screen navigates on it. */
    val outcome: LoginOutcome? = null,
)

class LoginViewModel(
    private val container: AppContainer,
    private val appViewModel: AppViewModel,
) : BaseViewModel() {

    private val repository get() = container.repository

    private val _ui = MutableStateFlow(LoginUiState())
    val ui: StateFlow<LoginUiState> = _ui.asStateFlow()

    /**
     * Toast for Home to show after navigation: `خوش آمدید!` on a clean
     * login, or the settings-sync-failed message when the panel could
     * not be reached. Null when a blocking screen stopped the flow
     * (maintenance / forced update — no welcome toast then).
     * Consumed once by [com.meta.vpn.ui.home.HomeToastHandoff].
     */
    private val _pendingToast = MutableStateFlow<String?>(null)
    val pendingToast: StateFlow<String?> = _pendingToast.asStateFlow()

    fun setUsername(value: String) {
        _ui.update { it.copy(username = value) }
    }

    fun setPassword(value: String) {
        _ui.update { it.copy(password = value) }
    }

    fun togglePasswordVisibility() {
        _ui.update { it.copy(passwordVisible = !it.passwordVisible) }
    }

    /** Submits the login; [force] retries with `force: true` (device_locked path). */
    fun submit(force: Boolean = false) {
        if (_ui.value.submitting) return
        val username = _ui.value.username.trim()
        val password = _ui.value.password
        if (username.isEmpty()) {
            _ui.update { it.copy(error = "نام کاربری را وارد کنید") }
            return
        }
        if (password.length < 4) {
            _ui.update { it.copy(error = "رمز عبور را کامل وارد کنید") }
            return
        }
        viewModelScope.launch {
            _ui.update { it.copy(submitting = true, error = null, showForceLogin = false) }
            try {
                repository.login(username, password, force)
                runPostAuthSequence()
            } catch (e: ApiException) {
                _ui.update {
                    it.copy(
                        submitting = false,
                        error = loginErrorMessage(e.code, e.message),
                        showForceLogin = e.code == "device_locked",
                    )
                }
            } catch (_: Exception) {
                _ui.update { it.copy(submitting = false, error = "ورود ناموفق بود") }
            }
        }
    }

    private suspend fun runPostAuthSequence() {
        // Maintenance first, then forced update — both AFTER auth,
        // BEFORE the main UI (SPEC §2.2 / §2.9). Either one stops the
        // flow here with no welcome toast.
        appViewModel.refreshSplash(force = true)
        if (appViewModel.maintenanceActive.value) {
            _ui.update { it.copy(submitting = false, outcome = LoginOutcome.MAINTENANCE) }
            return
        }
        if (appViewModel.forceUpdateRequired.value) {
            _ui.update { it.copy(submitting = false, outcome = LoginOutcome.FORCED_UPDATE) }
            return
        }
        // Settings sync: server wins. A failed fetch keeps the local
        // settings and says so honestly (SPEC §1.3 step 5c).
        var settingsFailed = false
        try {
            repository.fetchSettings()
        } catch (_: Exception) {
            settingsFailed = true
        }
        try {
            appViewModel.refreshNotifications()
        } catch (_: Exception) {
            // Inbox stays empty until opened; the Messages screen retries.
        }
        try {
            container.fcmManager.registerTokenIfNeeded()
        } catch (_: Exception) {
            // Push is best-effort; inbox polling is the delivery path.
        }
        _pendingToast.value = if (settingsFailed) {
            "تنظیمات سرور در دسترس نبود؛ تنظیمات ذخیره‌شده روی دستگاه استفاده شد"
        } else {
            "خوش آمدید!"
        }
        _ui.update { it.copy(submitting = false, outcome = LoginOutcome.HOME) }
    }
}

class LoginViewModelFactory(
    private val container: AppContainer,
    private val appViewModel: AppViewModel,
) : ViewModelProvider.Factory {
    @Suppress("UNCHECKED_CAST")
    override fun <T : ViewModel> create(modelClass: Class<T>): T {
        if (modelClass.isAssignableFrom(LoginViewModel::class.java)) {
            return LoginViewModel(container, appViewModel) as T
        }
        throw IllegalArgumentException("Unknown ViewModel class: $modelClass")
    }
}
