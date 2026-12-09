package com.meta.vpn.ui

import androidx.lifecycle.ViewModel
import kotlinx.coroutines.flow.MutableStateFlow

/**
 * ViewModel base for the Compose screens. Screens expose their state
 * as StateFlow<UiState<T>> and load through [loadState] so loading /
 * error handling is uniform (the old web UI had per-screen ad-hoc
 * spinners and toasts; the Compose screens share this).
 */
abstract class BaseViewModel : ViewModel() {

    sealed interface UiState<out T> {
        data object Loading : UiState<Nothing>
        data class Success<T>(val data: T) : UiState<T>
        data class Error(val error: Throwable) : UiState<Nothing>
    }

    protected suspend fun <T> loadState(
        state: MutableStateFlow<UiState<T>>,
        block: suspend () -> T,
    ) {
        state.value = UiState.Loading
        state.value = try {
            UiState.Success(block())
        } catch (e: Exception) {
            UiState.Error(e)
        }
    }
}
