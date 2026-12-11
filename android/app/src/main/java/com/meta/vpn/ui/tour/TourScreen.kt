package com.meta.vpn.ui.tour

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.NavController
import androidx.navigation.NavGraphBuilder
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import com.meta.vpn.di.AppContainer
import com.meta.vpn.ui.messages.toFaDigits
import com.meta.vpn.ui.navigation.Routes

/**
 * First-run tour overlay (SPEC §2.11).
 *
 * The tour is an OVERLAY above the NavHost, not a screen: the
 * coordinator places [TourOverlayHost] above the NavHost in the same
 * root `Box` (see [tourGraph] KDoc for the exact wiring). Each step
 * navigates the NavHost underneath to the step's screen; the overlay
 * (dim + highlight ring + bottom card) stays mounted across those
 * navigations.
 *
 * Highlight ring: the target screens report their target bounds
 * through [LocalTourAnchors] (see [Modifier.tourAnchor]), keyed by
 * [TourAnchor] — NOT by step index (the 4 steps reordered 2026-12-10,
 * so step N and anchor N are different things). Home reports the
 * power button, Servers the first pinned row and the header buttons,
 * Settings the theme segmented control. When a target has not
 * reported (yet), the tour still works — dim + card, no ring — and
 * the ring appears as soon as the target lays out
 * (`onGloballyPositioned` re-fires on scroll / resize / rotation, so
 * the ring tracks the target).
 *
 * Ring proof: the screenshot gate renders EVERY step with a reported
 * target rect (tour-step0..3) — a step whose test passes null bounds
 * proves nothing about its ring (that is how the old theme step
 * shipped a tour-step2-dark.png with no ring: the harness never
 * supplied bounds for it, while the step-0 test did).
 */

// -- Anchor registry (shared between the tour host and the target screens) --

/** Holds the latest root-relative bounds per tour step, reported by the target screens. */
class TourAnchorState {
    private val _bounds = androidx.compose.runtime.mutableStateMapOf<Int, Rect>()
    /** Report [bounds] for a [TourAnchor] id (NOT a step index). */
    fun report(anchor: Int, bounds: Rect) {
        _bounds[anchor] = bounds
    }
    fun boundsFor(anchor: Int): Rect? = _bounds[anchor]
    fun clear(anchor: Int) {
        _bounds.remove(anchor)
    }
}

val LocalTourAnchors =
    androidx.compose.runtime.compositionLocalOf<TourAnchorState?> { null }

/**
 * Attach to a tour step's target (power button, first pinned row,
 * theme segmented control, Servers header buttons). Reports the
 * target's root-relative bounds so the overlay can draw the highlight
 * ring around it. The bounds are in the window root's coordinates —
 * the overlay host must live in the same root `Box` as the NavHost
 * for them to line up. [anchor] is a [TourAnchor] id, NOT a step index.
 */
@Composable
fun Modifier.tourAnchor(anchor: Int): Modifier {
    val anchors = LocalTourAnchors.current
    if (anchors == null) return this
    return this.onGloballyPositioned { coords: LayoutCoordinates ->
        anchors.report(anchor, coords.boundsInRoot())
    }
}

// -- Overlay ----------------------------------------------------------------

/**
 * The tour overlay: dim (taps on it do NOTHING — they must not end
 * the tour, SPEC §2.11), highlight ring around [targetBounds] when
 * known, bottom card with step label, dots, text and
 * «رد کردن» / «بعدی» / «تمام».
 *
 * @param stepIndex current step (0..3); [onNext] advances or finishes
 *   on the last step; [onSkip] finishes immediately.
 */
@Composable
fun TourOverlay(
    stepIndex: Int,
    targetBounds: Rect?,
    onNext: () -> Unit,
    onSkip: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val step = TOUR_STEPS.getOrNull(stepIndex) ?: return
    Box(modifier = modifier.fillMaxSize()) {
        // Dim: consumes every tap (blocks interaction with the screen
        // below) and does nothing with it — a dim tap must NOT finish
        // the tour (recorded 2026-12-09 bug).
        val dimClick = Modifier
            .fillMaxSize()
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
            ) { /* intentionally no-op */ }
        if (targetBounds == null) {
            Box(
                modifier = dimClick.background(Color.Black.copy(alpha = 0.6f)),
            )
        } else {
            // Highlight ring: drawn in this same Canvas, in PHYSICAL
            // coordinates, like the spotlight hole — never as a Box
            // child with Modifier.offset. The old Box version was
            // placed by its parent at TopStart (= top-right in RTL)
            // and the offset landed mirrored (ring-left =
            // width − ringWidth − offsetX), so round 39's step-2 ring
            // sat over the Meta title instead of the header buttons
            // while the hole was correct. Canvas coordinates have no
            // layout direction, so the ring lands exactly on the
            // target rect in RTL, in both themes, at every step.
            val ringColor = MaterialTheme.colorScheme.primary
            Canvas(modifier = dimClick) {
                val dim = Color.Black.copy(alpha = 0.6f)
                val pad = 8.dp.toPx()
                val left = (targetBounds.left - pad).coerceAtLeast(0f)
                val top = (targetBounds.top - pad).coerceAtLeast(0f)
                val right = (targetBounds.right + pad).coerceAtMost(size.width)
                val bottom = (targetBounds.bottom + pad).coerceAtMost(size.height)
                // Four strips around the target — a spotlight without
                // blend modes (no heavy blur, no layer tricks).
                drawRect(dim, topLeft = Offset(0f, 0f), size = Size(size.width, top))
                drawRect(dim, topLeft = Offset(0f, bottom), size = Size(size.width, size.height - bottom))
                drawRect(dim, topLeft = Offset(0f, top), size = Size(left, bottom - top))
                drawRect(dim, topLeft = Offset(right, top), size = Size(size.width - right, bottom - top))
                // Ring: same geometry the old Box border occupied
                // (2dp stroke, 12dp outer corner radius, 8dp pad
                // around the target). A Stroke is centred on its
                // path, so the path is inset by half the stroke and
                // the radius reduced by the same amount — the ring's
                // outer edge still sits exactly on the pad rect.
                val stroke = 2.dp.toPx()
                drawRoundRect(
                    color = ringColor,
                    topLeft = Offset(left + stroke / 2f, top + stroke / 2f),
                    size = Size(right - left - stroke, bottom - top - stroke),
                    cornerRadius = CornerRadius(
                        12.dp.toPx() - stroke / 2f,
                        12.dp.toPx() - stroke / 2f,
                    ),
                    style = Stroke(width = stroke),
                )
            }
        }
        // Bottom card: 16dp sides, 96dp above the bottom nav.
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(start = 16.dp, end = 16.dp, bottom = 96.dp),
            contentAlignment = Alignment.BottomCenter,
        ) {
            Surface(
                modifier = Modifier.widthIn(max = 448.dp),
                color = MaterialTheme.colorScheme.surfaceContainerLowest,
                shape = RoundedCornerShape(16.dp),
                shadowElevation = 8.dp,
            ) {
                Column(modifier = Modifier.padding(16.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            text = "${(stepIndex + 1).toFaDigits()} از ${TOUR_STEPS.size.toFaDigits()}",
                            style = MaterialTheme.typography.labelLarge.copy(
                                fontSize = 12.sp,
                                fontWeight = FontWeight.Bold,
                            ),
                            color = MaterialTheme.colorScheme.primary,
                        )
                        Spacer(Modifier.weight(1f))
                        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            for (i in TOUR_STEPS.indices) {
                                Box(
                                    modifier = Modifier
                                        .size(8.dp)
                                        .background(
                                            color = if (i == stepIndex) {
                                                MaterialTheme.colorScheme.primaryContainer
                                            } else {
                                                MaterialTheme.colorScheme.surfaceContainerHighest
                                            },
                                            shape = androidx.compose.foundation.shape.CircleShape,
                                        ),
                                )
                            }
                        }
                    }
                    Spacer(Modifier.height(12.dp))
                    Text(
                        text = step.text,
                        style = MaterialTheme.typography.bodyMedium.copy(
                            fontSize = 14.sp,
                            lineHeight = 28.sp,
                        ),
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                    Spacer(Modifier.height(12.dp))
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        TextButton(onClick = onSkip) {
                            Text(
                                text = "رد کردن",
                                style = MaterialTheme.typography.labelLarge.copy(fontSize = 13.sp),
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        TextButton(onClick = onNext) {
                            Text(
                                text = if (stepIndex == TOUR_STEPS.lastIndex) "تمام" else "بعدی",
                                style = MaterialTheme.typography.labelLarge.copy(
                                    fontSize = 13.sp,
                                    fontWeight = FontWeight.Bold,
                                ),
                                color = MaterialTheme.colorScheme.primary,
                            )
                        }
                    }
                }
            }
        }
    }
}

// -- Host (placed above the NavHost by the coordinator) ---------------------

/**
 * Tour host: drives the step screens + auto-start + owed re-show.
 *
 * Wiring (coordinator): create ONE [TourViewModel] at NavHost scope
 * ([rememberTourViewModel]), provide [LocalTourAnchors] above the
 * NavHost, and place this host in the same root `Box` above the
 * NavHost:
 * ```kotlin
 * val tourAnchors = remember { TourAnchorState() }
 * val tourViewModel = rememberTourViewModel(container)
 * CompositionLocalProvider(LocalTourAnchors provides tourAnchors) {
 *     Box(Modifier.fillMaxSize()) {
 *         MetaNavHost(appViewModel, container, navController = navController)
 *         TourOverlayHost(navController, tourViewModel, loggedIn)
 *         // … DialogOverlayHost …
 *     }
 * }
 * ```
 * The host navigates the NavHost to each step's screen itself
 * (tour-owned navigation never hides the tour); the user's OWN
 * navigation (back, bottom nav, palette route) hides the overlay but
 * keeps the tour owed, and returning Home re-shows it at step 1.
 */
@Composable
fun TourOverlayHost(
    navController: NavController,
    viewModel: TourViewModel,
    loggedIn: Boolean,
    modifier: Modifier = Modifier,
) {
    val state by viewModel.state.collectAsState()
    val backStackEntry by navController.currentBackStackEntryAsState()
    val currentRoute = backStackEntry?.destination?.route
    val anchors = LocalTourAnchors.current

    // Once-after-login auto-start (fresh login and restored session).
    // Gated on the Home route: starting the tour anywhere else (e.g.
    // on the forced-update / maintenance route) would navigate the user
    // to Home and silently bypass the blocking screen (SPEC §1.3 step
    // 5 order: maintenance, forced update, …, tour last).
    LaunchedEffect(loggedIn, state.done, currentRoute) {
        if (currentRoute == Routes.HOME) viewModel.maybeAutoStart(loggedIn)
    }

    // Tour-owned navigation to the step's screen.
    var tourNavTarget by remember { mutableStateOf<String?>(null) }
    // Route the tour is navigating AWAY from while a tour-driven
    // navigation is in flight (the stepIndex effect sets the target
    // before navigating; the route effect below must not treat the
    // still-current old route as the user walking away).
    var previousRoute by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(state.stepIndex) {
        val target = state.currentStep?.route ?: return@LaunchedEffect
        if (currentRoute != target) {
            previousRoute = currentRoute
            tourNavTarget = target
            navController.navigate(target) {
                launchSingleTop = true
                restoreState = true
            }
        }
    }

    // The user's OWN navigation hides the overlay (tour stays owed).
    // A tour-driven change always lands on tourNavTarget; while one is
    // in flight the old route is not a walk-away either. Anything else
    // — including navigating back to a previous step's route — hides
    // the overlay, so returning Home re-shows it at step 1 (the old
    // code exempted the previous route forever and left the tour stuck
    // invisible at step 2).
    LaunchedEffect(currentRoute) {
        val st = viewModel.state.value
        if (st.stepIndex < 0) return@LaunchedEffect
        val expected = st.currentStep?.route
        if (tourNavTarget != null && currentRoute == tourNavTarget) {
            tourNavTarget = null
            previousRoute = null
            return@LaunchedEffect
        }
        if (currentRoute != expected &&
            !(tourNavTarget != null && currentRoute == previousRoute)
        ) {
            tourNavTarget = null
            previousRoute = null
            viewModel.hideTemporarily()
        }
    }

    // Returning Home re-shows an owed tour at step 1.
    LaunchedEffect(state.stepIndex, state.owed, currentRoute) {
        if (state.stepIndex < 0 && state.owed && !state.done && currentRoute == Routes.HOME) {
            viewModel.reshowIfOwed()
        }
    }

    // Render only on the step's own screen (the overlay never covers
    // login / maintenance / update routes).
    if (state.stepIndex < 0) return
    val expectedRoute = state.currentStep?.route ?: return
    if (currentRoute != expectedRoute) return
    TourOverlay(
        stepIndex = state.stepIndex,
        targetBounds = anchors?.boundsFor(state.currentStep?.anchor ?: -1),
        onNext = { viewModel.next() },
        onSkip = { viewModel.skip() },
        modifier = modifier,
    )
}

@Composable
fun rememberTourViewModel(container: AppContainer): TourViewModel {
    return viewModel(factory = TourViewModelFactory(container))
}

// -- Tour route (first-run entry point from the splash routing) -------------

/**
 * The `tour` route (scaffold splash routing: maintenance → tour →
 * login → forced update → home). It is a thin redirect, not a screen:
 * a logged-in user starts the tour overlay and lands on Home; a
 * logged-out user goes to Login and the host auto-starts the tour
 * after sign-in.
 */
@Composable
fun TourRoute(
    viewModel: TourViewModel,
    loggedIn: Boolean,
    onEnterHome: () -> Unit,
    onEnterLogin: () -> Unit,
) {
    val state by viewModel.state.collectAsState()
    LaunchedEffect(Unit) {
        if (loggedIn) {
            if (!state.done) viewModel.startTour()
            onEnterHome()
        } else {
            onEnterLogin()
        }
    }
    Surface(
        modifier = Modifier.fillMaxSize(),
        color = MaterialTheme.colorScheme.background,
    ) {}
}
