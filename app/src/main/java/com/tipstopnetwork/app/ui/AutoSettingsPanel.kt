package com.tipstopnetwork.app.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material.icons.outlined.Public
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material3.Icon
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.AutoAwesome
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material.icons.outlined.EmojiEvents
import androidx.compose.material.icons.outlined.Speed
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.tipstopnetwork.app.auto.AutoConfigBootstrapper
import com.tipstopnetwork.app.engine.EngineMode
import com.tipstopnetwork.app.engine.EngineModeChangeResult
import com.tipstopnetwork.app.engine.auto.AutoLastConnection
import com.tipstopnetwork.app.engine.auto.AutoLockCountries
import com.tipstopnetwork.app.engine.auto.AutoModeStore
import com.tipstopnetwork.app.engine.auto.AutoProbeState
import com.tipstopnetwork.app.engine.auto.AutoRaceStore
import com.tipstopnetwork.app.engine.auto.AutoWinnerInfo
import com.tipstopnetwork.app.profiles.CountryMetadata
import com.tipstopnetwork.app.ui.theme.UacColors
import java.util.Locale
import com.tipstopnetwork.app.vpn.NetworkFingerprintResolver

private val AutoAccent = Color(0xFF2196F3)

/** Probe order of the Auto race; mirrors UacVpnService.connectAutoRace. */
private val AutoRaceOrder = listOf(
    EngineMode.XRAY_CF,
    EngineMode.GEPH,
    EngineMode.UAC_DIRECT,
    EngineMode.PANEL,
    EngineMode.SSH,
    EngineMode.UAC_POW,
    EngineMode.TOR_WEBTUNNEL,
)

private fun autoEngineName(mode: EngineMode): String = when {
    mode.isPow -> "TIP PoW"
    mode.isDirect -> "TIP Direct"
    mode.isXray -> "Xray"
    mode.isGeph -> "Geph"
    mode.isPanel -> "TIP Panel"
    mode.isSsh -> "TIP SSH"
    mode.isTor -> "Tor + WebTunnel"
    else -> "Auto"
}

/**
 * Auto engine settings (Armin's bug report, 2026-12-11): tapping the home
 * selected-engine row while Auto was selected opened the last-used
 * engine's settings because Auto had no page of its own. This is that
 * page: the on/off toggle (synced with the rail), how the race works,
 * the last race's probe results, and the per-network cached winner.
 */
@Composable
internal fun AutoSettingsScreen(onBack: () -> Unit) {
    ToolPageScaffold(
        accent = AutoAccent,
        verticalSpacing = PowGap,
        header = {
            PowCompactHeader(
                accent = AutoAccent,
                onBack = onBack,
                title = homeText("Auto engine", "موتور خودکار"),
                subtitle = homeText(
                    "Races every engine, connects with the fastest",
                    "همه موتورها رو می‌سنجه و با سریع‌ترین وصل می‌شه",
                ),
                icon = Icons.Outlined.AutoAwesome,
            )
        },
    ) {
        item { AutoSettingsPanel() }
    }
}

@Composable
internal fun AutoSettingsPanel() {
    val context = LocalContext.current
    val store = remember(context) { AutoModeStore.get(context) }
    val enabled by store.enabled.collectAsStateWithLifecycle()
    val lockedCountry by store.lockedCountry.collectAsStateWithLifecycle()
    val race by AutoRaceStore.snapshot.collectAsStateWithLifecycle()
    var blockedNotice by remember { mutableStateOf(false) }
    var networkKey by remember { mutableStateOf<String?>(null) }
    var winnerInfo by remember { mutableStateOf<AutoWinnerInfo?>(null) }
    var winnerChecked by remember { mutableStateOf(false) }
    var clearedNotice by remember { mutableStateOf(false) }
    var lastConnection by remember { mutableStateOf<AutoLastConnection?>(null) }
    var memoryClearedNotice by remember { mutableStateOf(false) }
    var lockClearedCountry by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(Unit) { lockClearedCountry = store.consumeLockClearedNotice() }

    LaunchedEffect(lockedCountry) {
        lastConnection = store.lastConnection()
    }

    // The cached winner is keyed by the current network fingerprint, the
    // same key the service races with; resolve it once when the page opens.
    LaunchedEffect(Unit) {
        val key = runCatching {
            val snapshot = NetworkFingerprintResolver(context).captureAdaptiveContext()
            AutoConfigBootstrapper(context).networkKey(snapshot)
        }.getOrDefault("")
        networkKey = key
        winnerChecked = true
    }

    // The cached winner is per country lock too; refresh when it changes.
    LaunchedEffect(networkKey, lockedCountry) {
        val key = networkKey ?: return@LaunchedEffect
        winnerInfo = store.cachedWinnerInfo(key, lockedCountry)
        clearedNotice = false
    }

    PowDirectional {
        Column(verticalArrangement = Arrangement.spacedBy(PowGap)) {
            Column(modifier = Modifier.padding(horizontal = PowPad)) {
                PowHint(
                    homeText(
                        "Auto probes every engine with a real request and " +
                            "connects with the fastest one that answers. An " +
                            "engine answering under 150 ms wins at once; " +
                            "unconfigured Panel/SSH are skipped. If every " +
                            "probe fails, your last selected engine is tried. " +
                            "The last successful connection is remembered " +
                            "for a week, so the next connect retries it " +
                            "directly first and only races if it fails.",
                        "حالت خودکار همه موتورها رو با یه درخواست واقعی می‌سنجه و " +
                            "با سریع‌ترین موتوری که جواب بده وصل می‌شه. موتوری که " +
                            "زیر ۱۵۰ میلی‌ثانیه جواب بده همون لحظه برنده‌ست؛ پنل و " +
                            "SSH تنظیم‌نشده رد می‌شن. اگه همه سنجش‌ها fail بشن، " +
                            "آخرین موتوری که انتخاب کرده بودی امتحان می‌شه. آخرین " +
                            "اتصال موفق یه هفته یادش می‌مونه تا دفعه بعد اول " +
                            "مستقیم با همون وصل بشه و فقط اگه نشد مسابقه بده.",
                    ),
                )
                if (blockedNotice) {
                    PowHint(
                        homeText(
                            "Disconnect first — Auto can only be switched " +
                                "while no session is active.",
                            "اول قطع کن؛ حالت خودکار فقط وقتی عوض می‌شه که " +
                                "اتصالی فعال نباشه.",
                        ),
                        color = Color(0xFFF59E0B),
                    )
                }
            }

            PowCard {
                PowSwitchRow(
                    icon = Icons.Outlined.AutoAwesome,
                    title = homeText("Auto engine", "موتور خودکار"),
                    subtitle = if (enabled) {
                        homeText(
                            "On — connect races the engines",
                            "روشنه؛ موقع اتصال موتورها مسابقه می‌دن",
                        )
                    } else {
                        homeText(
                            "Off — the selected engine connects directly",
                            "خاموشه؛ موتور انتخاب‌شده مستقیم وصل می‌شه",
                        )
                    },
                    checked = enabled,
                    accent = AutoAccent,
                    onCheckedChange = { value ->
                        blockedNotice =
                            store.setEnabled(value) ==
                            EngineModeChangeResult.BLOCKED_WHILE_ACTIVE
                    },
                )
            }

            lockClearedCountry?.let { cleared ->
                PowHint(
                    homeText(
                        "Your $cleared country lock was removed: no engine " +
                            "can exit there, so it is no longer offered.",
                        "قفل کشور $cleared برداشته شد: هیچ موتوری خروجی " +
                            "اونجا نداره و دیگه تو لیست نیست.",
                    ),
                )
            }
            AutoCountryLockCard(
                lockedCountry = lockedCountry,
                onSelect = { store.setLockedCountry(it) },
            )

            PowCard {
                Column(
                    modifier = Modifier.padding(horizontal = PowPad, vertical = 8.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Text(
                        homeText("Race order", "ترتیب مسابقه"),
                        color = UacColors.TextPrimary,
                        fontSize = 14.sp,
                        fontWeight = FontWeight.Medium,
                    )
                    AutoRaceOrder.forEachIndexed { index, mode ->
                        val entry = race.entries.firstOrNull { it.engine == mode }
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Text(
                                homeLtr("${index + 1}"),
                                color = AutoAccent,
                                fontSize = 12.sp,
                                fontWeight = FontWeight.Bold,
                            )
                            Text(
                                autoEngineName(mode),
                                color = UacColors.TextPrimary,
                                fontSize = 13.sp,
                                modifier = Modifier.weight(1f),
                            )
                            if (entry != null) {
                                Text(
                                    text = when (entry.state) {
                                        AutoProbeState.DONE -> homeLtr(
                                            "${entry.pingMs ?: 0} ms" +
                                                (entry.exitCountry?.let { " · $it" } ?: ""),
                                        )
                                        AutoProbeState.FAILED ->
                                            homeText("no answer", "جواب نداد")
                                        AutoProbeState.SKIPPED ->
                                            homeText("skipped", "رد شد")
                                        AutoProbeState.PROBING ->
                                            homeText("probing…", "در حال سنجش…")
                                        AutoProbeState.PENDING ->
                                            homeText("waiting", "در انتظار")
                                    },
                                    color = if (race.winner == mode) {
                                        UacColors.ConnectedGreen
                                    } else {
                                        UacColors.TextSecondary
                                    },
                                    fontSize = 12.sp,
                                    fontWeight = if (race.winner == mode) {
                                        FontWeight.Bold
                                    } else {
                                        FontWeight.Normal
                                    },
                                )
                            }
                        }
                    }
                    if (race.entries.isEmpty()) {
                        PowHint(
                            homeText(
                                "No race yet in this session — probe results " +
                                    "appear here after an Auto connect.",
                                "تو این نشست هنوز مسابقه‌ای نبوده؛ نتیجه سنجش‌ها " +
                                    "بعد از یه اتصال خودکار اینجا میان.",
                            ),
                        )
                    } else if (race.winner != null) {
                        val winnerName = autoEngineName(race.winner!!)
                        PowHint(
                            homeText(
                                "Last winner: $winnerName",
                                "برنده آخر: $winnerName",
                            ),
                            color = UacColors.ConnectedGreen,
                        )
                    }
                }
            }

            PowCard {
                Column(
                    modifier = Modifier.padding(horizontal = PowPad, vertical = 8.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        PowIconTile(Icons.Outlined.Speed, AutoAccent)
                        Text(
                            homeText(
                                "Remembered connection",
                                "اتصال به‌یادمونده",
                            ),
                            color = UacColors.TextPrimary,
                            fontSize = 14.sp,
                            fontWeight = FontWeight.Medium,
                        )
                    }
                    val memory = lastConnection
                    if (memory != null) {
                        val ageMinutes =
                            ((System.currentTimeMillis() - memory.recordedAt) / 60_000L)
                                .coerceAtLeast(0L)
                        val ageText = when {
                            ageMinutes < 60L -> homeText(
                                "$ageMinutes min ago",
                                "$ageMinutes دقیقه پیش",
                            )
                            ageMinutes < 24L * 60L -> homeText(
                                "${ageMinutes / 60L} h ago",
                                "${ageMinutes / 60L} ساعت پیش",
                            )
                            else -> homeText(
                                "${ageMinutes / (24L * 60L)} d ago",
                                "${ageMinutes / (24L * 60L)} روز پیش",
                            )
                        }
                        val exitText = listOf(
                            memory.exitIp,
                            memory.exitCountry,
                        ).filter { it.isNotBlank() }.joinToString(" · ")
                        PowHint(
                            homeText(
                                "${autoEngineName(memory.engine)}" +
                                    (if (exitText.isNotBlank()) " · exit $exitText" else "") +
                                    " · $ageText. The next Auto connect " +
                                    "retries this first, without racing.",
                                "${autoEngineName(memory.engine)}" +
                                    (if (exitText.isNotBlank()) " · خروجی $exitText" else "") +
                                    " · $ageText. اتصال خودکار بعدی اول همین " +
                                    "رو بدون مسابقه امتحان می‌کنه.",
                            ),
                        )
                        if (memory.lockCountry != lockedCountry) {
                            PowHint(
                                homeText(
                                    "Recorded under a different country " +
                                        "lock, so it is skipped until the " +
                                        "lock matches again.",
                                    "با یه قفل کشور دیگه ثبت شده، برای همین " +
                                        "تا وقتی قفل به همون برنگرده رد می‌شه.",
                                ),
                                color = Color(0xFFF59E0B),
                            )
                        }
                    } else {
                        PowHint(
                            homeText(
                                "None yet — after the next successful Auto " +
                                    "connect it is remembered here for a " +
                                    "week, even across app restarts.",
                                "هنوز چیزی نیست؛ بعد از اتصال خودکار موفق " +
                                    "بعدی، یه هفته اینجا یادش می‌مونه، حتی " +
                                    "اگه برنامه بسته و باز بشه.",
                            ),
                        )
                    }
                    if (memoryClearedNotice) {
                        PowHint(
                            homeText(
                                "Remembered connection cleared — the next " +
                                    "Auto connect races again.",
                                "اتصال به‌یادمونده پاک شد؛ اتصال خودکار " +
                                    "بعدی دوباره مسابقه می‌ده.",
                            ),
                            color = UacColors.ConnectedGreen,
                        )
                    }
                    PowButton(
                        text = homeText(
                            "Clear remembered connection",
                            "پاک کردن اتصال به‌یادمونده",
                        ),
                        enabled = lastConnection != null,
                        accent = AutoAccent,
                        filled = false,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        store.clearLastConnection()
                        lastConnection = null
                        memoryClearedNotice = true
                    }
                }
            }

            PowCard {
                Column(
                    modifier = Modifier.padding(horizontal = PowPad, vertical = 8.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        PowIconTile(Icons.Outlined.EmojiEvents, AutoAccent)
                        Text(
                            homeText(
                                "Cached winner for this network",
                                "برنده ذخیره‌شده این شبکه",
                            ),
                            color = UacColors.TextPrimary,
                            fontSize = 14.sp,
                            fontWeight = FontWeight.Medium,
                        )
                    }
                    val info = winnerInfo
                    when {
                        !winnerChecked -> PowHint(
                            homeText("Checking…", "در حال بررسی…"),
                        )
                        info != null -> {
                            val ageMinutes =
                                ((System.currentTimeMillis() - info.recordedAt) / 60_000L)
                                    .coerceAtLeast(0L)
                            val ageText = if (ageMinutes < 60L) {
                                homeText(
                                    "$ageMinutes min ago",
                                    "$ageMinutes دقیقه پیش",
                                )
                            } else {
                                homeText(
                                    "${ageMinutes / 60L} h ago",
                                    "${ageMinutes / 60L} ساعت پیش",
                                )
                            }
                            PowHint(
                                homeText(
                                    "${autoEngineName(info.engine)} · probe " +
                                        "${info.pingMs} ms · $ageText. The next " +
                                        "Auto connect uses it directly.",
                                    "${autoEngineName(info.engine)} · سنجش " +
                                        "${info.pingMs} میلی‌ثانیه · $ageText. " +
                                        "اتصال خودکار بعدی مستقیم با همین وصل می‌شه.",
                                ),
                            )
                        }
                        else -> PowHint(
                            homeText(
                                "None yet — the next Auto connect races and " +
                                    "remembers the winner here.",
                                "هنوز چیزی نیست؛ اتصال خودکار بعدی مسابقه می‌ده و " +
                                    "برنده رو اینجا یادش می‌مونه.",
                            ),
                        )
                    }
                    if (clearedNotice) {
                        PowHint(
                            homeText(
                                "Cached winner cleared — the next Auto " +
                                    "connect races again.",
                                "برنده ذخیره‌شده پاک شد؛ اتصال خودکار بعدی " +
                                    "دوباره مسابقه می‌ده.",
                            ),
                            color = UacColors.ConnectedGreen,
                        )
                    }
                    PowButton(
                        text = homeText(
                            "Clear cached winner",
                            "پاک کردن برنده ذخیره‌شده",
                        ),
                        enabled = winnerInfo != null,
                        accent = AutoAccent,
                        filled = false,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        val key = networkKey.orEmpty()
                        if (key.isNotBlank()) {
                            store.clearWinner(key, lockedCountry)
                        } else {
                            store.clearAllWinners()
                        }
                        winnerInfo = null
                        clearedNotice = true
                    }
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        PowIconTile(Icons.Outlined.Speed, AutoAccent)
                        PowHint(
                            homeText(
                                "Early exit: an engine answering under " +
                                    "150 ms wins without probing the rest.",
                                "خروج زودهنگام: موتوری که زیر ۱۵۰ میلی‌ثانیه " +
                                    "جواب بده بدون سنجش بقیه برنده می‌شه.",
                            ),
                        )
                    }
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        PowIconTile(Icons.Outlined.DeleteOutline, AutoAccent)
                        PowHint(
                            homeText(
                                "Clearing only forgets the winner; engine " +
                                    "settings stay untouched.",
                                "پاک کردن فقط برنده رو فراموش می‌کنه؛ تنظیمات " +
                                    "موتورها دست نمی‌خورن.",
                            ),
                        )
                    }
                }
            }
        }
    }
}

/** Countries offered first in the lock picker (nearby / well-provisioned). */
// Picker countries come from AutoLockCountries: only countries an
// engine can actually deliver (Psiphon/Tor/Geph), recommended first.
// Unsupported countries (e.g. TR, AE) are not listed at all.

/**
 * Country lock card (Armin's request, 2026-12-11): pick a country and the
 * Auto race may only connect through an engine whose real exit is that
 * country; "any country" restores the original race.
 */
@Composable
private fun AutoCountryLockCard(
    lockedCountry: String,
    onSelect: (String) -> Unit,
) {
    val isPersian = LocalHomePersian.current
    val nameLocale = if (isPersian) Locale("fa") else Locale.ENGLISH
    var expanded by remember { mutableStateOf(false) }
    var query by remember { mutableStateOf("") }
    val context = LocalContext.current
    val gephExits by remember(context) {
        com.tipstopnetwork.app.engine.geph.GephStore.get(context).exits
    }.collectAsStateWithLifecycle()
    val psiphonCached = remember(context) {
        runCatching {
            com.tipstopnetwork.app.engine.pow.PowEngineStore.get(context)
                .availableRegions()
        }.getOrDefault(emptyList())
    }
    val gephCountries = remember(gephExits) {
        gephExits.map { it.country }.distinct()
    }
    val allCodes = remember(psiphonCached, gephCountries) {
        AutoLockCountries.pickerOrder(psiphonCached, gephCountries)
    }
    fun countryName(code: String): String =
        Locale("", code).getDisplayCountry(nameLocale).ifBlank { code }
    val visibleCodes = remember(query, isPersian) {
        val needle = query.trim()
        if (needle.isBlank()) {
            allCodes
        } else {
            allCodes.filter { code ->
                code.contains(needle, ignoreCase = true) ||
                    Locale("", code).getDisplayCountry(Locale.ENGLISH)
                        .contains(needle, ignoreCase = true) ||
                    Locale("", code).getDisplayCountry(Locale("fa"))
                        .contains(needle, ignoreCase = true)
            }
        }
    }
    val selectedMeta = CountryMetadata.resolve(lockedCountry, null)
    PowCard {
        Column(
            modifier = Modifier.padding(horizontal = PowPad, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                PowIconTile(Icons.Outlined.Lock, AutoAccent)
                Text(
                    homeText("Country lock", "قفل کشور"),
                    color = UacColors.TextPrimary,
                    fontSize = 14.sp,
                    fontWeight = FontWeight.Medium,
                    modifier = Modifier.weight(1f),
                )
                Text(
                    if (lockedCountry.isEmpty()) {
                        homeText("Any country", "هر کشوری")
                    } else {
                        homeLtr(
                            listOfNotNull(
                                selectedMeta.flagEmoji,
                                countryName(lockedCountry),
                                lockedCountry,
                            ).joinToString(" "),
                        )
                    },
                    color = AutoAccent,
                    fontSize = 13.sp,
                    fontWeight = FontWeight.SemiBold,
                )
            }
            PowHint(
                if (lockedCountry.isEmpty()) {
                    homeText(
                        "Off — the fastest engine wins, wherever it exits. " +
                            "Lock a country and Auto only connects through " +
                            "an engine whose real exit is that country.",
                        "خاموشه؛ سریع‌ترین موتور برنده‌ست، خروجی‌ش هرجا که باشه. " +
                            "یه کشور رو قفل کن تا حالت خودکار فقط با موتوری وصل " +
                            "بشه که خروجی واقعی‌ش همون کشوره.",
                    )
                } else {
                    homeText(
                        "Locked to ${countryName(lockedCountry)}: every engine " +
                            "is constrained or verified, and if none can exit " +
                            "there the connect fails honestly instead of " +
                            "landing in another country.",
                        "رو ${countryName(lockedCountry)} قفله: هر موتور یا به " +
                            "همین کشور محدود می‌شه یا خروجی‌ش بررسی می‌شه؛ اگه " +
                            "هیچ‌کدوم نتونن از اینجا خارج بشن، اتصال صادقانه " +
                            "ناموفق می‌شه و یواشکی نمی‌ره یه کشور دیگه.",
                    )
                },
            )
            if (lockedCountry.isNotEmpty()) {
                val engines = AutoLockCountries.enginesFor(
                    lockedCountry, psiphonCached, gephCountries,
                )
                if (engines.isNotEmpty()) {
                    PowHint(
                        homeText(
                            "Can exit there: " + engines.joinToString(" · ") +
                                " (Xray/Panel/SSH if your config exits there)",
                            "موتورهایی که از اینجا خارج می‌شن: " +
                                engines.joinToString(" · ") +
                                " (Xray/Panel/SSH اگه کانفیگت خروجی‌ش اونجا باشه)",
                        ),
                    )
                }
            }
            PowButton(
                text = if (expanded) {
                    homeText("Close country list", "بستن لیست کشورها")
                } else {
                    homeText("Choose country", "انتخاب کشور")
                },
                enabled = true,
                accent = AutoAccent,
                filled = false,
                modifier = Modifier.fillMaxWidth(),
            ) {
                expanded = !expanded
                if (!expanded) query = ""
            }
            if (expanded) {
                OutlinedTextField(
                    value = query,
                    onValueChange = { query = it },
                    modifier = Modifier.fillMaxWidth(),
                    singleLine = true,
                    leadingIcon = {
                        Icon(
                            Icons.Outlined.Search,
                            contentDescription = null,
                            tint = UacColors.TextSecondary,
                            modifier = Modifier.size(18.dp),
                        )
                    },
                    placeholder = {
                        Text(homeText("Search country…", "جستجوی کشور…"))
                    },
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedBorderColor = AutoAccent,
                        cursorColor = AutoAccent,
                        focusedLabelColor = AutoAccent,
                    ),
                )
                AutoLockCountryRow(
                    code = "",
                    label = homeText("Any country (no lock)", "هر کشوری (بدون قفل)"),
                    selected = lockedCountry.isEmpty(),
                ) {
                    onSelect("")
                    expanded = false
                    query = ""
                }
                LazyColumn(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = 320.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    items(visibleCodes, key = { it }) { code ->
                        val meta = CountryMetadata.resolve(code, null)
                        AutoLockCountryRow(
                            code = code,
                            label = listOfNotNull(
                                meta.flagEmoji,
                                countryName(code),
                            ).joinToString(" ") + AutoLockCountries.enginesFor(
                                code, psiphonCached, gephCountries,
                            ).takeIf { it.isNotEmpty() }
                                ?.let { " · " + it.joinToString("/") }
                                .orEmpty(),
                            selected = code == lockedCountry,
                        ) {
                            onSelect(code)
                            expanded = false
                            query = ""
                        }
                    }
                }
                if (visibleCodes.isEmpty()) {
                    PowHint(
                        homeText(
                            "No country matches that search.",
                            "کشوری با این جستجو پیدا نشد.",
                        ),
                    )
                }
            }
        }
    }
}

@Composable
private fun AutoLockCountryRow(
    code: String,
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .background(
                if (selected) {
                    AutoAccent.copy(alpha = 0.12f)
                } else {
                    Color.White.copy(alpha = 0.03f)
                },
            )
            .border(
                1.dp,
                if (selected) AutoAccent.copy(alpha = 0.55f) else Color.Transparent,
                RoundedCornerShape(12.dp),
            )
            .clickable(onClick = onClick)
            .padding(horizontal = PowPad, vertical = 9.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        if (code.isEmpty()) {
            Icon(
                Icons.Outlined.Public,
                contentDescription = null,
                tint = AutoAccent,
                modifier = Modifier.size(18.dp),
            )
        }
        Text(
            label,
            color = if (selected) AutoAccent else UacColors.TextPrimary,
            fontSize = 13.sp,
            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )
        if (code.isNotEmpty()) {
            Text(
                homeLtr(code),
                color = UacColors.TextSecondary,
                fontSize = 11.sp,
            )
        }
        if (selected) {
            Icon(
                Icons.Outlined.Check,
                contentDescription = null,
                tint = AutoAccent,
                modifier = Modifier.size(18.dp),
            )
        }
    }
}
