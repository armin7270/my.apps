package com.tipstopnetwork.app.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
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
import com.tipstopnetwork.app.engine.auto.AutoModeStore
import com.tipstopnetwork.app.engine.auto.AutoProbeState
import com.tipstopnetwork.app.engine.auto.AutoRaceStore
import com.tipstopnetwork.app.engine.auto.AutoWinnerInfo
import com.tipstopnetwork.app.ui.theme.UacColors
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
    val race by AutoRaceStore.snapshot.collectAsStateWithLifecycle()
    var blockedNotice by remember { mutableStateOf(false) }
    var networkKey by remember { mutableStateOf<String?>(null) }
    var winnerInfo by remember { mutableStateOf<AutoWinnerInfo?>(null) }
    var winnerChecked by remember { mutableStateOf(false) }
    var clearedNotice by remember { mutableStateOf(false) }

    // The cached winner is keyed by the current network fingerprint, the
    // same key the service races with; resolve it once when the page opens.
    LaunchedEffect(Unit) {
        val key = runCatching {
            val snapshot = NetworkFingerprintResolver(context).captureAdaptiveContext()
            AutoConfigBootstrapper(context).networkKey(snapshot)
        }.getOrDefault("")
        networkKey = key
        winnerInfo = store.cachedWinnerInfo(key)
        winnerChecked = true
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
                            "The winner is remembered for this network for " +
                            "6 hours, so the next connect goes straight to it.",
                        "حالت خودکار همه موتورها رو با یه درخواست واقعی می‌سنجه و " +
                            "با سریع‌ترین موتوری که جواب بده وصل می‌شه. موتوری که " +
                            "زیر ۱۵۰ میلی‌ثانیه جواب بده همون لحظه برنده‌ست؛ پنل و " +
                            "SSH تنظیم‌نشده رد می‌شن. اگه همه سنجش‌ها fail بشن، " +
                            "آخرین موتوری که انتخاب کرده بودی امتحان می‌شه. برنده " +
                            "برای این شبکه ۶ ساعت یادش می‌مونه تا اتصال بعدی " +
                            "مستقیم با همون وصل بشه.",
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
                                        AutoProbeState.DONE ->
                                            homeLtr("${entry.pingMs ?: 0} ms")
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
                            store.clearWinner(key)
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
