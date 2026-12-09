package com.meta.vpn.ui.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.meta.vpn.ui.common.APP_VERSION_FA

/**
 * Licenses screen (SPEC §2.10): 4 static cards. Reached from
 * Settings → «متن‌باز و مجوزها»; back → Settings.
 */
@Composable
fun LicensesScreen(onBack: () -> Unit, modifier: Modifier = Modifier) {
    Column(modifier = modifier.fillMaxSize()) {
        SubHeader(title = "Meta", subtitle = "متن‌باز و مجوزها", onBack = onBack)
        LazyColumn(
            modifier = Modifier
                .fillMaxWidth()
                .widthIn(max = 448.dp)
                .align(Alignment.CenterHorizontally),
            contentPadding = androidx.compose.foundation.layout.PaddingValues(
                start = 20.dp, end = 20.dp, top = 12.dp, bottom = 24.dp,
            ),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            for ((title, body) in LICENSE_CARDS) {
                item {
                    Surface(
                        color = MaterialTheme.colorScheme.surfaceContainerLowest,
                        shape = androidx.compose.foundation.shape.RoundedCornerShape(12.dp),
                        tonalElevation = 1.dp,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Column(modifier = Modifier.padding(16.dp)) {
                            Text(
                                text = title,
                                style = MaterialTheme.typography.titleMedium.copy(fontSize = 14.sp),
                                color = MaterialTheme.colorScheme.onSurface,
                            )
                            Spacer(Modifier.height(8.dp))
                            Text(
                                text = body,
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }
            }
        }
    }
}

private val LICENSE_CARDS = listOf(
    "Meta VPN — نسخه $APP_VERSION_FA" to
        "این برنامه نرم‌افزار آزاد است و تحت مجوز ISC منتشر می‌شود؛ هسته تونل آن (Xray-core) تحت مجوز MPL-2.0 است که متن کامل آن در فایل LICENSE مخزن سورس برنامه آمده است.",
    "Xray-core — هسته تونل" to
        "موتور تونل این برنامه از پروژه Xray-core ساخته شده و تحت مجوز MPL-2.0 است. سورس آن: github.com/xtls/xray-core.",
    "سایر اجزا" to
        "Capacitor و افزونه اعلان‌ها (MIT)؛ فونت‌های وزیرمتن و Plus Jakarta Sans (SIL Open Font License)؛ آیکن‌های Material Symbols (Apache 2.0). فهرست کامل در فایل NOTICE.md مخزن آمده است.",
    "سورس برنامه" to "github.com/chockcloll-commits/meta_vpn",
)
