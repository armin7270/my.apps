package com.tipstopnetwork.app.ui

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.animation.SizeTransform
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.clickable
import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.material3.DrawerValue
import androidx.compose.material3.ModalNavigationDrawer
import androidx.compose.material3.rememberDrawerState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.zIndex
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import java.util.Locale
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.sp
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.material3.Text
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.ChevronRight
import androidx.compose.material.icons.outlined.Description
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material.icons.outlined.Speed
import androidx.compose.material.icons.outlined.KeyboardDoubleArrowDown
import androidx.compose.material.icons.outlined.PowerSettingsNew
import androidx.compose.material3.Icon
import com.tipstopnetwork.app.core.ConnectionState
import com.tipstopnetwork.app.core.VpnController
import com.tipstopnetwork.app.engine.EngineMode
import com.tipstopnetwork.app.engine.EngineModeStore
import com.tipstopnetwork.app.engine.auto.AutoModeStore
import com.tipstopnetwork.app.engine.auto.AutoRaceStore
import com.tipstopnetwork.app.engine.geph.GephAccount
import com.tipstopnetwork.app.engine.geph.GephExits
import com.tipstopnetwork.app.engine.geph.GephStore
import com.tipstopnetwork.app.engine.pow.PowEngineStore
import com.tipstopnetwork.app.engine.direct.DirectEngineStore
import com.tipstopnetwork.app.engine.pow.PowRegions
import com.tipstopnetwork.app.engine.tor.TorEngineStore
import com.tipstopnetwork.app.engine.tor.TorExitCountry
import com.tipstopnetwork.app.profiles.ProfileStore
import com.tipstopnetwork.app.profiles.ProfileLatencyCache
import com.tipstopnetwork.app.profiles.CountryMetadata
import com.tipstopnetwork.app.profiles.ProfileCountryRepository
import com.tipstopnetwork.app.profiles.ProfileEndpoint
import com.tipstopnetwork.app.profiles.ProxyProfile
import com.tipstopnetwork.app.settings.AdvancedSettingsStore
import com.tipstopnetwork.app.settings.BatterySettingsStore
import com.tipstopnetwork.app.ui.theme.UacColors
import com.tipstopnetwork.app.ui.theme.UacThemeState
import com.tipstopnetwork.app.ui.theme.TipsTopNetworkTheme
import com.tipstopnetwork.app.ui.theme.colorsFor
import com.tipstopnetwork.app.ui.theme.orDefault
import com.tipstopnetwork.app.update.AppRelease
import com.tipstopnetwork.app.update.AppUpdateManager
import com.tipstopnetwork.app.update.UpdateCheckResult
import com.tipstopnetwork.app.update.UpdateUiState
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import kotlinx.coroutines.launch
import kotlinx.coroutines.delay
import kotlin.math.abs

@Composable
fun MainScreen(
    state: ConnectionState,
    onConnect: () -> Unit,
    onDisconnect: () -> Unit,
    onSwitchProfile: () -> Unit,
    onMinimize: () -> Unit,
    onCloseApp: () -> Unit,
) {
    val context = LocalContext.current
    val profileStore = remember(context) { ProfileStore(context) }
    val profileLatencyCache = remember(context) { ProfileLatencyCache(context) }
    val countryRepository = remember(context) { ProfileCountryRepository.get(context) }
    val advancedSettings = remember(context) { AdvancedSettingsStore(context) }
    val batteryStore = remember(context) { BatterySettingsStore.get(context) }
    val batterySettings by batteryStore.settings.collectAsStateWithLifecycle()
    val engineModeStore = remember(context) { EngineModeStore.get(context) }
    val engineMode by engineModeStore.mode.collectAsStateWithLifecycle()
    val autoModeStore = remember(context) { AutoModeStore.get(context) }
    val autoEnabled by autoModeStore.enabled.collectAsStateWithLifecycle()
    val autoRace by AutoRaceStore.snapshot.collectAsStateWithLifecycle()
    val torEngineStore = remember(context) { TorEngineStore.get(context) }
    val torSettings by torEngineStore.settings.collectAsStateWithLifecycle()
    val powEngineStore = remember(context) { PowEngineStore.get(context) }
    val powSettings by powEngineStore.settings.collectAsStateWithLifecycle()
    val sniMakerController = remember(context.applicationContext) { SniMakerController(context) }
    val routeSpeedTestController = remember(context.applicationContext) { RouteSpeedTestController.get(context) }
    val updateManager = remember(context.applicationContext) { AppUpdateManager(context.applicationContext) }
    var selectedDestination by rememberSaveable { mutableStateOf(DrawerDestination.HOME) }
    // Where Back from PoW settings returns: Settings when opened from there, else the dashboard.
    var powSettingsBack by rememberSaveable { mutableStateOf(DrawerDestination.SETTINGS) }
    var torSettingsBack by rememberSaveable { mutableStateOf(DrawerDestination.SETTINGS) }
    var directSettingsBack by rememberSaveable { mutableStateOf(DrawerDestination.SETTINGS) }
    var gephSettingsBack by rememberSaveable { mutableStateOf(DrawerDestination.SETTINGS) }
    var panelSettingsBack by rememberSaveable { mutableStateOf(DrawerDestination.SETTINGS) }
    var sshSettingsBack by rememberSaveable { mutableStateOf(DrawerDestination.SETTINGS) }
    var xraySettingsBack by rememberSaveable { mutableStateOf(DrawerDestination.SETTINGS) }
    var autoSettingsBack by rememberSaveable { mutableStateOf(DrawerDestination.SETTINGS) }
    var connectFlowVisible by remember { mutableStateOf(false) }
    val languageStore = remember(context) { LanguageStore.get(context) }
    val selectedLanguage by languageStore.language.collectAsStateWithLifecycle()
    val settingsRevision by com.tipstopnetwork.app.settings.SettingsBackup.revision.collectAsStateWithLifecycle()
    val drawerState = rememberDrawerState(initialValue = DrawerValue.Closed)
    val drawerScope = rememberCoroutineScope()
    val homeRemoteFocus = remember { HomeRemoteFocus() }
    val drawerOpen = drawerState.currentValue == DrawerValue.Open ||
        drawerState.targetValue == DrawerValue.Open
    var drawerWidthPx by remember { mutableIntStateOf(0) }
    var homeMotionEnabled by remember { mutableStateOf(true) }
    var homeProfile by remember { mutableStateOf(profileStore.selectedProfile()) }
    var homeCountry by remember { mutableStateOf(homeProfile.country) }
    var homeConfigsVisible by remember { mutableStateOf(false) }
    var homeTorCountriesVisible by remember { mutableStateOf(false) }
    var homePowCountriesVisible by remember { mutableStateOf(false) }
    var homeGephCountriesVisible by remember { mutableStateOf(false) }
    // Direct's location/profile options used to sit behind an unlock gate that
    // was effectively invisible; they are simply available now.
    var directOptionsUnlocked by rememberSaveable { mutableStateOf(true) }
    var homeConfigsLibrary by remember { mutableStateOf(profileStore.snapshot()) }
    var homeConfigLatencies by remember { mutableStateOf<Map<String, Long>>(emptyMap()) }
    var updateState by remember { mutableStateOf<UpdateUiState>(UpdateUiState.Idle) }
    var updateDialogVisible by remember { mutableStateOf(false) }
    var backPromptVisible by remember { mutableStateOf(false) }
    var backPromptConnected by remember { mutableStateOf(false) }
    // Set when Home routes to Panel/SSH setup because connect was tapped
    // before that engine was configured; the page shows a hint banner.
    var panelSetupHint by remember { mutableStateOf(false) }
    var sshSetupHint by remember { mutableStateOf(false) }

    // Unconfigured Panel/SSH: open the setup page with a hint instead of
    // failing the connect with a raw service error. Auto mode is exempt —
    // its race already skips unconfigured engines. Service guards stay.
    // The same check (EngineSetupGuard) covers the rail-switch reconnect,
    // widget, QS tile, auto-connect and auto-reconnect paths; those post a
    // setup request that the effect below turns into navigation.
    val openSetup: (EngineMode) -> Unit = { mode ->
        when {
            mode.isPanel -> {
                panelSetupHint = true
                panelSettingsBack = DrawerDestination.HOME
                selectedDestination = DrawerDestination.PANEL_SETTINGS
            }
            mode.isSsh -> {
                sshSetupHint = true
                sshSettingsBack = DrawerDestination.HOME
                selectedDestination = DrawerDestination.SSH_SETTINGS
            }
            else -> Unit
        }
    }
    val guardedConnect: () -> Unit = {
        val unconfigured = com.tipstopnetwork.app.core.EngineSetupGuard
            .unconfiguredEngine(context, engineMode)
        if (unconfigured != null) openSetup(unconfigured) else onConnect()
    }
    LaunchedEffect(Unit) {
        com.tipstopnetwork.app.core.EngineSetupGuard.setupRequest.collect { mode ->
            if (mode != null) {
                openSetup(mode)
                com.tipstopnetwork.app.core.EngineSetupGuard.consumeSetupRequest()
            }
        }
    }

    suspend fun performUpdateCheck(manual: Boolean) {
        updateState = UpdateUiState.Checking
        updateState = try {
            when (val result = updateManager.checkForUpdate()) {
                UpdateCheckResult.Current -> UpdateUiState.UpToDate
                is UpdateCheckResult.Available -> {
                    // Auto-check respects «بعداً» snooze for this build;
                    // a manual «بررسی» always shows the dialog.
                    if (manual || !updateManager.isSnoozed(result.release)) {
                        updateDialogVisible = true
                    }
                    UpdateUiState.Available(result.release)
                }
            }
        } catch (error: Throwable) {
            UpdateUiState.Error(error.message ?: "Could not check GitHub Releases")
        }
    }

    DisposableEffect(sniMakerController) {
        onDispose {
            sniMakerController.close()
        }
    }
    LaunchedEffect(updateManager) {
        // Auto-check on start, throttled to once per 6 hours.
        if (updateManager.shouldAutoCheck()) {
            updateManager.markAutoChecked()
            performUpdateCheck(manual = false)
        }
    }
    val openDrawer: () -> Unit = { drawerScope.launch { drawerState.open() } }
    val closeDrawer: () -> Unit = { drawerScope.launch { drawerState.close() } }
    val checkForUpdates: () -> Unit = {
        if (updateState != UpdateUiState.Checking && updateState !is UpdateUiState.Downloading) {
            drawerScope.launch { performUpdateCheck(manual = true) }
        }
    }
    val beginUpdate: (AppRelease) -> Unit = { release ->
        if (updateState !is UpdateUiState.Downloading) {
            drawerScope.launch {
                updateDialogVisible = true
                updateState = UpdateUiState.Downloading(release, 0)
                updateState = try {
                    updateManager.downloadAndInstall(release) { progress ->
                        updateState = UpdateUiState.Downloading(release, progress)
                    }
                    UpdateUiState.Ready(
                        release,
                        "Download finished. If the installer did not open, tap the download notification to install.",
                    )
                } catch (error: Throwable) {
                    UpdateUiState.Error(error.message ?: "The update could not be downloaded", release)
                }
            }
        }
    }

    
    
    
    
    LaunchedEffect(drawerState, drawerWidthPx) {
        if (drawerWidthPx <= 0) return@LaunchedEffect
        var closedOffset = Float.NaN
        snapshotFlow {
            DrawerMotionSnapshot(
                offset = drawerState.currentOffset,
                currentValue = drawerState.currentValue,
                targetValue = drawerState.targetValue,
                animationRunning = drawerState.isAnimationRunning,
            )
        }.collect { snapshot ->
            if (!snapshot.offset.isFinite()) return@collect
            val semanticallyClosed =
                snapshot.currentValue == DrawerValue.Closed &&
                    snapshot.targetValue == DrawerValue.Closed &&
                    !snapshot.animationRunning
            if (closedOffset.isNaN() && semanticallyClosed) {
                closedOffset = snapshot.offset
            }
            val fullyClosed =
                semanticallyClosed &&
                    !closedOffset.isNaN() &&
                    abs(snapshot.offset - closedOffset) <= DRAWER_CLOSED_EPSILON_PX
            if (homeMotionEnabled != fullyClosed) homeMotionEnabled = fullyClosed
        }
    }

    LaunchedEffect(engineMode, selectedDestination) {
        if (!selectedDestination.visibleFor(engineMode)) {
            selectedDestination = when (selectedDestination) {
                DrawerDestination.ADVANCED_SETTINGS,
                DrawerDestination.POW_SETTINGS,
                DrawerDestination.TOR_SETTINGS,
                DrawerDestination.DIRECT_SETTINGS,
                DrawerDestination.GEPH_SETTINGS,
                DrawerDestination.PANEL_SETTINGS,
                DrawerDestination.SSH_SETTINGS,
                DrawerDestination.AUTO_SETTINGS -> DrawerDestination.SETTINGS
                else -> DrawerDestination.HOME
            }
        }
        if (!engineMode.isGeph) homeGephCountriesVisible = false
        if (engineMode.isXray) {
            homeTorCountriesVisible = false
            homePowCountriesVisible = false
        } else {
            homeConfigsVisible = false
            if (engineMode.isTor) homePowCountriesVisible = false else homeTorCountriesVisible = false
        }
    }
    BackHandler(enabled = drawerState.isOpen) { closeDrawer() }
    BackHandler(enabled = drawerState.isClosed && selectedDestination != DrawerDestination.HOME) {
        selectedDestination = if (
            selectedDestination == DrawerDestination.POW_SETTINGS
        ) {
            powSettingsBack
        } else if (selectedDestination == DrawerDestination.TOR_SETTINGS) {
            torSettingsBack
        } else if (selectedDestination == DrawerDestination.DIRECT_SETTINGS) {
            directSettingsBack
        } else if (selectedDestination == DrawerDestination.GEPH_SETTINGS) {
            gephSettingsBack
        } else if (selectedDestination == DrawerDestination.PANEL_SETTINGS) {
            panelSettingsBack
        } else if (selectedDestination == DrawerDestination.SSH_SETTINGS) {
            sshSettingsBack
        } else if (selectedDestination == DrawerDestination.AUTO_SETTINGS) {
            autoSettingsBack
        } else if (selectedDestination == DrawerDestination.ADVANCED_SETTINGS) {
            xraySettingsBack
        } else {
            DrawerDestination.HOME
        }
    }
    BackHandler(
        enabled = drawerState.isClosed &&
            selectedDestination == DrawerDestination.HOME &&
            !homeConfigsVisible &&
            !homeTorCountriesVisible &&
            !homePowCountriesVisible &&
            !homeGephCountriesVisible &&
            !updateDialogVisible,
    ) {
        val connected = state == ConnectionState.CONNECTED
        if (backPromptVisible && backPromptConnected == connected) {
            backPromptVisible = false
            if (connected) onMinimize() else onCloseApp()
        } else {
            backPromptConnected = connected
            backPromptVisible = true
        }
    }

    LaunchedEffect(backPromptVisible, backPromptConnected) {
        if (backPromptVisible) {
            delay(DOUBLE_BACK_WINDOW_MS)
            backPromptVisible = false
        }
    }

    LaunchedEffect(settingsRevision) {
        if (settingsRevision == 0) return@LaunchedEffect
        homeConfigsLibrary = profileStore.snapshot()
    }

    LaunchedEffect(selectedDestination, state, settingsRevision) {
        val nextProfile = if (state == ConnectionState.CONNECTED) {
            profileStore.activeProfile() ?: profileStore.selectedProfile()
        } else {
            profileStore.selectedProfile()
        }
        homeProfile = nextProfile
        homeCountry = nextProfile.country
        val settings = advancedSettings.snapshot().validated()
        val endpoint = if (state == ConnectionState.CONNECTED) {
            profileStore.activeEndpoint()
        } else {
            null
        } ?: ProfileEndpoint(settings.primaryAddress, settings.primaryPort)
        homeCountry = countryRepository.resolve(nextProfile, endpoint).country
    }

    LaunchedEffect(drawerState.currentValue, selectedDestination, engineMode) {
        if (drawerState.currentValue != DrawerValue.Closed) return@LaunchedEffect
        if (selectedDestination != DrawerDestination.HOME) return@LaunchedEffect
        if (!KeyboardNavigationState.value) return@LaunchedEffect
        val guide = HomeGuideStore.get(context)
        if (
            HomeGuide.step(
                engineSeen = guide.engineSeen(),
                countrySeen = guide.countrySeen(),
                torMode = engineMode.isTor || engineMode.isPow,
                drawerOpen = false,
            ) != null
        ) {
            return@LaunchedEffect
        }
        delay(80)
        runCatching { homeRemoteFocus.connect.requestFocus() }
    }

    ModalNavigationDrawer(
        drawerState = drawerState,
        gesturesEnabled = true,
        scrimColor = Color.Black.copy(alpha = 0.66f * UacColors.DrawerSurface.orDefault(Color.Black).alpha),
        drawerContent = {
            AppDrawer(
                selectedDestination = selectedDestination,
                selectedLanguage = selectedLanguage,
                drawerOpen = drawerOpen,
                onDestinationSelected = {
                    if (it == DrawerDestination.POW_SETTINGS && selectedDestination != DrawerDestination.POW_SETTINGS) {
                        powSettingsBack = if (selectedDestination == DrawerDestination.SETTINGS) DrawerDestination.SETTINGS else DrawerDestination.HOME
                    }
                    if (it == DrawerDestination.ADVANCED_SETTINGS && selectedDestination != DrawerDestination.ADVANCED_SETTINGS) {
                        xraySettingsBack = if (selectedDestination == DrawerDestination.SETTINGS) DrawerDestination.SETTINGS else DrawerDestination.HOME
                    }
                    if (it == DrawerDestination.TOR_SETTINGS && selectedDestination != DrawerDestination.TOR_SETTINGS) {
                        torSettingsBack = if (selectedDestination == DrawerDestination.SETTINGS) DrawerDestination.SETTINGS else DrawerDestination.HOME
                    }
                    if (it == DrawerDestination.DIRECT_SETTINGS && selectedDestination != DrawerDestination.DIRECT_SETTINGS) {
                        directSettingsBack = if (selectedDestination == DrawerDestination.SETTINGS) DrawerDestination.SETTINGS else DrawerDestination.HOME
                    }
                    if (it == DrawerDestination.GEPH_SETTINGS && selectedDestination != DrawerDestination.GEPH_SETTINGS) {
                        gephSettingsBack = if (selectedDestination == DrawerDestination.SETTINGS) DrawerDestination.SETTINGS else DrawerDestination.HOME
                    }
                    if (it == DrawerDestination.PANEL_SETTINGS && selectedDestination != DrawerDestination.PANEL_SETTINGS) {
                        panelSettingsBack = if (selectedDestination == DrawerDestination.SETTINGS) DrawerDestination.SETTINGS else DrawerDestination.HOME
                    }
                    if (it == DrawerDestination.SSH_SETTINGS && selectedDestination != DrawerDestination.SSH_SETTINGS) {
                        sshSettingsBack = if (selectedDestination == DrawerDestination.SETTINGS) DrawerDestination.SETTINGS else DrawerDestination.HOME
                    }
                    if (it == DrawerDestination.AUTO_SETTINGS && selectedDestination != DrawerDestination.AUTO_SETTINGS) {
                        autoSettingsBack = if (selectedDestination == DrawerDestination.SETTINGS) DrawerDestination.SETTINGS else DrawerDestination.HOME
                    }
                    selectedDestination = it
                    closeDrawer()
                },
                onLanguageSelected = { language ->
                    languageStore.set(language)
                },
                modifier = Modifier
                    .fillMaxHeight()
                    .fillMaxWidth(0.80f)
                    .widthIn(max = 340.dp)
                    .onSizeChanged { size ->
                        if (drawerWidthPx != size.width) drawerWidthPx = size.width
                    }
                    .padding(start = 6.dp, top = 7.dp, bottom = 7.dp),
            )
        },
    ) {
        CompositionLocalProvider(
            LocalHomePersian provides (selectedLanguage == DrawerLanguage.PERSIAN),
            LocalHomeRemoteFocus provides homeRemoteFocus,
            LocalDrawerOpen provides drawerOpen,
            LocalWideShell provides rememberWideShell(),
        ) {
        Box(modifier = Modifier.fillMaxSize()) {
            when (selectedDestination) {
                DrawerDestination.CONFIGS -> when {
                    engineMode.isTor -> TorCountryScreen(onMenuClick = openDrawer)
                    engineMode.isPow -> PowCountryScreen(onMenuClick = openDrawer)
                    else -> ConfigsScreen(
                        onMenuClick = openDrawer,
                        connectionState = state,
                        activeProfileId = if (state == ConnectionState.CONNECTED) profileStore.activeProfile()?.id else null,
                        activeEndpoint = if (state == ConnectionState.CONNECTED) profileStore.activeEndpoint() else null,
                        onSwitchProfile = onSwitchProfile,
                    )
                }
                DrawerDestination.SNI_MAKER -> SniMakerScreen(
                    onMenuClick = openDrawer,
                    controller = sniMakerController,
                )
                DrawerDestination.ROUTE_SPEED_TEST -> RouteSpeedTestScreen(
                    controller = routeSpeedTestController,
                    onBackClick = { selectedDestination = DrawerDestination.HOME },
                )
                DrawerDestination.LIVE_LOGS -> LiveLogsScreen(onMenuClick = openDrawer)
                DrawerDestination.GAME_DNS -> GameDnsScreen(
                    onBack = { selectedDestination = DrawerDestination.HOME },
                )
                DrawerDestination.CLEAN_IP -> CleanIpScreen(
                    onBack = { selectedDestination = DrawerDestination.HOME },
                )
                DrawerDestination.APP_BYPASS -> AppBypassScreen(onMenuClick = openDrawer)
                DrawerDestination.BATTERY -> BatteryManagementScreen(engineMode, onMenuClick = openDrawer)
                DrawerDestination.SETTINGS -> SettingsScreen(
                    onMenuClick = openDrawer,
                    themeEditorEnabled = false,
                    onEditTheme = {},
                    onAdvancedSettingsClick = {
                        xraySettingsBack = DrawerDestination.SETTINGS
                        selectedDestination = DrawerDestination.ADVANCED_SETTINGS
                    },
                    onPowSettingsClick = {
                        powSettingsBack = DrawerDestination.SETTINGS
                        selectedDestination = DrawerDestination.POW_SETTINGS
                    },
                    onTorSettingsClick = {
                        torSettingsBack = DrawerDestination.SETTINGS
                        selectedDestination = DrawerDestination.TOR_SETTINGS
                    },
                    onDirectSettingsClick = {
                        directSettingsBack = DrawerDestination.SETTINGS
                        selectedDestination = DrawerDestination.DIRECT_SETTINGS
                    },
                    onGephSettingsClick = {
                        gephSettingsBack = DrawerDestination.SETTINGS
                        selectedDestination = DrawerDestination.GEPH_SETTINGS
                    },
                    onPanelSettingsClick = {
                        panelSettingsBack = DrawerDestination.SETTINGS
                        selectedDestination = DrawerDestination.PANEL_SETTINGS
                    },
                    onSshSettingsClick = {
                        sshSettingsBack = DrawerDestination.SETTINGS
                        selectedDestination = DrawerDestination.SSH_SETTINGS
                    },
                    onAutoSettingsClick = {
                        autoSettingsBack = DrawerDestination.SETTINGS
                        selectedDestination = DrawerDestination.AUTO_SETTINGS
                    },
                )
                DrawerDestination.ADVANCED_SETTINGS -> XraySettingsScreen(
                    onBack = { selectedDestination = xraySettingsBack },
                )
                DrawerDestination.POW_SETTINGS -> PowSettingsScreen(
                    onBack = { selectedDestination = powSettingsBack },
                )
                DrawerDestination.TOR_SETTINGS -> TorSettingsScreen(
                    onBack = { selectedDestination = torSettingsBack },
                )
                DrawerDestination.DIRECT_SETTINGS -> DirectSettingsScreen(
                    onBack = { selectedDestination = directSettingsBack },
                    unlocked = directOptionsUnlocked,
                    onUnlock = { directOptionsUnlocked = true },
                )
                DrawerDestination.GEPH_SETTINGS -> GephSettingsScreen(
                    onBack = { selectedDestination = gephSettingsBack },
                )
                DrawerDestination.PANEL_SETTINGS -> PanelSettingsScreen(
                    onBack = { selectedDestination = panelSettingsBack },
                    showSetupHint = panelSetupHint,
                )
                DrawerDestination.SSH_SETTINGS -> SshSettingsScreen(
                    onBack = { selectedDestination = sshSettingsBack },
                    showSetupHint = sshSetupHint,
                )
                DrawerDestination.AUTO_SETTINGS -> AutoSettingsScreen(
                    onBack = { selectedDestination = autoSettingsBack },
                )
                DrawerDestination.SUPPORT -> SupportScreen(
                    onMenuClick = openDrawer,
                    updateState = updateState,
                    onCheckForUpdate = checkForUpdates,
                    onUpdate = beginUpdate,
                )
                DrawerDestination.CHANGELOG -> ChangelogScreen(
                    onMenuClick = openDrawer,
                    updateState = updateState,
                    onCheckForUpdate = checkForUpdates,
                )
                else -> HomeScreenContent(
                        state = state,
                        profile = if (homeCountry.isKnown) homeProfile.copy(country = homeCountry) else homeProfile,
                        motionEnabled = homeMotionEnabled && !batterySettings.staticHomeEffects,
                        onPrimaryAction = when (state) {
                            ConnectionState.CONNECTED -> onDisconnect
                            ConnectionState.CONNECTING -> onDisconnect
                            ConnectionState.DISCONNECTING -> ({})
                            ConnectionState.DISCONNECTED,
                            ConnectionState.ERROR -> guardedConnect
                        },
                        onMenuClick = openDrawer,
                        onCleanIpClick = { selectedDestination = DrawerDestination.CLEAN_IP },
                        onRouteSpeedTestClick = { selectedDestination = DrawerDestination.ROUTE_SPEED_TEST },
                        onQuickSettingsClick = { selectedDestination = DrawerDestination.SETTINGS },
                        showProfileSelector = !engineMode.isDirect || directOptionsUnlocked,
                        onConfigClick = {
                            when {
                                // Auto selected: its own page, never the
                                // last-used engine's settings/configs.
                                autoEnabled -> {
                                    autoSettingsBack = DrawerDestination.HOME
                                    selectedDestination = DrawerDestination.AUTO_SETTINGS
                                }
                                engineMode.isTor -> homeTorCountriesVisible = true
                                engineMode.isGeph -> homeGephCountriesVisible = true
                                engineMode.isPow -> homePowCountriesVisible = true
                                engineMode.isDirect -> {
                                    if (directOptionsUnlocked) homePowCountriesVisible = true
                                }
                                engineMode.isPanel -> {
                                    panelSettingsBack = DrawerDestination.HOME
                                    selectedDestination = DrawerDestination.PANEL_SETTINGS
                                }
                                engineMode.isSsh -> {
                                    sshSettingsBack = DrawerDestination.HOME
                                    selectedDestination = DrawerDestination.SSH_SETTINGS
                                }
                                else -> {
                                    val latestLibrary = profileStore.snapshot()
                                    homeConfigsLibrary = latestLibrary
                                    homeConfigLatencies = profileLatencyCache.snapshot(
                                        latestLibrary.allProfiles.mapTo(hashSetOf(), ProxyProfile::id),
                                    )
                                    homeConfigsVisible = true
                                }
                            }
                        },
                    )
            }
            if (selectedDestination == DrawerDestination.HOME) {
                ConnectProgressOverlay(
                    state = state,
                    engine = when {
                        // Auto race: visible probe steps while racing, then
                        // the winner's own stepper once it is connecting.
                        autoEnabled && autoRace.active -> ConnectOverlayEngine.AUTO_RACE
                        autoEnabled && autoRace.winner == EngineMode.TOR_WEBTUNNEL -> ConnectOverlayEngine.TOR
                        autoEnabled && autoRace.winner == EngineMode.UAC_POW -> ConnectOverlayEngine.POW
                        autoEnabled && autoRace.winner == EngineMode.UAC_DIRECT -> ConnectOverlayEngine.DIRECT
                        autoEnabled && autoRace.winner == EngineMode.GEPH -> ConnectOverlayEngine.GEPH
                        autoEnabled && autoRace.winner == EngineMode.PANEL -> ConnectOverlayEngine.PANEL
                        autoEnabled && autoRace.winner == EngineMode.SSH -> ConnectOverlayEngine.SSH
                        autoEnabled && autoRace.winner == EngineMode.XRAY_CF -> ConnectOverlayEngine.GENERIC
                        engineMode.isTor -> ConnectOverlayEngine.TOR
                        engineMode.isPow -> ConnectOverlayEngine.POW
                        engineMode.isDirect -> ConnectOverlayEngine.DIRECT
                        engineMode.isGeph -> ConnectOverlayEngine.GEPH
                        engineMode.isPanel -> ConnectOverlayEngine.PANEL
                        engineMode.isSsh -> ConnectOverlayEngine.SSH
                        else -> ConnectOverlayEngine.GENERIC
                    },
                    onOpenDetails = when {
                        engineMode.isTor -> ({ connectFlowVisible = true })
                        engineMode.isPow -> ({ connectFlowVisible = true })
                        engineMode.isXray -> ({ connectFlowVisible = true })
                        else -> null
                    },
                    onRetry = guardedConnect,
                    modifier = Modifier
                        .align(Alignment.TopCenter)
                        .padding(WindowInsets.safeDrawing.asPaddingValues())
                        .padding(horizontal = 16.dp)
                        .padding(top = 58.dp)
                        .zIndex(30f),
                    directDetailsModifier = Modifier
                        .align(Alignment.BottomCenter)
                        .padding(WindowInsets.safeDrawing.asPaddingValues())
                        .padding(horizontal = 18.dp)
                        .padding(bottom = 10.dp)
                        .zIndex(29f),
                )
            }
            TorLiveFlowDialog(
                visible = connectFlowVisible && engineMode.isTor,
                onDismissRequest = { connectFlowVisible = false },
            )
            XrayLiveFlowDialog(
                visible = connectFlowVisible && engineMode.isXray,
                onDismissRequest = { connectFlowVisible = false },
            )
            PowLivePathDialog(
                visible = connectFlowVisible && engineMode.isPow,
                onDismissRequest = { connectFlowVisible = false },
            )
            if (engineMode.isXray) {
                ConnectRescueOverlay(
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .fillMaxWidth()
                        .padding(WindowInsets.safeDrawing.asPaddingValues())
                        .padding(bottom = 12.dp)
                        .zIndex(20f),
                )
            }
            HomeConfigsDialog(
                visible = homeConfigsVisible && engineMode.isXray,
                library = homeConfigsLibrary,
                activeProfileId = if (state == ConnectionState.CONNECTED) profileStore.activeProfile()?.id else null,
                latencies = homeConfigLatencies,
                onSelect = { profile ->
                    val selectionChanged = homeConfigsLibrary.selectedId != profile.id
                    val activeChanged = profileStore.activeProfile()?.id != profile.id
                    if (selectionChanged) {
                        homeConfigsLibrary = profileStore.select(profile.id)
                        homeProfile = profile
                        homeCountry = profile.country
                    }
                    homeConfigsVisible = false
                    if (state == ConnectionState.CONNECTED && activeChanged) onSwitchProfile()
                },
                onManage = {
                    homeConfigsVisible = false
                    selectedDestination = DrawerDestination.CONFIGS
                },
                onDismissRequest = { homeConfigsVisible = false },
            )
            HomeTorCountryDialog(
                visible = homeTorCountriesVisible && engineMode.isTor,
                selectedCode = torSettings.exitCountryCode,
                connected = state == ConnectionState.CONNECTED,
                onSelect = { code ->
                    val next = torEngineStore.snapshot().copy(
                        exitCountryCode = code,
                        exitStrict = code.isNotEmpty(),
                    ).validated()
                    val changed = next.exitCountryCode != torSettings.exitCountryCode ||
                        next.exitStrict != torSettings.exitStrict
                    if (changed) {
                        torEngineStore.save(next)
                        if (
                            state == ConnectionState.CONNECTED ||
                            state == ConnectionState.CONNECTING
                        ) {
                            VpnController.applyTorExit(context)
                        }
                    }
                    homeTorCountriesVisible = false
                },
                onManage = {
                    homeTorCountriesVisible = false
                    selectedDestination = DrawerDestination.CONFIGS
                },
                onDismissRequest = { homeTorCountriesVisible = false },
            )
            val directStore = remember(context) { DirectEngineStore.get(context) }
            val directSettings by directStore.settings.collectAsStateWithLifecycle()
    val panelStore = remember(context) { com.tipstopnetwork.app.engine.panel.PanelStore.get(context) }
    val panelState by panelStore.state.collectAsStateWithLifecycle()
            val directStatus by com.tipstopnetwork.app.engine.direct.DirectStatusStore.status.collectAsStateWithLifecycle()
            val directExitActive = directStatus.usingWireGuard &&
                directStatus.exitCountryCode.equals(directSettings.exitCountryCode, ignoreCase = true)
            HomePowCountryDialog(
                visible = homePowCountriesVisible && (engineMode.isPow || (engineMode.isDirect && directOptionsUnlocked)),
                selectedCode = if (engineMode.isDirect) directSettings.exitCountryCode else powSettings.exitCountryCode,
                connected = state == ConnectionState.CONNECTED && (!engineMode.isDirect || directExitActive),
                onSelect = { code ->
                    if (engineMode.isDirect) {
                        VpnController.selectDirectExit(context, code)
                    } else {
                        val next = powEngineStore.snapshot().copy(exitCountryCode = code)
                        if (next.exitCountryCode != powSettings.exitCountryCode) {
                            powEngineStore.save(next)
                            VpnController.applyPowExit(context)
                        }
                    }
                    homePowCountriesVisible = false
                },
                onManage = if (engineMode.isDirect) null else {
                    {
                        homePowCountriesVisible = false
                        selectedDestination = DrawerDestination.CONFIGS
                    }
                },
                onDismissRequest = { homePowCountriesVisible = false },
                direct = engineMode.isDirect,
            )
            val gephStore = remember(context) { GephStore.get(context) }
            val gephSettings by gephStore.settings.collectAsStateWithLifecycle()
            val gephExits by gephStore.exits.collectAsStateWithLifecycle()
            val gephLevel = remember(context) { GephAccount.level(context) }
            val gephCountries = remember(gephExits) { GephExits.countries(gephExits, null) }
            HomeGephCountryDialog(
                visible = homeGephCountriesVisible && engineMode.isGeph,
                countries = gephCountries,
                selectedCode = gephSettings.countryCode,
                connected = state == ConnectionState.CONNECTED,
                level = gephLevel,
                onSelect = { code ->
                    gephStore.update { it.copy(countryCode = code, city = "") }
                    homeGephCountriesVisible = false
                },
                onManage = {
                    homeGephCountriesVisible = false
                    gephSettingsBack = DrawerDestination.HOME
                    selectedDestination = DrawerDestination.GEPH_SETTINGS
                },
                onDismissRequest = { homeGephCountriesVisible = false },
            )
            if (updateDialogVisible) {
                AppUpdateDialog(
                    state = updateState,
                    onUpdate = beginUpdate,
                    onDismiss = {
                        // «بعداً»: don't nag about this same build for 24h.
                        (updateState as? UpdateUiState.Available)?.let {
                            updateManager.snooze(it.release)
                        }
                        updateDialogVisible = false
                    },
                )
            }
            if (!drawerOpen && selectedDestination.showsBottomNav()) {
                AuroraBottomNav(
                    selected = selectedDestination.toMainTab(),
                    onSelect = { tab ->
                        selectedDestination = when (tab) {
                            MainTab.CONNECT -> DrawerDestination.HOME
                            MainTab.ACTIVITY -> DrawerDestination.LIVE_LOGS
                            MainTab.SETTINGS -> DrawerDestination.SETTINGS
                            MainTab.CHANGELOG -> DrawerDestination.CHANGELOG
                        }
                    },
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .zIndex(90f),
                )
            }
            DoubleBackPrompt(
                visible = backPromptVisible,
                connected = backPromptConnected,
                modifier = Modifier
                    .fillMaxSize()
                    .zIndex(100f),
            )
        }
        }
    }
}


/**
 * Quick-actions row pinned above the bottom nav on Home (single design):
 * flat icon + label shortcuts into features that already exist — the
 * configs dialog, the clean-IP scan, the route speed test and Settings.
 */
@Composable
private fun HomeQuickActionsRow(
    onConfigsClick: () -> Unit,
    onCleanIpClick: () -> Unit,
    onRouteSpeedTestClick: () -> Unit,
    onQuickSettingsClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Row(
        modifier = modifier,
        horizontalArrangement = androidx.compose.foundation.layout.Arrangement.spacedBy(10.dp),
    ) {
        HomeQuickAction(
            icon = Icons.Outlined.Description,
            label = homeText("Configs", "کانفیگ‌ها"),
            onClick = onConfigsClick,
            modifier = Modifier.weight(1f),
        )
        HomeQuickAction(
            icon = Icons.Outlined.Search,
            label = homeText("Clean IP scan", "اسکن آی‌پی تمیز"),
            onClick = onCleanIpClick,
            modifier = Modifier.weight(1f),
        )
        HomeQuickAction(
            icon = Icons.Outlined.Speed,
            label = homeText("Speed test", "تست سرعت"),
            onClick = onRouteSpeedTestClick,
            modifier = Modifier.weight(1f),
        )
        HomeQuickAction(
            icon = Icons.Outlined.Settings,
            label = homeText("Settings", "تنظیمات سریع"),
            onClick = onQuickSettingsClick,
            modifier = Modifier.weight(1f),
        )
    }
}

@Composable
private fun HomeQuickAction(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    label: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier
            .shadow(8.dp, RoundedCornerShape(16.dp), ambientColor = Color.Black.copy(alpha = 0.20f), spotColor = Color.Black.copy(alpha = 0.28f))
            .clip(RoundedCornerShape(16.dp))
            .background(
                Brush.verticalGradient(
                    listOf(UacColors.Surface, UacColors.BackgroundBottom),
                ),
                RoundedCornerShape(16.dp),
            )
            .border(
                1.dp,
                Brush.verticalGradient(
                    listOf(
                        UacColors.TextPrimary.copy(alpha = 0.14f),
                        UacColors.CardBorder,
                    ),
                ),
                RoundedCornerShape(16.dp),
            )
            .clickable(role = Role.Button, onClick = onClick)
            .padding(vertical = 10.dp, horizontal = 4.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Icon(
            imageVector = icon,
            contentDescription = label,
            tint = UacColors.DisconnectedBlue,
            modifier = Modifier.size(21.dp),
        )
        Spacer(Modifier.height(5.dp))
        Text(
            text = label,
            color = UacColors.TextPrimary,
            fontSize = 10.5.sp,
            fontWeight = FontWeight.SemiBold,
            letterSpacing = 0.4.sp,
            fontFamily = homeLocalizedFont(),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
private fun DoubleBackPrompt(
    visible: Boolean,
    connected: Boolean,
    modifier: Modifier = Modifier,
) {
    val accent = if (connected) UacColors.ConnectedGreen else UacColors.DisconnectedBlue
    AnimatedVisibility(
        visible = visible,
        modifier = modifier,
        enter = fadeIn(tween(170)) +
            scaleIn(tween(220, easing = FastOutSlowInEasing), initialScale = 0.985f),
        exit = fadeOut(tween(140)) +
            scaleOut(tween(150), targetScale = 0.995f),
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(Color(0xB8040A11))
                .padding(WindowInsets.safeDrawing.asPaddingValues()),
            contentAlignment = Alignment.Center,
        ) {
            Row(
                modifier = Modifier
                    .padding(horizontal = 22.dp)
                    .widthIn(max = 360.dp)
                    .fillMaxWidth()
                    .shadow(32.dp, RoundedCornerShape(22.dp), ambientColor = accent, spotColor = accent)
                    .background(
                        Brush.horizontalGradient(
                            listOf(
                                Color(0xFF07131F),
                                Color(0xFF0B232B),
                                Color(0xFF07131F),
                            ),
                        ),
                        RoundedCornerShape(22.dp),
                    )
                    .border(1.2.dp, accent.copy(alpha = 0.78f), RoundedCornerShape(22.dp))
                    .padding(horizontal = 18.dp, vertical = 17.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(
                    modifier = Modifier
                        .size(48.dp)
                        .background(accent.copy(alpha = 0.18f), CircleShape)
                        .border(1.2.dp, accent.copy(alpha = 0.62f), CircleShape),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        imageVector = if (connected) {
                            Icons.Outlined.KeyboardDoubleArrowDown
                        } else {
                            Icons.Outlined.PowerSettingsNew
                        },
                        contentDescription = null,
                        tint = accent,
                        modifier = Modifier.size(26.dp),
                    )
                }
                Spacer(Modifier.size(14.dp))
                Column(Modifier.weight(1f)) {
                    Text(
                        text = if (connected) "Keep VPN running" else "Close the app",
                        color = Color.White,
                        fontSize = 15.5.sp,
                        fontWeight = FontWeight.SemiBold,
                    )
                    Spacer(Modifier.size(4.dp))
                    Text(
                        text = if (connected) {
                            "Press back again to minimize"
                        } else {
                            "Press back again to exit completely"
                        },
                        color = Color(0xFFB8C8D4),
                        fontSize = 12.5.sp,
                    )
                }
                Box(Modifier.size(8.dp).background(accent, CircleShape))
            }
        }
    }
}

@Composable
private fun HomeScreenContent(
    state: ConnectionState,
    profile: ProxyProfile = ProxyProfile.ADVANCED_SETTINGS_TEMPLATE,
    motionEnabled: Boolean = true,
    onPrimaryAction: () -> Unit,
    onMenuClick: () -> Unit,
    showProfileSelector: Boolean = true,
    onConfigClick: () -> Unit = {},
    onCleanIpClick: () -> Unit = {},
    onRouteSpeedTestClick: () -> Unit = {},
    onQuickSettingsClick: () -> Unit = {},
) {
    val stateColors = colorsFor(state)
    val lowGraphicsContext = LocalContext.current
    val lowGraphicsStore = remember(lowGraphicsContext) { LowGraphicsStore.get(lowGraphicsContext) }
    val lowGraphicsMode by lowGraphicsStore.mode.collectAsStateWithLifecycle()
    val lowGraphics = remember(lowGraphicsMode) { lowGraphicsStore.effective() }
    val safeDrawingPadding = WindowInsets.safeDrawing.asPaddingValues()
    val context = LocalContext.current.applicationContext
    val engineStore = remember(context) { EngineModeStore.get(context) }
    val engineMode by engineStore.mode.collectAsStateWithLifecycle()
    val guideStore = remember(context) { HomeGuideStore.get(context) }
    val drawerOpen = LocalDrawerOpen.current
    var engineSeen by remember { mutableStateOf(guideStore.engineSeen()) }
    var countrySeen by remember { mutableStateOf(guideStore.countrySeen()) }
    var engineLayout by remember { mutableStateOf<LayoutCoordinates?>(null) }
    var countryLayout by remember { mutableStateOf<LayoutCoordinates?>(null) }
    var guideReady by remember { mutableStateOf(false) }
    val gotItFocus = remember { FocusRequester() }
    val guideScope = rememberCoroutineScope()
    val homeFocus = LocalHomeRemoteFocus.current
    LaunchedEffect(Unit) {
        delay(520)
        guideReady = true
    }
    LaunchedEffect(engineMode.isTor, engineMode.isPow) {
        if ((engineMode.isTor || engineMode.isPow) && !engineSeen) {
            guideStore.markEngineSeen()
            engineSeen = true
        }
    }
    val guideStep = if (guideReady) {
        HomeGuide.step(engineSeen, countrySeen, engineMode.isTor || engineMode.isPow, drawerOpen)
    } else {
        null
    }
    val guideTarget = when (guideStep) {
        HomeGuideStep.Engine -> engineLayout
        HomeGuideStep.Country -> countryLayout
        null -> null
    }
    val showGuide = guideStep != null && guideTarget?.isAttached == true
    val guideSession = guideStep?.takeIf { showGuide }?.let { HomeGuideSession(it, gotItFocus) }
    CompositionLocalProvider(
        LocalHomeGuideActive provides showGuide,
        LocalHomeGuideSession provides guideSession,
    ) {
    BoxWithConstraints(
        modifier = Modifier
            .fillMaxSize()
            // Premium ambient background: deep base, a soft accent-tinted
            // radial glow behind the hero, and a faint edge vignette.
            // Tasteful in both modes; no theme art, no rainbow glass.
            .drawWithCache {
                val heroCenter = Offset(size.width / 2f, size.height * 0.40f)
                val glowRadius = size.width * 0.85f
                val glowBrush = Brush.radialGradient(
                    colors = listOf(
                        stateColors.accent.copy(alpha = if (lowGraphics) 0.06f else 0.13f),
                        stateColors.accent.copy(alpha = if (lowGraphics) 0.02f else 0.045f),
                        Color.Transparent,
                    ),
                    center = heroCenter,
                    radius = glowRadius,
                )
                val vignetteBrush = Brush.radialGradient(
                    colors = listOf(
                        Color.Transparent,
                        Color.Transparent,
                        if (UacThemeState.palette.light) Color.Black.copy(alpha = 0.05f) else Color.Black.copy(alpha = 0.22f),
                    ),
                    center = Offset(size.width / 2f, size.height / 2f),
                    radius = size.maxDimension * 0.78f,
                )
                onDrawBehind {
                    drawRect(UacColors.BackgroundTop)
                    drawCircle(brush = glowBrush, radius = glowRadius, center = heroCenter)
                    drawRect(brush = vignetteBrush)
                }
            }
            .homeRemoteDpad(onMenuClick),
    ) {
        val innerHeight = maxHeight -
            safeDrawingPadding.calculateTopPadding() -
            safeDrawingPadding.calculateBottomPadding()
        val compact = innerHeight < 700.dp
        val tight = innerHeight < 620.dp
        val wide = LocalWideShell.current || WideShell.isWide(maxWidth, maxHeight)
        val contentMax = if (wide) WideShell.HomeContentMax else maxWidth
        val selectorMaxWidth = contentMax * 0.80f
        val headerPad = if (wide) WideShell.EdgePadding else if (compact) 20.dp else 24.dp
        val topSpacing = (innerHeight * 0.028f).coerceIn(
            if (tight) 6.dp else 10.dp,
            if (compact) 18.dp else 28.dp,
        )

        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(safeDrawingPadding),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Spacer(Modifier.height(topSpacing))
            HomeHeader(
                accent = stateColors.accent,
                compact = compact,
                onMenuClick = onMenuClick,
                engineToggleEnabled = true,
                onEngineLaidOut = { engineLayout = it },
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = headerPad),
            )
            Spacer(Modifier.height(if (compact) 2.dp else 6.dp))
            Box(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth(),
            ) {
                AnimatedContent(
                    targetState = engineMode,
                    modifier = Modifier.fillMaxSize(),
                    transitionSpec = { engineSwitchTransition() },
                    contentAlignment = Alignment.TopCenter,
                    label = "engine-home-switch",
                ) { mode ->
                    CompositionLocalProvider(LocalDisplayedEngineMode provides mode) {
                        Column(
                            modifier = Modifier
                                .fillMaxHeight()
                                // P0 Aurora dashboard: the home column scrolls so
                                // the location/latency/session cards fit below
                                // the connect orb on any screen height.
                                .verticalScroll(rememberScrollState())
                                .then(
                                    if (wide) {
                                        Modifier.widthIn(max = contentMax).fillMaxWidth()
                                    } else {
                                        Modifier.fillMaxWidth()
                                    },
                                ),
                            horizontalAlignment = Alignment.CenterHorizontally,
                        ) {
                            AppTitle(compact = compact, accent = stateColors.accent)
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth(),
                                horizontalAlignment = Alignment.CenterHorizontally,
                            ) {
                                BoxWithConstraints(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .height((innerHeight * 0.36f).coerceIn(190.dp, 320.dp)),
                                ) {
                                    val halo = when {
                                        lowGraphics -> 18.dp
                                        tight || maxHeight < 280.dp -> 22.dp
                                        compact -> 36.dp
                                        else -> 54.dp
                                    }
                                    val diameter = minOf(
                                        maxWidth * 0.54f,
                                        (maxHeight - halo).coerceAtLeast(0.dp),
                                        if (compact) 200.dp else 220.dp,
                                    )
                                    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                                        if (diameter > 0.dp) {
                                            androidx.compose.runtime.key(lowGraphics) {
                                                ConnectButton(
                                                    state = state,
                                                    accent = stateColors.accent,
                                                    diameter = diameter,
                                                    halo = halo,
                                                    lowGraphics = lowGraphics,
                                                    onClick = onPrimaryAction,
                                                )
                                            }
                                        }
                                    }
                                }
                                Spacer(Modifier.height(if (tight) 4.dp else if (compact) 7.dp else 11.dp))
                                ConnectionStatus(state = state, accent = stateColors.accent)
                                if (showProfileSelector) {
                                    Spacer(Modifier.height(if (tight) 2.dp else if (compact) 5.dp else 7.dp))
                                    SelectedProfileRow(
                                        profile = profile,
                                        onClick = onConfigClick,
                                        maxWidth = selectorMaxWidth,
                                        modifier = Modifier.onGloballyPositioned { countryLayout = it },
                                    )
                                }
                            }
                            Spacer(Modifier.height(if (compact) 8.dp else 12.dp))
                            HomeLocationDashboard(
                                state = state,
                                profile = profile,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 20.dp),
                            )
                            Spacer(Modifier.height(if (compact) 6.dp else 9.dp))
                            TrafficStatsRow(
                                accent = stateColors.accent,
                                compact = compact,
                                modifier = Modifier.fillMaxWidth(0.86f),
                            )
                            Spacer(Modifier.height(if (compact) 8.dp else 12.dp))
                            ConnectionAwareFeatureCard(
                                state = state,
                                profile = profile,
                                accent = stateColors.accent,
                                compact = compact,
                                modifier = Modifier.fillMaxWidth(0.86f),
                            )
                            Spacer(Modifier.height(if (tight) 2.dp else if (compact) 3.dp else 6.dp))
                        }
                    }
                }
            }
            AnimatedDottedWave(
                accent = stateColors.accent,
                secondary = null,
                glowBlurPx = if (lowGraphics) 0f else 8f,
                glowAlpha = if (lowGraphics) 0.35f else 0.72f,
                motionEnabled = motionEnabled && !lowGraphics,
                modifier = Modifier
                    .fillMaxWidth()
                    .height(if (tight) 14.dp else if (compact) 22.dp else 32.dp)
                    .clip(RectangleShape),
            )
            HomeQuickActionsRow(
                onConfigsClick = onConfigClick,
                onCleanIpClick = onCleanIpClick,
                onRouteSpeedTestClick = onRouteSpeedTestClick,
                onQuickSettingsClick = onQuickSettingsClick,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 20.dp)
                    .padding(bottom = 92.dp),
            )
        }
        PowConnectSheet(
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .padding(
                    start = 18.dp,
                    end = 18.dp,
                    bottom = safeDrawingPadding.calculateBottomPadding() + 10.dp,
                )
                .zIndex(4f),
        )
        if (showGuide) {
            val step = checkNotNull(guideStep)
            HomeGuideOverlay(
                step = step,
                target = guideTarget,
                gotIt = gotItFocus,
                onDismiss = {
                    val nextEngineSeen = engineSeen || step == HomeGuideStep.Engine
                    val nextCountrySeen = countrySeen || step == HomeGuideStep.Country
                    when (step) {
                        HomeGuideStep.Engine -> {
                            guideStore.markEngineSeen()
                            engineSeen = true
                        }
                        HomeGuideStep.Country -> {
                            guideStore.markCountrySeen()
                            countrySeen = true
                        }
                    }
                    val next = HomeGuide.step(
                        engineSeen = nextEngineSeen,
                        countrySeen = nextCountrySeen,
                        torMode = engineMode.isTor || engineMode.isPow,
                        drawerOpen = false,
                    )
                    if (next == null && homeFocus != null) {
                        homeFocus.suppressConfirmUp = true
                        guideScope.launch {
                            delay(120)
                            runCatching { homeFocus.connect.requestFocus() }
                        }
                    }
                },
            )
        }
    }
    }
}

@Composable
private fun SelectedProfileRow(
    profile: ProxyProfile,
    onClick: () -> Unit,
    maxWidth: Dp,
    modifier: Modifier = Modifier,
) {
    val localizedFont = homeLocalizedFont()
    val context = LocalContext.current
    val engineMode = rememberDisplayedEngineMode()
    val torStore = remember(context) { TorEngineStore.get(context) }
    val torSettings by torStore.settings.collectAsStateWithLifecycle()
    val powStore = remember(context) { PowEngineStore.get(context) }
    val powSettings by powStore.settings.collectAsStateWithLifecycle()
    val directStore = remember(context) { DirectEngineStore.get(context) }
    val directSettings by directStore.settings.collectAsStateWithLifecycle()
    val panelStore = remember(context) { com.tipstopnetwork.app.engine.panel.PanelStore.get(context) }
    val panelState by panelStore.state.collectAsStateWithLifecycle()
    val sshStore = remember(context) { com.tipstopnetwork.app.engine.ssh.SshSettingsStore.get(context) }
    val sshSettings by sshStore.state.collectAsStateWithLifecycle()
    val autoStore = remember(context) { AutoModeStore.get(context) }
    val autoEnabled by autoStore.enabled.collectAsStateWithLifecycle()
    val autoLockedCountry by autoStore.lockedCountry.collectAsStateWithLifecycle()
    val isPersian = LocalHomePersian.current
    // Latency is only recorded for Xray profiles (ProfileLatencyCache);
    // the other engines pick exit countries, for which no per-country
    // latency is stored, so the Aurora latency bar stays hidden there.
    val latencyMs = remember(context, profile.id, engineMode, autoEnabled) {
        if (engineMode.isXray && !autoEnabled) {
            ProfileLatencyCache(context).snapshot(setOf(profile.id))[profile.id]
        } else {
            null
        }
    }
    val nameLocale = if (isPersian) Locale("fa") else Locale.ENGLISH
    val selectedLabel = when {
        autoEnabled -> if (autoLockedCountry.isEmpty()) {
            homeText("Auto", "Auto · خودکار")
        } else {
            val lockName = Locale("", autoLockedCountry)
                .getDisplayCountry(nameLocale).ifBlank { autoLockedCountry }
            homeText(
                "Auto · $lockName",
                "Auto · خودکار · $lockName",
            )
        }
        engineMode.isTor -> if (torSettings.exitCountryCode.isEmpty()) {
            homeText("Automatic", "خودکار")
        } else {
            TorExitCountry.displayName(torSettings.exitCountryCode, nameLocale)
        }
        engineMode.isPow -> if (powSettings.exitCountryCode.isEmpty()) {
            homeText("Automatic", "خودکار")
        } else {
            PowRegions.name(powSettings.exitCountryCode, nameLocale)
        }
        engineMode.isDirect -> when {
            !directSettings.wireGuardOverDirect -> homeText("Direct", "مستقیم")
            directSettings.exitCountryCode.isEmpty() -> homeText("Automatic", "خودکار")
            else -> PowRegions.name(directSettings.exitCountryCode, nameLocale)
        }
        engineMode.isPanel -> panelState.selectedConfig?.let { cfg ->
            "${cfg.protocol.badge} · ${cfg.name}"
        } ?: homeText("Panel · no config", "پنل · بدون کانفیگ")
        engineMode.isSsh -> if (sshSettings.isConfigured) {
            "SSH · ${sshSettings.serverLabel}"
        } else {
            homeText("SSH · not set up", "SSH · تنظیم نشده")
        }
        engineMode.isGeph -> homeText("Geph", "Geph")
        else -> profile.name
    }
    val selectionKey = when {
        autoEnabled -> "auto:$autoLockedCountry"
        engineMode.isTor -> "tor:${torSettings.exitCountryCode}"
        engineMode.isPow -> "pow:${powSettings.exitCountryCode}"
        engineMode.isDirect -> "direct:${directSettings.wireGuardOverDirect}:${directSettings.exitCountryCode}"
        engineMode.isPanel -> "panel:${panelState.selectedId.orEmpty()}"
        engineMode.isSsh -> "ssh:${sshSettings.serverLabel}"
        engineMode.isGeph -> "geph"
        else -> profile.id
    }
    val interactionSource = remember { MutableInteractionSource() }
    val pressed by interactionSource.collectIsPressedAsState()
    val guideSession = LocalHomeGuideSession.current
    val density = androidx.compose.ui.platform.LocalDensity.current
    val pressedOffset = remember(density) { with(density) { 2.dp.toPx() } }
    val slideDistancePx = remember(density) { with(density) { 4.dp.roundToPx() } }
    val chevronOffset by animateFloatAsState(
        targetValue = if (pressed) pressedOffset else 0f,
        animationSpec = tween(durationMillis = 90, easing = FastOutSlowInEasing),
        label = "selected-config-chevron",
    )
    Row(
        modifier = modifier
            .widthIn(max = maxWidth)
            .height(44.dp)
            .semantics(mergeDescendants = true) { role = Role.Button }
            .then(
                if (guideSession?.step == HomeGuideStep.Country) {
                    Modifier.guideTargetDpad(guideSession.gotIt)
                } else {
                    Modifier
                },
            )
            .trackHomeSlot(HomeRemoteSlot.Profile)
            .clickable(
                interactionSource = interactionSource,
                indication = LocalIndication.current,
                onClick = onClick,
            )
            .padding(horizontal = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            Modifier.size(6.5.dp).background(
                UacColors.DisconnectedBlue,
                CircleShape,
            ),
        )
        Spacer(Modifier.size(7.dp))
        Text(
            homeText("Selected", "انتخاب‌شده"),
            color = UacColors.TextSecondary,
            fontSize = 11.sp,
            fontFamily = localizedFont,
            fontWeight = if (isPersian) FontWeight.Medium else null,
        )
        Spacer(Modifier.size(9.dp))
        Box(Modifier.size(width = 1.dp, height = 16.dp).background(Color.White.copy(alpha = 0.13f)))
        Spacer(Modifier.size(9.dp))
        Column {
            AnimatedContent(
                targetState = selectedLabel,
                modifier = Modifier.widthIn(max = (maxWidth - 128.dp).coerceAtLeast(88.dp)),
                contentAlignment = Alignment.CenterStart,
                transitionSpec = {
                    (fadeIn(tween(200, easing = FastOutSlowInEasing)) +
                        slideInHorizontally(tween(200, easing = FastOutSlowInEasing)) { slideDistancePx })
                        .togetherWith(fadeOut(tween(120)))
                        .using(SizeTransform(clip = false))
                },
                contentKey = { selectionKey },
                label = "selected-config",
            ) { current ->
                Text(
                    current,
                    color = UacColors.DisconnectedBlue,
                    fontSize = 13.5.sp,
                    fontWeight = FontWeight.Medium,
                    fontFamily = localizedFont,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            if (latencyMs != null) {
                Spacer(Modifier.height(3.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    SignalBars(pingMs = latencyMs.toInt())
                    Spacer(Modifier.size(7.dp))
                    Text(
                        text = homeLtr("$latencyMs ms"),
                        color = UacColors.TextSecondary,
                        fontSize = 10.sp,
                        fontFamily = localizedFont,
                        maxLines = 1,
                    )
                }
            }
        }
        Spacer(Modifier.size(7.dp))
        Icon(
            Icons.Outlined.ChevronRight,
            contentDescription = null,
            tint = UacColors.DisconnectedBlue,
            modifier = Modifier
                .size(17.dp)
                .graphicsLayer { translationX = chevronOffset },
        )
    }
}

private data class DrawerMotionSnapshot(
    val offset: Float,
    val currentValue: DrawerValue,
    val targetValue: DrawerValue,
    val animationRunning: Boolean,
)

private const val DRAWER_CLOSED_EPSILON_PX = 0.5f
private const val DOUBLE_BACK_WINDOW_MS = 2_200L

@Preview(name = "Home - Disconnected", showBackground = true, widthDp = 390, heightDp = 844)
@Composable
private fun DisconnectedPreview() {
    TipsTopNetworkTheme {
        HomeScreenContent(ConnectionState.DISCONNECTED, onPrimaryAction = {}, onMenuClick = {})
    }
}

@Preview(name = "Home - Connected", showBackground = true, widthDp = 390, heightDp = 844)
@Composable
private fun ConnectedPreview() {
    TipsTopNetworkTheme {
        HomeScreenContent(ConnectionState.CONNECTED, onPrimaryAction = {}, onMenuClick = {})
    }
}

@Preview(name = "Home - Compact 640", showBackground = true, widthDp = 360, heightDp = 640)
@Composable
private fun CompactHomePreview() {
    TipsTopNetworkTheme {
        HomeScreenContent(ConnectionState.CONNECTED, onPrimaryAction = {}, onMenuClick = {})
    }
}

@Preview(name = "Home - Short 568", showBackground = true, widthDp = 360, heightDp = 568)
@Composable
private fun ShortHomePreview() {
    TipsTopNetworkTheme {
        HomeScreenContent(ConnectionState.CONNECTED, onPrimaryAction = {}, onMenuClick = {})
    }
}
