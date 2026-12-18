"""Engine adapter contract between the desktop skeleton and cores.

Branches 1-2 deliver identity + skeleton. The healthy native cores of
the current Windows build (direct/pow/tor/geph/clean-ip C++ engines and
the TUN helper under tipstopnetwork-redesign/windows) are preserved and
will be driven by per-engine coordinators in branch 6 through this
contract. Until then the adapter fails honestly: the UI walks the live
steps and reports the missing wiring instead of faking a connection.
"""

from __future__ import annotations

from dataclasses import dataclass


class EngineNotWired(RuntimeError):
    pass


@dataclass(frozen=True)
class ConnectRequest:
    engine: str
    connection_mode: str          # tun | proxy | local
    country: str
    country_lock: bool
    kill_switch: bool
    iran_direct: bool
    routing_mode: str
    proxy_port: int


class EngineAdapter:
    """Branch-6 coordinators implement this; skeleton raises."""

    def connect(self, request: ConnectRequest, on_step) -> None:
        on_step("scan")
        raise EngineNotWired(
            f"engine coordinator for {request.engine!r} is branch 6 work")

    def disconnect(self) -> None:
        return None
