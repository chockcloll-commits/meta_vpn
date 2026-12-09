package com.meta.vpn.ui.messages

import com.google.gson.JsonPrimitive
import com.meta.vpn.data.NotificationsResult
import com.meta.vpn.data.api.NotificationItem
import com.meta.vpn.data.api.SplashSetting
import com.meta.vpn.push.FcmManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class MessagesViewModelTest {

    private class FakeDataSource(
        var result: NotificationsResult = NotificationsResult(emptyList(), 0),
        var fetchError: Exception? = null,
        var markReadError: Exception? = null,
        var splash: SplashSetting = SplashSetting(),
        var pushStatus: PushStatus = PushStatus.OK,
    ) : MessagesDataSource {
        val markedRead = mutableListOf<String>()
        override val fcmEvents: SharedFlow<FcmManager.FcmEvent> =
            MutableSharedFlow(extraBufferCapacity = 8)

        override suspend fun fetchNotifications(): NotificationsResult {
            fetchError?.let { throw it }
            return result
        }

        override suspend fun markRead(id: String) {
            markReadError?.let { throw it }
            markedRead += id
        }

        override suspend fun fetchSplash(): SplashSetting = splash

        override suspend fun evaluatePushStatus(): PushStatus = pushStatus
    }

    private fun notification(
        id: Int,
        kind: String,
        read: Boolean = false,
        buttonAction: String = "dismiss",
        actionUrl: String = "",
        actionLabel: String = "",
        buttonText: String = "",
    ) = normalizeNotification(
        NotificationItem(
            id = JsonPrimitive(id),
            title = "پیام $id",
            body = "متن $id",
            kind = kind,
            createdAt = "2026-12-09 00:22:49",
            read = read,
            buttonText = buttonText,
            buttonAction = buttonAction,
            actionUrl = actionUrl,
            actionLabel = actionLabel,
        ),
    )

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
    fun `refresh success fills items and server unread count`() = runTest {
        val fake = FakeDataSource(
            result = NotificationsResult(
                items = listOf(
                    NotificationItem(id = JsonPrimitive(1), title = "الف", kind = "info", read = false),
                    NotificationItem(id = JsonPrimitive(2), title = "ب", kind = "dialog", read = true),
                ),
                unreadCount = 5,
            ),
        )
        val vm = MessagesViewModel(fake)
        assertTrue(vm.refresh())
        assertEquals(2, vm.state.value.items.size)
        assertEquals(5, vm.state.value.unreadCount)
        assertFalse(vm.state.value.loading)
        assertFalse(vm.state.value.error)
    }

    @Test
    fun `refresh failure with empty list shows the error state`() = runTest {
        val fake = FakeDataSource(fetchError = RuntimeException("down"))
        val vm = MessagesViewModel(fake)
        assertFalse(vm.refresh())
        assertTrue(vm.state.value.error)
        assertTrue(vm.state.value.items.isEmpty())
    }

    @Test
    fun `refresh failure with stale items keeps the list and clears the error`() = runTest {
        val fake = FakeDataSource(
            result = NotificationsResult(
                items = listOf(NotificationItem(id = JsonPrimitive(1), title = "الف", kind = "info", read = false)),
                unreadCount = 1,
            ),
        )
        val vm = MessagesViewModel(fake)
        assertTrue(vm.refresh())
        fake.fetchError = RuntimeException("down")
        assertFalse(vm.refresh())
        assertEquals(1, vm.state.value.items.size)
        assertFalse(vm.state.value.error)
    }

    @Test
    fun `unread count falls back to a local count when the server sends none`() = runTest {
        val fake = FakeDataSource(
            result = NotificationsResult(
                items = listOf(
                    NotificationItem(id = JsonPrimitive(1), kind = "info", read = false),
                    NotificationItem(id = JsonPrimitive(2), kind = "info", read = true),
                ),
                unreadCount = null,
            ),
        )
        val vm = MessagesViewModel(fake)
        assertTrue(vm.refresh())
        assertEquals(1, vm.state.value.unreadCount)
    }

    @Test
    fun `tap marks read optimistically and decrements the badge`() = runTest {
        val item = notification(1, "info")
        val fake = FakeDataSource(
            result = NotificationsResult(listOf(NotificationItem(id = JsonPrimitive(1), kind = "info", read = false)), 1),
        )
        val vm = MessagesViewModel(fake)
        vm.refresh()
        vm.onItemTap(item)
        assertTrue(vm.state.value.items.first().read)
        assertEquals(0, vm.state.value.unreadCount)
        assertEquals(listOf("1"), fake.markedRead)
        assertNull(vm.state.value.dialog)
    }

    @Test
    fun `tap on a dialog opens the modal`() = runTest {
        val item = notification(7, "dialog")
        val fake = FakeDataSource(
            result = NotificationsResult(listOf(NotificationItem(id = JsonPrimitive(7), kind = "dialog", read = false)), 1),
        )
        val vm = MessagesViewModel(fake)
        vm.refresh()
        vm.onItemTap(item)
        assertEquals("7", vm.state.value.dialog?.id)
    }

    @Test
    fun `dismissing a dialog shows the next unread dialog`() = runTest {
        val fake = FakeDataSource(
            result = NotificationsResult(
                items = listOf(
                    NotificationItem(id = JsonPrimitive(1), kind = "dialog", read = false),
                    NotificationItem(id = JsonPrimitive(2), kind = "dialog", read = false),
                ),
                unreadCount = 2,
            ),
        )
        val vm = MessagesViewModel(fake)
        vm.refresh()
        vm.maybeShowPendingDialog()
        assertEquals("1", vm.state.value.dialog?.id)
        vm.dismissDialog()
        assertEquals("2", vm.state.value.dialog?.id)
        vm.dismissDialog()
        assertNull(vm.state.value.dialog)
    }

    @Test
    fun `mark-read failure reverts the optimistic read`() = runTest {
        val item = notification(1, "info")
        val fake = FakeDataSource(
            result = NotificationsResult(listOf(NotificationItem(id = JsonPrimitive(1), kind = "info", read = false)), 1),
            markReadError = RuntimeException("nope"),
        )
        val vm = MessagesViewModel(fake)
        vm.refresh()
        vm.onItemTap(item)
        // The failed POST reverts the dot and the badge.
        assertFalse(vm.state.value.items.first().read)
        assertEquals(1, vm.state.value.unreadCount)
    }

    @Test
    fun `banner tap pins the banner and emits GoHome`() = runTest {
        val item = notification(3, "banner", actionUrl = "https://example.com")
        val fake = FakeDataSource(
            result = NotificationsResult(listOf(NotificationItem(id = JsonPrimitive(3), kind = "banner", read = false)), 1),
        )
        val vm = MessagesViewModel(fake)
        vm.refresh()
        val received = mutableListOf<MessagesEvent>()
        val job = launch { vm.events.collect { received += it } }
        advanceUntilIdle() // collector subscribes before the action emits
        vm.onItemTap(item)
        advanceUntilIdle() // deliver
        job.cancel()
        assertEquals("3", vm.state.value.bannerOverrideId)
        // The pinned banner still shows even though the tap marked it read.
        assertEquals("3", vm.state.value.currentBanner?.id)
        assertEquals(listOf(MessagesEvent.GoHomeWithBanner(item)), received)
    }

    @Test
    fun `dismissing a banner marks it read and shows the next one`() = runTest {
        val fake = FakeDataSource(
            result = NotificationsResult(
                items = listOf(
                    NotificationItem(id = JsonPrimitive(1), kind = "banner", read = false),
                    NotificationItem(id = JsonPrimitive(2), kind = "banner", read = false),
                ),
                unreadCount = 2,
            ),
        )
        val vm = MessagesViewModel(fake)
        vm.refresh()
        assertEquals("1", vm.state.value.currentBanner?.id)
        vm.dismissBanner()
        assertEquals(listOf("1"), fake.markedRead)
        assertEquals("2", vm.state.value.currentBanner?.id)
        assertNull(vm.state.value.bannerOverrideId)
    }

    @Test
    fun `banner link opens without marking read`() = runTest {
        val fake = FakeDataSource(
            result = NotificationsResult(
                listOf(NotificationItem(id = JsonPrimitive(1), kind = "banner", read = false, actionUrl = "https://example.com")),
                1,
            ),
        )
        val vm = MessagesViewModel(fake)
        vm.refresh()
        val received = mutableListOf<MessagesEvent>()
        val job = launch { vm.events.collect { received += it } }
        advanceUntilIdle() // collector subscribes before the action emits
        vm.openBannerLink()
        advanceUntilIdle() // deliver
        job.cancel()
        assertEquals(listOf(MessagesEvent.OpenUrl("https://example.com")), received)
        assertFalse(vm.state.value.items.first().read)
        assertTrue(fake.markedRead.isEmpty())
    }

    @Test
    fun `dialog update action with a panel link opens it and dismisses`() = runTest {
        val fake = FakeDataSource(
            result = NotificationsResult(
                listOf(NotificationItem(id = JsonPrimitive(1), kind = "dialog", read = false, buttonAction = "update")),
                1,
            ),
            splash = SplashSetting(linkUpdateApp = "https://meta.socialito.shop/meta.apk"),
        )
        val vm = MessagesViewModel(fake)
        vm.refresh()
        vm.maybeShowPendingDialog()
        val received = mutableListOf<MessagesEvent>()
        val job = launch { vm.events.collect { received += it } }
        advanceUntilIdle() // collector subscribes before the action emits
        vm.dialogAction()
        advanceUntilIdle() // deliver
        job.cancel()
        assertEquals(listOf(MessagesEvent.OpenUrl("https://meta.socialito.shop/meta.apk")), received)
        assertNull(vm.state.value.dialog)
        assertFalse(vm.state.value.dialogResellerNote)
    }

    @Test
    fun `dialog update action without a panel link shows the reseller note and stays open`() = runTest {
        val fake = FakeDataSource(
            result = NotificationsResult(
                listOf(NotificationItem(id = JsonPrimitive(1), kind = "dialog", read = false, buttonAction = "update")),
                1,
            ),
            splash = SplashSetting(linkUpdateApp = ""),
        )
        val vm = MessagesViewModel(fake)
        vm.refresh()
        vm.maybeShowPendingDialog()
        val received = mutableListOf<MessagesEvent>()
        val job = launch { vm.events.collect { received += it } }
        advanceUntilIdle() // collector subscribes before the action emits
        vm.dialogAction()
        advanceUntilIdle() // deliver (nothing is emitted without a link)
        job.cancel()
        assertTrue(received.isEmpty())
        assertEquals("1", vm.state.value.dialog?.id)
        assertTrue(vm.state.value.dialogResellerNote)
    }

    @Test
    fun `dialog link action opens the action url and dismisses`() = runTest {
        val fake = FakeDataSource(
            result = NotificationsResult(
                listOf(
                    NotificationItem(
                        id = JsonPrimitive(1), kind = "dialog", read = false,
                        buttonAction = "link", actionUrl = "https://example.com/x",
                    ),
                ),
                1,
            ),
        )
        val vm = MessagesViewModel(fake)
        vm.refresh()
        vm.maybeShowPendingDialog()
        val received = mutableListOf<MessagesEvent>()
        val job = launch { vm.events.collect { received += it } }
        advanceUntilIdle() // collector subscribes before the action emits
        vm.dialogAction()
        advanceUntilIdle() // deliver
        job.cancel()
        assertEquals(listOf(MessagesEvent.OpenUrl("https://example.com/x")), received)
        assertNull(vm.state.value.dialog)
    }

    @Test
    fun `maybeShowPendingDialog is a no-op while a dialog is already open`() = runTest {
        val fake = FakeDataSource(
            result = NotificationsResult(
                items = listOf(
                    NotificationItem(id = JsonPrimitive(1), kind = "dialog", read = false),
                    NotificationItem(id = JsonPrimitive(2), kind = "dialog", read = false),
                ),
                unreadCount = 2,
            ),
        )
        val vm = MessagesViewModel(fake)
        vm.refresh()
        vm.maybeShowPendingDialog()
        vm.maybeShowPendingDialog()
        assertEquals("1", vm.state.value.dialog?.id)
    }
}
