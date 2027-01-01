"""One-tap problem report (idea 1, spec 2027-01-01).

Pure text logic, no Qt: build the fixed-format diagnostic report and
mask every secret before it can be copied or shared. Nothing is ever
sent automatically; the user copies or saves the text themselves.
"""

from __future__ import annotations

import platform
import re
from datetime import datetime

from .version import VERSION, VERSION_CODE

MASK = "***"
MAX_LOG_LINES = 300

# Order matters: whole proxy configs and URLs first, then key=value
# secrets, then identifiers (UUID/email/mobile/public IP), then paths.
_PATTERNS = (
    # Full proxy config links: keep only the protocol name.
    (re.compile(r"(?i)\b(vless|vmess|trojan|ss|ssr|hysteria2?|tuic|"
                r"wireguard|wg|anytls|shadowtls|socks5?|http)://\S+"),
     r"\1://***"),
    # Any URL carrying a secret query parameter.
    (re.compile(r"(?i)\bhttps?://\S*[?&](token|key|password|passwd|"
                r"secret|sub|auth|api[_-]?key)=\S*"),
     "https://***"),
    # Subscription-looking URLs (long opaque path segment).
    (re.compile(r"(?i)\bhttps?://[^\s/]+/(?:sub|subscribe|subscription)"
                r"/\S*"),
     "https://***"),
    # key=value / key: value secrets.
    (re.compile(r"(?i)\b(token|password|passwd|pwd|secret|credential|"
                r"api[_-]?key|authorization|cookie|private[_-]?key|"
                r"public[_-]?key|preshared[_-]?key|psk|uuid|sub[_-]?url|"
                r"subscription)\b\s*[:=]\s*\S+"),
     r"\1=***"),
    (re.compile(r"(?i)\bbearer\s+[A-Za-z0-9._~+/=-]+"), "Bearer ***"),
    (re.compile(r"\bghp_[A-Za-z0-9]{20,}\b"), MASK),
    (re.compile(r"\bgithub_pat_[A-Za-z0-9_]{20,}\b"), MASK),
    (re.compile(r"\bsk-[A-Za-z0-9_-]{16,}\b"), MASK),
    # UUID.
    (re.compile(r"\b[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-"
                r"[0-9a-fA-F]{4}-[0-9a-fA-F]{12}\b"), MASK),
    # Email.
    (re.compile(r"\b[A-Za-z0-9._%+-]+@[A-Za-z0-9.-]+\.[A-Za-z]{2,}\b"),
     MASK),
    # Mobile numbers (Iranian 09xxxxxxxxx, with/without +98, spaced).
    (re.compile(r"(?:\+98|0098|0)?9\d{2}[\s-]?\d{3}[\s-]?\d{4}\b"), MASK),
    # Public IPv4 (private/loopback ranges stay: they aid diagnosis
    # and identify nobody).
    (re.compile(r"\b(?!(?:10|127)\.)(?!(?:192\.168)\.)"
                r"(?!(?:172\.(?:1[6-9]|2\d|3[01]))\.)"
                r"(?:\d{1,3}\.){3}\d{1,3}\b"), MASK),
    # Personal paths.
    (re.compile(r"(?i)([A-Za-z]:\\Users\\)[^\\\s]+"), r"\1***"),
    (re.compile(r"/home/[^/\s]+"), "/home/***"),
)


# The labelled VPN exit IP is diagnostic data, not the user's own
# public IP (spec: mask the user's IP); keep ``exit_ip:``/``exit_ip=``
# lines intact while every unlabelled public IP is masked.
_EXIT_IP = re.compile(
    r"(?i)\b(exit_ip\s*[:=]\s*)(\d{1,3}(?:\.\d{1,3}){3})\b"
    r"|\bsubscription=(?:set \(masked\)|none\b)")


def mask_secrets(text: str) -> str:
    """Replace every secret-looking value with ``***``."""
    kept: list[str] = []

    def _stash(match: re.Match) -> str:
        kept.append(match.group(0))
        return f"\x00exit{len(kept) - 1}\x00"

    out = _EXIT_IP.sub(_stash, str(text))
    for pattern, replacement in _PATTERNS:
        out = pattern.sub(replacement, out)
    for index, original in enumerate(kept):
        out = out.replace(f"\x00exit{index}\x00", original)
    return out


def _device_line() -> str:
    system = platform.system() or "Windows"
    release = platform.release()
    machine = platform.machine()
    parts = [p for p in (system, release, machine) if p]
    return " ".join(parts) or "Windows"


def build_report(log_text: str = "", *, status: str = "قطع",
                 network: str = "نامشخص", lang: str = "fa",
                 now: datetime | None = None) -> str:
    """Fixed-format, fully masked problem report (spec 2027-01-01).

    ``status`` must only say «متصل» when real in-tunnel traffic has
    proven the connection; the caller owns that honesty.
    """
    stamp = (now or datetime.now().astimezone()).isoformat(
        timespec="seconds")
    lines = [ln for ln in str(log_text).splitlines() if ln.strip()]
    tail = lines[-MAX_LOG_LINES:]
    if lang == "fa":
        head = [
            "TipsTopNetwork — گزارش مشکل",
            "اپ: TipFree ویندوز",
            f"نسخه: {VERSION}+{VERSION_CODE}",
            f"دستگاه: {_device_line()}",
            f"شبکه: {network}",
            f"وضعیت: {status}",
            f"زمان: {stamp}",
            f"--- لاگ (ماسک‌شده، حداکثر {MAX_LOG_LINES} خط آخر) ---",
        ]
        empty = "لاگی ثبت نشده"
        foot = "--- پایان گزارش ---"
    else:
        head = [
            "TipsTopNetwork — Problem report",
            "App: TipFree Windows",
            f"Version: {VERSION}+{VERSION_CODE}",
            f"Device: {_device_line()}",
            f"Network: {network}",
            f"Status: {status}",
            f"Time: {stamp}",
            f"--- Log (masked, last {MAX_LOG_LINES} lines max) ---",
        ]
        empty = "No log recorded"
        foot = "--- End of report ---"
    body = [mask_secrets(ln) for ln in tail] if tail else [empty]
    return mask_secrets("\n".join(head + body + [foot]))
