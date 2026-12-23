package ir.tipstopnetwork.app

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Canvas
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.Uri
import android.os.Build
import android.provider.Settings
import android.util.Base64
import java.io.ByteArrayOutputStream
import androidx.core.content.FileProvider
import java.io.File
import android.net.VpnService
import android.telephony.TelephonyManager
import io.flutter.embedding.android.FlutterActivity
import io.flutter.embedding.engine.FlutterEngine
import io.flutter.plugin.common.MethodChannel

/**
 * Flutter shell entry point. The ONLY bridge to native engines is the
 * MethodChannel named [ENGINE_CHANNEL]; the Dart side wraps it in an
 * EngineAdapter per engine (see lib/core/engine_contract.dart and
 * docs/NATIVE-BRIDGE.md). No engine logic lives in the Activity.
 */
class MainActivity : FlutterActivity() {

    private var engineHandler: EngineChannelHandler? = null
    private var channel: MethodChannel? = null

    /** Launch action from tile/widget/boot, consumed once by Dart. */
    @Volatile private var pendingLaunchAction: String? = null

    override fun configureFlutterEngine(flutterEngine: FlutterEngine) {
        super.configureFlutterEngine(flutterEngine)
        CrashLog.install(applicationContext)
        requestNotificationPermission()
        // Register once per process: re-registering on Activity recreation
        // replaced the live engine (worker/TUN up, new instance idle) and
        // desynced the UI from the real VPN state.
        if (EngineRegistry.get("tip_pow") == null) {
            // Full engine set restored (Armin, 2026-12-20 22:47:
            // clean-version decision revoked; Direct, Clean IP,
            // GameDNS and Xray return alongside PoW/Tor/Geph).
            // Direct/Clean/PoW share one outer core instance,
            // ownership-counted so Auto race losers cannot kill it.
            val direct = DirectEngine(applicationContext)
            EngineRegistry.register(direct)
            EngineRegistry.register(PowEngine(applicationContext, direct))
            EngineRegistry.register(TorEngine(applicationContext))
            EngineRegistry.register(GephEngine(applicationContext))
            EngineRegistry.register(CleanIpEngine(applicationContext, direct))
            EngineRegistry.register(GameDnsEngine(applicationContext))
            EngineRegistry.register(XrayEngine(applicationContext))
        }
        pendingLaunchAction = intent?.action?.takeIf {
            it == LaunchActions.ACTION_CONNECT ||
                it == LaunchActions.ACTION_TOGGLE
        }
        val handler = EngineChannelHandler(applicationContext)
        engineHandler = handler
        val channel = MethodChannel(
            flutterEngine.dartExecutor.binaryMessenger,
            ENGINE_CHANNEL,
        )
        this.channel = channel
        // Native -> Dart live progress (Tor bootstrap % etc.), always
        // posted on the main thread as MethodChannel requires.
        EngineProgress.sink = { engine, detail ->
            runOnUiThread {
                channel.invokeMethod(
                    "engineProgress",
                    mapOf("engine" to engine, "detail" to detail),
                )
            }
        }
        channel.setMethodCallHandler { call, result ->
            if (call.method == "getSplitSelection") {
                result.success(SplitKill.splitPackages(applicationContext).toList())
            } else if (call.method == "setSplitSelection") {
                @Suppress("UNCHECKED_CAST")
                val pkgs = (call.argument<List<String>>("packages") ?: emptyList())
                    .filter { it.isNotBlank() }.toSet()
                // Durable commit + immediate TUN rebuild: the
                // selection must survive closing the app AND apply
                // to the live connection, not only the next one
                // (Armin, 2026-12-20). Result is the read-back
                // truth, never an assumed success.
                val committed = SplitKill.setSplitPackages(applicationContext, pkgs)
                val readBack = SplitKill.splitPackages(applicationContext)
                val rebuilt = TipsVpnService.instance
                    ?.rebuildTunForSplitChange() ?: true
                result.success(committed && readBack == pkgs && rebuilt)
            } else if (call.method == "listSplitCandidates") {
                Thread {
                    val apps = listLauncherApps()
                    runOnUiThread { result.success(apps) }
                }.start()
            } else if (call.method == "getKillSwitch") {
                result.success(SplitKill.killSwitch(applicationContext))
            } else if (call.method == "setKillSwitch") {
                val on = call.argument<Boolean>("on") ?: false
                val committed = SplitKill.setKillSwitch(applicationContext, on)
                if (!on) TipsVpnService.instance?.disengageKillSwitch()
                result.success(committed)
            } else if (call.method == "killSwitchEngage") {
                if (SplitKill.killSwitch(applicationContext)) {
                    val live = TipsVpnService.instance
                    if (live != null) {
                        live.engageKillSwitch()
                        result.success(live.killSwitchBlocking)
                    } else {
                        val svc = Intent(applicationContext, TipsVpnService::class.java)
                            .setAction(TipsVpnService.ACTION_KILL_ENGAGE)
                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                            startForegroundService(svc)
                        } else {
                            startService(svc)
                        }
                        // Starting; Dart polls killSwitchState.
                        result.success(false)
                    }
                } else {
                    result.success(false)
                }
            } else if (call.method == "killSwitchConnecting") {
                // Seal user traffic BEFORE the engines race; only
                // our own package (engines) + split apps bypass.
                if (SplitKill.killSwitch(applicationContext)) {
                    val svc = TipsVpnService.instance
                    if (svc != null) {
                        svc.engageKillConnecting()
                        result.success(svc.killSwitchConnecting)
                    } else {
                        val intent = Intent(
                            applicationContext, TipsVpnService::class.java,
                        ).setAction(TipsVpnService.ACTION_KILL_CONNECTING)
                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                            startForegroundService(intent)
                        } else {
                            startService(intent)
                        }
                        // Service is starting; Dart polls
                        // killSwitchState until it reports
                        // "connecting" before starting engines.
                        result.success(false)
                    }
                } else {
                    result.success(false)
                }
            } else if (call.method == "killSwitchState") {
                val svc = TipsVpnService.instance
                result.success(
                    when {
                        svc == null -> "none"
                        svc.killSwitchConnecting -> "connecting"
                        svc.killSwitchBlocking -> "blocking"
                        svc.isTunUp -> "tun"
                        else -> "none"
                    },
                )
            } else if (call.method == "killSwitchBlocking") {
                result.success(TipsVpnService.instance?.killSwitchBlocking == true)
            } else if (call.method == "getOperator") {
                // Active-network operator: on Wi-Fi/Ethernet the
                // SIM operator is NOT the network in use (3.0.38
                // log: network-type wifi beside operator
                // Irancell). Cellular reports the SIM operator.
                result.success(activeOperatorName())
            } else if (call.method == "sniScan") {
                Thread {
                    val results = SniScanner.scan(45_000)
                    runOnUiThread { result.success(results) }
                }.start()
            } else if (call.method == "getCountryPingCache") {
                result.success(ExtrasStore.countryPingCache(applicationContext))
            } else if (call.method == "setCountryPingCache") {
                result.success(
                    ExtrasStore.setCountryPingCache(
                        applicationContext,
                        call.argument<String>("cache") ?: "",
                    ),
                )
            } else if (call.method == "getPowSni") {
                result.success(EngineSettings.powSni(applicationContext))
            } else if (call.method == "setPowSni") {
                val sni = call.argument<String>("sni")
                val ok = EngineSettings.setPowSni(applicationContext, sni)
                result.success(ok && EngineSettings.powSni(applicationContext) == sni)
            } else if (call.method == "getXrayProfiles") {
                result.success(EngineSettings.xrayProfiles(applicationContext))
            } else if (call.method == "setXrayProfiles") {
                val raw = call.argument<String>("profiles") ?: ""
                val ok = EngineSettings.setXrayProfiles(applicationContext, raw)
                result.success(
                    ok && EngineSettings.xrayProfiles(applicationContext) == raw,
                )
            } else if (call.method == "openBatterySettings") {
                result.success(openBatterySettings())
            } else if (call.method == "requestNotificationPermission") {
                result.success(requestNotificationPermission())
            } else if (call.method == "lastCrash") {
                result.success(CrashLog.consume(applicationContext))
            } else if (call.method == "requestVpnConsent") {
                requestVpnConsent(result)
            } else if (call.method == "updateDir") {
                // cacheDir/updates == file_paths.xml cache-path root.
                // Dart systemTemp is code_cache, which FileProvider
                // cannot serve (installer root error on 3.0.10).
                result.success(File(cacheDir, "updates").absolutePath)
            } else if (call.method == "openUpdateDownload") {
                openUpdateDownload(call.argument<String>("url") ?: "", result)
            } else if (call.method == "shareLog") {
                shareLog(
                    call.argument<String>("filename") ?: "tipstopnetwork-log.txt",
                    call.argument<String>("text") ?: "",
                    result,
                )
            } else if (call.method == "diagnosticInfo") {
                result.success(diagnosticInfo())
            } else if (call.method == "getLaunchAction") {
                val action = pendingLaunchAction
                pendingLaunchAction = null
                result.success(action)
            } else if (call.method == "getExtrasState") {
                result.success(extrasState())
            } else if (call.method == "setLanShare") {
                val on = call.argument<Boolean>("on") ?: false
                ExtrasStore.setLanShare(applicationContext, on)
                if (on) LanShare.start() else LanShare.stop()
                // Apply/remove LAN route exclusion on the live TUN.
                TipsVpnService.instance?.rebuildTunForSplitChange()
                result.success(extrasState())
            } else if (call.method == "setTrackerBlock") {
                val on = call.argument<Boolean>("on") ?: false
                ExtrasStore.setTrackerBlock(applicationContext, on)
                result.success(extrasState())
            } else if (call.method == "setBootConnect") {
                val on = call.argument<Boolean>("on") ?: false
                ExtrasStore.setBootConnect(applicationContext, on)
                result.success(extrasState())
            } else if (call.method == "gpsStart") {
                val lat = call.argument<Double>("lat") ?: 0.0
                val lng = call.argument<Double>("lng") ?: 0.0
                if (!hasLocationPermission()) {
                    requestPermissions(
                        arrayOf(Manifest.permission.ACCESS_FINE_LOCATION),
                        7276,
                    )
                    result.success(
                        mapOf("ok" to false, "error" to "permission"),
                    )
                } else {
                    val error = GpsSpoof.start(applicationContext, lat, lng)
                    result.success(
                        mapOf("ok" to (error == null), "error" to error),
                    )
                }
            } else if (call.method == "gpsStop") {
                GpsSpoof.stop(applicationContext)
                result.success(extrasState())
            } else if (call.method == "openDeveloperSettings") {
                result.success(openDeveloperSettings())
            } else if (call.method == "pauseVpn") {
                val minutes = call.argument<Int>("minutes") ?: 15
                result.success(
                    TipsVpnService.instance?.pauseTun(minutes) ?: false,
                )
            } else if (call.method == "resumeVpn") {
                result.success(TipsVpnService.instance?.resumeTun() ?: false)
            } else if (call.method == "trafficStats") {
                result.success(TrafficLedger.record(applicationContext))
            } else if (call.method == "setEchCache") {
                @Suppress("UNCHECKED_CAST")
                val entries = call.argument<Map<String, String>>("entries")
                    ?: emptyMap()
                result.success(
                    ExtrasStore.setEchCache(applicationContext, entries),
                )
            } else if (call.method == "importProfilesFile") {
                importProfilesFile(result)
            } else if (call.method == "exportProfilesFile") {
                exportProfilesFile(call.argument<String>("text") ?: "", result)
            } else if (call.method == "shareProfiles") {
                shareProfiles(call.argument<String>("text") ?: "", result)
            } else if (call.method == "scanQr") {
                scanQr(result)
            } else if (call.method == "qrBitmap") {
                qrBitmap(call.argument<String>("text") ?: "", result)
            } else {
                handler.onMethodCall(call, result)
            }
        }
    }

    /**
     * Secret-free facts for the one-tap diagnostic report: device,
     * OS, live network type/operator, packaged native libraries and
     * whether the engine core classes are really in the APK. No
     * config, credential or identifier is ever included.
     */
    private fun simOperatorName(): String {
        val tm = getSystemService(TelephonyManager::class.java)
        return listOfNotNull(tm?.simOperatorName, tm?.networkOperatorName)
            .firstOrNull { it.isNotBlank() } ?: ""
    }

    /** Operator of the network actually carrying traffic. */
    private fun activeOperatorName(): String {
        val cm = getSystemService(ConnectivityManager::class.java)
        fun label(caps: NetworkCapabilities?): String? = when {
            caps == null -> null
            caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) -> "Wi-Fi"
            caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) ->
                "Ethernet"
            caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) ->
                simOperatorName().ifBlank { "Cellular" }
            else -> null
        }
        val active = cm?.activeNetwork?.let { cm.getNetworkCapabilities(it) }
        label(active)?.let { return it }
        // Active network is our own VPN: label the underlay.
        val underlay = cm?.allNetworks?.firstNotNullOfOrNull { net ->
            val caps = cm.getNetworkCapabilities(net)
            if (caps?.hasTransport(NetworkCapabilities.TRANSPORT_VPN) == true) {
                null
            } else {
                label(caps)
            }
        }
        return underlay ?: simOperatorName()
    }

    private fun diagnosticInfo(): Map<String, Any?> {
        val operator = activeOperatorName()
        val simOperator = simOperatorName()
        val cm = getSystemService(ConnectivityManager::class.java)
        val caps = cm?.activeNetwork?.let { cm.getNetworkCapabilities(it) }
        val networkType = when {
            caps == null -> "none"
            caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN) -> "vpn"
            caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) -> "wifi"
            caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) ->
                "cellular"
            caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) ->
                "ethernet"
            else -> "other"
        }
        val libs = runCatching {
            File(applicationInfo.nativeLibraryDir).listFiles()
                ?.map { it.name }?.sorted()?.joinToString(",")
        }.getOrNull() ?: ""
        fun coreClass(name: String): String =
            if (runCatching {
                    Class.forName(name, false, classLoader)
                }.isSuccess) "present" else "missing"
        val pkg = runCatching {
            packageManager.getPackageInfo(packageName, 0)
        }.getOrNull()
        return mapOf(
            "package" to packageName,
            "versionName" to (pkg?.versionName ?: ""),
            "versionCode" to if (Build.VERSION.SDK_INT >= 28) {
                pkg?.longVersionCode?.toString() ?: ""
            } else {
                @Suppress("DEPRECATION") pkg?.versionCode?.toString() ?: ""
            },
            "manufacturer" to Build.MANUFACTURER,
            "brand" to Build.BRAND,
            "model" to Build.MODEL,
            "device" to Build.DEVICE,
            "androidRelease" to Build.VERSION.RELEASE,
            "sdkInt" to Build.VERSION.SDK_INT,
            "abi" to (Build.SUPPORTED_ABIS.firstOrNull() ?: ""),
            "operator" to operator,
            "simOperator" to simOperator,
            "networkType" to networkType,
            "networkValidated" to
                (caps?.hasCapability(
                    NetworkCapabilities.NET_CAPABILITY_VALIDATED) == true),
            // Own package is disallowed from the TUN, so the
            // active network is the underlying one and reported
            // false while connected (device 2026-12-21). Check
            // every network for a live VPN transport instead.
            "vpnTransportActive" to (cm?.allNetworks?.any { net ->
                cm.getNetworkCapabilities(net)
                    ?.hasTransport(NetworkCapabilities.TRANSPORT_VPN) == true
            } == true),
            "nativeLibraries" to libs,
            "coreClasses" to listOf(
                "psi.Psi=${coreClass("psi.Psi")}",
                "libv2ray=${coreClass("libv2ray.Libv2ray")}",
                "direct=${coreClass(
                    "com.tipstopnetwork.app.engine.direct.DirectNative")}",
            ).joinToString(","),
        )
    }

    /** Full extras state for the Settings extras card. */
    private fun extrasState(): Map<String, Any?> = mapOf(
        "lanShare" to ExtrasStore.lanShare(applicationContext),
        "lan" to LanShare.status(),
        "trackerBlock" to ExtrasStore.trackerBlock(applicationContext),
        "trackerDomains" to TrackerBlocklist.domains.size,
        "bootConnect" to ExtrasStore.bootConnect(applicationContext),
        "gps" to GpsSpoof.status(applicationContext),
        "paused" to (TipsVpnService.instance?.isPaused == true),
        "pauseDeadlineMs" to ExtrasStore.pauseDeadlineMs(applicationContext),
        "traffic" to TrafficLedger.snapshot(applicationContext),
    )

    private fun hasLocationPermission(): Boolean =
        checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) ==
            PackageManager.PERMISSION_GRANTED

    private fun openDeveloperSettings(): Boolean {
        val candidates = listOf(
            Intent(Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS),
            Intent(Settings.ACTION_SETTINGS),
        )
        for (intent in candidates) {
            try {
                startActivity(intent)
                return true
            } catch (_: Exception) {
            }
        }
        return false
    }

    // -- profile file / QR / share -------------------------------------

    private var fileResult: MethodChannel.Result? = null
    private var exportText: String = ""

    /** SAF picker: user chooses a .txt/.json profile file to import. */
    private fun importProfilesFile(result: MethodChannel.Result) {
        fileResult = result
        val intent = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = "*/*"
            putExtra(
                Intent.EXTRA_MIME_TYPES,
                arrayOf("text/plain", "application/json", "*/*"),
            )
        }
        try {
            @Suppress("DEPRECATION")
            startActivityForResult(intent, IMPORT_FILE_REQUEST)
        } catch (e: Exception) {
            fileResult = null
            result.error("IMPORT_FAILED", e.message, null)
        }
    }

    /** SAF create: user chooses where the profile file is saved. */
    private fun exportProfilesFile(text: String, result: MethodChannel.Result) {
        fileResult = result
        exportText = text
        val intent = Intent(Intent.ACTION_CREATE_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = "text/plain"
            putExtra(Intent.EXTRA_TITLE, "tipfree-xray-profiles.txt")
        }
        try {
            @Suppress("DEPRECATION")
            startActivityForResult(intent, EXPORT_FILE_REQUEST)
        } catch (e: Exception) {
            fileResult = null
            result.error("EXPORT_FAILED", e.message, null)
        }
    }

    /** Share profiles as a .txt file through the system share sheet. */
    private fun shareProfiles(text: String, result: MethodChannel.Result) {
        try {
            val dir = File(cacheDir, "profiles").apply { mkdirs() }
            val file = File(dir, "tipfree-xray-profiles.txt")
            file.writeText(text, Charsets.UTF_8)
            val uri = FileProvider.getUriForFile(
                this, "$packageName.fileprovider", file,
            )
            val intent = Intent(Intent.ACTION_SEND).apply {
                type = "text/plain"
                putExtra(Intent.EXTRA_STREAM, uri)
                putExtra(Intent.EXTRA_TEXT, text)
                putExtra(Intent.EXTRA_SUBJECT, "TipFree Xray profiles")
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            startActivity(Intent.createChooser(intent, "TipFree Xray profiles"))
            result.success(true)
        } catch (e: Exception) {
            result.error("SHARE_FAILED", e.message, null)
        }
    }

    private fun scanQr(result: MethodChannel.Result) {
        fileResult = result
        try {
            @Suppress("DEPRECATION")
            startActivityForResult(
                Intent(this, QrScanActivity::class.java), QR_SCAN_REQUEST,
            )
        } catch (e: Exception) {
            fileResult = null
            result.error("QR_FAILED", e.message, null)
        }
    }

    /** Render [text] as a QR PNG (base64) for profile sharing. */
    private fun qrBitmap(text: String, result: MethodChannel.Result) {
        Thread {
            val encoded = runCatching {
                val matrix = com.google.zxing.qrcode.QRCodeWriter().encode(
                    text, com.google.zxing.BarcodeFormat.QR_CODE, 720, 720,
                )
                val bitmap = Bitmap.createBitmap(
                    matrix.width, matrix.height, Bitmap.Config.ARGB_8888,
                )
                for (x in 0 until matrix.width) {
                    for (y in 0 until matrix.height) {
                        bitmap.setPixel(
                            x, y,
                            if (matrix[x, y]) Color.BLACK else Color.WHITE,
                        )
                    }
                }
                val baos = ByteArrayOutputStream()
                bitmap.compress(Bitmap.CompressFormat.PNG, 100, baos)
                Base64.encodeToString(baos.toByteArray(), Base64.NO_WRAP)
            }.getOrNull()
            runOnUiThread {
                if (encoded == null) {
                    result.error("QR_FAILED", "could not render QR", null)
                } else {
                    result.success(encoded)
                }
            }
        }.start()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        val action = intent.action?.takeIf {
            it == LaunchActions.ACTION_CONNECT ||
                it == LaunchActions.ACTION_TOGGLE
        } ?: return
        pendingLaunchAction = action
        runOnUiThread { channel?.invokeMethod("launchAction", action) }
    }

    /** Launchable apps with real name + icon for the split picker. */
    private fun listLauncherApps(): List<Map<String, Any?>> {
        val pm = packageManager
        val intent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        val seen = mutableSetOf<String>()
        val out = mutableListOf<Map<String, Any?>>()
        for (info in pm.queryIntentActivities(intent, 0)) {
            val pkg = info.activityInfo.packageName
            if (pkg == packageName || !seen.add(pkg)) continue
            val icon = runCatching {
                val d = info.loadIcon(pm)
                val bmp = Bitmap.createBitmap(96, 96, Bitmap.Config.ARGB_8888)
                val canvas = Canvas(bmp)
                d.setBounds(0, 0, 96, 96)
                d.draw(canvas)
                val baos = ByteArrayOutputStream()
                bmp.compress(Bitmap.CompressFormat.PNG, 100, baos)
                Base64.encodeToString(baos.toByteArray(), Base64.NO_WRAP)
            }.getOrNull()
            out.add(
                mapOf(
                    "name" to info.loadLabel(pm).toString(),
                    "id" to pkg,
                    "icon" to icon,
                ),
            )
        }
        return out.sortedBy { (it["name"] as String).lowercase() }
    }

    private fun requestNotificationPermission(): Boolean {
        if (Build.VERSION.SDK_INT < 33) return true
        if (checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) ==
            PackageManager.PERMISSION_GRANTED
        ) return true
        requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 7271)
        return false
    }

    /** MIUI/HyperOS battery guidance target; never forced. */
    private fun openBatterySettings(): Boolean {
        val candidates = listOf(
            Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS),
            Intent(
                Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                Uri.parse("package:$packageName"),
            ),
        )
        for (intent in candidates) {
            try {
                startActivity(intent)
                return true
            } catch (_: Exception) {
            }
        }
        return false
    }

    private var consentResult: MethodChannel.Result? = null

    /**
     * Open the official Drive update download in the browser. TipFree
     * deliberately holds no REQUEST_INSTALL_PACKAGES permission and never
     * installs packages itself (Play Protect dropper signal); the browser
     * is the install source and Android shows its normal consent flow.
     * Only the fixed Drive download host is accepted.
     */
    private fun openUpdateDownload(url: String, result: MethodChannel.Result) {
        try {
            val uri = Uri.parse(url)
            require(uri.scheme == "https" &&
                uri.host == "drive.usercontent.google.com") {
                "update URL host not allowed"
            }
            startActivity(Intent(Intent.ACTION_VIEW, uri).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            })
            result.success(true)
        } catch (e: Exception) {
            result.error("OPEN_UPDATE_FAILED", e.message, null)
        }
    }

    /**
     * Write the (already redacted) log to a cache .txt file and open the
     * system share sheet. Returns null on success (sheet opened).
     */
    private fun shareLog(filename: String, text: String, result: MethodChannel.Result) {
        try {
            val safeName = File(filename).name.ifBlank { "tipstopnetwork-log.txt" }
            val dir = File(cacheDir, "logs").apply { mkdirs() }
            val file = File(dir, safeName)
            file.writeText(text, Charsets.UTF_8)
            val uri = FileProvider.getUriForFile(
                this, "$packageName.fileprovider", file,
            )
            val intent = Intent(Intent.ACTION_SEND).apply {
                type = "text/plain"
                putExtra(Intent.EXTRA_STREAM, uri)
                putExtra(Intent.EXTRA_SUBJECT, safeName)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            startActivity(Intent.createChooser(intent, safeName))
            result.success(null)
        } catch (e: Exception) {
            result.error("SHARE_LOG_FAILED", e.message, null)
        }
    }

    /** Real Android VPN consent flow; Dart asks before connect. */
    private fun requestVpnConsent(result: MethodChannel.Result) {
        val intent = VpnService.prepare(this)
        if (intent == null) {
            result.success(true)
            return
        }
        consentResult = result
        @Suppress("DEPRECATION")
        startActivityForResult(intent, VPN_CONSENT_REQUEST)
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == VPN_CONSENT_REQUEST) {
            consentResult?.success(resultCode == RESULT_OK)
            consentResult = null
        }
        if (requestCode == IMPORT_FILE_REQUEST) {
            val pending = fileResult
            fileResult = null
            val uri = data?.data
            if (resultCode != RESULT_OK || uri == null) {
                pending?.success(null)
            } else {
                Thread {
                    val text = runCatching {
                        contentResolver.openInputStream(uri)
                            ?.bufferedReader()?.readText()
                    }.getOrNull()
                    runOnUiThread { pending?.success(text) }
                }.start()
            }
        }
        if (requestCode == EXPORT_FILE_REQUEST) {
            val pending = fileResult
            fileResult = null
            val uri = data?.data
            if (resultCode != RESULT_OK || uri == null) {
                pending?.success(false)
            } else {
                Thread {
                    val ok = runCatching {
                        contentResolver.openOutputStream(uri)?.use {
                            it.write(exportText.toByteArray(Charsets.UTF_8))
                        }
                        true
                    }.getOrDefault(false)
                    runOnUiThread { pending?.success(ok) }
                }.start()
            }
        }
        if (requestCode == QR_SCAN_REQUEST) {
            val pending = fileResult
            fileResult = null
            pending?.success(
                if (resultCode == RESULT_OK) {
                    data?.getStringExtra(QrScanActivity.EXTRA_RESULT)
                } else {
                    null
                },
            )
        }
    }

    override fun onDestroy() {
        // Release handler resources (executor). This must NOT tear down a
        // running VPN tunnel: TipsVpnService owns the TUN and outlives the
        // Activity. Engine stop is an explicit channel call from Dart.
        engineHandler?.dispose()
        engineHandler = null
        super.onDestroy()
    }

    companion object {
        /** Must match the Dart side and the Windows runner exactly. */
        const val ENGINE_CHANNEL = "tipstopnetwork/engine"
        private const val VPN_CONSENT_REQUEST = 7271
        private const val IMPORT_FILE_REQUEST = 7277
        private const val EXPORT_FILE_REQUEST = 7278
        private const val QR_SCAN_REQUEST = 7279
    }
}
