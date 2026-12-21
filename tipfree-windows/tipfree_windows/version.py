"""Windows-only identity for TipFree desktop.

Branch 1 of the Windows rebuild: the desktop app carries its OWN version
and code, independent from Android (3.0.21+22) and from the manifest
top level. The updater compares only against the manifest ``windows``
section, so an Android release can never trigger a Windows update loop
again (the 3.0.21-on-3.0.20 loop fixed in branch 0).
"""

APP_NAME = "TipFree"
BRAND_NAME = "TipsTopNetwork"
PLATFORM = "windows"

# First release of the native desktop skeleton (branches 1-2).
# Previous Windows build was 3.0.21 code 22 (Flutter shell, branch 0).
VERSION = "3.2.11"
VERSION_CODE = 36

# Same Inno Setup AppId as the previous Windows app on purpose:
# installing over it upgrades in place (one uninstall entry).
APP_ID = "{7C4D9A21-5E6B-4F03-9D8A-2B1C5E7A9046}"
