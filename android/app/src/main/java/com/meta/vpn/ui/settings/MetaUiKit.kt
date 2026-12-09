package com.meta.vpn.ui.settings

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Person
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.meta.vpn.ui.MLogo
import java.util.Locale
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/**
 * Shared UI kit for the Settings / Profile / colour-picker /
 * split-tunneling screens (SPEC §0–§2.5). Self-contained: nothing here
 * depends on other screen builders' files, so this branch compiles on
 * its own.
 *
 * Persian UI copy is verbatim from SPEC §2.5/§2.6/§2.8/§2.10/§3.10.
 * No support handle, no bank card, no direct top-up anywhere (owner
 * decisions — removed, and they stay removed).
 */

private val FA_DIGITS = "۰۱۲۳۴۵۶۷۸۹".toCharArray()

/** Latin digits → Persian digits, everything else untouched (SPEC §0). */
fun toFa(input: String): String = buildString(input.length) {
    for (c in input) append(if (c in '0'..'9') FA_DIGITS[c - '0'] else c)
}

fun toFa(value: Int): String = toFa(value.toString())
fun toFa(value: Long): String = toFa(value.toString())

/**
 * GB numbers as the web UI rendered them (`faNum` on the panel value):
 * whole numbers without a decimal part, otherwise up to 2 decimals
 * with trailing zeroes trimmed, then Persian digits.
 */
fun formatGb(value: Double): String {
    if (value.isNaN()) return "۰"
    val rounded = Math.round(value * 100.0) / 100.0
    val text = if (rounded == kotlin.math.floor(rounded)) {
        rounded.toLong().toString()
    } else {
        var s = "%.2f".format(Locale.US, rounded).trimEnd('0').trimEnd('.')
        if (s.startsWith("-0") || s == "-0") s = s.removePrefix("-")
        s
    }
    return toFa(text)
}

/** Day counts arrive as Double — render them as whole Persian digits. */
fun formatDays(value: Double?): String = toFa((value ?: 0.0).toLong().toString())

/**
 * One toast at a time (SPEC §0): shown below the header, auto-dismiss
 * after 2200 ms; a new toast replaces the old one (timer reset).
 */
class ToastState(private val scope: CoroutineScope) {
    private val _message = MutableStateFlow<String?>(null)
    val message: StateFlow<String?> = _message.asStateFlow()

    private var clearJob: Job? = null

    fun show(text: String) {
        clearJob?.cancel()
        _message.value = text
        clearJob = scope.launch {
            delay(2_200)
            _message.value = null
        }
    }

    fun clear() {
        clearJob?.cancel()
        _message.value = null
    }
}

/**
 * Fixed 64dp app header (SPEC §2.5/§2.6): M mark + `Meta` + subtitle
 * at the start, a decorative (non-interactive) person avatar at the end.
 */
@Composable
fun AppHeader(title: String, subtitle: String, modifier: Modifier = Modifier) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .height(64.dp)
            .padding(horizontal = 20.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        MLogo(logoSize = 32.dp, color = MaterialTheme.colorScheme.primary)
        Spacer(Modifier.width(8.dp))
        // Bounded + ellipsised: a long title/subtitle must never push
        // the avatar off-screen or overlap it (the login top-bar defect
        // class — same fix applied to SubHeader below).
        Column(modifier = Modifier.weight(1f, fill = false)) {
            Text(
                text = title,
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = subtitle,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        Spacer(Modifier.width(8.dp))
        // Decorative avatar (a static div in the web UI — not a button).
        Box(
            modifier = Modifier
                .size(40.dp)
                .clip(CircleShape)
                .background(MaterialTheme.colorScheme.surfaceContainer),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                imageVector = Icons.Filled.Person,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(22.dp),
            )
        }
    }
}

/**
 * Fixed 64dp sub-screen header (SPEC §2.8/§2.10): back button at the
 * start, M mark + `Meta` + subtitle centred, a 40dp spacer at the end.
 * With [showLogo] = false the header is a centred title only (the
 * split-tunneling header, SPEC §2.8).
 */
@Composable
fun SubHeader(
    title: String,
    subtitle: String? = null,
    onBack: () -> Unit,
    showLogo: Boolean = true,
    modifier: Modifier = Modifier,
) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .height(64.dp)
            .padding(horizontal = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        IconButton(onClick = onBack, modifier = Modifier.size(40.dp)) {
            Icon(
                imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                contentDescription = "بازگشت",
                tint = MaterialTheme.colorScheme.onSurface,
            )
        }
        Spacer(Modifier.weight(1f))
        if (showLogo) {
            MLogo(logoSize = 32.dp, color = MaterialTheme.colorScheme.primary)
            Spacer(Modifier.width(8.dp))
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                modifier = Modifier.weight(1f, fill = false),
            ) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                if (subtitle != null) {
                    Text(
                        text = subtitle,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        } else {
            Text(
                text = title,
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.onSurface,
            )
        }
        Spacer(Modifier.weight(1f))
        Spacer(Modifier.size(40.dp))
    }
}

/** Section header: 18dp icon + 14sp bold title + optional end text. */
@Composable
fun SectionHeader(
    icon: @Composable () -> Unit,
    title: String,
    endText: String? = null,
    modifier: Modifier = Modifier,
) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 4.dp, vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(modifier = Modifier.size(18.dp), contentAlignment = Alignment.Center) { icon() }
        Spacer(Modifier.width(8.dp))
        Text(
            text = title,
            style = MaterialTheme.typography.titleMedium.copy(fontSize = 14.sp),
            color = MaterialTheme.colorScheme.onSurface,
        )
        if (endText != null) {
            Spacer(Modifier.weight(1f))
            Text(
                text = endText,
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

/** Card shell for a settings section (surface-lowest, 12dp, divider rows). */
@Composable
fun SettingsCard(modifier: Modifier = Modifier, content: @Composable () -> Unit) {
    Surface(
        modifier = modifier.fillMaxWidth(),
        color = MaterialTheme.colorScheme.surfaceContainerLowest,
        shape = RoundedCornerShape(12.dp),
        tonalElevation = 1.dp,
    ) {
        Column(modifier = Modifier.padding(vertical = 4.dp)) { content() }
    }
}

/**
 * One divided row inside a [SettingsCard]: optional leading icon tile,
 * title + subtitle, optional end slot, whole row clickable when
 * [onClick] is given.
 */
@Composable
fun SettingsRow(
    title: String,
    subtitle: String? = null,
    leadingIcon: @Composable (() -> Unit)? = null,
    endContent: @Composable (() -> Unit)? = null,
    onClick: (() -> Unit)? = null,
    modifier: Modifier = Modifier,
) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .then(if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier)
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (leadingIcon != null) {
            Box(modifier = Modifier.size(36.dp), contentAlignment = Alignment.Center) { leadingIcon() }
            Spacer(Modifier.width(12.dp))
        }
        Column(modifier = Modifier.weight(1f, fill = false)) {
            Text(
                text = title,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (subtitle != null) {
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        if (endContent != null) {
            Spacer(Modifier.width(12.dp))
            endContent()
        }
    }
}

/**
 * Toast card (SPEC §0): dark surface with light text (inverted in the
 * dark theme), text + `Meta` label. The caller positions it at the top
 * of the screen, below the header.
 */
@Composable
fun MetaToast(message: String, modifier: Modifier = Modifier) {
    Surface(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 20.dp),
        color = MaterialTheme.colorScheme.inverseSurface,
        shape = RoundedCornerShape(10.dp),
        tonalElevation = 4.dp,
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = message,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.inverseOnSurface,
                modifier = Modifier.weight(1f),
            )
            Spacer(Modifier.width(12.dp))
            Text(
                text = "Meta",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.inverseOnSurface.copy(alpha = 0.7f),
            )
        }
    }
}

/** Centred empty-state text (12sp muted) for lists with nothing to show. */
@Composable
fun EmptyStateText(text: String, modifier: Modifier = Modifier) {
    Text(
        text = text,
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        textAlign = TextAlign.Center,
        modifier = modifier
            .fillMaxWidth()
            .padding(24.dp),
    )
}
