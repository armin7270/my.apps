# Authenticode signing helpers for TipFree Windows (3.2.5+).
#
# The signing certificate is a self-signed TipsTopNetwork certificate
# supplied to CI only through the WINDOWS_SIGNING_* secrets. Its PFX is
# imported into the runner's CurrentUser store by
# prepare-signing.ps1 and deleted again in the same step, so signtool
# selects it by thumbprint and no password ever appears on a command
# line. Secret values are never printed by anything in this file.
#
# A self-signed signature does NOT make SmartScreen trust the app and
# Get-AuthenticodeSignature reports it as untrusted (UnknownError /
# NotTrusted) because the root is not in the Windows trust store. The
# release gate therefore checks what actually identifies our builds:
# a signer certificate is present, its Subject is exactly
# CN=TipsTopNetwork, its thumbprint equals WINDOWS_SIGNING_SHA1, the
# hash is intact (not HashMismatch / NotSigned), and the version
# resource metadata matches the release. A timestamp countersignature
# is requested from public RFC 3161 servers so the signature stays
# time-valid after the certificate expires; if every timestamp server
# is unreachable the file is signed without one and a warning is
# emitted instead of failing the release for a third-party outage.

$script:TipFreeTimestampServers = @(
    "http://timestamp.digicert.com",
    "http://timestamp.sectigo.com"
)

function ConvertTo-NormalizedThumbprint([string]$Value) {
    if (-not $Value) { return "" }
    return ($Value -replace '[^0-9A-Fa-f]', '').ToUpperInvariant()
}

function Get-SignToolPath {
    if ($env:SIGNTOOL_PATH -and (Test-Path -LiteralPath $env:SIGNTOOL_PATH)) {
        return $env:SIGNTOOL_PATH
    }
    $kits = "${env:ProgramFiles(x86)}\Windows Kits\10\bin"
    if (Test-Path -LiteralPath $kits) {
        $candidate = Get-ChildItem -LiteralPath $kits -Directory |
            Sort-Object Name -Descending |
            ForEach-Object { Join-Path $_.FullName "x64\signtool.exe" } |
            Where-Object { Test-Path -LiteralPath $_ } |
            Select-Object -First 1
        if ($candidate) { return $candidate }
    }
    $onPath = Get-Command signtool.exe -ErrorAction SilentlyContinue
    if ($onPath) { return $onPath.Source }
    throw "signtool.exe not found (Windows SDK missing on this runner)"
}

function Assert-TipFreeCertificate {
    param(
        [Parameter(Mandatory)][System.Security.Cryptography.X509Certificates.X509Certificate2]$Certificate,
        [Parameter(Mandatory)][string]$ExpectedThumbprint,
        [string]$ExpectedSubject = "CN=TipsTopNetwork",
        [string]$ExpectedPublisher = ""
    )
    if ($Certificate.Subject -ne $ExpectedSubject) {
        throw "signing certificate subject mismatch: '$($Certificate.Subject)'"
    }
    $actual = ConvertTo-NormalizedThumbprint $Certificate.Thumbprint
    $expected = ConvertTo-NormalizedThumbprint $ExpectedThumbprint
    if (-not $expected -or $actual -ne $expected) {
        throw "signing certificate thumbprint does not match WINDOWS_SIGNING_SHA1"
    }
    if ($ExpectedPublisher) {
        $publisher = $ExpectedPublisher.Trim()
        if ($publisher -match '^CN=(.+)$') { $publisher = $Matches[1].Trim() }
        if ($publisher -ne "TipsTopNetwork") {
            throw "WINDOWS_SIGNING_PUBLISHER does not match TipsTopNetwork"
        }
    }
    if (-not $Certificate.HasPrivateKey) {
        throw "signing certificate has no private key"
    }
    $now = Get-Date
    if ($now -lt $Certificate.NotBefore -or $now -gt $Certificate.NotAfter) {
        throw "signing certificate is not valid at signing time"
    }
    $eku = @()
    if ($Certificate.PSObject.Properties["EnhancedKeyUsageList"] -and
            $Certificate.EnhancedKeyUsageList) {
        $eku = @($Certificate.EnhancedKeyUsageList |
            ForEach-Object { $_.ObjectId.Value } |
            Where-Object { $_ })
    }
    if ($eku.Count -gt 0 -and $eku -notcontains "1.3.6.1.5.5.7.3.3") {
        throw "signing certificate lacks the code-signing EKU"
    }
    Write-Host ("signing certificate OK: subject={0} valid-until={1}" -f `
        $Certificate.Subject, $Certificate.NotAfter.ToString("yyyy-MM-dd"))
}

function Invoke-TipFreeSign {
    param(
        [Parameter(Mandatory)][string]$Path,
        [Parameter(Mandatory)][string]$SignTool,
        [Parameter(Mandatory)][string]$Thumbprint,
        [string]$Description = "TipFree"
    )
    if (-not (Test-Path -LiteralPath $Path)) {
        throw "cannot sign missing file: $Path"
    }
    $thumb = ConvertTo-NormalizedThumbprint $Thumbprint
    foreach ($server in $script:TipFreeTimestampServers) {
        & $SignTool sign /fd SHA256 /sha1 $thumb /tr $server /td SHA256 `
            /d $Description $Path | Out-Host
        if ($LASTEXITCODE -eq 0) {
            Write-Host "signed with timestamp: $(Split-Path -Leaf $Path)"
            return
        }
        Write-Warning ("timestamp signing failed via {0} for {1} " +
            "(exit {2}); trying next option" -f $server,
            (Split-Path -Leaf $Path), $LASTEXITCODE)
    }
    & $SignTool sign /fd SHA256 /sha1 $thumb /d $Description $Path | Out-Host
    if ($LASTEXITCODE -ne 0) {
        throw "signtool failed for $Path (exit $LASTEXITCODE)"
    }
    Write-Warning ("signed WITHOUT timestamp (all timestamp servers " +
        "unreachable): {0}" -f (Split-Path -Leaf $Path))
}

function Assert-TipFreeSignedFile {
    param(
        [Parameter(Mandatory)][string]$Path,
        [Parameter(Mandatory)][string]$ExpectedThumbprint,
        [string]$ExpectedSubject = "CN=TipsTopNetwork",
        [string]$ExpectedVersion = "",
        [string]$ExpectedProduct = "",
        [string]$ExpectedDescription = ""
    )
    if (-not (Test-Path -LiteralPath $Path)) {
        throw "signed-file check: missing $Path"
    }
    $name = Split-Path -Leaf $Path
    $sig = Get-AuthenticodeSignature -LiteralPath $Path
    if (-not $sig.SignerCertificate) {
        throw "release gate: $name has no Authenticode signature"
    }
    if ($sig.Status -in @("NotSigned", "HashMismatch",
            "NotSupportedFileFormat", "Incompatible")) {
        throw "release gate: $name signature status is $($sig.Status)"
    }
    if ($sig.SignerCertificate.Subject -ne $ExpectedSubject) {
        throw ("release gate: $name signer subject " +
            "'$($sig.SignerCertificate.Subject)' is not $ExpectedSubject")
    }
    $actual = ConvertTo-NormalizedThumbprint $sig.SignerCertificate.Thumbprint
    $expected = ConvertTo-NormalizedThumbprint $ExpectedThumbprint
    if (-not $expected -or $actual -ne $expected) {
        throw "release gate: $name signer thumbprint does not match WINDOWS_SIGNING_SHA1"
    }
    $timestamped = [bool]$sig.TimeStamperCertificate
    if (-not $timestamped) {
        Write-Warning "$name has no timestamp countersignature"
    }
    Write-Host ("signature OK: {0} status={1} subject={2} timestamp={3}" -f `
        $name, $sig.Status, $sig.SignerCertificate.Subject, $timestamped)

    if ($ExpectedVersion -or $ExpectedProduct -or $ExpectedDescription) {
        $info = [System.Diagnostics.FileVersionInfo]::GetVersionInfo(
            (Resolve-Path -LiteralPath $Path).Path)
        $checks = [ordered]@{
            CompanyName     = "TipsTopNetwork"
            LegalCopyright  = "TipsTopNetwork"
        }
        if ($ExpectedProduct) { $checks["ProductName"] = $ExpectedProduct }
        if ($ExpectedDescription) {
            $checks["FileDescription"] = $ExpectedDescription
        }
        foreach ($field in $checks.Keys) {
            $value = ([string]$info.$field).Trim()
            if ($value -ne $checks[$field]) {
                throw ("release gate: $name metadata $field is " +
                    "'$value', expected '$($checks[$field])'")
            }
        }
        if ($ExpectedVersion) {
            foreach ($field in @("FileVersion", "ProductVersion")) {
                $value = ([string]$info.$field).Trim()
                if ($value -ne $ExpectedVersion -and
                        $value -ne "$ExpectedVersion.0") {
                    throw ("release gate: $name metadata $field is " +
                        "'$value', expected '$ExpectedVersion'")
                }
            }
        }
        Write-Host (("metadata OK: {0} company={1} product={2} " +
            "fileVersion={3} productVersion={4} description={5}") -f `
            $name, ([string]$info.CompanyName).Trim(),
            ([string]$info.ProductName).Trim(),
            ([string]$info.FileVersion).Trim(),
            ([string]$info.ProductVersion).Trim(),
            ([string]$info.FileDescription).Trim())
    }
}
