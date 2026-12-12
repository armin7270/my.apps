package com.tipstopnetwork.app.engine.panel

import android.content.Context
import com.tipstopnetwork.app.logging.AppLogRepository
import com.tipstopnetwork.app.logging.LogSource
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.time.Instant
import java.time.temporal.ChronoUnit

/**
 * Network side of TIP Panel: subscription refresh + Cloudflare worker usage.
 * Uses HttpURLConnection, the HTTP client the rest of the app already uses.
 *
 * Privacy: subscription URLs carry the panel's secure path (a full-access
 * key) and the CF token is a credential — neither is ever logged. Log lines
 * carry only counts and the non-reversible source key.
 */
object PanelFetcher {
    const val STALE_MS = 6L * 60L * 60L * 1000L
    private const val MAX_PAYLOAD_BYTES = 8 * 1024 * 1024
    private const val TIMEOUT_MS = 20_000

    /** True when any subscription is missing a fetch or older than [STALE_MS]. */
    fun isStale(state: PanelState, nowMs: Long = System.currentTimeMillis()): Boolean =
        state.subscriptions.isNotEmpty() &&
            state.subscriptions.any { nowMs - it.lastFetchedAtMs > STALE_MS }

    /**
     * Refreshes every subscription. A failed source keeps its last-good
     * configs; only its error line changes. Selection is preserved when the
     * selected config still exists, otherwise the first config is selected.
     */
    suspend fun refresh(context: Context): PanelState = withContext(Dispatchers.IO) {
        val store = PanelStore.get(context)
        val before = store.snapshot()
        if (before.subscriptions.isEmpty()) return@withContext before
        store.update { it.copy(refreshing = true, refreshError = "") }
        var firstError = ""
        val nextSubs = mutableListOf<PanelSubscription>()
        val nextConfigs = mutableListOf<PanelConfig>()
        for (sub in before.subscriptions) {
            val key = PanelStore.sourceKey(sub.url)
            try {
                val payload = fetchText(sub.url)
                val parsed = PanelSubscriptionParser.parse(payload, key)
                if (parsed.configs.isEmpty()) {
                    throw IOException("No usable configs in subscription")
                }
                nextConfigs += parsed.configs
                nextSubs += sub.copy(
                    lastFetchedAtMs = System.currentTimeMillis(),
                    lastError = "",
                    configCount = parsed.configs.size,
                )
                AppLogRepository.info(
                    LogSource.SERVICE,
                    "[PANEL] subscription $key refreshed: ${parsed.configs.size} configs" +
                        if (parsed.invalidCount > 0) " (${parsed.invalidCount} skipped)" else "",
                )
            } catch (cancelled: CancellationException) {
                store.update { it.copy(refreshing = false) }
                throw cancelled
            } catch (error: Throwable) {
                val detail = (error.message ?: error.javaClass.simpleName).take(140)
                if (firstError.isBlank()) firstError = detail
                // Last-good configs for this source survive a failed refresh.
                nextConfigs += before.configs.filter { it.sourceKey == key }
                nextSubs += sub.copy(lastError = detail)
                AppLogRepository.warning(
                    LogSource.SERVICE,
                    "[PANEL] subscription $key refresh failed: $detail",
                )
            }
        }
        // Hand-pasted configs are not subscription-owned: refresh keeps them.
        nextConfigs += before.configs.filter { it.isManual }
        val deduped = nextConfigs.distinctBy { it.id }.take(PanelStore.MAX_STORED_CONFIGS)
        store.update { state ->
            state.copy(
                subscriptions = nextSubs,
                configs = deduped,
                selectedId = deduped.firstOrNull { it.id == state.selectedId }?.id
                    ?: deduped.firstOrNull()?.id.orEmpty(),
                refreshing = false,
                refreshError = firstError,
            )
        }
        store.snapshot()
    }

    /** Adds a subscription URL (deduplicated) without fetching yet. */
    fun addSubscription(context: Context, rawUrl: String): Boolean {
        val url = rawUrl.trim()
        if (!url.startsWith("https://", ignoreCase = true) &&
            !url.startsWith("http://", ignoreCase = true)
        ) {
            return false
        }
        // Bare BPB panel URL (origin/securePath, from the wizard):
        // derive its subscription endpoints automatically.
        val urls = if (url.contains("/sub/")) listOf(url) else listOf(
            url.trimEnd('/') + "/sub/normal",
            url.trimEnd('/') + "/sub/warp",
        )
        val store = PanelStore.get(context)
        val existing = store.snapshot().subscriptions.map { it.url }.toSet()
        val fresh = urls.filter { it !in existing }
        if (fresh.isNotEmpty()) {
            store.update { state ->
                state.copy(subscriptions = state.subscriptions + fresh.map { PanelSubscription(url = it) })
            }
            AppLogRepository.info(
                LogSource.SERVICE,
                "[PANEL] panel URL accepted; ${urls.size} subscription endpoint(s) derived",
            )
        }
        return true
    }

    fun removeSubscription(context: Context, url: String) {
        val store = PanelStore.get(context)
        val key = PanelStore.sourceKey(url)
        store.update { state ->
            val configs = state.configs.filter { it.sourceKey != key }
            state.copy(
                subscriptions = state.subscriptions.filter { it.url != url },
                configs = configs,
                selectedId = configs.firstOrNull { it.id == state.selectedId }?.id
                    ?: configs.firstOrNull()?.id.orEmpty(),
            )
        }
    }

    /**
     * Imports configs pasted by hand (raw URI lines, a Base64 blob, Xray or
     * sing-box JSON, WireGuard .conf). Stored under the manual source key so
     * subscription refresh never wipes them. Returns (added, invalid).
     * The pasted text itself is never logged — counts only.
     */
    fun importManual(context: Context, text: String): Pair<Int, Int> {
        val parsed = PanelSubscriptionParser.parse(text, PanelStore.MANUAL_SOURCE_KEY)
        if (parsed.configs.isEmpty()) return 0 to parsed.invalidCount
        val store = PanelStore.get(context)
        var added = 0
        store.update { state ->
            val known = state.configs.mapTo(hashSetOf()) { it.id }
            val fresh = parsed.configs.filter { it.id !in known }
            added = fresh.size
            val configs = (state.configs + fresh).take(PanelStore.MAX_STORED_CONFIGS)
            state.copy(
                configs = configs,
                selectedId = state.selectedId.ifBlank { configs.firstOrNull()?.id.orEmpty() },
            )
        }
        AppLogRepository.info(
            LogSource.SERVICE,
            "[PANEL] manual import: $added added, ${parsed.invalidCount} skipped",
        )
        return added to parsed.invalidCount
    }

    /** Removes one hand-pasted config (subscription configs are untouched). */
    fun removeManualConfig(context: Context, configId: String) {
        val store = PanelStore.get(context)
        store.update { state ->
            val configs = state.configs.filterNot { it.id == configId && it.isManual }
            state.copy(
                configs = configs,
                selectedId = configs.firstOrNull { it.id == state.selectedId }?.id
                    ?: configs.firstOrNull()?.id.orEmpty(),
            )
        }
    }

    /** Removes every hand-pasted config. */
    fun clearManual(context: Context) {
        val store = PanelStore.get(context)
        store.update { state ->
            val configs = state.configs.filterNot { it.isManual }
            state.copy(
                configs = configs,
                selectedId = configs.firstOrNull { it.id == state.selectedId }?.id
                    ?: configs.firstOrNull()?.id.orEmpty(),
            )
        }
    }

    /**
     * Cloudflare Workers requests in the last 24h vs the 100K free cap —
     * the BPB-VPN usage-card query (workersInvocationsAdaptive), reimplemented.
     * The token goes only to api.cloudflare.com and is never logged.
     */
    suspend fun refreshUsage(context: Context): PanelState = withContext(Dispatchers.IO) {
        val store = PanelStore.get(context)
        val state = store.snapshot()
        val token = store.cfToken()
        if (token.isBlank() || state.cfAccountId.isBlank()) return@withContext state
        store.update { it.copy(usageLoading = true, usageError = "") }
        try {
            val end = Instant.now()
            val start = end.minus(24, ChronoUnit.HOURS)
            val query = """
                query GetUsage(${'$'}accountTag: String!, ${'$'}scriptName: String!, ${'$'}start: String!, ${'$'}end: String!) {
                  viewer {
                    accounts(filter: { accountTag: ${'$'}accountTag }) {
                      total: workersInvocationsAdaptive(limit: 100, filter: { datetime_geq: ${'$'}start, datetime_leq: ${'$'}end }) {
                        sum { requests }
                      }
                      worker: workersInvocationsAdaptive(
                        limit: 100
                        filter: { scriptName: ${'$'}scriptName, datetime_geq: ${'$'}start, datetime_leq: ${'$'}end }
                      ) {
                        sum { requests }
                      }
                    }
                  }
                }
            """.trimIndent()
            val body = JSONObject()
                .put("query", query)
                .put(
                    "variables",
                    JSONObject()
                        .put("accountTag", state.cfAccountId.trim())
                        .put("scriptName", state.cfWorkerName.trim())
                        .put("start", start.toString())
                        .put("end", end.toString()),
                )
                .toString()
            val response = postJson(
                "https://api.cloudflare.com/client/v4/graphql",
                body,
                token,
            )
            val json = JSONObject(response)
            val errors = json.optJSONArray("errors")
            if (errors != null && errors.length() > 0) {
                val message = errors.optJSONObject(0)?.optString("message").orEmpty()
                throw IOException(message.ifBlank { "Cloudflare usage query failed" })
            }
            val account = json.optJSONObject("data")
                ?.optJSONObject("viewer")
                ?.optJSONArray("accounts")
                ?.optJSONObject(0)
                ?: throw IOException("No usage data for this account")
            fun sum(key: String): Long {
                val rows = account.optJSONArray(key) ?: return 0L
                var total = 0L
                for (i in 0 until rows.length()) {
                    total += rows.optJSONObject(i)
                        ?.optJSONObject("sum")
                        ?.optLong("requests") ?: 0L
                }
                return total
            }
            val usage = PanelUsage(
                totalRequests24h = sum("total"),
                workerRequests24h = sum("worker"),
                fetchedAtMs = System.currentTimeMillis(),
            )
            store.update { it.copy(usage = usage, usageLoading = false, usageError = "") }
            AppLogRepository.info(
                LogSource.SERVICE,
                "[PANEL] worker usage 24h total=${usage.totalRequests24h} " +
                    "worker=${usage.workerRequests24h} cap=${PanelUsage.FREE_DAILY_CAP}",
            )
        } catch (cancelled: CancellationException) {
            store.update { it.copy(usageLoading = false) }
            throw cancelled
        } catch (error: Throwable) {
            val detail = (error.message ?: error.javaClass.simpleName).take(140)
            store.update { it.copy(usageLoading = false, usageError = detail) }
            AppLogRepository.warning(LogSource.SERVICE, "[PANEL] usage refresh failed: $detail")
        }
        store.snapshot()
    }

    private fun fetchText(url: String): String {
        val connection = (URL(url).openConnection() as HttpURLConnection).apply {
            connectTimeout = TIMEOUT_MS
            readTimeout = TIMEOUT_MS
            instanceFollowRedirects = true
            setRequestProperty("User-Agent", "TipsTopNetwork")
            setRequestProperty("Accept", "*/*")
        }
        try {
            val code = connection.responseCode
            if (code !in 200..299) throw IOException("HTTP $code")
            val bytes = connection.inputStream.use { input ->
                val buffer = ByteArray(64 * 1024)
                val out = java.io.ByteArrayOutputStream()
                while (true) {
                    val read = input.read(buffer)
                    if (read < 0) break
                    out.write(buffer, 0, read)
                    if (out.size() > MAX_PAYLOAD_BYTES) {
                        throw IOException("Subscription payload too large")
                    }
                }
                out.toByteArray()
            }
            return bytes.toString(Charsets.UTF_8)
        } finally {
            connection.disconnect()
        }
    }

    private fun postJson(url: String, body: String, bearerToken: String): String {
        val connection = (URL(url).openConnection() as HttpURLConnection).apply {
            connectTimeout = TIMEOUT_MS
            readTimeout = TIMEOUT_MS
            requestMethod = "POST"
            doOutput = true
            setRequestProperty("Authorization", "Bearer $bearerToken")
            setRequestProperty("Content-Type", "application/json")
            setRequestProperty("User-Agent", "TipsTopNetwork")
        }
        try {
            connection.outputStream.use { it.write(body.toByteArray(Charsets.UTF_8)) }
            val code = connection.responseCode
            val stream = if (code in 200..299) connection.inputStream else connection.errorStream
            val text = stream?.bufferedReader()?.use { it.readText() }.orEmpty()
            if (code !in 200..299 && text.isBlank()) throw IOException("HTTP $code")
            return text
        } finally {
            connection.disconnect()
        }
    }
}
