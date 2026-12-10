package com.tipstopnetwork.app.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.CallSplit
import androidx.compose.material.icons.outlined.Radar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.tipstopnetwork.app.engine.serverless.ServerlessPhase
import com.tipstopnetwork.app.engine.serverless.ServerlessSettings
import com.tipstopnetwork.app.engine.serverless.ServerlessSettingsStore
import com.tipstopnetwork.app.engine.serverless.ServerlessStatusStore
import com.tipstopnetwork.app.ui.theme.UacColors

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
                            "It bypasses DPI/SNI filtering with TLS fragmentation and UDP noise, " +
                            "but your IP does not change, so IP-blocked services stay blocked. " +
                            "Inspired by BPB-VPN (bia-pain-bache). Changes apply on the next connect.",
                        "سرورلس سایت‌ها را مستقیم و با IP خودتان وصل می‌کند؛ بدون سرور و بدون حساب. " +
                            "با فرگمنت TLS و نویز UDP از فیلترینگ DPI/SNI رد می‌شود، ولی IP شما عوض نمی‌شود " +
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
