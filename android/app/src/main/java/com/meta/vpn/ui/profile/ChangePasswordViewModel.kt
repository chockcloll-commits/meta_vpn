package com.meta.vpn.ui.profile

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.meta.vpn.data.ApiException
import com.meta.vpn.data.MetaRepository
import com.meta.vpn.ui.BaseViewModel
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/**
 * Change-password ViewModel (SPEC §2.10 + §3.10).
 *
 * Client validation first (empty / new < 4 / mismatch), then the real
 * `POST /profile/change-password` (form-encoded). The session is NOT
 * invalidated on success — the user stays logged in.
 */
class ChangePasswordViewModel(
    private val repository: MetaRepository,
) : BaseViewModel() {

    private val _current = MutableStateFlow("")
    val current: StateFlow<String> = _current.asStateFlow()

    private val _new = MutableStateFlow("")
    val newPassword: StateFlow<String> = _new.asStateFlow()

    private val _confirm = MutableStateFlow("")
    val confirm: StateFlow<String> = _confirm.asStateFlow()

    private val _error = MutableStateFlow<String?>(null)
    val error: StateFlow<String?> = _error.asStateFlow()

    private val _submitting = MutableStateFlow(false)
    val submitting: StateFlow<Boolean> = _submitting.asStateFlow()

    private val _success = MutableSharedFlow<Unit>(extraBufferCapacity = 1)
    val success = _success.asSharedFlow()

    fun setCurrent(v: String) { _current.value = v }
    fun setNew(v: String) { _new.value = v }
    fun setConfirm(v: String) { _confirm.value = v }

    fun submit() {
        val cur = _current.value
        val next = _new.value
        val conf = _confirm.value
        if (cur.isEmpty() || next.isEmpty() || conf.isEmpty()) {
            _error.value = "هر سه فیلد را کامل کنید"
            return
        }
        if (next.length < 4) {
            _error.value = "رمز عبور جدید باید حداقل ۴ کاراکتر باشد"
            return
        }
        if (next != conf) {
            _error.value = "تکرار رمز عبور با رمز جدید یکی نیست"
            return
        }
        if (_submitting.value) return
        viewModelScope.launch {
            _submitting.value = true
            _error.value = null
            try {
                repository.changePassword(cur, next)
                _current.value = ""
                _new.value = ""
                _confirm.value = ""
                _success.emit(Unit)
            } catch (e: ApiException) {
                _error.value = when (e.code) {
                    "auth_failed" -> "رمز عبور فعلی اشتباه است"
                    "validation_error" ->
                        e.message?.takeIf { it.isNotBlank() }
                            ?: "رمز عبور جدید باید حداقل ۴ کاراکتر باشد"
                    "network" -> "به سرور متصل نشد؛ اینترنت را بررسی کنید"
                    else -> e.message?.takeIf { it.isNotBlank() } ?: "تغییر رمز عبور ناموفق بود"
                }
            } catch (_: Exception) {
                _error.value = "تغییر رمز عبور ناموفق بود"
            } finally {
                _submitting.value = false
            }
        }
    }
}

class ChangePasswordViewModelFactory(
    private val repository: MetaRepository,
) : ViewModelProvider.Factory {
    @Suppress("UNCHECKED_CAST")
    override fun <T : ViewModel> create(modelClass: Class<T>): T {
        if (modelClass.isAssignableFrom(ChangePasswordViewModel::class.java)) {
            return ChangePasswordViewModel(repository) as T
        }
        throw IllegalArgumentException("Unknown ViewModel class: $modelClass")
    }
}
