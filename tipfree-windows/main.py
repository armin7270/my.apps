"""TipFree for Windows — native desktop entry point.

Branch 3 lifecycle (single instance, pre-UI owner-record recovery,
proxy watchdog, ordered shutdown) plus branch 6 real engine
coordinators behind the adapter contract. Skeleton on the
UAC-SNI-Spoofer-Windows 1.1.4 desktop architecture (PySide6/Qt),
rebuilt for TipFree's own free engines only.
"""

from __future__ import annotations

import sys
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parent))

from PySide6.QtGui import QIcon
from PySide6.QtWidgets import QApplication

from tipfree_windows import gateway, lifecycle, output, paths
from tipfree_windows.adapter import EngineAdapter
from tipfree_windows.coordinators import EngineCoordinator
from tipfree_windows.state import LogBuffer
from tipfree_windows.ui import MainWindow
from tipfree_windows.version import VERSION


def main(argv: list[str] | None = None) -> int:
    argv = list(argv if argv is not None else sys.argv)
    # Proxy watchdog: detached, no UI, no single-instance claim. It waits
    # for the owning TipFree process to die, then restores exactly the
    # system state its token proves is ours.
    if len(argv) >= 3 and argv[1] == "--proxy-watchdog":
        return lifecycle.watchdog_main(argv[2])

    app = QApplication(argv)
    app.setApplicationName("TipFree")
    app.setApplicationVersion(VERSION)
    app.setOrganizationName("TipsTopNetwork")
    app.setQuitOnLastWindowClosed(False)  # close = tray; quit is explicit
    icon_path = paths.bundle_root() / "assets" / "icon.png"
    if icon_path.exists():
        app.setWindowIcon(QIcon(str(icon_path)))

    window_holder: dict[str, MainWindow] = {}

    def show_existing() -> None:
        window = window_holder.get("window")
        if window is not None:
            lifecycle.raise_window(window)

    single = lifecycle.SingleInstance(on_show=show_existing)
    if not single.acquire():
        return 0  # existing window was raised; second launch exits

    paths.ensure_data_dir()
    log = LogBuffer()
    # Recovery before UI: only state the owner record proves is ours,
    # and only when its owner process is really dead.
    try:
        report = lifecycle.recover_stale_output(
            log=lambda m: log.add(m),
            gateway_recoverer=gateway.recover_gateway)
        if not report.skipped:
            log.add(report.summary())
    except Exception as exc:  # recovery must never block startup
        log.add(f"pre-UI recovery error: {exc}", "ERROR")

    output_manager = output.OutputManager(log=lambda m: log.add(m))

    def detail(engine: str, message: str) -> None:
        window = window_holder.get("window")
        if window is not None:
            window.connect_detail.emit(engine, message)

    def on_death(message: str) -> None:
        window = window_holder.get("window")
        if window is not None:
            window.engine_died.emit(message)

    coordinator = EngineCoordinator(
        log=lambda m: log.add(m), output_manager=output_manager,
        detail=detail, on_death=on_death)
    window = MainWindow(log_buffer=log, adapter=EngineAdapter(coordinator),
                        output_manager=output_manager)
    window_holder["window"] = window
    app.aboutToQuit.connect(window.shutdown_once)
    window.show()
    try:
        return app.exec()
    finally:
        window.shutdown_once()
        single.release()


if __name__ == "__main__":
    raise SystemExit(main())
