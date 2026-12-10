package com.tipstopnetwork.app.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Public
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.tipstopnetwork.app.engine.falcon.FalconEngineStore
import com.tipstopnetwork.app.ui.theme.UacColors

private val FalconAccent = Color(0xFFB388FF)

@Composable
private fun FalconChip(label: String, selected: Boolean, modifier: Modifier = Modifier, onClick: () -> Unit) {
    Box(
        modifier = modifier
            .clip(RoundedCornerShape(12.dp))
            .background(if (selected) FalconAccent.copy(alpha = 0.18f) else UacColors.Surface.copy(alpha = 0.55f))
            .border(
                1.dp,
                if (selected) FalconAccent.copy(alpha = 0.6f) else UacColors.CardBorder,
                RoundedCornerShape(12.dp),
            )
            .clickable(onClick = onClick)
            .padding(horizontal = 10.dp, vertical = 8.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            label,
            color = UacColors.TextPrimary,
            fontSize = 12.sp,
            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
            maxLines = 1,
        )
    }
}

@Composable
private fun FalconField(
    label: String,
    value: String,
    modifier: Modifier = Modifier,
    singleLine: Boolean = true,
    keyboardType: KeyboardType = KeyboardType.Text,
    onChange: (String) -> Unit,
) {
    OutlinedTextField(
        value = value,
        onValueChange = onChange,
        modifier = modifier.fillMaxWidth(),
        label = { Text(label, fontSize = 11.sp) },
        singleLine = singleLine,
        keyboardOptions = KeyboardOptions(keyboardType = keyboardType),
        colors = OutlinedTextFieldDefaults.colors(
            focusedTextColor = UacColors.TextPrimary,
            unfocusedTextColor = UacColors.TextPrimary,
            focusedBorderColor = FalconAccent,
        ),
    )
}

/**
 * TIP Falcon page: the user's own VMess/VLESS server behind a
 * Cloudflare-proxied domain, either as a pasted vmess:// / vless:// config
 * link (which overrides everything else) or as manual fields. Every change
 * is persisted immediately through [FalconEngineStore.update], mirroring
 * the Foxy/Direct settings screens. Text fields keep a local copy so the
 * store's validated()/trimmed values never fight the cursor while typing;
 * the chips read the store flow directly, like the Foxy chips do.
 */
@Composable
internal fun FalconSettingsScreen(onBack: () -> Unit) {
    val context = LocalContext.current
    val store = remember(context) { FalconEngineStore.get(context) }
    val settings by store.settings.collectAsStateWithLifecycle()

    var domain by remember { mutableStateOf(store.snapshot().domain) }
    var serverAddress by remember { mutableStateOf(store.snapshot().serverAddress) }
    var portText by remember { mutableStateOf(store.snapshot().port.toString()) }
    var uuid by remember { mutableStateOf(store.snapshot().uuid) }
    var path by remember { mutableStateOf(store.snapshot().path) }
    var serviceName by remember { mutableStateOf(store.snapshot().serviceName) }
    var linkUri by remember { mutableStateOf(store.snapshot().linkUri) }

    ToolPageScaffold(
        accent = FalconAccent,
        header = {
            PowCompactHeader(
                accent = FalconAccent,
                onBack = onBack,
                title = homeText("TIP Falcon settings", "تنظیمات فالکن (Falcon)"),
                subtitle = homeText("Your own server behind Cloudflare", "سرور خودتان پشت کلودفلر"),
                icon = Icons.Outlined.Public,
            )
        },
    ) {
        item(key = "help") {
            EngineCard {
                EngineTitle(homeText("How Falcon works", "فالکن چطور کار می‌کند"))
                EngineBody(
                    homeText(
                        "The server must be a VMess/VLESS endpoint with WebSocket or gRPC transport and TLS, behind the Cloudflare-proxied domain. SNI and Host stay on the domain, while the app may dial a clean Cloudflare IP to reach it.",
                        "سرور باید یک نقطهٔ پایانی VMess/VLESS با انتقال WebSocket یا gRPC و TLS باشد که پشت دامنهٔ پروکسی‌شدهٔ کلودفلر قرار دارد. SNI و Host روی همان دامنه می‌مانند، اما برنامه برای رسیدن به آن ممکن است یک آی‌پی تمیز کلودفلر را شماره‌گیری کند.",
                    ),
                )
            }
        }
        item(key = "link") {
            EngineCard {
                EngineTitle(homeText("Config link", "لینک کانفیگ"))
                FalconField(
                    label = homeText("Config link", "لینک کانفیگ"),
                    value = linkUri,
                    modifier = Modifier.heightIn(min = 72.dp),
                    singleLine = false,
                    onChange = { value ->
                        linkUri = value
                        store.update { it.copy(linkUri = value) }
                    },
                )
                EngineBody(
                    homeText(
                        "A pasted vmess:// or vless:// link overrides the manual fields below.",
                        "اگر لینک vmess:// یا vless:// بچسبانید، همان لینک بر فیلدهای دستی پایین اولویت دارد.",
                    ),
                )
            }
        }
        item(key = "manual") {
            EngineCard {
                EngineTitle(homeText("Manual server", "سرور دستی"))
                FalconField(
                    label = homeText("Cloudflare domain", "دامنه کلودفلر"),
                    value = domain,
                    onChange = { value ->
                        domain = value
                        store.update { it.copy(domain = value) }
                    },
                )
                FalconField(
                    label = homeText("Server address / clean IP", "آدرس سرور / آی‌پی تمیز"),
                    value = serverAddress,
                    onChange = { value ->
                        serverAddress = value
                        store.update { it.copy(serverAddress = value) }
                    },
                )
                FalconField(
                    label = homeText("Port", "پورت"),
                    value = portText,
                    keyboardType = KeyboardType.Number,
                    onChange = { raw ->
                        // Keep the raw text locally so the field can be
                        // cleared while typing; only a valid port is
                        // persisted (blank/invalid keeps the last valid
                        // value, or 443 via the store's validation).
                        portText = raw.filter(Char::isDigit).take(5)
                        portText.toIntOrNull()
                            ?.takeIf { it in 1..65535 }
                            ?.let { port -> store.update { it.copy(port = port) } }
                    },
                )
                FalconField(
                    label = "UUID",
                    value = uuid,
                    onChange = { value ->
                        uuid = value
                        store.update { it.copy(uuid = value) }
                    },
                )
                EngineTitle(homeText("Protocol", "پروتکل"))
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    FalconChip(
                        label = "VMess",
                        selected = settings.protocol == "VMESS",
                        modifier = Modifier.weight(1f),
                        onClick = { store.update { it.copy(protocol = "VMESS") } },
                    )
                    FalconChip(
                        label = "VLESS",
                        selected = settings.protocol == "VLESS",
                        modifier = Modifier.weight(1f),
                        onClick = { store.update { it.copy(protocol = "VLESS") } },
                    )
                }
                EngineTitle(homeText("Transport", "انتقال"))
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    FalconChip(
                        label = "WebSocket",
                        selected = settings.transport == "ws",
                        modifier = Modifier.weight(1f),
                        onClick = { store.update { it.copy(transport = "ws") } },
                    )
                    FalconChip(
                        label = "gRPC",
                        selected = settings.transport == "grpc",
                        modifier = Modifier.weight(1f),
                        onClick = { store.update { it.copy(transport = "grpc") } },
                    )
                }
                if (settings.transport == "grpc") {
                    FalconField(
                        label = homeText("Service name", "نام سرویس"),
                        value = serviceName,
                        onChange = { value ->
                            serviceName = value
                            store.update { it.copy(serviceName = value) }
                        },
                    )
                } else {
                    FalconField(
                        label = homeText("Path", "مسیر"),
                        value = path,
                        onChange = { value ->
                            path = value
                            store.update { it.copy(path = value) }
                        },
                    )
                }
            }
        }
    }
}
