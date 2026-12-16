package ir.tipstopnetwork.app

import android.content.Intent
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
        EngineRegistry.register(DirectEngine(applicationContext))
        val handler = EngineChannelHandler(applicationContext)
        engineHandler = handler
        MethodChannel(
            flutterEngine.dartExecutor.binaryMessenger,
            ENGINE_CHANNEL,
        ).setMethodCallHandler { call, result ->
            if (call.method == "requestVpnConsent") {
                requestVpnConsent(result)
            } else {
                handler.onMethodCall(call, result)
            }
        }
    }

    private var consentResult: MethodChannel.Result? = null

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
