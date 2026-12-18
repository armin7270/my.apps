"""TipFree for Windows — native desktop entry point.

Skeleton on the UAC-SNI-Spoofer-Windows 1.1.4 desktop architecture
(PySide6/Qt, sidebar window, tray lifecycle), rebuilt for TipFree's own
free engines only. Single-instance via QLocalServer; stale-output
recovery before UI deepens in branch 3.
"""

from __future__ import annotations

import sys
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parent))

from PySide6.QtCore import QSharedMemory
from PySide6.QtGui import QIcon
from PySide6.QtWidgets import QApplication

from tipfree_windows import paths
from tipfree_windows.ui import MainWindow
from tipfree_windows.version import VERSION


def main(argv: list[str] | None = None) -> int:
    app = QApplication(argv or sys.argv)
    app.setApplicationName("TipFree")
    app.setApplicationVersion(VERSION)
    app.setOrganizationName("TipsTopNetwork")
    icon_path = paths.bundle_root() / "assets" / "icon.png"
    if icon_path.exists():
        app.setWindowIcon(QIcon(str(icon_path)))
    # Single instance: a second launch exits instead of stacking windows
    # (full raise-existing-window handoff is branch 3 lifecycle work).
    guard = QSharedMemory("TipFree-Windows-single-instance")
    if not guard.create(1):
        return 0
    paths.ensure_data_dir()
    window = MainWindow()
    window.show()
    return app.exec()


if __name__ == "__main__":
    raise SystemExit(main())
