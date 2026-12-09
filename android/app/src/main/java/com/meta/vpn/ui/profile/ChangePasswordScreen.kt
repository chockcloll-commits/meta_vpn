package com.meta.vpn.ui.profile

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.meta.vpn.ui.settings.SubHeader

/**
 * Change-password screen (SPEC §2.10). Route pattern + helper live
 * here so both entry points (Settings row, Profile row) share one
 * destination; `from` records the origin.
 */
const val CHANGE_PASSWORD_ROUTE_PATTERN = "changePassword?from={from}"

fun changePasswordRoute(from: String): String = "changePassword?from=$from"

@Composable
fun ChangePasswordScreen(
    viewModel: ChangePasswordViewModel,
    onBack: () -> Unit,
    onSuccess: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val current by viewModel.current.collectAsState()
    val newPassword by viewModel.newPassword.collectAsState()
    val confirm by viewModel.confirm.collectAsState()
    val error by viewModel.error.collectAsState()
    val submitting by viewModel.submitting.collectAsState()

    LaunchedEffect(Unit) {
        viewModel.success.collect { onSuccess() }
    }

    Column(modifier = modifier.fillMaxSize()) {
        SubHeader(title = "Meta", subtitle = "تغییر رمز عبور", onBack = onBack)
        LazyColumn(
            modifier = Modifier
                .fillMaxWidth()
                .widthIn(max = 448.dp)
                .align(Alignment.CenterHorizontally),
            contentPadding = PaddingValues(
                start = 20.dp, end = 20.dp, top = 12.dp, bottom = 24.dp,
            ),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            item {
                PasswordField(
                    value = current,
                    onValueChange = { viewModel.setCurrent(it) },
                    label = "رمز عبور فعلی",
                    placeholder = "رمز عبور فعلی",
                    onSubmit = { viewModel.submit() },
                )
            }
            item {
                PasswordField(
                    value = newPassword,
                    onValueChange = { viewModel.setNew(it) },
                    label = "رمز عبور جدید",
                    placeholder = "حداقل ۴ کاراکتر",
                    onSubmit = { viewModel.submit() },
                )
            }
            item {
                PasswordField(
                    value = confirm,
                    onValueChange = { viewModel.setConfirm(it) },
                    label = "تکرار رمز عبور جدید",
                    placeholder = "رمز عبور جدید را دوباره وارد کنید",
                    onSubmit = { viewModel.submit() },
                )
            }
            item {
                Button(
                    onClick = { viewModel.submit() },
                    enabled = !submitting,
                    colors = ButtonDefaults.buttonColors(
                        containerColor = MaterialTheme.colorScheme.primaryContainer,
                        contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
                    ),
                    shape = androidx.compose.foundation.shape.RoundedCornerShape(10.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(48.dp),
                ) {
                    Text(
                        text = if (submitting) "در حال تغییر..." else "تغییر رمز عبور",
                        style = MaterialTheme.typography.labelLarge,
                    )
                }
            }
            if (error != null) {
                item {
                    Text(
                        text = error!!,
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.error,
                        textAlign = TextAlign.Center,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            }
            item {
                Text(
                    text = "پس از تغییر رمز، با همان حساب وارد می‌مانید؛ برای ورودهای بعدی از رمز جدید استفاده کنید.",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        }
    }
}

@Composable
private fun PasswordField(
    value: String,
    onValueChange: (String) -> Unit,
    label: String,
    placeholder: String,
    onSubmit: () -> Unit,
) {
    var visible by remember { mutableStateOf(false) }
    OutlinedTextField(
        value = value,
        onValueChange = onValueChange,
        label = { Text(text = label, style = MaterialTheme.typography.bodyMedium) },
        placeholder = { Text(text = placeholder, style = MaterialTheme.typography.bodyMedium) },
        singleLine = true,
        visualTransformation = if (visible) VisualTransformation.None
        else PasswordVisualTransformation(),
        trailingIcon = {
            IconButton(onClick = { visible = !visible }) {
                Icon(
                    imageVector = if (visible) Icons.Filled.VisibilityOff else Icons.Filled.Visibility,
                    contentDescription = if (visible) "پنهان کردن رمز عبور" else "نمایش رمز عبور",
                )
            }
        },
        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
        keyboardActions = KeyboardActions(onDone = { onSubmit() }),
        textStyle = MaterialTheme.typography.bodyMedium,
        shape = androidx.compose.foundation.shape.RoundedCornerShape(12.dp),
        modifier = Modifier.fillMaxWidth(),
    )
}
