This folder is bundled into the Windows app image by jpackage
(see desktop/build.gradle.kts → appResourcesRootDir).

The GitHub Actions workflow (build-windows) downloads the pinned engine
binaries into engines/ here BEFORE packaging, e.g.:

    engines/xray.exe      (+ geoip.dat / geosite.dat from the Xray release)

At runtime the app looks for engines in, in order:
  1. %TTN_ENGINES_DIR%
  2. <app resources>/engines   ← this bundle lands here
  3. ./engines                 (dev runs)
  4. %APPDATA%/TipsTopNetwork/engines   (drop xray.exe here by hand)

Do not commit real binaries from a local machine — CI fetches them pinned.
