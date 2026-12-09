package com.meta.vpn.ui.color

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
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
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.navigation.NavController
import androidx.navigation.NavGraphBuilder
import androidx.navigation.compose.composable
import com.meta.vpn.di.AppContainer
import com.meta.vpn.ui.AppViewModel
import com.meta.vpn.ui.navigation.Routes
import com.meta.vpn.ui.settings.SubHeader
import com.meta.vpn.ui.theme.AccentKey
import com.meta.vpn.ui.theme.hsvToColor
import com.meta.vpn.ui.theme.relativeLuminance
import com.meta.vpn.ui.theme.toHex
import com.meta.vpn.ui.theme.toHsv
import com.meta.vpn.ui.theme.toMetaColor
import kotlin.math.roundToInt

/**
 * Custom-colour picker (SPEC §2.5.1 + §5.3).
 *
 * The route is a full page (the nav graph has a `colorPicker` route);
 * the sheet semantics are preserved: the draft lives ONLY here until
 * «تأیید» — «لغو» / back discards it without touching the theme.
 * «تأیید» applies the custom colour at full preset strength
 * (`AppViewModel.setCustomColor` → `deriveCustomAccent` in Theme.kt:
 * container = the exact picked hex, vivid HSV base, surfaces tinted —
 * no leftover mint anywhere).
 *
 * MERGE NOTE for the coordinator: call [colorPickerGraph] from
 * MetaNavHost and REMOVE the placeholder
 * `composable(Routes.COLOR_PICKER)` entry there — registering the same
 * route twice crashes navigation at runtime.
 */
fun NavGraphBuilder.colorPickerGraph(
    appViewModel: AppViewModel,
    @Suppress("unused") container: AppContainer,
    navController: NavController,
) {
    composable(Routes.COLOR_PICKER) {
        val accent by appViewModel.accent.collectAsState()
        val customColor by appViewModel.customColor.collectAsState()
        // Opens on the colour the app is currently showing: the saved
        // custom colour, else the active accent's container.
        val initialHex = if (accent == AccentKey.CUSTOM) {
            customColor
        } else {
            MaterialTheme.colorScheme.primaryContainer.toHex()
        }
        ColorPickerScreen(
            initialHex = initialHex,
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

/** Suggested shades: same hue at the five (s, v) stops (SPEC §2.5.1). Internal for tests. */
internal val SHADE_STOPS = listOf(
    0.85f to 0.35f,
    0.9f to 0.55f,
    0.85f to 0.75f,
    0.65f to 0.92f,
    0.4f to 0.97f,
)

@Composable
fun ColorPickerScreen(
    initialHex: String,
    onCancel: () -> Unit,
    onConfirm: (String) -> Unit,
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
    // Hue strip is 16dp tall, thumb 24dp: centre the thumb on the strip.
    val hueThumbTopPx = with(density) { 8.dp.roundToPx() } - thumbHalfPx

    Column(modifier = modifier.fillMaxSize()) {
        SubHeader(
            title = "رنگ دلخواه",
            subtitle = "رنگ خودت را بساز؛ کل تم هماهنگ می‌شود",
            onBack = onCancel,
        )
        LazyColumn(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .widthIn(max = 448.dp)
                .align(Alignment.CenterHorizontally),
            contentPadding = PaddingValues(
                start = 20.dp, end = 20.dp, top = 12.dp, bottom = 16.dp,
            ),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            // -- Live preview --------------------------------------------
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
            // -- Saturation x brightness square ---------------------------
            item {
                val hueColor = hsvToColor(hue, 1f, 1f)
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(208.dp)
                        .clip(RoundedCornerShape(12.dp))
                        .background(hueColor)
                        .onSizeChanged { svSize = it }
                        .pointerInput(svSize) {
                            detectDragGestures(
                                onDragStart = { offset ->
                                    saturation = (offset.x / svSize.width).coerceIn(0f, 1f)
                                    value = 1f - (offset.y / svSize.height).coerceIn(0f, 1f)
                                },
                                onDrag = { change, _ ->
                                    saturation =
                                        (change.position.x / svSize.width).coerceIn(0f, 1f)
                                    value =
                                        1f - (change.position.y / svSize.height).coerceIn(0f, 1f)
                                },
                            )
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
                    Box(
                        modifier = Modifier
                            .offset {
                                IntOffset(
                                    (saturation * svSize.width).roundToInt() - thumbHalfPx,
                                    ((1f - value) * svSize.height).roundToInt() - thumbHalfPx,
                                )
                            }
                            .size(24.dp)
                            .clip(CircleShape)
                            // Filled with the draft colour: a bare white
                            // ring is invisible on the white (low
                            // saturation) corner of the square.
                            .background(draft, CircleShape)
                            .border(2.dp, Color.White, CircleShape),
                    )
                }
            }
            // -- Hue strip -------------------------------------------------
            item {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(16.dp)
                        .clip(RoundedCornerShape(50))
                        .background(
                            Brush.horizontalGradient(
                                listOf(
                                    Color.Red, Color.Yellow, Color.Green, Color.Cyan,
                                    Color.Blue, Color.Magenta, Color.Red,
                                ),
                            ),
                        )
                        .onSizeChanged { hueSize = it }
                        .pointerInput(hueSize) {
                            detectDragGestures(
                                onDragStart = { offset ->
                                    hue = (offset.x / hueSize.width * 360f).coerceIn(0f, 360f)
                                },
                                onDrag = { change, _ ->
                                    hue = (change.position.x / hueSize.width * 360f)
                                        .coerceIn(0f, 360f)
                                },
                            )
                        },
                ) {
                    Box(
                        modifier = Modifier
                            .offset {
                                IntOffset(
                                    (hue / 360f * hueSize.width).roundToInt() - thumbHalfPx,
                                    hueThumbTopPx,
                                )
                            }
                            .size(24.dp)
                            .clip(CircleShape)
                            .border(2.dp, Color.White, CircleShape)
                            .background(hsvToColor(hue, 1f, 1f)),
                    )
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
