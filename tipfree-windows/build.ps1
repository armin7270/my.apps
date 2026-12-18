# TipFree Windows desktop build: stage helpers, PyInstaller bundle,
# Inno Setup. Usage: .\build.ps1 [-Version 3.1.0] [-SkipHelpers]
# -SkipHelpers is a dev-only skeleton build: engines then fail
# honestly at runtime instead of pretending to connect.
param(
    [string]$Version = "3.1.0",
    [switch]$SkipHelpers
)
$ErrorActionPreference = "Stop"
Set-Location $PSScriptRoot

if ($SkipHelpers) {
    Write-Warning "SkipHelpers: bundle will have no engine helpers; engines fail honestly"
} else {
    .\tools\stage-helpers.ps1 -Destination "$PSScriptRoot\bin"
}

python -m pip install -r requirements-dev.txt
python -m PyInstaller --noconfirm TipFree.spec
if (-not (Test-Path "dist\TipFree\TipFree.exe")) { throw "PyInstaller bundle missing" }

if (-not $SkipHelpers) {
    $required = @(
        "tipfree-wfp-guard.exe", "uac-direct.exe", "uac-psiphon.exe",
        "server_entries.txt", "geph5-client.exe", "tor.exe",
        "lyrebird.exe", "geoip", "geoip6", "tor-bridges-webtunnel.txt",
        "sing-box.exe", "HELPER-MANIFEST.txt",
        "licenses\NOTICE.md", "licenses\GPL-3.0.txt",
        "licenses\AGPL-3.0-direct.txt", "licenses\geph-MPL-2.0.txt",
        "licenses\tor-BSD-3-Clause.txt", "licenses\sing-box-LICENSE.txt"
    )
    foreach ($name in $required) {
        $path = "dist\TipFree\_internal\bin\$name"
        if (-not (Test-Path $path) -or (Get-Item $path).Length -eq 0) {
            throw "bundle missing helper $name"
        }
    }
    Write-Host "bundle helpers verified in dist\TipFree\_internal\bin"
}

$iscc = Get-Command ISCC.exe -ErrorAction SilentlyContinue
if (-not $iscc) {
    $candidate = "${env:ProgramFiles(x86)}\Inno Setup 6\ISCC.exe"
    if (Test-Path $candidate) { $iscc = $candidate }
}
if ($iscc) {
    & $iscc "/DDistDir=$PSScriptRoot\dist\TipFree" "/DAppVersion=$Version" "installer\TipFree.iss"
    if ($LASTEXITCODE -ne 0) { throw "Inno Setup failed" }
    Get-FileHash "installer\Output\TipFree-$Version-Setup.exe" -Algorithm SHA256
} else {
    Write-Warning "Inno Setup not found; portable bundle is in dist\TipFree"
}
