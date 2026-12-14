package com.tipstopnetwork.app.ui

import com.tipstopnetwork.app.auto.AutoBootstrapSnapshot
import com.tipstopnetwork.app.auto.AutoStage
import com.tipstopnetwork.app.auto.AutoStageState
import com.tipstopnetwork.app.engine.pow.PowPhase
import com.tipstopnetwork.app.engine.direct.DirectPhase
import com.tipstopnetwork.app.engine.tor.TorFlowSnapshot
import com.tipstopnetwork.app.engine.tor.TorFlowStageId
import com.tipstopnetwork.app.engine.tor.TorFlowState
import com.tipstopnetwork.app.engine.EngineMode
import com.tipstopnetwork.app.engine.scanner.EngineScanReport
import com.tipstopnetwork.app.engine.auto.AutoProbeState
import com.tipstopnetwork.app.engine.auto.AutoRaceSnapshot

enum class MiniStepState { PENDING, RUNNING, DONE, FAILED, SKIPPED }

data class MiniStep(
    val key: String,
    val english: String,
    val persian: String,
    val state: MiniStepState,
    val detail: String = "",
)

/** Pure mapping of engine live state into the compact connect stepper (unit-tested). */
object ConnectProgressModel {

    private data class Group(val key: String, val english: String, val persian: String, val ids: List<TorFlowStageId>)

    private val torGroups = listOf(
        Group("bridges", "Bridges", "پل‌ها", listOf(TorFlowStageId.ARCH, TorFlowStageId.POOL, TorFlowStageId.SCAN, TorFlowStageId.BATCH)),
        Group("transport", "Transport", "انتقال", listOf(TorFlowStageId.FRAGMENT, TorFlowStageId.PT, TorFlowStageId.HANDSHAKE)),
        Group("directory", "Directory", "دایرکتوری", listOf(TorFlowStageId.DIRECTORY, TorFlowStageId.BOOTSTRAP)),
        Group("circuits", "Circuits", "مدارها", listOf(TorFlowStageId.CIRCUITS)),
        Group("tunnel", "Tunnel", "تونل", listOf(TorFlowStageId.TUN)),
    )

    fun combine(states: List<TorFlowState>): MiniStepState = when {
        states.isEmpty() -> MiniStepState.PENDING
        states.any { it == TorFlowState.RUNNING } -> MiniStepState.RUNNING
        states.any { it == TorFlowState.FAILED } -> MiniStepState.FAILED
        states.all { it == TorFlowState.SKIPPED } -> MiniStepState.SKIPPED
        states.all { it == TorFlowState.DONE || it == TorFlowState.SKIPPED } -> MiniStepState.DONE
        states.any { it == TorFlowState.DONE } -> MiniStepState.RUNNING
        else -> MiniStepState.PENDING
    }

    fun torSteps(snap: TorFlowSnapshot): List<MiniStep> {
        val raw = torGroups.map { g ->
            val stages = g.ids.map { snap.stage(it) }
            val state = combine(stages.map { it.state })
            val detail = (stages.lastOrNull { it.state == TorFlowState.FAILED }
                ?: stages.lastOrNull { it.state == TorFlowState.RUNNING }
                ?: stages.lastOrNull { it.state == TorFlowState.DONE })?.detail.orEmpty()
            MiniStep(g.key, g.english, g.persian, state, detail)
        }
        // Partial group (some done, rest pending) counts as done once a later group has started.
        val lastStarted = raw.indexOfLast { it.state != MiniStepState.PENDING && it.state != MiniStepState.SKIPPED }
        return raw.mapIndexed { i, s ->
            if (s.state == MiniStepState.RUNNING && i < lastStarted &&
                torGroups[i].ids.all { snap.stage(it).state != TorFlowState.RUNNING }
            ) s.copy(state = MiniStepState.DONE) else s
        }
    }

    private val powOrder = listOf(PowPhase.STARTING, PowPhase.OUTER, PowPhase.INNER, PowPhase.BRIDGING)
    private val powLabels = listOf(
        Triple("start", "Start", "شروع"),
        Triple("outer", "Outer", "لایه بیرونی"),
        Triple("inner", "Inner", "لایه درونی"),
        Triple("bridge", "Bridge", "پل"),
    )

    /** [lastActive] is the last non-failed phase seen, so a failure can be pinned to its stage. */
    fun powSteps(phase: PowPhase, lastActive: PowPhase): List<MiniStep> {
        val failed = phase == PowPhase.FAILED
        val pos = when (val p = if (failed) lastActive else phase) {
            PowPhase.CONNECTED -> powOrder.size
            PowPhase.IDLE, PowPhase.FAILED -> 0
            else -> powOrder.indexOf(p).coerceAtLeast(0)
        }
        return powLabels.mapIndexed { i, (k, en, fa) ->
            val st = when {
                i < pos -> MiniStepState.DONE
                i == pos && failed -> MiniStepState.FAILED
                i == pos -> MiniStepState.RUNNING
                else -> MiniStepState.PENDING
            }
            MiniStep(k, en, fa, st)
        }
    }

    /** Engine 1 Auto bootstrap stages (operator, list, clean IP, test, connect). */
    fun autoSteps(snap: AutoBootstrapSnapshot): List<MiniStep> = AutoStage.values().map { stage ->
        val state = when (snap.state(stage)) {
            AutoStageState.PENDING -> MiniStepState.PENDING
            AutoStageState.RUNNING -> MiniStepState.RUNNING
            AutoStageState.DONE -> MiniStepState.DONE
            AutoStageState.FAILED -> MiniStepState.FAILED
            AutoStageState.SKIPPED -> MiniStepState.SKIPPED
        }
        MiniStep(stage.key, stage.english, stage.persian, state, snap.details[stage].orEmpty())
    }

    private val directStages = listOf(
        DirectPhase.BUILDING to Triple("config", "Prepare", "آماده‌سازی"),
        DirectPhase.SCANNING to Triple("scan", "Check IPs", "بررسی IP"),
        DirectPhase.STARTING to Triple("core", "Connect", "اتصال"),
        DirectPhase.CHECKING to Triple("check", "Verify", "تأیید"),
    )

    /** Engine 4 (UAC Direct) steps. */
    fun directSteps(phase: DirectPhase, lastActive: DirectPhase, scanIps: Boolean): List<MiniStep> {
        val stages = directStages.filter { scanIps || it.first != DirectPhase.SCANNING }
        val failed = phase == DirectPhase.FAILED
        val pos = when (val p = if (failed) lastActive else phase) {
            DirectPhase.CONNECTED -> stages.size
            DirectPhase.IDLE, DirectPhase.FAILED -> 0
            else -> stages.indexOfFirst { it.first == p }.coerceAtLeast(0)
        }
        return stages.mapIndexed { i, (_, label) ->
            val st = when {
                i < pos -> MiniStepState.DONE
                i == pos && failed -> MiniStepState.FAILED
                i == pos -> MiniStepState.RUNNING
                else -> MiniStepState.PENDING
            }
            MiniStep(label.first, label.second, label.third, st)
        }
    }

    private val gephLabels = listOf(
        Triple("account", "Account", "حساب"),
        Triple("session", "Session", "نشست"),
        Triple("tunnel", "Tunnel", "تونل"),
    )

    /** Engine 5 (Geph) steps, from the phases the coordinator publishes. */
    fun gephSteps(phase: com.tipstopnetwork.app.engine.geph.GephPhase): List<MiniStep> {
        val pos = when (phase) {
            com.tipstopnetwork.app.engine.geph.GephPhase.CONNECTED -> gephLabels.size
            com.tipstopnetwork.app.engine.geph.GephPhase.CONNECTING -> 1
            else -> 0
        }
        val failed = phase == com.tipstopnetwork.app.engine.geph.GephPhase.FAILED
        return gephLabels.mapIndexed { i, label ->
            val st = when {
                i < pos -> MiniStepState.DONE
                i == pos && failed -> MiniStepState.FAILED
                i == pos -> MiniStepState.RUNNING
                else -> MiniStepState.PENDING
            }
            MiniStep(label.first, label.second, label.third, st)
        }
    }

    private val panelLabels = listOf(
        Triple("core", "Start core", "شروع هسته"),
        Triple("verify", "Verify traffic", "تأیید ترافیک"),
        Triple("tunnel", "Panel tunnel", "تونل پنل"),
    )

    /** Engine 6 (TIP Panel) steps, from the phases the coordinator publishes. */
    fun panelSteps(phase: com.tipstopnetwork.app.engine.panel.PanelPhase): List<MiniStep> {
        val pos = when (phase) {
            com.tipstopnetwork.app.engine.panel.PanelPhase.CONNECTED -> panelLabels.size
            com.tipstopnetwork.app.engine.panel.PanelPhase.VERIFYING -> 1
            else -> 0
        }
        val failed = phase == com.tipstopnetwork.app.engine.panel.PanelPhase.FAILED
        return panelLabels.mapIndexed { i, label ->
            val st = when {
                i < pos -> MiniStepState.DONE
                i == pos && failed -> MiniStepState.FAILED
                i == pos -> MiniStepState.RUNNING
                else -> MiniStepState.PENDING
            }
            MiniStep(label.first, label.second, label.third, st)
        }
    }

    private val sshLabels = listOf(
        Triple("ssh", "SSH login", "ورود SSH"),
        Triple("verify", "Verify traffic", "تأیید ترافیک"),
        Triple("tunnel", "SSH tunnel", "تونل SSH"),
    )

    /** Engine 7 (TIP SSH) steps, from the phases the coordinator publishes. */
    fun sshSteps(phase: com.tipstopnetwork.app.engine.ssh.SshPhase): List<MiniStep> {
        val pos = when (phase) {
            com.tipstopnetwork.app.engine.ssh.SshPhase.CONNECTED -> sshLabels.size
            com.tipstopnetwork.app.engine.ssh.SshPhase.VERIFYING -> 1
            else -> 0
        }
        val failed = phase == com.tipstopnetwork.app.engine.ssh.SshPhase.FAILED
        return sshLabels.mapIndexed { i, label ->
            val st = when {
                i < pos -> MiniStepState.DONE
                i == pos && failed -> MiniStepState.FAILED
                i == pos -> MiniStepState.RUNNING
                else -> MiniStepState.PENDING
            }
            MiniStep(label.first, label.second, label.third, st)
        }
    }

    private val genericLabels = listOf(
        Triple("identity", "Set up identity", "ساخت هویت"),
        Triple("endpoint", "Find an endpoint", "یافتن نقطه اتصال"),
        Triple("verify", "Verify the tunnel", "تأیید تونل"),
        Triple("proxy", "Proxy ready", "آماده‌سازی پروکسی"),
        Triple("devicevpn", "Device VPN", "VPN دستگاه"),
    )

    /**
     * Canonical 5-step checklist for engines without their own live stepper
     * (plain Xray / generic connects). The "Verify the tunnel" step is the
     * real-traffic rule: it completes ONLY when [connected] flips true, which
     * the app sets solely after a real request has passed through the tunnel.
     * While connecting, earlier steps advance on a conservative time budget so
     * the card never claims the tunnel is verified early.
     */
    fun genericSteps(connected: Boolean, elapsedMs: Long): List<MiniStep> {
        val verifyDetailEn = "Checking real traffic through the tunnel…"
        return genericLabels.mapIndexed { i, label ->
            val st = when {
                connected -> MiniStepState.DONE
                i == 0 -> if (elapsedMs >= 700L) MiniStepState.DONE else MiniStepState.RUNNING
                i == 1 -> when {
                    elapsedMs >= 3_000L -> MiniStepState.DONE
                    elapsedMs >= 700L -> MiniStepState.RUNNING
                    else -> MiniStepState.PENDING
                }
                i == 2 -> if (elapsedMs >= 3_000L) MiniStepState.RUNNING else MiniStepState.PENDING
                else -> MiniStepState.PENDING
            }
            // Step detail lines follow the same convention as the engine
            // steppers: short status text; the step label itself is localized.
            val detail = if (label.first == "verify") {
                if (connected) "Real traffic verified" else verifyDetailEn
            } else {
                ""
            }
            MiniStep(
                key = label.first,
                english = label.second,
                persian = label.third,
                state = st,
                detail = detail,
            )
        }
    }

    /**
     * Auto engine race steps: one row per engine with its live probe state
     * and measured ping, so the user watches the race like the other
     * engines' visible scan steps.
     */
    fun autoRaceSteps(snap: AutoRaceSnapshot): List<MiniStep> =
        (if (snap.operatorNote.isNotBlank()) {
            listOf(
                MiniStep(
                    "operator",
                    "Operator",
                    "اپراتور",
                    MiniStepState.DONE,
                    snap.operatorNote,
                ),
            )
        } else {
            emptyList()
        }) + snap.entries.map { entry ->
        val (english, persian) = when (entry.engine) {
            EngineMode.XRAY_CF -> "Xray" to "Xray"
            EngineMode.TOR_WEBTUNNEL -> "Tor" to "Tor"
            EngineMode.UAC_POW -> "TIP PoW" to "TIP PoW"
            EngineMode.UAC_DIRECT -> "TIP Direct" to "TIP Direct"
            EngineMode.GEPH -> "Geph" to "Geph"
            EngineMode.PANEL -> "TIP Panel" to "پنل"
            EngineMode.SSH -> "TIP SSH" to "SSH"
        }
        val state = when (entry.state) {
            AutoProbeState.PENDING -> MiniStepState.PENDING
            AutoProbeState.PROBING -> MiniStepState.RUNNING
            AutoProbeState.DONE -> MiniStepState.DONE
            AutoProbeState.FAILED -> MiniStepState.FAILED
            AutoProbeState.SKIPPED -> MiniStepState.SKIPPED
        }
        val detail = when {
            entry.state == AutoProbeState.DONE && (entry.pingMs ?: 0L) > 0L ->
                "${entry.pingMs}ms"
            entry.state == AutoProbeState.PROBING -> "probing…"
            entry.state == AutoProbeState.FAILED -> "failed"
            else -> ""
        }
        MiniStep(entry.engine.id, english, persian, state, detail)
        } + if (snap.scanNote.isNotBlank()) {
            listOf(
                MiniStep(
                    "parallel-scan",
                    "Clean IP / config scan",
                    "اسکن آی‌پی تمیز و کانفیگ",
                    if (snap.active) MiniStepState.RUNNING else MiniStepState.DONE,
                    snap.scanNote,
                ),
            )
        } else {
            emptyList()
        }

    /** Index of the step the card highlights. */
    /**
     * fix368: the visible connect-time scan step for every engine, from
     * its honest EngineScanReport counts. Engines that already render a
     * scan step (Direct/Tor/Auto) get the counts attached to that step;
     * the rest get it prepended. No report = no step (never faked).
     */
    fun scanStep(report: EngineScanReport): MiniStep = MiniStep(
        key = "scan",
        english = "Clean IP / config scan",
        persian = "اسکن آی‌پی تمیز / کانفیگ",
        state = when {
            report.running -> MiniStepState.RUNNING
            report.accepted > 0 -> MiniStepState.DONE
            report.checked == 0 && report.source == "cache" -> MiniStepState.SKIPPED
            else -> MiniStepState.FAILED
        },
        detail = report.detailEn,
    )

    fun withScanStep(steps: List<MiniStep>, report: EngineScanReport?): List<MiniStep> {
        if (report == null) return steps
        val existing = steps.indexOfFirst { it.key == "scan" || it.key == "bridges" || it.key == "parallel-scan" }
        return if (existing >= 0) {
            steps.mapIndexed { i, s -> if (i == existing) s.copy(detail = report.detailEn) else s }
        } else {
            listOf(scanStep(report)) + steps
        }
    }

    fun focusIndex(steps: List<MiniStep>): Int {
        if (steps.isEmpty()) return -1
        steps.indexOfFirst { it.state == MiniStepState.FAILED }.let { if (it >= 0) return it }
        steps.indexOfLast { it.state == MiniStepState.RUNNING }.let { if (it >= 0) return it }
        steps.indexOfFirst { it.state == MiniStepState.PENDING }.let { if (it >= 0) return it }
        return steps.lastIndex
    }

    fun progress(steps: List<MiniStep>): Float {
        if (steps.isEmpty()) return 0f
        val done = steps.count { it.state == MiniStepState.DONE || it.state == MiniStepState.SKIPPED }
        val running = if (steps.any { it.state == MiniStepState.RUNNING }) 0.5f else 0f
        return ((done + running) / steps.size).coerceIn(0f, 1f)
    }

    fun formatElapsed(ms: Long): String {
        val s = ms.coerceAtLeast(0L) / 1000L
        return "%d:%02d".format(s / 60, s % 60)
    }
}
