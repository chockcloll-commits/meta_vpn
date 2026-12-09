package com.meta.vpn.ui.update

import com.google.gson.JsonPrimitive
import com.meta.vpn.data.api.SplashSetting
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class UpdatePolicyTest {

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
    fun `parseVersionCode takes only the leading integer`() {
        assertEquals(1, parseVersionCode("1"))
        assertEquals(1, parseVersionCode("1.0.0"))
        assertEquals(2, parseVersionCode("2"))
        assertEquals(3, parseVersionCode(" 3 "))
        assertNull(parseVersionCode(null))
        assertNull(parseVersionCode(""))
        assertNull(parseVersionCode("abc"))
    }

    @Test
    fun `maintenance wins over everything when truthy`() {
        for (flag in listOf(JsonPrimitive(true), JsonPrimitive(1), JsonPrimitive("1"), JsonPrimitive("true"))) {
            val policy = evaluateUpdatePolicy(
                SplashSetting(maintenanceMode = flag, maintenanceMessage = "تعمیر", minVersionCode = "9"),
                appVersionCode = 1,
            )
            assertEquals(UpdatePolicy.Maintenance("تعمیر"), policy)
        }
    }

    @Test
    fun `maintenance stays off for false flags`() {
        for (flag in listOf(JsonPrimitive(false), JsonPrimitive(0), JsonPrimitive("0"), JsonPrimitive("false"))) {
            val policy = evaluateUpdatePolicy(
                SplashSetting(maintenanceMode = flag, minVersionCode = "1", lastVersionCode = "1"),
                appVersionCode = 1,
            )
            assertEquals(UpdatePolicy.None, policy)
        }
    }

    @Test
    fun `forced update from min_version_code with fallback to force_update_version_code`() {
        val fromMin = evaluateUpdatePolicy(
            SplashSetting(minVersionCode = "2", forceUpdateVersionCode = "1", linkUpdateApp = "https://x"),
            appVersionCode = 1,
        )
        assertEquals(UpdatePolicy.Forced(2, "https://x"), fromMin)
        val fromFallback = evaluateUpdatePolicy(
            SplashSetting(minVersionCode = null, forceUpdateVersionCode = "3"),
            appVersionCode = 1,
        )
        assertEquals(UpdatePolicy.Forced(3, null), fromFallback)
    }

    @Test
    fun `min at or below the build is not forced`() {
        assertEquals(
            UpdatePolicy.None,
            evaluateUpdatePolicy(SplashSetting(minVersionCode = "1"), appVersionCode = 1),
        )
        assertEquals(
            UpdatePolicy.None,
            evaluateUpdatePolicy(SplashSetting(minVersionCode = null, lastVersionCode = null), appVersionCode = 1),
        )
    }

    @Test
    fun `optional update from last_version_code only`() {
        assertEquals(
            UpdatePolicy.Optional(2, null),
            evaluateUpdatePolicy(SplashSetting(lastVersionCode = "2"), appVersionCode = 1),
        )
        assertEquals(
            UpdatePolicy.None,
            evaluateUpdatePolicy(SplashSetting(lastVersionCode = "1"), appVersionCode = 1),
        )
    }

    @Test
    fun `blank update link becomes null`() {
        val policy = evaluateUpdatePolicy(
            SplashSetting(minVersionCode = "2", linkUpdateApp = "   "),
            appVersionCode = 1,
        )
        assertEquals(UpdatePolicy.Forced(2, null), policy)
    }

    @Test
    fun `maintenance message falls back to the default`() {
        assertEquals(
            "سرور متا موقتاً در دست تعمیر است؛ لطفاً کمی بعد دوباره تلاش کنید.",
            maintenanceMessageOrDefault(null),
        )
        assertEquals(
            "سرور متا موقتاً در دست تعمیر است؛ لطفاً کمی بعد دوباره تلاش کنید.",
            maintenanceMessageOrDefault("   "),
        )
        assertEquals("پیام پنل", maintenanceMessageOrDefault("پیام پنل"))
    }

    @Test
    fun `forced version line uses Persian digits`() {
        assertEquals(
            "نسخهٔ فعلی: ۱.۰ • حداقل نسخهٔ لازم: ۲",
            forcedVersionLine(2),
        )
        assertEquals(
            "نسخهٔ فعلی: ۱.۰ • حداقل نسخهٔ لازم: ?",
            forcedVersionLine(null),
        )
    }

    @Test
    fun `viewModel policy follows the splash flow`() = runTest {
        val splash = MutableStateFlow<SplashSetting?>(null)
        val vm = UpdateViewModel(splash, appVersionCode = 1, onRefreshSplash = {})
        assertNull(vm.policy.value)
        splash.value = SplashSetting(minVersionCode = "2", linkUpdateApp = "https://x")
        runCurrent()
        assertEquals(UpdatePolicy.Forced(2, "https://x"), vm.policy.value)
        splash.value = SplashSetting(maintenanceMode = JsonPrimitive(true), maintenanceMessage = "m")
        runCurrent()
        assertEquals(UpdatePolicy.Maintenance("m"), vm.policy.value)
        splash.value = SplashSetting(lastVersionCode = "1")
        runCurrent()
        assertEquals(UpdatePolicy.None, vm.policy.value)
    }

    @Test
    fun `retryMaintenance forces a fresh splash fetch and clears the flag`() = runTest {
        val splash = MutableStateFlow<SplashSetting?>(SplashSetting(maintenanceMode = JsonPrimitive(true)))
        val refreshCalls = mutableListOf<Boolean>()
        val vm = UpdateViewModel(splash, appVersionCode = 1, onRefreshSplash = { refreshCalls += it })
        vm.retryMaintenance()
        runCurrent()
        assertEquals(listOf(true), refreshCalls)
        assertTrue(!vm.retrying.value)
    }
}
