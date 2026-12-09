package com.meta.vpn

import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.unit.dp
import com.meta.vpn.ui.theme.AccentKey
import com.meta.vpn.ui.theme.MetaTheme
import com.meta.vpn.ui.theme.ThemeMode
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * TEMPORARY diagnostic probe (visual gate, 2026-12-09): the login
 * screenshots show both field placeholders clipped at the right edge
 * («نام کاربری» → «نام کارب…», «رمز عبور» → «رمز عب…») in light AND
 * dark. The cause is not visible from the LoginScreen code alone, so
 * this renders the candidate variants side by side in one shot:
 *
 * A — exactly as LoginScreen does (48dp, singleLine, plain placeholder)
 * B — M3 default height (56dp)
 * C — placeholder Text with Modifier.fillMaxWidth()
 * D — plain reference Text (is the font itself the problem?)
 * F — the same string as the VALUE (is it placeholder-specific?)
 *
 * Read the PNG, find which variant renders «نام کاربری» whole, apply
 * that fix to LoginScreen, then DELETE this file (it is a probe, not a
 * regression test — the login-light screenshot covers the real screen).
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w411dp-h891dp")
class LoginFieldProbeTest {

    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    @Test
    fun probe() {
        composeRule.setContent {
            MetaTheme(themeMode = ThemeMode.LIGHT, accent = AccentKey.MINT) {
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .verticalScroll(rememberScrollState())
                        .padding(24.dp),
                ) {
                    Text("A - login as-is, 48dp", style = MaterialTheme.typography.labelLarge)
                    Spacer(Modifier.height(6.dp))
                    OutlinedTextField(
                        value = "",
                        onValueChange = {},
                        placeholder = { Text("نام کاربری") },
                        singleLine = true,
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier.fillMaxWidth().height(48.dp),
                    )
                    Spacer(Modifier.height(20.dp))
                    Text("B - 56dp", style = MaterialTheme.typography.labelLarge)
                    Spacer(Modifier.height(6.dp))
                    OutlinedTextField(
                        value = "",
                        onValueChange = {},
                        placeholder = { Text("نام کاربری") },
                        singleLine = true,
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier.fillMaxWidth().height(56.dp),
                    )
                    Spacer(Modifier.height(20.dp))
                    Text(
                        "C - placeholder fillMaxWidth",
                        style = MaterialTheme.typography.labelLarge,
                    )
                    Spacer(Modifier.height(6.dp))
                    OutlinedTextField(
                        value = "",
                        onValueChange = {},
                        placeholder = { Text("نام کاربری", modifier = Modifier.fillMaxWidth()) },
                        singleLine = true,
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier.fillMaxWidth().height(48.dp),
                    )
                    Spacer(Modifier.height(20.dp))
                    Text("D - plain reference Text", style = MaterialTheme.typography.labelLarge)
                    Spacer(Modifier.height(6.dp))
                    Text("نام کاربری", style = MaterialTheme.typography.bodyLarge)
                    Spacer(Modifier.height(20.dp))
                    Text("F - value, not placeholder", style = MaterialTheme.typography.labelLarge)
                    Spacer(Modifier.height(6.dp))
                    OutlinedTextField(
                        value = "نام کاربری",
                        onValueChange = {},
                        singleLine = true,
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier.fillMaxWidth().height(48.dp),
                    )
                }
            }
        }
        ScreenshotKit.capture(composeRule, "login-field-probe")
    }
}
