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

from tipfree_windows import elevation, gateway, install, lifecycle, output, paths, system, updater
from tipfree_windows.console import emit_line
from tipfree_windows.adapter import EngineAdapter
from tipfree_windows.coordinators import EngineCoordinator
from tipfree_windows.state import LogBuffer
from tipfree_windows.ui import MainWindow
from tipfree_windows.version import VERSION, VERSION_CODE


def cleanup_uninstall(keep_pending: bool = False,
                      out_file: str = "") -> int:
    """--cleanup-uninstall: leave no proxy/TUN/Kill Switch/helper.

    Run by the Inno uninstaller (and before an in-place upgrade)
    while the app files still exist. Only state the owner record
    proves is ours is touched; user data/settings in
    %APPDATA%\\TipFree are preserved.
    """
    import json as _json
    actions: list[str] = []
    try:
        from tipfree_windows.owner import (OwnerStore, identity_alive,
                                           process_exe_name)
        record = OwnerStore().read_or_none()
        if record and identity_alive(record.get("pid"),
                                     record.get("create_time")):
            pid = int(record["pid"])
            if process_exe_name(pid).lower() == "tipfree.exe":
                if lifecycle.terminate_pid(pid, timeout=8.0):
                    actions.append(f"stopped running TipFree pid={pid}")
        report = lifecycle.recover_stale_output(
            log=lambda m: actions.append(m),
            gateway_recoverer=gateway.recover_gateway)
        actions.append(report.summary())
        ok = report.ok or bool(report.skipped)
    except Exception as exc:  # cleanup must never block uninstall
        actions.append(f"cleanup error: {exc}")
        ok = False
    try:
        removed, detail = system.set_start_with_windows(False)
        actions.append(f"start-with-windows removed: {detail}")
    except Exception as exc:
        actions.append(f"start-with-windows removal error: {exc}")
    if not keep_pending:
        updater.clear_pending()
    for name in ("singbox.json",):
        try:
            (paths.data_dir() / name).unlink(missing_ok=True)
        except OSError:
            pass
    emit_line(_json.dumps({"cleanup": "ok" if ok else "partial",
                       "actions": actions}, ensure_ascii=False), out_file)
    return 0 if ok else 1


def main(argv: list[str] | None = None) -> int:
    argv = list(argv if argv is not None else sys.argv)
    # Headless modes first: no QApplication, no single-instance claim.
    out_file = ""
    if "--out" in argv:
        idx = argv.index("--out")
        if idx + 1 < len(argv):
            out_file = argv[idx + 1]
    if len(argv) >= 2 and argv[1] == "--version":
        emit_line(f"TipFree Windows {VERSION} code {VERSION_CODE}",
                  out_file)
        return 0
    if len(argv) >= 2 and argv[1] == "--install-info":
        import json as _json
        emit_line(_json.dumps(install.install_info(),
                              ensure_ascii=False), out_file)
        return 0
    if len(argv) >= 2 and argv[1] == "--cleanup-uninstall":
        return cleanup_uninstall(
            keep_pending="--keep-pending" in argv, out_file=out_file)
    if len(argv) >= 3 and argv[1] == "--update-worker":
        wait_pid = 0
        relaunch = ""
        dry_run = "--dry-run" in argv
        for i, arg in enumerate(argv):
            if arg == "--wait-pid" and i + 1 < len(argv):
                try:
                    wait_pid = int(argv[i + 1])
                except ValueError:
                    wait_pid = 0
            elif arg == "--relaunch" and i + 1 < len(argv):
                relaunch = argv[i + 1]
        return updater.run_update_worker(
            Path(argv[2]), wait_pid=wait_pid, relaunch=relaunch,
            dry_run=dry_run, out_file=out_file)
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

    handoff, connect_after = elevation.parse_handoff(argv)
    single = lifecycle.SingleInstance(on_show=show_existing)
    # Elevated handoff: wait for the normal copy to release the
    # single-instance lock instead of notifying it and exiting.
    if not single.acquire(wait_seconds=20.0 if handoff else 0.0):
        return 0  # existing window was raised; second launch exits

    paths.ensure_data_dir()
    updater.cleanup_stale_worker_dirs()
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

    def on_heal(event: dict) -> None:
        window = window_holder.get("window")
        if window is not None:
            window.engine_healing.emit(event)

    coordinator = EngineCoordinator(
        log=lambda m: log.add(m), output_manager=output_manager,
        detail=detail, on_death=on_death, on_heal=on_heal)
    window = MainWindow(log_buffer=log, adapter=EngineAdapter(coordinator),
                        output_manager=output_manager,
                        connect_after_start=connect_after)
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
