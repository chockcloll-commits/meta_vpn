package com.meta.vpn.ui.color

import androidx.activity.ComponentActivity
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.down
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.up
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.rememberNavController
import androidx.test.core.app.ApplicationProvider
import com.meta.vpn.di.AppContainer
import com.meta.vpn.ui.AppViewModel
import com.meta.vpn.ui.navigation.Routes
import com.meta.vpn.ui.theme.AccentKey
import com.meta.vpn.ui.theme.MetaTheme
import com.meta.vpn.ui.theme.ThemeMode
import com.meta.vpn.ui.theme.toHsv
import com.meta.vpn.ui.theme.toMetaColor
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue

/**
 * Bug 4 regression tests («مداد رنگی میرم کلا معکوس میره»).
 *
 * The app is RTL, but the picker surfaces are physical: the gradient
 * and the drag coordinates are LTR while the old thumb placement
 * (`Modifier.offset` + Box `TopStart`) was layout-direction aware, so
 * the thumb was drawn at (1 − fraction) · width. These tests pin the
 * thumb to the VALUE at the visual position — not its mirror — by
 * reading the thumb's real bounds in the RTL composition:
 * - on open, the thumb sits on the picked colour;
 * - a tap/drag at visual fraction f sets the value at f AND moves the
 *   thumb to f (the old code got the value right but the thumb wrong,
 *   so the hex assertion alone would not catch it — the bounds
 *   assertion is the regression test).
 *
 * Runs under Robolectric native graphics, density 1.0 (px == dp).
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w360dp-h780dp")
class ColorPickerRtlTest {

    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    private fun setPicker(initialHex: String, dark: Boolean = false) {
        composeRule.setContent {
            MetaTheme(
                themeMode = if (dark) ThemeMode.DARK else ThemeMode.LIGHT,
                accent = AccentKey.MINT,
            ) {
                ColorPickerScreen(
                    initialHex = initialHex,
                    dark = dark,
                    onCancel = {},
                    onConfirm = {},
                )
            }
        }
        composeRule.waitForIdle()
    }

    private fun centerOf(tag: String): Offset =
        composeRule.onNodeWithTag(tag).fetchSemanticsNode().boundsInRoot.center

    private fun boundsOf(tag: String) =
        composeRule.onNodeWithTag(tag).fetchSemanticsNode().boundsInRoot

    @Test
    fun svThumbSitsOnThePickedColourInRtl() {
        // Pure red: h = 0, s = 1, v = 1. The SV thumb belongs at the
        // square's RIGHT edge (s = 1) and TOP edge (v = 1); the hue
        // thumb at the strip's LEFT edge (h = 0). Mirrored, they would
        // be at the opposite edges.
        setPicker("#ff0000")
        val sv = boundsOf("svArea")
        val svThumb = centerOf("svThumb")
        assertEquals(sv.right - 12f, svThumb.x, 3f)
        assertEquals(sv.top + 12f, svThumb.y, 3f)
        val hue = boundsOf("hueArea")
        val hueThumb = centerOf("hueThumb")
        assertEquals(hue.left + 12f, hueThumb.x, 3f)
    }

    @Test
    fun thumbsTrackMidValuesInRtl() {
        // #3B82F6: h ≈ 217, s ≈ 0.76, v ≈ 0.96 — the exact colour from
        // the bug report's baseline screenshot, where the thumbs sat at
        // ~26% / ~40% (mirrored) instead of ~76% / ~60%.
        val hsv = "#3b82f6".toMetaColor().toHsv()
        setPicker("#3b82f6")
        val sv = boundsOf("svArea")
        val svThumb = centerOf("svThumb")
        val expectedSvX = sv.left + thumbCenterPx(hsv.s, sv.width.toInt(), 12)
        val expectedSvY = sv.top + thumbCenterPx(1f - hsv.v, sv.height.toInt(), 12)
        assertEquals(expectedSvX.toFloat(), svThumb.x, 5f)
        assertEquals(expectedSvY.toFloat(), svThumb.y, 5f)
        val hue = boundsOf("hueArea")
        val hueThumb = centerOf("hueThumb")
        val expectedHueX = hue.left + thumbCenterPx(hsv.h / 360f, hue.width.toInt(), 12)
        assertEquals(expectedHueX.toFloat(), hueThumb.x, 5f)
        // And NOT at the mirror positions.
        assertTrue(kotlin.math.abs(svThumb.x - (sv.right - expectedSvX + sv.left)) > 40f)
    }

    @Test
    fun tapOnSvSquareFollowsTheFingerInRtl() {
        // Mid-grey: h = 0, s = 0, v = 0.5. A tap at 25% across, 50%
        // down must give s = 0.25, v = 0.5 → #806060, with the thumb
        // AT 25% — the old code produced the right hex but put the
        // thumb at 75%.
        setPicker("#808080")
        val sv = boundsOf("svArea")
        composeRule.onNodeWithTag("svArea").performTouchInput {
            down(Offset(sv.width * 0.25f, sv.height * 0.5f))
            up()
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithText("#806060").assertIsDisplayed()
        val thumb = centerOf("svThumb")
        assertEquals(sv.left + sv.width * 0.25f, thumb.x, 5f)
    }

    @Test
    fun tapOnHueStripFollowsTheFingerInRtl() {
        // Pure red, tap the hue strip dead centre → h = 180 (cyan),
        // thumb at 50% of the strip.
        setPicker("#ff0000")
        val hue = boundsOf("hueArea")
        composeRule.onNodeWithTag("hueArea").performTouchInput {
            down(Offset(hue.width * 0.5f, hue.height * 0.5f))
            up()
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithText("#00FFFF").assertIsDisplayed()
        val thumb = centerOf("hueThumb")
        assertEquals(hue.left + hue.width * 0.5f, thumb.x, 5f)
    }

    @Test
    fun cancelAndConfirmPathsStillWork() {
        var cancelled = 0
        var confirmed: String? = null
        composeRule.setContent {
            MetaTheme(themeMode = ThemeMode.LIGHT, accent = AccentKey.MINT) {
                ColorPickerScreen(
                    initialHex = "#3b82f6",
                    dark = false,
                    onCancel = { cancelled++ },
                    onConfirm = { confirmed = it },
                )
            }
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithText("تأیید").performClick()
        composeRule.waitForIdle()
        assertEquals("#3B82F6", confirmed)
        assertEquals(0, cancelled)
        composeRule.onNodeWithContentDescription("بستن").performClick()
        composeRule.waitForIdle()
        assertEquals(1, cancelled)
    }

    @Test
    fun sheetDialogDismissesOnCancel() {
        // The sheet is a `dialog` destination hosting a
        // ModalBottomSheet: «لغو» must pop it (no crash, no double
        // pop) in a bare NavHost holding only the picker graph.
        val c = AppContainer(ApplicationProvider.getApplicationContext())
        val appViewModel = AppViewModel(c)
        composeRule.setContent {
            MetaTheme(themeMode = ThemeMode.LIGHT, accent = AccentKey.MINT) {
                val navController = rememberNavController()
                NavHost(navController, startDestination = Routes.COLOR_PICKER) {
                    colorPickerGraph(appViewModel, c, navController)
                }
            }
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithText("رنگ دلخواه").assertIsDisplayed()
        composeRule.onNodeWithText("لغو").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithText("رنگ دلخواه").assertDoesNotExist()
    }
}
