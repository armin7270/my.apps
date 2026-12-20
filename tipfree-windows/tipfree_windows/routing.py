"""Routing rules validation (all / bypass / only + direct domain/IP).

Branch 2 wires the page to real validated, persisted rules; branch 4
turns them into sing-box process/domain/IP rules in the output layer.
Validation lives here so UI, backup import and the future rule builder
share exactly one definition of a legal entry.
"""

from __future__ import annotations

import ipaddress
import re

_DOMAIN_RE = re.compile(
    r"^(?=.{1,253}$)([a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?\.)+[a-z]{2,63}$")
# Real process names carry +, @ and unicode too (3.2.7: the picker
# silently rejected such names, so the selection never saved).
_PROCESS_RE = re.compile(r"^[^\\/:*?\"<>|]+\.exe$", re.IGNORECASE)


def normalize_domain(value: str) -> str:
    v = value.strip().lower()
    for prefix in ("https://", "http://"):
        if v.startswith(prefix):
            v = v[len(prefix):]
    v = v.split("/")[0].split(":")[0].rstrip(".")
    if v.startswith("*."):
        v = v[2:]
    if not _DOMAIN_RE.match(v):
        raise ValueError(f"invalid domain: {value!r}")
    return v


def normalize_ip_or_cidr(value: str) -> str:
    v = value.strip()
    try:
        if "/" in v:
            return str(ipaddress.ip_network(v, strict=False))
        return str(ipaddress.ip_address(v))
    except ValueError:
        raise ValueError(f"invalid IP/CIDR: {value!r}") from None


def normalize_process(value: str) -> str:
    v = value.strip().strip('"')
    v = v.replace("\\", "/").rsplit("/", 1)[-1]
    if not _PROCESS_RE.match(v):
        raise ValueError(f"invalid process name: {value!r}")
    return v


def add_unique(items: list, value: str) -> list:
    # Windows process names are case-insensitive: Chrome.exe and
    # chrome.exe are one selection, never two rules.
    if value.lower() not in {str(item).lower() for item in items}:
        items.append(value)
    return items
