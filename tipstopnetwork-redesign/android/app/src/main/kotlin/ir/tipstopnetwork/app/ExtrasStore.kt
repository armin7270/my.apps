package ir.tipstopnetwork.app

import android.content.Context
import android.net.TrafficStats
import android.os.Process
import org.json.JSONObject
import java.util.Calendar

/**
 * Persisted settings for the 3.0.25 extras (LAN share, tracker
 * blocklist, boot auto-connect, GPS spoof, pause deadline, ECH key
 * cache) plus the monthly traffic ledger. Same durability contract
 * as SplitKill/EngineSettings: commit(), never apply(), so closing
 * the app right after a toggle cannot lose it (Armin, 2026-12-20).
 */
object ExtrasStore {
    private const val PREFS = "tipfree_extras"

    private fun prefs(context: Context) =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    private fun bool(context: Context, key: String, default: Boolean = false) =
        prefs(context).getBoolean(key, default)

    private fun setBool(context: Context, key: String, value: Boolean) =
        prefs(context).edit().putBoolean(key, value).commit()

    // -- toggles ------------------------------------------------------
    fun lanShare(context: Context) = bool(context, "lan_share")
    fun setLanShare(context: Context, on: Boolean) =
        setBool(context, "lan_share", on)

    fun trackerBlock(context: Context) = bool(context, "tracker_block")
    fun setTrackerBlock(context: Context, on: Boolean) =
        setBool(context, "tracker_block", on)

    fun bootConnect(context: Context) = bool(context, "boot_connect")
    fun setBootConnect(context: Context, on: Boolean) =
        setBool(context, "boot_connect", on)

    // -- GPS spoof ------------------------------------------------------
    fun gpsLat(context: Context): Double =
        Double.fromBits(prefs(context).getLong("gps_lat", 0L))

    fun gpsLng(context: Context): Double =
        Double.fromBits(prefs(context).getLong("gps_lng", 0L))

    fun setGps(context: Context, lat: Double, lng: Double): Boolean =
        prefs(context).edit()
            .putLong("gps_lat", lat.toBits())
            .putLong("gps_lng", lng.toBits())
            .commit()

    // -- pause ------------------------------------------------------------
    /** Epoch ms when a paused tunnel auto-resumes; 0 = not paused. */
    fun pauseDeadlineMs(context: Context): Long =
        prefs(context).getLong("pause_deadline_ms", 0L)

    fun setPauseDeadlineMs(context: Context, deadlineMs: Long): Boolean =
        prefs(context).edit().putLong("pause_deadline_ms", deadlineMs).commit()

    // -- ECH key cache (host -> base64 ECHConfigList) ---------------------
    fun echCache(context: Context): Map<String, String> {
        val raw = prefs(context).getString("ech_cache", "") ?: ""
        if (raw.isBlank()) return emptyMap()
        return runCatching {
            val json = JSONObject(raw)
            json.keys().asSequence().associateWith { json.optString(it) }
                .filterValues { it.isNotBlank() }
        }.getOrDefault(emptyMap())
    }

    fun setEchCache(context: Context, entries: Map<String, String>): Boolean {
        val merged = echCache(context) + entries.filterValues { it.isNotBlank() }
        val json = JSONObject()
        for ((host, ech) in merged.entries.take(200)) json.put(host, ech)
        return prefs(context).edit().putString("ech_cache", json.toString())
            .commit()
    }

    fun echFor(context: Context, host: String): String? =
        echCache(context)[host.lowercase()]

    // -- best-country Auto ping cache (opaque JSON from Dart) ----------
    fun countryPingCache(context: Context): String =
        prefs(context).getString("country_ping_cache", "") ?: ""

    fun setCountryPingCache(context: Context, raw: String): Boolean =
        prefs(context).edit().putString("country_ping_cache", raw).commit()
}

/**
 * Monthly traffic ledger (دفتر ترافیک ماهانه): accumulates this
 * app's real UID counters (TrafficStats) into per-month buckets.
 * The VPN's forwarded traffic is counted under our UID by Android,
 * so the ledger reflects tunnel usage while connected plus the
 * app's own traffic; the UI labels it as such, never invented.
 *
 * Counter resets (reboot) are handled exactly like the pure Dart
 * counterDelta: a lower current value means the whole current
 * value is new since the reset; UNSUPPORTED (-1) adds nothing.
 */
object TrafficLedger {
    private const val PREFS = "tipfree_traffic_ledger"

    private fun prefs(context: Context) =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun monthKey(atMs: Long = System.currentTimeMillis()): String {
        val cal = Calendar.getInstance().apply { timeInMillis = atMs }
        return "%04d-%02d".format(
            cal.get(Calendar.YEAR), cal.get(Calendar.MONTH) + 1,
        )
    }

    private fun delta(previous: Long, current: Long): Long = when {
        current < 0L || previous < 0L -> 0L
        current >= previous -> current - previous
        else -> current // counter reset (reboot)
    }

    /** Sample the UID counters and fold the delta into this month. */
    @Synchronized
    fun record(context: Context): Map<String, Any?> {
        val uid = Process.myUid()
        val rx = TrafficStats.getUidRxBytes(uid)
        val tx = TrafficStats.getUidTxBytes(uid)
        val p = prefs(context)
        val key = monthKey()
        val first = !p.contains("last_rx")
        val dRx = if (first) 0L else delta(p.getLong("last_rx", -1L), rx)
        val dTx = if (first) 0L else delta(p.getLong("last_tx", -1L), tx)
        val monthRx = p.getLong("rx_$key", 0L) + dRx
        val monthTx = p.getLong("tx_$key", 0L) + dTx
        p.edit()
            .putLong("last_rx", rx)
            .putLong("last_tx", tx)
            .putLong("rx_$key", monthRx)
            .putLong("tx_$key", monthTx)
            .commit()
        return snapshot(context, rx, tx)
    }

    fun snapshot(context: Context): Map<String, Any?> {
        val uid = Process.myUid()
        return snapshot(
            context,
            TrafficStats.getUidRxBytes(uid),
            TrafficStats.getUidTxBytes(uid),
        )
    }

    private fun snapshot(context: Context, rx: Long, tx: Long): Map<String, Any?> {
        val p = prefs(context)
        val key = monthKey()
        val months = p.all.keys
            .filter { it.startsWith("rx_") }
            .map { it.removePrefix("rx_") }
            .sortedDescending()
            .take(6)
            .map {
                mapOf(
                    "month" to it,
                    "rx" to p.getLong("rx_$it", 0L),
                    "tx" to p.getLong("tx_$it", 0L),
                )
            }
        return mapOf(
            "supported" to (rx >= 0L && tx >= 0L),
            "uidRx" to rx,
            "uidTx" to tx,
            "month" to key,
            "monthRx" to p.getLong("rx_$key", 0L),
            "monthTx" to p.getLong("tx_$key", 0L),
            "months" to months,
        )
    }
}

/**
 * Tracker/ad domain blocklist (بلاک‌لیست ردیاب). Applied for real in
 * the Xray engine's routing rules (blackhole outbound) when the
 * toggle is on — the only engine whose DNS/routing we fully own.
 * Other engines resolve through their own cores, so the UI says
 * plainly that blocking applies on Xray instead of pretending.
 * Curated well-known tracker domains (suffix match via domain:).
 */
object TrackerBlocklist {
    val domains: List<String> = listOf(
        "doubleclick.net", "googlesyndication.com", "googleadservices.com",
        "google-analytics.com", "googletagmanager.com", "adservice.google.com",
        "facebook.net", "connect.facebook.net", "graph.facebook.com",
        "analytics.twitter.com", "ads-twitter.com", "static.ads-twitter.com",
        "amazon-adsystem.com", "adsrvr.org", "adnxs.com", "rubiconproject.com",
        "pubmatic.com", "openx.net", "criteo.com", "criteo.net",
        "taboola.com", "outbrain.com", "scorecardresearch.com",
        "quantserve.com", "moatads.com", "adsafeprotected.com",
        "hotjar.com", "fullstory.com", "mixpanel.com", "segment.io",
        "amplitude.com", "branch.io", "appsflyer.com", "adjust.com",
        "app-measurement.com", "crashlytics.com", "firebase-settings.crashlytics.com",
        "onesignal.com", "pushwoosh.com", "yandex.ru/metrica", "mc.yandex.ru",
        "clarity.ms", "bat.bing.com", "ads.linkedin.com", "px.ads.linkedin.com",
        "snap.licdn.com", "tr.snapchat.com", "analytics.tiktok.com",
        "ads.tiktok.com", "business-api.tiktok.com", "pinterest.com/ct",
        "ct.pinterest.com", "redditstatic.com/ads", "alb.reddit.com",
        "chartbeat.com", "parsely.com", "newrelic.com", "nr-data.net",
        "sentry.io", "bugsnag.com", "loggly.com", "datadoghq.com",
        "telemetry.mozilla.org", "incoming.telemetry.mozilla.org",
        "settings-win.data.microsoft.com", "vortex.data.microsoft.com",
        "watson.telemetry.microsoft.com", "oca.telemetry.microsoft.com",
        "metrics.apple.com", "xp.apple.com", "books-analytics-events.apple.com",
        "api-adservices.apple.com", "iad.apple.com", "tr.iadsdk.apple.com",
    ).map { it.substringBefore('/') }.distinct()
}
