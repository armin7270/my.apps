package com.tipstopnetwork.app.ui

import android.content.ClipboardManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.VpnKey
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.tipstopnetwork.app.engine.wireguard.WgSource
import com.tipstopnetwork.app.engine.wireguard.WgTunnel
import com.tipstopnetwork.app.engine.wireguard.WgTunnelStore
import com.tipstopnetwork.app.engine.wireguard.Windscribe
import com.tipstopnetwork.app.ui.theme.UacColors
import kotlinx.coroutines.launch

/**
 * Engine 6 (WireGuard) settings: tunnel library (own configs, Amnezia imports),
 * Proton VPN and Windscribe accounts. Engine code ported from Blackdey (AGPL-3.0);
 * this screen follows TipsTopNetwork's own settings design.
 */
private val WgAccent = Color(0xFFE85D63)
private val WgShape = RoundedCornerShape(10.dp)
private val WgCardShape = RoundedCornerShape(14.dp)

@Composable
internal fun WgSettingsScreen(onBack: () -> Unit) {
    var showProton by remember { mutableStateOf(false) }
    if (showProton) {
        ProtonSignInScreen(onBack = { showProton = false })
        return
    }
    ToolPageScaffold(
        accent = WgAccent,
        verticalSpacing = 10.dp,
        header = { WgCompactHeader(onBack = onBack) },
    ) {
        item { WgSettingsPanel(onProtonClick = { showProton = true }) }
    }
}

@Composable
private fun WgCompactHeader(onBack: () -> Unit) {
    val backLabel = homeText("Back to settings", "برگشت به تنظیمات")
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Box(
            modifier = Modifier
                .size(40.dp)
                .clip(CircleShape)
                .background(UacColors.Surface.copy(alpha = 0.9f))
                .border(1.dp, UacColors.CardBorder, CircleShape)
                .clickable(onClick = onBack)
                .openDrawerOnDpadLeft(onBack),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                Icons.AutoMirrored.Outlined.ArrowBack,
                contentDescription = backLabel,
                tint = UacColors.TextPrimary,
                modifier = Modifier.size(22.dp),
            )
        }
        Box(
            modifier = Modifier
                .size(36.dp)
                .background(WgAccent.copy(alpha = 0.14f), WgShape)
                .border(1.dp, WgAccent.copy(alpha = 0.30f), WgShape),
            contentAlignment = Alignment.Center,
        ) {
            Icon(Icons.Outlined.VpnKey, contentDescription = null, tint = WgAccent, modifier = Modifier.size(20.dp))
        }
        Column(modifier = Modifier.weight(1f)) {
            Text(
                homeText("WireGuard", "WireGuard"),
                color = UacColors.TextPrimary,
                fontSize = 18.sp,
                fontWeight = FontWeight.SemiBold,
                textAlign = TextAlign.Start,
                maxLines = 1,
            )
            Text(
                homeText("Connection settings", "تنظیمات اتصال"),
                color = UacColors.TextSecondary,
                fontSize = 11.sp,
                textAlign = TextAlign.Start,
                maxLines = 1,
            )
        }
    }
}

@Composable
private fun WgCard(title: String, content: @Composable androidx.compose.foundation.layout.ColumnScope.() -> Unit) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(WgCardShape)
            .background(UacColors.Surface.copy(alpha = 0.92f))
            .border(1.dp, UacColors.CardBorder, WgCardShape)
            .padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text(
            title,
            color = UacColors.TextPrimary,
            fontSize = 14.sp,
            fontWeight = FontWeight.SemiBold,
            textAlign = TextAlign.Start,
        )
        content()
    }
}

@Composable
internal fun WgSettingsPanel(onProtonClick: () -> Unit) {
    val isPersian = LocalHomePersian.current
    val context = LocalContext.current
    val store = remember(context) { WgTunnelStore.get(context) }
    val library by store.library.collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()
    var importText by remember { mutableStateOf("") }
    var notice by remember { mutableStateOf<String?>(null) }

    val filePicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        scope.launch {
            val text = runCatching {
                context.contentResolver.openInputStream(uri)?.bufferedReader()?.readText()
            }.getOrNull()
            if (text.isNullOrBlank()) {
                notice = wgNotice(isPersian, "Could not read that file", "خواندن آن فایل ممکن نشد")
            } else {
                val added = runCatching { store.importText(text) }.getOrDefault(emptyList())
                notice = if (added.isEmpty()) {
                    wgNotice(isPersian, "No WireGuard config found in that file", "در آن فایل کانفیگ WireGuard پیدا نشد")
                } else {
                    wgNotice(isPersian, "${added.size} tunnel(s) added", "${added.size} تونل اضافه شد")
                }
            }
        }
    }

    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        WgCard(homeText("Tunnels", "تونل‌ها")) {
            WgTunnelRow(
                title = homeText("Automatic", "خودکار"),
                subtitle = homeText("Best tunnel for this network", "بهترین تونل برای این شبکه"),
                selected = library.selectedId == null,
                onClick = { store.select(null) },
                onDelete = null,
            )
            library.tunnels.forEach { tunnel ->
                val result = library.results[tunnel.id]
                WgTunnelRow(
                    title = tunnel.name,
                    subtitle = buildString {
                        append(tunnel.source.label)
                        append(" · ")
                        append(tunnel.primary.endpoint)
                        if (result != null) {
                            append(" · ")
                            append(
                                if (result.ok) {
                                    homeText("${result.latencyMs ?: 0} ms", "${result.latencyMs ?: 0} میلی‌ثانیه")
                                } else {
                                    homeText("failed", "ناموفق")
                                },
                            )
                        }
                    },
                    selected = library.selectedId == tunnel.id,
                    onClick = { store.select(tunnel.id) },
                    onDelete = { store.delete(setOf(tunnel.id)) },
                )
            }
            if (library.tunnels.isEmpty()) {
                Text(
                    homeText(
                        "No tunnels yet. Import a WireGuard config or sign in to Proton VPN / Windscribe below.",
                        "هنوز تونلی نیست. یک کانفیگ WireGuard وارد کنید یا پایین‌تر وارد Proton VPN / Windscribe شوید.",
                    ),
                    color = UacColors.TextSecondary,
                    fontSize = 12.sp,
                    lineHeight = 17.sp,
                    textAlign = TextAlign.Start,
                )
            }
        }

        WgCard(homeText("Import config", "وارد کردن کانفیگ")) {
            OutlinedTextField(
                value = importText,
                onValueChange = { importText = it },
                modifier = Modifier.fillMaxWidth(),
                label = { Text(homeText("WireGuard / AmneziaWG config", "کانفیگ WireGuard / AmneziaWG")) },
                minLines = 3,
                maxLines = 6,
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = {
                    val clipboard = context.getSystemService(ClipboardManager::class.java)
                    val pasted = clipboard?.primaryClip?.takeIf { it.itemCount > 0 }
                        ?.getItemAt(0)?.coerceToText(context)?.toString().orEmpty()
                    if (pasted.isNotBlank()) importText = pasted
                }) {
                    Text(homeText("Paste", "چسباندن"))
                }
                OutlinedButton(onClick = { filePicker.launch(arrayOf("*/*")) }) {
                    Text(homeText("File", "فایل"))
                }
                Button(
                    enabled = importText.isNotBlank(),
                    onClick = {
                        val added = runCatching { store.importText(importText) }.getOrDefault(emptyList())
                        notice = if (added.isEmpty()) {
                            wgNotice(isPersian, "No WireGuard config found in that text", "در آن متن کانفیگ WireGuard پیدا نشد")
                        } else {
                            importText = ""
                            wgNotice(isPersian, "${added.size} tunnel(s) added", "${added.size} تونل اضافه شد")
                        }
                    },
                ) {
                    Text(homeText("Import", "وارد کردن"))
                }
            }
        }

        WgCard(homeText("Proton VPN", "Proton VPN")) {
            Text(
                homeText(
                    "Sign in with your Proton account (free or paid) and its WireGuard servers are added automatically.",
                    "با حساب Proton خودتان (رایگان یا پولی) وارد شوید؛ سرورهای WireGuard آن خودکار اضافه می‌شوند.",
                ),
                color = UacColors.TextSecondary,
                fontSize = 12.sp,
                lineHeight = 17.sp,
                textAlign = TextAlign.Start,
            )
            Button(onClick = onProtonClick) {
                Text(homeText("Sign in to Proton VPN", "ورود به Proton VPN"))
            }
        }

        WindscribeCard()

        notice?.let { message ->
            Text(
                message,
                color = UacColors.TextSecondary,
                fontSize = 12.sp,
                lineHeight = 17.sp,
                textAlign = TextAlign.Start,
                modifier = Modifier.padding(horizontal = 4.dp),
            )
        }
    }
}

@Composable
private fun WgTunnelRow(
    title: String,
    subtitle: String,
    selected: Boolean,
    onClick: () -> Unit,
    onDelete: (() -> Unit)?,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(WgShape)
            .background(if (selected) WgAccent.copy(alpha = 0.12f) else Color.Transparent)
            .border(1.dp, if (selected) WgAccent.copy(alpha = 0.45f) else UacColors.CardBorder, WgShape)
            .clickable(onClick = onClick)
            .padding(horizontal = 10.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(
                title,
                color = UacColors.TextPrimary,
                fontSize = 13.5.sp,
                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                textAlign = TextAlign.Start,
                maxLines = 1,
            )
            Text(
                subtitle,
                color = UacColors.TextSecondary,
                fontSize = 11.sp,
                textAlign = TextAlign.Start,
                maxLines = 1,
            )
        }
        if (onDelete != null) {
            IconButton(onClick = onDelete, modifier = Modifier.size(32.dp)) {
                Icon(
                    Icons.Outlined.Delete,
                    contentDescription = homeText("Delete", "حذف"),
                    tint = UacColors.TextSecondary,
                    modifier = Modifier.size(18.dp),
                )
            }
        }
    }
}

@Composable
private fun WindscribeCard() {
    val isPersian = LocalHomePersian.current
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var account by remember { mutableStateOf(Windscribe.account(context)) }
    var username by remember { mutableStateOf("") }
    var password by remember { mutableStateOf("") }
    var code2fa by remember { mutableStateOf("") }
    var captchaArt by remember { mutableStateOf<String?>(null) }
    var captchaToken by remember { mutableStateOf("") }
    var captchaAnswer by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf<String?>(null) }

    fun afterLogin(result: Windscribe.LoginResult) {
        when (result) {
            is Windscribe.LoginResult.Ok -> {
                account = result.account
                captchaArt = null
                message = wgNotice(isPersian, "Signed in; fetching servers…", "وارد شدید؛ دریافت سرورها…")
                scope.launch {
                    message = when (val sync = Windscribe.sync(context)) {
                        is Windscribe.SyncResult.Ok -> wgNotice(isPersian, 
                            "${sync.count} Windscribe tunnels added",
                            "${sync.count} تونل Windscribe اضافه شد",
                        )
                        is Windscribe.SyncResult.Failed -> sync.message
                        Windscribe.SyncResult.SignedOut -> wgNotice(isPersian, "Session expired", "نشست منقضی شد")
                    }
                    busy = false
                }
            }
            is Windscribe.LoginResult.Captcha -> {
                captchaArt = result.art
                captchaToken = result.token
                message = result.error ?: wgNotice(isPersian, "Enter the captcha text", "متن تصویر را وارد کنید")
                busy = false
            }
            is Windscribe.LoginResult.Need2fa -> {
                message = result.message
                busy = false
            }
            is Windscribe.LoginResult.Failed -> {
                message = result.message
                busy = false
            }
        }
    }

    WgCard(homeText("Windscribe", "Windscribe")) {
        val acc = account
        if (acc == null) {
            OutlinedTextField(
                value = username,
                onValueChange = { username = it },
                modifier = Modifier.fillMaxWidth(),
                label = { Text(homeText("Username", "نام کاربری")) },
                singleLine = true,
            )
            OutlinedTextField(
                value = password,
                onValueChange = { password = it },
                modifier = Modifier.fillMaxWidth(),
                label = { Text(homeText("Password", "رمز عبور")) },
                singleLine = true,
                visualTransformation = PasswordVisualTransformation(),
            )
            OutlinedTextField(
                value = code2fa,
                onValueChange = { code2fa = it },
                modifier = Modifier.fillMaxWidth(),
                label = { Text(homeText("2FA code (if enabled)", "کد دومرحله‌ای (اگر فعال است)")) },
                singleLine = true,
            )
            captchaArt?.let { art ->
                Text(
                    art,
                    color = UacColors.TextPrimary,
                    fontSize = 10.sp,
                    lineHeight = 12.sp,
                    fontFamily = FontFamily.Monospace,
                )
                OutlinedTextField(
                    value = captchaAnswer,
                    onValueChange = { captchaAnswer = it },
                    modifier = Modifier.fillMaxWidth(),
                    label = { Text(homeText("Captcha", "کد تصویر")) },
                    singleLine = true,
                )
            }
            Button(
                enabled = !busy && username.isNotBlank() && password.isNotEmpty(),
                onClick = {
                    busy = true
                    message = null
                    scope.launch {
                        val result = if (captchaArt != null) {
                            Windscribe.login(context, username, password, code2fa, captchaToken, captchaAnswer)
                        } else {
                            Windscribe.begin(context, username, password, code2fa)
                        }
                        afterLogin(result)
                    }
                },
            ) {
                Text(homeText("Sign in", "ورود"))
            }
        } else {
            Text(
                "${acc.username} · ${acc.usage}",
                color = UacColors.TextPrimary,
                fontSize = 13.sp,
                textAlign = TextAlign.Start,
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(
                    enabled = !busy,
                    onClick = {
                        busy = true
                        scope.launch {
                            message = when (val sync = Windscribe.sync(context)) {
                                is Windscribe.SyncResult.Ok -> wgNotice(isPersian, 
                                    "${sync.count} Windscribe tunnels added",
                                    "${sync.count} تونل Windscribe اضافه شد",
                                )
                                is Windscribe.SyncResult.Failed -> sync.message
                                Windscribe.SyncResult.SignedOut -> {
                                    account = null
                                    wgNotice(isPersian, "Session expired", "نشست منقضی شد")
                                }
                            }
                            busy = false
                        }
                    },
                ) {
                    Text(homeText("Sync servers", "دریافت سرورها"))
                }
                OutlinedButton(
                    enabled = !busy,
                    onClick = {
                        busy = true
                        scope.launch {
                            Windscribe.signOut(context)
                            account = null
                            message = null
                            busy = false
                        }
                    },
                ) {
                    Text(homeText("Sign out", "خروج"))
                }
            }
        }
        message?.let { text ->
            Text(
                text,
                color = UacColors.TextSecondary,
                fontSize = 12.sp,
                lineHeight = 17.sp,
                textAlign = TextAlign.Start,
            )
        }
    }
}

/** homeText is @Composable; activity-result callbacks, click handlers and
 * coroutines use this plain variant with the language captured in composition. */
private fun wgNotice(isPersian: Boolean, english: String, persian: String): String =
    if (isPersian) localizePersian(persian) else english
