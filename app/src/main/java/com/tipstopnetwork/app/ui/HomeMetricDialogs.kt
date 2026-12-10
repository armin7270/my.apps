package com.tipstopnetwork.app.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.layout.offset
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.draw.clip
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material.icons.outlined.Description
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material.icons.outlined.Public
import androidx.compose.material.icons.outlined.Speed
import androidx.compose.material.icons.outlined.Tune
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.platform.LocalContext
import kotlinx.coroutines.launch
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.foundation.LocalIndication
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.tipstopnetwork.app.engine.pow.PowRegions
import com.tipstopnetwork.app.engine.geph.GephExits
import com.tipstopnetwork.app.engine.tor.TorExitCountry
import com.tipstopnetwork.app.logging.AppLogEntry
import com.tipstopnetwork.app.logging.LogLevel
import android.content.Context
import com.tipstopnetwork.app.profiles.CountryMetadata
import com.tipstopnetwork.app.profiles.DirectCompatProfileParser
import com.tipstopnetwork.app.profiles.ProfileCountryRepository
import com.tipstopnetwork.app.profiles.ProfileEndpoint
import com.tipstopnetwork.app.profiles.ProfileLibrary
import com.tipstopnetwork.app.profiles.ProfileUriParser
import com.tipstopnetwork.app.profiles.ProxyProfile
import com.tipstopnetwork.app.profiles.ProxyProtocol
import com.tipstopnetwork.app.ui.theme.UacColors
import com.tipstopnetwork.app.vpn.ConnectionMetrics
import com.tipstopnetwork.app.vpn.ExitIpInfoState
import java.text.DateFormat
import java.util.Date
import java.util.Locale
import kotlinx.coroutines.delay

// Single-design (Hiddify-style) dialog chrome: all surfaces, borders and
// accents come straight from the UacColors tokens — no per-theme branches.
private val DialogSurface: Color
    get() = UacColors.Surface
private val DialogInnerSurface: Color
    get() = UacColors.SettingsSurface
private val DialogBorder: Color
    get() = UacColors.CardBorder
private val DialogBlue: Color
    get() = UacColors.DisconnectedBlue

@Composable
internal fun HomeLogsDialog(
    visible: Boolean,
    entries: List<AppLogEntry>,
    onDismissRequest: () -> Unit,
) {
    val isPersian = LocalHomePersian.current
    val localizedFont = homeLocalizedFont()
    val listState = rememberLazyListState()
    LaunchedEffect(visible, entries.lastOrNull()?.id) {
        if (visible && entries.isNotEmpty()) listState.scrollToItem(entries.lastIndex)
    }
    AnimatedHomeMetricDialog(
        visible = visible,
        title = homeText("All logs", "همه لاگ‌ها"),
        subtitle = if (isPersian) "${entries.size} لاگ فعلی" else "${entries.size} current entries",
        icon = Icons.Outlined.Description,
        onDismissRequest = onDismissRequest,
        expanded = true,
        panelModifier = Modifier
            .fillMaxWidth()
            .fillMaxHeight(0.78f),
    ) {
        if (entries.isEmpty()) {
            Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                Text(
                    homeText("No log entries", "هنوز لاگی ثبت نشده"),
                    color = UacColors.TextSecondary,
                    fontSize = 13.sp,
                    fontFamily = localizedFont,
                )
            }
        } else {
            LazyColumn(
                state = listState,
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .background(DialogInnerSurface, RoundedCornerShape(16.dp))
                    .border(1.dp, DialogBorder.copy(alpha = 0.55f), RoundedCornerShape(16.dp)),
                contentPadding = androidx.compose.foundation.layout.PaddingValues(9.dp),
                verticalArrangement = Arrangement.spacedBy(5.dp),
            ) {
                items(entries, key = { it.id }) { entry -> HomeDialogLogRow(entry) }
            }
        }
    }
}

@Composable
internal fun HomeCountryDialog(
    visible: Boolean,
    state: ExitIpInfoState,
    throughTor: Boolean,
    onRefresh: () -> Unit,
    onDismissRequest: () -> Unit,
    throughPow: Boolean = false,
) {
    val isPersian = LocalHomePersian.current
    val localizedFont = homeLocalizedFont()
    val notReported = if (isPersian) "اعلام نشده" else "Not reported"
    AnimatedHomeMetricDialog(
        visible = visible,
        title = homeText("My IP Information", "اطلاعات IP من"),
        subtitle = when {
            throughPow -> homeText("Public exit details through UAC PoW", "مشخصات IP خروجی از طریق UAC PoW")
            throughTor -> homeText("Public exit details through Tor", "مشخصات IP خروجی از طریق Tor")
            else -> homeText("Public exit details through Xray", "مشخصات IP خروجی از طریق Xray")
        },
        icon = Icons.Outlined.Public,
        onDismissRequest = onDismissRequest,
    ) {
        val info = state.info
        if (info == null && state.isLoading) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(180.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.Center,
            ) {
                CircularProgressIndicator(
                    color = UacColors.ConnectedGreen,
                    strokeWidth = 2.dp,
                    modifier = Modifier.size(28.dp),
                )
                Spacer(Modifier.height(12.dp))
                Text(
                    homeText("Reading the active VPN exit…", "در حال دریافت IP خروجی VPN…"),
                    color = UacColors.TextSecondary,
                    fontSize = 12.sp,
                    fontFamily = localizedFont,
                )
            }
        } else if (info == null) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 150.dp)
                    .background(DialogInnerSurface, RoundedCornerShape(16.dp))
                    .padding(18.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.Center,
            ) {
                Text(
                    homeText("Exit information is not ready", "اطلاعات IP خروجی هنوز آماده نیست"),
                    color = UacColors.TextPrimary,
                    fontSize = 14.sp,
                    fontFamily = localizedFont,
                )
                state.errorMessage?.let {
                    Spacer(Modifier.height(6.dp))
                    Text(it, color = UacColors.ErrorRed, fontSize = 11.sp, maxLines = 3, overflow = TextOverflow.Ellipsis)
                }
                Spacer(Modifier.height(10.dp))
                TextButton(onClick = onRefresh) {
                    Icon(Icons.Rounded.Refresh, null, tint = DialogBlue, modifier = Modifier.size(17.dp))
                    Spacer(Modifier.size(5.dp))
                    Text(
                        homeText("Try again", "دوباره امتحان کن"),
                        color = DialogBlue,
                        fontSize = 11.sp,
                        fontFamily = localizedFont,
                    )
                }
            }
        } else {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(DialogInnerSurface, RoundedCornerShape(16.dp))
                    .border(1.dp, DialogBorder.copy(alpha = 0.52f), RoundedCornerShape(16.dp))
                    .padding(horizontal = 15.dp, vertical = 8.dp),
            ) {
                    MetricDetailRow(homeText("IP address", "آدرس IP"), info.ipAddress)
                    MetricDetailRow("ISP", info.isp.ifBlank { notReported })
                    MetricDetailRow(homeText("City", "شهر"), info.city.ifBlank { notReported })
                    MetricDetailRow(homeText("Region", "منطقه"), info.region.ifBlank { notReported })
                    MetricDetailRow(
                        homeText("Country", "کشور"),
                        info.country.ifBlank { info.countryCode.ifBlank { notReported } },
                    )
            }
            Spacer(Modifier.height(10.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = "${info.provider} • ${formatTime(info.fetchedAtMs)} • ${when {
                        throughPow -> "UAC PoW SOCKS"
                        throughTor -> "Tor SOCKS"
                        else -> "Xray SOCKS"
                    }}",
                    color = UacColors.TextSecondary.copy(alpha = 0.78f),
                    fontSize = 9.5.sp,
                    modifier = Modifier.weight(1f),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                TextButton(onClick = onRefresh, enabled = !state.isLoading) {
                    if (state.isLoading) {
                        CircularProgressIndicator(
                            color = DialogBlue,
                            strokeWidth = 1.6.dp,
                            modifier = Modifier.size(15.dp),
                        )
                    } else {
                        Icon(Icons.Rounded.Refresh, null, tint = DialogBlue, modifier = Modifier.size(17.dp))
                    }
                    Spacer(Modifier.size(5.dp))
                    Text(
                        homeText("Refresh", "بروزرسانی"),
                        color = DialogBlue,
                        fontSize = 11.sp,
                        fontFamily = localizedFont,
                    )
                }
            }
            state.errorMessage?.let {
                Text(
                    text = if (isPersian) "آخرین بروزرسانی: $it" else "Latest refresh: $it",
                    color = UacColors.ErrorRed,
                    fontSize = 9.5.sp,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    fontFamily = localizedFont,
                )
            }
        }
    }
}

@Composable
internal fun HomePingDialog(
    visible: Boolean,
    metrics: ConnectionMetrics,
    throughTor: Boolean,
    onRefresh: () -> Unit,
    onDismissRequest: () -> Unit,
    throughPow: Boolean = false,
) {
    val isPersian = LocalHomePersian.current
    val localizedFont = homeLocalizedFont()

    AnimatedHomeMetricDialog(
        visible = visible,
        title = homeText("Ping details", "جزئیات پینگ"),
        subtitle = when {
            throughPow -> homeText("Live HTTPS measurement through UAC PoW", "سنجش زنده مسیر HTTPS از UAC PoW")
            throughTor -> homeText("Live HTTPS measurement through Tor", "سنجش زنده مسیر HTTPS از Tor")
            else -> homeText("Live HTTPS route measurement", "سنجش زنده مسیر HTTPS")
        },
        icon = Icons.Outlined.Speed,
        onDismissRequest = onDismissRequest,
    ) {
        val latency = metrics.latencyMs

        Box(
            modifier = Modifier
                .fillMaxWidth()
                .background(
                    DialogInnerSurface,
                    RoundedCornerShape(16.dp),
                )
                .border(
                    1.dp,
                    DialogBorder.copy(alpha = 0.52f),
                    RoundedCornerShape(16.dp),
                )
                .padding(16.dp),
        ) {
            RemoteIconButton(
                onClick = onRefresh,
                enabled = !metrics.isMeasuringLatency,
                modifier = Modifier
                    .align(Alignment.CenterEnd)
                    .offset(y = 2.dp)
                    .size(34.dp)
                    .background(
                        color = DialogBlue.copy(
                            alpha = if (metrics.isMeasuringLatency) 0.05f else 0.10f,
                        ),
                        shape = CircleShape,
                    )
                    .border(
                        width = 1.dp,
                        color = DialogBlue.copy(
                            alpha = if (metrics.isMeasuringLatency) 0.10f else 0.22f,
                        ),
                        shape = CircleShape,
                    ),
            ) {
                Icon(
                    imageVector = Icons.Rounded.Refresh,
                    contentDescription = homeText(
                        "Refresh ping",
                        "بروزرسانی پینگ",
                    ),
                    tint = if (metrics.isMeasuringLatency) {
                        UacColors.TextSecondary.copy(alpha = 0.55f)
                    } else {
                        DialogBlue
                    },
                    modifier = Modifier.size(18.dp),
                )
            }

            Column(
                modifier = Modifier.fillMaxWidth(),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                if (metrics.isMeasuringLatency) {
                    CircularProgressIndicator(
                        color = DialogBlue,
                        strokeWidth = 2.dp,
                        modifier = Modifier.size(28.dp),
                    )

                    Spacer(Modifier.height(9.dp))

                    Text(
                        text = homeText(
                            "Testing route…",
                            "در حال تست مسیر…",
                        ),
                        color = DialogBlue,
                        fontSize = 12.sp,
                        fontFamily = localizedFont,
                    )
                } else {
                    Text(
                        text = latency?.let { "$it ms" } ?: "—",
                        color = latencyColorForDialog(latency),
                        fontSize = 30.sp,
                        fontWeight = FontWeight.Bold,
                    )

                    Text(
                        text = latencyQualityForDialog(
                            latency,
                            isPersian,
                        ),
                        color = UacColors.TextSecondary,
                        fontSize = 11.sp,
                        fontFamily = localizedFont,
                    )
                }
            }
        }

        Spacer(Modifier.height(10.dp))

        Column(
            modifier = Modifier
                .fillMaxWidth()
                .background(
                    DialogInnerSurface.copy(alpha = 0.74f),
                    RoundedCornerShape(16.dp),
                )
                .padding(
                    horizontal = 15.dp,
                    vertical = 7.dp,
                ),
        ) {
            MetricDetailRow(
                homeText("Average", "میانگین"),
                metrics.averageLatencyMs.asMillis(),
            )

            MetricDetailRow(
                homeText("Minimum", "کمترین"),
                metrics.minimumLatencyMs.asMillis(),
            )

            MetricDetailRow(
                homeText("Maximum", "بیشترین"),
                metrics.maximumLatencyMs.asMillis(),
            )

            MetricDetailRow(
                homeText("Jitter", "نوسان"),
                metrics.jitterMs.asMillis(),
            )

            MetricDetailRow(
                homeText("Samples", "تعداد تست"),
                metrics.sampleCount
                    .takeIf { it > 0 }
                    ?.toString()
                    ?: "—",
            )

            MetricDetailRow(
                homeText("Measured", "زمان سنجش"),
                metrics.measuredAtMs
                    ?.let(::formatTime)
                    ?: homeText(
                        "Waiting for sample",
                        "در انتظار نتیجه",
                    ),
            )

            MetricDetailRow(
                homeText("Method", "روش تست"),
                when {
                    throughPow -> homeText(
                        "HTTPS payload through UAC PoW SOCKS",
                        "ارسال HTTPS از SOCKS مربوط به UAC PoW",
                    )
                    throughTor -> homeText(
                        "HTTPS payload through Tor SOCKS",
                        "ارسال HTTPS از SOCKS مربوط به Tor",
                    )
                    else -> homeText(
                        "HTTPS payload through Xray tunnel",
                        "ارسال HTTPS از تونل Xray",
                    )
                },
            )
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun HomeConfigsDialog(
    visible: Boolean,
    library: ProfileLibrary,
    activeProfileId: String?,
    latencies: Map<String, Long>,
    onSelect: (ProxyProfile) -> Unit,
    onManage: () -> Unit,
    onDismissRequest: () -> Unit,
) {
    val isPersian = LocalHomePersian.current
    val localizedFont = homeLocalizedFont()
    val firstRowFocus = remember { FocusRequester() }
    // Auto (Patterniha) live server list: the free Xray engine's real
    // endpoints, so the user can see the servers and pin one (location
    // choice) instead of staring at a single "Auto" row.
    val dialogContext = LocalContext.current
    val autoStore = remember { com.tipstopnetwork.app.auto.AutoConfigStore(dialogContext) }
    var autoCandidates by remember { mutableStateOf<List<com.tipstopnetwork.app.auto.AutoCandidate>>(emptyList()) }
    var autoPinned by remember { mutableStateOf<String?>(null) }
    var autoLockedCountries by remember { mutableStateOf<Set<String>>(emptySet()) }
    var autoRefreshing by remember { mutableStateOf(false) }
    val autoScope = rememberCoroutineScope()
    // Country of each cached candidate, resolved the same way the rest of the
    // app resolves a config URI; candidates without a resolution get no chip.
    val autoCountryByUri = remember(autoCandidates) {
        autoCandidates.associate { candidate ->
            candidate.uri to autoCandidateCountryCode(dialogContext, candidate.uri)
        }
    }
    val autoCountries = remember(autoCountryByUri) {
        autoCountryByUri.values.filterNotNull().distinct().sorted()
    }
    LaunchedEffect(visible) {
        if (visible) {
            autoPinned = autoStore.pinnedUri()
            autoLockedCountries = autoStore.lockedCountries()
            autoCandidates = autoStore.cachedList()
                ?.let { com.tipstopnetwork.app.auto.PatternihaList.parse(it) }.orEmpty()
        }
    }
    AnimatedHomeMetricDialog(
        visible = visible,
        title = homeText("Configurations", "کانفیگ‌ها"),
        subtitle = if (isPersian) {
            "${library.allProfiles.size} کانفیگ • برای انتخاب ضربه بزن"
        } else {
            "${library.allProfiles.size} available • tap to select"
        },
        icon = Icons.Outlined.Description,
        onDismissRequest = onDismissRequest,
        expanded = true,
        panelModifier = Modifier.fillMaxWidth().fillMaxHeight(0.72f),
        initialFocus = firstRowFocus,
    ) {
        LazyColumn(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .background(DialogInnerSurface, RoundedCornerShape(16.dp))
                .border(1.dp, DialogBorder.copy(alpha = 0.55f), RoundedCornerShape(16.dp)),
            contentPadding = androidx.compose.foundation.layout.PaddingValues(8.dp),
            verticalArrangement = Arrangement.spacedBy(7.dp),
        ) {
            itemsIndexed(library.allProfiles, key = { _, profile -> profile.id }) { index, profile ->
                HomeConfigDialogRow(
                    profile = profile,
                    selected = profile.id == library.selectedId,
                    active = profile.id == activeProfileId,
                    latencyMs = latencies[profile.id],
                    onClick = { onSelect(profile) },
                    modifier = if (index == 0) Modifier.focusRequester(firstRowFocus) else Modifier,
                )
            }
            item {
                Row(
                    Modifier.fillMaxWidth().padding(horizontal = 6.dp, vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(Icons.Outlined.Public, null, tint = DialogBlue, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.size(6.dp))
                    Text(
                        homeText("Auto servers", "سرورهای خودکار"),
                        color = UacColors.TextPrimary, fontSize = 12.5.sp, fontWeight = FontWeight.SemiBold,
                        fontFamily = localizedFont,
                    )
                    Spacer(Modifier.weight(1f))
                    Text(
                        if (autoRefreshing) homeText("Fetching…", "در حال دریافت…") else "${autoCandidates.size}",
                        color = UacColors.TextSecondary, fontSize = 11.sp, fontFamily = localizedFont,
                    )
                    IconButton(
                        onClick = {
                            if (!autoRefreshing) {
                                autoRefreshing = true
                                autoScope.launch {
                                    val res = runCatching {
                                        com.tipstopnetwork.app.auto.PatternihaFetcher(autoStore, null).load()
                                    }.getOrNull()
                                    if (res != null) {
                                        autoCandidates = com.tipstopnetwork.app.auto.PatternihaList.parse(res.text)
                                    }
                                    autoRefreshing = false
                                }
                            }
                        },
                        modifier = Modifier.size(30.dp),
                    ) {
                        Icon(Icons.Rounded.Refresh, null, tint = DialogBlue, modifier = Modifier.size(17.dp))
                    }
                }
            }
            if (autoCountries.isNotEmpty() || autoLockedCountries.isNotEmpty()) {
                item {
                    Column(
                        Modifier.fillMaxWidth().padding(horizontal = 6.dp, vertical = 2.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Text(
                            homeText("Country lock", "قفل کشور"),
                            color = UacColors.TextPrimary, fontSize = 12.sp, fontWeight = FontWeight.SemiBold,
                            fontFamily = localizedFont,
                        )
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            if (autoLockedCountries.isNotEmpty()) {
                                AutoCountryLockChip(
                                    label = homeText("All", "همه"),
                                    country = null,
                                    selected = false,
                                    onClick = {
                                        autoLockedCountries = emptySet()
                                        autoStore.setLockedCountries(emptySet())
                                    },
                                )
                            }
                            autoCountries.forEach { code ->
                                val chipSelected = code in autoLockedCountries
                                AutoCountryLockChip(
                                    label = code,
                                    country = CountryMetadata.resolve(code, null),
                                    selected = chipSelected,
                                    onClick = {
                                        val next = if (chipSelected) {
                                            autoLockedCountries - code
                                        } else {
                                            autoLockedCountries + code
                                        }
                                        autoLockedCountries = next
                                        autoStore.setLockedCountries(next)
                                    },
                                )
                            }
                        }
                    }
                }
            }
            if (autoCandidates.isEmpty()) {
                item {
                    Text(
                        homeText(
                            "The free server list has not been fetched yet — tap refresh.",
                            "لیست سرورهای رایگان هنوز دریافت نشده — دکمه به‌روزرسانی را بزنید.",
                        ),
                        color = UacColors.TextSecondary, fontSize = 11.5.sp, fontFamily = localizedFont,
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 6.dp),
                    )
                }
            }
            items(autoCandidates.take(80), key = { it.uri }) { candidate ->
                val pinned = candidate.uri == autoPinned
                Row(
                    Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(13.dp))
                        .background(if (pinned) DialogBlue.copy(alpha = 0.14f) else DialogInnerSurface)
                        .border(1.dp, if (pinned) DialogBlue.copy(alpha = 0.65f) else DialogBorder.copy(alpha = 0.5f), RoundedCornerShape(13.dp))
                        .clickable {
                            autoStore.setPinnedUri(if (pinned) null else candidate.uri)
                            autoPinned = autoStore.pinnedUri()
                        }
                        .padding(horizontal = 12.dp, vertical = 9.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(Modifier.weight(1f)) {
                        Text(
                            com.tipstopnetwork.app.auto.PatternihaList.displayName(candidate.uri),
                            color = UacColors.TextPrimary, fontSize = 12.5.sp, fontWeight = FontWeight.Medium,
                            fontFamily = localizedFont, maxLines = 1, overflow = TextOverflow.Ellipsis,
                        )
                        Text(
                            "${candidate.address} · ${candidate.variant.name}" + if (candidate.cleanIp) " · Clean IP" else "",
                            color = UacColors.TextSecondary, fontSize = 10.5.sp, maxLines = 1, overflow = TextOverflow.Ellipsis,
                        )
                    }
                    if (pinned) {
                        Icon(Icons.Outlined.Check, null, tint = DialogBlue, modifier = Modifier.size(19.dp))
                    }
                }
            }
        }
        Spacer(Modifier.height(7.dp))
        TextButton(
            onClick = onManage,
            modifier = Modifier
                .align(Alignment.End)
                .keyboardFocusRing(),
        ) {
            Icon(Icons.Outlined.Tune, null, tint = DialogBlue, modifier = Modifier.size(17.dp))
            Spacer(Modifier.size(6.dp))
            Text(
                homeText("Manage configurations", "مدیریت کانفیگ‌ها"),
                color = DialogBlue,
                fontSize = 11.sp,
                fontFamily = localizedFont,
            )
        }
    }
}

@Composable
internal fun HomeTorCountryDialog(
    visible: Boolean,
    selectedCode: String,
    connected: Boolean,
    onSelect: (String) -> Unit,
    onManage: () -> Unit,
    onDismissRequest: () -> Unit,
) {
    val isPersian = LocalHomePersian.current
    val localizedFont = homeLocalizedFont()
    val nameLocale = if (isPersian) Locale("fa") else Locale.ENGLISH
    val current = TorExitCountry.normalize(selectedCode)
    val codes = remember(current) {
        val recommended = TorExitCountry.RECOMMENDED
        val extra = current.takeIf { it.isNotEmpty() && it !in recommended }
        listOf(TorExitCountry.AUTOMATIC) + recommended + listOfNotNull(extra)
    }
    val firstRowFocus = remember { FocusRequester() }
    AnimatedHomeMetricDialog(
        visible = visible,
        title = homeText("Select country", "انتخاب کشور"),
        subtitle = if (isPersian) {
            "${codes.size} کشور • برای انتخاب ضربه بزن"
        } else {
            "${codes.size} available • tap to select"
        },
        icon = Icons.Outlined.Public,
        onDismissRequest = onDismissRequest,
        expanded = true,
        panelModifier = Modifier.fillMaxWidth().fillMaxHeight(0.72f),
        initialFocus = firstRowFocus,
    ) {
        LazyColumn(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .background(DialogInnerSurface, RoundedCornerShape(16.dp))
                .border(1.dp, DialogBorder.copy(alpha = 0.55f), RoundedCornerShape(16.dp)),
            contentPadding = androidx.compose.foundation.layout.PaddingValues(8.dp),
            verticalArrangement = Arrangement.spacedBy(7.dp),
        ) {
            itemsIndexed(codes, key = { _, code -> code.ifEmpty { "auto" } }) { index, code ->
                val selected = code == current
                HomeTorCountryDialogRow(
                    code = code,
                    nameLocale = nameLocale,
                    selected = selected,
                    connected = connected && selected,
                    onClick = { onSelect(code) },
                    modifier = if (index == 0) Modifier.focusRequester(firstRowFocus) else Modifier,
                )
            }
        }
        Spacer(Modifier.height(7.dp))
        TextButton(
            onClick = onManage,
            modifier = Modifier
                .align(Alignment.End)
                .keyboardFocusRing(),
        ) {
            Icon(Icons.Outlined.Tune, null, tint = DialogBlue, modifier = Modifier.size(17.dp))
            Spacer(Modifier.size(6.dp))
            Text(
                homeText("Manage countries", "مدیریت کشورها"),
                color = DialogBlue,
                fontSize = 11.sp,
                fontFamily = localizedFont,
            )
        }
    }
}

@Composable
internal fun HomeGephCountryDialog(
    visible: Boolean,
    countries: List<GephExits.Country>,
    selectedCode: String,
    connected: Boolean,
    level: com.tipstopnetwork.app.engine.geph.GephLevel,
    onSelect: (String) -> Unit,
    onManage: () -> Unit,
    onDismissRequest: () -> Unit,
) {
    val isPersian = LocalHomePersian.current
    val localizedFont = homeLocalizedFont()
    val nameLocale = if (isPersian) Locale("fa") else Locale.ENGLISH
    val current = selectedCode.trim().uppercase()
    var plusTappedCode by remember { mutableStateOf("") }
    val firstRowFocus = remember { FocusRequester() }
    AnimatedHomeMetricDialog(
        visible = visible,
        title = homeText("Select country", "انتخاب کشور"),
        subtitle = if (isPersian) {
            "${countries.size + 1} کشور • برای انتخاب ضربه بزن • از اتصال بعدی اعمال می‌شود"
        } else {
            "${countries.size + 1} available • tap to select • applies on next connection"
        },
        icon = Icons.Outlined.Public,
        onDismissRequest = onDismissRequest,
        expanded = true,
        panelModifier = Modifier.fillMaxWidth().fillMaxHeight(0.72f),
        initialFocus = firstRowFocus,
    ) {
        LazyColumn(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .background(DialogInnerSurface, RoundedCornerShape(16.dp))
                .border(1.dp, DialogBorder.copy(alpha = 0.55f), RoundedCornerShape(16.dp)),
            contentPadding = androidx.compose.foundation.layout.PaddingValues(8.dp),
            verticalArrangement = Arrangement.spacedBy(7.dp),
        ) {
            item(key = "auto") {
                HomeGephCountryDialogRow(
                    code = "",
                    cities = "",
                    loadPercent = null,
                    nameLocale = nameLocale,
                    selected = current.isEmpty(),
                    connected = connected && current.isEmpty(),
                    onClick = { onSelect("") },
                    modifier = Modifier.focusRequester(firstRowFocus),
                )
            }
            itemsIndexed(countries, key = { _, country -> country.code }) { _, country ->
                HomeGephCountryDialogRow(
                    code = country.code,
                    cities = country.cities.joinToString(),
                    loadPercent = (country.lightestLoad * 100).toInt(),
                    nameLocale = nameLocale,
                    selected = country.code == current,
                    connected = connected && country.code == current,
                    plusOnly = !country.usable(level),
                    onClick = {
                        if (country.usable(level)) {
                            plusTappedCode = ""
                            onSelect(country.code)
                        } else {
                            plusTappedCode = country.code
                        }
                    },
                )
            }
            if (plusTappedCode.isNotEmpty()) {
                item(key = "plus-tapped") {
                    Text(
                        homeText(
                            "$plusTappedCode is a Plus exit — Geph does not let a free account connect to it, so it cannot be selected.",
                            "$plusTappedCode خروجی Plus است — Geph اجازه نمی‌دهد حساب رایگان به آن وصل شود، برای همین قابل انتخاب نیست.",
                        ),
                        color = UacColors.DisconnectingAmber,
                        fontSize = 11.5.sp,
                        fontFamily = localizedFont,
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
                    )
                }
            }
            if (countries.any { !it.usable(level) }) {
                item(key = "plus-note") {
                    Text(
                        homeText(
                            "Plus countries are shown for transparency — Geph itself does not let a free account connect to them.",
                            "کشورهای Plus برای شفافیت نمایش داده می‌شوند — خودِ Geph اجازه اتصال حساب رایگان به آن‌ها را نمی‌دهد.",
                        ),
                        color = UacColors.TextSecondary,
                        fontSize = 11.sp,
                        fontFamily = localizedFont,
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
                    )
                }
            }
            if (countries.isEmpty()) {
                item(key = "empty") {
                    Text(
                        homeText(
                            "No exit list yet — open Geph settings and tap Refresh.",
                            "هنوز فهرست خروجی نیست — تنظیمات Geph را باز کنید و «به‌روزرسانی» را بزنید.",
                        ),
                        color = UacColors.TextSecondary,
                        fontSize = 11.sp,
                        fontFamily = localizedFont,
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
                    )
                }
            }
        }
        Spacer(Modifier.height(7.dp))
        TextButton(
            onClick = onManage,
            modifier = Modifier
                .align(Alignment.End)
                .keyboardFocusRing(),
        ) {
            Icon(Icons.Outlined.Tune, null, tint = DialogBlue, modifier = Modifier.size(17.dp))
            Spacer(Modifier.size(6.dp))
            Text(
                homeText("Geph settings", "تنظیمات Geph"),
                color = DialogBlue,
                fontSize = 11.sp,
                fontFamily = localizedFont,
            )
        }
    }
}

@Composable
private fun HomeGephCountryDialogRow(
    code: String,
    cities: String,
    loadPercent: Int?,
    nameLocale: Locale,
    selected: Boolean,
    connected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    plusOnly: Boolean = false,
) {
    val isPersian = LocalHomePersian.current
    val localizedFont = homeLocalizedFont()
    val automatic = code.isEmpty()
    val title = if (automatic) {
        homeText("Automatic", "خودکار")
    } else {
        TorExitCountry.displayName(code, nameLocale)
    }
    val subtitle = if (automatic) {
        homeText("Geph picks the fastest exit", "سریع‌ترین خروجی را Geph انتخاب می‌کند")
    } else {
        val parts = buildList {
            add("GEPH EXIT • ${code.uppercase(Locale.US)}")
            if (cities.isNotBlank()) add(cities)
            if (loadPercent != null) add("$loadPercent% " + homeText("load", "بار سرور"))
            if (plusOnly) add("PLUS")
        }
        parts.joinToString(" • ")
    }
    val accent = if (connected) UacColors.ConnectedGreen else DialogBlue
    val highlighted = selected || connected
    val shape = RoundedCornerShape(14.dp)
    val country = if (automatic) null else CountryMetadata.resolve(code, null)
    val (interaction, remoteFocused) = rememberRemoteRowFocus()
    Row(
        modifier = modifier
            .fillMaxWidth()
            .background(
                when {
                    remoteFocused -> UacColors.DisconnectedBlue.copy(alpha = 0.18f)
                    highlighted -> accent.copy(alpha = 0.085f)
                    else -> UacColors.Surface.copy(alpha = 0.66f)
                },
                shape,
            )
            .border(
                width = if (remoteFocused) 2.dp else 1.dp,
                color = when {
                    remoteFocused -> UacColors.DisconnectedBlue
                    highlighted -> accent.copy(alpha = 0.36f)
                    else -> DialogBorder.copy(alpha = 0.38f)
                },
                shape,
            )
            .semantics {
                this.selected = selected
                role = Role.RadioButton
            }
            .clickable(
                interactionSource = interaction,
                indication = LocalIndication.current,
                onClick = onClick,
            )
            .padding(horizontal = 11.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        HomeTorCountryBadge(country, highlighted && !plusOnly)
        Spacer(Modifier.size(10.dp))
        Column(Modifier.weight(1f)) {
            Text(
                title,
                color = UacColors.TextPrimary,
                fontSize = 13.5.sp,
                fontWeight = FontWeight.Medium,
                fontFamily = localizedFont,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Spacer(Modifier.height(3.dp))
            Text(
                subtitle,
                color = UacColors.TextSecondary,
                fontSize = 9.5.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (selected) {
                Spacer(Modifier.height(2.dp))
                Text(
                    when {
                        connected -> if (isPersian) "وصل است" else "Connected"
                        else -> if (isPersian) "برای اتصال بعدی انتخاب شده" else "Selected for next connection"
                    },
                    color = accent,
                    fontSize = 8.5.sp,
                    fontWeight = FontWeight.Medium,
                    fontFamily = localizedFont,
                )
            }
        }
        if (selected) {
            Spacer(Modifier.size(8.dp))
            Box(
                modifier = Modifier.size(27.dp).background(accent.copy(alpha = 0.13f), CircleShape),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    Icons.Outlined.Check,
                    homeText("Selected", "انتخاب‌شده"),
                    tint = accent,
                    modifier = Modifier.size(17.dp),
                )
            }
        }
    }
}

@Composable
internal fun HomePowCountryDialog(
    visible: Boolean,
    selectedCode: String,
    connected: Boolean,
    onSelect: (String) -> Unit,
    onManage: (() -> Unit)?,
    onDismissRequest: () -> Unit,
    direct: Boolean = false,
) {
    val isPersian = LocalHomePersian.current
    val localizedFont = homeLocalizedFont()
    val nameLocale = if (isPersian) Locale("fa") else Locale.ENGLISH
    val current = PowRegions.normalize(selectedCode)
    val codes = remember(current, direct) {
        val available = if (direct) PowRegions.options(emptyList()) else PowRegions.RECOMMENDED
        val extra = current.takeIf { it.isNotEmpty() && it !in available }
        listOf(PowRegions.AUTOMATIC) + available + listOfNotNull(extra)
    }
    val firstRowFocus = remember { FocusRequester() }
    AnimatedHomeMetricDialog(
        visible = visible,
        title = homeText("Select country", "انتخاب کشور"),
        subtitle = if (isPersian) {
            "${codes.size} کشور • برای انتخاب ضربه بزن"
        } else {
            "${codes.size} available • tap to select"
        },
        icon = Icons.Outlined.Public,
        onDismissRequest = onDismissRequest,
        expanded = true,
        panelModifier = Modifier.fillMaxWidth().fillMaxHeight(0.72f),
        initialFocus = firstRowFocus,
    ) {
        LazyColumn(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .background(DialogInnerSurface, RoundedCornerShape(16.dp))
                .border(1.dp, DialogBorder.copy(alpha = 0.55f), RoundedCornerShape(16.dp)),
            contentPadding = androidx.compose.foundation.layout.PaddingValues(8.dp),
            verticalArrangement = Arrangement.spacedBy(7.dp),
        ) {
            itemsIndexed(codes, key = { _, code -> code.ifEmpty { "auto" } }) { index, code ->
                val selected = code == current
                HomePowCountryDialogRow(
                    code = code,
                    nameLocale = nameLocale,
                    selected = selected,
                    connected = connected && selected,
                    direct = direct,
                    onClick = { onSelect(code) },
                    modifier = if (index == 0) Modifier.focusRequester(firstRowFocus) else Modifier,
                )
            }
        }
        if (onManage != null) {
            Spacer(Modifier.height(7.dp))
            TextButton(
                onClick = onManage,
                modifier = Modifier
                    .align(Alignment.End)
                    .keyboardFocusRing(),
            ) {
                Icon(Icons.Outlined.Tune, null, tint = DialogBlue, modifier = Modifier.size(17.dp))
                Spacer(Modifier.size(6.dp))
                Text(
                    homeText("Manage countries", "مدیریت کشورها"),
                    color = DialogBlue,
                    fontSize = 11.sp,
                    fontFamily = localizedFont,
                )
            }
        }
    }
}

@Composable
private fun HomePowCountryDialogRow(
    code: String,
    nameLocale: Locale,
    selected: Boolean,
    connected: Boolean,
    direct: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val isPersian = LocalHomePersian.current
    val localizedFont = homeLocalizedFont()
    val automatic = code.isEmpty()
    val title = if (automatic) {
        homeText("Automatic", "خودکار")
    } else {
        PowRegions.name(code, nameLocale)
    }
    val iso = code.uppercase(Locale.US)
    val subtitle = when {
        direct && automatic -> homeText("Direct Boost exit", "خروجی شتاب دایرکت")
        direct -> homeText("Psiphon exit · $iso", "خروجی سایفون · $iso")
        automatic -> homeText("Psiphon picks the best exit", "خروجی را Psiphon انتخاب می‌کند")
        else -> homeText("UAC PoW EXIT • $iso", "خروجی UAC PoW • $iso")
    }
    val accent = if (connected) UacColors.ConnectedGreen else DialogBlue
    val highlighted = selected || connected
    val shape = RoundedCornerShape(14.dp)
    val country = if (automatic) null else CountryMetadata.resolve(code, null)
    val (interaction, remoteFocused) = rememberRemoteRowFocus()
    Row(
        modifier = modifier
            .fillMaxWidth()
            .background(
                when {
                    remoteFocused -> UacColors.DisconnectedBlue.copy(alpha = 0.18f)
                    highlighted -> accent.copy(alpha = 0.085f)
                    else -> UacColors.Surface.copy(alpha = 0.66f)
                },
                shape,
            )
            .border(
                width = if (remoteFocused) 2.dp else 1.dp,
                color = when {
                    remoteFocused -> UacColors.DisconnectedBlue
                    highlighted -> accent.copy(alpha = 0.36f)
                    else -> DialogBorder.copy(alpha = 0.38f)
                },
                shape,
            )
            .semantics {
                this.selected = selected
                role = Role.RadioButton
            }
            .clickable(
                interactionSource = interaction,
                indication = LocalIndication.current,
                onClick = onClick,
            )
            .padding(horizontal = 11.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        HomeTorCountryBadge(country, highlighted)
        Spacer(Modifier.size(10.dp))
        Column(Modifier.weight(1f)) {
            Text(
                title,
                color = UacColors.TextPrimary,
                fontSize = 13.5.sp,
                fontWeight = FontWeight.Medium,
                fontFamily = localizedFont,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Spacer(Modifier.height(3.dp))
            Text(
                subtitle,
                color = UacColors.TextSecondary,
                fontSize = 9.5.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (selected) {
                Spacer(Modifier.height(2.dp))
                Text(
                    when {
                        connected -> if (isPersian) "وصل است" else "Connected"
                        else -> if (isPersian) "برای اتصال بعدی انتخاب شده" else "Selected for next connection"
                    },
                    color = accent,
                    fontSize = 8.5.sp,
                    fontWeight = FontWeight.Medium,
                    fontFamily = localizedFont,
                )
            }
        }
        if (selected) {
            Spacer(Modifier.size(8.dp))
            Box(
                modifier = Modifier.size(27.dp).background(accent.copy(alpha = 0.13f), CircleShape),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    Icons.Outlined.Check,
                    homeText("Selected", "انتخاب‌شده"),
                    tint = accent,
                    modifier = Modifier.size(17.dp),
                )
            }
        }
    }
}

@Composable
private fun HomeTorCountryDialogRow(
    code: String,
    nameLocale: Locale,
    selected: Boolean,
    connected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val isPersian = LocalHomePersian.current
    val localizedFont = homeLocalizedFont()
    val automatic = code.isEmpty()
    val title = if (automatic) {
        homeText("Automatic", "خودکار")
    } else {
        TorExitCountry.displayName(code, nameLocale)
    }
    val subtitle = if (automatic) {
        homeText("Tor picks the best exit", "خروجی را Tor انتخاب می‌کند")
    } else {
        val iso = code.uppercase(Locale.US)
        homeText("TOR EXIT • $iso", "خروجی Tor • $iso")
    }
    val accent = if (connected) UacColors.ConnectedGreen else DialogBlue
    val highlighted = selected || connected
    val shape = RoundedCornerShape(14.dp)
    val country = if (automatic) null else CountryMetadata.resolve(code, null)
    val (interaction, remoteFocused) = rememberRemoteRowFocus()
    Row(
        modifier = modifier
            .fillMaxWidth()
            .background(
                when {
                    remoteFocused -> UacColors.DisconnectedBlue.copy(alpha = 0.18f)
                    highlighted -> accent.copy(alpha = 0.085f)
                    else -> UacColors.Surface.copy(alpha = 0.66f)
                },
                shape,
            )
            .border(
                width = if (remoteFocused) 2.dp else 1.dp,
                color = when {
                    remoteFocused -> UacColors.DisconnectedBlue
                    highlighted -> accent.copy(alpha = 0.36f)
                    else -> DialogBorder.copy(alpha = 0.38f)
                },
                shape,
            )
            .semantics {
                this.selected = selected
                role = Role.RadioButton
            }
            .clickable(
                interactionSource = interaction,
                indication = LocalIndication.current,
                onClick = onClick,
            )
            .padding(horizontal = 11.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        HomeTorCountryBadge(country, highlighted)
        Spacer(Modifier.size(10.dp))
        Column(Modifier.weight(1f)) {
            Text(
                title,
                color = UacColors.TextPrimary,
                fontSize = 13.5.sp,
                fontWeight = FontWeight.Medium,
                fontFamily = localizedFont,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Spacer(Modifier.height(3.dp))
            Text(
                subtitle,
                color = UacColors.TextSecondary,
                fontSize = 9.5.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (selected) {
                Spacer(Modifier.height(2.dp))
                Text(
                    when {
                        connected -> if (isPersian) "وصل است" else "Connected"
                        else -> if (isPersian) "برای اتصال بعدی انتخاب شده" else "Selected for next connection"
                    },
                    color = accent,
                    fontSize = 8.5.sp,
                    fontWeight = FontWeight.Medium,
                    fontFamily = localizedFont,
                )
            }
        }
        if (selected) {
            Spacer(Modifier.size(8.dp))
            Box(
                modifier = Modifier.size(27.dp).background(accent.copy(alpha = 0.13f), CircleShape),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    Icons.Outlined.Check,
                    homeText("Selected", "انتخاب‌شده"),
                    tint = accent,
                    modifier = Modifier.size(17.dp),
                )
            }
        }
    }
}

@Composable
private fun HomeTorCountryBadge(country: CountryMetadata?, emphasized: Boolean) {
    val color = DialogBlue
    Box(
        modifier = Modifier
            .size(38.dp)
            .background(color.copy(alpha = if (emphasized) 0.18f else 0.10f), RoundedCornerShape(12.dp))
            .border(1.dp, color.copy(alpha = 0.25f), RoundedCornerShape(12.dp)),
        contentAlignment = Alignment.Center,
    ) {
        if (country?.isKnown == true) {
            CountryFlagIcon(country, size = 27.dp)
        } else {
            Icon(Icons.Outlined.Public, contentDescription = null, tint = color, modifier = Modifier.size(20.dp))
        }
    }
}

/**
 * Country code of an Auto candidate URI, resolved through the shared
 * profile-country machinery: the [ProfileCountryRepository] resolution for
 * the profile/endpoint built from the URI, falling back to the country
 * metadata embedded in the link itself. Null when there is no resolution.
 */
private fun autoCandidateCountryCode(context: Context, uri: String): String? {
    val profile = runCatching { ProfileUriParser.parse(uri) }.getOrNull() ?: return null
    val direct = runCatching { DirectCompatProfileParser.parse(profile) }.getOrNull() ?: return null
    val endpoint = ProfileEndpoint(direct.address, direct.port)
    val resolved = runCatching {
        ProfileCountryRepository.get(context).resolutionFor(profile, endpoint)
    }.getOrNull()
    return resolved?.country?.countryCode ?: profile.country.countryCode
}

@Composable
private fun AutoCountryLockChip(
    label: String,
    country: CountryMetadata?,
    selected: Boolean,
    onClick: () -> Unit,
) {
    val localizedFont = homeLocalizedFont()
    val shape = RoundedCornerShape(50)
    Row(
        Modifier
            .clip(shape)
            .background(if (selected) DialogBlue.copy(alpha = 0.18f) else DialogInnerSurface, shape)
            .border(
                1.dp,
                if (selected) DialogBlue.copy(alpha = 0.7f) else DialogBorder.copy(alpha = 0.5f),
                shape,
            )
            .clickable(onClick = onClick)
            .padding(horizontal = 9.dp, vertical = 5.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (country != null) {
            CountryFlagIcon(country, size = 15.dp)
            Spacer(Modifier.size(5.dp))
        }
        Text(
            label,
            color = if (selected) DialogBlue else UacColors.TextPrimary,
            fontSize = 11.sp,
            fontWeight = FontWeight.Medium,
            fontFamily = localizedFont,
        )
    }
}

@Composable
private fun HomeConfigDialogRow(
    profile: ProxyProfile,
    selected: Boolean,
    active: Boolean,
    latencyMs: Long?,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val isPersian = LocalHomePersian.current
    val localizedFont = homeLocalizedFont()
    val accent = if (active) UacColors.ConnectedGreen else DialogBlue
    val shape = RoundedCornerShape(14.dp)
    val highlighted = selected || active
    val (interaction, remoteFocused) = rememberRemoteRowFocus()
    Row(
        modifier = modifier
            .fillMaxWidth()
            .background(
                when {
                    remoteFocused -> UacColors.DisconnectedBlue.copy(alpha = 0.18f)
                    highlighted -> accent.copy(alpha = 0.085f)
                    else -> UacColors.Surface.copy(alpha = 0.66f)
                },
                shape,
            )
            .border(
                width = if (remoteFocused) 2.dp else 1.dp,
                color = when {
                    remoteFocused -> UacColors.DisconnectedBlue
                    highlighted -> accent.copy(alpha = 0.36f)
                    else -> DialogBorder.copy(alpha = 0.38f)
                },
                shape,
            )
            .semantics {
                this.selected = selected
                role = Role.RadioButton
            }
            .clickable(
                interactionSource = interaction,
                indication = LocalIndication.current,
                onClick = onClick,
            )
            .padding(horizontal = 11.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        HomeConfigProtocolBadge(profile, selected || active)
        Spacer(Modifier.size(10.dp))
        Column(Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    profile.name,
                    color = UacColors.TextPrimary,
                    fontSize = 13.5.sp,
                    fontWeight = FontWeight.Medium,
                    fontFamily = localizedFont,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false),
                )
                if (profile.isBuiltIn) {
                    Spacer(Modifier.size(5.dp))
                    Icon(Icons.Outlined.Lock, null, tint = UacColors.TextSecondary, modifier = Modifier.size(12.dp))
                }
            }
            Spacer(Modifier.height(3.dp))
            Text(
                "${profile.protocol.name} • ${profile.network.uppercase()} / ${profile.security.uppercase()}",
                color = UacColors.TextSecondary,
                fontSize = 9.5.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (active || selected || latencyMs != null) {
                Spacer(Modifier.height(2.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        when {
                active -> if (isPersian) "وصل است" else "Connected"
                selected -> if (isPersian) "برای اتصال بعدی انتخاب شده" else "Selected for next connection"
                            else -> ""
                        },
                        color = accent,
                        fontSize = 8.5.sp,
                        fontWeight = FontWeight.Medium,
                        fontFamily = localizedFont,
                    )
                    Spacer(Modifier.weight(1f))
                    latencyMs?.let {
                        Text("$it ms", color = UacColors.ConnectedGreen, fontSize = 9.sp, fontWeight = FontWeight.SemiBold)
                    }
                }
            }
        }
        if (selected) {
            Spacer(Modifier.size(8.dp))
            Box(
                modifier = Modifier.size(27.dp).background(accent.copy(alpha = 0.13f), CircleShape),
                contentAlignment = Alignment.Center,
            ) {
            Icon(
                Icons.Outlined.Check,
                homeText("Selected", "انتخاب‌شده"),
                tint = accent,
                modifier = Modifier.size(17.dp),
            )
            }
        }
    }
}

@Composable
private fun HomeConfigProtocolBadge(profile: ProxyProfile, emphasized: Boolean) {
    val color = when (profile.protocol) {
        ProxyProtocol.VLESS -> Color(0xFF8D7CFF)
        ProxyProtocol.VMESS -> Color(0xFFFFB454)
        ProxyProtocol.TROJAN -> DialogBlue
    }
    Box(
        modifier = Modifier
            .size(38.dp)
            .background(color.copy(alpha = if (emphasized) 0.18f else 0.10f), RoundedCornerShape(12.dp))
            .border(1.dp, color.copy(alpha = 0.25f), RoundedCornerShape(12.dp)),
        contentAlignment = Alignment.Center,
    ) {
        if (profile.country.isKnown) {
            CountryFlagIcon(profile.country, size = 27.dp)
        } else {
            Text(
                when (profile.protocol) {
                    ProxyProtocol.VLESS -> "V"
                    ProxyProtocol.VMESS -> "M"
                    ProxyProtocol.TROJAN -> "T"
                },
                color = color,
                fontSize = 13.sp,
                fontWeight = FontWeight.Bold,
            )
        }
    }
}

@Composable
internal fun AnimatedHomeMetricDialog(
    visible: Boolean,
    title: String,
    subtitle: String,
    icon: ImageVector,
    onDismissRequest: () -> Unit,
    expanded: Boolean = false,
    panelModifier: Modifier = Modifier.fillMaxWidth(),
    initialFocus: FocusRequester? = null,
    content: @Composable ColumnScope.() -> Unit,
) {
    val localizedFont = homeLocalizedFont()
    var mounted by remember { mutableStateOf(visible) }
    var panelVisible by remember { mutableStateOf(false) }
    LaunchedEffect(visible) {
        if (visible) {
            mounted = true
            delay(16L)
            panelVisible = true
        } else if (mounted) {
            panelVisible = false
            delay(DIALOG_EXIT_MS.toLong())
            if (!visible) mounted = false
        }
    }
    if (!mounted) return

    Dialog(
        onDismissRequest = onDismissRequest,
        properties = DialogProperties(
            dismissOnBackPress = true,
            dismissOnClickOutside = true,
            usePlatformDefaultWidth = false,
        ),
    ) {
        val scrimAlpha by animateFloatAsState(
            targetValue = if (panelVisible) 0.74f else 0f,
            animationSpec = tween(if (panelVisible) 180 else DIALOG_EXIT_MS),
            label = "home-metric-scrim",
        )
        LaunchedEffect(panelVisible, initialFocus) {
            if (!panelVisible || initialFocus == null) return@LaunchedEffect
            delay(80)
            runCatching { initialFocus.requestFocus() }
        }
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(Color.Black.copy(alpha = scrimAlpha))
                .pointerInput(onDismissRequest) {
                    detectTapGestures { onDismissRequest() }
                }
                .padding(horizontal = 20.dp, vertical = 28.dp),
            contentAlignment = Alignment.Center,
        ) {
            AnimatedVisibility(
                visible = panelVisible,
                enter = fadeIn(tween(190)) +
                    scaleIn(tween(230, easing = FastOutSlowInEasing), initialScale = 0.96f) +
                    slideInVertically(tween(230, easing = FastOutSlowInEasing)) { it / 18 },
                exit = fadeOut(tween(DIALOG_EXIT_MS)) +
                    scaleOut(tween(DIALOG_EXIT_MS), targetScale = 0.975f) +
                    slideOutVertically(tween(DIALOG_EXIT_MS)) { it / 28 },
            ) {
                Surface(
                    modifier = panelModifier.widthIn(max = 420.dp),
                    shape = RoundedCornerShape(24.dp),
                    color = DialogSurface,
                    border = BorderStroke(1.dp, DialogBorder),
                    shadowElevation = 18.dp,
                ) {
                    Column(
                        modifier = (if (expanded) Modifier.fillMaxSize() else Modifier.fillMaxWidth())
                            .padding(18.dp),
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Box(
                                modifier = Modifier
                                    .size(38.dp)
                                    .background(DialogBlue.copy(alpha = 0.13f), CircleShape),
                                contentAlignment = Alignment.Center,
                            ) {
                                Icon(icon, null, tint = DialogBlue, modifier = Modifier.size(21.dp))
                            }
                            Spacer(Modifier.size(11.dp))
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    title,
                                    color = UacColors.TextPrimary,
                                    fontSize = 18.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    fontFamily = localizedFont,
                                )
                                Text(
                                    subtitle,
                                    color = UacColors.TextSecondary,
                                    fontSize = 10.5.sp,
                                    fontFamily = localizedFont,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                            RemoteIconButton(onClick = onDismissRequest, modifier = Modifier.size(36.dp)) {
                                Icon(
                                    Icons.Rounded.Close,
                                    homeText("Close", "بستن"),
                                    tint = UacColors.TextSecondary,
                                    modifier = Modifier.size(20.dp),
                                )
                            }
                        }
                        Spacer(Modifier.height(14.dp))
                        content()
                    }
                }
            }
        }
    }
}

@Composable
private fun MetricDetailRow(label: String, value: String) {
    val localizedFont = homeLocalizedFont()
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 38.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            label,
            color = UacColors.TextSecondary,
            fontSize = 11.sp,
            fontFamily = localizedFont,
            modifier = Modifier.weight(0.38f),
        )
        Text(
            text = value,
            color = UacColors.TextPrimary,
            fontSize = 11.5.sp,
            fontWeight = FontWeight.Medium,
            fontFamily = localizedFont,
            modifier = Modifier.weight(0.62f),
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
private fun HomeDialogLogRow(entry: AppLogEntry) {
    val levelColor = when (entry.level) {
        LogLevel.DEBUG -> Color(0xFF8295AA)
        LogLevel.INFO -> DialogBlue
        LogLevel.SUCCESS -> Color(0xFF25E49A)
        LogLevel.WARNING -> Color(0xFFFFC857)
        LogLevel.ERROR -> Color(0xFFFF6574)
    }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .background(Color.White.copy(alpha = 0.025f), RoundedCornerShape(9.dp))
            .padding(horizontal = 8.dp, vertical = 6.dp),
        verticalAlignment = Alignment.Top,
    ) {
        Box(
            Modifier
                .padding(top = 4.dp)
                .size(5.dp)
                .background(levelColor, CircleShape),
        )
        Spacer(Modifier.size(7.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = "${entry.timestamp}  ${entry.source.label}  ${entry.level.label}",
                color = levelColor,
                fontFamily = FontFamily.Monospace,
                fontSize = 8.5.sp,
                fontWeight = FontWeight.SemiBold,
            )
            Text(
                text = entry.message,
                color = UacColors.TextPrimary,
                fontFamily = FontFamily.Monospace,
                fontSize = 10.sp,
                lineHeight = 14.sp,
            )
        }
    }
}

private fun Long?.asMillis(): String = this?.let { "$it ms" } ?: "—"

private fun formatTime(timestampMs: Long): String =
    DateFormat.getTimeInstance(DateFormat.SHORT).format(Date(timestampMs))

private fun latencyQualityForDialog(latencyMs: Long?, isPersian: Boolean): String = when {
    latencyMs == null -> if (isPersian) "هنوز نتیجه موفقی ثبت نشده" else "No successful sample yet"
    latencyMs <= 120L -> if (isPersian) "عالی" else "Excellent"
    latencyMs <= 250L -> if (isPersian) "خوب" else "Good"
    latencyMs <= 500L -> if (isPersian) "متوسط" else "Fair"
    else -> if (isPersian) "کند" else "Slow"
}

private fun latencyColorForDialog(latencyMs: Long?): Color = when {
    latencyMs == null -> UacColors.TextSecondary
    latencyMs <= 250L -> UacColors.ConnectedGreen
    latencyMs <= 500L -> Color(0xFFFFC857)
    else -> Color(0xFFFF7483)
}

private const val DIALOG_EXIT_MS = 170
