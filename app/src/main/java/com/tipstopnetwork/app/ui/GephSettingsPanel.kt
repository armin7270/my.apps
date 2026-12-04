package com.tipstopnetwork.app.ui

import android.content.ClipData
import android.content.ClipboardManager
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Public
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.tipstopnetwork.app.engine.geph.GephAccount
import com.tipstopnetwork.app.engine.geph.GephCredential
import com.tipstopnetwork.app.engine.geph.GephEngine
import com.tipstopnetwork.app.engine.geph.GephExits
import com.tipstopnetwork.app.engine.geph.GephLevel
import com.tipstopnetwork.app.engine.geph.GephPhase
import com.tipstopnetwork.app.engine.geph.GephProbe
import com.tipstopnetwork.app.engine.geph.GephStatusStore
import com.tipstopnetwork.app.engine.geph.GephStore
import com.tipstopnetwork.app.engine.tor.TorExitCountry
import com.tipstopnetwork.app.profiles.CountryMetadata
import com.tipstopnetwork.app.ui.theme.UacColors
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private val GephAccent = androidx.compose.ui.graphics.Color(0xFF8FD16A)

/** Plain (non-composable) bilingual text for callbacks/coroutines; mirrors wgNotice. */
private fun gephNotice(isPersian: Boolean, english: String, persian: String): String =
    if (isPersian) persian else english

/**
 * Engine 7 (Geph) page: anonymous free account (made automatically on first connect, or
 * created here), sign-in with the user's own Geph account code, exit-country picker with
 * measured pings, and the direct-exit option. Ported from Blackdey's Geph page (AGPL-3.0),
 * restyled to TipsTopNetwork's tool screens. Iranian (.ir) sites are handled by the global
 * «Iranian sites direct» setting: while it is on, the coordinator puts the Iran split in
 * front of Geph automatically, so .ir traffic never enters the tunnel.
 */
@Composable
internal fun GephSettingsScreen(onBack: () -> Unit) {
    val context = LocalContext.current
    val isPersian = LocalHomePersian.current
    val store = remember(context) { GephStore.get(context) }
    val settings by store.settings.collectAsStateWithLifecycle()
    val exits by store.exits.collectAsStateWithLifecycle()
    val pings by store.pings.collectAsStateWithLifecycle()
    val status by GephStatusStore.status.collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()
    val nameLocale = if (isPersian) Locale("fa") else Locale.ENGLISH

    var notice by remember { mutableStateOf<String?>(null) }
    var hasAccount by remember { mutableStateOf(GephAccount.hasAccount(context)) }
    var info by remember { mutableStateOf(GephAccount.cachedInfo(context)) }
    var level by remember { mutableStateOf(GephAccount.level(context)) }
    var createProgress by remember { mutableStateOf<Int?>(null) }
    var createCancel by remember { mutableStateOf(false) }
    var signInCode by remember { mutableStateOf("") }
    var signingIn by remember { mutableStateOf(false) }
    var revealedSecret by remember { mutableStateOf<String?>(null) }
    var measuring by remember { mutableStateOf(false) }
    var refreshing by remember { mutableStateOf(false) }

    val connected = status.phase == GephPhase.CONNECTED
    val countries = remember(exits, level) { GephExits.countries(exits, level) }
    val available = remember(context) { GephEngine.available(context) }

    fun refreshAccount() {
        hasAccount = GephAccount.hasAccount(context)
        info = GephAccount.cachedInfo(context)
        level = GephAccount.level(context)
    }

    LaunchedEffect(Unit) {
        // GephAccount / GephProbe calls block (broker RPCs); keep them off the main thread.
        if (hasAccount) {
            withContext(Dispatchers.IO) { GephAccount.refreshInfo(context).getOrNull() }?.let { info = it }
            level = GephAccount.level(context)
        }
        if (exits.isEmpty()) {
            refreshing = true
            withContext(Dispatchers.IO) { GephProbe.refreshExits(context) }
            refreshing = false
        }
    }

    ToolPageScaffold(
        accent = GephAccent,
        header = {
            PowCompactHeader(
                accent = GephAccent,
                onBack = onBack,
                title = homeText("Geph settings", "تنظیمات Geph"),
                subtitle = homeText("Free account, exits, direct access", "حساب رایگان، خروجی‌ها، دسترسی مستقیم"),
                icon = Icons.Outlined.Public,
            )
        },
    ) {
        item(key = "status") {
            EngineCard {
                EngineTitle(
                    when (status.phase) {
                        GephPhase.CONNECTED -> homeText("Connected", "متصل")
                        GephPhase.CONNECTING -> homeText("Connecting…", "در حال اتصال…")
                        GephPhase.ACCOUNT -> homeText("Preparing account…", "در حال آماده‌سازی حساب…")
                        GephPhase.FAILED -> homeText("Connection failed", "اتصال ناموفق بود")
                        GephPhase.IDLE -> homeText("Not connected", "متصل نیست")
                    },
                )
                if (status.detail.isNotBlank()) EngineBody(status.detail)
                if (status.phase == GephPhase.ACCOUNT && status.progress > 0) {
                    EngineBody(
                        homeText("Creating free account… ${status.progress}%", "در حال ساخت حساب رایگان… ${status.progress}٪"),
                        color = UacColors.TextPrimary,
                    )
                }
                if (!available) {
                    EngineBody(
                        homeText(
                            "The Geph core (libgeph.so) is not included in this build yet, so connecting will fail until a build that ships it is installed.",
                            "هستهٔ Geph (libgeph.so) هنوز در این نسخه نیست؛ تا وقتی نسخه‌ای که آن را دارد نصب نشود، اتصال ناموفق می‌ماند.",
                        ),
                        color = UacColors.ErrorRed,
                    )
                }
                EngineBody(
                    homeText(
                        "Geph is a censorship-resistant network. A free anonymous account is created automatically on the first connection — no email, no password. Iranian sites stay direct when «Iranian sites direct» is on in General settings.",
                        "Geph یک شبکهٔ مقاوم در برابر فیلترینگ است. در اولین اتصال، یک حساب رایگان و ناشناس به‌صورت خودکار ساخته می‌شود — بدون ایمیل و رمز. وقتی «سایت‌های ایرانی مستقیم» در تنظیمات کلی روشن باشد، سایت‌های ایرانی مستقیم می‌مانند.",
                    ),
                )
            }
        }
        notice?.let { text ->
            item(key = "notice") {
                EngineCard { EngineBody(text, color = UacColors.TextPrimary) }
            }
        }
        item(key = "account") {
            EngineCard {
                EngineTitle(homeText("Account", "حساب"))
                if (hasAccount) {
                    val currentInfo = info
                    EngineBody(
                        when (level) {
                            GephLevel.PLUS -> homeText("Geph Plus account", "حساب Geph Plus")
                            GephLevel.FREE -> homeText("Free account", "حساب رایگان")
                        } + (currentInfo?.userId?.let { " · #$it" } ?: ""),
                    )
                    val bwLimitMb = currentInfo?.bwLimitMb
                    if (currentInfo != null && bwLimitMb != null && bwLimitMb > 0) {
                        EngineBody(
                            homeText(
                                "Bandwidth: ${currentInfo.bwUsedMb ?: 0} of $bwLimitMb MB used",
                                "پهنای باند: ${currentInfo.bwUsedMb ?: 0} از $bwLimitMb مگابایت مصرف شده",
                            ),
                        )
                    }
                    val plusExpires = currentInfo?.plusExpiresUnix
                    if (plusExpires != null) {
                        val plusDate = java.time.Instant.ofEpochSecond(plusExpires).toString().take(10)
                        EngineBody(
                            homeText(
                                "Plus until $plusDate",
                                "Plus تا $plusDate",
                            ),
                        )
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        EngineSecondaryButton(homeText("Copy account code", "کپی کد حساب")) {
                            when (val cred = GephAccount.credential(context)) {
                                is GephCredential.Secret -> {
                                    context.getSystemService(ClipboardManager::class.java)
                                        ?.setPrimaryClip(ClipData.newPlainText("geph account", GephAccount.formatSecret(cred.secret)))
                                    notice = gephNotice(
                                        isPersian,
                                        "Account code copied — keep it safe, it is the only way back into this account",
                                        "کد حساب کپی شد — آن را نگه دارید، تنها راه برگشت به این حساب همین است",
                                    )
                                }
                                is GephCredential.Legacy -> notice = gephNotice(
                                    isPersian,
                                    "This account signs in with a username and password (Geph 4); it has no account code",
                                    "این حساب با نام کاربری و رمز وارد می‌شود (Geph 4)؛ کد حساب ندارد",
                                )
                                null -> notice = gephNotice(isPersian, "No account code stored", "کد حسابی ذخیره نشده است")
                            }
                        }
                        if (revealedSecret == null) {
                            EngineSecondaryButton(homeText("Show code", "نمایش کد")) {
                                when (val cred = GephAccount.credential(context)) {
                                    is GephCredential.Secret -> revealedSecret = GephAccount.formatSecret(cred.secret)
                                    is GephCredential.Legacy -> notice = gephNotice(
                                        isPersian,
                                        "This account signs in with a username and password (Geph 4); it has no account code",
                                        "این حساب با نام کاربری و رمز وارد می‌شود (Geph 4)؛ کد حساب ندارد",
                                    )
                                    null -> notice = gephNotice(isPersian, "No account code stored", "کد حسابی ذخیره نشده است")
                                }
                            }
                        }
                    }
                    revealedSecret?.let { secret ->
                        Text(
                            secret,
                            color = UacColors.TextPrimary,
                            fontSize = 11.sp,
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(8.dp))
                                .background(UacColors.Surface.copy(alpha = 0.6f))
                                .border(1.dp, UacColors.CardBorder, RoundedCornerShape(8.dp))
                                .padding(10.dp),
                        )
                    }
                    EngineSecondaryButton(homeText("Forget this account", "فراموش کردن این حساب")) {
                        GephAccount.forget(context)
                        revealedSecret = null
                        refreshAccount()
                        notice = gephNotice(
                            isPersian,
                            "Account forgotten. A new free account will be created on the next connection.",
                            "حساب فراموش شد. در اتصال بعدی یک حساب رایگان تازه ساخته می‌شود.",
                        )
                    }
                } else {
                    EngineBody(
                        homeText(
                            "No account yet. One is created automatically when you connect, or create it now:",
                            "هنوز حسابی ندارید. هنگام اتصال به‌صورت خودکار ساخته می‌شود، یا همین حالا بسازید:",
                        ),
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        if (createProgress == null) {
                            EnginePrimaryButton(homeText("Create free account", "ساخت حساب رایگان")) {
                                createCancel = false
                                createProgress = 0
                                scope.launch {
                                    val result = withContext(Dispatchers.IO) {
                                        GephAccount.registerFree(
                                            context,
                                            onProgress = { createProgress = (it * 100).toInt() },
                                            cancelled = { createCancel },
                                        )
                                    }
                                    val wasCancelled = createCancel
                                    createProgress = null
                                    result.fold(
                                        onSuccess = {
                                            refreshAccount()
                                            notice = gephNotice(isPersian, "Free account created", "حساب رایگان ساخته شد")
                                        },
                                        onFailure = { error ->
                                            if (!wasCancelled) {
                                                notice = gephNotice(
                                                    isPersian,
                                                    "Could not create the account: ${error.message ?: "unknown error"}",
                                                    "ساخت حساب نشد: ${error.message ?: "خطای نامشخص"}",
                                                )
                                            }
                                        },
                                    )
                                }
                            }
                        } else {
                            EngineBody(
                                homeText("Creating account… ${createProgress}%", "در حال ساخت حساب… ${createProgress}٪"),
                                color = UacColors.TextPrimary,
                            )
                            EngineSecondaryButton(homeText("Cancel", "لغو")) { createCancel = true }
                        }
                    }
                }
                EngineBody(
                    homeText(
                        "Already have a Geph account (from the Geph app)? Paste its account code:",
                        "از قبل حساب Geph دارید (از برنامهٔ Geph)؟ کد حساب را وارد کنید:",
                    ),
                )
                OutlinedTextField(
                    value = signInCode,
                    onValueChange = { signInCode = it },
                    modifier = Modifier.fillMaxWidth(),
                    singleLine = false,
                    minLines = 2,
                    label = { Text(homeText("Account code", "کد حساب")) },
                )
                EnginePrimaryButton(homeText("Sign in", "ورود"), enabled = signInCode.isNotBlank() && !signingIn) {
                    signingIn = true
                    val code = signInCode
                    scope.launch {
                        val result = withContext(Dispatchers.IO) { GephAccount.signInWithSecret(context, code) }
                        signingIn = false
                        result.fold(
                            onSuccess = { newInfo ->
                                if (newInfo != null) info = newInfo
                                signInCode = ""
                                revealedSecret = null
                                refreshAccount()
                                notice = gephNotice(isPersian, "Signed in", "وارد شدید")
                            },
                            onFailure = { error ->
                                // GephAccount's own messages are already written for the user.
                                notice = error.message ?: gephNotice(isPersian, "Sign-in failed", "ورود ناموفق بود")
                            },
                        )
                    }
                }
            }
        }
        item(key = "exits") {
            EngineCard {
                EngineTitle(homeText("Exit country", "کشور خروجی"))
                EngineBody(
                    homeText(
                        "Automatic picks the fastest measured country when you connect. Changes apply on the next connection.",
                        "حالت خودکار هنگام اتصال سریع‌ترین کشورِ اندازه‌گیری‌شده را انتخاب می‌کند. تغییرها از اتصال بعدی اعمال می‌شوند.",
                    ),
                )
                GephExitRow(
                    title = homeText("Automatic (fastest measured)", "خودکار (سریع‌ترین اندازه‌گیری‌شده)"),
                    meta = null,
                    pingText = "—",
                    selected = settings.countryCode.isEmpty(),
                    onClick = { store.update { it.copy(countryCode = "", city = "") } },
                )
                countries.forEach { country ->
                    val flag = CountryMetadata.resolve(country.code, null).flagEmoji
                    val name = TorExitCountry.displayName(country.code, nameLocale)
                    val metaParts = buildList {
                        if (country.cities.isNotEmpty()) add(country.cities.joinToString())
                        add("${(country.lightestLoad * 100).toInt()}% " + homeText("load", "بار سرور"))
                    }
                    val ping = pings[country.code]
                    GephExitRow(
                        title = listOfNotNull(flag, name).joinToString(" "),
                        meta = metaParts.joinToString(" · "),
                        pingText = when {
                            ping == null -> "—"
                            ping.ok && ping.ms != null -> "${ping.ms} ms"
                            else -> "✕"
                        },
                        selected = settings.countryCode == country.code,
                        onClick = { store.update { it.copy(countryCode = country.code, city = "") } },
                    )
                }
                if (countries.isEmpty()) {
                    EngineBody(
                        if (refreshing) {
                            homeText("Loading exit list…", "در حال بارگذاری فهرست خروجی‌ها…")
                        } else {
                            homeText("No exit list yet — tap Refresh.", "هنوز فهرست خروجی نیست — «به‌روزرسانی» را بزنید.")
                        },
                    )
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    EnginePrimaryButton(
                        homeText("Measure pings", "اندازه‌گیری پینگ"),
                        enabled = !measuring && !connected && countries.isNotEmpty() && hasAccount,
                    ) {
                        measuring = true
                        val codes = countries.map { it.code }
                        scope.launch {
                            // Blocking: one short Geph session per country; results land in the store.
                            val result = withContext(Dispatchers.IO) {
                                runCatching { GephProbe.measure(context, codes, onResult = {}, cancelled = { !measuring }) }
                            }
                            measuring = false
                            result.fold(
                                onSuccess = {
                                    notice = gephNotice(isPersian, "Ping measurement finished", "اندازه‌گیری پینگ تمام شد")
                                },
                                onFailure = { error ->
                                    notice = gephNotice(
                                        isPersian,
                                        "Measurement failed: ${error.message ?: "unknown error"}",
                                        "اندازه‌گیری ناموفق بود: ${error.message ?: "خطای نامشخص"}",
                                    )
                                },
                            )
                        }
                    }
                    EngineSecondaryButton(homeText("Refresh list", "به‌روزرسانی فهرست"), enabled = !refreshing) {
                        refreshing = true
                        scope.launch {
                            val result = withContext(Dispatchers.IO) { GephProbe.refreshExits(context) }
                            result.fold(
                                onSuccess = { list ->
                                    notice = gephNotice(
                                        isPersian,
                                        "Exit list updated (${list.size} exits)",
                                        "فهرست خروجی به‌روز شد (${list.size} خروجی)",
                                    )
                                },
                                onFailure = { error ->
                                    notice = gephNotice(
                                        isPersian,
                                        "Refresh failed: ${error.message ?: "unknown error"}",
                                        "به‌روزرسانی ناموفق بود: ${error.message ?: "خطای نامشخص"}",
                                    )
                                },
                            )
                            refreshing = false
                        }
                    }
                }
                if (connected) {
                    EngineBody(homeText("Ping measurement is unavailable while connected.", "هنگام اتصال، اندازه‌گیری پینگ ممکن نیست."))
                }
                if (!hasAccount) {
                    EngineBody(homeText("Create an account first to measure pings.", "برای اندازه‌گیری پینگ اول یک حساب بسازید."))
                }
            }
        }
        item(key = "options") {
            EngineCard {
                EngineTitle(homeText("Options", "گزینه‌ها"))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            homeText("Allow direct exit when faster", "اجازهٔ خروجی مستقیم وقتی سریع‌تر است"),
                            color = UacColors.TextPrimary,
                            fontSize = 13.sp,
                            fontWeight = FontWeight.Medium,
                        )
                        EngineBody(
                            homeText(
                                "Geph may skip its relays and connect directly when that is quicker (only where direct access works).",
                                "Geph می‌تواند وقتی سریع‌تر است رله‌ها را رد کند و مستقیم وصل شود (فقط جایی که دسترسی مستقیم ممکن است).",
                            ),
                        )
                    }
                    Switch(
                        checked = settings.allowDirect,
                        onCheckedChange = { checked -> store.update { it.copy(allowDirect = checked) } },
                    )
                }
            }
        }
    }
}

@Composable
private fun GephExitRow(
    title: String,
    meta: String?,
    pingText: String,
    selected: Boolean,
    onClick: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(10.dp))
            .background(if (selected) GephAccent.copy(alpha = 0.16f) else UacColors.Surface.copy(alpha = 0.55f))
            .border(
                1.dp,
                if (selected) GephAccent.copy(alpha = 0.55f) else UacColors.CardBorder,
                RoundedCornerShape(10.dp),
            )
            .clickable(onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 9.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(title, color = UacColors.TextPrimary, fontSize = 13.sp, fontWeight = FontWeight.Medium)
            if (!meta.isNullOrBlank()) {
                Text(meta, color = UacColors.TextSecondary, fontSize = 11.sp)
            }
        }
        Text(
            pingText,
            color = if (selected) UacColors.TextPrimary else UacColors.TextSecondary,
            fontSize = 12.sp,
            fontWeight = FontWeight.SemiBold,
        )
    }
}
