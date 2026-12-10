package com.meta.vpn.ui.tour

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class TourViewModelTest {

    private class FakeTourStore : TourStore {
        private val _done = MutableStateFlow(false)
        override val done: Flow<Boolean> = _done
        val setDoneCalls = mutableListOf<Boolean>()
        override suspend fun setDone(done: Boolean) {
            setDoneCalls += done
            _done.value = done
        }
    }

    private val testDispatcher = UnconfinedTestDispatcher()

    @Before
    fun setUp() {
        Dispatchers.setMain(testDispatcher)
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    @Test
    fun `start begins at step one and marks the tour owed`() = runTest {
        val vm = TourViewModel(FakeTourStore())
        vm.startTour()
        assertEquals(0, vm.state.value.stepIndex)
        assertTrue(vm.state.value.owed)
        assertTrue(vm.state.value.active)
        // Step 1 is the THEME step now (tour reordered 2026-12-10:
        // themes first, power last) — and its anchor is the theme
        // control, not the step index.
        assertEquals("تم و رنگ اکسنت را از اینجا عوض کنید", vm.state.value.currentStep?.text)
        assertEquals("settings", vm.state.value.currentStep?.route)
        assertEquals(TourAnchor.THEME, vm.state.value.currentStep?.anchor)
    }

    @Test
    fun `next walks the four steps in order then finishes`() = runTest {
        val store = FakeTourStore()
        val vm = TourViewModel(store)
        vm.startTour()
        // 0: themes first (Settings, theme anchor).
        assertEquals(0, vm.state.value.stepIndex)
        assertEquals("settings", vm.state.value.currentStep?.route)
        assertEquals(TourAnchor.THEME, vm.state.value.currentStep?.anchor)
        vm.next()
        // 1: servers (first pinned row anchor).
        assertEquals(1, vm.state.value.stepIndex)
        assertEquals("servers", vm.state.value.currentStep?.route)
        assertEquals(TourAnchor.SERVERS_ROW, vm.state.value.currentStep?.anchor)
        vm.next()
        // 2: the two new header buttons (same screen, new anchor).
        assertEquals(2, vm.state.value.stepIndex)
        assertEquals("servers", vm.state.value.currentStep?.route)
        assertEquals(TourAnchor.HEADER_BUTTONS, vm.state.value.currentStep?.anchor)
        vm.next()
        // 3: connect button LAST (Home, power anchor).
        assertEquals(3, vm.state.value.stepIndex)
        assertEquals("home", vm.state.value.currentStep?.route)
        assertEquals(TourAnchor.POWER, vm.state.value.currentStep?.anchor)
        assertTrue(vm.state.value.isLastStep)
        vm.next()
        assertEquals(-1, vm.state.value.stepIndex)
        assertFalse(vm.state.value.owed)
        assertEquals(listOf(true), store.setDoneCalls)
        assertTrue(vm.state.value.done)
    }

    @Test
    fun `tour has four steps with decoupled anchors`() {
        assertEquals(4, TOUR_STEPS.size)
        // Step index != anchor index: the order changed, the targets did not.
        assertEquals(
            listOf(TourAnchor.THEME, TourAnchor.SERVERS_ROW, TourAnchor.HEADER_BUTTONS, TourAnchor.POWER),
            TOUR_STEPS.map { it.anchor },
        )
        assertEquals(
            listOf("settings", "servers", "servers", "home"),
            TOUR_STEPS.map { it.route },
        )
    }

    @Test
    fun `skip finishes immediately and sets the done flag`() = runTest {
        val store = FakeTourStore()
        val vm = TourViewModel(store)
        vm.startTour()
        vm.next()
        vm.skip()
        assertEquals(-1, vm.state.value.stepIndex)
        assertFalse(vm.state.value.owed)
        assertEquals(listOf(true), store.setDoneCalls)
    }

    @Test
    fun `hideTemporarily hides without marking done and reshow restarts at step one`() = runTest {
        val store = FakeTourStore()
        val vm = TourViewModel(store)
        vm.startTour()
        vm.next()
        // The user walked away (own navigation / palette / back): the
        // overlay hides, but the tour is still owed — a dim tap or a
        // screen change must never finish it.
        vm.hideTemporarily()
        assertEquals(-1, vm.state.value.stepIndex)
        assertTrue(vm.state.value.owed)
        assertFalse(vm.state.value.done)
        assertTrue(store.setDoneCalls.isEmpty())
        // Returning Home re-shows it at step 1.
        vm.reshowIfOwed()
        assertEquals(0, vm.state.value.stepIndex)
        assertTrue(vm.state.value.owed)
    }

    @Test
    fun `reshow is a no-op when the tour is not owed`() = runTest {
        val vm = TourViewModel(FakeTourStore())
        vm.reshowIfOwed()
        assertEquals(-1, vm.state.value.stepIndex)
    }

    @Test
    fun `replay after done restarts from step one`() = runTest {
        val vm = TourViewModel(FakeTourStore())
        vm.startTour()
        vm.finish()
        assertTrue(vm.state.value.done)
        vm.startTour()
        assertEquals(0, vm.state.value.stepIndex)
        assertTrue(vm.state.value.owed)
    }

    @Test
    fun `maybeAutoStart fires once per process and never restarts an active tour`() = runTest {
        val vm = TourViewModel(FakeTourStore())
        vm.maybeAutoStart(loggedIn = false)
        assertEquals(-1, vm.state.value.stepIndex)
        vm.maybeAutoStart(loggedIn = true)
        assertEquals(0, vm.state.value.stepIndex)
        vm.next()
        assertEquals(1, vm.state.value.stepIndex)
        // A re-fire must not reset the user to step 1 mid-tour.
        vm.maybeAutoStart(loggedIn = true)
        assertEquals(1, vm.state.value.stepIndex)
    }

    @Test
    fun `maybeAutoStart does nothing when the tour is already done`() = runTest {
        val vm = TourViewModel(FakeTourStore())
        vm.startTour()
        vm.finish()
        vm.maybeAutoStart(loggedIn = true)
        assertEquals(-1, vm.state.value.stepIndex)
    }
}
