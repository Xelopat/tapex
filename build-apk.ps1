param(
    [string]$Sdk = $env:ANDROID_HOME,
    [string]$Jdk = $env:JAVA_HOME,
    [string]$Gradle,
    [string]$DebugKeystore,
    [switch]$Website,
    [switch]$RuStore,
    [string]$ReleaseKeystore=$env:TAPEX_RELEASE_KEYSTORE,
    [string]$ReleaseAlias=$env:TAPEX_RELEASE_ALIAS,
    [string]$ReleaseCertificateSha256=$env:TAPEX_RELEASE_CERT_SHA256
)
$ErrorActionPreference = 'Stop'
$PSNativeCommandUseErrorActionPreference = $true
if (!$Sdk) { $Sdk = Join-Path $env:USERPROFILE 'AppData/Local/Android/sdk' }
if (!$Jdk) { $Jdk = 'C:/Program Files/Android/Android Studio/jbr' }
$env:JAVA_HOME = $Jdk
$env:Path = (Join-Path $Jdk 'bin') + ';' + $env:Path
$tools = Join-Path $Sdk 'build-tools/36.0.0'
$src = Join-Path $PSScriptRoot 'app/src/main'
$properties = @()
if ($Website -and $RuStore) { throw 'Choose exactly one release channel.' }
$release = $Website -or $RuStore
if ($release) {
    if ($DebugKeystore) { throw 'Do not pass -DebugKeystore for a release.' }
    if (!$ReleaseKeystore -or !$ReleaseAlias) {
        throw 'Specify -ReleaseKeystore and -ReleaseAlias for the protected signing key. No key will be created.'
    }
    $keystore = (Get-Item -LiteralPath $ReleaseKeystore).FullName
    if ($ReleaseCertificateSha256) {
        $expected = ($ReleaseCertificateSha256 -replace ':','').ToLowerInvariant()
        if ($expected -notmatch '^[0-9a-f]{64}$') { throw 'Invalid release certificate fingerprint.' }
    } else {
        # Public production certificate shared by the website and RuStore.
        $expected = "c9888a13f2f0a32513fce35bf853d6e32ec928ce2880a511c00feec55db04aab"
    }
    if ($Website) { $properties += "-PtapexWebsiteSigner=$expected" }
    if ($RuStore) { $properties += '-PtapexWebsiteSigner=', '-PtapexRuStore=true' }
} else {
    if (!$DebugKeystore) {
        $DebugKeystore = Join-Path $PSScriptRoot '.local/signing/debug.keystore'
        if (!(Test-Path -LiteralPath $DebugKeystore)) {
            $DebugKeystore = Join-Path $env:USERPROFILE '.android/debug.keystore'
        }
    }
    if (!(Test-Path -LiteralPath $DebugKeystore -PathType Leaf)) {
        throw 'Supply the existing Android debug keystore with -DebugKeystore.'
    }
    $properties += "-PtapexDebugKeystore=$((Get-Item -LiteralPath $DebugKeystore).FullName)"
}
$work = Join-Path $PSScriptRoot 'build/sdk-open-spen'
$out = Join-Path $PSScriptRoot 'build/outputs'
$apkName = 'tapex.apk'
if ($Website) { $apkName = 'tapex-website.apk' }
if ($RuStore) { $apkName = 'tapex-rustore.apk' }
$buildConfig = Get-Content -LiteralPath (Join-Path $PSScriptRoot 'app/build.gradle') -Raw
$codeMatch = [regex]::Match($buildConfig, '(?m)^\s*versionCode\s+(\d+)\s*$')
$nameMatch = [regex]::Match($buildConfig, "(?m)^\s*versionName\s+'([0-9]+(?:\.[0-9]+)+)'\s*$")
if (!$codeMatch.Success -or !$nameMatch.Success) { throw 'APK version is missing from app/build.gradle.' }
$versionCode = [int]$codeMatch.Groups[1].Value
$versionName = $nameMatch.Groups[1].Value
# Gradle merges Google Play services and OkHttp resources, manifests, and code.
if (!$Gradle) {
    $Gradle = (Get-Command gradle.bat -ErrorAction SilentlyContinue).Source
    if (!$Gradle) {
        $Gradle = (Get-ChildItem "$env:USERPROFILE/.gradle/wrapper/dists/gradle-9.4.1-bin" -Recurse -Filter gradle.bat -ErrorAction SilentlyContinue | Select-Object -First 1).FullName
    }
}
if (!$Gradle) { throw 'Specify Gradle 9.4.1 via -Gradle (path to gradle.bat).' }
$env:ANDROID_HOME = $Sdk
New-Item -ItemType Directory -Force $work,$out | Out-Null
$task = if ($release) { ':app:assembleRelease' } else { ':app:assembleDebug' }
& $Gradle -p $PSScriptRoot --console=plain --max-workers=4 '-Dorg.gradle.jvmargs=-Xmx2048m -Dfile.encoding=UTF-8' @properties $task
if ($LASTEXITCODE) { throw 'Gradle failed.' }
$variant = if ($release) { 'release' } else { 'debug' }
$metadata = Get-Content -Raw -LiteralPath (Join-Path $PSScriptRoot "app/build/outputs/apk/$variant/output-metadata.json") | ConvertFrom-Json
$versionName = $metadata.elements[0].versionName
$versionCode = $metadata.elements[0].versionCode
if ($release) {
    $package = 'ru.tapex.reader'
    $unsigned = Join-Path $PSScriptRoot 'app/build/outputs/apk/release/app-release-unsigned.apk'
    # apksigner prompts for the protected key's password. Never pass it on the command line.
    $signed = Join-Path $work $apkName
    & "$tools/apksigner.bat" sign --ks $keystore --ks-key-alias $ReleaseAlias --out $signed $unsigned
    if ($LASTEXITCODE) { throw 'Release signing failed.' }
} else {
    $package = 'ru.tapex.reader.debug'
    $signed = Join-Path $PSScriptRoot 'app/build/outputs/apk/debug/app-debug.apk'
    & "$Jdk/bin/jar.exe" cf "$work/classes.jar" -C "$PSScriptRoot/app/build/intermediates/javac/debug/compileDebugJavaWithJavac/classes" .
}
& "$tools/zipalign.exe" -c -P 16 4 $signed
if ($LASTEXITCODE) { throw 'APK alignment check failed.' }
$signer = & "$tools/apksigner.bat" verify --print-certs $signed
if ($LASTEXITCODE) { throw 'Signature verification failed' }
if ($release -and !($signer -match "certificate SHA-256 digest: $expected$")) { throw 'Wrong release signing key' }
$badging = & "$tools/aapt2.exe" dump badging $signed
if ($LASTEXITCODE) { throw 'APK manifest inspection failed.' }
if (!($badging -like "package: name='$package' *")) { throw "Expected package $package" }
if ($release -and ($badging -match '^application-debuggable')) { throw 'Debuggable release rejected.' }
if ($RuStore -and ($badging -match 'android.permission.REQUEST_INSTALL_PACKAGES')) { throw 'Unexpected installer permission.' }
Write-Output "Verified $package $versionName"
Copy-Item -LiteralPath $signed -Destination "$out/$apkName" -Force
if (Test-Path -LiteralPath "$signed.idsig") {
    Copy-Item -LiteralPath "$signed.idsig" -Destination "$out/$apkName.idsig" -Force
}
if ($RuStore) {
    $digest = (Get-FileHash -Algorithm SHA256 -LiteralPath "$out/$apkName").Hash.ToLowerInvariant()
    "$digest  $apkName" | Set-Content -Encoding ascii -LiteralPath "$out/$apkName.sha256"
    Write-Output "$out/$apkName"
    return
}
$notes = @{}
foreach ($locale in @{ en = 'values'; ru = 'values-ru' }.GetEnumerator()) {
    [xml]$strings = Get-Content -LiteralPath "$src/res/$($locale.Value)/strings.xml" -Raw -Encoding utf8
    $notes[$locale.Key] = @($strings.SelectNodes("/resources/string-array[@name='app_release_notes']/item") | ForEach-Object { $_.InnerText })
}
$releaseJson = @{ versionCode = $versionCode; versionName = $versionName; notes = $notes } | ConvertTo-Json -Depth 4
if ([Text.Encoding]::UTF8.GetByteCount($releaseJson) -gt 4096) { throw 'Release metadata exceeds 4096 UTF-8 bytes.' }
$metadata = if ($Website) { 'tapex-release.json' } else { 'tapex-test.json' }
$releaseJson | Set-Content -Encoding utf8 -NoNewline -LiteralPath "$out/$metadata"
Write-Output "$out/$apkName"
