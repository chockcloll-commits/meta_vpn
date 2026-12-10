package com.meta.vpn.ui.profile

import android.content.Intent
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ChevronLeft
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.GroupAdd
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Password
import androidx.compose.material.icons.filled.PowerSettingsNew
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.filled.WorkspacePremium
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.NavController
import androidx.navigation.NavGraphBuilder
import androidx.navigation.NavType
import androidx.navigation.compose.composable
import androidx.navigation.navArgument
import com.meta.vpn.di.AppContainer
import com.meta.vpn.ui.AppViewModel
import com.meta.vpn.ui.common.APP_VERSION_FA
import com.meta.vpn.ui.navigation.Routes
import com.meta.vpn.ui.settings.AppHeader
import com.meta.vpn.ui.settings.MetaToast
import com.meta.vpn.ui.settings.SettingsCard
import com.meta.vpn.ui.settings.SettingsRow

/**
 * Profile graph (SPEC §1.1, §2.6, §2.10).
 *
 * MERGE NOTE for the coordinator: call [profileGraph] from MetaNavHost
 * and REMOVE the placeholder `composable(Routes.PROFILE)` entry there —
 * registering the same route twice crashes navigation at runtime.
 * Change-password lives here (reached from Profile AND Settings;
 * `from` records the origin for the back button).
 */
fun NavGraphBuilder.profileGraph(
    appViewModel: AppViewModel,
    container: AppContainer,
    navController: NavController,
) {
    composable(Routes.PROFILE) {
        val vm: ProfileViewModel = viewModel(
            factory = ProfileViewModelFactory(container, appViewModel),
        )
        ProfileScreen(viewModel = vm, navController = navController)
    }
    composable(
        route = CHANGE_PASSWORD_ROUTE_PATTERN,
        arguments = listOf(
            navArgument("from") {
                type = NavType.StringType
                defaultValue = "profile"
            },
        ),
    ) { entry ->
        val from = entry.arguments?.getString("from") ?: "profile"
        val vm: ChangePasswordViewModel = viewModel(
            factory = ChangePasswordViewModelFactory(container.repository),
        )
        ChangePasswordScreen(
            viewModel = vm,
            onBack = { navController.popBackStack() },
            onSuccess = {
                // Back to Profile (SPEC §2.10), carrying the success toast.
                val popped = navController.popBackStack(Routes.PROFILE, inclusive = false)
                if (!popped) {
                    navController.navigate(Routes.PROFILE) {
                        navController.currentDestination?.id?.let { popUpTo(it) { inclusive = true } }
                    }
                }
                navController.currentBackStackEntry?.savedStateHandle?.set(
                    "toast", "رمز عبور با موفقیت تغییر کرد",
                )
            },
        )
    }
}

@Composable
fun ProfileScreen(
    viewModel: ProfileViewModel,
    navController: NavController,
    modifier: Modifier = Modifier,
) {
    val profile by viewModel.profile.collectAsState()
    val identity by viewModel.identity.collectAsState()
    val loggedIn by viewModel.loggedIn.collectAsState()
    val selectedCountry by viewModel.selectedCountry.collectAsState()
    val redeemCode by viewModel.redeemCode.collectAsState()
    val redeemSubmitting by viewModel.redeemSubmitting.collectAsState()
    val inviteEnabled by viewModel.inviteEnabled.collectAsState()
    val inviteRewardGb by viewModel.inviteRewardGb.collectAsState()
    val myInviteCode by viewModel.myInviteCode.collectAsState()
    val inviteCodeLoading by viewModel.inviteCodeLoading.collectAsState()
    val inviteRedeemCode by viewModel.inviteRedeemCode.collectAsState()
    val inviteRedeemSubmitting by viewModel.inviteRedeemSubmitting.collectAsState()
    val toast by viewModel.toast.message.collectAsState()
    val clipboard = LocalClipboardManager.current
    val context = LocalContext.current

    // Toast carried back from the change-password screen.
    val entry = navController.currentBackStackEntry
    val pendingToast by (entry?.savedStateHandle?.getStateFlow("toast", "")?.collectAsState()
        ?: remember { mutableStateOf("") })
    LaunchedEffect(pendingToast) {
        if (pendingToast.isNotBlank()) {
            viewModel.toast.show(pendingToast)
            entry?.savedStateHandle?.set("toast", "")
        }
    }
    LaunchedEffect(Unit) {
        viewModel.logoutEvent.collect {
            navController.navigate(Routes.LOGIN) {
                popUpTo(navController.graph.startDestinationId) { inclusive = true }
            }
        }
    }

    val unlimited = isUnlimited(profile)
    val fraction = usageFraction(profile)

    Column(modifier = modifier.fillMaxSize()) {
        AppHeader(title = "Meta", subtitle = "پروفایل")
        Box(modifier = Modifier.weight(1f)) {
            LazyColumn(
                modifier = Modifier
                    .fillMaxWidth()
                    .widthIn(max = 448.dp)
                    .align(Alignment.TopCenter),
                contentPadding = PaddingValues(
                    start = 20.dp, end = 20.dp, top = 12.dp, bottom = 24.dp,
                ),
                verticalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                // -- 1. Account hero card --------------------------------
                item {
                    Surface(
                        color = MaterialTheme.colorScheme.surfaceContainerLowest,
                        shape = RoundedCornerShape(16.dp),
                        tonalElevation = 1.dp,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Column(modifier = Modifier.padding(16.dp)) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Box(
                                    modifier = Modifier
                                        .size(48.dp)
                                        .clip(CircleShape)
                                        .background(MaterialTheme.colorScheme.primaryContainer),
                                    contentAlignment = Alignment.Center,
                                ) {
                                    Text(
                                        text = avatarLetter(identity),
                                        style = MaterialTheme.typography.titleMedium.copy(
                                            fontSize = 20.sp, fontWeight = FontWeight.Bold,
                                        ),
                                        color = MaterialTheme.colorScheme.onPrimaryContainer,
                                    )
                                }
                                Spacer(Modifier.width(12.dp))
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = identity ?: "",
                                        style = MaterialTheme.typography.titleMedium.copy(
                                            fontSize = 15.sp,
                                        ),
                                        color = MaterialTheme.colorScheme.onSurface,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                    Text(
                                        text = "حساب Meta VPN",
                                        style = MaterialTheme.typography.labelMedium,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                                Surface(
                                    color = MaterialTheme.colorScheme.surfaceContainer,
                                    shape = RoundedCornerShape(50),
                                ) {
                                    Text(
                                        text = statusChipText(profile, loggedIn),
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
                                    )
                                }
                            }
                            HorizontalDivider(
                                modifier = Modifier.padding(vertical = 12.dp),
                                color = MaterialTheme.colorScheme.outlineVariant,
                            )
                            // Subscription row.
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                androidx.compose.material3.Icon(
                                    Icons.Filled.WorkspacePremium,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.tertiary,
                                    modifier = Modifier.size(20.dp),
                                )
                                Spacer(Modifier.width(8.dp))
                                Text(
                                    text = "اشتراک",
                                    style = MaterialTheme.typography.labelLarge,
                                    color = MaterialTheme.colorScheme.onSurface,
                                )
                                Spacer(Modifier.width(8.dp))
                                Text(
                                    text = planText(profile, loggedIn),
                                    style = MaterialTheme.typography.labelMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    // Visual gate 2026-12-09: maxLines=1
                                    // clipped the plan to «…۷ روز ما…» —
                                    // the full «ماهانه — ۱۲.۵ گیگابایت،
                                    // ۷ روز مانده» never fit beside the
                                    // button. Wrap to 2 lines instead.
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.weight(1f),
                                )
                                // Login button: logged-out ONLY
                                // (showLoginButton). A logged-in user
                                // must never see «ورود / فعال‌سازی»
                                // next to their subscription.
                                if (showLoginButton(loggedIn)) {
                                    Spacer(Modifier.width(8.dp))
                                    Button(
                                        onClick = { navController.navigate(Routes.LOGIN) },
                                        colors = ButtonDefaults.buttonColors(
                                            containerColor = MaterialTheme.colorScheme.primaryContainer,
                                            contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
                                        ),
                                        shape = RoundedCornerShape(50),
                                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                                    ) {
                                        Text(
                                            text = "ورود / فعال‌سازی",
                                            style = MaterialTheme.typography.labelMedium.copy(
                                                fontWeight = FontWeight.Bold,
                                            ),
                                        )
                                    }
                                }
                            }
                            Spacer(Modifier.height(16.dp))
                            // Mini-stats grid (3 columns).
                            Row(modifier = Modifier.fillMaxWidth()) {
                                MiniStat(
                                    label = "مصرف این دوره",
                                    value = usedThisPeriodText(profile, loggedIn),
                                    modifier = Modifier.weight(1f),
                                )
                                MiniStat(
                                    label = "دستگاه‌ها",
                                    value = devicesText(profile, loggedIn),
                                    modifier = Modifier.weight(1f),
                                )
                                MiniStat(
                                    label = "سرور منتخب",
                                    value = if (!loggedIn) "—" else selectedCountry ?: "—",
                                    modifier = Modifier.weight(1f),
                                )
                            }
                            // Usage bar (only when logged in with a profile).
                            if (loggedIn && profile != null) {
                                Spacer(Modifier.height(16.dp))
                                if (!unlimited) {
                                    Box(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .height(8.dp)
                                            .clip(RoundedCornerShape(50))
                                            .background(MaterialTheme.colorScheme.surfaceContainer),
                                    ) {
                                        Box(
                                            modifier = Modifier
                                                .fillMaxWidth(fraction)
                                                .height(8.dp)
                                                .clip(RoundedCornerShape(50))
                                                .background(MaterialTheme.colorScheme.primary),
                                        )
                                    }
                                    Spacer(Modifier.height(8.dp))
                                }
                                Text(
                                    text = usageBarText(profile) ?: "",
                                    style = MaterialTheme.typography.labelMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    textAlign = TextAlign.Center,
                                    modifier = Modifier.fillMaxWidth(),
                                )
                            }
                            if (!loggedIn) {
                                Spacer(Modifier.height(12.dp))
                                Text(
                                    text = "پس از ورود به حساب، اشتراک و مصرف واقعی شما اینجا نمایش داده می‌شود",
                                    style = MaterialTheme.typography.labelMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    textAlign = TextAlign.Center,
                                    modifier = Modifier.fillMaxWidth(),
                                )
                            }
                        }
                    }
                }

                // -- 2. Invite friends («دعوت دوستان») ---------------------
                // Hidden ENTIRELY until the settings fetch confirms
                // invites are enabled (inviteEnabled == null while
                // loading → hidden too, never flashed).
                if (inviteVisible(inviteEnabled)) {
                    item {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(16.dp))
                                .background(
                                    Brush.linearGradient(
                                        colors = listOf(
                                            MaterialTheme.colorScheme.primaryContainer,
                                            MaterialTheme.colorScheme.secondaryContainer,
                                        ),
                                    ),
                                )
                                .padding(14.dp),
                        ) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Box(
                                    modifier = Modifier
                                        .size(40.dp)
                                        .clip(RoundedCornerShape(10.dp))
                                        .background(
                                            MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.6f),
                                        ),
                                    contentAlignment = Alignment.Center,
                                ) {
                                    androidx.compose.material3.Icon(
                                        Icons.Filled.GroupAdd,
                                        contentDescription = null,
                                        tint = MaterialTheme.colorScheme.primary,
                                        modifier = Modifier.size(22.dp),
                                    )
                                }
                                Spacer(Modifier.width(12.dp))
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = "دعوت از دوستان و هدیه حجم",
                                        style = MaterialTheme.typography.titleMedium.copy(fontSize = 13.sp),
                                        color = MaterialTheme.colorScheme.onSurface,
                                    )
                                    Text(
                                        text = inviteRewardText(inviteRewardGb),
                                        style = MaterialTheme.typography.labelMedium,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                            }
                        }
                    }

                    // -- 2b. My invite code (copy + share) ------------------
                    item {
                        Surface(
                            color = MaterialTheme.colorScheme.surfaceContainerLowest,
                            shape = RoundedCornerShape(12.dp),
                            tonalElevation = 1.dp,
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Column(modifier = Modifier.padding(12.dp)) {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Text(
                                        text = "کد دعوت من",
                                        style = MaterialTheme.typography.labelLarge,
                                        color = MaterialTheme.colorScheme.onSurface,
                                    )
                                    Spacer(Modifier.width(8.dp))
                                    Text(
                                        text = inviteCodeDisplay(myInviteCode, inviteCodeLoading),
                                        style = MaterialTheme.typography.titleMedium.copy(
                                            fontWeight = FontWeight.Bold,
                                        ),
                                        color = MaterialTheme.colorScheme.onSurface,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                        modifier = Modifier.weight(1f),
                                    )
                                    if (myInviteCode.isNullOrBlank() && !inviteCodeLoading) {
                                        TextButton(onClick = { viewModel.fetchMyInviteCode() }) {
                                            Text(text = "تلاش دوباره")
                                        }
                                    }
                                }
                                Spacer(Modifier.height(10.dp))
                                Row {
                                    OutlinedButton(
                                        onClick = {
                                            val code = myInviteCode ?: return@OutlinedButton
                                            clipboard.setText(AnnotatedString(code))
                                            viewModel.toast.show("کپی شد")
                                        },
                                        enabled = !myInviteCode.isNullOrBlank(),
                                        shape = RoundedCornerShape(10.dp),
                                        modifier = Modifier
                                            .weight(1f)
                                            .height(40.dp),
                                    ) {
                                        androidx.compose.material3.Icon(
                                            Icons.Filled.ContentCopy,
                                            contentDescription = null,
                                            modifier = Modifier.size(18.dp),
                                        )
                                        Spacer(Modifier.width(6.dp))
                                        Text(text = "کپی کد")
                                    }
                                    Spacer(Modifier.width(12.dp))
                                    OutlinedButton(
                                        onClick = {
                                            val code = myInviteCode ?: return@OutlinedButton
                                            val send = Intent(Intent.ACTION_SEND).apply {
                                                type = "text/plain"
                                                putExtra(Intent.EXTRA_TEXT, code)
                                            }
                                            context.startActivity(
                                                Intent.createChooser(send, "اشتراک‌گذاری کد دعوت"),
                                            )
                                        },
                                        enabled = !myInviteCode.isNullOrBlank(),
                                        shape = RoundedCornerShape(10.dp),
                                        modifier = Modifier
                                            .weight(1f)
                                            .height(40.dp),
                                    ) {
                                        androidx.compose.material3.Icon(
                                            Icons.Filled.Share,
                                            contentDescription = null,
                                            modifier = Modifier.size(18.dp),
                                        )
                                        Spacer(Modifier.width(6.dp))
                                        Text(text = "اشتراک‌گذاری")
                                    }
                                }
                            }
                        }
                    }

                    // -- 2c. Redeem a friend's invite code ------------------
                    // Separate from the gift-code entry below: invite
                    // codes and gift codes are different things.
                    item {
                        Surface(
                            color = MaterialTheme.colorScheme.surfaceContainerLowest,
                            shape = RoundedCornerShape(12.dp),
                            tonalElevation = 1.dp,
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Column(modifier = Modifier.padding(12.dp)) {
                                Text(
                                    text = "کد دعوت دوست",
                                    style = MaterialTheme.typography.labelLarge,
                                    color = MaterialTheme.colorScheme.onSurface,
                                )
                                Spacer(Modifier.height(8.dp))
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    OutlinedTextField(
                                        value = inviteRedeemCode,
                                        onValueChange = { viewModel.setInviteRedeemCode(it) },
                                        placeholder = {
                                            Text(
                                                text = "کد دعوت دوست خود را وارد کنید",
                                                style = MaterialTheme.typography.bodyMedium,
                                            )
                                        },
                                        singleLine = true,
                                        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                                        keyboardActions = KeyboardActions(onDone = { viewModel.redeemInvite() }),
                                        textStyle = MaterialTheme.typography.bodyMedium,
                                        modifier = Modifier.weight(1f),
                                    )
                                    Spacer(Modifier.width(12.dp))
                                    Button(
                                        onClick = { viewModel.redeemInvite() },
                                        enabled = !inviteRedeemSubmitting,
                                        colors = ButtonDefaults.buttonColors(
                                            containerColor = MaterialTheme.colorScheme.primary,
                                            contentColor = MaterialTheme.colorScheme.onPrimary,
                                        ),
                                        shape = RoundedCornerShape(10.dp),
                                        modifier = Modifier.height(40.dp),
                                    ) {
                                        Text(
                                            text = "ثبت کد",
                                            style = MaterialTheme.typography.labelLarge,
                                        )
                                    }
                                }
                            }
                        }
                    }
                }

                // -- 3. Gift-code redeem -------------------------------------
                // Relabelled «کد هدیه» (was confusingly «کد دعوت»):
                // this still calls the existing gift redeem only.
                item {
                    Surface(
                        color = MaterialTheme.colorScheme.surfaceContainerLowest,
                        shape = RoundedCornerShape(12.dp),
                        tonalElevation = 1.dp,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Column(modifier = Modifier.padding(12.dp)) {
                            Text(
                                text = "کد هدیه",
                                style = MaterialTheme.typography.labelLarge,
                                color = MaterialTheme.colorScheme.onSurface,
                            )
                            Spacer(Modifier.height(8.dp))
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                OutlinedTextField(
                                    value = redeemCode,
                                    onValueChange = { viewModel.setRedeemCode(it) },
                                    placeholder = {
                                        Text(
                                            text = "کد هدیه را وارد کنید",
                                            style = MaterialTheme.typography.bodyMedium,
                                        )
                                    },
                                    singleLine = true,
                                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                                    keyboardActions = KeyboardActions(onDone = { viewModel.redeem() }),
                                    textStyle = MaterialTheme.typography.bodyMedium,
                                    modifier = Modifier.weight(1f),
                                )
                                Spacer(Modifier.width(12.dp))
                                Button(
                                    onClick = { viewModel.redeem() },
                                    enabled = !redeemSubmitting,
                                    colors = ButtonDefaults.buttonColors(
                                        containerColor = MaterialTheme.colorScheme.primary,
                                        contentColor = MaterialTheme.colorScheme.onPrimary,
                                    ),
                                    shape = RoundedCornerShape(10.dp),
                                    modifier = Modifier.height(40.dp),
                                ) {
                                    Text(
                                        text = "ثبت کد",
                                        style = MaterialTheme.typography.labelLarge,
                                    )
                                }
                            }
                        }
                    }
                }

                // -- 4. Grouped rows ---------------------------------------
                item {
                    SettingsCard {
                        SettingsRow(
                            title = "تغییر رمز عبور",
                            subtitle = "به‌روزرسانی رمز ورود و کلید اتصال امن",
                            leadingIcon = {
                                androidx.compose.material3.Icon(
                                    Icons.Filled.Password,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.size(20.dp),
                                )
                            },
                            endContent = {
                                // Forward chevron in RTL (chevron_left) —
                                // ArrowBack points the wrong way here: it
                                // reads as "go back", not "go forward".
                                androidx.compose.material3.Icon(
                                    Icons.Filled.ChevronLeft,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            },
                            onClick = { navController.navigate(changePasswordRoute("profile")) },
                        )
                        HorizontalDivider(
                            modifier = Modifier.padding(horizontal = 16.dp),
                            color = MaterialTheme.colorScheme.outlineVariant,
                        )
                        SettingsRow(
                            title = "درباره Meta VPN",
                            subtitle = "طراحی شده با پروتکل‌های نسل جدید ضد فیلتر",
                            leadingIcon = {
                                androidx.compose.material3.Icon(
                                    Icons.Filled.Info,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.size(20.dp),
                                )
                            },
                            endContent = {
                                Text(
                                    text = "نسخه $APP_VERSION_FA",
                                    style = MaterialTheme.typography.labelMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            },
                        )
                    }
                }

                // -- 5. Logout ---------------------------------------------
                item {
                    Button(
                        onClick = { viewModel.logout() },
                        colors = ButtonDefaults.buttonColors(
                            containerColor = MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.3f),
                            contentColor = MaterialTheme.colorScheme.error,
                        ),
                        shape = RoundedCornerShape(8.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(48.dp),
                    ) {
                        androidx.compose.material3.Icon(
                            Icons.Filled.PowerSettingsNew,
                            contentDescription = null,
                            modifier = Modifier.size(20.dp),
                        )
                        Spacer(Modifier.width(8.dp))
                        Text(
                            text = "خروج از حساب کاربری",
                            style = MaterialTheme.typography.labelLarge.copy(
                                fontWeight = FontWeight.Bold,
                            ),
                        )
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

@Composable
private fun MiniStat(label: String, value: String, modifier: Modifier = Modifier) {
    Column(
        modifier = modifier,
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Spacer(Modifier.height(4.dp))
        Text(
            text = value,
            style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold),
            color = MaterialTheme.colorScheme.onSurface,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}
