package com.tipstopnetwork.app.engine.scanner

import com.tipstopnetwork.app.logging.AppLogRepository
import com.tipstopnetwork.app.logging.LogSource
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

/**
 * One honest connect-time scan report per engine (Armin's rule: clean
 * IP/config scan at connect for ALL engines, per operator+location,
 * cached, parallel where the engine has candidates, real-traffic
 * verified, visible counts, no exempt engine).
 *
 * Counts are only what was actually checked/accepted. An engine with a
 * single configured candidate (SSH) reports total=1; an engine whose
 * scan was skipped for a cached/warm route reports checked=0 with
 * source="cache" instead of pretending it scanned.
 */
data class EngineScanReport(
    val engineId: String,
    val total: Int,
    val checked: Int,
    val accepted: Int,
    val selected: String = "",
    val source: String = "",
    val networkKey: String = "",
    val running: Boolean = false,
    val detail: String = "",
    val atMs: Long = System.currentTimeMillis(),
) {
    val detailEn: String
        get() = buildString {
            append("$checked/$total checked · $accepted accepted")
            if (selected.isNotBlank()) append(" · $selected")
            if (source.isNotBlank()) append(" · $source")
            if (detail.isNotBlank()) append(" · $detail")
        }
    val detailFa: String
        get() = buildString {
            append("$checked/$total بررسی شد · $accepted پذیرفته شد")
            if (selected.isNotBlank()) append(" · $selected")
            if (source.isNotBlank()) append(" · $source")
            if (detail.isNotBlank()) append(" · $detail")
        }
    fun logLine(): String =
        "[SCAN] engine=$engineId checked=$checked/$total accepted=$accepted " +
            "selected=${selected.ifBlank { "none" }} source=${source.ifBlank { "scan" }} " +
            "running=$running" + if (detail.isBlank()) "" else " detail=$detail"
}

object EngineScanStore {
    private val mutable = MutableStateFlow<Map<String, EngineScanReport>>(emptyMap())
    val reports: StateFlow<Map<String, EngineScanReport>> = mutable.asStateFlow()

    fun report(report: EngineScanReport, source: LogSource = LogSource.SERVICE) {
        mutable.update { it + (report.engineId to report) }
        if (report.running || report.accepted > 0) {
            AppLogRepository.info(source, report.logLine())
        } else {
            AppLogRepository.warning(source, report.logLine())
        }
    }

    fun begin(engineId: String, total: Int, source: String, networkKey: String = "", logSource: LogSource = LogSource.SERVICE) =
        report(
            EngineScanReport(engineId, total, 0, 0, source = source, networkKey = networkKey, running = true),
            logSource,
        )

    fun clear(engineId: String) = mutable.update { it - engineId }
}
