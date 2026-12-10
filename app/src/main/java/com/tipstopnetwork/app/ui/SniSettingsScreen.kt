package com.tipstopnetwork.app.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Public
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.tipstopnetwork.app.engine.sni.SniEngineSettings
import com.tipstopnetwork.app.engine.sni.SniEngineStore
import com.tipstopnetwork.app.engine.sni.SniIntensity
import com.tipstopnetwork.app.ui.theme.UacColors

internal val SniAccent = Color(0xFF40C4FF)

/**
 * Engine 6 (TIP SNI) page, mirroring the Geph settings screen structure
 * (ToolPageScaffold + PowCompactHeader + EngineCard blocks, immediate
 * persistence through the engine store). No root and no packet injection:
 * the engine only fragments the TLS ClientHello and rewrites the visible
 * SNI so DPI inspection loses track of the real destination. Works with
 * its defaults, so there is no "not configured" state on Home.
 */
@Composable
internal fun SniSettingsScreen(onBack: () -> Unit) {
    val context = LocalContext.current
    val store = remember(context) { SniEngineStore.get(context) }
    var settings by remember { mutableStateOf(store.snapshot()) }

    fun apply(transform: (SniEngineSettings) -> SniEngineSettings) {
        store.update(transform)
        settings = store.snapshot()
    }

    // Local text state for the free-text fields: the store may trim or
    // validate on save, and binding the field straight to the stored value
    // would fight the cursor while typing (same reason Direct's DNS fields
    // are edited through local copies in its advanced cards).
    var fakeSniText by remember { mutableStateOf(settings.fakeSni) }
    var frontIpText by remember { mutableStateOf(settings.frontIp) }

    ToolPageScaffold(
        accent = SniAccent,
        header = {
            PowCompactHeader(
                accent = SniAccent,
                onBack = onBack,
                title = homeText("SNI settings", "تنظیمات SNI"),
                subtitle = homeText("Engine 6 · TLS fragment & fake SNI", "موتور ۶ · فرگمنت TLS و SNI جعلی"),
                icon = Icons.Outlined.Public,
            )
        },
    ) {
        item(key = "help") {
            EngineCard {
                EngineTitle(homeText("How TIP SNI works", "TIP SNI چطور کار می‌کند"))
                EngineBody(
                    homeText(
                        "No root needed: this engine splits the TLS ClientHello (TLS fragmentation) and adjusts the SNI so DPI inspection is bypassed; no packet injection is performed.",
                        "بدون نیاز به روت: این موتور با خرد کردن ClientHello (فرگمنت TLS) و تنظیمات SNI، بازرسی DPI را دور می‌زند؛ تزریق پکت انجام نمی‌شود.",
                    ),
                )
                EngineBody(
                    homeText(
                        "Changes apply on the next connection.",
                        "تغییرها از اتصال بعدی اعمال می‌شوند.",
                    ),
                )
            }
        }
        item(key = "fakeSni") {
            EngineCard {
                EngineTitle(homeText("Fake SNI", "SNI جعلی"))
                OutlinedTextField(
                    value = fakeSniText,
                    onValueChange = { raw ->
                        fakeSniText = raw
                        apply { it.copy(fakeSni = raw) }
                    },
                    modifier = Modifier.fillMaxWidth(),
                    singleLine = true,
                    label = { Text(homeText("Fake SNI", "SNI جعلی")) },
                )
                EngineBody(
                    homeText(
                        "The host name shown in the ClientHello of the reachability probe and the fragmented handshake.",
                        "نام میزبانی که در ClientHello تست دسترسی و هندشیک فرگمنت‌شده نشان داده می‌شود.",
                    ),
                )
            }
        }
        item(key = "intensity") {
            EngineCard {
                EngineTitle(homeText("Fragment intensity", "شدت فرگمنت"))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    EngineChip(
                        text = homeText("Light", "کم"),
                        selected = settings.intensity == SniIntensity.LIGHT,
                        onClick = { apply { it.copy(intensity = SniIntensity.LIGHT) } },
                    )
                    EngineChip(
                        text = homeText("Medium", "متوسط"),
                        selected = settings.intensity == SniIntensity.MEDIUM,
                        onClick = { apply { it.copy(intensity = SniIntensity.MEDIUM) } },
                    )
                    EngineChip(
                        text = homeText("Strong", "قوی"),
                        selected = settings.intensity == SniIntensity.STRONG,
                        onClick = { apply { it.copy(intensity = SniIntensity.STRONG) } },
                    )
                }
                EngineBody(
                    homeText(
                        "Stronger fragmentation splits the ClientHello into more, smaller pieces; it can be slower on weak networks.",
                        "فرگمنت قوی‌تر ClientHello را به تکه‌های بیشتر و کوچک‌تری می‌شکند؛ در شبکه‌های ضعیف ممکن است کندتر باشد.",
                    ),
                )
            }
        }
        item(key = "fragment") {
            EngineCard {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            homeText("TLS fragmentation", "فرگمنت TLS"),
                            color = UacColors.TextPrimary,
                            fontSize = 13.sp,
                            fontWeight = FontWeight.Medium,
                        )
                        EngineBody(
                            homeText(
                                "Split the ClientHello into fragments so the SNI is never visible in a single packet.",
                                "ClientHello را به چند تکه تقسیم می‌کند تا SNI هرگز در یک بستهٔ کامل دیده نشود.",
                            ),
                        )
                    }
                    Switch(
                        checked = settings.fragmentEnabled,
                        onCheckedChange = { checked -> apply { it.copy(fragmentEnabled = checked) } },
                    )
                }
            }
        }
        item(key = "frontIp") {
            EngineCard {
                EngineTitle(homeText("Front IP (reachability test)", "آی‌پی فرانت (تست دسترسی)"))
                OutlinedTextField(
                    value = frontIpText,
                    onValueChange = { raw ->
                        frontIpText = raw
                        apply { it.copy(frontIp = raw) }
                    },
                    modifier = Modifier.fillMaxWidth(),
                    singleLine = true,
                    label = { Text(homeText("Front IP (reachability test)", "آی‌پی فرانت (تست دسترسی)")) },
                )
                EngineBody(
                    homeText(
                        "Used only for the reachability probe: before connecting, the app checks that this front address answers, so a dead front is reported instead of a silent failure.",
                        "فقط برای تست دسترسی استفاده می‌شود: پیش از اتصال، برنامه بررسی می‌کند این آدرس فرانت پاسخ می‌دهد تا فرانتِ مرده به‌جای خطای خاموش، گزارش شود.",
                    ),
                )
            }
        }
    }
}
