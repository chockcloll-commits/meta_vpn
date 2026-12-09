package com.meta.vpn

import android.graphics.Bitmap
import android.graphics.Canvas
import androidx.activity.ComponentActivity
import androidx.compose.ui.test.junit4.AndroidComposeTestRule
import androidx.test.ext.junit.rules.ActivityScenarioRule
import java.io.File
import java.io.FileOutputStream

/**
 * Shared screenshot plumbing for the Compose visual gate (2026-12-09).
 *
 * Robolectric native graphics + compose-ui-test: the REAL screen
 * composables run with REAL ViewModels. PNGs land in
 * `~/workspace/goals/meta-vpn-android-app/hidden_files/compose-ui/screenshots/`
 * locally, and in `android/app/build/test-screenshots/` on CI (the
 * workflow uploads that dir as an artifact) — the goal dir does not
 * exist on a CI runner and must not be created there.
 *
 * Capture draws the decor view synchronously into a Canvas: it renders
 * the same composed hierarchy without needing a Choreographer frame
 * (`onRoot().captureToImage()` times out under Robolectric because the
 * frame it waits for never fires).
 *
 * Animated screens (connected/connecting Home: rippling rings, pulsing
 * dot, spinning arc) never go idle, so [capture] must NOT call
 * `waitForIdle` for them — pass `waitIdle = false` and the capture
 * still takes the current frame. Do NOT freeze the Compose test clock
 * (`mainClock.autoAdvance = false`): it starves the frame the capture
 * waits for and the capture times out.
 */
object ScreenshotKit {

    fun outDir(): File {
        if (System.getenv("CI") != null) {
            return File("build/test-screenshots").also { it.mkdirs() }
        }
        val goal = File(
            "/home/hatch/workspace/goals/meta-vpn-android-app/" +
                "hidden_files/compose-ui/screenshots",
        )
        return if (goal.exists() || goal.mkdirs()) goal
        else File("build/test-screenshots").also { it.mkdirs() }
    }

    fun capture(
        rule: AndroidComposeTestRule<ActivityScenarioRule<ComponentActivity>, ComponentActivity>,
        name: String,
        waitIdle: Boolean = true,
        settleMs: Long = 800,
    ) {
        if (waitIdle) {
            // May throw on animated screens — callers pass
            // waitIdle = false for those; swallow here so a timeout
            // can never hide a renderable frame.
            runCatching { rule.waitForIdle() }
        }
        if (settleMs > 0) Thread.sleep(settleMs)
        // Pump a few frames so layout is settled under Robolectric.
        repeat(3) { rule.mainClock.advanceTimeByFrame() }
        if (waitIdle) runCatching { rule.waitForIdle() }
        val decorView = rule.activity.window.decorView
        val w = decorView.width
        val h = decorView.height
        require(w > 0 && h > 0) { "Decor view not laid out: ${w}x${h}" }
        val bitmap = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        decorView.draw(Canvas(bitmap))
        val file = File(outDir(), "$name.png")
        FileOutputStream(file).use { out: FileOutputStream ->
            bitmap.compress(Bitmap.CompressFormat.PNG, 100, out)
        }
        println("SCREENSHOT $name -> ${file.absolutePath} (${bitmap.width}x${bitmap.height})")
    }
}
