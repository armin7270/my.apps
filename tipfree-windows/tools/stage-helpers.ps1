# Stage every engine helper into bin/ for the PyInstaller bundle.
#
# Sources are pinned and verified; nothing is silently skipped. If a
# helper cannot be built or downloaded this script fails loudly, so a
# helper-less Setup can never claim the engines work. The app itself
# also fails honestly per-engine when a helper is missing at runtime.
#
# Pins:
#   sing-box 1.13.14        GitHub release zip, SHA-256 enforced below
#   Tor Expert Bundle 16.0.4 (tor 0.4.9.18), official dist.torproject.org;
#                            archive SHA-256 enforced below
#   geph5-client            geph-official/geph5 commit cf2d90fb... (v0.5.5)
#   uac-direct              this repo winfork/core/direct (Cargo --locked)
#   uac-psiphon             this repo winfork/pow_helper (Go, -revision pin)
#   tipfree-wfp-guard       native/tipfree-wfp-guard.c (MSVC, branch 5)
#   xray                    Xray-core v26.11.9 release zip, SHA-256 pinned
param(
    [string]$Destination,
    [string]$RepoRoot,
    [string]$WorkDir,
    [string]$TorSha256 = "",
    [switch]$SkipGeph,
    [switch]$SkipTor,
    [switch]$SkipSingBox
)

$ErrorActionPreference = "Stop"
$appRoot = Split-Path -Parent $PSScriptRoot
if (-not $Destination) { $Destination = Join-Path $appRoot "bin" }
if (-not $RepoRoot) { $RepoRoot = Split-Path -Parent $appRoot }
if (-not $WorkDir) { $WorkDir = Join-Path $env:TEMP "tipfree-stage-helpers" }
if (-not $TorSha256 -and $env:TIPFREE_TOR_SHA256) {
    $TorSha256 = $env:TIPFREE_TOR_SHA256
}

$SingBoxVersion = "1.13.14"
$SingBoxSha256 = "f580782c6dd10f7691c66cea1d7c421813c5fbf7e305d1ee7ce0c3a40d196341"
$TorBundleVersion = "16.0.4"
$TorDaemonVersion = "0.4.9.18"
# SHA-256 of the official 16.0.4 archive, observed on the first
# verified CI download from dist.torproject.org and pinned here
# (Tor publishes signatures, not a plain SHA-256 list, for the
# expert bundle). Enforced on every staging run.
$TorBundleSha256 = "a604c095282582fb7a466a47c945715f0ea148cbe8bbfe71a070970c702dbbd9"
$GephCommit = "cf2d90fbbd933b145c6fe1e426b4c908cdb9ca35"
$XrayVersion = "26.11.9"
$XraySha256 = "1262522266337b824f07beb8e1375786b437683b3890105469088f8e17e0a69d"

New-Item -ItemType Directory -Force $Destination | Out-Null
$licenses = Join-Path $Destination "licenses"
New-Item -ItemType Directory -Force $licenses | Out-Null
New-Item -ItemType Directory -Force $WorkDir | Out-Null
$manifest = [System.Collections.Generic.List[string]]::new()
$manifest.Add("TipFree Windows helper manifest (branch 6 staging)")
$manifest.Add("staged: $(Get-Date -Format o)")

function Assert-File([string]$Path, [string]$What) {
    if (-not (Test-Path -LiteralPath $Path) -or
        (Get-Item -LiteralPath $Path).Length -eq 0) {
        throw "Missing or empty $What : $Path"
    }
}

function Copy-Required([string]$Source, [string]$DestName, [string]$What) {
    Assert-File $Source $What
    $dest = Join-Path $Destination $DestName
    New-Item -ItemType Directory -Force (Split-Path -Parent $dest) | Out-Null
    Copy-Item -LiteralPath $Source -Destination $dest -Force
    Assert-File $dest $What
    $hash = (Get-FileHash -LiteralPath $dest -Algorithm SHA256).Hash.ToLower()
    Write-Host "staged $DestName sha256=$hash"
    $manifest.Add("$DestName sha256=$hash")
    return $dest
}

function Invoke-Checked([string]$What, [scriptblock]$Block) {
    & $Block
    if ($LASTEXITCODE -ne 0) { throw "$What failed (exit $LASTEXITCODE)" }
}

function Invoke-Download([string]$Uri, [string]$OutFile, [string]$What) {
    # Transient network refusals on CI runners must not kill staging;
    # the pinned SHA-256 checks after download still decide validity.
    $lastError = $null
    foreach ($attempt in 1..4) {
        try {
            Invoke-WebRequest -Uri $Uri -OutFile $OutFile
            Assert-File $OutFile $What
            return
        } catch {
            $lastError = $_
            Write-Warning "$What download attempt $attempt failed: $($_.Exception.Message)"
            if ($attempt -lt 4) { Start-Sleep -Seconds (5 * $attempt) }
        }
    }
    throw "$What download failed after 4 attempts: $($lastError.Exception.Message)"
}

# --- WFP Kill Switch guard (branch 5) ---------------------------------
& (Join-Path $PSScriptRoot "build-wfp-guard.ps1") `
    -Destination (Join-Path $Destination "tipfree-wfp-guard.exe")
$guardVersion = & (Join-Path $Destination "tipfree-wfp-guard.exe") --version
if ($guardVersion -ne "tipfree-wfp/1") {
    throw "guard protocol mismatch: $guardVersion"
}
$manifest.Add("tipfree-wfp-guard.exe source=native/tipfree-wfp-guard.c protocol=$guardVersion")

# --- TIP PoW internal WARP outer core ---------------------------------
$directDir = Join-Path $RepoRoot "winfork\core\direct"
Assert-File (Join-Path $directDir "Cargo.toml") "uac-direct source"
$env:UAC_DIRECT_SOURCE_ID = (Get-FileHash `
    (Join-Path $directDir "Cargo.lock") -Algorithm SHA256).Hash.ToLower()
Write-Host "uac-direct source id (Cargo.lock sha256): $env:UAC_DIRECT_SOURCE_ID"
$manifest.Add("uac-direct source=winfork/core/direct cargo-lock-sha256=$env:UAC_DIRECT_SOURCE_ID")
Invoke-Checked "cargo build uac-direct" {
    cargo build --release --locked `
        --manifest-path (Join-Path $directDir "Cargo.toml") --bin uac-direct
}
$directExe = Copy-Required `
    (Join-Path $directDir "target\release\uac-direct.exe") `
    "uac-direct.exe" "uac-direct.exe"
$contract = & $directExe --direct-contract
if ($contract -notmatch '^direct-config/1 [0-9a-f]{64}$') {
    throw "uac-direct contract mismatch: $contract"
}
Write-Host "uac-direct contract: $contract"
Copy-Required (Join-Path $directDir "LICENSE") `
    "licenses\AGPL-3.0-direct.txt" "Direct AGPL license" | Out-Null
$directNotice = Join-Path $RepoRoot "core\direct\NOTICE.md"
if (Test-Path -LiteralPath $directNotice) {
    Copy-Required $directNotice "licenses\direct-NOTICE.md" `
        "Direct NOTICE" | Out-Null
}

# --- TIP PoW (Psiphon helper + server entries) ------------------------
$powDir = Join-Path $RepoRoot "winfork\pow_helper"
Assert-File (Join-Path $powDir "go.mod") "pow_helper source"
$goMod = Get-Content -LiteralPath (Join-Path $powDir "go.mod") -Raw
if ($goMod -notmatch 'psiphon-tunnel-core\s+(\S+)') {
    throw "Psiphon pin not found in winfork/pow_helper/go.mod"
}
$psiphonPin = $Matches[1]
$manifest.Add("uac-psiphon source=winfork/pow_helper psiphon-tunnel-core=$psiphonPin")
$psiphonExe = Join-Path $Destination "uac-psiphon.exe"
Push-Location $powDir
try {
    Invoke-Checked "go build uac-psiphon" {
        go build -mod=readonly -trimpath -ldflags '-s -w' -o $psiphonExe .
    }
} finally { Pop-Location }
Assert-File $psiphonExe "uac-psiphon.exe"
$revision = & $psiphonExe -revision
if ($revision -ne $psiphonPin) {
    throw "uac-psiphon revision mismatch: built $revision, pinned $psiphonPin"
}
Write-Host "uac-psiphon revision: $revision"
$hash = (Get-FileHash -LiteralPath $psiphonExe -Algorithm SHA256).Hash.ToLower()
$manifest.Add("uac-psiphon.exe sha256=$hash")
Copy-Required (Join-Path $RepoRoot "app\src\main\assets\server_entries.txt") `
    "server_entries.txt" "Psiphon server entries" | Out-Null
# Psiphon licence text from the pinned module in the Go module cache.
$modCache = (& go env GOMODCACHE).Trim()
$psiphonMod = Get-ChildItem -LiteralPath `
    (Join-Path $modCache "github.com\!psiphon-!labs") -Directory `
    -Filter "psiphon-tunnel-core@*" -ErrorAction SilentlyContinue |
    Select-Object -First 1
$psiphonLicense = $null
if ($psiphonMod) {
    $psiphonLicense = Get-ChildItem -LiteralPath $psiphonMod.FullName `
        -File | Where-Object { $_.Name -match '^(LICENSE|COPYING)' } |
        Select-Object -First 1
}
if ($psiphonLicense) {
    Copy-Required $psiphonLicense.FullName "licenses\psiphon-LICENSE.txt" `
        "Psiphon license" | Out-Null
} else {
    Write-Warning "Psiphon licence file not found in module cache; NOTICE.md credit ships instead"
    $manifest.Add("psiphon licence: not in module cache, see NOTICE.md")
}

# --- Geph ---------------------------------------------------------------
if ($SkipGeph) {
    Write-Warning "SkipGeph: Geph engine will fail honestly at runtime"
    $manifest.Add("geph5-client.exe SKIPPED by -SkipGeph")
} else {
    $gephDir = Join-Path $WorkDir "geph5"
    if (Test-Path -LiteralPath $gephDir) {
        Remove-Item -LiteralPath $gephDir -Recurse -Force
    }
    Invoke-Checked "git init geph5" { git init $gephDir }
    Invoke-Checked "git remote geph5" {
        git -C $gephDir remote add origin https://github.com/geph-official/geph5.git
    }
    Invoke-Checked "git fetch geph5 pinned commit" {
        git -C $gephDir fetch --depth 1 origin $GephCommit
    }
    Invoke-Checked "git checkout geph5" { git -C $gephDir checkout FETCH_HEAD }
    $head = (git -C $gephDir rev-parse HEAD).Trim()
    if ($head -ne $GephCommit) { throw "geph5 commit mismatch: $head" }
    $manifest.Add("geph5-client source=geph-official/geph5 commit=$GephCommit")
    Invoke-Checked "cargo build geph5-client" {
        cargo build --release --locked `
            --manifest-path (Join-Path $gephDir "Cargo.toml") -p geph5-client
    }
    Copy-Required (Join-Path $gephDir "target\release\geph5-client.exe") `
        "geph5-client.exe" "geph5-client.exe" | Out-Null
    $mpl = Join-Path $licenses "geph-MPL-2.0.txt"
    Invoke-Download "https://www.mozilla.org/media/MPL/2.0/index.txt" `
        $mpl "MPL-2.0 licence"
    if (-not (Select-String -LiteralPath $mpl `
            -Pattern "Mozilla Public License Version 2.0" -Quiet)) {
        throw "MPL-2.0 licence text invalid"
    }
    $manifest.Add("licenses/geph-MPL-2.0.txt source=mozilla.org")
}

# --- Tor + WebTunnel ----------------------------------------------------
if ($SkipTor) {
    Write-Warning "SkipTor: Tor engine will fail honestly at runtime"
    $manifest.Add("tor.exe SKIPPED by -SkipTor")
} else {
    $torUrl = "https://dist.torproject.org/torbrowser/$TorBundleVersion/" +
        "tor-expert-bundle-windows-x86_64-$TorBundleVersion.tar.gz"
    $torTar = Join-Path $WorkDir "tor-expert-bundle-$TorBundleVersion.tar.gz"
    Invoke-Download $torUrl $torTar "Tor Expert Bundle archive"
    Assert-File $torTar "Tor Expert Bundle archive"
    $torHash = (Get-FileHash -LiteralPath $torTar -Algorithm SHA256).Hash.ToLower()
    Write-Host "tor-expert-bundle $TorBundleVersion sha256=$torHash"
    $manifest.Add("tor-expert-bundle version=$TorBundleVersion url=$torUrl archive-sha256=$torHash")
    $expectedTor = $TorSha256
    if (-not $expectedTor) { $expectedTor = $TorBundleSha256 }
    if ($expectedTor) {
        if ($torHash -ne $expectedTor.ToLower()) {
            throw "Tor archive checksum mismatch: $torHash"
        }
        Write-Host "tor archive sha256 verified against pin"
    } else {
        Write-Warning "Tor archive SHA-256 not pinned yet; observed $torHash (pin it in stage-helpers.ps1)"
    }
    $torStage = Join-Path $WorkDir "tor-bundle"
    if (Test-Path -LiteralPath $torStage) {
        Remove-Item -LiteralPath $torStage -Recurse -Force
    }
    New-Item -ItemType Directory -Force $torStage | Out-Null
    Invoke-Checked "extract Tor Expert Bundle" {
        tar.exe -xzf $torTar -C $torStage
    }
    $tor = Get-ChildItem $torStage -Recurse -Filter tor.exe |
        Select-Object -First 1
    $lyre = Get-ChildItem $torStage -Recurse -Filter lyrebird.exe |
        Select-Object -First 1
    if (-not $tor -or -not $lyre) {
        throw "tor.exe/lyrebird.exe missing from Tor bundle"
    }
    Copy-Required $tor.FullName "tor.exe" "tor.exe" | Out-Null
    Copy-Required $lyre.FullName "lyrebird.exe" "lyrebird.exe" | Out-Null
    Get-ChildItem $tor.Directory.FullName -Filter *.dll | ForEach-Object {
        Copy-Required $_.FullName $_.Name "Tor DLL $($_.Name)" | Out-Null
    }
    $geoip = Get-ChildItem $torStage -Recurse -Filter geoip |
        Select-Object -First 1
    $geoip6 = Get-ChildItem $torStage -Recurse -Filter geoip6 |
        Select-Object -First 1
    if (-not $geoip -or -not $geoip6) {
        throw "geoip/geoip6 missing from Tor bundle"
    }
    Copy-Required $geoip.FullName "geoip" "Tor geoip" | Out-Null
    Copy-Required $geoip6.FullName "geoip6" "Tor geoip6" | Out-Null
    Copy-Required (Join-Path $RepoRoot `
        "app\src\main\assets\tor\bridges-webtunnel.txt") `
        "tor-bridges-webtunnel.txt" "WebTunnel bridges" | Out-Null
    Copy-Required (Join-Path $RepoRoot `
        "tipstopnetwork-redesign\docs\licenses\tor-BSD-3-Clause.txt") `
        "licenses\tor-BSD-3-Clause.txt" "Tor BSD license" | Out-Null
    Get-ChildItem $torStage -Recurse -File |
        Where-Object { $_.Name -match '(?i)license|copying' } |
        ForEach-Object {
            $safe = ($_.FullName.Substring($torStage.Length + 1) `
                -replace '[\\/:*?"<>|]', '-')
            Copy-Item -LiteralPath $_.FullName -Destination `
                (Join-Path $licenses "tor-bundle-$safe") -Force
        }
    $torVersion = (& (Join-Path $Destination "tor.exe") --version) -join " "
    Write-Host "tor version: $torVersion"
    if ($torVersion -notmatch [regex]::Escape($TorDaemonVersion)) {
        throw "tor daemon version mismatch: $torVersion"
    }
    $manifest.Add("tor.exe version=$torVersion")
}

# --- sing-box unified output --------------------------------------------
if ($SkipSingBox) {
    Write-Warning "SkipSingBox: TUN/proxy output will fail honestly"
    $manifest.Add("sing-box.exe SKIPPED by -SkipSingBox")
} else {
    $sbUrl = "https://github.com/SagerNet/sing-box/releases/download/" +
        "v$SingBoxVersion/sing-box-$SingBoxVersion-windows-amd64.zip"
    $sbZip = Join-Path $WorkDir "sing-box-$SingBoxVersion.zip"
    Invoke-Download $sbUrl $sbZip "sing-box archive"
    Assert-File $sbZip "sing-box archive"
    $sbHash = (Get-FileHash -LiteralPath $sbZip -Algorithm SHA256).Hash.ToLower()
    if ($sbHash -ne $SingBoxSha256) {
        throw "sing-box archive checksum mismatch: $sbHash"
    }
    Write-Host "sing-box $SingBoxVersion archive sha256 verified: $sbHash"
    $manifest.Add("sing-box version=$SingBoxVersion url=$sbUrl archive-sha256=$sbHash")
    $sbStage = Join-Path $WorkDir "sing-box"
    if (Test-Path -LiteralPath $sbStage) {
        Remove-Item -LiteralPath $sbStage -Recurse -Force
    }
    Expand-Archive -LiteralPath $sbZip -DestinationPath $sbStage -Force
    $sbExe = Get-ChildItem $sbStage -Recurse -Filter sing-box.exe |
        Select-Object -First 1
    if (-not $sbExe) { throw "sing-box.exe missing from release zip" }
    Copy-Required $sbExe.FullName "sing-box.exe" "sing-box.exe" | Out-Null
    $sbLicense = Get-ChildItem $sbStage -Recurse -Filter LICENSE |
        Select-Object -First 1
    if (-not $sbLicense) { throw "sing-box LICENSE missing from zip" }
    Copy-Required $sbLicense.FullName "licenses\sing-box-LICENSE.txt" `
        "sing-box license" | Out-Null
    $sbVersion = (& (Join-Path $Destination "sing-box.exe") version) -join " "
    Write-Host "sing-box version: $sbVersion"
    if ($sbVersion -notmatch [regex]::Escape($SingBoxVersion)) {
        throw "sing-box version mismatch: $sbVersion"
    }
}

# --- Xray (restored engine, 3.2.7) --------------------------------------
$xrayUrl = "https://github.com/XTLS/Xray-core/releases/download/" +
    "v$XrayVersion/Xray-windows-64.zip"
$xrayZip = Join-Path $WorkDir "xray-$XrayVersion.zip"
Invoke-Download $xrayUrl $xrayZip "Xray archive"
$xrayHash = (Get-FileHash -LiteralPath $xrayZip -Algorithm SHA256).Hash.ToLower()
if ($xrayHash -ne $XraySha256) {
    throw "Xray archive checksum mismatch: $xrayHash"
}
Write-Host "Xray $XrayVersion archive sha256 verified: $xrayHash"
$manifest.Add("xray version=$XrayVersion url=$xrayUrl archive-sha256=$xrayHash")
$xrayStage = Join-Path $WorkDir "xray"
if (Test-Path -LiteralPath $xrayStage) {
    Remove-Item -LiteralPath $xrayStage -Recurse -Force
}
Expand-Archive -LiteralPath $xrayZip -DestinationPath $xrayStage -Force
$xrayExe = Get-ChildItem $xrayStage -Recurse -Filter xray.exe |
    Select-Object -First 1
if (-not $xrayExe) { throw "xray.exe missing from release zip" }
Copy-Required $xrayExe.FullName "xray.exe" "xray.exe" | Out-Null
$xrayLicense = Get-ChildItem $xrayStage -Recurse -Filter LICENSE |
    Select-Object -First 1
if (-not $xrayLicense) { throw "Xray LICENSE missing from zip" }
Copy-Required $xrayLicense.FullName "licenses\xray-LICENSE.txt" `
    "Xray license" | Out-Null
$xrayVersionOut = (& (Join-Path $Destination "xray.exe") version) -join " "
Write-Host "xray version: $xrayVersionOut"
if ($xrayVersionOut -notmatch [regex]::Escape($XrayVersion)) {
    throw "xray version mismatch: $xrayVersionOut"
}

# --- App notices ----------------------------------------------------------
Copy-Required (Join-Path $appRoot "NOTICE.md") "licenses\NOTICE.md" `
    "TipFree NOTICE" | Out-Null
Copy-Required (Join-Path $appRoot "LICENSE") "licenses\GPL-3.0.txt" `
    "GPL-3.0 license" | Out-Null

# --- Required set ---------------------------------------------------------
$required = @(
    "tipfree-wfp-guard.exe", "uac-direct.exe", "uac-psiphon.exe",
    "xray.exe", "licenses\xray-LICENSE.txt",
    "server_entries.txt", "licenses\AGPL-3.0-direct.txt",
    "licenses\NOTICE.md", "licenses\GPL-3.0.txt"
)
if (-not $SkipGeph) { $required += "geph5-client.exe", "licenses\geph-MPL-2.0.txt" }
if (-not $SkipTor) {
    $required += "tor.exe", "lyrebird.exe", "geoip", "geoip6",
        "tor-bridges-webtunnel.txt", "licenses\tor-BSD-3-Clause.txt"
}
if (-not $SkipSingBox) {
    $required += "sing-box.exe", "licenses\sing-box-LICENSE.txt"
}
foreach ($name in $required) {
    Assert-File (Join-Path $Destination $name) "required helper $name"
}
$manifest.Add("required: $($required -join ', ')")
$manifestPath = Join-Path $Destination "HELPER-MANIFEST.txt"
Set-Content -LiteralPath $manifestPath -Value $manifest -Encoding utf8
Write-Host "helper manifest: $manifestPath"
Get-ChildItem $Destination | Select-Object Name, Length
