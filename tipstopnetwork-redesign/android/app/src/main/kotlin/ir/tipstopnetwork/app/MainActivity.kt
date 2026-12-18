package ir.tipstopnetwork.app

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Canvas
import android.net.Uri
import android.os.Build
import android.provider.Settings
import android.util.Base64
import java.io.ByteArrayOutputStream
import androidx.core.content.FileProvider
import java.io.File
import android.net.VpnService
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

    override fun configureFlutterEngine(flutterEngine: FlutterEngine) {
        super.configureFlutterEngine(flutterEngine)
        CrashLog.install(applicationContext)
        requestNotificationPermission()
        // Register once per process: re-registering on Activity recreation
        // replaced the live engine (worker/TUN up, new instance idle) and
        // desynced the UI from the real VPN state.
        if (EngineRegistry.get("tip_direct") == null) {
            val direct = DirectEngine(applicationContext)
            EngineRegistry.register(direct)
            // TIP PoW chains Psiphon over the same outer core instance
            // (ownership-counted so Auto race losers cannot kill it).
            EngineRegistry.register(PowEngine(applicationContext, direct))
            EngineRegistry.register(TorEngine(applicationContext))
            EngineRegistry.register(GephEngine(applicationContext))
            EngineRegistry.register(CleanIpEngine(applicationContext, direct))
            EngineRegistry.register(GameDnsEngine(applicationContext))
            // Prototype engines (2026-12-19, manual-only, not in Auto):
            // TIP Front = direct Psiphon fronted-meek, TIP Conduit =
            // inproxy client. Same Psiphon core/IPC as PoW, no WARP.
            EngineRegistry.register(
                PowEngine(applicationContext, null, PowEngine.Mode.FRONT),
            )
            EngineRegistry.register(
                PowEngine(applicationContext, null, PowEngine.Mode.CONDUIT),
            )
            // TIP Front CDN = Akamai/Fastly-style CDN-fronting
            // prototype (custom GPL core built in CI, built-in live
            // edge scan, manual-only, not in Auto).
            EngineRegistry.register(
                PowEngine(applicationContext, null, PowEngine.Mode.FRONT_CDN),
            )
        }
        val handler = EngineChannelHandler(applicationContext)
        engineHandler = handler
        val channel = MethodChannel(
            flutterEngine.dartExecutor.binaryMessenger,
            ENGINE_CHANNEL,
        )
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
                SplitKill.setSplitPackages(applicationContext, pkgs)
                result.success(true)
            } else if (call.method == "listSplitCandidates") {
                Thread {
                    val apps = listLauncherApps()
                    runOnUiThread { result.success(apps) }
                }.start()
            } else if (call.method == "getKillSwitch") {
                result.success(SplitKill.killSwitch(applicationContext))
            } else if (call.method == "setKillSwitch") {
                val on = call.argument<Boolean>("on") ?: false
                SplitKill.setKillSwitch(applicationContext, on)
                if (!on) TipsVpnService.instance?.disengageKillSwitch()
                result.success(true)
            } else if (call.method == "killSwitchEngage") {
                if (SplitKill.killSwitch(applicationContext)) {
                    val svc = Intent(applicationContext, TipsVpnService::class.java)
                        .setAction(TipsVpnService.ACTION_KILL_ENGAGE)
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                        startForegroundService(svc)
                    } else {
                        startService(svc)
                    }
                    result.success(true)
                } else {
                    result.success(false)
                }
            } else if (call.method == "killSwitchBlocking") {
                result.success(TipsVpnService.instance?.killSwitchBlocking == true)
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
            } else if (call.method == "installApk") {
                installApk(call.argument<String>("path") ?: "", result)
            } else if (call.method == "shareLog") {
                shareLog(
                    call.argument<String>("filename") ?: "tipstopnetwork-log.txt",
                    call.argument<String>("text") ?: "",
                    result,
                )
            } else {
                handler.onMethodCall(call, result)
            }
        }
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

    /** Hand a verified update APK (cache/updates) to the system installer. */
    private fun installApk(path: String, result: MethodChannel.Result) {
        try {
            var file = File(path)
            require(file.isFile) { "update APK missing" }
            val updatesDir = File(cacheDir, "updates").apply { mkdirs() }
            if (!file.canonicalPath.startsWith(updatesDir.canonicalPath)) {
                val dest = File(updatesDir, file.name)
                file.inputStream().use { input ->
                    dest.outputStream().use { input.copyTo(it) }
                }
                file = dest
            }
            val uri = FileProvider.getUriForFile(
                this, "$packageName.fileprovider", file,
            )
            val intent = Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(uri, "application/vnd.android.package-archive")
                addFlags(
                    Intent.FLAG_GRANT_READ_URI_PERMISSION or
                        Intent.FLAG_ACTIVITY_NEW_TASK,
                )
            }
            startActivity(intent)
            result.success(true)
        } catch (e: Exception) {
            result.error("INSTALL_FAILED", e.message, null)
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
    }
}
