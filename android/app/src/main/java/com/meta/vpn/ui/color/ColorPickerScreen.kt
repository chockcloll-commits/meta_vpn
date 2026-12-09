package com.meta.vpn.ui.color

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.DialogWindowProvider
import androidx.navigation.NavController
import androidx.navigation.NavGraphBuilder
import androidx.navigation.compose.dialog
import com.meta.vpn.di.AppContainer
import com.meta.vpn.ui.AppViewModel
import com.meta.vpn.ui.navigation.Routes
import com.meta.vpn.ui.theme.AccentKey
import com.meta.vpn.ui.theme.ThemeMode
import com.meta.vpn.ui.theme.hsvToColor
import com.meta.vpn.ui.theme.metaColorScheme
import com.meta.vpn.ui.theme.relativeLuminance
import com.meta.vpn.ui.theme.toHex
import com.meta.vpn.ui.theme.toHsv
import com.meta.vpn.ui.theme.toMetaColor
import kotlin.math.roundToInt

/**
 * Custom-colour picker (SPEC §2.5.1 + §5.3), presented as a bottom
 * sheet over Settings — NOT a full page.
 *
 * BUG 4 (2026-12-09, «مداد رنگی میرم کلا معکوس میره»): the app is RTL,
 * but a colour picker is a PHYSICAL widget. The square/strip gradients
 * ([Brush.horizontalGradient]) and the drag coordinates
 * ([PointerInputChange.position], x = 0 at the LEFT edge) are physical
 * and LTR, while the thumb placement ([Modifier.offset] + Box
 * `TopStart` alignment) is layout-direction aware — so in RTL the thumb
 * was drawn at (1 − fraction) · width: dragging right moved the thumb
 * LEFT, and on open the thumb sat on the mirrored colour (proven by the
 * baseline screenshot: #3B82F6 put the SV thumb at ~26% instead of 74%
 * and the hue thumb at ~40% instead of 60%). The fix forces LTR inside
 * the two drag surfaces ([CompositionLocalProvider] below), so thumb,
 * gradient and drag math all agree — exactly like the web picker, where
 * `paletteDrag` uses `(clientX − rect.left) / width` and the thumb via
 * CSS `left`. The vertical axis was never affected (direction has no
 * vertical component).
 *
 * The drag surfaces also take the DOWN point (a tap jumps the thumb),
 * which the old `detectDragGestures` version never did — it only fired
 * after touch slop, so taps were silently ignored.
 *
 * The draft lives ONLY here until «تأیید» — «لغو», the dim, `×` or a
 * swipe-down discards it without touching the theme. «تأیید» applies
 * the custom colour at full preset strength (`AppViewModel.setCustomColor`
 * → `deriveCustomAccent` in Theme.kt: container = the exact picked hex,
 * vivid HSV base, surfaces tinted — no leftover mint anywhere).
 */
@OptIn(ExperimentalMaterial3Api::class)
fun NavGraphBuilder.colorPickerGraph(
    appViewModel: AppViewModel,
    @Suppress("unused") container: AppContainer,
    navController: NavController,
) {
    // A `dialog` destination (not `composable`): the sheet must float
    // OVER Settings, with Settings visible behind the dim. A composable
    // destination would replace Settings with a blank surface.
    dialog(
        route = Routes.COLOR_PICKER,
        dialogProperties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        val accent by appViewModel.accent.collectAsState()
        val customColor by appViewModel.customColor.collectAsState()
        val themeMode by appViewModel.themeMode.collectAsState()
        val systemDark = isSystemInDarkTheme()
        val dark = when (themeMode) {
            ThemeMode.SYSTEM -> systemDark
            ThemeMode.LIGHT -> false
            ThemeMode.DARK -> true
        }
        // Opens on the colour the app is currently showing: the saved
        // custom colour, else the active accent's container.
        val initialHex = if (accent == AccentKey.CUSTOM) {
            customColor
        } else {
            MaterialTheme.colorScheme.primaryContainer.toHex()
        }
        // The outer navigation dialog is only a host for the sheet: its
        // own dim would double-dim Settings behind the sheet's scrim,
        // so kill it — the sheet brings the one dim.
        val view = LocalView.current
        SideEffect {
            (view.parent as? DialogWindowProvider)?.window?.setDimAmount(0f)
        }
        ColorPickerBottomSheet(
            initialHex = initialHex,
            dark = dark,
            onCancel = { navController.popBackStack() },
            onConfirm = { hex ->
                appViewModel.setCustomColor(hex)
                navController.popBackStack(Routes.SETTINGS, inclusive = false)
                navController.currentBackStackEntry?.savedStateHandle?.set(
                    "toast", "رنگ دلخواه تنظیم شد",
                )
            },
        )
    }
}

/**
 * The SPEC §2.5.1 bottom sheet: rounded top 28dp, drag handle (the
 * Material3 default), max height 92% of the viewport, pinned footer.
 * The sheet content itself ([ColorPickerScreen]) is a separate
 * composable so the visual gate can render it directly — a
 * ModalBottomSheet lives in its own dialog window, which the
 * decor-view screenshot capture cannot see.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ColorPickerBottomSheet(
    initialHex: String,
    dark: Boolean,
    onCancel: () -> Unit,
    onConfirm: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    ModalBottomSheet(
        onDismissRequest = onCancel,
        sheetState = sheetState,
        shape = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp),
        modifier = modifier,
    ) {
        BoxWithConstraints(Modifier.fillMaxWidth()) {
            ColorPickerScreen(
                initialHex = initialHex,
                dark = dark,
                onCancel = onCancel,
                onConfirm = onConfirm,
                modifier = Modifier.heightIn(max = maxHeight * 0.92f),
            )
        }
    }
}

/** Suggested shades: same hue at the five (s, v) stops (SPEC §2.5.1). Internal for tests. */
internal val SHADE_STOPS = listOf(
    0.85f to 0.35f,
    0.9f to 0.55f,
    0.85f to 0.75f,
    0.65f to 0.92f,
    0.4f to 0.97f,
)

/**
 * Thumb centre (px) for a value fraction, clamped so the 24dp thumb is
 * never half-cut by its surface's clip at the extremes.
 * Internal for tests.
 */
internal fun thumbCenterPx(fraction: Float, sizePx: Int, halfPx: Int): Int =
    (fraction * sizePx).roundToInt().coerceIn(halfPx, (sizePx - halfPx).coerceAtLeast(halfPx))

@Composable
fun ColorPickerScreen(
    initialHex: String,
    onCancel: () -> Unit,
    onConfirm: (String) -> Unit,
    dark: Boolean = isSystemInDarkTheme(),
    modifier: Modifier = Modifier,
) {
    val initialHsv = remember(initialHex) {
        runCatching { initialHex.toMetaColor().toHsv() }
            .getOrDefault("#2dbe8c".toMetaColor().toHsv())
    }
    var hue by remember(initialHex) { mutableFloatStateOf(initialHsv.h) }
    var saturation by remember(initialHex) { mutableFloatStateOf(initialHsv.s) }
    var value by remember(initialHex) { mutableFloatStateOf(initialHsv.v) }

    val draft by remember { derivedStateOf { hsvToColor(hue, saturation, value) } }
    val draftHex = remember(draft) { draft.toHex().uppercase() }
    // The theme «تأیید» will apply, derived live from the draft — the
    // preview shows the real theme, not just the raw colour.
    val previewScheme = remember(draftHex, dark) {
        metaColorScheme(AccentKey.CUSTOM, draftHex, dark)
    }

    // Shade dots rebuild only when the hue or the nearest shade changes.
    val nearestShade by remember {
        derivedStateOf {
            SHADE_STOPS.indices.minByOrNull { i ->
                val (s, v) = SHADE_STOPS[i]
                (s - saturation) * (s - saturation) + (v - value) * (v - value)
            } ?: -1
        }
    }
    val shadeColors by remember {
        derivedStateOf { SHADE_STOPS.map { (s, v) -> hsvToColor(hue, s, v) } }
    }

    var svSize by remember { mutableStateOf(IntSize.Zero) }
    var hueSize by remember { mutableStateOf(IntSize.Zero) }
    val density = LocalDensity.current
    val thumbHalfPx = with(density) { 12.dp.roundToPx() }
    val outlineSoft = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f)

    // Drag → value mapping. The fractions are PHYSICAL (x = 0 at the
    // left edge, like the web `paletteDrag`); the LTR wrapper around
    // each drag surface makes the thumb use the same coordinates.
    fun applySv(pos: Offset) {
        if (svSize.width <= 0 || svSize.height <= 0) return
        saturation = (pos.x / svSize.width).coerceIn(0f, 1f)
        value = 1f - (pos.y / svSize.height).coerceIn(0f, 1f)
    }
    fun applyHue(pos: Offset) {
        if (hueSize.width <= 0) return
        hue = (pos.x / hueSize.width * 360f).coerceIn(0f, 360f)
    }

    Column(modifier = modifier.fillMaxWidth()) {
        // -- Sheet header (SPEC §2.5.1): title + subtitle + × close ----
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 20.dp, end = 8.dp, top = 4.dp, bottom = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f)) {
                Text(
                    text = "رنگ دلخواه",
                    style = MaterialTheme.typography.titleLarge,
                    color = MaterialTheme.colorScheme.onSurface,
                )
                Text(
                    text = "رنگ خودت را بساز؛ کل تم هماهنگ می‌شود",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            IconButton(onClick = onCancel, modifier = Modifier.size(40.dp)) {
                Icon(
                    imageVector = Icons.Filled.Close,
                    contentDescription = "بستن",
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        LazyColumn(
            modifier = Modifier
                .weight(1f, fill = false)
                .fillMaxWidth()
                .widthIn(max = 448.dp)
                .align(Alignment.CenterHorizontally),
            contentPadding = PaddingValues(
                start = 20.dp, end = 20.dp, top = 8.dp, bottom = 16.dp,
            ),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            // -- Live preview + derived theme ----------------------------
            item {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(96.dp)
                        .clip(RoundedCornerShape(16.dp))
                        .background(draft),
                ) {
                    // Soft sheen.
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .background(
                                Brush.linearGradient(
                                    colors = listOf(
                                        Color.White.copy(alpha = 0.22f),
                                        Color.Transparent,
                                    ),
                                ),
                            ),
                    )
                    val onDraft = if (draft.relativeLuminance() > 0.5) Color.Black else Color.White
                    Surface(
                        color = Color.Black.copy(alpha = 0.18f),
                        shape = RoundedCornerShape(50),
                        modifier = Modifier
                            .align(Alignment.TopStart)
                            .padding(12.dp),
                    ) {
                        Text(
                            text = "متصل",
                            style = MaterialTheme.typography.labelSmall,
                            color = Color.White,
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                        )
                    }
                    // Hex is a Latin string: force LTR, or bidi puts the
                    // '#' at the visual end for letter-leading hexes
                    // (e.g. "#F97316" rendered "F97316#"). SPEC §2.5.1
                    // marks it dir="ltr" for the same reason.
                    CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
                        Text(
                            text = draftHex,
                            style = MaterialTheme.typography.labelLarge,
                            color = onDraft,
                            textAlign = TextAlign.End,
                            modifier = Modifier
                                .align(Alignment.BottomEnd)
                                .padding(12.dp),
                        )
                    }
                }
            }
            // -- What «تأیید» will apply: the derived theme tokens ------
            item {
                Text(
                    text = "پیش‌نمایش تم",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(Modifier.height(8.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    ThemeSwatch(
                        label = "اصلی",
                        bg = previewScheme.primary,
                        fg = previewScheme.onPrimary,
                        modifier = Modifier.weight(1f),
                    )
                    ThemeSwatch(
                        label = "کانتینر",
                        bg = previewScheme.primaryContainer,
                        fg = previewScheme.onPrimaryContainer,
                        modifier = Modifier.weight(1f),
                    )
                    ThemeSwatch(
                        label = "پس‌زمینه",
                        bg = previewScheme.surface,
                        fg = previewScheme.onSurface,
                        modifier = Modifier.weight(1f),
                    )
                }
            }
            // -- Saturation x brightness square ---------------------------
            // RTL FIX: forced LTR — see the file header. Without this,
            // Modifier.offset mirrors the thumb in RTL while the
            // gradient and the drag coordinates stay physical.
            item {
                val hueColor = hsvToColor(hue, 1f, 1f)
                CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(208.dp)
                            .clip(RoundedCornerShape(12.dp))
                            .background(hueColor)
                            .onSizeChanged { svSize = it }
                            .testTag("svArea")
                            .pointerInput(svSize) {
                                awaitEachGesture {
                                    val down = awaitFirstDown()
                                    applySv(down.position)
                                    var current = down
                                    while (true) {
                                        val event = awaitPointerEvent()
                                        val change = event.changes
                                            .firstOrNull { it.id == current.id } ?: break
                                        if (!change.pressed) break
                                        applySv(change.position)
                                        current = change
                                    }
                                }
                            },
                    ) {
                        Box(
                            modifier = Modifier
                                .fillMaxSize()
                                .background(
                                    Brush.horizontalGradient(
                                        listOf(Color.White, Color.Transparent),
                                    ),
                                ),
                        )
                        Box(
                            modifier = Modifier
                                .fillMaxSize()
                                .background(
                                    Brush.verticalGradient(
                                        listOf(Color.Transparent, Color.Black),
                                    ),
                                ),
                        )
                        // Hairline, drawn after the gradients (a border
                        // on the parent would sit under its children).
                        Box(
                            modifier = Modifier
                                .fillMaxSize()
                                .border(1.dp, outlineSoft, RoundedCornerShape(12.dp)),
                        )
                        Box(
                            modifier = Modifier
                                .offset {
                                    IntOffset(
                                        thumbCenterPx(saturation, svSize.width, thumbHalfPx) - thumbHalfPx,
                                        thumbCenterPx(1f - value, svSize.height, thumbHalfPx) - thumbHalfPx,
                                    )
                                }
                                .size(24.dp)
                                .testTag("svThumb")
                                // Visible on white: the draft fill + white
                                // ring alone vanish on the pale corner —
                                // the shadow keeps the thumb readable.
                                .shadow(6.dp, CircleShape)
                                .clip(CircleShape)
                                .background(draft, CircleShape)
                                .border(2.5.dp, Color.White, CircleShape),
                        )
                    }
                }
            }
            // -- Hue strip -------------------------------------------------
            // RTL FIX: forced LTR, same as the square. The strip is a
            // 24dp touch row with the 16dp rainbow pill centred in it:
            // the old 16dp box clipped the 24dp thumb top and bottom.
            item {
                CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(24.dp)
                            .onSizeChanged { hueSize = it }
                            .testTag("hueArea")
                            .pointerInput(hueSize) {
                                awaitEachGesture {
                                    val down = awaitFirstDown()
                                    applyHue(down.position)
                                    var current = down
                                    while (true) {
                                        val event = awaitPointerEvent()
                                        val change = event.changes
                                            .firstOrNull { it.id == current.id } ?: break
                                        if (!change.pressed) break
                                        applyHue(change.position)
                                        current = change
                                    }
                                }
                            },
                    ) {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(16.dp)
                                .align(Alignment.Center)
                                .clip(RoundedCornerShape(50))
                                .background(
                                    Brush.horizontalGradient(
                                        listOf(
                                            Color.Red, Color.Yellow, Color.Green, Color.Cyan,
                                            Color.Blue, Color.Magenta, Color.Red,
                                        ),
                                    ),
                                ),
                        )
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(16.dp)
                                .align(Alignment.Center)
                                .border(1.dp, outlineSoft, RoundedCornerShape(50)),
                        )
                        Box(
                            modifier = Modifier
                                .offset {
                                    IntOffset(
                                        thumbCenterPx(hue / 360f, hueSize.width, thumbHalfPx) - thumbHalfPx,
                                        0,
                                    )
                                }
                                .size(24.dp)
                                .testTag("hueThumb")
                                .shadow(6.dp, CircleShape)
                                .clip(CircleShape)
                                .background(hsvToColor(hue, 1f, 1f))
                                .border(2.5.dp, Color.White, CircleShape),
                        )
                    }
                }
            }
            // -- Suggested shades ------------------------------------------
            item {
                Text(
                    text = "پیشنهادها",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(Modifier.height(10.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    for ((i, shade) in shadeColors.withIndex()) {
                        Box(
                            modifier = Modifier
                                .size(36.dp)
                                .clip(CircleShape)
                                .background(shade)
                                .then(
                                    if (i == nearestShade) Modifier.border(
                                        2.dp,
                                        MaterialTheme.colorScheme.primary,
                                        CircleShape,
                                    ) else Modifier,
                                )
                                .clickable {
                                    saturation = SHADE_STOPS[i].first
                                    value = SHADE_STOPS[i].second
                                },
                        )
                    }
                }
            }
        }
        // -- Pinned footer -------------------------------------------------
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .widthIn(max = 448.dp)
                .align(Alignment.CenterHorizontally)
                .padding(horizontal = 20.dp, vertical = 16.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Button(
                onClick = onCancel,
                colors = ButtonDefaults.buttonColors(
                    containerColor = MaterialTheme.colorScheme.surfaceContainer,
                    contentColor = MaterialTheme.colorScheme.onSurfaceVariant,
                ),
                shape = RoundedCornerShape(16.dp),
                modifier = Modifier
                    .weight(1f)
                    .height(48.dp),
            ) {
                Text(text = "لغو", style = MaterialTheme.typography.labelLarge)
            }
            Button(
                onClick = { onConfirm(draftHex) },
                colors = ButtonDefaults.buttonColors(
                    containerColor = MaterialTheme.colorScheme.primary,
                    contentColor = MaterialTheme.colorScheme.onPrimary,
                ),
                shape = RoundedCornerShape(16.dp),
                modifier = Modifier
                    .weight(1f)
                    .height(48.dp),
            ) {
                Text(text = "تأیید", style = MaterialTheme.typography.labelLarge)
            }
        }
    }
}

/** One derived-theme swatch in the «پیش‌نمایش تم» row: colour + «Aa» in its on-colour. */
@Composable
private fun ThemeSwatch(label: String, bg: Color, fg: Color, modifier: Modifier = Modifier) {
    Column(
        modifier = modifier,
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(44.dp)
                .clip(RoundedCornerShape(12.dp))
                .background(bg)
                .border(
                    1.dp,
                    MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f),
                    RoundedCornerShape(12.dp),
                ),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                text = "Aa",
                style = MaterialTheme.typography.titleMedium,
                color = fg,
            )
        }
        Spacer(Modifier.height(6.dp))
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}
