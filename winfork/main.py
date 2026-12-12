from __future__ import annotations

import os
import sys
import ctypes

os.environ.setdefault("QT_ENABLE_HIGHDPI_SCALING", "1")
os.environ.setdefault("QT_SCALE_FACTOR_ROUNDING_POLICY", "PassThrough")

# Crash evidence: native faults + unhandled Python exceptions land in
# %APPDATA%\TipsTopNetwork\crash.log instead of vanishing silently.
try:
    import faulthandler as _fh
    import traceback as _tb
    _crash_dir = os.path.join(os.getenv("APPDATA", os.path.expanduser("~")), "TipsTopNetwork")
    os.makedirs(_crash_dir, exist_ok=True)
    _crash_fh = open(os.path.join(_crash_dir, "crash.log"), "a", encoding="utf-8")
    _fh.enable(file=_crash_fh)
    _orig_excepthook = sys.excepthook
    def _excepthook(exc_type, exc, tb):
        try:
            _crash_fh.write("[unhandled]\n" + "".join(_tb.format_exception(exc_type, exc, tb)))
            _crash_fh.flush()
        except Exception:
            pass
        _orig_excepthook(exc_type, exc, tb)
    sys.excepthook = _excepthook
except Exception:
    pass

from uac_desktop.engine import WindowsProxy
from uac_desktop.gateway import GatewayManager


_INSTANCE_MUTEX = None


def is_admin() -> bool:
    if sys.platform != "win32":
        return True
    try:
        return bool(ctypes.windll.shell32.IsUserAnAdmin())
    except Exception:
        return False





def acquire_single_instance() -> bool:
    global _INSTANCE_MUTEX
    if sys.platform != "win32":
        return True
    kernel32 = ctypes.windll.kernel32
    _INSTANCE_MUTEX = kernel32.CreateMutexW(None, False, "Local\\TipsTopNetwork-v1")
    return bool(_INSTANCE_MUTEX) and kernel32.GetLastError() != 183




def gateway_watchdog_mode(arguments: list[str]) -> int | None:
    return GatewayManager.watchdog_mode(arguments)




def run_event_loop(app, window) -> int:
    """Guarantee a final in-process restore; the watchdog is the hard-kill fallback."""
    owner = WindowsProxy.process_identity()
    cleanup_ok = True
    try:
        code = int(app.exec())
    finally:


        try:
            window.shutdown()
        except Exception:
            cleanup_ok = False
        try:
            window.engine.stop(notify=False)
        except Exception:
            cleanup_ok = False
        try:
            gateway = getattr(window.engine, "gateway", None)
            if gateway is not None:
                cleanup_ok = gateway.recover(force=True) is not False and cleanup_ok
        except Exception:
            cleanup_ok = False
        try:
            from uac_desktop.process_win import cleanup_bin_helpers
            cleanup_bin_helpers()
        except Exception:
            cleanup_ok = False
        try:
            WindowsProxy.recover_stale(expected_pid=int(owner["pid"]),
                                       expected_create_time=float(owner["create_time"]))
        except Exception:
            cleanup_ok = False

    update = getattr(window, "_prepared_update", None)
    if update is not None:
        from uac_desktop.updater import discard_update, launch_worker

        try:
            if (not cleanup_ok or not window._update_shutdown_ok or window._engine_busy()
                    or window.engine.system_proxy.has_pending_restore):
                raise RuntimeError("Connection or Windows proxy cleanup is still pending")
            launch_worker(update)
        except Exception as error:
            discard_update(update)
            ctypes.windll.user32.MessageBoxW(None, f"Update cancelled.\n{error}", "TipsTopNetwork", 0x30)
    return code


def main() -> int:
    gateway_watchdog_result = gateway_watchdog_mode(sys.argv[1:])
    if gateway_watchdog_result is not None:
        return gateway_watchdog_result



    try:
        WindowsProxy.recover_stale()
    except Exception:
        pass
    try:
        GatewayManager().recover()
    except Exception:
        pass

    # One-time 1.1.1 data reset: after proxy/gateway were restored from the OLD
    # owner files, before anything loads settings/profiles.
    try:
        from uac_desktop import data_reset
        data_reset.run()
    except Exception:
        pass

    from PySide6.QtGui import QFont, QFontDatabase, QIcon
    from PySide6.QtWidgets import QApplication
    from uac_desktop.paths import ASSETS, SETTINGS_FILE
    from uac_desktop import theme as _theme
    from uac_desktop.ui import MainWindow, combined_app_style
    # Resolve the stored theme BEFORE any stylesheet or widget exists, so
    # QSS tokens and custom painters (background, disc, rail) can never
    # start in different modes (light panels over dark background).
    _stored = {}
    try:
        import json as _json
        _stored = _json.loads(SETTINGS_FILE.read_text(encoding="utf-8"))
    except Exception:
        _stored = {}
    _pref = _stored.get("theme_mode") if isinstance(_stored, dict) else "dark"
    _theme.set_theme_mode(_pref if _pref in ("dark", "light", "system") else "dark")
    _language = _stored.get("language") if isinstance(_stored, dict) else "fa"

    app = QApplication(sys.argv)
    app.setApplicationName("TipsTopNetwork")
    app.setOrganizationName("TipsTopNetwork")
    if not acquire_single_instance():
        from PySide6.QtWidgets import QMessageBox
        QMessageBox.information(None, "TipsTopNetwork", "TipsTopNetwork is already running.")
        return 0
    WindowsProxy.recover_stale()
    try:
        GatewayManager().recover()
    except Exception:
        pass
    from uac_desktop import fonts as ui_fonts
    ui_fonts.load_fonts()
    ui_fonts.apply_app_font(app, "en")
    icon = ASSETS / "icon.png"
    if icon.exists():
        app.setWindowIcon(QIcon(str(icon)))
    app.setStyleSheet(combined_app_style(_language if _language in ("fa", "en") else "fa"))
    window = MainWindow()
    app.aboutToQuit.connect(window.shutdown)
    window.show()
    return run_event_loop(app, window)


if __name__ == "__main__":
    raise SystemExit(main())
