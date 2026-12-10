import importlib.util
import os

from PyInstaller.utils.hooks import collect_data_files, collect_submodules

# TIP SSH (paramiko, LGPL-2.1-or-later) + its crypto stack, and PySocks
# (requests socks5h:// support). paramiko is pure Python; cryptography /
# bcrypt / PyNaCl ship compiled wheels whose binaries PyInstaller's hooks
# collect. License texts are bundled unmodified under licenses/ (LGPL
# notice + replaceability: onedir layout keeps them as separate files).
_license_datas = []
for _dist_name, _pkg in (('paramiko', 'paramiko'), ('cryptography', 'cryptography'),
                         ('bcrypt', 'bcrypt'), ('PyNaCl', 'nacl'),
                         ('PySocks', 'socks')):
    _candidates = []
    _spec = importlib.util.find_spec(_pkg)
    if _spec is not None and _spec.submodule_search_locations:
        _dir = list(_spec.submodule_search_locations)[0]
        _candidates += [os.path.join(_dir, _n) for _n in
                        ('LICENSE', 'LICENSE.txt', 'LICENSE.rst', 'NOTICE')]
    try:
        from importlib import metadata as _metadata
        for _file in _metadata.distribution(_dist_name).files or []:
            if os.path.basename(str(_file)).upper().startswith(
                    ('LICENSE', 'NOTICE', 'COPYING')):
                _candidates.append(str(_metadata.distribution(_dist_name)
                                       .locate_file(_file)))
    except Exception:
        pass
    for _path in _candidates:
        if os.path.isfile(_path):
            _license_datas.append((_path, f'licenses/{_pkg}'))
            break

datas = [
    ('assets', 'assets'),

    ('bin/xray.exe', 'bin'),
    ('bin/geoip.dat', 'bin'),
    ('bin/geosite.dat', 'bin'),

    ('bin/sing-box.exe', 'bin'),
    ('bin/libcronet.dll', 'bin'),
    ('bin/sing-box-LICENSE', 'bin'),

    ('bin/aether.exe', 'bin'),
    ('core/aether/SOURCE.json', 'licenses/aether'),
    ('core/aether/LICENSE', 'licenses/aether'),
    ('core/quiche/COPYING', 'licenses/quiche'),
    ('bin/keyfetch-net.ps1', 'bin'),

    # Extra engines (Blackdey parity): Tor + WebTunnel, Geph, Foxy.
    ('bin/tor.exe', 'bin'),
    ('bin/lyrebird.exe', 'bin'),
    ('bin/tor-geoip', 'bin'),
    ('bin/tor-geoip6', 'bin'),
    ('bin/geph5-client.exe', 'bin'),
    ('bin/foxybox.exe', 'bin'),
    ('bin/uac-psiphon.exe', 'bin'),
    ('bin/uac-pow-guard.exe', 'bin'),
    ('bin/uac-direct.exe', 'bin'),
    ('bin/uac-direct-xray.exe', 'bin'),
    ('bin/uac-direct-xray-LICENSE', 'licenses/direct-xray'),
    ('bin/uac-direct-mask.exe', 'bin'),
    ('bin/uac-direct-guard.exe', 'bin'),
    ('core/direct/SOURCE.json', 'licenses/direct'),
    ('core/direct/LICENSE', 'licenses/direct'),
    ('core/direct/BYEDPI-LICENSE', 'licenses/direct'),

    ('wizard guider', 'wizard guider'),
    (
        'third_party/patterniha_sni_spoofing',
        'third_party/patterniha_sni_spoofing',
    ),
]
datas += collect_data_files('pydivert.windivert_dll')
datas += _license_datas

a = Analysis(
    ['main.py'],
    pathex=[],
    datas=datas,
    hiddenimports=collect_submodules('dns') + collect_submodules('paramiko')
    + ['socks', 'bcrypt', 'nacl', 'cryptography'],
    hookspath=[],
    hooksconfig={},
    runtime_hooks=[],
    excludes=[
        'tkinter', 'kivy', 'kivymd', 'pygame', 'arcade', 'playwright',
        'numpy', 'matplotlib', 'IPython', 'pytest', 'PIL',
        'pygments', 'jedi',
    ],
    noarchive=False,
    optimize=0,
)
pyz = PYZ(a.pure)
exe = EXE(
    pyz,
    a.scripts,
    [],
    exclude_binaries=True,
    name='TipsTopNetwork',
    debug=False,
    bootloader_ignore_signals=False,
    strip=False,
    upx=False,
    console=False,
    icon='assets/icon.ico',
    uac_admin=True,
)
coll = COLLECT(
    exe,
    a.binaries,
    a.datas,
    strip=False,
    upx=False,
    upx_exclude=[],
    name='TipsTopNetwork',
)

