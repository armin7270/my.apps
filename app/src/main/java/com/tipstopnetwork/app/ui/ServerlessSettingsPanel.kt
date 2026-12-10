package com.tipstopnetwork.app.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.CallSplit
import androidx.compose.material.icons.outlined.Public
import androidx.compose.material.icons.outlined.Radar
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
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
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.tipstopnetwork.app.engine.serverless.ServerlessMode
import com.tipstopnetwork.app.engine.serverless.ServerlessPhase
import com.tipstopnetwork.app.engine.serverless.ServerlessSettings
import com.tipstopnetwork.app.engine.serverless.ServerlessSettingsStore
import com.tipstopnetwork.app.engine.serverless.ServerlessStatusStore
import com.tipstopnetwork.app.ui.theme.UacColors
import com.tipstopnetwork.app.vpn.AdaptiveDnsResolvers

private val ServerlessAccent = Color(0xFF42A5F5)

/**
 * TIP Serverless settings: fragment ranges + UDP noise for the no-server
 * direct engine (BPB-VPN Serverless Packet equivalent, credited in-app).
 * Changes apply on the next connect.
 */
@Composable
internal fun ServerlessSettingsScreen(onBack: () -> Unit) {
    ToolPageScaffold(
        accent = ServerlessAccent,
        verticalSpacing = PowGap,
        header = {
            PowCompactHeader(
                accent = ServerlessAccent,
                onBack = onBack,
                title = homeText("TIP Serverless", "سرورلس"),
                subtitle = homeText(
                    "No server · fragment + UDP noise",
                    "بدون سرور · فرگمنت و نویز UDP",
                ),
                icon = Icons.AutoMirrored.Outlined.CallSplit,
            )
        },
    ) {
        item { ServerlessSettingsPanel() }
    }
}

@Composable
internal fun ServerlessSettingsPanel() {
    val context = LocalContext.current
    val store = remember(context) { ServerlessSettingsStore.get(context) }
    val s by store.state.collectAsStateWithLifecycle()
    val status by ServerlessStatusStore.status.collectAsStateWithLifecycle()
    val accent = ServerlessAccent
    fun save(block: (ServerlessSettings) -> ServerlessSettings) { store.update(block) }

    val packetChoices = listOf(
        PowMenuChoice("tlshello", homeLtr("tlshello"), homeText("Split the TLS ClientHello.", "ClientHello را تکه می‌کند.")),
        PowMenuChoice("1-1", homeLtr("1-1"), homeText("First packet only.", "فقط بستهٔ اول.")),
        PowMenuChoice("1-2", homeLtr("1-2"), homeText("First two packets.", "دو بستهٔ اول.")),
        PowMenuChoice("1-3", homeLtr("1-3"), homeText("First three packets.", "سه بستهٔ اول.")),
        PowMenuChoice("1-5", homeLtr("1-5"), homeText("First five packets.", "پنج بستهٔ اول.")),
    )

    PowDirectional {
        Column(verticalArrangement = Arrangement.spacedBy(PowGap)) {
            Column(modifier = Modifier.padding(horizontal = PowPad)) {
                PowHint(
                    homeText(
                        "Serverless dials sites directly from your own IP — no server, no account. " +
                            "Packet mode bypasses DPI/SNI filtering with TLS fragmentation and UDP noise; " +
                            "DNS mode defeats DNS poisoning with encrypted DNS. Either way your IP does " +
                            "not change, so IP-blocked services stay blocked. " +
                            "Inspired by BPB-VPN (bia-pain-bache). Changes apply on the next connect.",
                        "سرورلس سایت‌ها را مستقیم و با IP خودتان وصل می‌کند؛ بدون سرور و بدون حساب. " +
                            "حالت Packet با فرگمنت TLS و نویز UDP از فیلترینگ DPI/SNI رد می‌شود و حالت DNS " +
                            "با DNS رمزنگاری‌شده مسموم‌سازی DNS را دور می‌زند. در هر دو حالت IP شما عوض نمی‌شود " +
                            "و سرویس‌هایی که ایران را مسدود کرده‌اند باز نمی‌شوند. " +
                            "با الهام از BPB-VPN. تغییرات از اتصال بعدی اعمال می‌شوند.",
                    ),
                )
                if (status.phase == ServerlessPhase.CONNECTED) {
                    PowHint(
                        homeText(
                            "Connected · exit IP ${status.exitIp.ifBlank { "…" }} (your own IP)",
                            "متصل · IP خروجی ${status.exitIp.ifBlank { "…" }} (IP خودتان)",
                        ),
                        color = UacColors.ConnectedGreen,
                    )
                }
            }

            PowCard {
                PowPickerRow(
                    icon = Icons.AutoMirrored.Outlined.CallSplit,
                    label = homeText("Serverless mode", "حالت سرورلس"),
                    sheetTitle = homeText("Packet or DNS", "Packet یا DNS"),
                    choices = listOf(
                        PowMenuChoice(
                            ServerlessMode.PACKET.stored,
                            homeText("Packet", "حالت Packet"),
                            homeText(
                                "TLS fragmentation + UDP noise against DPI/SNI filtering.",
                                "فرگمنت TLS و نویز UDP در برابر فیلترینگ DPI/SNI.",
                            ),
                        ),
                        PowMenuChoice(
                            ServerlessMode.DNS.stored,
                            homeText("DNS", "حالت DNS"),
                            homeText(
                                "Encrypted DNS against DNS poisoning; packets untouched, lighter and faster.",
                                "DNS رمزنگاری‌شده در برابر مسموم‌سازی DNS؛ بدون دست‌کاری بسته‌ها، سبک‌تر و سریع‌تر.",
                            ),
                        ),
                    ),
                    selectedId = s.mode.stored,
                    accent = accent,
                    onSelect = { id ->
                        save { it.copy(mode = ServerlessMode.fromStored(id)) }
                    },
                )
            }

            // Encrypted DNS serves both modes: Packet mode dialing plain DoH
            // through the fragment outbound gets killed by DPI, so the
            // fake-SNI plan is Packet's resolver too.
            ServerlessDnsCard(s, accent, ::save)

            if (s.mode == ServerlessMode.PACKET) {
            PowCard {
                PowPickerRow(
                    icon = Icons.AutoMirrored.Outlined.CallSplit,
                    label = homeText("Fragment packets", "بسته‌های فرگمنت"),
                    sheetTitle = homeText("Which packets to split", "کدام بسته‌ها تکه شوند"),
                    choices = packetChoices,
                    selectedId = s.fragmentPackets,
                    accent = accent,
                    onSelect = { id -> save { it.copy(fragmentPackets = id) } },
                )
                Column(
                    modifier = Modifier.padding(horizontal = PowPad, vertical = 6.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        BpbRangeField(
                            label = homeText("Length range", "بازهٔ طول"),
                            value = s.fragmentLength,
                            modifier = Modifier.weight(1f),
                        ) { v -> save { it.copy(fragmentLength = v) } }
                        BpbRangeField(
                            label = homeText("Delay range (ms)", "بازهٔ تأخیر (ms)"),
                            value = s.fragmentDelayMs,
                            modifier = Modifier.weight(1f),
                        ) { v -> save { it.copy(fragmentDelayMs = v) } }
                    }
                    BpbRangeField(
                        label = homeText("Max split (0 = automatic)", "حداکثر تکه (۰ = خودکار)"),
                        value = s.fragmentMaxSplit,
                        modifier = Modifier.fillMaxWidth(),
                    ) { v -> save { it.copy(fragmentMaxSplit = v) } }
                    PowHint(
                        homeText(
                            "Defaults: length 100-200, delay 10-20, packets tlshello.",
                            "پیش‌فرض: طول 100-200، تأخیر 10-20، بسته‌ها tlshello.",
                        ),
                    )
                }
            }

            PowCard {
                PowSwitchRow(
                    icon = Icons.Outlined.Radar,
                    title = homeText("UDP noise", "نویز UDP"),
                    subtitle = homeText(
                        "Random UDP packets before and during UDP flows.",
                        "بسته‌های UDP تصادفی قبل و حین جریان‌های UDP.",
                    ),
                    checked = s.udpNoiseEnabled,
                    accent = accent,
                    onCheckedChange = { v -> save { it.copy(udpNoiseEnabled = v) } },
                )
                if (s.udpNoiseEnabled) {
                    Column(
                        modifier = Modifier.padding(horizontal = PowPad, vertical = 6.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            BpbIntField(
                                label = homeText("Packets", "تعداد بسته"),
                                value = s.udpNoiseCount,
                                range = 1..12,
                                modifier = Modifier.weight(1f),
                            ) { v -> save { it.copy(udpNoiseCount = v) } }
                            BpbRangeField(
                                label = homeText("Size range (bytes)", "بازهٔ اندازه (بایت)"),
                                value = s.udpNoiseSize,
                                modifier = Modifier.weight(1f),
                            ) { v -> save { it.copy(udpNoiseSize = v) } }
                        }
                        BpbRangeField(
                            label = homeText("Delay range (ms)", "بازهٔ تأخیر (ms)"),
                            value = s.udpNoiseDelayMs,
                            modifier = Modifier.fillMaxWidth(),
                        ) { v -> save { it.copy(udpNoiseDelayMs = v) } }
                    }
                }
            }
            }
        }
    }
}

/**
 * Encrypted-DNS card (both modes): resolver preset, BPB fake-SNI DoH trio
 * switch and an optional custom DoH URL (e.g. the user's own panel/worker
 * DoH, BPB's default-resolver equivalent). The saved custom URL is shown
 * host-only.
 */
@Composable
private fun ServerlessDnsCard(
    s: ServerlessSettings,
    accent: Color,
    save: ((ServerlessSettings) -> ServerlessSettings) -> Unit,
) {
    var editing by remember { mutableStateOf(false) }
    var text by remember { mutableStateOf("") }
    val draftValid = text.trim().let {
        it.startsWith("https://") && it.length in 9..512 && it.none { c -> c.isWhitespace() }
    }
    PowCard {
        PowPickerRow(
            icon = Icons.Outlined.Public,
            label = homeText("Encrypted DNS (DoH)", "DNS رمزنگاری‌شده (DoH)"),
            sheetTitle = homeText("Choose a resolver", "یک حل‌کننده انتخاب کنید"),
            choices = AdaptiveDnsResolvers.all.map { resolver ->
                PowMenuChoice(resolver.id, homeLtr(resolver.label), homeLtr(resolver.url))
            },
            selectedId = s.dnsPresetId,
            accent = accent,
            onSelect = { id -> save { it.copy(dnsPresetId = id, dnsCustomUrl = "") } },
        )
        PowSwitchRow(
            icon = Icons.Outlined.Public,
            title = homeText("Fake-SNI DNS servers", "سرورهای DNS با SNI جعلی"),
            subtitle = homeText(
                "Cloudflare/Google/Quad9 DoH hidden behind a decoy SNI, so DPI cannot spot the DNS lookup.",
                "DoH کلودفلر/گوگل/Quad9 پشت یک SNI جعلی پنهان می‌شود تا DPI جست‌وجوی DNS را نبیند.",
            ),
            checked = s.dnsFakeSni,
            accent = accent,
            onCheckedChange = { v -> save { it.copy(dnsFakeSni = v) } },
        )
        Column(
            modifier = Modifier.padding(horizontal = PowPad, vertical = 6.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            PowHint(
                homeText(
                    "Optional: paste your own DoH address (for example your panel's) to use it instead of the preset above.",
                    "اختیاری: آدرس DoH خودتان (مثلاً پنل‌تان) را بچسبانید تا به‌جای گزینهٔ بالا استفاده شود.",
                ),
            )
            if (!editing && s.dnsCustomUrl.isNotBlank()) {
                val host = s.dnsCustomUrl.substringAfter("://").substringBefore("/")
                Text(
                    homeLtr("DoH · $host"),
                    color = UacColors.TextPrimary,
                    fontSize = 13.5.sp,
                    fontWeight = FontWeight.Medium,
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.End,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    TextButton(onClick = { editing = true; text = "" }) {
                        Text(homeText("Replace address", "جایگزینی آدرس"), color = accent)
                    }
                    TextButton(onClick = { save { it.copy(dnsCustomUrl = "") } }) {
                        Text(homeText("Clear", "پاک کردن"), color = Color(0xFFFF7A88))
                    }
                }
            } else {
                OutlinedTextField(
                    value = text,
                    onValueChange = { text = it.trim() },
                    modifier = Modifier.fillMaxWidth(),
                    label = {
                        Text(
                            homeText("Custom DoH address (https://…)", "آدرس DoH سفارشی (https://…)"),
                            fontSize = 11.sp,
                        )
                    },
                    singleLine = true,
                    isError = text.isNotEmpty() && !draftValid,
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedTextColor = Color.White,
                        unfocusedTextColor = Color.White,
                        focusedBorderColor = accent,
                        unfocusedBorderColor = Color.White.copy(alpha = 0.14f),
                        focusedLabelColor = UacColors.TextSecondary,
                        unfocusedLabelColor = UacColors.TextSecondary,
                        cursorColor = accent,
                    ),
                )
                if (text.isNotEmpty() && !draftValid) {
                    PowHint(
                        homeText(
                            "This address could not be read. It must start with https://",
                            "این آدرس خوانده نشد. باید با https:// شروع شود.",
                        ),
                    )
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.End,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    if (s.dnsCustomUrl.isNotBlank()) {
                        TextButton(onClick = { editing = false; text = "" }) {
                            Text(homeText("Cancel", "لغو"), color = accent)
                        }
                    }
                    TextButton(
                        enabled = draftValid,
                        onClick = {
                            save { it.copy(dnsCustomUrl = text.trim()) }
                            editing = false
                            text = ""
                        },
                    ) {
                        Text(homeText("Apply address", "اعمال آدرس"), color = accent)
                    }
                }
            }
        }
    }
}
