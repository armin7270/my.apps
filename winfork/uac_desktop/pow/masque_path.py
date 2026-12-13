"""PowMasquePath — validated-MASQUE gate for the Psiphon inner leg.

Phase 4 of the upstream port: Psiphon may only start (or retry) on a
MASQUE outer path that has carried a real HTTPS payload, not merely a
process that reported ready. ``wait_ready`` alone proved false-ready in
the field (MASQUE up, every DNS/HTTPS request through the SOCKS timing
out), so the coordinator validates the chain SOCKS with real HTTPS
(parallel endpoints, any success counts — one filtered host must
not hold Psiphon hostage) and records the verdict here;
``require`` is the gate.
"""

from __future__ import annotations

import threading
import time
from dataclasses import dataclass, field


@dataclass
class PowMasquePath:
    """Validation state of the current MASQUE outer leg."""

    protocol: str = ""
    transport: str = ""
    peer: str = ""
    validated_at: float = 0.0
    detail: str = ""
    _lock: threading.Lock = field(default_factory=threading.Lock, repr=False)

    @property
    def is_masque(self) -> bool:
        return self.protocol == "masque"

    @property
    def validated(self) -> bool:
        with self._lock:
            return bool(self.validated_at) and self.is_masque

    def mark_validated(self, protocol: str, transport: str, peer: str = "",
                       detail: str = "") -> None:
        with self._lock:
            self.protocol = protocol
            self.transport = transport
            self.peer = peer
            self.detail = detail
            self.validated_at = time.monotonic() if protocol == "masque" else 0.0

    def invalidate(self, reason: str = "") -> None:
        with self._lock:
            self.validated_at = 0.0
            if reason:
                self.detail = reason

    def require(self) -> tuple[bool, str]:
        """(allowed, reason). Non-MASQUE outer legs are not gated here."""
        with self._lock:
            if not self.is_masque:
                return True, "outer leg is not MASQUE"
            if self.validated_at:
                return True, self.detail or "MASQUE path validated"
            return False, self.detail or "MASQUE path not validated yet"
