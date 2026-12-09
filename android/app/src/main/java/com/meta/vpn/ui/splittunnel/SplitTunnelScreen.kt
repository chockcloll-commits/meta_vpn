package com.meta.vpn.ui.splittunnel

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.NavController
import androidx.navigation.NavGraphBuilder
import androidx.navigation.compose.composable
import com.meta.vpn.di.AppContainer
import com.meta.vpn.ui.AppViewModel
import com.meta.vpn.ui.BaseViewModel
import com.meta.vpn.ui.navigation.Routes
import com.meta.vpn.ui.settings.EmptyStateText
import com.meta.vpn.ui.settings.MetaToast
import com.meta.vpn.ui.settings.SubHeader

/**
 * Split-tunneling graph (SPEC §1.1, §2.8).
 *
 * MERGE NOTE for the coordinator: call [splitTunnelGraph] from
 * MetaNavHost and REMOVE the placeholder
 * `composable(Routes.SPLIT_TUNNEL)` entry there — registering the same
 * route twice crashes navigation at runtime.
 */
fun NavGraphBuilder.splitTunnelGraph(
    @Suppress("unused") appViewModel: AppViewModel,
    container: AppContainer,
    navController: NavController,
) {
    composable(Routes.SPLIT_TUNNEL) {
        val vm: SplitTunnelViewModel = viewModel(
            factory = SplitTunnelViewModelFactory(container),
        )
        SplitTunnelScreen(
            viewModel = vm,
            onBack = { navController.popBackStack() },
        )
    }
}

@Composable
fun SplitTunnelScreen(
    viewModel: SplitTunnelViewModel,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val appsState by viewModel.appsState.collectAsState()
    val selected by viewModel.selected.collectAsState()
    val query by viewModel.query.collectAsState()
    val toast by viewModel.toast.message.collectAsState()

    Column(modifier = modifier.fillMaxSize()) {
        SubHeader(title = "تونل دوگانه", onBack = onBack, showLogo = false)
        Box(modifier = Modifier.weight(1f)) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .widthIn(max = 448.dp)
                    .align(Alignment.TopCenter)
                    .padding(horizontal = 20.dp),
            ) {
                Text(
                    text = "اپ‌هایی که انتخاب می‌کنید از بیرون فیلترشکن وصل می‌شوند — برای اپ‌های بانکی و ایرانی. تغییر لیست در اتصال بعدی اعمال می‌شود؛ اگر الان متصل هستید، اتصال برای اعمال لیست تازه دوباره برقرار می‌شود.",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(vertical = 12.dp),
                )
                OutlinedTextField(
                    value = query,
                    onValueChange = { viewModel.setQuery(it) },
                    placeholder = {
                        Text(text = "جستجوی اپ...", style = MaterialTheme.typography.bodyMedium)
                    },
                    leadingIcon = {
                        Icon(
                            Icons.Filled.Search,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    },
                    singleLine = true,
                    textStyle = MaterialTheme.typography.bodyMedium,
                    shape = androidx.compose.foundation.shape.RoundedCornerShape(12.dp),
                    modifier = Modifier.fillMaxWidth(),
                )
                Spacer(Modifier.height(8.dp))
                when (val state = appsState) {
                    is BaseViewModel.UiState.Loading -> {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(top = 48.dp),
                            contentAlignment = Alignment.Center,
                        ) {
                            CircularProgressIndicator(color = MaterialTheme.colorScheme.primary)
                        }
                    }
                    is BaseViewModel.UiState.Error -> {
                        // Tapping retries the PackageManager query (same
                        // tap-to-retry pattern as the inbox error state).
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable { viewModel.load() },
                            contentAlignment = Alignment.Center,
                        ) {
                            EmptyStateText("دریافت لیست اپ‌ها ممکن نشد؛ دوباره تلاش کنید.")
                        }
                    }
                    is BaseViewModel.UiState.Success -> {
                        val q = query.trim().lowercase()
                        val visible = if (q.isEmpty()) {
                            state.data
                        } else {
                            state.data.filter {
                                it.label.lowercase().contains(q) ||
                                    it.packageName.lowercase().contains(q)
                            }
                        }
                        if (visible.isEmpty()) {
                            EmptyStateText("اپی با این مشخصات یافت نشد")
                        } else {
                            LazyColumn(
                                modifier = Modifier.fillMaxSize(),
                                contentPadding = PaddingValues(bottom = 24.dp),
                            ) {
                                items(visible, key = { it.packageName }) { app ->
                                    val on = selected.contains(app.packageName)
                                    Row(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .clickable { viewModel.toggle(app.packageName, !on) }
                                            .padding(vertical = 8.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                    ) {
                                        Column(modifier = Modifier.weight(1f)) {
                                            Text(
                                                text = app.label,
                                                style = MaterialTheme.typography.bodyMedium,
                                                color = MaterialTheme.colorScheme.onSurface,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis,
                                            )
                                            Text(
                                                text = app.packageName,
                                                style = MaterialTheme.typography.labelMedium,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis,
                                                textAlign = TextAlign.Left,
                                            )
                                        }
                                        Spacer(Modifier.width(12.dp))
                                        Checkbox(
                                            checked = on,
                                            onCheckedChange = { viewModel.toggle(app.packageName, it) },
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }
            if (toast != null) {
                MetaToast(
                    message = toast!!,
                    modifier = Modifier
                        .align(Alignment.TopCenter)
                        .padding(top = 12.dp),
                )
            }
        }
    }
}
