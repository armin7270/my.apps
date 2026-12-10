package com.tipstopnetwork.app.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material.icons.outlined.Cloud
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material.icons.outlined.Link
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.WarningAmber
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.tipstopnetwork.app.engine.panel.PanelFetcher
import com.tipstopnetwork.app.engine.panel.PanelPhase
import com.tipstopnetwork.app.engine.panel.PanelStatusStore
import com.tipstopnetwork.app.engine.panel.PanelStore
import com.tipstopnetwork.app.engine.panel.PanelUsage
import com.tipstopnetwork.app.ui.theme.UacColors
import java.text.DateFormat
import java.util.Date
import kotlinx.coroutines.launch

private val PanelAccent = Color(0xFF1E88E5)

/**
 * TIP Panel settings: BPB-style panel subscription links -> imported
 * VLESS/Trojan/WARP configs, tap to select, connect from Home. Optional
 * Cloudflare worker usage card (token stays in app-private prefs, only ever
 * sent to api.cloudflare.com). Inspired by BPB-VPN (bia-pain-bache).
 */
@Composable
internal fun PanelSettingsScreen(onBack: () -> Unit) {
    ToolPageScaffold(
        accent = PanelAccent,
        verticalSpacing = PowGap,
        header = {
            PowCompactHeader(
                accent = PanelAccent,
                onBack = onBack,
                title = homeText("TIP Panel", "پنل"),
                subtitle = homeText(
                    "Panel subscription configs",
                    "کانفیگ‌های اشتراک پنل",
                ),
                icon = Icons.Outlined.Link,
            )
        },
    ) {
        item { PanelSettingsPanel() }
    }
}

@Composable
internal fun PanelSettingsPanel() {
    val context = LocalContext.current
    val store = remember(context) { PanelStore.get(context) }
    val state by store.state.collectAsStateWithLifecycle()
    val status by PanelStatusStore.status.collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()
    var newLinks by remember { mutableStateOf("") }
    var addError by remember { mutableStateOf(false) }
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
                PowHint(
                    homeText(
                        "Paste your panel subscription link and its VLESS, Trojan and WARP " +
                            "configs are imported here. Pick one, then connect from Home. " +
                            "The subscription link is a full-access key — never share it. " +
                            "Inspired by BPB-VPN (bia-pain-bache).",
                        "لینک اشتراک پنل را بچسبانید تا کانفیگ‌های VLESS و Trojan و WARP آن " +
                            "اینجا وارد شوند. یکی را انتخاب کنید و از خانه وصل شوید. " +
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
                                "No configs yet. Add a subscription link above.",
                                "هنوز کانفیگی نیست. بالا یک لینک اشتراک اضافه کنید.",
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
                                    text = homeLtr(config.endpointLabel),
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
}
