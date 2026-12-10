package com.tipstopnetwork.app.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Key
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.OutlinedTextField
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
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.tipstopnetwork.app.engine.ssh.SshPhase
import com.tipstopnetwork.app.engine.ssh.SshSettingsStore
import com.tipstopnetwork.app.engine.ssh.SshStatusStore
import com.tipstopnetwork.app.ui.theme.UacColors

private val SshAccent = Color(0xFF1565C0)

/**
 * TIP SSH settings: the user's own SSH server as the exit (BPB-VPN SSH
 * mode equivalent, credited in-app). Host/user/port plus password and/or
 * private key; secrets stay in app-private prefs, are shown only as
 * "saved", and are never logged. The host key is TOFU-pinned on first
 * connect and shown here with a reset. Changes apply on the next connect.
 */
@Composable
internal fun SshSettingsScreen(onBack: () -> Unit, showSetupHint: Boolean = false) {
    ToolPageScaffold(
        accent = SshAccent,
        verticalSpacing = PowGap,
        header = {
            PowCompactHeader(
                accent = SshAccent,
                onBack = onBack,
                title = homeText("TIP SSH", "SSH"),
                subtitle = homeText(
                    "Your own SSH server as the exit",
                    "سرور SSH خودتان به‌عنوان خروجی",
                ),
                icon = Icons.Outlined.Key,
            )
        },
    ) {
        item { SshSettingsPanel(showSetupHint = showSetupHint) }
    }
}

@Composable
internal fun SshSettingsPanel(showSetupHint: Boolean = false) {
    val context = LocalContext.current
    val store = remember(context) { SshSettingsStore.get(context) }
    val s by store.state.collectAsStateWithLifecycle()
    val status by SshStatusStore.status.collectAsStateWithLifecycle()
    val accent = SshAccent

    var host by remember(s.host) { mutableStateOf(s.host) }
    var port by remember(s.port) { mutableStateOf(s.port.toString()) }
    var username by remember(s.username) { mutableStateOf(s.username) }
    var keepAlive by remember(s.keepAliveSeconds) { mutableStateOf(s.keepAliveSeconds.toString()) }
    // Secret inputs start empty: saved values are never read back into UI.
    var passwordInput by remember { mutableStateOf("") }
    var keyInput by remember { mutableStateOf("") }
    var passphraseInput by remember { mutableStateOf("") }
    var savedNotice by remember { mutableStateOf(false) }

    val portValue = port.toIntOrNull()
    val draftValid = host.isNotBlank() && username.isNotBlank() &&
        portValue != null && portValue in 1..65_535

    PowDirectional {
        Column(verticalArrangement = Arrangement.spacedBy(PowGap)) {
            Column(modifier = Modifier.padding(horizontal = PowPad)) {
                if (showSetupHint && !s.isConfigured) {
                    PowHint(
                        homeText(
                            "SSH needs your server first: fill in host, username " +
                                "and a password or private key below, save, then " +
                                "connect from Home.",
                            "SSH اول به سرور شما نیاز دارد: پایین آدرس سرور، نام " +
                                "کاربری و گذرواژه یا کلید خصوصی را وارد کنید، ذخیره " +
                                "کنید و بعد از خانه وصل شوید.",
                        ),
                        color = androidx.compose.ui.graphics.Color(0xFFF59E0B),
                    )
                }
                PowHint(
                    homeText(
                        "TIP SSH tunnels through an SSH server you control — you need " +
                            "your own server (a VPS) with SSH login. Traffic exits from " +
                            "that server's IP. SSH carries TCP only, so UDP (calls, games, " +
                            "QUIC) is blocked and apps fall back to TCP; DNS is resolved " +
                            "by the server, not your ISP. Block/Chain/sanction-bypass are " +
                            "Xray features and do not apply here; Iranian sites can still " +
                            "go direct. Inspired by BPB-VPN (bia-pain-bache). " +
                            "Changes apply on the next connect.",
                        "TIP SSH از یک سرور SSH که خودتان دارید تونل می‌زند؛ به سرور " +
                            "خودتان (VPS) با ورود SSH نیاز دارید و ترافیک با IP همان سرور " +
                            "خارج می‌شود. SSH فقط TCP را حمل می‌کند، پس UDP (تماس، بازی، " +
                            "QUIC) مسدود می‌شود و برنامه‌ها به TCP برمی‌گردند؛ DNS هم روی " +
                            "سرور حل می‌شود، نه نزد اپراتور. مسدودسازی/زنجیره/دورزدن تحریم " +
                            "امکانات Xray هستند و اینجا اعمال نمی‌شوند؛ سایت‌های ایرانی " +
                            "همچنان می‌توانند مستقیم بروند. با الهام از BPB-VPN. " +
                            "تغییرات از اتصال بعدی اعمال می‌شوند.",
                    ),
                )
                if (status.phase == SshPhase.CONNECTED) {
                    PowHint(
                        homeText(
                            "Connected · ${status.serverLabel} · exit IP " +
                                status.exitIp.ifBlank { "…" },
                            "متصل · ${status.serverLabel} · IP خروجی " +
                                status.exitIp.ifBlank { "…" },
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
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(
                            Icons.Outlined.Key,
                            null,
                            tint = accent,
                            modifier = Modifier.size(18.dp),
                        )
                        Text(
                            text = homeText(" SSH server", " سرور SSH"),
                            fontSize = 13.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = UacColors.TextPrimary,
                        )
                    }
                    OutlinedTextField(
                        value = host,
                        onValueChange = { host = it.trim(); savedNotice = false },
                        modifier = Modifier.fillMaxWidth(),
                        label = { Text(homeText("IP or hostname", "IP یا نام میزبان")) },
                        singleLine = true,
                        colors = toolTextFieldColors(accent),
                        textStyle = TextStyle(fontSize = 11.sp),
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedTextField(
                            value = port,
                            onValueChange = {
                                port = it.filter { c -> c.isDigit() }.take(5)
                                savedNotice = false
                            },
                            modifier = Modifier.weight(1f),
                            label = { Text(homeText("Port (22 or 443)", "پورت (22 یا 443)")) },
                            singleLine = true,
                            isError = port.isNotEmpty() && (portValue == null || portValue !in 1..65_535),
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                            colors = toolTextFieldColors(accent),
                            textStyle = TextStyle(fontSize = 11.sp),
                        )
                        OutlinedTextField(
                            value = keepAlive,
                            onValueChange = {
                                keepAlive = it.filter { c -> c.isDigit() }.take(3)
                                savedNotice = false
                            },
                            modifier = Modifier.weight(1f),
                            label = {
                                Text(homeText("Keepalive (seconds)", "نگه‌داری اتصال (ثانیه)"))
                            },
                            singleLine = true,
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                            colors = toolTextFieldColors(accent),
                            textStyle = TextStyle(fontSize = 11.sp),
                        )
                    }
                    OutlinedTextField(
                        value = username,
                        onValueChange = { username = it.trim(); savedNotice = false },
                        modifier = Modifier.fillMaxWidth(),
                        label = { Text(homeText("Username", "نام کاربری")) },
                        singleLine = true,
                        colors = toolTextFieldColors(accent),
                        textStyle = TextStyle(fontSize = 11.sp),
                    )
                    OutlinedTextField(
                        value = passwordInput,
                        onValueChange = { passwordInput = it; savedNotice = false },
                        modifier = Modifier.fillMaxWidth(),
                        label = {
                            Text(
                                if (s.hasPassword) {
                                    homeText(
                                        "Password (saved — paste to replace)",
                                        "گذرواژه (ذخیره‌شده — برای جایگزینی بچسبانید)",
                                    )
                                } else {
                                    homeText("Password", "گذرواژه")
                                },
                            )
                        },
                        singleLine = true,
                        visualTransformation = if (passwordInput.isEmpty()) {
                            VisualTransformation.None
                        } else {
                            PasswordVisualTransformation()
                        },
                        colors = toolTextFieldColors(accent),
                        textStyle = TextStyle(fontSize = 11.sp),
                    )
                    OutlinedTextField(
                        value = keyInput,
                        onValueChange = { keyInput = it; savedNotice = false },
                        modifier = Modifier.fillMaxWidth(),
                        label = {
                            Text(
                                if (s.hasPrivateKey) {
                                    homeText(
                                        "Private key (saved — paste to replace)",
                                        "کلید خصوصی (ذخیره‌شده — برای جایگزینی بچسبانید)",
                                    )
                                } else {
                                    homeText(
                                        "Private key (OpenSSH/PEM, optional)",
                                        "کلید خصوصی (OpenSSH/PEM، اختیاری)",
                                    )
                                },
                            )
                        },
                        minLines = 3,
                        maxLines = 6,
                        visualTransformation = if (keyInput.isEmpty()) {
                            VisualTransformation.None
                        } else {
                            PasswordVisualTransformation()
                        },
                        colors = toolTextFieldColors(accent),
                        textStyle = TextStyle(fontSize = 11.sp),
                    )
                    OutlinedTextField(
                        value = passphraseInput,
                        onValueChange = { passphraseInput = it; savedNotice = false },
                        modifier = Modifier.fillMaxWidth(),
                        label = {
                            Text(homeText("Key passphrase (optional)", "گذرواژهٔ کلید (اختیاری)"))
                        },
                        singleLine = true,
                        visualTransformation = if (passphraseInput.isEmpty()) {
                            VisualTransformation.None
                        } else {
                            PasswordVisualTransformation()
                        },
                        colors = toolTextFieldColors(accent),
                        textStyle = TextStyle(fontSize = 11.sp),
                    )
                    PowHint(
                        homeText(
                            "Password and/or private key: at least one is required. " +
                                "Credentials stay on this device and are only sent to your server.",
                            "گذرواژه و/یا کلید خصوصی: دست‌کم یکی لازم است. " +
                                "اطلاعات ورود فقط روی همین دستگاه می‌ماند و فقط به سرور شما ارسال می‌شود.",
                        ),
                    )
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Button(
                            onClick = {
                                store.update {
                                    it.copy(
                                        host = host.trim(),
                                        port = portValue ?: 22,
                                        username = username.trim(),
                                        keepAliveSeconds = keepAlive.toIntOrNull() ?: 15,
                                    )
                                }
                                store.saveSecrets(
                                    password = passwordInput.takeIf { it.isNotEmpty() },
                                    privateKey = keyInput.trim().takeIf { it.isNotEmpty() },
                                    passphrase = passphraseInput.takeIf { it.isNotEmpty() },
                                )
                                passwordInput = ""
                                keyInput = ""
                                passphraseInput = ""
                                savedNotice = true
                            },
                            enabled = draftValid,
                        ) {
                            Text(homeText("Save", "ذخیره"))
                        }
                        if (s.hasPassword) {
                            TextButton(onClick = { store.saveSecrets(password = "") }) {
                                Text(homeText("Remove password", "حذف گذرواژه"))
                            }
                        }
                        if (s.hasPrivateKey) {
                            TextButton(
                                onClick = { store.saveSecrets(privateKey = "", passphrase = "") },
                            ) {
                                Text(homeText("Remove key", "حذف کلید"))
                            }
                        }
                    }
                    if (savedNotice) {
                        PowHint(
                            homeText(
                                "Saved. Connect from Home with the SSH engine.",
                                "ذخیره شد. از صفحه اصلی با موتور SSH وصل شوید.",
                            ),
                            color = UacColors.ConnectedGreen,
                        )
                    }
                    if (!s.isConfigured) {
                        PowHint(
                            homeText(
                                "Not configured yet: host, username and a password or key are needed before connecting.",
                                "هنوز تنظیم نشده: قبل از اتصال، میزبان، نام کاربری و گذرواژه یا کلید لازم است.",
                            ),
                        )
                    }
                }
            }

            PowCard {
                Column(
                    modifier = Modifier.padding(horizontal = PowPad, vertical = 6.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text(
                        text = homeText("Host key", "کلید میزبان"),
                        fontSize = 13.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = UacColors.TextPrimary,
                    )
                    if (s.pinnedHostKey.isBlank()) {
                        PowHint(
                            homeText(
                                "No host key pinned yet. The first connection trusts and " +
                                    "remembers the server's key; if it ever changes, " +
                                    "connecting stops with an error instead of trusting it silently.",
                                "هنوز کلید میزبانی ثبت نشده. اتصال اول کلید سرور را اعتماد " +
                                    "و ذخیره می‌کند؛ اگر بعداً عوض شود، اتصال با خطا متوقف " +
                                    "می‌شود و بی‌صدا به آن اعتماد نمی‌کند.",
                            ),
                        )
                    } else {
                        Text(
                            text = homeLtr(s.pinnedHostKey),
                            color = UacColors.TextPrimary,
                            fontSize = 11.sp,
                        )
                        PowHint(
                            homeText(
                                "Compare this fingerprint with your server (ssh-keygen -lf). " +
                                    "Reset only if you reinstalled the server or trust the new key.",
                                "این اثر انگشت را با سرورتان مقایسه کنید (ssh-keygen -lf). " +
                                    "فقط اگر سرور را دوباره نصب کرده‌اید یا به کلید جدید اعتماد دارید بازنشانی کنید.",
                            ),
                        )
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.End,
                        ) {
                            TextButton(onClick = { store.clearPinnedHostKey() }) {
                                Text(
                                    homeText("Reset pinned key", "بازنشانی کلید ثبت‌شده"),
                                    color = Color(0xFFFF7A88),
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}
