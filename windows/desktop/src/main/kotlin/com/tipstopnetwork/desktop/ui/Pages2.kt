package com.tipstopnetwork.desktop.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import com.tipstopnetwork.desktop.engines.DnsForwarder
import com.tipstopnetwork.desktop.engines.FxaClient
import com.tipstopnetwork.desktop.engines.GameDns
import com.tipstopnetwork.desktop.engines.GephQueryEngine
import com.tipstopnetwork.desktop.engines.MozillaVpnClient
import com.tipstopnetwork.desktop.engines.CleanIpScanner
import com.tipstopnetwork.desktop.engines.normalizeGephSecret
import com.tipstopnetwork.desktop.store.AppStore
import com.tipstopnetwork.desktop.store.Secrets
import com.tipstopnetwork.desktop.theme.BrandColors

// ─────────────────────────────── Geph ───────────────────────────────

@Composable
fun GephPage() {
    val scope = rememberCoroutineScope()
    var version by remember { mutableStateOf(0) }
    val st = AppStore.state
    var status by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var progress by remember { mutableStateOf("") }
    var codeInput by remember { mutableStateOf("") }
    var exits by remember { mutableStateOf<List<Pair<String, String>>>(emptyList()) } // country -> label
    val signedIn = Secrets.decrypt(st.gephSecretEnc).isNotEmpty()

    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
        PageTitle("Geph", "Free anonymous account (proof-of-work inside geph5-client, ~1 minute) or your own account code — same as Android.")
        SectionCard("Account") {
            if (!signedIn) {
                Button(enabled = !busy, onClick = {
                    busy = true; status = ""
                    scope.launch {
                        runCatching {
                            withContext(Dispatchers.IO) {
                                val q = GephQueryEngine.start(null)
                                try {
                                    val idx = q.control.startRegistration()
                                    val deadline = System.currentTimeMillis() + 15 * 60_000
                                    var secret: String? = null
                                    while (System.currentTimeMillis() < deadline && secret == null) {
                                        val (prog, s) = q.control.pollRegistration(idx)
                                        withContext(Dispatchers.Main) { progress = "Solving puzzle… ${(prog * 100).toInt()}%" }
                                        secret = s
                                        if (secret == null) Thread.sleep(1500)
                                    }
                                    secret ?: throw IllegalStateException("Registration timed out")
                                } finally {
                                    q.close()
                                }
                            }
                        }.onSuccess { secret ->
                            AppStore.update { it.copy(gephSecretEnc = Secrets.encrypt(secret)) }
                            status = "Free Geph account created and saved."
                            version++
                        }.onFailure { status = "Account creation failed: ${it.message}" }
                        progress = ""
                        busy = false
                    }
                }) { Text(if (busy) "Working…" else "Create free anonymous account") }
                if (progress.isNotEmpty()) Text(progress, fontSize = 12.sp, color = BrandColors.TextMuted, modifier = Modifier.padding(top = 6.dp))
                Spacer(Modifier.height(12.dp))
                OutlinedTextField(codeInput, { codeInput = it }, label = { Text("Existing account code (16–40 digits)") }, modifier = Modifier.fillMaxWidth())
                Spacer(Modifier.height(8.dp))
                Button(enabled = !busy && codeInput.isNotBlank(), onClick = {
                    val normalized = normalizeGephSecret(codeInput)
                    if (normalized == null) { status = "That code is not 16–40 digits."; return@Button }
                    busy = true
                    scope.launch {
                        runCatching {
                            withContext(Dispatchers.IO) {
                                val q = GephQueryEngine.start(normalized)
                                try {
                                    val resp = q.control.brokerRpc(
                                        "get_account_secret_status",
                                        buildJsonArray { add(JsonPrimitive(normalized)) },
                                    )
                                    val state = when (resp) {
                                        is JsonObject -> (resp["current"] as? JsonObject)?.let { "current" } ?: resp.toString()
                                        is JsonPrimitive -> resp.content
                                        else -> resp?.toString() ?: ""
                                    }
                                    check(state == "current") { "Account code is $state" }
                                } finally { q.close() }
                            }
                        }.onSuccess {
                            AppStore.update { it.copy(gephSecretEnc = Secrets.encrypt(normalized)) }
                            status = "Signed in — account code saved."
                            version++
                        }.onFailure { status = "Sign-in failed: ${it.message}" }
                        busy = false
                    }
                }) { Text("Sign in with code") }
            } else {
                val secret = Secrets.decrypt(st.gephSecretEnc)
                Text("Signed in. Account code:", fontSize = 12.sp, color = BrandColors.TextMuted)
                Text(secret.chunked(4).joinToString(" "), fontSize = 14.sp)
                Spacer(Modifier.height(8.dp))
                OutlinedButton(onClick = {
                    AppStore.update { it.copy(gephSecretEnc = "", gephExit = "") }
                    version++
                }) { Text("Forget account") }
            }
            StatusLine(status)
        }
        SectionCard("Exit country") {
            Row {
                Button(enabled = !busy, onClick = {
                    busy = true
                    scope.launch {
                        runCatching {
                            withContext(Dispatchers.IO) {
                                val secret = Secrets.decrypt(AppStore.state.gephSecretEnc).ifEmpty { null }
                                val q = GephQueryEngine.start(secret)
                                try {
                                    val net = q.control.netStatus() ?: throw IllegalStateException("net_status empty")
                                    parseGephExits(net)
                                } finally { q.close() }
                            }
                        }.onSuccess { exits = it; status = "${it.size} exit countries loaded." }
                            .onFailure { status = "Exit list failed: ${it.message}" }
                        busy = false
                    }
                }) { Text("Load exits") }
                TextButton(onClick = { AppStore.update { it.copy(gephExit = "") }; version++ }) { Text("Automatic") }
            }
            exits.forEach { (code, label) ->
                val selected = st.gephExit.equals(code, ignoreCase = true)
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    Text((if (selected) "● " else "") + label, fontSize = 12.sp, modifier = Modifier.weight(1f))
                    if (!selected) TextButton(onClick = { AppStore.update { it.copy(gephExit = code) }; version++ }) { Text("Use") }
                }
            }
            StatusLine(if (st.gephExit.isBlank()) "Current: Automatic" else "Current: ${st.gephExit}")
        }
    }
}

private fun parseGephExits(net: JsonObject): List<Pair<String, String>> {
    val exitsObj = net["exits"] as? JsonObject ?: return emptyList()
    val byCountry = sortedMapOf<String, MutableSet<String>>()
    for ((_, v) in exitsObj) {
        val arr = v as? JsonArray ?: continue
        val meta = arr.getOrNull(1) as? JsonObject ?: continue
        val country = (meta["country"] as? JsonPrimitive)?.content?.uppercase() ?: continue
        if (country.length != 2) continue
        val city = (meta["city"] as? JsonPrimitive)?.content ?: ""
        byCountry.getOrPut(country) { mutableSetOf() } += city
    }
    return byCountry.map { (cc, cities) -> cc to "$cc — ${cities.filter { it.isNotEmpty() }.sorted().joinToString(", ")}" }
}

// ─────────────────────────────── Foxy ───────────────────────────────

@Composable
fun FoxyPage() {
    val scope = rememberCoroutineScope()
    var version by remember { mutableStateOf(0) }
    val st = AppStore.state
    var status by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var useMasque by remember { mutableStateOf(st.foxyUseMasque) }

    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
        PageTitle("Firefox VPN (Foxy)", "Firefox IP Protection via Mozilla's MASQUE proxies, or a Mozilla VPN subscription over WireGuard.")
        SectionCard("Path") {
            Row {
                Checkbox(checked = useMasque, onCheckedChange = {
                    useMasque = it
                    AppStore.update { s -> s.copy(foxyUseMasque = it) }
                    version++
                })
                Text("Firefox IP Protection (MASQUE, free with Firefox account)", fontSize = 12.sp, modifier = Modifier.padding(top = 14.dp))
            }
            Row {
                Checkbox(checked = !useMasque, onCheckedChange = {
                    useMasque = !it
                    AppStore.update { s -> s.copy(foxyUseMasque = !it) }
                    version++
                })
                Text("Mozilla VPN subscription (WireGuard)", fontSize = 12.sp, modifier = Modifier.padding(top = 14.dp))
            }
        }
        if (useMasque) FxaSection(onStatus = { status = it }, onChanged = { version++ })
        else MozillaSection(onStatus = { status = it }, onChanged = { version++ })
        StatusLine(status, isError = status.contains("failed", ignoreCase = true))
    }
}

@Composable
private fun FxaSection(onStatus: (String) -> Unit, onChanged: () -> Unit) {
    val scope = rememberCoroutineScope()
    val st = AppStore.state
    var sessionToken by remember { mutableStateOf("") }
    var refreshToken by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    val signedIn = Secrets.decrypt(st.foxyFxaRefreshEnc).isNotEmpty() || Secrets.decrypt(st.foxyFxaAccessEnc).isNotEmpty()

    SectionCard("Firefox account — MASQUE path") {
        Text(
            "Android signs in inside a WebView (FxA WebChannel). On desktop, sign in at accounts.firefox.com in your browser, " +
                "then paste either a session token (64 hex chars, from a signed-in Firefox session) or a refresh token from a previous desktop sign-in. " +
                "Tokens are stored encrypted on this PC only.",
            fontSize = 12.sp, color = BrandColors.TextMuted,
        )
        if (!signedIn) {
            Spacer(Modifier.height(8.dp))
            OutlinedTextField(sessionToken, { sessionToken = it }, label = { Text("Session token (hex)") }, modifier = Modifier.fillMaxWidth())
            Spacer(Modifier.height(6.dp))
            OutlinedTextField(refreshToken, { refreshToken = it }, label = { Text("— or refresh token —") }, modifier = Modifier.fillMaxWidth())
            Spacer(Modifier.height(8.dp))
            Button(enabled = !busy && (sessionToken.isNotBlank() || refreshToken.isNotBlank()), onClick = {
                busy = true
                scope.launch {
                    runCatching {
                        withContext(Dispatchers.IO) {
                            if (refreshToken.isNotBlank()) {
                                val t = FxaClient.refresh(refreshToken.trim())
                                t to FxaClient.profile(t.accessToken)
                            } else {
                                val t = FxaClient.tokensFromSessionToken(sessionToken.trim())
                                t to FxaClient.profile(t.accessToken)
                            }
                        }
                    }.onSuccess { (tokens, who) ->
                        AppStore.update {
                            it.copy(
                                foxyFxaAccessEnc = Secrets.encrypt(tokens.accessToken),
                                foxyFxaRefreshEnc = Secrets.encrypt(tokens.refreshToken),
                            )
                        }
                        onStatus("Signed in as $who.")
                        onChanged()
                    }.onFailure { onStatus("Firefox sign-in failed: ${it.message}") }
                    busy = false
                }
            }) { Text(if (busy) "Signing in…" else "Complete sign-in") }
        } else {
            Text("Signed in. The MASQUE path will fetch a fresh Guardian proxy pass on connect.", fontSize = 12.sp, color = BrandColors.TextMuted)
            Spacer(Modifier.height(8.dp))
            OutlinedButton(onClick = {
                val rt = Secrets.decrypt(AppStore.state.foxyFxaRefreshEnc)
                if (rt.isNotEmpty()) FxaClient.destroyRefreshToken(rt)
                AppStore.update { it.copy(foxyFxaAccessEnc = "", foxyFxaRefreshEnc = "", foxyFpnPassEnc = "") }
                onChanged()
            }) { Text("Sign out") }
        }
        Spacer(Modifier.height(10.dp))
        Text("Exit country (empty = anycast/fastest):", fontSize = 12.sp, color = BrandColors.TextMuted)
        var exit by remember { mutableStateOf(AppStore.state.foxyExitCountry) }
        Row {
            OutlinedTextField(exit, { exit = it.uppercase().take(3) }, label = { Text("Country code, e.g. DE / NL / REC") }, modifier = Modifier.weight(1f))
            TextButton(onClick = { AppStore.update { it.copy(foxyExitCountry = exit) }; onChanged() }) { Text("Save") }
        }
    }
}

@Composable
private fun MozillaSection(onStatus: (String) -> Unit, onChanged: () -> Unit) {
    val scope = rememberCoroutineScope()
    val st = AppStore.state
    var code by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var servers by remember { mutableStateOf<List<MozillaVpnClient.MozServer>>(emptyList()) }
    val signedIn = Secrets.decrypt(st.mozTokenEnc).isNotEmpty()

    SectionCard("Mozilla VPN subscription — WireGuard path") {
        if (!signedIn) {
            Text(
                "Sign-in opens vpn.mozilla.org in your browser (PKCE). After approving, copy the code from the success page URL (…?code=…) and paste it here.",
                fontSize = 12.sp, color = BrandColors.TextMuted,
            )
            Spacer(Modifier.height(8.dp))
            Button(onClick = {
                val url = MozillaVpnClient.beginLogin()
                runCatching { java.awt.Desktop.getDesktop().browse(java.net.URI(url)) }
                onStatus("Browser opened — approve, then paste the code below.")
            }) { Text("Open Mozilla VPN sign-in") }
            Spacer(Modifier.height(8.dp))
            OutlinedTextField(code, { code = it }, label = { Text("Code (or the full success URL)") }, modifier = Modifier.fillMaxWidth())
            Spacer(Modifier.height(8.dp))
            Button(enabled = !busy && code.isNotBlank(), onClick = {
                busy = true
                scope.launch {
                    runCatching { withContext(Dispatchers.IO) { MozillaVpnClient.completeLogin(code) } }
                        .onSuccess { token ->
                            AppStore.update {
                                it.copy(
                                    mozTokenEnc = Secrets.encrypt(token),
                                    mozUniqueId = it.mozUniqueId.ifEmpty { MozillaVpnClient.stableDeviceId() },
                                )
                            }
                            onStatus("Mozilla VPN signed in.")
                            onChanged()
                        }
                        .onFailure { onStatus("Mozilla VPN sign-in failed: ${it.message}") }
                    busy = false
                }
            }) { Text(if (busy) "Exchanging…" else "Complete sign-in") }
        } else {
            Text("Signed in.", fontSize = 12.sp, color = BrandColors.TextMuted)
            Spacer(Modifier.height(8.dp))
            Row {
                Button(enabled = !busy, onClick = {
                    busy = true
                    scope.launch {
                        runCatching {
                            withContext(Dispatchers.IO) {
                                MozillaVpnClient.servers(Secrets.decrypt(AppStore.state.mozTokenEnc))
                            }
                        }.onSuccess { servers = it; onStatus("${it.size} Mozilla servers loaded.") }
                            .onFailure { onStatus("Server list failed: ${it.message}") }
                        busy = false
                    }
                }) { Text("Load servers") }
                Spacer(Modifier.padding(horizontal = 4.dp))
                OutlinedButton(onClick = {
                    AppStore.update { it.copy(mozTokenEnc = "") }
                    servers = emptyList()
                    onChanged()
                }) { Text("Sign out") }
            }
            servers.take(80).forEach { srv ->
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    Text("${srv.countryCode} — ${srv.city} (${srv.hostname})", fontSize = 12.sp, modifier = Modifier.weight(1f))
                    TextButton(enabled = !busy, onClick = {
                        busy = true
                        scope.launch {
                            runCatching {
                                withContext(Dispatchers.IO) {
                                    val token = Secrets.decrypt(AppStore.state.mozTokenEnc)
                                    val keys = com.tipstopnetwork.desktop.engines.WgKeys.generate()
                                    val device = MozillaVpnClient.registerDevice(token, keys.publicB64, AppStore.state.mozUniqueId)
                                    MozillaVpnClient.buildTunnel(srv, keys, device) to keys
                                }
                            }.onSuccess { (tunnel, keys) ->
                                AppStore.update {
                                    it.copy(
                                        wgTunnels = it.wgTunnels.filterNot { t -> t.source == "mozilla" } + tunnel,
                                        mozDeviceWgId = tunnel.id,
                                        mozPrivKeyEnc = Secrets.encrypt(keys.privateB64),
                                    )
                                }
                                onStatus("Device registered — Mozilla tunnel ready: ${tunnel.name}. Connect with the Foxy engine (Mozilla path).")
                                onChanged()
                            }.onFailure { onStatus("Device registration failed: ${it.message}") }
                            busy = false
                        }
                    }) { Text("Register & use") }
                }
            }
        }
    }
}

// ─────────────────────────────── Tools ───────────────────────────────

@Composable
fun ToolsPage() {
    val scope = rememberCoroutineScope()
    var version by remember { mutableStateOf(0) }
    var status by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var scanResults by remember { mutableStateOf<List<CleanIpScanner.Result>>(emptyList()) }
    var raceResults by remember { mutableStateOf<List<GameDns.RaceResult>>(emptyList()) }
    var forwarder by remember { mutableStateOf<DnsForwarder?>(null) }

    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
        PageTitle("Tools", "Clean-IP scanner and GameDNS — the same utilities as the Android app.")
        SectionCard("Clean IP scanner (Cloudflare)") {
            Text("Samples Cloudflare ranges and probes TCP → TLS(SNI) → /cdn-cgi/trace, like Android. Winners are saved to the edge pool.", fontSize = 12.sp, color = BrandColors.TextMuted)
            Spacer(Modifier.height(8.dp))
            Button(enabled = !busy, onClick = {
                busy = true
                scope.launch {
                    runCatching {
                        val ips = CleanIpScanner.sample(24)
                        CleanIpScanner.scan(ips)
                    }.onSuccess { results ->
                        scanResults = results
                        val winners = results.filter { it.score > 0 }.take(8).map { it.ip }
                        AppStore.update { it.copy(cleanIpPool = winners) }
                        status = "Scan done — ${winners.size} working edge IP(s) saved."
                    }.onFailure { status = "Scan failed: ${it.message}" }
                    busy = false
                }
            }) { Text(if (busy) "Scanning…" else "Run scan (24 IPs)") }
            scanResults.take(10).forEach { r ->
                Text(
                    "${r.ip} — score ${"%.0f".format(r.score)}, ${if (r.medianMs.isInfinite()) "—" else "%.0f ms".format(r.medianMs)}${if (r.colo.isNotEmpty()) ", ${r.colo}" else ""}",
                    fontSize = 11.sp, color = BrandColors.TextMuted,
                )
            }
        }
        SectionCard("GameDNS") {
            Text("Races the gaming/anti-sanction resolvers with real DNS queries (Android list and scoring), then optionally runs a local forwarder for the winner.", fontSize = 12.sp, color = BrandColors.TextMuted)
            Spacer(Modifier.height(8.dp))
            Row {
                Button(enabled = !busy, onClick = {
                    busy = true
                    scope.launch {
                        runCatching { GameDns.race() }
                            .onSuccess { raceResults = it; status = "Race done — winner: ${it.firstOrNull()?.name ?: "none"}." }
                            .onFailure { status = "Race failed: ${it.message}" }
                        busy = false
                    }
                }) { Text(if (busy) "Racing…" else "Race resolvers") }
                if (forwarder == null) {
                    TextButton(enabled = raceResults.isNotEmpty(), onClick = {
                        val winner = raceResults.firstOrNull() ?: return@TextButton
                        val f = DnsForwarder(winner.server, raceResults.getOrNull(1)?.server)
                        val port = runCatching { f.start() }.getOrDefault(-1)
                        if (port > 0) {
                            forwarder = f
                            AppStore.update { it.copy(gameDnsServer = winner.server) }
                            status = "Forwarder running on 127.0.0.1:$port → ${winner.name}. Set your network adapter DNS to 127.0.0.1 to use it (needs the adapter's DNS changed manually or via an elevated netsh)."
                            version++
                        } else status = "Could not start the DNS forwarder (ports 53/5353 unavailable)."
                    }) { Text("Start forwarder") }
                } else {
                    TextButton(onClick = {
                        forwarder?.stop(); forwarder = null
                        status = "Forwarder stopped."
                        version++
                    }) { Text("Stop forwarder") }
                }
            }
            raceResults.take(8).forEach { r ->
                Text(
                    "${r.name} (${r.server}) — ${if (r.medianMs.isInfinite()) "no answer" else "%.0f ms".format(r.medianMs)}, ${(r.successRate * 100).toInt()}% ok",
                    fontSize = 11.sp, color = BrandColors.TextMuted,
                )
            }
        }
        StatusLine(status)
    }
}
