"""Build identity stamped by CI (build-windows-py.yml) before packaging.

The workflow regenerates this file with BUILD_NUMBER = github.run_number so
the in-app updater can compare like-for-like against the public release
named "Windows build #<run_number>". Local/dev runs keep 0 ("unknown"),
which the updater treats as older than any published build.
"""

BUILD_NUMBER = 0
BUILD_DATE = ""
APP_VERSION = ""  # stamped from uac_desktop.__version__ by CI
