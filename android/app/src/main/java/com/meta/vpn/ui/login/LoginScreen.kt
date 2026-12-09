package com.meta.vpn.ui.login

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.NavGraphBuilder
import androidx.navigation.compose.composable
import com.meta.vpn.di.AppContainer
import com.meta.vpn.ui.AppViewModel
import com.meta.vpn.ui.MLogo
import com.meta.vpn.ui.common.APP_VERSION_FA
import com.meta.vpn.ui.home.HomeToastHandoff
import com.meta.vpn.ui.navigation.Routes

/**
 * Login graph extension for the coordinator's NavHost — the NavHost /
 * MainActivity file itself is NOT edited by this screen builder.
 * [onLoginSuccess] receives the post-auth outcome: HOME (navigate to
 * home), FORCED_UPDATE or MAINTENANCE (navigate to the blocking screen).
 */
fun NavGraphBuilder.loginGraph(
    container: AppContainer,
    appViewModel: AppViewModel,
    onLoginSuccess: (LoginOutcome) -> Unit,
) {
    composable(Routes.LOGIN) {
        LoginScreen(
            container = container,
            appViewModel = appViewModel,
            onLoginSuccess = onLoginSuccess,
        )
    }
}

@Composable
fun LoginScreen(
    container: AppContainer,
    appViewModel: AppViewModel,
    onLoginSuccess: (LoginOutcome) -> Unit,
    modifier: Modifier = Modifier,
) {
    val viewModel: LoginViewModel = viewModel(
        factory = LoginViewModelFactory(container, appViewModel),
    )
    val ui by viewModel.ui.collectAsState()
    val pendingToast by viewModel.pendingToast.collectAsState()

    LaunchedEffect(ui.outcome) {
        val outcome = ui.outcome ?: return@LaunchedEffect
        if (outcome == LoginOutcome.HOME) {
            // Hand the welcome / settings-sync toast to Home, which shows
            // it after navigation (one toast at a time, 2200 ms).
            HomeToastHandoff.pendingToast = pendingToast
        }
        onLoginSuccess(outcome)
    }

    Surface(
        modifier = modifier.fillMaxSize(),
        color = MaterialTheme.colorScheme.background,
    ) {
        // Footer pinned to the bottom (www `mt-auto`): the logo + fields
        // scroll above it on small screens / with the keyboard open,
        // the footer itself stays put. The 448dp column is centred.
        Box(
            modifier = Modifier.fillMaxSize(),
            contentAlignment = Alignment.TopCenter,
        ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .widthIn(max = 448.dp)
                .padding(horizontal = 24.dp)
                .padding(top = 56.dp, bottom = 40.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Box(
                modifier = Modifier
                    .weight(1f)
                    .verticalScroll(rememberScrollState()),
                contentAlignment = Alignment.TopCenter,
            ) {
            Column(
                modifier = Modifier.fillMaxWidth(),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                // Logo block: concentric soft circles + M-logo + title + subtitle.
                Box(contentAlignment = Alignment.Center, modifier = Modifier.size(96.dp)) {
                    Surface(
                        color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.15f),
                        shape = CircleShape,
                        modifier = Modifier.size(96.dp),
                    ) {}
                    Surface(
                        color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.15f),
                        shape = CircleShape,
                        modifier = Modifier.size(76.dp),
                    ) {}
                    MLogo(logoSize = 64.dp, color = MaterialTheme.colorScheme.primaryContainer)
                }
                Spacer(Modifier.height(16.dp))
                Text(
                    text = "Meta VPN",
                    // www: 26sp bold (the old 20sp headlineMedium was visibly smaller).
                    style = MaterialTheme.typography.headlineMedium.copy(
                        fontSize = 26.sp,
                        fontWeight = FontWeight.Bold,
                    ),
                    color = MaterialTheme.colorScheme.onSurface,
                )
                Spacer(Modifier.height(6.dp))
                Text(
                    text = "اینترنت آزاد، امن و پرسرعت — در یک لمس",
                    // www: 13sp.
                    style = MaterialTheme.typography.bodyMedium.copy(fontSize = 13.sp),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    textAlign = TextAlign.Center,
                )

                Spacer(Modifier.height(40.dp))
                Column(modifier = Modifier.fillMaxWidth()) {
                    Text(
                        text = "نام کاربری",
                        style = MaterialTheme.typography.labelLarge,
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                    Spacer(Modifier.height(6.dp))
                    OutlinedTextField(
                        value = ui.username,
                        onValueChange = viewModel::setUsername,
                        placeholder = { Text("نام کاربری") },
                        singleLine = true,
                        enabled = !ui.submitting,
                        keyboardOptions = KeyboardOptions(
                            keyboardType = KeyboardType.Text,
                            imeAction = ImeAction.Next,
                        ),
                        // Visual gate 2026-12-09: NO fixed height here.
                        // A 48dp M3 OutlinedTextField clips its text
                        // horizontally in RTL («نام کاربری» → «نام کارب…»;
                        // probe login-field-probe.png: 48dp clips, 56dp
                        // renders whole — same as the change-password
                        // fields, which never set a height). M3 default
                        // 56dp, 12dp radius, white (light) / faint-white
                        // (dark) fill, hairline border.
                        shape = RoundedCornerShape(12.dp),
                        colors = loginFieldColors(),
                        modifier = Modifier.fillMaxWidth(),
                    )
                    Spacer(Modifier.height(16.dp))
                    Text(
                        text = "رمز عبور",
                        style = MaterialTheme.typography.labelLarge,
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                    Spacer(Modifier.height(6.dp))
                    OutlinedTextField(
                        value = ui.password,
                        onValueChange = viewModel::setPassword,
                        placeholder = { Text("رمز عبور") },
                        singleLine = true,
                        enabled = !ui.submitting,
                        visualTransformation = if (ui.passwordVisible) {
                            VisualTransformation.None
                        } else {
                            PasswordVisualTransformation()
                        },
                        trailingIcon = {
                            IconButton(onClick = viewModel::togglePasswordVisibility) {
                                Icon(
                                    imageVector = if (ui.passwordVisible) {
                                        Icons.Filled.VisibilityOff
                                    } else {
                                        Icons.Filled.Visibility
                                    },
                                    contentDescription = if (ui.passwordVisible) {
                                        "پنهان کردن رمز عبور"
                                    } else {
                                        "نمایش رمز عبور"
                                    },
                                )
                            }
                        },
                        keyboardOptions = KeyboardOptions(
                            keyboardType = KeyboardType.Password,
                            imeAction = ImeAction.Done,
                        ),
                        keyboardActions = KeyboardActions(
                            onDone = { viewModel.submit(force = false) },
                        ),
                        shape = RoundedCornerShape(12.dp),
                        colors = loginFieldColors(),
                        // No fixed height — see the username field above
                        // (48dp clips RTL text in M3 fields).
                        modifier = Modifier.fillMaxWidth(),
                    )
                    Spacer(Modifier.height(16.dp))
                    Button(
                        onClick = { viewModel.submit(force = false) },
                        enabled = !ui.submitting,
                        colors = ButtonDefaults.buttonColors(
                            containerColor = MaterialTheme.colorScheme.primaryContainer,
                            contentColor = Color.White,
                        ),
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(48.dp),
                    ) {
                        Text(
                            text = if (ui.submitting) "در حال ورود..." else "ورود",
                            style = MaterialTheme.typography.labelLarge,
                        )
                    }
                    if (ui.error != null) {
                        Spacer(Modifier.height(12.dp))
                        Text(
                            text = ui.error!!,
                            // www: 13sp medium.
                            style = MaterialTheme.typography.bodyMedium.copy(fontSize = 13.sp),
                            color = MaterialTheme.colorScheme.error,
                            textAlign = TextAlign.Center,
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }
                    if (ui.showForceLogin) {
                        Spacer(Modifier.height(12.dp))
                        Button(
                            onClick = { viewModel.submit(force = true) },
                            enabled = !ui.submitting,
                            colors = ButtonDefaults.buttonColors(
                                containerColor = MaterialTheme.colorScheme.errorContainer.copy(
                                    alpha = 0.3f,
                                ),
                                contentColor = MaterialTheme.colorScheme.error,
                            ),
                            shape = RoundedCornerShape(12.dp),
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(44.dp),
                        ) {
                            Text(
                                text = "خروج از دستگاه‌های دیگر و ورود",
                                style = MaterialTheme.typography.labelLarge,
                            )
                        }
                    }
                }
            }
            }

            Spacer(Modifier.height(40.dp))
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Text(
                    text = "اتصال مستقیم به سرور متا",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(Modifier.height(6.dp))
                Text(
                    text = "نسخه $APP_VERSION_FA",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        }
    }
}

/** Login field colours (www): filled, hairline border, accent on focus. */
@Composable
private fun loginFieldColors() = OutlinedTextFieldDefaults.colors(
    unfocusedContainerColor = MaterialTheme.colorScheme.surfaceContainerLowest,
    focusedContainerColor = MaterialTheme.colorScheme.surfaceContainerLowest,
    disabledContainerColor = MaterialTheme.colorScheme.surfaceContainerLowest,
    unfocusedBorderColor = MaterialTheme.colorScheme.outlineVariant,
    focusedBorderColor = MaterialTheme.colorScheme.primary,
    disabledBorderColor = MaterialTheme.colorScheme.outlineVariant,
    cursorColor = MaterialTheme.colorScheme.primary,
)
