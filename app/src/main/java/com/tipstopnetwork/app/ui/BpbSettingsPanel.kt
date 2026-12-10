package com.tipstopnetwork.app.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.CallSplit
import androidx.compose.material.icons.outlined.Block
import androidx.compose.material.icons.outlined.BugReport
import androidx.compose.material.icons.outlined.Hub
import androidx.compose.material.icons.outlined.Public
import androidx.compose.material.icons.outlined.Radar
import androidx.compose.material.icons.outlined.Shield
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CheckboxDefaults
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
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.tipstopnetwork.app.engine.bpb.BlockLists
import com.tipstopnetwork.app.engine.bpb.ChainProxy
import com.tipstopnetwork.app.engine.bpb.BpbRange
import com.tipstopnetwork.app.engine.bpb.BpbSettings
import com.tipstopnetwork.app.engine.bpb.BpbSettingsStore
import com.tipstopnetwork.app.engine.bpb.SanctionCategories
import com.tipstopnetwork.app.ui.theme.UacColors

/**
 * BPB-VPN starter package settings: ranged fragment, UDP noise, sanction bypass.
 * Inspired by BPB-VPN (bia-pain-bache); all three are off by default and apply on
 * the next Xray connect. Hook: place `BpbSettingsPanel()` in the Xray settings
 * screen (or Settings → Connection) — deliberately a standalone composable so it
 * can be dropped in without touching concurrent work.
 */
@Composable
internal fun BpbSettingsPanel() {
    val context = LocalContext.current
    val store = remember(context) { BpbSettingsStore.get(context) }
    val s by store.state.collectAsStateWithLifecycle()
    val accent = UacColors.DisconnectedBlue
    fun save(block: (BpbSettings) -> BpbSettings) { store.update(block) }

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
                        "Extra connection tricks inspired by BPB-VPN. All off by default; changes apply on the next connect.",
                        "ترفندهای اضافهٔ اتصال با الهام از BPB-VPN. همه پیش‌فرض خاموش‌اند و از اتصال بعدی اعمال می‌شوند.",
                    ),
                )
            }

            PowCard {
                PowSwitchRow(
                    icon = Icons.AutoMirrored.Outlined.CallSplit,
                    title = homeText("Ranged fragment", "فرگمنت بازه‌ای"),
                    subtitle = homeText(
                        "Split the ClientHello into random-sized pieces.",
                        "ClientHello را به تکه‌های با اندازهٔ تصادفی تقسیم می‌کند.",
                    ),
                    checked = s.fragmentEnabled,
                    accent = accent,
                    onCheckedChange = { v -> save { it.copy(fragmentEnabled = v) } },
                )
                if (s.fragmentEnabled) {
                    PowRowDivider()
                    PowPickerRow(
                        icon = Icons.AutoMirrored.Outlined.CallSplit,
                        label = homeText("Packets", "بسته‌ها"),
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
                                "Example: length 100-200, delay 10-20. A link's own fragment settings still win.",
                                "مثال: طول 100-200 و تأخیر 10-20. تنظیم فرگمنت خود لینک همچنان اولویت دارد.",
                            ),
                        )
                    }
                }
            }

            PowCard {
                PowSwitchRow(
                    icon = Icons.Outlined.Radar,
                    title = homeText("UDP noise", "نویز UDP"),
                    subtitle = homeText(
                        "Send a few random UDP packets just before connecting.",
                        "درست قبل از اتصال چند بستهٔ UDP تصادفی می‌فرستد.",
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
                                range = 1..BpbSettings.MAX_NOISE_COUNT,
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

            PowCard {
                PowSwitchRow(
                    icon = Icons.Outlined.Public,
                    title = homeText("Sanction bypass", "دور زدن تحریم"),
                    subtitle = homeText(
                        "Sanctioned services resolve via anti-sanction DNS and go direct.",
                        "سرویس‌های تحریمی با DNS ضدتحریم حل و مستقیم وصل می‌شوند.",
                    ),
                    checked = s.sanctionEnabled,
                    accent = accent,
                    onCheckedChange = { v -> save { it.copy(sanctionEnabled = v) } },
                )
                if (s.sanctionEnabled) {
                    PowRowDivider()
                    BpbSanctionBody(s = s, accent = accent, save = ::save)
                }
            }

            PowCard {
                PowSwitchRow(
                    icon = Icons.Outlined.Block,
                    title = homeText("Block ads", "مسدودسازی تبلیغات"),
                    subtitle = homeText(
                        "Ad and tracker domains never load (category-ads-all).",
                        "دامنه‌های تبلیغاتی و ردیاب‌ها اصلاً بارگذاری نمی‌شوند.",
                    ),
                    checked = s.blockAds,
                    accent = accent,
                    onCheckedChange = { v -> save { it.copy(blockAds = v) } },
                )
                PowRowDivider()
                PowSwitchRow(
                    icon = Icons.Outlined.BugReport,
                    title = homeText("Block malware", "مسدودسازی بدافزار"),
                    subtitle = homeText(
                        "Known malware domains and IPs are refused.",
                        "دامنه‌ها و آی‌پی‌های شناخته‌شدهٔ بدافزار رد می‌شوند.",
                    ),
                    checked = s.blockMalware,
                    accent = accent,
                    onCheckedChange = { v -> save { it.copy(blockMalware = v) } },
                )
                PowRowDivider()
                PowSwitchRow(
                    icon = Icons.Outlined.Shield,
                    title = homeText("Block phishing", "مسدودسازی فیشینگ"),
                    subtitle = homeText(
                        "Scam and phishing domains and IPs are refused.",
                        "دامنه‌ها و آی‌پی‌های کلاهبرداری و فیشینگ رد می‌شوند.",
                    ),
                    checked = s.blockPhishing,
                    accent = accent,
                    onCheckedChange = { v -> save { it.copy(blockPhishing = v) } },
                )
                if (s.blockEnabled) {
                    // Resolve against the on-device geo data so a category the
                    // bundled dat predates is explained here, not silently dead.
                    val plan = remember(context, s.blockAds, s.blockMalware, s.blockPhishing) {
                        BlockLists.refresh(context)
                    }
                    Column(
                        modifier = Modifier.padding(horizontal = PowPad, vertical = 6.dp),
                    ) {
                        PowHint(
                            if (plan.missing.isEmpty()) {
                                homeText(
                                    "Applies on the next connect, in every Xray-based engine. Iranian sites and sanction bypass keep priority.",
                                    "از اتصال بعدی در همهٔ موتورهای مبتنی بر Xray اعمال می‌شود. سایت‌های ایرانی و دور زدن تحریم اولویت دارند.",
                                )
                            } else {
                                homeText(
                                    "Your geo data has no ${plan.missing.joinToString(", ")} list yet — update geo data in Settings, then reconnect.",
                                    "داده‌های جغرافیایی شما هنوز فهرست ${plan.missing.joinToString("، ")} را ندارد — داده‌ها را در تنظیمات به‌روز کنید و دوباره وصل شوید.",
                                )
                            },
                        )
                    }
                }
            }

            PowCard {
                PowSwitchRow(
                    icon = Icons.Outlined.Hub,
                    title = homeText("Chain Proxy exit", "خروجی زنجیره‌ای (Chain Proxy)"),
                    subtitle = homeText(
                        "A second proxy dialed through the tunnel; its server becomes your exit.",
                        "یک پروکسی دوم که از داخل تونل وصل می‌شود و سرورش خروجی شما می‌شود.",
                    ),
                    checked = s.chainEnabled,
                    accent = accent,
                    onCheckedChange = { v -> save { it.copy(chainEnabled = v) } },
                )
                if (s.chainEnabled) {
                    PowRowDivider()
                    BpbChainBody(s = s, accent = accent, save = ::save)
                }
            }
        }
    }
}

/**
 * Chain Proxy link entry. A saved link is shown masked (protocol + host:port
 * only — credentials never render); editing replaces it after validation.
 */
@Composable
private fun BpbChainBody(
    s: BpbSettings,
    accent: Color,
    save: ((BpbSettings) -> BpbSettings) -> Unit,
) {
    var editing by remember { mutableStateOf(s.chainUri.isBlank()) }
    var text by remember { mutableStateOf("") }
    val savedPlan = remember(s.chainUri) {
        s.chainUri.takeIf { it.isNotBlank() }?.let { ChainProxy.parse(it) }
    }
    val draftPlan = remember(text) {
        text.trim().takeIf { it.isNotEmpty() }?.let { ChainProxy.parse(it) }
    }
    Column(
        modifier = Modifier.padding(horizontal = PowPad, vertical = 6.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        PowHint(
            homeText(
                "Applies on the next connect in the Xray, TIP Panel and TIP Serverless engines (not TIP Direct, TIP PoW, Tor or Geph). Iranian sites, sanction bypass and Block keep priority. With Serverless the exit IP becomes the chain server's instead of your own.",
                "از اتصال بعدی در موتورهای Xray و TIP Panel و TIP Serverless اعمال می‌شود (نه TIP Direct و TIP PoW و Tor و Geph). سایت‌های ایرانی، دور زدن تحریم و مسدودسازی اولویت دارند. با Serverless آی‌پی خروجی به‌جای آی‌پی خودتان، آی‌پی سرور زنجیره می‌شود.",
            ),
        )
        if (!editing && savedPlan != null) {
            Text(
                homeLtr("${savedPlan.protocolLabel} · ${savedPlan.endpointLabel}"),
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
                    Text(homeText("Replace link", "جایگزینی لینک"), color = accent)
                }
                TextButton(
                    onClick = { save { it.copy(chainUri = "") }; editing = true },
                ) {
                    Text(
                        homeText("Clear", "پاک کردن"),
                        color = Color(0xFFFF7A88),
                    )
                }
            }
        } else {
            if (!editing && s.chainUri.isNotBlank()) {
                PowHint(
                    homeText(
                        "The saved chain link could not be read — paste a new one.",
                        "لینک زنجیرهٔ ذخیره‌شده خوانده نشد — یک لینک تازه بچسبانید.",
                    ),
                )
            }
            OutlinedTextField(
                value = text,
                onValueChange = { text = it.trim() },
                modifier = Modifier.fillMaxWidth(),
                label = {
                    Text(
                        homeText(
                            "Chain link (vless / trojan / vmess / ss / wireguard / socks / http)",
                            "لینک زنجیره (vless / trojan / vmess / ss / wireguard / socks / http)",
                        ),
                        fontSize = 11.sp,
                    )
                },
                singleLine = true,
                isError = text.isNotEmpty() && draftPlan == null,
                colors = bpbFieldColors(accent),
            )
            if (text.isNotEmpty() && draftPlan == null) {
                PowHint(
                    homeText(
                        "This link could not be read. Check it and try again.",
                        "این لینک خوانده نشد. بررسی‌اش کنید و دوباره تلاش کنید.",
                    ),
                )
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.End,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (savedPlan != null) {
                    TextButton(onClick = { editing = false; text = "" }) {
                        Text(homeText("Cancel", "لغو"), color = accent)
                    }
                }
                TextButton(
                    enabled = draftPlan != null,
                    onClick = {
                        save { it.copy(chainUri = text.trim()) }
                        editing = false
                        text = ""
                    },
                ) {
                    Text(homeText("Apply chain link", "اعمال لینک زنجیره"), color = accent)
                }
            }
        }
    }
}

@Composable
private fun BpbSanctionBody(
    s: BpbSettings,
    accent: Color,
    save: ((BpbSettings) -> BpbSettings) -> Unit,
) {
    var dnsText by remember { mutableStateOf(s.sanctionDns) }
    var domainsText by remember { mutableStateOf(s.sanctionCustomDomains.joinToString("\n")) }
    val dnsValid = BpbSettings.isUsableDnsAddress(dnsText)
    Column(
        modifier = Modifier.padding(horizontal = PowPad, vertical = 6.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        PowHint(
            homeText(
                "Separate from direct access to Iranian sites: this is for foreign services that block Iran.",
                "جدا از دسترسی مستقیم به سایت‌های ایرانی است؛ این برای سرویس‌های خارجی‌ای است که ایران را مسدود می‌کنند.",
            ),
        )
        SanctionCategories.ALL.forEach { category ->
            val checked = category.key in s.sanctionCategories
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 40.dp)
                    .clickable {
                        save {
                            it.copy(
                                sanctionCategories = if (checked) {
                                    it.sanctionCategories - category.key
                                } else {
                                    it.sanctionCategories + category.key
                                },
                            )
                        }
                    }
                    .padding(vertical = 2.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Checkbox(
                    checked = checked,
                    onCheckedChange = null,
                    colors = CheckboxDefaults.colors(checkedColor = accent),
                )
                Text(
                    sanctionCategoryLabel(category.key),
                    color = UacColors.TextPrimary,
                    fontSize = 13.5.sp,
                    fontWeight = FontWeight.Medium,
                )
            }
        }
        OutlinedTextField(
            value = dnsText,
            onValueChange = { dnsText = it.trim() },
            modifier = Modifier.fillMaxWidth(),
            label = { Text(homeText("Anti-sanction DNS", "DNS ضدتحریم"), fontSize = 11.sp) },
            singleLine = true,
            isError = !dnsValid,
            colors = bpbFieldColors(accent),
        )
        OutlinedTextField(
            value = domainsText,
            onValueChange = { domainsText = it },
            modifier = Modifier.fillMaxWidth(),
            label = {
                Text(
                    homeText("Extra domains (one per line)", "دامنه‌های اضافه (هر خط یکی)"),
                    fontSize = 11.sp,
                )
            },
            minLines = 2,
            colors = bpbFieldColors(accent),
        )
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.End,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            TextButton(
                enabled = dnsValid,
                onClick = {
                    save {
                        it.copy(
                            sanctionDns = dnsText,
                            sanctionCustomDomains = domainsText
                                .split('\n', ',', ';')
                                .map { domain -> domain.trim() }
                                .filter { domain -> domain.isNotEmpty() },
                        )
                    }
                },
            ) {
                Text(homeText("Apply DNS and domains", "اعمال DNS و دامنه‌ها"), color = accent)
            }
        }
    }
}

@Composable
private fun sanctionCategoryLabel(key: String): String = when (key) {
    "openai" -> homeText("OpenAI", "OpenAI")
    "googleAi" -> homeText("Google AI", "Google AI")
    "microsoft" -> homeText("Microsoft", "مایکروسافت")
    "oracle" -> homeText("Oracle", "Oracle")
    "docker" -> homeText("Docker", "Docker")
    "adobe" -> homeText("Adobe", "Adobe")
    "epicGames" -> homeText("Epic Games", "Epic Games")
    "intel" -> homeText("Intel", "Intel")
    "amd" -> homeText("AMD", "AMD")
    "nvidia" -> homeText("NVIDIA", "NVIDIA")
    "asus" -> homeText("ASUS", "ASUS")
    "hp" -> homeText("HP", "HP")
    "lenovo" -> homeText("Lenovo", "Lenovo")
    else -> key
}

/** Range field (`100-200`); saves only when the text parses as a range. */
@Composable
internal fun BpbRangeField(
    label: String,
    value: BpbRange,
    modifier: Modifier = Modifier,
    onValid: (BpbRange) -> Unit,
) {
    var text by remember { mutableStateOf(value.xray) }
    val parsed = BpbRange.parse(text)
    OutlinedTextField(
        value = text,
        onValueChange = { raw ->
            text = raw.filter { it.isDigit() || it == '-' }.take(11)
            BpbRange.parse(text)?.takeIf { it != value }?.let(onValid)
        },
        modifier = modifier,
        label = { Text(label, fontSize = 11.sp) },
        singleLine = true,
        isError = parsed == null,
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
        colors = bpbFieldColors(UacColors.DisconnectedBlue),
    )
}

@Composable
internal fun BpbIntField(
    label: String,
    value: Int,
    range: IntRange,
    modifier: Modifier = Modifier,
    onValid: (Int) -> Unit,
) {
    var text by remember { mutableStateOf(value.toString()) }
    val valid = text.toIntOrNull()?.let { it in range } == true
    OutlinedTextField(
        value = text,
        onValueChange = { raw ->
            text = raw.filter(Char::isDigit).take(4)
            text.toIntOrNull()?.takeIf { it in range && it != value }?.let(onValid)
        },
        modifier = modifier,
        label = { Text(label, fontSize = 11.sp) },
        singleLine = true,
        isError = !valid,
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
        colors = bpbFieldColors(UacColors.DisconnectedBlue),
    )
}

@Composable
private fun bpbFieldColors(accent: Color) = OutlinedTextFieldDefaults.colors(
    focusedTextColor = Color.White,
    unfocusedTextColor = Color.White,
    focusedBorderColor = accent,
    unfocusedBorderColor = Color.White.copy(alpha = 0.14f),
    focusedLabelColor = UacColors.TextSecondary,
    unfocusedLabelColor = UacColors.TextSecondary,
    cursorColor = accent,
)
