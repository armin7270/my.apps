package com.tipstopnetwork.app.engine.foxy

import android.content.Context
import android.content.Intent
import android.net.Uri
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/**
 * Mozilla VPN sign-in in the installed Firefox browser (or the default browser), the way
 * Mozilla's own Android client does it (mozilla-vpn-client AndroidAuthenticationListener +
 * TaskAuthenticate): open `vpn.mozilla.org/api/v2/vpn/login/android?code_challenge=…` outside the
 * app, Mozilla finishes at the deep link `mozilla-vpn://login/success?code=…`, and the code is
 * exchanged with PKCE at `/api/v2/vpn/login/verify`. The browser reaches Mozilla with its own
 * network stack, which works where the in-app WebView is filtered.
 */
object MozillaBrowserLogin {
    private const val PREFS = "mozvpn_browser_login_v1"
    private const val KEY_VERIFIER = "verifier"
    private const val KEY_AT = "at"
    private const val MAX_AGE_MS = 30 * 60_000L
    val FIREFOX_PACKAGES = listOf("org.mozilla.firefox", "org.mozilla.firefox_beta", "org.mozilla.fenix", "org.mozilla.focus")

    sealed class State {
        object Idle : State()
        object WaitingForBrowser : State()
        object Exchanging : State()
        object Done : State()
        data class Failed(val message: String) : State()
    }

    private val mutable = MutableStateFlow<State>(State.Idle)
    val state: StateFlow<State> = mutable.asStateFlow()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    /** The code from `mozilla-vpn://login/success?code=…`, or null for any other link. Pure. */
    fun codeFromDeepLink(uri: String?): String? {
        val u = runCatching { java.net.URI(uri ?: return null) }.getOrNull() ?: return null
        if (!u.scheme.equals("mozilla-vpn", ignoreCase = true)) return null
        if (!u.authority.equals("login", ignoreCase = true)) return null
        if (u.path?.trimEnd('/') != "/success") return null
        return u.rawQuery.orEmpty().split('&').firstNotNullOfOrNull { part ->
            val kv = part.split('=', limit = 2)
            if (kv.size == 2 && kv[0] == "code") java.net.URLDecoder.decode(kv[1], "UTF-8").takeIf { it.isNotBlank() && it.length <= 512 } else null
        }
    }

    /** Opens the sign-in page in Firefox when installed, else in the default browser. */
    fun start(context: Context): Boolean {
        val verifier = MozillaWg.newVerifier()
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putString(KEY_VERIFIER, verifier).putLong(KEY_AT, System.currentTimeMillis()).commit()
        val url = Uri.parse(MozillaWg.loginUrl(verifier) + "&utm_medium=vpn-client&utm_source=android-customtab-flow")
        val pm = context.packageManager
        val firefox = FIREFOX_PACKAGES.firstOrNull { pkg -> runCatching { pm.getPackageInfo(pkg, 0) }.isSuccess }
        val intent = Intent(Intent.ACTION_VIEW, url).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        if (firefox != null) intent.setPackage(firefox)
        val ok = runCatching { context.startActivity(intent) }.recoverCatching {
            context.startActivity(Intent(Intent.ACTION_VIEW, url).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        }.isSuccess
        log("browser sign-in opened in ${if (firefox != null) "Firefox" else "default browser"}: $ok")
        mutable.value = if (ok) State.WaitingForBrowser else State.Failed("مرورگری برای باز کردن صفحه‌ی ورود پیدا نشد.")
        return ok
    }

    /** Called by MainActivity for every incoming intent; true when it was the sign-in deep link. */
    fun handle(context: Context, intent: Intent?): Boolean {
        val code = codeFromDeepLink(intent?.dataString) ?: return false
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val verifier = prefs.getString(KEY_VERIFIER, null)
        val at = prefs.getLong(KEY_AT, 0L)
        prefs.edit().clear().apply()
        if (verifier.isNullOrBlank() || System.currentTimeMillis() - at > MAX_AGE_MS) {
            log("deep link without a pending sign-in")
            mutable.value = State.Failed("این ورود منقضی شده؛ دوباره «ورود با مرورگر Firefox» را بزن.")
            return true
        }
        log("deep link received; exchanging code")
        mutable.value = State.Exchanging
        val app = context.applicationContext
        scope.launch {
            runCatching { MozillaReach.prepare() }
            val r = MozillaVpnAccount.get(app).completeLogin(code, verifier)
            log("code exchange: ${if (r.isSuccess) "ok" else r.exceptionOrNull()?.javaClass?.simpleName}")
            mutable.value = r.fold({ State.Done }, { State.Failed("ورود Mozilla VPN کامل نشد: ${FoxyErrors.persian(it)}") })
        }
        return true
    }

    fun reset() { mutable.value = State.Idle }

    private fun log(line: String) = runCatching {
        com.tipstopnetwork.app.logging.AppLogRepository.info(com.tipstopnetwork.app.logging.LogSource.SERVICE, "[MOZVPN] $line")
    }
}
