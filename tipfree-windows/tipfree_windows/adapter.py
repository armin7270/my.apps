"""Engine adapter contract between the desktop UI and coordinators.

Branch 6 makes this real: the adapter delegates to
``coordinators.EngineCoordinator`` (per-engine coordinator/status/store,
Auto race, unified sing-box output, WFP Kill Switch). "Connected" is
returned only after scan -> start -> real traffic -> exit proof ->
output, exactly like the current app. ``EngineNotWired`` remains for
callers that construct the adapter without coordinators (tests).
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
    """UI-facing adapter; real coordinators injected by main.py."""

    def __init__(self, coordinator=None):
        self.coordinator = coordinator

    def connect(self, request: ConnectRequest, on_step,
                settings=None):
        if self.coordinator is None:
            on_step("scan")
            raise EngineNotWired(
                f"engine coordinator for {request.engine!r} is not "
                "constructed")
        if settings is None:
            raise EngineNotWired("connect requires the settings snapshot")
        return self.coordinator.connect(settings, on_step)

    def disconnect(self) -> None:
        if self.coordinator is not None:
            self.coordinator.disconnect("adapter")

    def kill_switch_status(self) -> str:
        if self.coordinator is None:
            return ""
        return self.coordinator.kill_switch_status()

    def kill_switch_error(self) -> str:
        if self.coordinator is None:
            return ""
        return self.coordinator.kill_switch_error()

    def traffic_totals(self):
        if self.coordinator is None:
            return None
        getter = getattr(self.coordinator, "traffic_totals", None)
        return getter() if callable(getter) else None

    def engine_status(self, key: str) -> dict:
        if self.coordinator is None:
            return {}
        return self.coordinator.engine_status(key)
