# Build the TipFree WFP Kill Switch guard (native/tipfree-wfp-guard.c).
# Adapted from UAC-SNI-Spoofer-Windows 1.1.4 tools/build-pow-guard.ps1
# (Floxu1, GPL-3.0). Usage: .\tools\build-wfp-guard.ps1 [-Destination <exe>]
param(
    [string]$Destination
)

$ErrorActionPreference = 'Stop'
$root = Split-Path -Parent $PSScriptRoot
if (-not $Destination) { $Destination = Join-Path $root 'bin/tipfree-wfp-guard.exe' }
$source = Join-Path $root 'native/tipfree-wfp-guard.c'
$staging = Join-Path $root 'build/wfp-guard'
New-Item -ItemType Directory -Path $staging -Force | Out-Null
$hash = (Get-FileHash -LiteralPath $source -Algorithm SHA256).Hash
$staged = Join-Path $staging "$hash.exe"

if (-not (Test-Path -LiteralPath $staged)) {
    $cl = Get-Command cl.exe -ErrorAction SilentlyContinue
    if (-not $cl) {
        # Locate Visual Studio and enter its x64 developer environment,
        # the same toolchain the windows-latest CI image ships.
        $vswhere = "${env:ProgramFiles(x86)}\Microsoft Visual Studio\Installer\vswhere.exe"
        if (-not (Test-Path $vswhere)) { throw 'MSVC (cl.exe) not found; install Visual Studio Build Tools.' }
        $vs = & $vswhere -latest -products * -requires Microsoft.VisualStudio.Component.VC.Tools.x86.x64 -property installationPath
        if (-not $vs) { throw 'Visual Studio C++ tools not found via vswhere.' }
        $devcmd = Join-Path $vs 'Common7\Tools\VsDevCmd.bat'
        $obj = Join-Path $staging 'tipfree-wfp-guard.obj'
        $cmd = "`"$devcmd`" -arch=x64 -host_arch=x64 >nul && cl /nologo /O2 /MT /W4 /WX /Fo`"$obj`" /Fe`"$staged`" `"$source`" fwpuclnt.lib iphlpapi.lib rpcrt4.lib"
        & cmd.exe /c $cmd
        if ($LASTEXITCODE -ne 0) { throw "Could not build the WFP Kill Switch guard ($LASTEXITCODE)." }
    } else {
        $obj = Join-Path $staging 'tipfree-wfp-guard.obj'
        & $cl.Source /nologo /O2 /MT /W4 /WX "/Fo$obj" "/Fe$staged" $source fwpuclnt.lib iphlpapi.lib rpcrt4.lib
        if ($LASTEXITCODE -ne 0) { throw "Could not build the WFP Kill Switch guard ($LASTEXITCODE)." }
    }
}
if ((& $staged --version) -ne 'tipfree-wfp/1' -or $LASTEXITCODE -ne 0) {
    throw 'The WFP Kill Switch guard did not identify its protocol.'
}
New-Item -ItemType Directory -Path (Split-Path -Parent $Destination) -Force | Out-Null
Copy-Item -LiteralPath $staged -Destination $Destination -Force
Get-Item $Destination | Select-Object Name, Length
Get-FileHash $Destination -Algorithm SHA256 | Format-List
