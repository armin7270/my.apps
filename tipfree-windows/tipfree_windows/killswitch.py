"""Kill Switch (branch 5): real WFP egress guard for every free engine.

One separate helper process (``bin/tipfree-wfp-guard.exe``, adapted from
UAC-SNI-Spoofer-Windows 1.1.4 ``tools/pow-guard.c``, Floxu1, GPL-3.0)
owns a *dynamic* Windows Filtering Platform session. While it runs,
ALE_AUTH_CONNECT (v4+v6) permits only loopback, DHCP (svchost), the
listed engine/output helper executables and — once the TUN adapter is
up — traffic whose next-hop interface is the TUN. Everything else is
hard-blocked, so an engine/output death cannot leak direct traffic:
the coordinator sends ``BLOCK`` and the machine stays sealed until the
user disconnects. A clean quit closes the helper's stdin; a crash
kills it through the branch-3 kill-on-close Job Object. Either way the
dynamic session ends, WFP deletes every filter and the internet comes
back — the guard can never strand the machine.

Phases (3.2.1 device-test fix): the app process itself runs the
PoW peer scan, Tor bridge scan, Geph free-account proof of
work and DNS, so a
guard that only permits helpers seals the app's own bootstrap and no
engine can ever connect (every scan accepted=0, Tor stuck at 2%).
The guard therefore has two phases. CONNECTING: only TipFree.exe
itself (exact install path) plus the helpers may egress, and the
Windows DNS Client (svchost, UDP/TCP 53) may resolve for them —
helpers resolve broker/bridge hostnames through the system DNS
service, so without that permit Geph died with "cannot send
request to front" and Tor stayed at bootstrap 2% under Kill Switch
(2026-12-20 device log) even though the helper executables
themselves were allowlisted. The DNS permit exists ONLY in the
connecting phase; on SEAL it stays only while the TUN interface is
permitted (the query is routed into the TUN and hijack-dns answers
it, while helpers re-resolving broker/bridge names keep working —
removing it at SEAL broke Tor/Geph reconnects), and BLOCK (engine
dead, no TUN) removes it so a dead tunnel never leaks DNS names.
Connecting also permits the other svchost bootstrap paths helpers
trigger through the OS — mDNS/LLMNR name resolution, DNS-over-TLS
and the NCSI/certificate-revocation HTTP check — svchost-scoped and
connecting-only, so no user app gains egress. IPv6 neighbour
discovery (ICMPv6 133-136, no owning app) is a base permit or the
v6 stack itself breaks under the block. Everything else stays
hard-blocked. SEALED (after real traffic + exit proof and TUN
output start): the TipFree.exe permit and the svchost bootstrap
extras are removed in the same transaction that permits the TUN
interface, so only helpers + TUN + loopback + DHCP + NDP + the
TUN-routed DNS client pass. Engine death keeps the seal (BLOCK);
a user retry re-enters CONNECTING explicitly; disconnect/quit
releases.

Honesty rules: the status is ``blocking``/``tunnel`` only after the
helper itself replied OK to installing the policy. Missing helper,
missing administrator rights or a WFP/driver error surface as an
explicit error in the UI and log — never as a fake "active".
"""

from __future__ import annotations

import os
import queue
import re
import subprocess
import sys
import threading
from dataclasses import dataclass
from pathlib import Path
from typing import Callable

from . import lifecycle, paths
from .owner import OwnerStore, helper_identity, new_record
from .output import is_admin

Log = Callable[[str], None]
GUARD_EXE = "tipfree-wfp-guard.exe"
PROTOCOL = "tipfree-wfp/1"
DEFAULT_TUN_ALIAS = "TipFree"

# Executables that may egress directly while the guard is armed: the
# engine helpers and the sing-box output core. TipFree.exe itself is
# permitted ONLY during the connecting phase (its in-process scans /
# account PoW / DNS are the bootstrap); the permit is removed when
# the tunnel is proven. No forbidden engine binary may be whitelisted.
CONNECT_APP_NAME = "tipfree.exe"
ALLOWED_HELPER_NAMES = (
    "sing-box.exe", "uac-direct.exe", "uac-psiphon.exe", "tor.exe",
    "lyrebird.exe", "geph5-client.exe",
)
FORBIDDEN_HELPER_NAMES = frozenset({
    "xray.exe", "xray", "sing-box-fork.exe", "foxybox.exe",
    "tipfree-wfp-guard.exe",  # the guard needs no network at all
})

STATUS_OFF = "off"
STATUS_BLOCKING = "blocking"    # sealed: TUN not allowed, app not allowed
STATUS_CONNECTING = "connecting"  # bootstrap: TipFree.exe + helpers only
STATUS_TUNNEL = "tunnel"        # policy installed, TUN interface allowed
STATUS_ERROR = "error"
STATUS_UNAVAILABLE = "unavailable"


class KillSwitchError(RuntimeError):
    def __init__(self, message: str, code: str = "WFP_FAILED"):
        super().__init__(message)
        self.code = code


@dataclass(frozen=True)
class Policy:
    """The exact rule set the native guard installs (both IP layers)."""

    allowed_paths: tuple[str, ...]
    tun_alias: str = DEFAULT_TUN_ALIAS
    connect_app_path: str = ""  # TipFree.exe, connecting phase only

    def rules(self) -> list[dict]:
        rules: list[dict] = []
        for layer in ("v4", "v6"):
            rules.append({"layer": layer, "action": "permit",
                          "match": "loopback", "weight": 15})
            rules.append({"layer": layer, "action": "permit",
                          "match": "dhcp-svchost", "weight": 15,
                          "local_port": 68 if layer == "v4" else 546,
                          "remote_port": 67 if layer == "v4" else 547})
            for path in self.allowed_paths:
                rules.append({"layer": layer, "action": "permit",
                              "match": "app", "app": path, "weight": 15})
            if self.connect_app_path:
                rules.append({"layer": layer, "action": "permit",
                              "match": "connect-app",
                              "app": self.connect_app_path, "weight": 15,
                              "conditional": "connecting-phase"})
            for proto in ("udp", "tcp"):
                rules.append({"layer": layer, "action": "permit",
                              "match": "dns-svchost", "weight": 15,
                              "protocol": proto, "remote_port": 53,
                              "conditional": "connecting-or-tunnel"})
            # svchost bootstrap extras, connecting phase only:
            # mDNS/LLMNR resolution, DoT, NCSI/CRL HTTP check.
            for proto, port in (("udp", 5353), ("udp", 5355),
                                ("tcp", 853), ("tcp", 80)):
                rules.append({"layer": layer, "action": "permit",
                              "match": "svchost-connecting",
                              "weight": 15, "protocol": proto,
                              "remote_port": port,
                              "conditional": "connecting-phase"})
            if layer == "v6":
                # Neighbour discovery has no owning app; blocking it
                # breaks the IPv6 stack under the guard.
                rules.append({"layer": layer, "action": "permit",
                              "match": "ndp", "weight": 15,
                              "protocol": "icmpv6",
                              "icmp_types": (133, 134, 135, 136)})
            rules.append({"layer": layer, "action": "permit",
                          "match": "tun-interface", "alias": self.tun_alias,
                          "weight": 15, "conditional": "tunnel-allowed"})
            rules.append({"layer": layer, "action": "block",
                          "match": "all", "weight": 0, "hard": True})
        return rules


def _exe_name(raw: str) -> str:
    return raw.replace("\\", "/").rstrip("/").rsplit("/", 1)[-1].lower()


def _norm_path(raw: str) -> str:
    return raw.replace("\\", "/").lower()


def validate_policy(policy: Policy, *, check_exists: bool = True) -> list[str]:
    errors: list[str] = []
    if not policy.allowed_paths:
        errors.append("kill switch needs at least one allowed helper")
    seen: set[str] = set()
    for raw in policy.allowed_paths:
        path = Path(raw)
        name = _exe_name(raw)
        if name in FORBIDDEN_HELPER_NAMES:
            errors.append(f"forbidden helper may not be allowed: {name}")
        if name not in ALLOWED_HELPER_NAMES:
            errors.append(f"unknown helper may not be allowed: {name}")
        key = _norm_path(raw)
        if key in seen:
            errors.append(f"duplicate allowed helper: {raw}")
        seen.add(key)
        if check_exists and not path.exists():
            errors.append(f"allowed helper does not exist: {raw}")
    if policy.connect_app_path:
        if _exe_name(policy.connect_app_path) != CONNECT_APP_NAME:
            errors.append("connect-phase app must be TipFree.exe: "
                          + policy.connect_app_path)
        if _norm_path(policy.connect_app_path) in {
                _norm_path(p) for p in policy.allowed_paths}:
            errors.append("connect-phase app duplicates a helper")
        if check_exists and not Path(policy.connect_app_path).exists():
            errors.append("connect-phase app does not exist: "
                          + policy.connect_app_path)
    alias = policy.tun_alias or ""
    if not re.fullmatch(r"[A-Za-z0-9 _.\-]{1,64}", alias):
        errors.append(f"invalid TUN alias: {alias!r}")
    return errors


def decide(policy: Policy, *, app_path: str = "", interface_alias: str = "",
           loopback: bool = False, protocol: str = "tcp",
           local_port: int = 0, remote_port: int = 0,
           tunnel_allowed: bool = False,
           connecting: bool = False,
           icmp_type: int = 0) -> tuple[str, str]:
    """Mirror of the WFP decision, for leak tests and diagnostics.

    Permits (weight 15) outrank the hard block (weight 0) inside our
    sublayer; the TUN-interface permit exists only after ``TUN``.
    """
    if loopback:
        return "permit", "loopback"
    name = _exe_name(app_path) if app_path else ""
    if (name == "svchost.exe" and protocol.lower() == "udp"
            and (local_port, remote_port) in ((68, 67), (546, 547))):
        return "permit", "dhcp"
    if (protocol.lower() == "icmpv6"
            and icmp_type in (133, 134, 135, 136)):
        return "permit", "ndp"
    if (name == "svchost.exe" and remote_port == 53
            and protocol.lower() in ("udp", "tcp")
            and (connecting or (tunnel_allowed and interface_alias
                                in ("", policy.tun_alias)))):
        # Connecting: helpers resolve through the DNS client.
        # Sealed: the query routes into the TUN and is hijacked;
        # BLOCK (no TUN) removes it, so no DNS-name leak.
        return "permit", "dns-svchost"
    if (connecting and name == "svchost.exe"
            and (protocol.lower(), remote_port) in (
                ("udp", 5353), ("udp", 5355),
                ("tcp", 853), ("tcp", 80))):
        return "permit", "svchost-connecting"
    allowed = {_norm_path(p) for p in policy.allowed_paths}
    if app_path and _norm_path(app_path) in allowed:
        return "permit", "helper"
    if (connecting and app_path and policy.connect_app_path
            and _norm_path(app_path)
            == _norm_path(policy.connect_app_path)):
        return "permit", "connect-app"
    if tunnel_allowed and interface_alias == policy.tun_alias:
        return "permit", "tun-interface"
    return "block", "kill-switch-block"


def find_guard(app_dir: Path | None = None) -> Path | None:
    override = os.environ.get("TIPFREE_WFP_GUARD", "").strip()
    if override and Path(override).exists():
        return Path(override)
    root = app_dir or paths.app_dir()
    override_dir = os.environ.get("TIPFREE_BIN_DIR", "").strip()
    roots = [Path(override_dir)] if override_dir else []
    roots += [root / "bin", root, paths.bundle_root() / "bin",
              paths.bundle_root()]
    for candidate_root in roots:
        candidate = candidate_root / GUARD_EXE
        if candidate.exists():
            return candidate
    return None


def allowed_helper_paths(app_dir: Path | None = None) -> list[Path]:
    """Existing engine/output helpers beside the app (bin/ or root)."""
    root = app_dir or paths.app_dir()
    override_dir = os.environ.get("TIPFREE_BIN_DIR", "").strip()
    roots = [Path(override_dir)] if override_dir else []
    roots += [root / "bin", root, paths.bundle_root() / "bin",
              paths.bundle_root()]
    found: list[Path] = []
    for name in ALLOWED_HELPER_NAMES:
        for candidate_root in roots:
            candidate = candidate_root / name
            if candidate.exists():
                found.append(candidate)
                break
    return found


def connect_app_path(app_dir: Path | None = None) -> Path | None:
    """Exact TipFree.exe path allowed during the connecting phase.

    Frozen: sys.executable IS TipFree.exe. Dev/source runs return the
    packaged exe beside the helpers when present, else None (never
    whitelist python.exe — that would open egress for any script).
    """
    if getattr(sys, "frozen", False):
        exe = Path(sys.executable)
        return exe if exe.name.lower() == CONNECT_APP_NAME else None
    root = app_dir or paths.app_dir()
    for candidate in (root / "TipFree.exe",
                      paths.bundle_root() / "TipFree.exe"):
        if candidate.exists():
            return candidate
    return None


class KillSwitchManager:
    """Owns one guard helper + its owner-record section.

    ``command_prefix`` exists for tests (a fake guard speaking the same
    line protocol); production always runs the packaged native helper
    inside a kill-on-close job so an app crash removes the filters.
    """

    def __init__(self, log: Log | None = None,
                 owner_store: OwnerStore | None = None,
                 guard_path: Path | None = None,
                 admin_check: Callable[[], bool] = is_admin,
                 command_prefix: list[str] | None = None,
                 reply_timeout: float = 7.0):
        self.log = log or (lambda _m: None)
        self.store = owner_store or OwnerStore()
        self.guard_path = guard_path
        self.admin_check = admin_check
        self.command_prefix = command_prefix
        self.reply_timeout = reply_timeout
        self.status = STATUS_OFF
        self.last_error = ""
        self.policy: Policy | None = None
        self._proc: subprocess.Popen | None = None
        self._job: lifecycle.JobObject | None = None
        self._replies: queue.Queue = queue.Queue()
        self._reader: threading.Thread | None = None
        self._lock = threading.Lock()

    @property
    def running(self) -> bool:
        return (self.status in (STATUS_CONNECTING, STATUS_BLOCKING,
                                STATUS_TUNNEL)
                and self._proc is not None and self._proc.poll() is None)

    @property
    def blocking(self) -> bool:
        return self.running and self.status == STATUS_BLOCKING

    @property
    def connecting(self) -> bool:
        return self.running and self.status == STATUS_CONNECTING

    def _command(self, policy: Policy) -> list[str]:
        extra = (["--connect-app", policy.connect_app_path]
                 if policy.connect_app_path else [])
        if self.command_prefix is not None:
            return [*self.command_prefix, "--tun-alias", policy.tun_alias,
                    *extra, *policy.allowed_paths]
        guard = self.guard_path or find_guard()
        if guard is None or not Path(guard).exists():
            raise KillSwitchError(
                f"Kill Switch helper {GUARD_EXE} is not packaged beside "
                "TipFree (bin/); Kill Switch NOT active",
                code="HELPER_MISSING")
        return [str(guard), "--tun-alias", policy.tun_alias,
                *extra, *policy.allowed_paths]

    def start(self, allowed_paths, tun_alias: str = DEFAULT_TUN_ALIAS,
              connect_app: str | Path | None = None) -> dict:
        """Install the policy in CONNECTING phase.

        Helpers + TipFree.exe (bootstrap scans/PoW/DNS) may egress;
        everything else is hard-blocked and TUN is not yet allowed.
        Call seal_connected() after proof + TUN output start.
        """
        with self._lock:
            if self.running:
                return self._info()
            policy = Policy(tuple(str(p) for p in allowed_paths), tun_alias,
                            str(connect_app) if connect_app else "")
            errors = validate_policy(
                policy, check_exists=self.command_prefix is None)
            if errors:
                self._fail("; ".join(errors))
                raise KillSwitchError(self.last_error, code="POLICY_INVALID")
            if sys.platform == "win32" and self.command_prefix is None \
                    and not self.admin_check():
                self._fail("Kill Switch needs administrator access on "
                           "Windows (WFP); it is NOT active")
                raise KillSwitchError(self.last_error, code="ADMIN_REQUIRED")
            command = self._command(policy)  # may raise HELPER_MISSING
            # Owner record before the system mutation, like branch 3/4.
            self._record_section(policy, state="starting", pid=None)
            try:
                self._job = lifecycle.JobObject(self.log)
                # stdin stays open: EOF is the release signal, and the
                # kill-on-close job turns an app crash into that EOF.
                self._proc = self._job.spawn(
                    command, stdin=subprocess.PIPE, stdout=subprocess.PIPE,
                    stderr=subprocess.DEVNULL, text=True)
            except BaseException:
                self._cleanup_locked()
                raise
            self._start_reader()
            try:
                self._expect_ok("install Kill Switch policy")
            except BaseException:
                self._cleanup_locked()
                raise
            self.policy = policy
            self.status = STATUS_CONNECTING
            self.last_error = ""
            self._record_section(policy, state=STATUS_CONNECTING,
                                 pid=self._proc.pid)
            self.log("kill switch armed (connecting phase: TipFree + "
                     "helpers + loopback + DHCP only; everything else "
                     "blocked, TUN not yet allowed)")
            return self._info()

    def begin_connect(self) -> None:
        """Re-enter CONNECTING for a retry (TUN sealed, app allowed)."""
        with self._lock:
            if not self.running:
                raise KillSwitchError(
                    "Kill Switch guard is not running; cannot begin "
                    "connect phase", code="NOT_RUNNING")
            if self.status == STATUS_CONNECTING:
                return
            self._send("CONNECT")
            self._expect_ok("enter kill switch connecting phase")
            self.status = STATUS_CONNECTING
            if self.policy is not None:
                self._record_section(self.policy, state=self.status,
                                     pid=self._proc.pid if self._proc else None)
            self.log("kill switch: connecting phase (TipFree bootstrap "
                     "allowed, TUN sealed)")

    def seal_connected(self) -> None:
        """SEAL: drop TipFree.exe permit, permit TUN, one transaction."""
        with self._lock:
            if not self.running:
                raise KillSwitchError(
                    "Kill Switch guard is not running; cannot seal",
                    code="NOT_RUNNING")
            self._send("SEAL")
            self._expect_ok("seal kill switch and allow TUN")
            self.status = STATUS_TUNNEL
            if self.policy is not None:
                self._record_section(self.policy, state=self.status,
                                     pid=self._proc.pid if self._proc else None)
            self.log("kill switch sealed (TUN + helpers only; TipFree "
                     "direct egress blocked)")

    def set_tunnel(self, allowed: bool) -> None:
        """Allow TUN + seal app (connected) or seal TUN (engine died).

        BLOCK never re-allows TipFree.exe: after engine death the
        machine stays sealed until an explicit retry (begin_connect)
        or disconnect. TUN is the legacy spelling of SEAL.
        """
        with self._lock:
            if not self.running:
                raise KillSwitchError(
                    "Kill Switch guard is not running; cannot "
                    + ("allow TUN" if allowed else "block"),
                    code="NOT_RUNNING")
            self._send("SEAL" if allowed else "BLOCK")
            self._expect_ok("allow TUN interface" if allowed
                            else "block TUN interface")
            self.status = STATUS_TUNNEL if allowed else STATUS_BLOCKING
            if self.policy is not None:
                self._record_section(self.policy, state=self.status,
                                     pid=self._proc.pid if self._proc else None)
            self.log("kill switch: TUN interface allowed" if allowed
                     else "kill switch: TUN sealed, direct traffic blocked")

    def ping(self) -> bool:
        with self._lock:
            if not self.running:
                return False
            try:
                self._send("PING")
                self._expect_ok("ping WFP guard")
                return True
            except Exception:
                return False

    def stop(self) -> None:
        """Release the guard: EOF -> dynamic session ends -> filters gone."""
        with self._lock:
            was = self.status
            self._cleanup_locked()
            self.status = STATUS_OFF
            self.policy = None
            self._clear_record_section()
            if was in (STATUS_CONNECTING, STATUS_BLOCKING, STATUS_TUNNEL):
                self.log("kill switch released; WFP filters removed, "
                         "internet restored")

    # ---------- internals ----------
    def _info(self) -> dict:
        return {"status": self.status,
                "pid": self._proc.pid if self._proc else None,
                "tun_alias": self.policy.tun_alias if self.policy else "",
                "allowed": list(self.policy.allowed_paths) if self.policy else [],
                "connect_app": (self.policy.connect_app_path
                                if self.policy else "")}

    def _fail(self, message: str) -> None:
        self.status = STATUS_ERROR
        self.last_error = message
        self.log(f"kill switch error: {message}")

    def _start_reader(self) -> None:
        self._replies = queue.Queue()
        proc = self._proc

        def read() -> None:
            try:
                assert proc is not None and proc.stdout is not None
                for line in proc.stdout:
                    self._replies.put(line.strip())
            except Exception:
                pass
            finally:
                self._replies.put(None)

        self._reader = threading.Thread(
            target=read, name="tipfree-wfp-replies", daemon=True)
        self._reader.start()

    def _send(self, command: str) -> None:
        proc = self._proc
        if proc is None or proc.stdin is None:
            raise KillSwitchError("WFP guard command channel is closed",
                                  code="NOT_RUNNING")
        try:
            proc.stdin.write(command + "\n")
            proc.stdin.flush()
        except (BrokenPipeError, OSError) as exc:
            self._fail(f"WFP guard died while sending {command}: {exc}")
            raise KillSwitchError(self.last_error, code="GUARD_DIED") from exc

    def _expect_ok(self, what: str) -> None:
        try:
            reply = self._replies.get(timeout=self.reply_timeout)
        except queue.Empty as exc:
            self._fail(f"WFP guard did not respond to {what}")
            raise KillSwitchError(self.last_error, code="TIMEOUT") from exc
        if reply == "OK":
            return
        if reply and reply.startswith("ERROR "):
            code = reply[6:].strip()
            hint = (" (administrator access required)"
                    if code.upper() in ("00000005", "5") else "")
            self._fail(f"WFP {what} failed: ERROR {code}{hint}; "
                       "Kill Switch NOT active")
            raise KillSwitchError(self.last_error, code="WFP_ERROR")
        self._fail(f"WFP guard exited during {what}; Kill Switch NOT active")
        raise KillSwitchError(self.last_error, code="GUARD_DIED")

    def _cleanup_locked(self) -> None:
        proc, self._proc = self._proc, None
        if proc is not None:
            try:
                if proc.stdin is not None:
                    proc.stdin.close()  # EOF releases the dynamic session
            except Exception:
                pass
            try:
                proc.wait(timeout=2)
            except subprocess.TimeoutExpired:
                proc.kill()
                try:
                    proc.wait(timeout=3)
                except subprocess.TimeoutExpired:
                    self.log("kill switch guard did not exit; job close "
                             "will terminate it")
            except Exception:
                pass
            try:
                if proc.stdout is not None:
                    proc.stdout.close()
            except Exception:
                pass
        if self._job is not None:
            self._job.close()
            self._job = None

    def _record_section(self, policy: Policy, *, state: str,
                        pid: int | None) -> None:
        record = self.store.read_or_none()
        if record is None or record.get("pid") != os.getpid():
            record = new_record("kill-switch")
        record["kill_switch"] = {
            "state": state,
            "tun_alias": policy.tun_alias,
            "allowed": [_exe_name(p) for p in policy.allowed_paths],
            "helper": (helper_identity(pid, GUARD_EXE) if pid else None),
        }
        self.store.write(record)

    def _clear_record_section(self) -> None:
        record = self.store.read_or_none()
        if record is None or record.get("pid") != os.getpid():
            return
        if record.get("kill_switch") is not None:
            record["kill_switch"] = None
            # Keep the record while output/engine sections still own
            # system state; the coordinator clears it at the very end.
            if not record.get("proxy") and not record.get("helpers") \
                    and not record.get("tun") and not record.get("gateway"):
                self.store.clear(record.get("token"))
            else:
                self.store.write(record)
