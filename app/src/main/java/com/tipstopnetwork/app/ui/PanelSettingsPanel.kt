package com.tipstopnetwork.app.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material.icons.outlined.Cloud
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material.icons.outlined.Link
import androidx.compose.material.icons.outlined.QrCode2
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.WarningAmber
import androidx.compose.material.icons.rounded.IosShare
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.tipstopnetwork.app.engine.panel.PanelConfig
import com.tipstopnetwork.app.engine.panel.PanelFetcher
import com.tipstopnetwork.app.engine.panel.PanelPhase
import com.tipstopnetwork.app.engine.panel.PanelStatusStore
import com.tipstopnetwork.app.engine.panel.PanelStore
import com.tipstopnetwork.app.engine.panel.PanelUsage
import com.tipstopnetwork.app.profiles.Base64Codec
import com.tipstopnetwork.app.profiles.PhoneImportQr
import com.tipstopnetwork.app.ui.theme.UacColors
import java.text.DateFormat
import java.util.Date
import kotlinx.coroutines.launch

private val PanelAccent = Color(0xFF1E88E5)

/**
 * Panel configs page (TIP Panel engine): BPB-style panel subscription links
 * and hand-pasted configs -> imported VLESS/Trojan/WARP configs, tap to
 * select, copy/share/QR export, connect from Home. Optional Cloudflare
 * worker usage card (token stays in app-private prefs, only ever sent to
 * api.cloudflare.com). Inspired by BPB-VPN (bia-pain-bache).
 *
 * [showSetupHint] is set when Home routed here because Panel was selected
 * with no config yet, so the page explains itself instead of erroring.
 */
@Composable
internal fun PanelSettingsScreen(onBack: () -> Unit, showSetupHint: Boolean = false) {
    ToolPageScaffold(
        accent = PanelAccent,
        verticalSpacing = PowGap,
        header = {
            PowCompactHeader(
                accent = PanelAccent,
                onBack = onBack,
                title = homeText("Panel configs", "کانفیگ‌های پنل"),
                subtitle = homeText(
                    "TIP Panel · import, select and export configs",
                    "موتور پنل · ورود، انتخاب و خروجی کانفیگ‌ها",
                ),
                icon = Icons.Outlined.Link,
            )
        },
    ) {
        item { PanelSettingsPanel(showSetupHint = showSetupHint) }
    }
}

@Composable
internal fun PanelSettingsPanel(showSetupHint: Boolean = false) {
    val context = LocalContext.current
    val store = remember(context) { PanelStore.get(context) }
    val state by store.state.collectAsStateWithLifecycle()
    val status by PanelStatusStore.status.collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()
    var newLinks by remember { mutableStateOf("") }
    var addError by remember { mutableStateOf(false) }
    var manualText by remember { mutableStateOf("") }
    // (added, invalid) of the last hand import; text rendered in composition
    // because homeText is @Composable and cannot run inside onClick.
    var manualResult by remember { mutableStateOf<Pair<Int, Int>?>(null) }
    // 1 = one copied, 2 = all copied, 3 = all copied as Base64.
    var exportNotice by remember { mutableStateOf(0) }
    var qrConfig by remember { mutableStateOf<PanelConfig?>(null) }
    var accountId by remember(state.cfAccountId) { mutableStateOf(state.cfAccountId) }
    var workerName by remember(state.cfWorkerName) { mutableStateOf(state.cfWorkerName) }
    var tokenInput by remember { mutableStateOf("") }

    // Auto-refresh stale subscriptions (>6h) when the screen opens.
    LaunchedEffect(Unit) {
        if (PanelFetcher.isStale(store.snapshot())) {
            PanelFetcher.refresh(context)
        }
    }

    PowDirectional {
        Column(verticalArrangement = Arrangement.spacedBy(PowGap)) {
            Column(modifier = Modifier.padding(horizontal = PowPad)) {
                if (showSetupHint && state.configs.isEmpty()) {
                    PowHint(
                        homeText(
                            "Panel needs a config first: add your panel subscription " +
                                "link below, or paste configs by hand. Then pick one " +
                                "and connect from Home.",
                            "پنل اول به کانفیگ نیاز دارد: لینک اشتراک پنل را پایین " +
                                "اضافه کنید یا کانفیگ‌ها را دستی بچسبانید. بعد یکی را " +
                                "انتخاب کنید و از خانه وصل شوید.",
                        ),
                        color = Color(0xFFF59E0B),
                    )
                }
                PowHint(
                    homeText(
                        "TIP Panel: paste your own panel address (Worker/Pages) or subscription link and its VLESS, Trojan and WARP " +
                            "configs are imported here — or paste configs directly. " +
                            "Pick one, then connect from Home. " +
                            "The subscription link is a full-access key — never share it. " +
                            "Inspired by BPB-VPN (bia-pain-bache).",
                        "تیپ پنل: آدرس پنل خودتان (Worker/Pages) یا لینک اشتراک را بچسبانید تا کانفیگ‌های VLESS و Trojan و WARP آن " +
                            "اینجا وارد شوند — یا کانفیگ‌ها را مستقیم بچسبانید. " +
                            "یکی را انتخاب کنید و از خانه وصل شوید. " +
                            "لینک اشتراک مثل کلید دسترسی کامل است؛ آن را به کسی ندهید. " +
                            "با الهام از BPB-VPN.",
                    ),
                )
                if (status.phase == PanelPhase.CONNECTED) {
                    PowHint(
                        homeText(
                            "Connected · ${status.protocolBadge} ${status.configName} · " +
                                "exit IP ${status.exitIp.ifBlank { "…" }}",
                            "متصل · ${status.protocolBadge} ${status.configName} · " +
                                "IP خروجی ${status.exitIp.ifBlank { "…" }}",
                        ),
                        color = UacColors.ConnectedGreen,
                    )
                }
            }

            PowCard {
                Column(
                    modifier = Modifier.padding(horizontal = PowPad, vertical = 6.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    OutlinedTextField(
                        value = newLinks,
                        onValueChange = { newLinks = it; addError = false },
                        modifier = Modifier.fillMaxWidth(),
                        label = {
                            Text(homeText("Subscription link(s)", "لینک اشتراک"))
                        },
                        placeholder = { Text("https://…/sub/raw") },
                        colors = toolTextFieldColors(PanelAccent),
                        textStyle = TextStyle(fontSize = 11.sp),
                        isError = addError,
                        supportingText = if (addError) {
                            {
                                Text(
                                    homeText(
                                        "That does not look like a subscription link.",
                                        "این شبیه لینک اشتراک نیست.",
                                    ),
                                    color = Color(0xFFFF7A88),
                                )
                            }
                        } else {
                            null
                        },
                    )
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Button(
                            onClick = {
                                val lines = newLinks.lines().map { it.trim() }
                                    .filter { it.isNotEmpty() }
                                var added = false
                                lines.forEach { line ->
                                    if (PanelFetcher.addSubscription(context, line)) added = true
                                }
                                if (added) {
                                    newLinks = ""
                                    scope.launch { PanelFetcher.refresh(context) }
                                } else {
                                    addError = true
                                }
                            },
                            enabled = newLinks.isNotBlank() && !state.refreshing,
                        ) {
                            Icon(Icons.Outlined.Add, null, modifier = Modifier.size(18.dp))
                            Text(homeText(" Add & fetch", " افزودن و دریافت"))
                        }
                        TextButton(
                            onClick = { scope.launch { PanelFetcher.refresh(context) } },
                            enabled = state.subscriptions.isNotEmpty() && !state.refreshing,
                        ) {
                            if (state.refreshing) {
                                CircularProgressIndicator(
                                    modifier = Modifier.size(16.dp),
                                    color = PanelAccent,
                                )
                            } else {
                                Icon(Icons.Outlined.Refresh, null, modifier = Modifier.size(18.dp))
                            }
                            Text(homeText(" Refresh", " به‌روزرسانی"))
                        }
                    }
                    if (state.refreshError.isNotBlank()) {
                        PowHint(state.refreshError, color = Color(0xFFFF7A88))
                    }
                    state.subscriptions.forEach { sub ->
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = homeLtr(sub.displayUrl),
                                    fontSize = 11.sp,
                                    color = UacColors.TextPrimary,
                                )
                                Text(
                                    text = when {
                                        sub.lastError.isNotBlank() -> sub.lastError
                                        sub.lastFetchedAtMs > 0L -> homeText(
                                            "${sub.configCount} configs · " +
                                                DateFormat.getDateTimeInstance(
                                                    DateFormat.SHORT, DateFormat.SHORT,
                                                ).format(Date(sub.lastFetchedAtMs)),
                                            "${sub.configCount} کانفیگ",
                                        )
                                        else -> homeText("Not fetched yet", "هنوز دریافت نشده")
                                    },
                                    fontSize = 11.sp,
                                    color = if (sub.lastError.isNotBlank()) {
                                        Color(0xFFFF7A88)
                                    } else {
                                        UacColors.TextSecondary
                                    },
                                )
                                if (sub.isPlainHttp) {
                                    Row(verticalAlignment = Alignment.CenterVertically) {
                                        Icon(
                                            Icons.Outlined.WarningAmber,
                                            null,
                                            tint = Color(0xFFF59E0B),
                                            modifier = Modifier.size(14.dp),
                                        )
                                        Text(
                                            text = homeText(
                                                " Plain HTTP — the link travels unencrypted",
                                                " HTTP ساده — لینک بدون رمزنگاری ارسال می‌شود",
                                            ),
                                            fontSize = 11.sp,
                                            color = Color(0xFFF59E0B),
                                        )
                                    }
                                }
                            }
                            IconButton(
                                onClick = { PanelFetcher.removeSubscription(context, sub.url) },
                            ) {
                                Icon(
                                    Icons.Outlined.DeleteOutline,
                                    homeText("Remove subscription", "حذف اشتراک"),
                                    tint = Color(0xFFFF7A88),
                                )
                            }
                        }
                    }
                }
            }

            PowCard {
                Column(
                    modifier = Modifier.padding(horizontal = PowPad, vertical = 6.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text(
                        text = homeText("Import configs by hand", "ورود دستی کانفیگ"),
                        fontSize = 13.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = UacColors.TextPrimary,
                    )
                    PowHint(
                        homeText(
                            "Paste VLESS, Trojan, VMess, Shadowsocks or WireGuard links " +
                                "(one per line), a Base64 subscription blob, or Xray JSON. " +
                                "Hand-imported configs stay even when subscriptions refresh.",
                            "لینک‌های VLESS و Trojan و VMess و Shadowsocks یا WireGuard را " +
                                "(هر کدام در یک خط)، متن Base64 اشتراک، یا JSON اکس‌ری را " +
                                "بچسبانید. کانفیگ‌های دستی با به‌روزرسانی اشتراک پاک نمی‌شوند.",
                        ),
                    )
                    OutlinedTextField(
                        value = manualText,
                        onValueChange = { manualText = it; manualResult = null },
                        modifier = Modifier.fillMaxWidth().heightIn(min = 72.dp, max = 160.dp),
                        label = {
                            Text(homeText("Configs", "کانفیگ‌ها"))
                        },
                        placeholder = { Text("vless://…\ntrojan://…") },
                        colors = toolTextFieldColors(PanelAccent),
                        textStyle = TextStyle(fontSize = 11.sp),
                    )
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Button(
                            onClick = {
                                val result =
                                    PanelFetcher.importManual(context, manualText)
                                if (result.first > 0) manualText = ""
                                manualResult = result
                            },
                            enabled = manualText.isNotBlank(),
                        ) {
                            Icon(Icons.Outlined.Add, null, modifier = Modifier.size(18.dp))
                            Text(homeText(" Import", " وارد کردن"))
                        }
                        if (state.configs.any { it.isManual }) {
                            TextButton(
                                onClick = { PanelFetcher.clearManual(context) },
                            ) {
                                Text(
                                    homeText(
                                        "Delete hand-imported",
                                        "حذف دستی‌ها",
                                    ),
                                )
                            }
                        }
                    }
                    manualResult?.let { (added, invalid) ->
                        PowHint(
                            if (added > 0) {
                                homeText(
                                    "Imported $added config(s)" +
                                        if (invalid > 0) " · $invalid skipped" else "",
                                    "$added کانفیگ وارد شد" +
                                        if (invalid > 0) " · $invalid رد شد" else "",
                                )
                            } else {
                                homeText(
                                    "No usable config found in that text.",
                                    "کانفیگ قابل‌استفاده‌ای در این متن پیدا نشد.",
                                )
                            },
                            color = if (added > 0) {
                                UacColors.ConnectedGreen
                            } else {
                                Color(0xFFFF7A88)
                            },
                        )
                    }
                }
            }

            PowCard {
                Column(
                    modifier = Modifier.padding(horizontal = PowPad, vertical = 6.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    Text(
                        text = homeText(
                            "Configs (${state.configs.size})",
                            "کانفیگ‌ها (${state.configs.size})",
                        ),
                        fontSize = 13.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = UacColors.TextPrimary,
                    )
                    if (state.configs.isEmpty()) {
                        PowHint(
                            homeText(
                                "No configs yet. Add a subscription link or paste " +
                                    "configs above.",
                                "هنوز کانفیگی نیست. بالا لینک اشتراک اضافه کنید یا " +
                                    "کانفیگ بچسبانید.",
                            ),
                        )
                    }
                    state.configs.forEach { config ->
                        val selected = config.id == state.selectedId
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable { store.update { it.copy(selectedId = config.id) } }
                                .padding(vertical = 6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Text(
                                text = config.protocol.badge,
                                fontSize = 10.sp,
                                fontWeight = FontWeight.Bold,
                                color = PanelAccent,
                            )
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = config.name,
                                    fontSize = 13.sp,
                                    color = UacColors.TextPrimary,
                                )
                                Text(
                                    text = homeLtr(
                                        config.endpointLabel +
                                            if (config.isManual) " · manual" else "",
                                    ),
                                    fontSize = 11.sp,
                                    color = UacColors.TextSecondary,
                                )
                            }
                            if (selected) {
                                Icon(
                                    Icons.Outlined.Check,
                                    homeText("Selected", "انتخاب‌شده"),
                                    tint = UacColors.ConnectedGreen,
                                    modifier = Modifier.size(18.dp),
                                )
                            }
                            IconButton(
                                onClick = {
                                    copyPanelExport(context, panelExportText(listOf(config)))
                                    exportNotice = 1
                                },
                                modifier = Modifier.size(36.dp),
                            ) {
                                Icon(
                                    Icons.Outlined.ContentCopy,
                                    homeText("Copy config", "کپی کانفیگ"),
                                    tint = UacColors.TextSecondary,
                                    modifier = Modifier.size(17.dp),
                                )
                            }
                            IconButton(
                                onClick = {
                                    sharePanelExport(context, panelExportText(listOf(config)))
                                },
                                modifier = Modifier.size(36.dp),
                            ) {
                                Icon(
                                    Icons.Rounded.IosShare,
                                    homeText("Share config", "اشتراک کانفیگ"),
                                    tint = UacColors.TextSecondary,
                                    modifier = Modifier.size(17.dp),
                                )
                            }
                            if (config.rawUri.isNotBlank()) {
                                IconButton(
                                    onClick = { qrConfig = config },
                                    modifier = Modifier.size(36.dp),
                                ) {
                                    Icon(
                                        Icons.Outlined.QrCode2,
                                        homeText("Show QR", "نمایش QR"),
                                        tint = UacColors.TextSecondary,
                                        modifier = Modifier.size(17.dp),
                                    )
                                }
                            }
                            if (config.isManual) {
                                IconButton(
                                    onClick = {
                                        PanelFetcher.removeManualConfig(context, config.id)
                                    },
                                    modifier = Modifier.size(36.dp),
                                ) {
                                    Icon(
                                        Icons.Outlined.DeleteOutline,
                                        homeText("Delete config", "حذف کانفیگ"),
                                        tint = Color(0xFFFF7A88),
                                        modifier = Modifier.size(17.dp),
                                    )
                                }
                            }
                        }
                    }
                    if (state.configs.isNotEmpty()) {
                        Spacer(Modifier.height(4.dp))
                        PowHint(
                            homeText(
                                "Exported configs contain credentials (keys and " +
                                    "passwords). Anyone holding one can use your panel.",
                                "کانفیگ‌های خروجی داخلشان اطلاعات ورود (کلید و گذرواژه) " +
                                    "هست. هر کس آن را داشته باشد می‌تواند از پنل شما " +
                                    "استفاده کند.",
                            ),
                            color = Color(0xFFF59E0B),
                        )
                        Row(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            TextButton(
                                onClick = {
                                    copyPanelExport(context, panelExportText(state.configs))
                                    exportNotice = 2
                                },
                            ) {
                                Icon(
                                    Icons.Outlined.ContentCopy,
                                    null,
                                    modifier = Modifier.size(16.dp),
                                )
                                Text(homeText(" Copy all", " کپی همه"))
                            }
                            TextButton(
                                onClick = {
                                    val plain = panelExportText(state.configs)
                                    copyPanelExport(
                                        context,
                                        Base64Codec.encode(plain.toByteArray(Charsets.UTF_8)),
                                    )
                                    exportNotice = 3
                                },
                            ) {
                                Text(homeText("Copy all (Base64)", "کپی همه (Base64)"))
                            }
                            TextButton(
                                onClick = {
                                    sharePanelExport(context, panelExportText(state.configs))
                                },
                            ) {
                                Icon(
                                    Icons.Rounded.IosShare,
                                    null,
                                    modifier = Modifier.size(16.dp),
                                )
                                Text(homeText(" Share all", " اشتراک همه"))
                            }
                        }
                        if (exportNotice != 0) {
                            PowHint(
                                when (exportNotice) {
                                    1 -> homeText(
                                        "Config copied. It contains credentials — " +
                                            "share it only with people you trust.",
                                        "کانفیگ کپی شد. داخلش اطلاعات ورود هست؛ " +
                                            "فقط به آدم‌های مورداعتماد بدهید.",
                                    )
                                    3 -> homeText(
                                        "All configs copied as Base64 subscription text.",
                                        "همهٔ کانفیگ‌ها به‌صورت متن اشتراک Base64 کپی شد.",
                                    )
                                    else -> homeText(
                                        "All ${state.configs.size} configs copied.",
                                        "هر ${state.configs.size} کانفیگ کپی شد.",
                                    )
                                },
                                color = UacColors.ConnectedGreen,
                            )
                        }
                    }
                }
            }

            PowCard {
                Column(
                    modifier = Modifier.padding(horizontal = PowPad, vertical = 6.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(
                            Icons.Outlined.Cloud,
                            null,
                            tint = PanelAccent,
                            modifier = Modifier.size(18.dp),
                        )
                        Text(
                            text = homeText(" Worker usage (optional)", " مصرف ورکر (اختیاری)"),
                            fontSize = 13.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = UacColors.TextPrimary,
                        )
                    }
                    PowHint(
                        homeText(
                            "With a Cloudflare API token + account ID, the app shows worker " +
                                "requests in the last 24h against the 100K free daily cap. " +
                                "The token stays on this device and is only sent to Cloudflare.",
                            "با توکن API کلودفلر و شناسهٔ حساب، درخواست‌های ورکر در ۲۴ ساعت " +
                                "گذشته در برابر سقف رایگان روزانهٔ ۱۰۰ هزار نمایش داده می‌شود. " +
                                "توکن فقط روی همین دستگاه می‌ماند و فقط به کلودفلر ارسال می‌شود.",
                        ),
                    )
                    OutlinedTextField(
                        value = accountId,
                        onValueChange = { accountId = it },
                        modifier = Modifier.fillMaxWidth(),
                        label = { Text(homeText("Account ID", "شناسهٔ حساب")) },
                        singleLine = true,
                        colors = toolTextFieldColors(PanelAccent),
                        textStyle = TextStyle(fontSize = 11.sp),
                    )
                    OutlinedTextField(
                        value = workerName,
                        onValueChange = { workerName = it },
                        modifier = Modifier.fillMaxWidth(),
                        label = { Text(homeText("Worker name (optional)", "نام ورکر (اختیاری)")) },
                        singleLine = true,
                        colors = toolTextFieldColors(PanelAccent),
                        textStyle = TextStyle(fontSize = 11.sp),
                    )
                    OutlinedTextField(
                        value = tokenInput,
                        onValueChange = { tokenInput = it },
                        modifier = Modifier.fillMaxWidth(),
                        label = {
                            Text(
                                if (state.hasCfToken) {
                                    homeText("API token (saved — paste to replace)", "توکن API (ذخیره‌شده)")
                                } else {
                                    homeText("API token", "توکن API")
                                },
                            )
                        },
                        singleLine = true,
                        visualTransformation = if (tokenInput.isEmpty()) {
                            VisualTransformation.None
                        } else {
                            PasswordVisualTransformation()
                        },
                        colors = toolTextFieldColors(PanelAccent),
                        textStyle = TextStyle(fontSize = 11.sp),
                    )
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Button(
                            onClick = {
                                store.update {
                                    it.copy(
                                        cfAccountId = accountId.trim(),
                                        cfWorkerName = workerName.trim(),
                                    )
                                }
                                if (tokenInput.isNotBlank()) {
                                    store.saveCfToken(tokenInput.trim())
                                    tokenInput = ""
                                }
                                scope.launch { PanelFetcher.refreshUsage(context) }
                            },
                            enabled = !state.usageLoading,
                        ) {
                            if (state.usageLoading) {
                                CircularProgressIndicator(
                                    modifier = Modifier.size(16.dp),
                                    color = Color.White,
                                )
                            } else {
                                Icon(Icons.Outlined.Refresh, null, modifier = Modifier.size(18.dp))
                            }
                            Text(homeText(" Save & check usage", " ذخیره و بررسی مصرف"))
                        }
                        if (state.hasCfToken) {
                            TextButton(
                                onClick = {
                                    store.saveCfToken("")
                                    tokenInput = ""
                                },
                            ) {
                                Text(homeText("Remove token", "حذف توکن"))
                            }
                        }
                    }
                    if (state.usageError.isNotBlank()) {
                        PowHint(state.usageError, color = Color(0xFFFF7A88))
                    }
                    val usage = state.usage
                    if (usage != null && state.hasCfToken && state.cfAccountId.isNotBlank()) {
                        val fraction = (usage.totalRequests24h.toFloat() /
                            PanelUsage.FREE_DAILY_CAP.toFloat()).coerceIn(0f, 1f)
                        Text(
                            text = homeText(
                                "${usage.totalRequests24h} / ${PanelUsage.FREE_DAILY_CAP} " +
                                    "requests (24h)" +
                                    if (usage.workerRequests24h > 0L) {
                                        " · this worker ${usage.workerRequests24h}"
                                    } else {
                                        ""
                                    },
                                "${usage.totalRequests24h} از ${PanelUsage.FREE_DAILY_CAP} " +
                                    "درخواست (۲۴ ساعت)",
                            ),
                            fontSize = 12.sp,
                            color = UacColors.TextPrimary,
                        )
                        LinearProgressIndicator(
                            progress = { fraction },
                            modifier = Modifier.fillMaxWidth(),
                            color = if (fraction > 0.85f) Color(0xFFFF7A88) else PanelAccent,
                        )
                    }
                }
            }
        }
    }

    qrConfig?.let { config ->
        PanelConfigQrDialog(config = config, onDismiss = { qrConfig = null })
    }
}

/**
 * Export text for configs: the original URI when there is one, otherwise
 * the Xray outbound JSON (panel JSON imports have no URI). One per line.
 * Contains credentials — callers show the warning; never log this.
 */
private fun panelExportText(configs: List<PanelConfig>): String =
    configs.joinToString("\n") { it.rawUri.ifBlank { it.outboundJson } }

private fun copyPanelExport(context: Context, text: String) {
    val clipboard = context.getSystemService(ClipboardManager::class.java)
    clipboard?.setPrimaryClip(ClipData.newPlainText("TipsTopNetwork panel configs", text))
}

private fun sharePanelExport(context: Context, text: String) {
    val intent = Intent(Intent.ACTION_SEND).apply {
        type = "text/plain"
        putExtra(Intent.EXTRA_TEXT, text)
    }
    runCatching {
        context.startActivity(Intent.createChooser(intent, null))
    }
}

@Composable
private fun PanelConfigQrDialog(config: PanelConfig, onDismiss: () -> Unit) {
    val qr = remember(config.id) {
        PhoneImportQr.bitmap(config.rawUri)?.asImageBitmap()
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = Color(0xFF101C29),
        title = {
            Text(
                homeText("Config QR", "QR کانفیگ"),
                color = Color.White,
            )
        },
        text = {
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Text(
                    homeText(
                        "${config.protocol.badge} · ${config.name}. " +
                            "This QR contains the config credentials.",
                        "${config.protocol.badge} · ${config.name}. " +
                            "این QR اطلاعات ورود کانفیگ را دارد.",
                    ),
                    color = UacColors.TextSecondary,
                    fontSize = 13.sp,
                )
                Spacer(Modifier.height(14.dp))
                if (qr != null) {
                    Image(
                        bitmap = qr,
                        contentDescription = homeText("Config QR code", "کد QR کانفیگ"),
                        modifier = Modifier
                            .size(220.dp)
                            .background(Color.White, RoundedCornerShape(12.dp))
                            .padding(10.dp),
                    )
                } else {
                    PowHint(
                        homeText(
                            "This config is too long for a QR code. Copy it instead.",
                            "این کانفیگ برای QR خیلی بلند است. به‌جایش کپی کنید.",
                        ),
                    )
                }
            }
        },
        confirmButton = {
            OutlinedButton(onClick = onDismiss) {
                Text(homeText("Close", "بستن"))
            }
        },
    )
}
