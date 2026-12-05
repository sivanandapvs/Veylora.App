$ErrorActionPreference = 'Stop'
$repo = Split-Path -Parent $PSScriptRoot
$propertiesPath = Join-Path $repo 'keystore.properties'
$keystore = Join-Path $repo 'veylora-release.jks'
$wrapper = Join-Path $repo 'gradlew.bat'
if (!(Test-Path (Join-Path $repo '.git')) -or !(Test-Path $wrapper)) { throw 'Repository or Gradle wrapper not found.' }
if (!(Test-Path $propertiesPath) -or !(Test-Path $keystore)) { throw 'Release signing files not found.' }
# Load Java properties without sending their contents to the console.
$props = @{}
Get-Content -LiteralPath $propertiesPath | ForEach-Object {
    if ($_ -match '^\s*([^#!\s=]+)\s*=\s*(.*)\s*$') { $props[$Matches[1]] = $Matches[2].Trim() }
}
foreach ($name in @('storeFile', 'storePassword', 'keyAlias', 'keyPassword')) {
    if (!$props[$name]) { throw "Missing signing property: $name" }
}
$configured = [IO.Path]::GetFullPath((Join-Path $repo $props.storeFile))
if ($configured -ne [IO.Path]::GetFullPath($keystore)) { throw 'Configured keystore differs from expected release keystore.' }
$env:VEYLORA_LOCAL_STORE_PASSWORD = $props.storePassword
try {
    $certificate = & keytool -exportcert -rfc -keystore $keystore -alias $props.keyAlias -storepass:env VEYLORA_LOCAL_STORE_PASSWORD 2>$null
    if ($LASTEXITCODE -ne 0) { throw 'Could not open release keystore or alias.' }
    $pem = ($certificate | Where-Object { $_ -notmatch '^-----' }) -join ''
    $cert = New-Object System.Security.Cryptography.X509Certificates.X509Certificate2 (,[Convert]::FromBase64String($pem))
    $sha = [Security.Cryptography.SHA256]::Create()
    try { $expected = ([BitConverter]::ToString($sha.ComputeHash($cert.RawData))).Replace('-', '').ToLowerInvariant() } finally { $sha.Dispose(); $cert.Dispose() }
} finally { Remove-Item Env:VEYLORA_LOCAL_STORE_PASSWORD -ErrorAction SilentlyContinue }
# Use the app's existing developer-key sources and report only the names of missing settings.
$local = @{}
$localPath = Join-Path $repo 'local.properties'
if (Test-Path -LiteralPath $localPath) {
    Get-Content -LiteralPath $localPath | ForEach-Object {
        if ($_ -match '^\s*(TG_API_ID|TG_API_HASH|TMDB_API_KEY|OMDB_API_KEY)\s*[=:]\s*(.*?)\s*$') {
            $local[$Matches[1]] = $Matches[2]
        }
    }
}
$missing = @('TG_API_ID', 'TG_API_HASH', 'TMDB_API_KEY') | Where-Object {
    [string]::IsNullOrWhiteSpace($local[$_]) -and
        [string]::IsNullOrWhiteSpace([Environment]::GetEnvironmentVariable($_))
}
if ($missing) { throw "Production API configuration missing: $($missing -join ', ')." }

function Backup-ReleaseFile([string]$path) {
    if (!(Test-Path -LiteralPath $path -PathType Leaf)) { return }
    $stamp = [DateTime]::UtcNow.ToString('yyyyMMddTHHmmssfffffffZ')
    Copy-Item -LiteralPath $path -Destination "$path.$stamp.bak" -ErrorAction Stop
}

# Preserve Gradle's previous release before it writes to the same output directory.
$apkOutput = Join-Path $repo 'app/build/outputs/apk'
if (Test-Path -LiteralPath $apkOutput) {
    Get-ChildItem -LiteralPath $apkOutput -Recurse -File -Filter '*.apk' |
        Where-Object { $_.DirectoryName -match '[\\/]release(?:[\\/]|$)' } |
        ForEach-Object { Backup-ReleaseFile $_.FullName }
}
Push-Location $repo
try { & $wrapper ':app:assembleRelease' '-PtmRequireMedia3ext=true' '--no-daemon' '-x' ':app:uploadSentryProguardMappingsRelease'; if ($LASTEXITCODE -ne 0) { throw 'Release build failed.' } } finally { Pop-Location }
$sdk = if ($env:ANDROID_HOME) { $env:ANDROID_HOME } else { $env:ANDROID_SDK_ROOT }
if (!$sdk) { throw 'Android SDK location is not configured.' }
$tools = Get-ChildItem (Join-Path $sdk 'build-tools') -Directory | Sort-Object Name -Descending | Where-Object { (Test-Path (Join-Path $_.FullName 'apksigner.bat')) -and (Test-Path (Join-Path $_.FullName 'aapt.exe')) } | Select-Object -First 1
if (!$tools) { throw 'Android SDK build tools not found.' }
$metadata = Get-ChildItem (Join-Path $repo 'app/build/outputs/apk') -Filter output-metadata.json -Recurse | Where-Object { $_.FullName -match '[\\/]release[\\/]' } | Sort-Object LastWriteTime -Descending | Select-Object -First 1
if (!$metadata) { throw 'Release APK metadata not found.' }
$output = Get-Content -Raw -LiteralPath $metadata.FullName | ConvertFrom-Json
$element = $output.elements | Where-Object { $_.filters.Count -eq 0 } | Select-Object -First 1
if (!$element) { throw 'Universal APK not found.' }
$apk = Join-Path $metadata.DirectoryName $element.outputFile
$badging = & (Join-Path $tools.FullName 'aapt.exe') dump badging $apk
if ($LASTEXITCODE -ne 0 -or $badging[0] -cnotmatch "package: name='app\.veylora\.player'.*? versionCode='(\d+)' versionName='([^']+)' ") {
    throw 'Unexpected APK package or version.'
}
$versionCode = [long]$Matches[1]
$version = $Matches[2]
if ($versionCode -ne $element.versionCode -or $version -cne $element.versionName) {
    throw 'APK version does not match release output metadata.'
}
Add-Type -AssemblyName System.IO.Compression.FileSystem
$archive = [IO.Compression.ZipFile]::OpenRead($apk)
try {
    $abis = @($archive.Entries.FullName | ForEach-Object {
        if ($_ -match '^lib/([^/]+)/[^/]+\.so$') { $Matches[1] }
    } | Sort-Object -Unique)
    if ($abis.Count -eq 0) { throw 'No native libraries in the release APK.' }
    foreach ($abi in $abis) {
        foreach ($library in 'libtdjsonjava.so', 'libmedia3ext.so', 'libavcodec.so', 'libavutil.so', 'libswresample.so', 'libswscale.so') {
            if (!$archive.GetEntry("lib/$abi/$library")) { throw "Missing release library $library for $abi." }
        }
    }
} finally {
    $archive.Dispose()
}
$verification = & (Join-Path $tools.FullName 'apksigner.bat') verify --verbose --print-certs $apk
if ($LASTEXITCODE -ne 0) { throw 'APK signature verification failed.' }
$certLine = $verification | Where-Object { $_ -match '^Signer #1 certificate SHA-256 digest: ([a-fA-F0-9]+)$' } | Select-Object -First 1
if (!$certLine -or $certLine -notmatch '^Signer #1 certificate SHA-256 digest: ([a-fA-F0-9]+)$' -or $Matches[1].ToLowerInvariant() -ne $expected) { throw 'Unexpected APK signing certificate.' }
$destination = Join-Path $env:USERPROFILE 'Veylora-Builds'
New-Item -ItemType Directory -Force -Path $destination | Out-Null
$final = Join-Path $destination "Veylora-$version-universal.apk"
Backup-ReleaseFile $final
Backup-ReleaseFile "$final.sha256"
Copy-Item -LiteralPath $apk -Destination $final -Force
$hash = (Get-FileHash -Algorithm SHA256 -LiteralPath $final).Hash.ToLowerInvariant()
[IO.File]::WriteAllText("$final.sha256", "$hash  $([IO.Path]::GetFileName($final))`n", [Text.Encoding]::ASCII)
Write-Host "APK: $final`nVersion: $version ($versionCode)`nNative ABIs: $($abis -join ', ')`nRelease certificate verified: $expected`nSHA-256: $hash"
