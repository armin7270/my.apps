package com.tipstopnetwork.app.engine.panel

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONArray
import org.json.JSONObject
import java.security.MessageDigest

/**
 * Persistence for TIP Panel: subscription URLs, imported configs, selection,
 * and the optional Cloudflare usage credentials. Everything lives in
 * app-private SharedPreferences; subscription URLs and the CF token are
 * never logged anywhere.
 */
class PanelStore private constructor(context: Context) {
    private val prefs = context.applicationContext
        .getSharedPreferences(PREFS, Context.MODE_PRIVATE)
    private val mutable = MutableStateFlow(load())
    val state: StateFlow<PanelState> = mutable.asStateFlow()

    fun snapshot(): PanelState = mutable.value

    @Synchronized
    fun update(transform: (PanelState) -> PanelState) {
        val next = transform(mutable.value)
        mutable.value = next
        persist(next)
    }

    /** CF token is kept out of [PanelState] so it can never ride into UI/logs. */
    fun cfToken(): String = prefs.getString(KEY_CF_TOKEN, "").orEmpty()

    @Synchronized
    fun saveCfToken(token: String) {
        prefs.edit().putString(KEY_CF_TOKEN, token.trim()).apply()
        val next = mutable.value.copy(hasCfToken = token.isNotBlank())
        mutable.value = next
        persist(next)
    }

    private fun load(): PanelState {
        val subs = runCatching {
            val array = JSONArray(prefs.getString(KEY_SUBS, "[]").orEmpty())
            List(array.length()) { i ->
                val o = array.getJSONObject(i)
                PanelSubscription(
                    url = o.optString("url"),
                    lastFetchedAtMs = o.optLong("fetchedAt"),
                    lastError = o.optString("error"),
                    configCount = o.optInt("count"),
                )
            }.filter { it.url.isNotBlank() }
        }.getOrDefault(emptyList())
        val configs = runCatching {
            val array = JSONArray(prefs.getString(KEY_CONFIGS, "[]").orEmpty())
            List(array.length()) { i ->
                val o = array.getJSONObject(i)
                val protocol = PanelProtocol.fromWire(o.optString("protocol")) ?: return@List null
                PanelConfig(
                    id = o.optString("id"),
                    name = o.optString("name"),
                    protocol = protocol,
                    rawUri = o.optString("rawUri"),
                    outboundJson = o.optString("outbound"),
                    serverHost = o.optString("host"),
                    serverPort = o.optInt("port"),
                    sourceKey = o.optString("source"),
                )
            }.filterNotNull().filter { it.id.isNotBlank() && it.outboundJson.isNotBlank() }
        }.getOrDefault(emptyList())
        val usage = runCatching {
            val raw = prefs.getString(KEY_USAGE, "").orEmpty()
            if (raw.isBlank()) null else JSONObject(raw).let {
                PanelUsage(
                    totalRequests24h = it.optLong("total"),
                    workerRequests24h = it.optLong("worker"),
                    fetchedAtMs = it.optLong("at"),
                )
            }
        }.getOrNull()
        return PanelState(
            subscriptions = subs,
            configs = configs,
            selectedId = prefs.getString(KEY_SELECTED, "").orEmpty(),
            cfAccountId = prefs.getString(KEY_CF_ACCOUNT, "").orEmpty(),
            cfWorkerName = prefs.getString(KEY_CF_WORKER, "").orEmpty(),
            hasCfToken = cfToken().isNotBlank(),
            usage = usage,
        )
    }

    private fun persist(state: PanelState) {
        val subs = JSONArray()
        state.subscriptions.forEach { sub ->
            subs.put(
                JSONObject()
                    .put("url", sub.url)
                    .put("fetchedAt", sub.lastFetchedAtMs)
                    .put("error", sub.lastError)
                    .put("count", sub.configCount),
            )
        }
        val configs = JSONArray()
        state.configs.take(MAX_STORED_CONFIGS).forEach { config ->
            configs.put(
                JSONObject()
                    .put("id", config.id)
                    .put("name", config.name)
                    .put("protocol", config.protocol.wireName)
                    .put("rawUri", config.rawUri)
                    .put("outbound", config.outboundJson)
                    .put("host", config.serverHost)
                    .put("port", config.serverPort)
                    .put("source", config.sourceKey),
            )
        }
        val editor = prefs.edit()
            .putString(KEY_SUBS, subs.toString())
            .putString(KEY_CONFIGS, configs.toString())
            .putString(KEY_SELECTED, state.selectedId)
            .putString(KEY_CF_ACCOUNT, state.cfAccountId)
            .putString(KEY_CF_WORKER, state.cfWorkerName)
        state.usage?.let { usage ->
            editor.putString(
                KEY_USAGE,
                JSONObject()
                    .put("total", usage.totalRequests24h)
                    .put("worker", usage.workerRequests24h)
                    .put("at", usage.fetchedAtMs)
                    .toString(),
            )
        }
        editor.apply()
    }

    companion object {
        private const val PREFS = "panel_engine_v1"
        private const val KEY_SUBS = "subscriptions"
        private const val KEY_CONFIGS = "configs"
        private const val KEY_SELECTED = "selected_id"
        private const val KEY_CF_TOKEN = "cf_token"
        private const val KEY_CF_ACCOUNT = "cf_account_id"
        private const val KEY_CF_WORKER = "cf_worker_name"
        private const val KEY_USAGE = "usage_cache"
        const val MAX_STORED_CONFIGS = 2_000

        /** Source key for configs pasted by hand on the Panel page. They are
         * not tied to any subscription, so refresh never wipes them. */
        const val MANUAL_SOURCE_KEY = "manual"

        @Volatile private var instance: PanelStore? = null

        fun get(context: Context): PanelStore = instance ?: synchronized(this) {
            instance ?: PanelStore(context.applicationContext).also { instance = it }
        }

        /** Non-reversible key for a subscription URL (safe to store/log). */
        fun sourceKey(url: String): String = sha256Hex(url.trim()).take(16)

        fun configId(sourceKey: String, material: String): String =
            "panel:" + sha256Hex("$sourceKey|$material").take(24)

        private fun sha256Hex(value: String): String =
            MessageDigest.getInstance("SHA-256")
                .digest(value.toByteArray(Charsets.UTF_8))
                .joinToString("") { "%02x".format(it) }
    }
}
