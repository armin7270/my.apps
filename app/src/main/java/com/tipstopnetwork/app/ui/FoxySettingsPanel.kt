package com.tipstopnetwork.app.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Public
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.zIndex
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.tipstopnetwork.app.core.VpnController
import com.tipstopnetwork.app.engine.foxy.AntiFilterMethod
import com.tipstopnetwork.app.engine.foxy.FoxyAccount
import com.tipstopnetwork.app.engine.foxy.FoxyAccountState
import com.tipstopnetwork.app.engine.foxy.FoxyBox
import com.tipstopnetwork.app.engine.foxy.FoxyEngineStore
import com.tipstopnetwork.app.engine.foxy.FoxyErrors
import com.tipstopnetwork.app.engine.foxy.FoxyFallback
import com.tipstopnetwork.app.engine.foxy.FoxyPhase
import com.tipstopnetwork.app.engine.foxy.FoxyProtocol
import com.tipstopnetwork.app.engine.foxy.FoxyStatusStore
import com.tipstopnetwork.app.engine.foxy.FoxyTransport
import com.tipstopnetwork.app.engine.foxy.MozillaBrowserLogin
import com.tipstopnetwork.app.engine.foxy.MozillaVpnAccount
import com.tipstopnetwork.app.engine.foxy.MozillaWg
import com.tipstopnetwork.app.engine.foxy.ServerListClient
import com.tipstopnetwork.app.engine.foxy.VpnCountry
import com.tipstopnetwork.app.profiles.CountryMetadata
import com.tipstopnetwork.app.ui.theme.UacColors
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private val FoxyAccent = Color(0xFFFF9A5C)

/** Plain (non-composable) bilingual text for callbacks/coroutines; mirrors wgNotice/gephNotice. */
private fun foxyNotice(isPersian: Boolean, english: String, persian: String): String =
    if (isPersian) persian else english

internal fun formatFoxyBytes(bytes: Long): String {
    val kb = 1024.0
    return when {
        bytes >= kb * kb * kb -> String.format(Locale.US, "%.1f GB", bytes / (kb * kb * kb))
        bytes >= kb * kb -> String.format(Locale.US, "%.1f MB", bytes / (kb * kb))
        bytes >= kb -> String.format(Locale.US, "%.0f KB", bytes / kb)
        else -> "$bytes B"
    }
}

@Composable
private fun FoxyChip(label: String, selected: Boolean, modifier: Modifier = Modifier, onClick: () -> Unit) {
    Box(
        modifier = modifier
            .clip(RoundedCornerShape(12.dp))
            .background(if (selected) FoxyAccent.copy(alpha = 0.18f) else UacColors.Surface.copy(alpha = 0.55f))
            .border(
                1.dp,
                if (selected) FoxyAccent.copy(alpha = 0.6f) else UacColors.CardBorder,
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
            maxLines = 2,
        )
    }
}

@Composable
private fun FoxySelectRow(title: String, meta: String?, selected: Boolean, onClick: () -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(10.dp))
            .background(if (selected) FoxyAccent.copy(alpha = 0.16f) else UacColors.Surface.copy(alpha = 0.55f))
            .border(
                1.dp,
                if (selected) FoxyAccent.copy(alpha = 0.55f) else UacColors.CardBorder,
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
    }
}

/**
 * Engine 5 (Firefox VPN) page: Firefox account sign-in (Mozilla's own WebView page — the
 * app never sees the password), exit-country picker, Mozilla VPN WireGuard transports,
 * anti-filter methods, protocol and fallback engine. Ported from Blackdey's Firefox page
 * (AGPL-3.0), restyled to TipsTopNetwork's tool screens.
 */
@Composable
internal fun FoxySettingsScreen(onBack: () -> Unit) {
    val context = LocalContext.current
    val isPersian = LocalHomePersian.current
    val store = remember(context) { FoxyEngineStore.get(context) }
    val settings by store.settings.collectAsStateWithLifecycle()
    val account = remember(context) { FoxyAccount.get(context) }
    val accountStatus by account.status.collectAsStateWithLifecycle()
    val mozAccount = remember(context) { MozillaVpnAccount.get(context) }
    val mozSignedIn by mozAccount.signedIn.collectAsStateWithLifecycle()
    val status by FoxyStatusStore.status.collectAsStateWithLifecycle()
    val browserLogin by MozillaBrowserLogin.state.collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()

    var notice by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    var signingIn by remember { mutableStateOf(false) }
    var signInMessage by remember { mutableStateOf<String?>(null) }
    var mozSigning by remember { mutableStateOf(false) }
    var mozVerifier by remember { mutableStateOf("") }
    var mozBusy by remember { mutableStateOf(false) }
    var mozMessage by remember { mutableStateOf<String?>(null) }
    var countries by remember { mutableStateOf<List<VpnCountry>>(emptyList()) }
    var countriesLoading by remember { mutableStateOf(false) }
    val binaryMissing = remember(context) { runCatching { FoxyBox(context).binary() == null }.getOrDefault(true) }

    LaunchedEffect(Unit) {
        if (account.hasStoredSession()) {
            withContext(Dispatchers.IO) { runCatching { account.refreshStatus() } }
        }
        countriesLoading = true
        countries = withContext(Dispatchers.IO) {
            runCatching { ServerListClient(context).fetchCountries() }.getOrDefault(emptyList())
        }
        countriesLoading = false
    }

    Box(Modifier.fillMaxSize()) {
        ToolPageScaffold(
            accent = FoxyAccent,
            header = {
                PowCompactHeader(
                    accent = FoxyAccent,
                    onBack = onBack,
                    title = homeText("Firefox VPN settings", "تنظیمات Firefox VPN"),
                    subtitle = homeText("Your own free Firefox account", "حساب رایگان فایرفاکس خودتان"),
                    icon = Icons.Outlined.Public,
                )
            },
        ) {
            item(key = "status") {
                EngineCard {
                    EngineTitle(
                        when (status.phase) {
                            FoxyPhase.CONNECTED -> homeText("Connected", "متصل")
                            FoxyPhase.PREPARING -> homeText("Preparing…", "در حال آماده‌سازی…")
                            FoxyPhase.PINGING -> homeText("Measuring servers…", "در حال اندازه‌گیری سرورها…")
                            FoxyPhase.TESTING -> homeText("Testing paths…", "در حال آزمایش مسیرها…")
                            FoxyPhase.FALLBACK -> homeText("Switched to the fallback engine", "به موتور جایگزین رفت")
                            FoxyPhase.FAILED -> homeText("Connection failed", "اتصال ناموفق بود")
                            FoxyPhase.IDLE -> homeText("Not connected", "متصل نیست")
                        },
                    )
                    if (status.detail.isNotBlank()) EngineBody(status.detail)
                    status.tried.forEach { path ->
                        val speed = path.bytesPerSecond?.let { formatFoxyBytes(it) + "/s" } ?: "-"
                        val latency = path.latencyMs?.let { "$it ms" } ?: "-"
                        EngineBody(
                            homeLtr("${FoxyProtocol.labelFor(path.version)}  $latency  $speed") +
                                "  " + if (path.ok) {
                                    foxyNotice(isPersian, "usable", "قابل استفاده")
                                } else {
                                    foxyNotice(isPersian, "failed", "ناموفق")
                                },
                        )
                    }
                    if (binaryMissing) {
                        EngineBody(
                            homeText(
                                "The Firefox VPN core (libfoxybox.so) is not included in this build yet, so the HTTPS (MASQUE) path will fail until a build that ships it is installed. Mozilla VPN WireGuard does not need it.",
                                "هستهٔ Firefox VPN (libfoxybox.so) هنوز در این نسخه نیست؛ تا وقتی نسخه‌ای که آن را دارد نصب نشود، مسیر HTTPS (MASQUE) ناموفق می‌ماند. مسیر WireGuard موزیلا به آن نیاز ندارد.",
                            ),
                            color = UacColors.ErrorRed,
                        )
                    }
                    EngineBody(
                        homeText(
                            "Firefox VPN runs on your own free Firefox account through Mozilla's MASQUE servers. Iranian sites stay direct when «Iranian sites direct» is on in General settings.",
                            "Firefox VPN با حساب رایگان فایرفاکس خودتان و از سرورهای MASQUE موزیلا کار می‌کند. وقتی «سایت‌های ایرانی مستقیم» در تنظیمات کلی روشن باشد، سایت‌های ایرانی مستقیم می‌مانند.",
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
                    EngineTitle(homeText("Firefox account", "حساب فایرفاکس"))
                    EngineBody(
                        when (accountStatus.state) {
                            FoxyAccountState.SIGNED_IN -> homeText("Signed in", "وارد شده‌اید")
                            FoxyAccountState.OFFLINE -> homeText("Signed in (Mozilla unreachable right now)", "وارد شده‌اید (موزیلا فعلاً در دسترس نیست)")
                            FoxyAccountState.UNKNOWN -> homeText("Checking account…", "در حال بررسی حساب…")
                            FoxyAccountState.SIGNED_OUT -> homeText(
                                "Not signed in. Each user signs in with their own free Firefox account.",
                                "وارد نشده‌اید. هر کاربر با حساب رایگان فایرفاکس خودش وارد می‌شود.",
                            )
                        },
                    )
                    if (accountStatus.email.isNotBlank()) EngineBody(homeLtr(accountStatus.email))
                    val remaining = accountStatus.quotaRemaining
                    if (remaining != null) {
                        EngineBody(
                            foxyNotice(isPersian, "Quota left: ", "سهمیه‌ی باقی‌مانده: ") +
                                homeLtr(formatFoxyBytes(remaining)) +
                                (accountStatus.quotaMax?.let { " / " + homeLtr(formatFoxyBytes(it)) } ?: ""),
                        )
                    }
                    if (accountStatus.state == FoxyAccountState.SIGNED_OUT) {
                        EnginePrimaryButton(homeText("Sign in with Firefox", "ورود با حساب فایرفاکس"), enabled = !busy) {
                            signInMessage = null
                            signingIn = true
                        }
                    } else {
                        EngineSecondaryButton(homeText("Sign out", "خروج از حساب"), enabled = !busy) {
                            busy = true
                            scope.launch {
                                runCatching { account.signOut() }
                                busy = false
                                notice = foxyNotice(isPersian, "Signed out", "از حساب خارج شدید")
                            }
                        }
                    }
                }
            }
            item(key = "country") {
                EngineCard {
                    EngineTitle(homeText("Exit country", "کشور خروجی"))
                    EngineBody(
                        homeText(
                            "Automatic picks the fastest measured server. Changing the country while connected reconnects Firefox VPN.",
                            "حالت خودکار سریع‌ترین سرورِ اندازه‌گیری‌شده را انتخاب می‌کند. تغییر کشور هنگام اتصال، Firefox VPN را دوباره وصل می‌کند.",
                        ),
                    )
                    FoxySelectRow(
                        title = homeText("Automatic (fastest measured)", "خودکار (سریع‌ترین اندازه‌گیری‌شده)"),
                        meta = null,
                        selected = settings.countryCode.isBlank(),
                        onClick = {
                            store.update { it.copy(countryCode = "") }
                            VpnController.applyFoxyCountry(context)
                        },
                    )
                    countries.forEach { country ->
                        val flag = CountryMetadata.resolve(country.code, null).flagEmoji
                        FoxySelectRow(
                            title = listOfNotNull(flag, country.name.ifBlank { country.code }).joinToString(" "),
                            meta = if (country.cities.isNotEmpty()) {
                                country.cities.joinToString { it.name }
                            } else {
                                null
                            },
                            selected = settings.countryCode.equals(country.code, ignoreCase = true),
                            onClick = {
                                store.update { it.copy(countryCode = country.code) }
                                VpnController.applyFoxyCountry(context)
                            },
                        )
                    }
                    if (countries.isEmpty()) {
                        EngineBody(
                            if (countriesLoading) {
                                homeText("Loading country list…", "در حال بارگذاری فهرست کشورها…")
                            } else {
                                homeText("The country list could not be loaded (Mozilla's server directory).", "فهرست کشورها بارگذاری نشد (فهرست سرورهای موزیلا).")
                            },
                        )
                    }
                }
            }
            item(key = "transport") {
                EngineCard {
                    EngineTitle(homeText("Route to Mozilla", "مسیر رسیدن به موزیلا"))
                    EngineBody(
                        homeText(
                            "WireGuard modes need a Mozilla VPN subscription. If they fail, HTTPS is used.",
                            "حالت‌های WireGuard اشتراک Mozilla VPN می‌خواهند. اگر وصل نشوند، HTTPS امتحان می‌شود.",
                        ),
                    )
                    // WireGuard modes only make sense with a Mozilla VPN sign-in; without one HTTPS is the route.
                    FoxyTransport.entries
                        .filter { mozSignedIn || it == FoxyTransport.MASQUE }
                        .forEach { transport ->
                            FoxySelectRow(
                                title = transport.fa,
                                meta = null,
                                selected = settings.transport == transport || (!mozSignedIn && transport == FoxyTransport.MASQUE),
                                onClick = { store.update { it.copy(transport = transport) } },
                            )
                        }
                    if (mozSignedIn) {
                        EngineBody(homeText("Mozilla VPN: signed in", "Mozilla VPN: وارد شده‌اید"))
                        EngineSecondaryButton(homeText("Sign out of Mozilla VPN", "خروج از Mozilla VPN")) {
                            mozAccount.signOut()
                        }
                    } else {
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            EngineSecondaryButton(homeText("Sign in to Mozilla VPN", "ورود به Mozilla VPN")) {
                                mozMessage = null
                                mozVerifier = MozillaWg.newVerifier()
                                mozSigning = true
                            }
                            EngineSecondaryButton(homeText("Sign in with Firefox browser", "ورود با مرورگر Firefox")) {
                                MozillaBrowserLogin.start(context)
                            }
                        }
                    }
                    when (val state = browserLogin) {
                        MozillaBrowserLogin.State.WaitingForBrowser -> EngineBody(
                            homeText(
                                "Finish the sign-in in the browser; TipsTopNetwork opens again afterwards.",
                                "ورود را در مرورگر کامل کنید؛ بعد از ورود، TipsTopNetwork خودش باز می‌شود.",
                            ),
                        )
                        MozillaBrowserLogin.State.Exchanging -> EngineBody(
                            homeText("Completing the Mozilla VPN sign-in…", "در حال تکمیل ورود Mozilla VPN…"),
                        )
                        is MozillaBrowserLogin.State.Failed -> EngineBody(state.message, color = UacColors.ErrorRed)
                        else -> Unit
                    }
                }
            }
            item(key = "antifilter") {
                EngineCard {
                    EngineTitle(homeText("Anti-filter (HTTPS)", "ضدفیلتر (HTTPS)"))
                    EngineBody(
                        homeText(
                            "Auto tries plain TLS, a fragmented handshake and a clean edge IP, and remembers what worked on this network.",
                            "خودکار TLS ساده، دست‌دادن تکه‌تکه و IP تمیز را امتحان می‌کند و روش موفق را برای همین شبکه به خاطر می‌سپارد.",
                        ),
                    )
                    AntiFilterMethod.entries.chunked(2).forEach { rowMethods ->
                        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            rowMethods.forEach { method ->
                                FoxyChip(
                                    label = homeText(method.en, method.fa),
                                    selected = settings.antiFilter == method,
                                    modifier = Modifier.weight(1f),
                                    onClick = { store.update { it.copy(antiFilter = method) } },
                                )
                            }
                            if (rowMethods.size == 1) Box(Modifier.weight(1f))
                        }
                    }
                }
            }
            item(key = "protocol") {
                EngineCard {
                    EngineTitle(homeText("Connection protocol", "پروتکل اتصال"))
                    EngineBody(
                        homeText(
                            "Auto tries HTTP/3 (MASQUE over QUIC), then HTTP/2, then HTTP/1.1, and keeps the first one that measures fast.",
                            "خودکار اول HTTP/3 (ماسک روی QUIC)، بعد HTTP/2 و بعد HTTP/1.1 را امتحان می‌کند و اولین مسیری که سرعت واقعی خوبی بدهد را نگه می‌دارد.",
                        ),
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        FoxyProtocol.entries.forEach { protocol ->
                            FoxyChip(
                                label = if (protocol == FoxyProtocol.AUTO) {
                                    foxyNotice(isPersian, "Auto", "خودکار")
                                } else {
                                    protocol.label
                                },
                                selected = settings.protocol == protocol,
                                modifier = Modifier.weight(1f),
                                onClick = { store.update { it.copy(protocol = protocol) } },
                            )
                        }
                    }
                    EngineTitle(homeText("If Firefox VPN is weak, switch to", "اگر Firefox VPN ضعیف بود، برو سراغ"))
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        FoxyChip(
                            label = "Xray",
                            selected = settings.fallback == FoxyFallback.PARVAZ,
                            modifier = Modifier.weight(1f),
                            onClick = { store.update { it.copy(fallback = FoxyFallback.PARVAZ) } },
                        )
                        FoxyChip(
                            label = "Psiphon/WARP",
                            selected = settings.fallback == FoxyFallback.SHAHPAR,
                            modifier = Modifier.weight(1f),
                            onClick = { store.update { it.copy(fallback = FoxyFallback.SHAHPAR) } },
                        )
                        FoxyChip(
                            label = homeText("Don't switch", "عوض نکن"),
                            selected = settings.fallback == FoxyFallback.NONE,
                            modifier = Modifier.weight(1f),
                            onClick = { store.update { it.copy(fallback = FoxyFallback.NONE) } },
                        )
                    }
                }
            }
        }
        if (signingIn) {
            Box(Modifier.fillMaxSize().zIndex(10f)) {
                FoxySignInScreen(
                    startUrl = remember { runCatching { account.loginUrl() }.getOrDefault("https://accounts.firefox.com") },
                    busy = busy,
                    message = signInMessage,
                    onSessionCaptured = { token ->
                        if (!busy) {
                            scope.launch {
                                busy = true
                                signInMessage = null
                                val result = try {
                                    account.completeSignIn(token)
                                } finally {
                                    busy = false
                                }
                                result.onSuccess {
                                    signingIn = false
                                    notice = foxyNotice(isPersian, "Signed in with Firefox", "با حساب فایرفاکس وارد شدید")
                                }.onFailure { error ->
                                    signInMessage = FoxyErrors.persian(error)
                                }
                            }
                        }
                    },
                    onCancel = { signingIn = false; signInMessage = null },
                )
            }
        }
        if (mozSigning) {
            Dialog(
                onDismissRequest = { mozSigning = false },
                properties = DialogProperties(usePlatformDefaultWidth = false),
            ) {
                FoxySignInScreen(
                    startUrl = MozillaWg.loginUrl(mozVerifier),
                    busy = mozBusy,
                    message = mozMessage,
                    onSessionCaptured = { },
                    onCancel = { mozSigning = false },
                    onUrl = { url ->
                        val code = MozillaWg.codeFromRedirect(url)
                        if (code != null && !mozBusy) {
                            mozBusy = true
                            scope.launch {
                                val result = mozAccount.completeLogin(code, mozVerifier)
                                mozBusy = false
                                result.onSuccess { mozSigning = false }
                                    .onFailure { error ->
                                        mozMessage = error.message ?: foxyNotice(isPersian, "Sign-in failed", "ورود ناموفق بود")
                                    }
                            }
                        }
                        code != null
                    },
                )
            }
        }
    }
}
