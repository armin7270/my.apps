# TipFree Windows desktop build: stage helpers, PyInstaller bundle,
# Inno Setup. Usage: .\build.ps1 [-Version 3.2.12] [-SkipHelpers] [-Sign]
# -SkipHelpers is a dev-only skeleton build: engines then fail
# honestly at runtime instead of pretending to connect.
# -Sign Authenticode-signs TipFree.exe, our own helpers, Setup and
# the embedded uninstaller with the TipsTopNetwork certificate that
# must already be in the CurrentUser store; its thumbprint comes
# from TIPFREE_SIGNING_THUMBPRINT. CI always builds with -Sign
# semantics (see tipfree-windows-desktop-ci.yml); an unsigned local
# build must never be published.
param(
    [string]$Version = "3.2.12",
    [switch]$SkipHelpers,
    [switch]$Sign
)
$ErrorActionPreference = "Stop"
Set-Location $PSScriptRoot
. "$PSScriptRoot\tools\signing.ps1"
$signTool = $null
if ($Sign) {
    if (-not $env:TIPFREE_SIGNING_THUMBPRINT) {
        throw "-Sign needs TIPFREE_SIGNING_THUMBPRINT (certificate in CurrentUser store)"
    }
    $signTool = Get-SignToolPath
}

if ($SkipHelpers) {
    Write-Warning "SkipHelpers: bundle will have no engine helpers; engines fail honestly"
} else {
    .\tools\stage-helpers.ps1 -Destination "$PSScriptRoot\bin"
}

if ($Sign -and -not $SkipHelpers) {
    foreach ($helper in @("tipfree-wfp-guard.exe", "uac-direct.exe",
            "uac-psiphon.exe")) {
        Invoke-TipFreeSign -Path "$PSScriptRoot\bin\$helper" `
            -SignTool $signTool `
            -Thumbprint $env:TIPFREE_SIGNING_THUMBPRINT
    }
}

python -m pip install -r requirements-dev.txt
python -m PyInstaller --noconfirm TipFree.spec
if (-not (Test-Path "dist\TipFree\TipFree.exe")) { throw "PyInstaller bundle missing" }
if ($Sign) {
    Invoke-TipFreeSign -Path "$PSScriptRoot\dist\TipFree\TipFree.exe" `
        -SignTool $signTool -Thumbprint $env:TIPFREE_SIGNING_THUMBPRINT
    Assert-TipFreeSignedFile -Path "$PSScriptRoot\dist\TipFree\TipFree.exe" `
        -ExpectedThumbprint $env:TIPFREE_SIGNING_THUMBPRINT `
        -ExpectedVersion $Version -ExpectedProduct "TipFree" `
        -ExpectedDescription "TipFree"
}

if (-not $SkipHelpers) {
    $required = @(
        "tipfree-wfp-guard.exe", "uac-direct.exe", "uac-psiphon.exe",
        "server_entries.txt", "geph5-client.exe", "tor.exe", "xray.exe",
        "lyrebird.exe", "geoip", "geoip6", "tor-bridges-webtunnel.txt",
        "sing-box.exe", "HELPER-MANIFEST.txt",
        "licenses\NOTICE.md", "licenses\GPL-3.0.txt",
        "licenses\AGPL-3.0-direct.txt", "licenses\geph-MPL-2.0.txt",
        "licenses\tor-BSD-3-Clause.txt", "licenses\sing-box-LICENSE.txt",
        "licenses\xray-LICENSE.txt"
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
    $isccArgs = @("/DDistDir=$PSScriptRoot\dist\TipFree",
        "/DAppVersion=$Version")
    if ($Sign) {
        $signToolCmd = $signTool
        if ($signToolCmd -match '\s') {
            $signToolCmd = (New-Object -ComObject `
                Scripting.FileSystemObject).GetFile($signTool).ShortPath
        }
        $signCmd = "$signToolCmd sign /fd SHA256 /sha1 " +
            "$env:TIPFREE_SIGNING_THUMBPRINT /tr " +
            "http://timestamp.digicert.com /td SHA256 /d TipFree `$f"
        $isccArgs += @("/DSignSetup", "/Stipfree=$signCmd")
    }
    & $iscc @isccArgs "installer\TipFree.iss"
    if ($LASTEXITCODE -ne 0) { throw "Inno Setup failed" }
    if ($Sign) {
        Assert-TipFreeSignedFile `
            -Path "$PSScriptRoot\installer\Output\TipFree-$Version-Setup.exe" `
            -ExpectedThumbprint $env:TIPFREE_SIGNING_THUMBPRINT `
            -ExpectedVersion $Version -ExpectedProduct "TipFree" `
            -ExpectedDescription "TipFree Setup"
    }
    Get-FileHash "installer\Output\TipFree-$Version-Setup.exe" -Algorithm SHA256
} else {
    Write-Warning "Inno Setup not found; portable bundle is in dist\TipFree"
}
