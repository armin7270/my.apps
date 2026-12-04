package com.tipstopnetwork.app.ui

import android.app.Activity
import android.net.VpnService
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Gamepad
import androidx.compose.material3.Button
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.tipstopnetwork.app.core.ConnectionState
import com.tipstopnetwork.app.core.ConnectionStateStore
import com.tipstopnetwork.app.core.VpnController
import com.tipstopnetwork.app.engine.gamedns.DnsRaceResult
import com.tipstopnetwork.app.engine.gamedns.GameDns
import com.tipstopnetwork.app.engine.gamedns.GameDnsRace
import com.tipstopnetwork.app.engine.gamedns.GameDnsStore
import com.tipstopnetwork.app.engine.gamedns.GameDnsVpnService
import com.tipstopnetwork.app.ui.theme.UacColors
import kotlinx.coroutines.launch

/**
 * Shared small building blocks for the tool screens ported from Blackdey
 * (Game DNS, Clean IP scanner), restyled to TipsTopNetwork's settings design.
 */
@Composable
internal fun EngineCard(content: @Composable ColumnScope.() -> Unit) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .background(UacColors.Surface.copy(alpha = 0.92f))
            .border(1.dp, UacColors.CardBorder, RoundedCornerShape(14.dp))
            .padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
        content = content,
    )
}

@Composable
internal fun EngineTitle(text: String) {
    Text(
        text,
        color = UacColors.TextPrimary,
        fontSize = 14.sp,
        fontWeight = FontWeight.SemiBold,
        textAlign = TextAlign.Start,
    )
}

@Composable
internal fun EngineBody(text: String, color: androidx.compose.ui.graphics.Color = UacColors.TextSecondary) {
    Text(
        text,
        color = color,
        fontSize = 12.sp,
        lineHeight = 17.sp,
        textAlign = TextAlign.Start,
    )
}

@Composable
internal fun EnginePrimaryButton(text: String, enabled: Boolean = true, onClick: () -> Unit) {
    Button(onClick = onClick, enabled = enabled) { Text(text) }
}

@Composable
internal fun EngineSecondaryButton(text: String, enabled: Boolean = true, onClick: () -> Unit) {
    OutlinedButton(onClick = onClick, enabled = enabled) { Text(text) }
}

@Composable
internal fun EngineChip(text: String, selected: Boolean, onClick: () -> Unit) {
    val shape = RoundedCornerShape(50)
    Text(
        text,
        color = if (selected) UacColors.TextPrimary else UacColors.TextSecondary,
        fontSize = 12.sp,
        modifier = Modifier
            .clip(shape)
            .background(if (selected) UacColors.DisconnectedBlue.copy(alpha = 0.18f) else UacColors.Surface.copy(alpha = 0.6f))
            .border(1.dp, if (selected) UacColors.DisconnectedBlue.copy(alpha = 0.5f) else UacColors.CardBorder, shape)
            .clickable(onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 6.dp),
    )
}

/** Game DNS: race public resolvers, then a DNS-only VPN so the game itself stays direct. Ported from Blackdey (AGPL-3.0). */
@Composable
internal fun GameDnsScreen(onBack: () -> Unit) {
    val context = androidx.compose.ui.platform.LocalContext.current
    val store = remember(context) { GameDnsStore.get(context) }
    val settings by store.settings.collectAsStateWithLifecycle()
    val running by GameDnsVpnService.running.collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()
    var racing by remember { mutableStateOf(false) }
    var results by remember { mutableStateOf<List<DnsRaceResult>>(emptyList()) }
    var userList by remember(settings.userList) { mutableStateOf(settings.userList) }
    var domains by remember(settings.domains) { mutableStateOf(settings.domains) }
    var message by remember { mutableStateOf<String?>(null) }
    val accent = UacColors.DisconnectedBlue

    val permission = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { r ->
        if (r.resultCode == Activity.RESULT_OK) GameDnsVpnService.start(context) else message = "اجازهٔ VPN داده نشد"
    }

    fun turnOn() {
        if (settings.primary == null) { message = "اول مسابقه را اجرا کنید یا یک DNS انتخاب کنید"; return }
        // One VPN at a time: stop the main tunnel first (the source also cancelled its
        // Auto connector here; TipsTopNetwork has no auto-engine to cancel).
        if (ConnectionStateStore.state.value != ConnectionState.DISCONNECTED) {
            ConnectionStateStore.tryBeginDisconnect()
            VpnController.stop(context)
        }
        val ask = VpnService.prepare(context)
        if (ask != null) permission.launch(ask) else GameDnsVpnService.start(context)
    }

    ToolPageScaffold(
        accent = accent,
        header = { PowCompactHeader(accent = accent, onBack = onBack, title = "DNS بازی", subtitle = "سریع‌ترین DNS برای بازی‌ها", icon = Icons.Outlined.Gamepad) },
    ) {
        item(key = "state") {
            EngineCard {
                EngineTitle(if (running != null) "روشن · $running" else "خاموش")
                EngineBody(
                    "در این حالت فقط درخواست‌های DNS از برنامه رد می‌شوند و ترافیک خود بازی مستقیم می‌رود؛ برای همین پینگ بالا نمی‌رود. " +
                        "با روشن شدن، تونل اصلی قطع می‌شود (اندروید فقط یک VPN هم‌زمان دارد). " +
                        "اگر در «عبور انتخابی برنامه‌ها» فقط برخی برنامه‌ها را انتخاب کرده‌اید، همان‌ها از این DNS استفاده می‌کنند.",
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (running == null) EnginePrimaryButton("روشن کردن") { turnOn() }
                    else EngineSecondaryButton("خاموش کردن") { GameDnsVpnService.stop(context) }
                }
                message?.let { EngineBody(it, color = UacColors.TextPrimary) }
            }
        }
        item(key = "race") {
            EngineCard {
                EngineTitle("مسابقهٔ DNS")
                EngineBody("به همهٔ DNSها هم‌زمان برای دامنه‌های بازی پرسش واقعی فرستاده می‌شود؛ سریع‌ترینی که درست جواب دهد انتخاب می‌شود. هیچ اطلاعاتی به جایی فرستاده نمی‌شود.")
                OutlinedTextField(domains, { domains = it.take(2_000) }, Modifier.fillMaxWidth().heightIn(min = 64.dp), label = { Text("دامنه‌های بازی (هر خط یکی)") })
                OutlinedTextField(userList, { userList = it.take(8_000) }, Modifier.fillMaxWidth().heightIn(min = 64.dp), label = { Text("DNSهای خودتان: «آی‌پی نام»، هر خط یکی") })
                EnginePrimaryButton(if (racing) "در حال مسابقه…" else "شروع مسابقه", enabled = !racing) {
                    racing = true
                    store.update { it.copy(userList = userList, domains = domains) }
                    scope.launch {
                        try {
                            val s = store.snapshot()
                            results = GameDns.rank(GameDnsRace.race(s.servers(), s.domainList()))
                            results.firstOrNull()?.let { best ->
                                store.update { it.copy(primary = best.server.ip, secondary = results.getOrNull(1)?.server?.ip) }
                                message = "بهترین: ${best.server.name} (${best.medianMs} ms)"
                            } ?: run { message = "هیچ DNS ای جواب نداد" }
                        } catch (e: kotlinx.coroutines.CancellationException) {
                            throw e
                        } catch (e: Throwable) {
                            message = "مسابقه انجام نشد"
                        } finally {
                            racing = false
                        }
                    }
                }
                if (racing) LinearProgressIndicator(Modifier.fillMaxWidth())
            }
        }
        items(results, key = { it.server.ip }) { r ->
            EngineCard {
                Row {
                    Column(Modifier.weight(1f)) {
                        Text("${r.server.name} · ${r.server.ip}", color = UacColors.TextPrimary, fontSize = 14.sp)
                        Text("${r.server.category.fa} · ${r.medianMs} ms · ${(r.successRate * 100).toInt()}٪ پاسخ", color = UacColors.TextSecondary, fontSize = 11.5.sp)
                    }
                    EngineChip(if (settings.primary == r.server.ip) "انتخاب‌شده" else "انتخاب", settings.primary == r.server.ip) {
                        store.update { it.copy(primary = r.server.ip) }
                    }
                }
            }
        }
    }
}
