package com.meta.vpn.ui.tour

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.meta.vpn.data.PreferencesStore
import com.meta.vpn.ui.BaseViewModel
import com.meta.vpn.ui.navigation.Routes
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/**
 * First-run tour (SPEC §2.11): 4 steps, short, skippable, shown once
 * after the first login / restored session (after the splash has fully
 * disappeared), replayable from Settings → «تور راهنما».
 *
 * Order (Arshia, 2026-12-10 — «تور راهنمایی ر خوب نزاشتی»): themes
 * FIRST, then servers, then the Servers header buttons, and the
 * connect (power) button LAST. A step's [TourStep.anchor] is the
 * highlight target and is DECOUPLED from the step index: step N does
 * not point at anchor N (the old code conflated the two, so reordering
 * the steps silently re-pointed the rings).
 *
 * Owed-until-done rule (the recorded 2026-12-09 bug): the done flag
 * (`meta-vpn-tour-done = 1`) is set ONLY by an explicit «تمام» /
 * «رد کردن». A dim tap does NOTHING (it must not end the tour), and
 * walking away (own navigation, colour palette, back) only HIDES the
 * overlay — the tour stays owed and re-shows at step 1 on returning
 * Home. A dialog that is already showing when the tour starts is
 * parked by the host (hidden without marking read) and returns after
 * the tour ends; the dialog modal must never cover the tour.
 */
/** Highlight targets for the tour rings. Values are stable ids, NOT step indices. */
object TourAnchor {
    /** Home power button. */
    const val POWER = 0
    /** Servers: the first pinned row. */
    const val SERVERS_ROW = 1
    /** Settings: the theme segmented control. */
    const val THEME = 2
    /** Servers: the header Refresh + Ping-all buttons. */
    const val HEADER_BUTTONS = 3
}

data class TourStep(
    /** Screen the step points at (the host navigates here for the step). */
    val route: String,
    /** Highlight target — see [TourAnchor]; decoupled from the step index. */
    val anchor: Int,
    /** Exact step text (SPEC §2.11, verbatim where it still applies). */
    val text: String,
)

val TOUR_STEPS = listOf(
    TourStep(Routes.SETTINGS, TourAnchor.THEME, "تم و رنگ اکسنت را از اینجا عوض کنید"),
    TourStep(Routes.SERVERS, TourAnchor.SERVERS_ROW, "برای عوض کردن سرور، روی هر سرور بزنید؛ درجا وصل می‌شود و به صفحه‌ی اصلی برمی‌گردد"),
    TourStep(Routes.SERVERS, TourAnchor.HEADER_BUTTONS, "با این دو دکمه لیست سرورها را به‌روز کنید و پینگ همهٔ سرورها را یکجا بگیرید"),
    TourStep(Routes.HOME, TourAnchor.POWER, "برای اتصال، دکمه‌ی پاور را بزنید"),
)

data class TourState(
    /** -1 = overlay hidden; 0..3 = current step. */
    val stepIndex: Int = -1,
    /** True from the first start until an explicit finish/skip. */
    val owed: Boolean = false,
    /** Persisted `meta-vpn-tour-done`. */
    val done: Boolean = false,
) {
    val active: Boolean get() = stepIndex >= 0
    val currentStep: TourStep? get() = TOUR_STEPS.getOrNull(stepIndex)
    val isLastStep: Boolean get() = stepIndex == TOUR_STEPS.lastIndex
}

/** Persistence for the tour-done flag (production: DataStore; tests: a fake). */
interface TourStore {
    val done: Flow<Boolean>
    suspend fun setDone(done: Boolean)
}

class DataStoreTourStore(private val prefs: PreferencesStore) : TourStore {
    override val done: Flow<Boolean> = prefs.tourDone
    override suspend fun setDone(done: Boolean) {
        prefs.setTourDone(done)
    }
}

class TourViewModel(
    private val store: TourStore,
) : BaseViewModel() {

    private val _state = MutableStateFlow(TourState())
    val state: StateFlow<TourState> = _state.asStateFlow()

    /** Auto-start guard: the once-after-login showing fires at most once per process. */
    private var autoStartAttempted = false

    init {
        viewModelScope.launch {
            store.done.collect { done ->
                _state.update { it.copy(done = done) }
            }
        }
    }

    /** Start (or replay) the tour from step 1. Works even when already done (replay). */
    fun startTour() {
        _state.update { it.copy(stepIndex = 0, owed = true) }
    }

    /** «بعدی» / «تمام»: advance, or finish on the last step. */
    fun next() {
        val current = _state.value
        if (current.stepIndex < 0) return
        if (current.isLastStep) finish() else {
            _state.update { it.copy(stepIndex = it.stepIndex + 1) }
        }
    }

    /** «رد کردن»: finish without completing the steps. */
    fun skip() = finish()

    /**
     * Explicit finish («تمام» / «رد کردن»): the ONLY paths that set
     * the done flag. The dim, navigation and the palette never call this.
     */
    fun finish() {
        _state.update { it.copy(stepIndex = -1, owed = false) }
        viewModelScope.launch { store.setDone(true) }
    }

    /**
     * Hide the overlay WITHOUT marking the tour done: the user walked
     * away (own navigation, palette, back). The tour stays owed.
     */
    fun hideTemporarily() {
        _state.update { it.copy(stepIndex = -1) }
    }

    /** Returning Home re-shows an owed tour at step 1. */
    fun reshowIfOwed() {
        _state.update { current ->
            if (current.owed && !current.done) current.copy(stepIndex = 0) else current
        }
    }

    /**
     * Once-after-login auto-start (SPEC §2.11): fires when the user is
     * logged in, the tour is not done, and it has not started yet this
     * process. Called by the host whenever `loggedIn` / `done` change.
     * A tour that is already owed/active is never restarted (so a
     * re-fire cannot reset the user to step 1 mid-tour).
     */
    fun maybeAutoStart(loggedIn: Boolean) {
        val current = _state.value
        if (!loggedIn || current.done || autoStartAttempted || current.owed) return
        autoStartAttempted = true
        startTour()
    }
}

class TourViewModelFactory(private val container: com.meta.vpn.di.AppContainer) :
    ViewModelProvider.Factory {
    @Suppress("UNCHECKED_CAST")
    override fun <T : ViewModel> create(modelClass: Class<T>): T {
        if (modelClass.isAssignableFrom(TourViewModel::class.java)) {
            return TourViewModel(DataStoreTourStore(container.preferencesStore)) as T
        }
        throw IllegalArgumentException("Unknown ViewModel class: $modelClass")
    }
}
