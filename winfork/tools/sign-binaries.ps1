# TipsTopNetwork — sign release binaries with the ONE fixed certificate.
#
# Contract (Armin, 2026-12-11): every shipped binary (app exe, update
# worker, Setup) is signed with the same self-signed CN=TipsTopNetwork
# cert from the WINDOWS_CERT_BASE64 / WINDOWS_CERT_PASSWORD secrets, with
# an RFC3161 timestamp. Signing must NEVER be silently skipped: missing
# secrets, missing signtool, a failed sign, a missing/wrong signer, or a
# missing timestamp all fail the build loudly.
#
# Usage: sign-binaries.ps1 -Targets <path>[,<path>...]

param(
    [Parameter(Mandatory = $true)]
    [string[]]$Targets
)

$ErrorActionPreference = 'Stop'

if (-not $env:WINDOWS_CERT_BASE64) {
    throw 'WINDOWS_CERT_BASE64 secret is not configured; refusing to ship unsigned binaries.'
}
if (-not $env:WINDOWS_CERT_PASSWORD) {
    throw 'WINDOWS_CERT_PASSWORD secret is not configured; refusing to ship unsigned binaries.'
}

$signtool = Get-ChildItem "C:\Program Files (x86)\Windows Kits\10\bin\*\x64\signtool.exe" -ErrorAction SilentlyContinue |
    Sort-Object FullName -Descending | Select-Object -First 1
if (-not $signtool) {
    throw 'signtool.exe not found in the Windows Kits; refusing to ship unsigned binaries.'
}

$certPath = Join-Path $env:RUNNER_TEMP "tipstopnetwork-sign.pfx"
[IO.File]::WriteAllBytes($certPath, [Convert]::FromBase64String($env:WINDOWS_CERT_BASE64))
try {
    # The one identity every build must carry; a different cert in the
    # secret is a build failure, not a silent identity change.
    $cert = [System.Security.Cryptography.X509Certificates.X509Certificate2]::new(
        $certPath, $env:WINDOWS_CERT_PASSWORD)
    if ($cert.Subject -notmatch 'CN=TipsTopNetwork') {
        throw "Signing certificate subject is '$($cert.Subject)', expected CN=TipsTopNetwork."
    }
    Write-Host "Signing identity: $($cert.Subject) thumbprint=$($cert.Thumbprint)"

    $timestampServers = @(
        'http://timestamp.digicert.com',
        'http://timestamp.sectigo.com'
    )
    foreach ($target in $Targets) {
        if (-not (Test-Path $target)) {
            throw "Signing target does not exist: $target"
        }
        $signed = $false
        foreach ($server in $timestampServers) {
            & $signtool.FullName sign /f $certPath /p $env:WINDOWS_CERT_PASSWORD `
                /fd SHA256 /tr $server /td SHA256 $target
            if ($LASTEXITCODE -eq 0) { $signed = $true; break }
            Write-Warning "signtool failed for $target via $server (exit $LASTEXITCODE); trying next timestamp server."
        }
        if (-not $signed) {
            throw "signtool failed for $target on every timestamp server."
        }
        # Verify what actually landed in the file: signer identity must be
        # the fixed cert and an RFC3161 timestamp must be present. (Chain
        # trust is intentionally not required: the cert is self-signed, so
        # SmartScreen may still warn until reputation builds.)
        $signature = Get-AuthenticodeSignature -FilePath $target
        if (-not $signature.SignerCertificate) {
            throw "No Authenticode signature present on $target after signing."
        }
        if ($signature.SignerCertificate.Thumbprint -ne $cert.Thumbprint) {
            throw "Signer thumbprint mismatch on ${target}: $($signature.SignerCertificate.Thumbprint)"
        }
        if (-not $signature.TimeStamperCertificate) {
            throw "No RFC3161 timestamp present on $target after signing."
        }
        Write-Host "Signed + verified: $target"
    }
}
finally {
    Remove-Item $certPath -Force -ErrorAction SilentlyContinue
}
