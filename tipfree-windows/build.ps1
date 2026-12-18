# TipFree Windows desktop build: PyInstaller bundle + Inno Setup.
# Usage: .\build.ps1 [-Version 3.1.0]
param([string]$Version = "3.1.0")
$ErrorActionPreference = "Stop"
Set-Location $PSScriptRoot

python -m pip install -r requirements-dev.txt
python -m PyInstaller --noconfirm TipFree.spec
if (-not (Test-Path "dist\TipFree\TipFree.exe")) { throw "PyInstaller bundle missing" }

$iscc = Get-Command ISCC.exe -ErrorAction SilentlyContinue
if (-not $iscc) {
    $candidate = "${env:ProgramFiles(x86)}\Inno Setup 6\ISCC.exe"
    if (Test-Path $candidate) { $iscc = $candidate }
}
if ($iscc) {
    & $iscc "/DDistDir=$PSScriptRoot\dist\TipFree" "/DAppVersion=$Version" "installer\TipFree.iss"
    Get-FileHash "installer\Output\TipFree-$Version-Setup.exe" -Algorithm SHA256
} else {
    Write-Warning "Inno Setup not found; portable bundle is in dist\TipFree"
}
