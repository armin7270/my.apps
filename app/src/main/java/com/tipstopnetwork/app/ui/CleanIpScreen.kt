package com.tipstopnetwork.app.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.CheckCircle
import androidx.compose.material.icons.outlined.CleaningServices
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.tipstopnetwork.app.core.ConnectionState
import com.tipstopnetwork.app.core.ConnectionStateStore
import com.tipstopnetwork.app.engine.scanner.CleanIpProbe
import com.tipstopnetwork.app.engine.scanner.CleanIpRanges
import com.tipstopnetwork.app.engine.scanner.CleanIpResult
import com.tipstopnetwork.app.engine.scanner.CleanIpScoring
import com.tipstopnetwork.app.engine.scanner.CleanIpStore
import com.tipstopnetwork.app.profiles.DirectCompatProfileParser
import com.tipstopnetwork.app.ui.theme.GlassSurface
import com.tipstopnetwork.app.ui.theme.UacColors
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Clean-IP scanner: samples Cloudflare's ranges (or the user's), measures each address with the
 * SNI of the user's own Cloudflare config, ranks them, and hands the best to the app as this
 * network's connect pool for every Cloudflare-fronted config.
 * Ported from Blackdey (AGPL-3.0), restyled to TipsTopNetwork's settings design.
 */
@Composable
internal fun CleanIpScreen(onBack: () -> Unit) {
    val context = LocalContext.current
    val store = remember(context) { CleanIpStore(context) }
    val scope = rememberCoroutineScope()
    val defaultSni = remember(context) {
        store.frontableProfiles().firstNotNullOfOrNull { p -> DirectCompatProfileParser.parseIdentity(p)?.let { it.sni.ifBlank { it.host } } }
            ?: "speed.cloudflare.com"
    }
    var sni by remember { mutableStateOf(store.last()?.sni ?: defaultSni) }
    var ranges by remember { mutableStateOf(store.userRanges()) }
    var count by remember { mutableIntStateOf(120) }
    var ipv6 by remember { mutableStateOf(false) }
    var job by remember { mutableStateOf<Job?>(null) }
    var done by remember { mutableIntStateOf(0) }
    var total by remember { mutableIntStateOf(0) }
    var results by remember { mutableStateOf<List<CleanIpResult>>(emptyList()) }
    var currentIp by remember { mutableStateOf<String?>(null) }
    var currentOk by remember { mutableStateOf<Boolean?>(null) }
    var cleanFound by remember { mutableIntStateOf(0) }
    var message by remember { mutableStateOf<String?>(null) }
    val connected = ConnectionStateStore.state.value == ConnectionState.CONNECTED
    val accent = UacColors.DisconnectedBlue

    fun scan() {
        job = scope.launch {
            message = null
            store.saveUserRanges(ranges)
            val user = CleanIpRanges.parseUser(ranges)
            val ips = buildList {
                addAll(CleanIpRanges.sampleV4(user.ifEmpty { CleanIpRanges.V4 }, count))
                if (ipv6) addAll(CleanIpRanges.sampleV6(count / 4))
            }
            total = ips.size; done = 0; results = emptyList()
            currentIp = null; currentOk = null; cleanFound = 0
            val samples = CleanIpProbe.measureAll(ips, CleanIpProbe.Options(sni = sni.trim().ifBlank { "speed.cloudflare.com" }), parallel = 16) { sample ->
                done++
                currentIp = sample.ip
                val clean = CleanIpScoring.score(sample) > 0.0
                currentOk = clean
                if (clean) cleanFound++
            }
            results = CleanIpScoring.rank(samples).take(30)
            store.save(results.map { it.sample.ip }, sni)
            message = if (results.isEmpty()) "هیچ آی‌پی سالمی با این SNI پیدا نشد. SNI دیگری امتحان کنید." else "${results.size} آی‌پی سالم پیدا شد."
            job = null
        }
    }

    ToolPageScaffold(
        accent = accent,
        header = {
            PowCompactHeader(accent = accent, onBack = onBack, title = "اسکنر آی‌پی تمیز", subtitle = "Cloudflare · با SNI کانفیگ خودتان", icon = Icons.Outlined.CleaningServices)
        },
    ) {
        item(key = "intro") {
            EngineCard {
                EngineBody(
                    "آی‌پی‌ها مستقیم از خط خودتان سنجیده می‌شوند: اتصال TCP، دست‌دهی TLS با همان SNI کانفیگ، و پاسخ واقعی کلودفلر. " +
                        "آی‌پی‌ای که TCP دارد ولی TLS را فیلتر می‌کند تمیز حساب نمی‌شود." +
                        if (connected) "\nتونل وصل است؛ اسکن همچنان از خط مستقیم انجام می‌شود (برنامه از تونل خودش مستثناست)." else "",
                )
                OutlinedTextField(sni, { sni = it.trim().take(253) }, Modifier.fillMaxWidth(), label = { Text("SNI") }, singleLine = true)
                OutlinedTextField(
                    ranges, { ranges = it.take(20_000) }, Modifier.fillMaxWidth().heightIn(min = 72.dp),
                    label = { Text("رنج‌ها یا آی‌پی‌های خودتان (اختیاری، هر خط یکی)") },
                )
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    listOf(60, 120, 300).forEach { n -> EngineChip("$n آی‌پی", count == n) { count = n } }
                    EngineChip("IPv6 هم", ipv6) { ipv6 = !ipv6 }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (job == null) EnginePrimaryButton("شروع اسکن") { scan() }
                    else EngineSecondaryButton("توقف") { job?.cancel(); job = null }
                }
                message?.let { EngineBody(it, color = UacColors.TextPrimary) }
            }
        }
        if (total > 0) {
            item(key = "scanlive") {
                ScanLiveCard(
                    scanning = job != null,
                    done = done,
                    total = total,
                    cleanFound = cleanFound,
                    currentIp = currentIp,
                    currentOk = currentOk,
                )
            }
        }
        if (results.isNotEmpty()) {
            item(key = "apply") {
                EngineCard {
                    EngineTitle("استفاده")
                    EngineBody("بهترین آی‌پی‌ها برای همهٔ کانفیگ‌های CDN (WS / gRPC / XHTTP / HTTPUpgrade با TLS) روی همین شبکه به‌کار می‌روند. کانفیگ‌های REALITY و ECH دست نمی‌خورند.")
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        EnginePrimaryButton("استفاده برای کانفیگ‌هایم") {
                            scope.launch {
                                val n = withContext(Dispatchers.IO) { store.applyToConfigs(results.map { it.sample.ip }) }
                                message = if (n == 0) "کانفیگ CDN ای در Xray نیست." else "برای $n کانفیگ روی این شبکه تنظیم شد."
                            }
                        }
                        EngineSecondaryButton("کپی") {
                            copy(context, results.joinToString("\n") { it.sample.ip })
                            message = "کپی شد"
                        }
                    }
                }
            }
        }
        itemsIndexed(results, key = { _, r -> r.sample.ip }) { index, r ->
            EngineCard {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Text(r.sample.ip, color = UacColors.TextPrimary, fontSize = 15.5.sp, fontWeight = FontWeight.SemiBold, fontFamily = FontFamily.Monospace)
                            if (index == 0) {
                                Text(
                                    homeText("BEST", "بهترین"),
                                    color = UacColors.ConnectedGreen, fontSize = 10.5.sp, fontWeight = FontWeight.Bold,
                                    modifier = Modifier
                                        .clip(RoundedCornerShape(percent = 50))
                                        .background(UacColors.ConnectedGreen.copy(alpha = 0.14f))
                                        .border(1.dp, UacColors.ConnectedGreen.copy(alpha = 0.45f), RoundedCornerShape(percent = 50))
                                        .padding(horizontal = 8.dp, vertical = 2.dp),
                                )
                            }
                        }
                        Text(
                            "${r.sample.medianMs} ms · پایداری ${(r.sample.successRate * 100).toInt()}٪" +
                                (r.sample.jitterMs?.let { " · نوسان $it ms" } ?: "") + (r.sample.colo?.let { " · $it" } ?: ""),
                            color = UacColors.TextSecondary, fontSize = 11.5.sp,
                        )
                    }
                    Text("${r.score.toInt()}", color = UacColors.ConnectedGreen, fontSize = 17.sp, fontWeight = FontWeight.Bold)
                }
            }
        }
    }
}

/**
 * Big, clear scan presentation (Task 4): the Direct connecting overlay's
 * visual language — glass panel, stepper phase rows with
 * pending/active/done states, the address being probed in large type,
 * and big counters. Presentation only; the scanner itself is untouched.
 */
@Composable
private fun ScanLiveCard(
    scanning: Boolean,
    done: Int,
    total: Int,
    cleanFound: Int,
    currentIp: String?,
    currentOk: Boolean?,
) {
    GlassSurface(shape = RoundedCornerShape(28.dp), modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(horizontal = 20.dp, vertical = 18.dp)) {
            Text(
                if (scanning) homeText("Scanning…", "در حال اسکن…") else homeText("Scan complete", "اسکن کامل شد"),
                color = UacColors.TextPrimary, fontSize = 19.sp, fontWeight = FontWeight.Bold,
            )
            Spacer(Modifier.height(10.dp))
            ScanPhaseRow(
                state = MiniStepState.DONE,
                title = homeText("Preparing ranges", "آماده‌سازی رنج‌ها"),
                detail = homeText("$total addresses sampled", "$total آدرس نمونه‌برداری شد"),
            )
            ScanPhaseRow(
                state = if (scanning) MiniStepState.RUNNING else MiniStepState.DONE,
                title = homeText("Probing IPs", "سنجش آی‌پی‌ها"),
                detail = "$done / $total",
            )
            ScanPhaseRow(
                state = if (scanning) MiniStepState.PENDING else MiniStepState.DONE,
                title = homeText("Ranking results", "رتبه‌بندی نتایج"),
                detail = if (scanning) "" else homeText("$cleanFound clean found", "$cleanFound آی‌پی تمیز پیدا شد"),
            )
            Spacer(Modifier.height(14.dp))
            Text(
                homeText("Now testing", "در حال سنجش"),
                color = UacColors.TextSecondary, fontSize = 12.sp, fontWeight = FontWeight.Medium,
            )
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(
                    currentIp ?: "—",
                    color = UacColors.TextPrimary, fontSize = 29.sp, fontWeight = FontWeight.Bold,
                    fontFamily = FontFamily.Monospace, maxLines = 1,
                )
                when (currentOk) {
                    true -> Text(
                        homeText("CLEAN", "تمیز"),
                        color = UacColors.ConnectedGreen, fontSize = 11.sp, fontWeight = FontWeight.Bold,
                        modifier = Modifier
                            .clip(RoundedCornerShape(percent = 50))
                            .background(UacColors.ConnectedGreen.copy(alpha = 0.14f))
                            .border(1.dp, UacColors.ConnectedGreen.copy(alpha = 0.45f), RoundedCornerShape(percent = 50))
                            .padding(horizontal = 9.dp, vertical = 3.dp),
                    )
                    false -> Text(
                        homeText("FILTERED", "فیلترشده"),
                        color = UacColors.ErrorRed, fontSize = 11.sp, fontWeight = FontWeight.Bold,
                        modifier = Modifier
                            .clip(RoundedCornerShape(percent = 50))
                            .background(UacColors.ErrorRed.copy(alpha = 0.12f))
                            .border(1.dp, UacColors.ErrorRed.copy(alpha = 0.4f), RoundedCornerShape(percent = 50))
                            .padding(horizontal = 9.dp, vertical = 3.dp),
                    )
                    null -> Unit
                }
            }
            Spacer(Modifier.height(16.dp))
            Row(Modifier.fillMaxWidth()) {
                Column(Modifier.weight(1f)) {
                    Text("$done", color = UacColors.TextPrimary, fontSize = 23.sp, fontWeight = FontWeight.Bold, fontFamily = FontFamily.Monospace)
                    Text(homeText("Tested", "سنجیده‌شده"), color = UacColors.TextSecondary, fontSize = 11.5.sp)
                }
                Column(Modifier.weight(1f)) {
                    Text("$cleanFound", color = UacColors.ConnectedGreen, fontSize = 23.sp, fontWeight = FontWeight.Bold, fontFamily = FontFamily.Monospace)
                    Text(homeText("Clean found", "تمیز پیدا شد"), color = UacColors.TextSecondary, fontSize = 11.5.sp)
                }
                Column(Modifier.weight(1f)) {
                    Text("$total", color = UacColors.TextPrimary, fontSize = 23.sp, fontWeight = FontWeight.Bold, fontFamily = FontFamily.Monospace)
                    Text(homeText("Total", "مجموع"), color = UacColors.TextSecondary, fontSize = 11.5.sp)
                }
            }
            Spacer(Modifier.height(14.dp))
            LinearProgressIndicator(
                progress = { if (total > 0) done.toFloat() / total else 0f },
                modifier = Modifier.fillMaxWidth().height(8.dp).clip(RoundedCornerShape(4.dp)),
                color = UacColors.ConnectingCyan,
                trackColor = Color.White.copy(alpha = 0.12f),
            )
        }
    }
}

@Composable
private fun ScanPhaseRow(state: MiniStepState, title: String, detail: String) {
    val active = state == MiniStepState.RUNNING
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier.fillMaxWidth().padding(vertical = 6.dp),
    ) {
        Box(Modifier.size(30.dp), contentAlignment = Alignment.Center) {
            when (state) {
                MiniStepState.DONE -> Icon(
                    Icons.Outlined.CheckCircle, contentDescription = null,
                    tint = UacColors.ConnectedGreen, modifier = Modifier.size(26.dp),
                )
                MiniStepState.RUNNING -> CircularProgressIndicator(
                    modifier = Modifier.size(23.dp), color = UacColors.ConnectingCyan, strokeWidth = 2.5.dp,
                )
                else -> Box(
                    Modifier.size(13.dp)
                        .border(2.dp, UacColors.TextSecondary.copy(alpha = 0.45f), CircleShape),
                )
            }
        }
        Spacer(Modifier.width(12.dp))
        Column {
            Text(
                title,
                color = if (state == MiniStepState.PENDING) UacColors.TextSecondary.copy(alpha = 0.6f) else UacColors.TextPrimary,
                fontSize = 16.5.sp,
                fontWeight = if (active || state == MiniStepState.DONE) FontWeight.SemiBold else FontWeight.Normal,
            )
            if (detail.isNotBlank()) {
                Text(detail, color = UacColors.TextSecondary, fontSize = 12.sp, fontFamily = FontFamily.Monospace)
            }
        }
    }
}

private fun copy(context: Context, text: String) {
    runCatching {
        context.getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("clean ips", text))
    }
}
