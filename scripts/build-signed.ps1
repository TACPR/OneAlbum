#Requires -Version 7
[CmdletBinding()]
param()

$ErrorActionPreference = 'Stop'
$projectRoot = Split-Path -Parent $PSScriptRoot
$signingRoot = Join-Path $env:LOCALAPPDATA 'OneAlbum/signing'
$secretFile = Join-Path $signingRoot 'onealbum-distribution.dpapi'
$storeFile = Join-Path $signingRoot 'onealbum-distribution.p12'
$hashFile = Join-Path $signingRoot 'onealbum-distribution.sha1-base64'
foreach ($requiredFile in @($secretFile, $storeFile, $hashFile)) {
    if (!(Test-Path -LiteralPath $requiredFile -PathType Leaf)) {
        throw "Missing signing file $requiredFile"
    }
}

Push-Location -LiteralPath $projectRoot
try {
    $password = Get-Content -LiteralPath $secretFile -Raw | ConvertTo-SecureString
    $env:ONEALBUM_SIGNING_PASS = ConvertFrom-SecureString $password -AsPlainText
    $env:ONEALBUM_SIGNING_STORE = $storeFile
    $env:ONEALBUM_SIGNING_ALIAS = 'onealbum-distribution'
    $env:ONEALBUM_SIGNING_HASH = (Get-Content -LiteralPath $hashFile -Raw).Trim()

    & .\gradlew.bat assembleRelease --console=plain
    if ($LASTEXITCODE -ne 0) { throw 'Release build failed.' }

    $sdk = if ($env:ANDROID_HOME) { $env:ANDROID_HOME } else { $env:ANDROID_SDK_ROOT }
    $buildTools = Get-ChildItem -LiteralPath (Join-Path $sdk 'build-tools') -Directory |
        Where-Object { Test-Path -LiteralPath (Join-Path $_.FullName 'apksigner.bat') } |
        Sort-Object Name -Descending | Select-Object -First 1
    if (!$buildTools) { throw 'Android Build Tools with apksigner are required.' }

    $apk = Join-Path $projectRoot 'app/build/outputs/apk/release/app-release.apk'
    $certReport = & (Join-Path $buildTools.FullName 'apksigner.bat') verify --print-certs $apk
    if ($LASTEXITCODE -ne 0) { throw 'APK signature verification failed.' }
    $certSha1 = [regex]::Match(($certReport -join "`n"), '(?mi)^Signer #1 certificate SHA-1 digest: ([a-f0-9]{40})$').Groups[1].Value
    if (!$certSha1 -or [Convert]::ToBase64String([Convert]::FromHexString($certSha1)) -cne $env:ONEALBUM_SIGNING_HASH) {
        throw 'APK signature does not match the configured Microsoft Entra redirect.'
    }
    Get-FileHash -LiteralPath $apk -Algorithm SHA256
} finally {
    foreach ($variableName in @('ONEALBUM_SIGNING_PASS', 'ONEALBUM_SIGNING_STORE', 'ONEALBUM_SIGNING_ALIAS', 'ONEALBUM_SIGNING_HASH')) {
        Remove-Item -LiteralPath "Env:$variableName" -ErrorAction SilentlyContinue
    }
    Pop-Location
}
