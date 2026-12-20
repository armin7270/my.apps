# PyInstaller spec — TipFree Windows desktop (onedir, windowed).
# Build: pyinstaller --noconfirm TipFree.spec  ->  dist/TipFree/TipFree.exe
from pathlib import Path

ROOT = Path(SPECPATH)

datas = [(str(ROOT / "assets"), "assets"),
         (str(ROOT / "NOTICE.md"), "."),
         (str(ROOT / "LICENSE"), ".")]
# Branch 6 helpers staged by tools/stage-helpers.ps1 land in
# _internal/bin, where helpers.find_helper / output.find_singbox /
# killswitch.find_guard look first inside the bundle.
if (ROOT / "bin").is_dir():
    datas.append((str(ROOT / "bin"), "bin"))

a = Analysis(
    [str(ROOT / "main.py")],
    pathex=[str(ROOT)],
    binaries=[],
    datas=datas,
    hiddenimports=[],
    hookspath=[],
    runtime_hooks=[],
    excludes=["tkinter"],
    noarchive=False,
)
pyz = PYZ(a.pure)
exe = EXE(
    pyz,
    a.scripts,
    [],
    exclude_binaries=True,
    name="TipFree",
    debug=False,
    strip=False,
    upx=False,
    console=False,
    icon=str(ROOT / "assets" / "icon.ico"),
    version=str(ROOT / "version_info.txt"),
)
coll = COLLECT(
    exe,
    a.binaries,
    a.datas,
    strip=False,
    upx=False,
    name="TipFree",
)
