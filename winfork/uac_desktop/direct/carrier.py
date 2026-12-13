from __future__ import annotations

import ipaddress
import json
import re
import socket
import subprocess
import tempfile
import threading
import time
from pathlib import Path
from typing import Callable

from ..paths import BIN
from ..pow.tun_guard import KillOnCloseJob
from ..proxy_ports import listener_pid
from .store import DirectSettings, DirectStore, STARTUP_BUDGET, VerifiedProfile, write_json

_NO_WINDOW = getattr(subprocess, "CREATE_NO_WINDOW", 0)
_BUDGET_EXPIRED = "Direct carrier startup budget expired"
_SELECTED = re.compile(r"Direct IP (\S+) (?:known|range) selected(?: \d+)?$")
_STALE_TUNNEL = "wireguard tunnel stale: no valid data from peer"


class CarrierError(RuntimeError):
    pass


class DirectCancelled(RuntimeError):
    pass


def ensure_active(cancel: threading.Event) -> None:
    if cancel.is_set():
        raise DirectCancelled("Direct connection cancelled")


def permits_retry(reason: str) -> bool:
    return (
        reason.startswith(("masque:", "tls:"))
        or reason in (_BUDGET_EXPIRED, "other: No usable Direct WireGuard path")
        or reason.lower().startswith("other: wireguard dataplane verify timed out")
    )


def loopback_port() -> int:
    with socket.socket() as listener:
        listener.bind(("127.0.0.1", 0))
        return listener.getsockname()[1]


def check_binary(binary: Path) -> str:
    try:
        result = subprocess.run([str(binary), "--direct-contract"], capture_output=True,
                                text=True, timeout=4, creationflags=_NO_WINDOW)
    except (OSError, subprocess.TimeoutExpired) as error:
        raise CarrierError(f"Could not launch the Direct native helper: {error}") from error
    contract = result.stdout.strip()
    if result.returncode or not re.fullmatch(r"direct-config/1 [0-9a-f]{64}", contract):
        raise CarrierError("The Direct native helper has an incompatible configuration contract")
    return contract.split()[1]


def _socks_ready(port: int, pid: int) -> bool:
    if listener_pid(port) != pid:
        return False
    try:
        with socket.create_connection(("127.0.0.1", port), timeout=0.25) as sock:
            sock.sendall(b"\x05\x01\x00")
            reply = sock.recv(1) + sock.recv(1)
            return reply == b"\x05\x00"
    except OSError:
        return False


class NativeAttempt:
    def __init__(self, binary: Path, directory: Path, port: int, config: dict, profile: str,
                 network: str, log: Callable[[str], None]) -> None:
        self.port = port
        self.config = config
        self.profile = profile
        self.network = network
        self.selected_peer: str | None = None
        self._log = log
        self._connected = threading.Event()
        self._failure = ""
        self._job = KillOnCloseJob()
        self._runtime = tempfile.TemporaryDirectory(prefix="carrier-", dir=directory)
        config_path = Path(self._runtime.name) / "config.json"
        try:
            write_json(config_path, config)
            self._process = subprocess.Popen(
                [str(binary), "--config", str(config_path), "--control-stdin"],
                stdin=subprocess.PIPE, stdout=subprocess.PIPE, stderr=subprocess.STDOUT,
                text=True, encoding="utf-8", errors="replace", creationflags=_NO_WINDOW,
            )
        except BaseException:
            self._job.close()
            self._runtime.cleanup()
            raise
        self._job.assign(self._process)
        self._reader = threading.Thread(target=self._read_events, name="direct-carrier-events", daemon=True)
        self._reader.start()

    def _read_events(self) -> None:
        with self._process.stdout as stream:
            for line in stream:
                line = line.strip()
                try:
                    event = json.loads(line)
                except ValueError:
                    if line:
                        self._failure = line
                        self._log(line)
                    continue
                if not isinstance(event, dict):
                    continue
                if event.get("type") == "log":
                    message = event.get("message")
                    if isinstance(message, str):
                        selected = _SELECTED.fullmatch(message)
                        if selected:
                            self.selected_peer = selected[1]
                        self._log(message)
                elif event.get("type") == "status" and event.get("status") == "connected":
                    self._connected.set()

    def running(self) -> bool:
        return self._process.poll() is None

    def stopped_detail(self) -> str:
        code = self._process.poll()
        if code is None:
            return ""
        self._reader.join(timeout=0.5)
        return self._failure or f"Direct native helper exited (code {code})"

    def stale_peer(self, detail: str) -> str | None:
        if _STALE_TUNNEL not in detail.lower() or not self.selected_peer:
            return None
        host, _, _port = self.selected_peer.rpartition(":")
        try:
            return str(ipaddress.ip_address(host.strip("[]")))
        except ValueError:
            return None

    def wait_ready(self, cancel: threading.Event, budget: float) -> None:
        deadline = time.monotonic() + budget
        while True:
            ensure_active(cancel)
            if not self.running():
                self._reader.join(timeout=1)
                raise CarrierError(self._failure or "WireGuard over Direct did not become ready")
            if self._connected.is_set() and _socks_ready(self.port, self._process.pid) and self.running():
                ensure_active(cancel)
                return
            remaining = deadline - time.monotonic()
            if remaining <= 0:
                raise CarrierError(_BUDGET_EXPIRED)
            cancel.wait(min(0.2, remaining))

    def close(self) -> None:
        try:
            self._process.stdin.close()
            try:
                self._process.wait(timeout=2)
            except subprocess.TimeoutExpired:
                self._process.kill()
                self._process.wait(timeout=2)
        finally:
            self._job.close()
            self._reader.join(timeout=2)
            self._runtime.cleanup()


class DirectCarrier:
    def __init__(self, store: DirectStore, pow_identity: Path, network: Callable[[], str],
                 log: Callable[[str], None], binary: Path = BIN / "uac-direct.exe") -> None:
        self._store = store
        self._directory = store.directory / "wireguard"
        self._pow_identity = pow_identity
        self._network = network
        self._log = log
        self._binary = binary
        self._last_scan_route: tuple[str, str, dict] | None = None

    def sni_probe_profile(self, network: str) -> tuple[str, dict] | None:
        observed = self._last_scan_route
        if observed and observed[0] == network:
            return observed[1], observed[2].copy()
        profile = self._store.find_profile(network, sources=("direct",))
        if profile:
            return profile.peer, {
                **profile.options,
                "config_path": str(self._directory / "carrier.toml"),
                "protocol": "masque",
                "masque_transport": "h2",
            }
        return None

    def start(self, settings: DirectSettings, cancel: threading.Event,
              excluded_ip: str | None = None) -> NativeAttempt:
        ensure_active(cancel)
        if excluded_ip is None:
            # Skip a DNS-blacklisted bad edge without being told twice.
            bad = self._store.blacklisted_edges(self._network())
            if bad:
                excluded_ip = bad[0]
                self._log(f"Direct skipping blacklisted bad edge {excluded_ip}")
        source_id = check_binary(self._binary)
        self._log(f"Direct native source {source_id}")
        if excluded_ip is not None:
            remembered = self._remembered(settings, cancel, excluded_ip)
            return remembered or self._attempt(settings, cancel, excluded_ip=excluded_ip)
        try:
            return self._attempt(settings, cancel)
        except CarrierError as error:
            ensure_active(cancel)
            if not permits_retry(str(error)):
                raise
            remembered = self._remembered(settings, cancel, None)
            if remembered:
                return remembered
            if settings.adaptive_client_hello or settings.fragment_enabled:
                return self._attempt(settings, cancel, compatibility=True)
            raise

    def _remembered(self, settings: DirectSettings, cancel: threading.Event,
                    excluded_ip: str | None) -> NativeAttempt | None:
        ensure_active(cancel)
        profile = self._store.find_profile(self._network(), excluded_ip)
        if not profile:
            self._log("Direct fallback: no verified H2 profile for this network")
            return None
        try:
            return self._attempt(settings, cancel, remembered=profile, excluded_ip=excluded_ip)
        except CarrierError as error:
            self._log(f"Direct fallback: verified {profile.source} H2 route failed: {error}")
            return None

    def _attempt(self, settings: DirectSettings, cancel: threading.Event, *,
                 excluded_ip: str | None = None, compatibility: bool = False,
                 remembered: VerifiedProfile | None = None) -> NativeAttempt:
        ensure_active(cancel)
        network = self._network()
        self._directory.mkdir(parents=True, exist_ok=True)
        carrier = self._directory / "carrier.toml"
        profile = "alternate_carrier" if excluded_ip else "primary"
        config_path = carrier
        config: dict = {}
        budget = STARTUP_BUDGET[settings.scan_mode]
        fragmentation = settings.adaptive_client_hello or settings.fragment_enabled
        if remembered:
            profile = f"verified_{remembered.source}_h2"
            budget = 25
            if network != remembered.network:
                raise CarrierError("Network changed before trying verified H2 route")
            if remembered.source == "pow":
                try:
                    changed = self._pow_identity.stat().st_mtime
                    if not self._pow_identity.is_file() or not 0 < changed <= remembered.verified_at:
                        raise ValueError
                except (OSError, ValueError) as error:
                    raise CarrierError("Verified H2 identity is missing or was changed since the last successful connection") from error
                config["masque_config_path"] = str(self._pow_identity)
            config.update(remembered.options)
            config["forced_peer"] = remembered.peer
            fragmentation = remembered.options.get("h2_fragmentation") is True
        elif compatibility:
            profile = "compatibility"
            budget = 25
            fragmentation = False
            config_path = self._directory / "h2-startup-fallback" / "carrier.toml"
            config["masque_config_path"] = str(carrier)
            hint = self._store.compatibility_hint(network)
            write_json(config_path.with_name("uac-pow-clean-h2.json"), {"peers": [hint] if hint else []})
        port = loopback_port()
        config.update({
            "config_path": str(config_path), "wireguard_config_path": str(self._directory / "wireguard.toml"),
            "protocol": "masque", "masque_transport": "h2", "scan_mode": settings.scan_mode,
            "direct_h2_sni": settings.masque_h2_sni,
            "listen": f"127.0.0.1:{port}", "endpoint_cache_path": str(self._pow_identity),
            "h2_fragmentation": fragmentation, "api_camo": "auto", "log_level": "info",
        })
        if excluded_ip:
            config["direct_retry_skip_ip"] = excluded_ip
        self._log(f"Direct native startup: profile={profile} scan={settings.scan_mode} "
                  f"h2_fragmentation={fragmentation} budget_ms={budget * 1000}")
        started_at = time.monotonic()
        try:
            attempt = NativeAttempt(self._binary, self._directory, port, config, profile, network, self._log)
        except OSError as error:
            raise CarrierError(f"Could not start Direct native helper: {error}") from error
        try:
            attempt.wait_ready(cancel, max(0, budget - (time.monotonic() - started_at)))
        except BaseException:
            attempt.close()
            raise
        self._log(f"Direct native ready: profile={profile} peer={attempt.selected_peer or 'unknown'}")
        return attempt

    def remember_verified(self, attempt: NativeAttempt) -> None:
        if not attempt.selected_peer or not attempt.network or self._network() != attempt.network:
            return
        self._last_scan_route = (attempt.network, attempt.selected_peer, attempt.config.copy())
        self._store.pin_learned_route(attempt.network, attempt.selected_peer, "native")
        if attempt.profile != "verified_pow_h2":
            self._store.save_verified("direct", attempt.network, attempt.selected_peer, attempt.config)
        if attempt.profile == "compatibility":
            self._store.save_compatibility_hint(attempt.network, attempt.selected_peer)


# ---------------------------------------------------------------------------
# Aether carrier (primary since the H2 connect-ip shape started being
# rejected by the Cloudflare clean edge — same fix as Android build #75).
#
# Direct rides the Aether session core (the TIP PoW core) instead of the
# H2-only uac-direct.exe helper: MASQUE-led auto ladder, no Psiphon layer,
# the session SOCKS on 127.0.0.1:1826 is the hop the Direct Xray config
# routes through. The PoW identity file is shared exactly as on mobile.
# ---------------------------------------------------------------------------

#: 1819-1821 belong to the PoW session/chain ports; 1826 is Direct's.
DIRECT_AETHER_PORT = 1826


class AetherAttempt:
    """Attempt surface compatible with NativeAttempt for the coordinator."""

    def __init__(self, process, protocol: str, config: dict) -> None:
        self.port = DIRECT_AETHER_PORT
        self.config = config
        self.profile = f"aether_{protocol}"
        self.network = ""
        self.selected_peer: str | None = None
        self._process = process

    def running(self) -> bool:
        return self._process.running

    def stopped_detail(self) -> str:
        if self._process.running:
            return ""
        return self._process.exit_detail() or "Direct Aether carrier stopped"

    def stale_peer(self, detail: str) -> str | None:
        return None

    def close(self) -> None:
        self._process.stop()


_GATEWAY_RE = re.compile(
    r"(?:selected MASQUE gateway|using cached MASQUE gateway|"
    r"Cached gateway|Selected) (\d{1,3}(?:\.\d{1,3}){3}):\d+")


class AetherCarrier:
    """Starts the Aether session as Direct's carrier, transport by transport."""

    def __init__(self, pow_directory: Path, log: Callable[[str], None],
                 store: DirectStore | None = None,
                 network: Callable[[], str] | None = None) -> None:
        self._pow_directory = Path(pow_directory)
        self._log = log
        self._store = store
        self._network = network or (lambda: "")
        self._gateway = ""

    def start(self, settings: DirectSettings, cancel: threading.Event,
              excluded_ip: str | None = None) -> AetherAttempt:
        from dataclasses import replace as _replace

        from ..pow.config import (
            OUTER_AUTO, RECIPE_AUTO, candidates, outer_label, uses_mci_firewall,
        )
        from ..pow.store import PowStore

        ensure_active(cancel)
        bad = ()
        if self._store is not None:
            try:
                bad = self._store.blacklisted_edges(self._network())
            except Exception:
                bad = ()
        skip = excluded_ip or (bad[0] if bad else None)
        if skip:
            # The core has no skip-IP knob on the CLI path, so purge
            # the bad edge from the MASQUE gateway cache it would
            # otherwise reuse, and start a fresh session.
            self._log(f"Direct Aether: skipping blacklisted bad edge "
                      f"{skip}; fresh session")
            self._purge_gateway_cache({skip, *bad})
            excluded_ip = skip
        snapshot = PowStore(self._pow_directory).snapshot()
        # Direct always negotiates with the auto recipe/ladder; a PoW recipe
        # pinned to MASQUE/H2 would reintroduce the dead H2 path.
        forced = _replace(snapshot, outer_transport=OUTER_AUTO, link_recipe=RECIPE_AUTO,
                          masque_h2_sni=settings.masque_h2_sni).validated()
        mci = uses_mci_firewall(forced)
        ladder = ["masque"] + [p for p in candidates(forced, mci) if p != "masque"]
        last_error: Exception | None = None
        for protocol in ladder:
            ensure_active(cancel)
            try:
                return self._start_session(protocol, forced, settings, mci, cancel)
            except DirectCancelled:
                raise
            except CarrierError as error:
                last_error = error
                self._log(f"Direct Aether: {outer_label(protocol)} carrier did not come up ({error}); "
                          "trying the next transport")
        raise CarrierError(str(last_error) if last_error else "No WARP transport could start")

    def _start_session(self, protocol: str, pow_settings, settings: DirectSettings,
                       mci: bool, cancel: threading.Event) -> AetherAttempt:
        from ..pow.config import SCAN_THOROUGH, SCAN_TURBO, chain_outer_json, outer_label
        from ..pow.runner import AetherProcess, prepare_identity

        label = outer_label(protocol)
        # Respect the requested scan depth: Auto probes run turbo (fast,
        # first verified gateway wins); a manual connect keeps the user's
        # setting. Hardcoding thorough made every Auto probe pay a full
        # 2785-candidate sweep when the saved list was stale.
        scan = settings.scan_mode if protocol == "masque" else SCAN_TURBO
        if protocol == "masque":
            budget_ms = STARTUP_BUDGET[settings.scan_mode] * 1000
        elif protocol == "gool":
            budget_ms = 40_000
        else:
            budget_ms = 30_000
        self._log(f"Direct Aether startup: transport={label} scan={scan} budget_ms={budget_ms}")
        try:
            prepare_identity(self._pow_directory, pow_settings, protocol,
                             on_log=self._log, stop=cancel)
        except Exception as error:
            ensure_active(cancel)
            raise CarrierError(f"{label} identity preparation failed: {error}") from error
        ensure_active(cancel)
        payload = json.loads(chain_outer_json(self._pow_directory, protocol, pow_settings,
                                              scan_mode=scan, mci=mci))
        payload["listen"] = f"127.0.0.1:{DIRECT_AETHER_PORT}"
        self._gateway = ""

        def _capture(text: str) -> None:
            match = _GATEWAY_RE.search(str(text or ""))
            if match:
                self._gateway = match.group(1)
            self._log(text)

        process = AetherProcess(on_log=_capture)
        started_at = time.monotonic()
        try:
            process.start(json.dumps(payload))
        except Exception as error:
            raise CarrierError(f"{label} session could not start: {error}") from error
        if process.wait_ready(DIRECT_AETHER_PORT, budget_ms, cancel):
            ensure_active(cancel)
            # Real-traffic gate (upstream dataplane verify): wait_ready
            # alone proved false-ready — MASQUE up, DNS/HTTPS through the
            # SOCKS all timing out. Require a real HTTPS payload through
            # the carrier SOCKS; failure falls over to the next transport
            # instead of burning DNS/Xray verify rounds on a dead edge.
            from .probe import verify_https
            probes = [verify_https(url, DIRECT_AETHER_PORT, timeout=5)
                      for url in ("https://www.cloudflare.com/cdn-cgi/trace",
                                  "https://www.google.com/robots.txt")]
            if not any(probe.ok for probe in probes):
                detail = " ".join(probe.detail for probe in probes)
                process.stop()
                ensure_active(cancel)
                raise CarrierError(f"{label} carrier dataplane dead: {detail}")
            elapsed_ms = int((time.monotonic() - started_at) * 1000)
            self._log(f"Direct Aether ready: transport={label} elapsed_ms={elapsed_ms} "
                      f"data={' '.join(probe.detail for probe in probes)}")
            attempt = AetherAttempt(process, protocol, payload)
            # Edge identity for DNS-failure blacklisting / memory.
            attempt.selected_peer = self._gateway or None
            attempt.network = self._network()
            return attempt
        detail = process.exit_detail()
        process.stop()
        ensure_active(cancel)
        raise CarrierError(f"{label} carrier did not become ready within {budget_ms // 1000}s: {detail}")

    def _purge_gateway_cache(self, bad_ips) -> None:
        """Drop blacklisted gateways from the MASQUE endpoint cache so
        the core cannot reuse a DNS-dead edge. Best-effort."""
        try:
            from ..pow.config import masque_cache_path
            path = masque_cache_path(self._pow_directory)
            raw = json.loads(path.read_text(encoding="utf-8"))
            gateways = raw.get("gateways") if isinstance(raw, dict) else None
            if not isinstance(gateways, list):
                return
            kept = [g for g in gateways
                    if not (isinstance(g, dict)
                            and str(g.get("ip") or "") in bad_ips)]
            if len(kept) != len(gateways):
                raw["gateways"] = kept
                path.write_text(json.dumps(raw), encoding="utf-8")
                self._log("Direct Aether: purged blacklisted gateway "
                          "from endpoint cache")
        except Exception:
            pass

    def remember_verified(self, attempt: AetherAttempt) -> None:
        # The Aether session keeps its own path memory (same as Android).
        return None
