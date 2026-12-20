# Import the CI signing certificate into the runner's CurrentUser
# store. Reads the WINDOWS_SIGNING_* secrets from the environment of
# this step only; the decoded PFX is deleted immediately after import
# and no secret value is ever printed. Later steps select the
# certificate by its (public) thumbprint, so the password never
# appears on a signtool / ISCC command line.
$ErrorActionPreference = "Stop"
. (Join-Path $PSScriptRoot "signing.ps1")

foreach ($name in @("WINDOWS_SIGNING_KEY", "WINDOWS_SIGNING_PASSWORD",
        "WINDOWS_SIGNING_SHA1", "WINDOWS_SIGNING_PUBLISHER")) {
    if (-not [Environment]::GetEnvironmentVariable($name)) {
        throw "required signing secret $name is not set; refusing to build unsigned"
    }
}

$signTool = Get-SignToolPath
Write-Host "signtool: $signTool"

$pfxPath = Join-Path $env:RUNNER_TEMP "tipfree-signing.pfx"
try {
    $bytes = [Convert]::FromBase64String(
        ($env:WINDOWS_SIGNING_KEY -replace '\s', ''))
    [IO.File]::WriteAllBytes($pfxPath, $bytes)
    $password = ConvertTo-SecureString $env:WINDOWS_SIGNING_PASSWORD `
        -AsPlainText -Force
    $imported = @(Import-PfxCertificate -FilePath $pfxPath `
        -CertStoreLocation "Cert:\CurrentUser\My" -Password $password)
    $cert = $imported | Where-Object { $_.HasPrivateKey } |
        Select-Object -First 1
    if (-not $cert) { throw "imported PFX contains no private-key certificate" }
} finally {
    if (Test-Path -LiteralPath $pfxPath) {
        Remove-Item -LiteralPath $pfxPath -Force
    }
}

Assert-TipFreeCertificate -Certificate $cert `
    -ExpectedThumbprint $env:WINDOWS_SIGNING_SHA1 `
    -ExpectedPublisher $env:WINDOWS_SIGNING_PUBLISHER

# Only public values travel to later steps: the signtool path and the
# certificate thumbprint (already verified against the secret above).
if ($env:GITHUB_PATH) {
    # Inno's SignTool command then calls plain signtool.exe, with no
    # quoted SDK path (which contains spaces) to mangle.
    Split-Path -Parent $signTool | Out-File -FilePath $env:GITHUB_PATH `
        -Append -Encoding utf8
}
if ($env:GITHUB_ENV) {
    "SIGNTOOL_PATH=$signTool" | Out-File -FilePath $env:GITHUB_ENV `
        -Append -Encoding utf8
    "TIPFREE_SIGNING_THUMBPRINT=$($cert.Thumbprint)" |
        Out-File -FilePath $env:GITHUB_ENV -Append -Encoding utf8
}
Write-Host "signing certificate imported; PFX file deleted"
