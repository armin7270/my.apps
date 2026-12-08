package com.tipstopnetwork.app.ui

import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Bolt
import androidx.compose.material.icons.rounded.Hub
import androidx.compose.material.icons.rounded.Language
import androidx.compose.material.icons.rounded.NearMe
import androidx.compose.material.icons.rounded.Public
import androidx.compose.material.icons.rounded.VisibilityOff
import androidx.compose.material.icons.rounded.VpnKey
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.tipstopnetwork.app.engine.EngineMode
import com.tipstopnetwork.app.engine.EngineModeChangeResult
import com.tipstopnetwork.app.engine.EngineModeStore
import com.tipstopnetwork.app.ui.theme.UacColors

/**
 * Engine chip row on the Connect screen (design spec §4-1 and §9-1): one
 * icon+name pill per engine, in the spec's order. The selected chip is filled
 * with the brand accent; the selected engine's one-line description is shown
 * under the row. Tapping a chip goes through [EngineModeStore.setMode] — the
 * real engine-selection state — so a switch is refused (with a toast) while a
 * connection is active, exactly like the header engine toggle.
 *
 * There is intentionally no "Auto" chip: the app has no Auto engine state
 * (the spec's Auto race is §11, not yet implemented), and a visual-only chip
 * would lie to the user.
 */
private data class EngineChip(
    val mode: EngineMode,
    val icon: ImageVector,
    val name: String,
    val englishDescription: String,
    val persianDescription: String,
)

private val EngineChips = listOf(
    EngineChip(
        EngineMode.UAC_POW, Icons.Rounded.Bolt, "TIP PoW",
        "Anti-filtering network for hard conditions; slower, but stubborn and always finds a way",
        "شبکه دورزدن فیلترینگ برای شرایط سخت؛ کندتر از بقیه، ولی سرسخت و همیشه یک راه پیدا می‌کند",
    ),
    EngineChip(
        EngineMode.UAC_DIRECT, Icons.Rounded.NearMe, "TIP Direct",
        "Direct DPI bypass with SNI tricks; no relay server, fast and light",
        "دورزدن مستقیم DPI با دست‌کاری SNI؛ بدون سرور واسط، سریع و سبک",
    ),
    EngineChip(
        EngineMode.XRAY_CF, Icons.Rounded.Hub, "Xray",
        "VLESS, VMess, Trojan, Shadowsocks, custom JSON or subscription links; import via clipboard, QR, file or URL",
        "VLESS ،VMess ،Trojan ،Shadowsocks، JSON سفارشی یا لینک اشتراک؛ واردکردن از کلیپ‌بورد، QR، فایل یا URL",
    ),
    EngineChip(
        EngineMode.WIREGUARD, Icons.Rounded.VpnKey, "WireGuard",
        "Fastest option when UDP is open; includes WARP and the Clean IP scanner",
        "سریع‌ترین گزینه وقتی UDP باز است؛ شامل WARP و اسکنر Clean IP",
    ),
    EngineChip(
        EngineMode.GEPH, Icons.Rounded.Public, "Geph",
        "Resilient tunnel with diverse bridges; good for unstable networks and shifting filtering",
        "تونل مقاوم با پل‌های متنوع؛ مناسب شبکه‌های ناپایدار و فیلترینگ متغیر",
    ),
    EngineChip(
        EngineMode.FOXY_FIREFOX, Icons.Rounded.Language, "Foxy",
        "Mozilla Firefox VPN; sign in with a Mozilla account and pick the exit country",
        "VPN فایرفاکس موزیلا؛ ورود با حساب موزیلا و انتخاب کشور خروجی",
    ),
    EngineChip(
        EngineMode.TOR_WEBTUNNEL, Icons.Rounded.VisibilityOff, "Tor + WebTunnel",
        "High anonymity with Tor and WebTunnel bridges; when privacy matters more than speed",
        "ناشناسی بالا با تور و پل WebTunnel؛ وقتی حریم خصوصی از سرعت مهم‌تر است",
    ),
)

@Composable
internal fun EngineChipsRow(
    engineMode: EngineMode,
    engineStore: EngineModeStore,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val accent = UacColors.DisconnectedBlue
    val blockedMessage = homeText(
        "Disconnect first to switch engine",
        "برای تعویض موتور اول قطع کن",
    )
    val selectedChip = EngineChips.firstOrNull { it.mode == engineMode }
    Column(modifier = modifier) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            EngineChips.forEach { chip ->
                val isSelected = chip.mode == engineMode
                Row(
                    modifier = Modifier
                        .height(38.dp)
                        .clip(RoundedCornerShape(19.dp))
                        .then(
                            if (isSelected) {
                                Modifier
                                    .background(accent)
                                    .border(1.dp, Color.White.copy(alpha = 0.28f), RoundedCornerShape(19.dp))
                            } else {
                                Modifier
                                    .background(UacColors.GlassFill)
                                    .border(1.dp, UacColors.TextSecondary.copy(alpha = 0.22f), RoundedCornerShape(19.dp))
                            },
                        )
                        .clickable(role = Role.Button) {
                            if (engineStore.setMode(chip.mode) == EngineModeChangeResult.BLOCKED_WHILE_ACTIVE) {
                                Toast.makeText(context, blockedMessage, Toast.LENGTH_SHORT).show()
                            }
                        }
                        .padding(horizontal = 13.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Icon(
                        imageVector = chip.icon,
                        contentDescription = null,
                        tint = if (isSelected) Color.White else accent,
                        modifier = Modifier.size(16.dp),
                    )
                    Text(
                        text = chip.name,
                        color = if (isSelected) Color.White else UacColors.TextPrimary,
                        fontSize = 12.5.sp,
                        fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Medium,
                        maxLines = 1,
                    )
                }
            }
        }
        if (selectedChip != null) {
            Spacer(Modifier.height(7.dp))
            Text(
                text = homeText(selectedChip.englishDescription, selectedChip.persianDescription),
                color = UacColors.TextSecondary,
                fontSize = 11.5.sp,
                lineHeight = 16.sp,
                textAlign = TextAlign.Center,
                fontFamily = homeLocalizedFont(),
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 6.dp),
            )
        }
    }
}
