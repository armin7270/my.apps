package com.tipstopnetwork.desktop.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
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
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import com.tipstopnetwork.desktop.engines.ProtonClient
import com.tipstopnetwork.desktop.engines.WarpClient
import com.tipstopnetwork.desktop.engines.WindscribeClient
import com.tipstopnetwork.desktop.net.Http
import com.tipstopnetwork.desktop.store.AppStore
import com.tipstopnetwork.desktop.store.Profile
import com.tipstopnetwork.desktop.store.Secrets
import com.tipstopnetwork.desktop.store.Subscription
import com.tipstopnetwork.desktop.store.WgTunnel
import com.tipstopnetwork.desktop.theme.BrandColors
import com.tipstopnetwork.desktop.xray.LinkParser

@Composable
fun PageTitle(title: String, subtitle: String = "") {
    Text(title, fontSize = 19.sp, fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.onBackground)
    if (subtitle.isNotEmpty()) {
        Text(subtitle, fontSize = 12.sp, color = BrandColors.TextMuted)
    }
    Spacer(Modifier.height(14.dp))
}

@Composable
fun SectionCard(title: String, content: @Composable () -> Unit) {
    Card(
        modifier = Modifier.fillMaxWidth().padding(bottom = 12.dp),
        shape = RoundedCornerShape(14.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
    ) {
        Column(Modifier.padding(14.dp)) {
            Text(title, fontSize = 14.sp, fontWeight = FontWeight.SemiBold, color = MaterialTheme.colorScheme.onSurface)
            Spacer(Modifier.height(8.dp))
            content()
        }
    }
}

@Composable
fun StatusLine(text: String, isError: Boolean = false) {
    if (text.isNotEmpty()) {
        Text(
            text, fontSize = 12.sp,
            color = if (isError) MaterialTheme.colorScheme.error else BrandColors.TextMuted,
            modifier = Modifier.padding(top = 6.dp),
        )
    }
}

private fun importLinks(text: String): List<Profile> {
    val links = LinkParser.parseSubscriptionBody(text)
    return links.mapNotNull { link ->
        runCatching {
            val p = LinkParser.parse(link)
            Profile(name = p.name, link = link, protocol = p.protocol, server = p.server, port = p.port)
        }.getOrNull()
    }
}

// ─────────────────────────────── Configs (Xray) ───────────────────────────────

@Composable
fun ConfigsPage() {
    val scope = rememberCoroutineScope()
    var version by remember { mutableStateOf(0) }
    val st = AppStore.state
    var importText by remember { mutableStateOf("") }
    var subName by remember { mutableStateOf("") }
    var subUrl by remember { mutableStateOf("") }
    var status by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }

    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
        PageTitle("Configs", "Profiles and subscriptions for the Xray, UAC PoW and UAC Direct engines.")
        SectionCard("Import links") {
            OutlinedTextField(
                value = importText, onValueChange = { importText = it },
                label = { Text("Paste vless:// vmess:// trojan:// ss:// links (one per line)") },
                modifier = Modifier.fillMaxWidth().height(110.dp),
            )
            Spacer(Modifier.height(8.dp))
            Button(onClick = {
                val added = importLinks(importText)
                if (added.isEmpty()) {
                    status = "No valid links found in the pasted text."
                } else {
                    AppStore.update { s ->
                        s.copy(
                            profiles = s.profiles + added,
                            selectedProfileId = s.selectedProfileId.ifEmpty { added.first().id },
                        )
                    }
                    importText = ""
                    status = "Imported ${added.size} config(s)."
                    version++
                }
            }) { Text("Import") }
            StatusLine(status)
        }
        SectionCard("Add subscription") {
            OutlinedTextField(subName, { subName = it }, label = { Text("Name") }, modifier = Modifier.fillMaxWidth())
            Spacer(Modifier.height(6.dp))
            OutlinedTextField(subUrl, { subUrl = it }, label = { Text("Subscription URL") }, modifier = Modifier.fillMaxWidth())
            Spacer(Modifier.height(8.dp))
            Button(enabled = !busy && subUrl.isNotBlank(), onClick = {
                busy = true
                scope.launch {
                    runCatching {
                        val body = withContext(Dispatchers.IO) { Http.get(subUrl.trim()) }
                        val added = importLinks(body)
                        check(added.isNotEmpty()) { "Subscription contained no usable links" }
                        AppStore.update { s ->
                            s.copy(
                                profiles = s.profiles + added,
                                subscriptions = s.subscriptions + Subscription(
                                    name = subName.ifBlank { "Subscription" }, url = subUrl.trim(),
                                    updatedAtEpochMs = System.currentTimeMillis(),
                                ),
                                selectedProfileId = s.selectedProfileId.ifEmpty { added.first().id },
                            )
                        }
                        added.size
                    }.onSuccess { n -> status = "Subscription added — $n config(s) imported."; subName = ""; subUrl = ""; version++ }
                        .onFailure { status = "Subscription failed: ${it.message}" }
                    busy = false
                }
            }) { Text(if (busy) "Fetching…" else "Fetch & add") }
        }
        SectionCard("Subscriptions (${st.subscriptions.size})") {
            if (st.subscriptions.isEmpty()) Text("None yet.", fontSize = 12.sp, color = BrandColors.TextMuted)
            st.subscriptions.forEach { sub ->
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    Column(Modifier.weight(1f)) {
                        Text(sub.name, fontSize = 13.sp)
                        Text(sub.url, fontSize = 10.sp, color = BrandColors.TextMuted)
                    }
                    TextButton(onClick = {
                        AppStore.update { s ->
                            s.copy(
                                subscriptions = s.subscriptions.filterNot { it.id == sub.id },
                                profiles = s.profiles, // profiles stay; Android keeps them too
                            )
                        }
                        version++
                    }) { Text("Remove") }
                }
            }
        }
        SectionCard("Profiles (${st.profiles.size})") {
            if (st.profiles.isEmpty()) Text("No configs yet — import links above.", fontSize = 12.sp, color = BrandColors.TextMuted)
            st.profiles.forEach { p ->
                val selected = p.id == st.selectedProfileId
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    Column(Modifier.weight(1f)) {
                        Text((if (selected) "● " else "") + p.name, fontSize = 13.sp, fontWeight = if (selected) FontWeight.Bold else FontWeight.Normal)
                        Text("${p.protocol} — ${p.server}:${p.port}", fontSize = 10.sp, color = BrandColors.TextMuted)
                    }
                    if (!selected) TextButton(onClick = { AppStore.update { it.copy(selectedProfileId = p.id) }; version++ }) { Text("Use") }
                    TextButton(onClick = {
                        AppStore.update { s -> s.copy(profiles = s.profiles.filterNot { it.id == p.id }) }
                        version++
                    }) { Text("Delete") }
                }
            }
        }
    }
}

// ─────────────────────────────── WireGuard ───────────────────────────────

@Composable
fun WireGuardPage() {
    val scope = rememberCoroutineScope()
    var version by remember { mutableStateOf(0) }
    val st = AppStore.state
    var confText by remember { mutableStateOf("") }
    var confName by remember { mutableStateOf("") }
    var status by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }

    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
        PageTitle("WireGuard", "Tunnels run through Xray's userspace WireGuard outbound — no driver, no admin rights.")
        SectionCard("Import a tunnel") {
            OutlinedTextField(confName, { confName = it }, label = { Text("Name (optional)") }, modifier = Modifier.fillMaxWidth())
            Spacer(Modifier.height(6.dp))
            OutlinedTextField(
                confText, { confText = it },
                label = { Text("Paste a .conf file or a wireguard:// link") },
                modifier = Modifier.fillMaxWidth().height(130.dp),
            )
            Spacer(Modifier.height(8.dp))
            Row {
                Button(onClick = {
                    val text = confText.trim()
                    if (text.isEmpty()) { status = "Paste a config first."; return@Button }
                    val name = confName.ifBlank {
                        Regex("(?m)^#\\s*Name\\s*=\\s*(.+)$").find(text)?.groupValues?.get(1)
                            ?: "Tunnel ${st.wgTunnels.size + 1}"
                    }
                    AppStore.update { s ->
                        val t = WgTunnel(name = name, conf = text)
                        s.copy(wgTunnels = s.wgTunnels + t, selectedWgId = s.selectedWgId.ifEmpty { t.id })
                    }
                    confText = ""; confName = ""
                    status = "Tunnel imported."
                    version++
                }) { Text("Import") }
                Spacer(Modifier.width(8.dp))
                OutlinedButton(onClick = {
                    scope.launch {
                        val file = withContext(Dispatchers.IO) {
                            val dlg = java.awt.FileDialog(null as java.awt.Frame?, "Select WireGuard .conf", java.awt.FileDialog.LOAD)
                            dlg.setFilenameFilter { _, name -> name.endsWith(".conf") || name.endsWith(".txt") }
                            dlg.isVisible = true
                            val f = dlg.file; val d = dlg.directory
                            if (f != null && d != null) java.io.File(d, f) else null
                        }
                        if (file != null) {
                            confText = withContext(Dispatchers.IO) { file.readText() }
                            confName = file.nameWithoutExtension
                        }
                    }
                }) { Text("Choose file…") }
            }
            StatusLine(status)
        }
        SectionCard("Cloudflare WARP — free tunnel") {
            Text("Creates a free WARP account (same registration the Android app performs) and saves it as a tunnel.", fontSize = 12.sp, color = BrandColors.TextMuted)
            Spacer(Modifier.height(8.dp))
            Button(enabled = !busy, onClick = {
                busy = true
                scope.launch {
                    runCatching { withContext(Dispatchers.IO) { WarpClient.register() } }
                        .onSuccess { t ->
                            AppStore.update { s -> s.copy(wgTunnels = s.wgTunnels + t, selectedWgId = t.id) }
                            status = "WARP tunnel created and selected."
                            version++
                        }
                        .onFailure { status = "WARP registration failed: ${it.message}" }
                    busy = false
                }
            }) { Text(if (busy) "Registering…" else "Create WARP tunnel") }
        }
        ProtonSection(onStatus = { status = it }, onChanged = { version++ })
        WindscribeSection(onStatus = { status = it }, onChanged = { version++ })
        SectionCard("Tunnels (${st.wgTunnels.size})") {
            if (st.wgTunnels.isEmpty()) Text("No tunnels yet.", fontSize = 12.sp, color = BrandColors.TextMuted)
            st.wgTunnels.forEach { t ->
                val selected = t.id == st.selectedWgId
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    Column(Modifier.weight(1f)) {
                        Text((if (selected) "● " else "") + t.name, fontSize = 13.sp, fontWeight = if (selected) FontWeight.Bold else FontWeight.Normal)
                        Text(t.source, fontSize = 10.sp, color = BrandColors.TextMuted)
                    }
                    if (!selected) TextButton(onClick = { AppStore.update { it.copy(selectedWgId = t.id) }; version++ }) { Text("Use") }
                    TextButton(onClick = {
                        AppStore.update { s -> s.copy(wgTunnels = s.wgTunnels.filterNot { it.id == t.id }) }
                        version++
                    }) { Text("Delete") }
                }
            }
        }
    }
}

@Composable
private fun ProtonSection(onStatus: (String) -> Unit, onChanged: () -> Unit) {
    val scope = rememberCoroutineScope()
    val st = AppStore.state
    var cookie by remember { mutableStateOf("") }
    var uid by remember { mutableStateOf(st.protonUid) }
    var busy by remember { mutableStateOf(false) }
    SectionCard("Proton VPN — import servers") {
        Text(
            "Desktop equivalent of the Android WebView sign-in: log in at account.protonvpn.com in your browser, " +
                "then paste the session Cookie header (DevTools → Network → any request → Cookie) and your UID (the AUTH-<uid> cookie name). " +
                "The cookie is stored encrypted on this PC only.",
            fontSize = 12.sp, color = BrandColors.TextMuted,
        )
        Spacer(Modifier.height(8.dp))
        OutlinedTextField(cookie, { cookie = it }, label = { Text("Cookie header") }, modifier = Modifier.fillMaxWidth())
        Spacer(Modifier.height(6.dp))
        OutlinedTextField(uid, { uid = it }, label = { Text("UID (x-pm-uid)") }, modifier = Modifier.fillMaxWidth())
        Spacer(Modifier.height(8.dp))
        Button(enabled = !busy && cookie.isNotBlank() && uid.isNotBlank(), onClick = {
            busy = true
            scope.launch {
                runCatching {
                    withContext(Dispatchers.IO) {
                        val key = ProtonClient.generateEdKey()
                        ProtonClient.fetchTunnels(cookie.trim(), uid.trim(), key)
                    }
                }.onSuccess { tunnels ->
                    AppStore.update { s ->
                        s.copy(
                            wgTunnels = s.wgTunnels.filterNot { it.source == "proton" } + tunnels,
                            protonCookieEnc = Secrets.encrypt(cookie.trim()),
                            protonUid = uid.trim(),
                            selectedWgId = if (tunnels.isNotEmpty()) tunnels.first().id else s.selectedWgId,
                        )
                    }
                    onStatus("Proton: ${tunnels.size} server tunnel(s) imported.")
                    onChanged()
                }.onFailure { onStatus("Proton import failed: ${it.message}") }
                busy = false
            }
        }) { Text(if (busy) "Fetching…" else "Fetch Proton servers") }
    }
}

@Composable
private fun WindscribeSection(onStatus: (String) -> Unit, onChanged: () -> Unit) {
    val scope = rememberCoroutineScope()
    val st = AppStore.state
    var username by remember { mutableStateOf("") }
    var password by remember { mutableStateOf("") }
    var code2fa by remember { mutableStateOf("") }
    var captchaArt by remember { mutableStateOf<String?>(null) }
    var captchaAnswer by remember { mutableStateOf("") }
    var authToken by remember { mutableStateOf("") }
    var locations by remember { mutableStateOf<List<WindscribeClient.WsLocation>>(emptyList()) }
    var busy by remember { mutableStateOf(false) }
    val loggedIn = Secrets.decrypt(st.wsAuthEnc).isNotEmpty()

    SectionCard("Windscribe — sign in & import locations") {
        if (!loggedIn) {
            OutlinedTextField(username, { username = it }, label = { Text("Username") }, modifier = Modifier.fillMaxWidth())
            Spacer(Modifier.height(6.dp))
            OutlinedTextField(password, { password = it }, label = { Text("Password") }, modifier = Modifier.fillMaxWidth())
            Spacer(Modifier.height(6.dp))
            OutlinedTextField(code2fa, { code2fa = it }, label = { Text("2FA code (if enabled)") }, modifier = Modifier.fillMaxWidth())
            if (captchaArt != null) {
                Spacer(Modifier.height(6.dp))
                Text(captchaArt!!, fontFamily = FontFamily.Monospace, fontSize = 10.sp)
                OutlinedTextField(captchaAnswer, { captchaAnswer = it }, label = { Text("Captcha answer") }, modifier = Modifier.fillMaxWidth())
            }
            Spacer(Modifier.height(8.dp))
            Button(enabled = !busy && username.isNotBlank() && password.isNotBlank(), onClick = {
                busy = true
                scope.launch {
                    runCatching {
                        withContext(Dispatchers.IO) {
                            val token = if (authToken.isEmpty()) {
                                val at = WindscribeClient.authToken(username.trim())
                                if (at.captchaArt != null) {
                                    authToken = at.token
                                    throw CaptchaNeeded(at.captchaArt)
                                }
                                at.token
                            } else authToken
                            WindscribeClient.login(username.trim(), password, code2fa.trim(), token, captchaAnswer.trim())
                        }
                    }.onSuccess { sess ->
                        AppStore.update { s ->
                            s.copy(
                                wsAuthEnc = Secrets.encrypt(sess.authHash),
                                wsPremium = sess.premium, wsLocHash = sess.locHash,
                                wsDeviceId = s.wsDeviceId.ifEmpty { java.util.UUID.randomUUID().toString() },
                            )
                        }
                        onStatus("Windscribe: signed in as ${sess.username}${if (sess.premium) " (Premium)" else ""}.")
                        onChanged()
                    }.onFailure { e ->
                        if (e is CaptchaNeeded) {
                            captchaArt = e.art
                            onStatus("Windscribe asks for the captcha above — type it and press Sign in again.")
                        } else onStatus("Windscribe sign-in failed: ${e.message}")
                    }
                    busy = false
                }
            }) { Text(if (busy) "Signing in…" else "Sign in") }
        } else {
            Text("Signed in${if (st.wsPremium) " (Premium)" else ""}.", fontSize = 12.sp, color = BrandColors.TextMuted)
            Spacer(Modifier.height(8.dp))
            Row {
                Button(enabled = !busy, onClick = {
                    busy = true
                    scope.launch {
                        runCatching {
                            withContext(Dispatchers.IO) {
                                WindscribeClient.locations(Secrets.decrypt(AppStore.state.wsAuthEnc), AppStore.state.wsPremium, AppStore.state.wsLocHash)
                            }
                        }.onSuccess { locations = it; onStatus("Windscribe: ${it.size} locations loaded.") }
                            .onFailure { onStatus("Windscribe locations failed: ${it.message}") }
                        busy = false
                    }
                }) { Text("Load locations") }
                Spacer(Modifier.width(8.dp))
                OutlinedButton(onClick = {
                    AppStore.update { it.copy(wsAuthEnc = "", wsPremium = false, wsLocHash = "") }
                    locations = emptyList()
                    onChanged()
                }) { Text("Sign out") }
            }
            locations.forEach { loc ->
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    Text("${loc.countryCode} — ${loc.label}", fontSize = 12.sp, modifier = Modifier.weight(1f))
                    TextButton(enabled = !busy, onClick = {
                        busy = true
                        scope.launch {
                            runCatching {
                                withContext(Dispatchers.IO) {
                                    WindscribeClient.buildTunnel(
                                        Secrets.decrypt(AppStore.state.wsAuthEnc),
                                        AppStore.state.wsDeviceId, loc,
                                    )
                                }
                            }.onSuccess { t ->
                                AppStore.update { s -> s.copy(wgTunnels = s.wgTunnels + t, selectedWgId = t.id) }
                                onStatus("Windscribe tunnel created: ${t.name}")
                                onChanged()
                            }.onFailure { onStatus("Windscribe tunnel failed: ${it.message}") }
                            busy = false
                        }
                    }) { Text("Create tunnel") }
                }
            }
        }
    }
}

private class CaptchaNeeded(val art: String) : Exception("captcha")

// ─────────────────────────────── Tor ───────────────────────────────

@Composable
fun TorPage() {
    var version by remember { mutableStateOf(0) }
    val st = AppStore.state
    var bridges by remember { mutableStateOf(st.torBridges) }
    var useBridges by remember { mutableStateOf(st.torUseBridges) }
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
        PageTitle("Tor + WebTunnel", "Tor Expert Bundle binaries (tor.exe + lyrebird.exe) — the desktop counterpart of Android's bundled Tor.")
        SectionCard("Bridges") {
            Row {
                androidx.compose.material3.Checkbox(checked = useBridges, onCheckedChange = {
                    useBridges = it
                    AppStore.update { s -> s.copy(torUseBridges = it) }
                    version++
                })
                Text("Use bridges", fontSize = 13.sp, modifier = Modifier.padding(top = 12.dp))
            }
            OutlinedTextField(
                bridges, { bridges = it },
                label = { Text("Bridge lines — e.g. webtunnel 192.0.2.3:443 <fingerprint> url=https://… ver=0.0.1") },
                modifier = Modifier.fillMaxWidth().height(120.dp),
            )
            Spacer(Modifier.height(8.dp))
            Button(onClick = {
                AppStore.update { it.copy(torBridges = bridges) }
                version++
            }) { Text("Save bridges") }
            Text(
                "Get fresh WebTunnel bridges from bridges.torproject.org or the @GetBridgesBot on Telegram — same as on Android.",
                fontSize = 11.sp, color = BrandColors.TextMuted, modifier = Modifier.padding(top = 6.dp),
            )
        }
        SectionCard("How it connects") {
            Text(
                "tor.exe runs with a generated torrc (SocksPort = your local proxy port, DataDirectory in the app data folder). " +
                    "Bootstrap can take 30–90 s with bridges; the home screen waits for Tor's SOCKS port before marking you connected.",
                fontSize = 12.sp, color = BrandColors.TextMuted,
            )
        }
    }
}

// ─────────────────────────────── Settings ───────────────────────────────

@Composable
fun SettingsPage(darkTheme: Boolean, onToggleTheme: () -> Unit) {
    var version by remember { mutableStateOf(0) }
    val st = AppStore.state
    var port by remember { mutableStateOf(st.socksPort.toString()) }
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
        PageTitle("Settings")
        SectionCard("Appearance") {
            Row {
                androidx.compose.material3.Checkbox(checked = darkTheme, onCheckedChange = { onToggleTheme() })
                Text("Dark theme (Hiddify brand-blue)", fontSize = 13.sp, modifier = Modifier.padding(top = 12.dp))
            }
        }
        SectionCard("Local proxy") {
            OutlinedTextField(port, { port = it.filter { c -> c.isDigit() }.take(5) }, label = { Text("SOCKS port (all engines)") }, modifier = Modifier.fillMaxWidth())
            Spacer(Modifier.height(8.dp))
            Button(onClick = {
                val p = port.toIntOrNull()
                if (p != null && p in 1024..65535) {
                    AppStore.update { it.copy(socksPort = p) }
                    version++
                }
            }) { Text("Save port") }
            Text("Default 10808, same as Android. The Windows system proxy is pointed at this port while connected and restored on disconnect.", fontSize = 11.sp, color = BrandColors.TextMuted, modifier = Modifier.padding(top = 6.dp))
        }
        SectionCard("TUN mode (system-wide capture)") {
            var tun by remember { mutableStateOf(st.tunMode) }
            var bypass by remember { mutableStateOf(st.bypassProcesses) }
            Row {
                androidx.compose.material3.Checkbox(checked = tun, onCheckedChange = {
                    tun = it
                    AppStore.update { s -> s.copy(tunMode = it) }
                    version++
                })
                Text("Route ALL traffic through a TUN adapter (sing-box) instead of the Windows system proxy", fontSize = 13.sp, modifier = Modifier.padding(top = 12.dp))
            }
            Text(
                "Covers apps and games that ignore the system proxy (TCP + UDP). Needs administrator rights: " +
                    "restart the app as administrator before connecting, and keep the bundled sing-box.exe. " +
                    "Ping stays direct, Iranian/private traffic follows the engine's own routing, and the engine cores always stay direct.",
                fontSize = 11.sp, color = BrandColors.TextMuted,
            )
            Spacer(Modifier.height(8.dp))
            OutlinedTextField(
                bypass, { bypass = it },
                label = { Text("Bypass processes — direct, one .exe per line (e.g. steam.exe)") },
                modifier = Modifier.fillMaxWidth(),
            )
            Spacer(Modifier.height(8.dp))
            Button(onClick = {
                AppStore.update { s -> s.copy(bypassProcesses = bypass) }
                version++
            }) { Text("Save bypass list") }
        }
        SectionCard("Data") {
            Text("App data folder: ${com.tipstopnetwork.desktop.core.CorePaths.dataDir.absolutePath}", fontSize = 11.sp, color = BrandColors.TextMuted)
            Text("Bundled cores are extracted to the cores subfolder on first use. Secrets are stored AES-256-GCM encrypted with a machine-local key.", fontSize = 11.sp, color = BrandColors.TextMuted)
        }
    }
}
