package com.meta.vpn.ui.messages

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.NavController
import androidx.navigation.NavGraphBuilder
import androidx.navigation.NavGraph.Companion.findStartDestination
import androidx.navigation.compose.composable
import com.meta.vpn.di.AppContainer
import com.meta.vpn.ui.AppViewModel
import com.meta.vpn.ui.navigation.Routes
import kotlinx.coroutines.launch

/**
 * Navigation wiring for the Messages inbox + dialog overlay (SPEC
 * §2.7). The coordinator (which owns `MetaNavHost` / `MainActivity`)
 * calls [messagesGraph] inside the NavHost and places
 * [DialogOverlayHost] above the NavHost in the same root `Box`.
 *
 * Shared-instance rule: ONE [MessagesViewModel] serves the inbox
 * route, the dialog overlay host AND the Home banner
 * (`com.meta.vpn.ui.messages.HomeBanner`). The coordinator creates it
 * once at NavHost scope with [rememberMessagesViewModel] and passes
 * the same instance everywhere — a second instance would split the
 * dialog queue / banner pinning in two.
 *
 * ```kotlin
 * val navController = rememberNavController()
 * val messagesViewModel = rememberMessagesViewModel(container)
 * // Inside the NavHost builder (coordinator-owned):
 * messagesGraph(navController, messagesViewModel, appViewModel)
 * // Above the NavHost, in the same root Box:
 * DialogOverlayHost(
 *     viewModel = messagesViewModel,
 *     canShow = currentRoute !in setOf(Routes.MESSAGES, Routes.FORCED_UPDATE, Routes.MAINTENANCE)
 *         && !tourActive,
 * )
 * ```
 * (The exact `MetaNavHost` graph-extension plumbing is the
 * coordinator's; the snippet above shows the intended shape. The
 * dialog gate — never over the tour / forced-update / maintenance
 * screens, never over the inbox itself — is SPEC §2.7.2.)
 */
@Composable
fun rememberMessagesViewModel(container: AppContainer): MessagesViewModel {
    val context = androidx.compose.ui.platform.LocalContext.current.applicationContext
    return viewModel(factory = MessagesViewModelFactory(container, context))
}

/**
 * Registers the `messages` route. The inbox is a bottom-nav tab; the
 * header back button goes to Settings (SPEC §2.7.1). The unread badge
 * on the bottom nav is synced through [appViewModel] after every
 * successful refresh.
 */
fun NavGraphBuilder.messagesGraph(
    navController: NavController,
    viewModel: MessagesViewModel,
    appViewModel: AppViewModel,
) {
    composable(Routes.MESSAGES) {
        val scope = rememberCoroutineScope()
        val uiState by viewModel.state.collectAsState()
        // Keep the bottom-nav badge in step with the inbox: any unread
        // change re-reads the server count (one extra GET per change).
        LaunchedEffect(uiState.unreadCount) {
            scope.launch { appViewModel.refreshNotifications() }
        }
        MessagesScreen(
            viewModel = viewModel,
            onBack = {
                navController.navigate(Routes.SETTINGS) { launchSingleTop = true }
            },
            onNavigateHome = {
                navController.navigate(Routes.HOME) {
                    popUpTo(navController.graph.findStartDestination().id) { saveState = true }
                    launchSingleTop = true
                    restoreState = true
                }
            },
            onInboxRefreshed = {
                scope.launch { appViewModel.refreshNotifications() }
            },
        )
    }
}

/**
 * Dialog-message overlay host (SPEC §2.7.2, z 110). Place above the
 * NavHost; renders the pending dialog only while [canShow] is true.
 * While false the dialog is PARKED in the ViewModel (never marked
 * read) and returns when the gate re-opens — e.g. a dialog that was
 * showing when the tour started comes back right after the tour ends
 * (the tour host flips `canShow` back to true and this host calls
 * `onDialogAllowedChanged(true)`, which re-checks the queue).
 *
 * The host itself does not decide the gate: the coordinator computes
 * `canShow` from the current route + tour / update / maintenance
 * state (see the KDoc on [messagesGraph]).
 */
@Composable
fun DialogOverlayHost(
    viewModel: MessagesViewModel,
    canShow: Boolean,
    modifier: Modifier = Modifier,
) {
    LaunchedEffect(canShow) {
        viewModel.onDialogAllowedChanged(canShow)
    }
    if (!canShow) return
    val uiState by viewModel.state.collectAsState()
    val dialog = uiState.dialog ?: return
    Box(modifier = modifier.fillMaxSize()) {
        DialogMessageDialog(
            item = dialog,
            showResellerNote = uiState.dialogResellerNote,
            onDismiss = { viewModel.dismissDialog() },
            onAction = { viewModel.dialogAction() },
        )
    }
}
