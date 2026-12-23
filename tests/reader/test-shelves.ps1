param([Parameter(Mandatory=$true)][ValidatePattern('^emulator-\d+$')][string]$Serial,
      [switch]$CloudOnly,
      [switch]$StorageOnly,
      [switch]$LegacyWebViewOnly,
      [string]$DebugKeystore)
$ErrorActionPreference='Stop'
if(!$DebugKeystore){
    $DebugKeystore=if(Test-Path '.local/signing/debug.keystore'){'.local/signing/debug.keystore'}else{"$env:USERPROFILE/.android/debug.keystore"}
}
$env:ANDROID_SERIAL=$Serial
if((adb shell getprop ro.kernel.qemu).Trim() -ne '1'){throw 'Use a disposable emulator.'}
if(!(Test-Path 'build/sdk-open-spen/classes.jar')){throw 'Run build-apk.ps1 from the repository root first.'}
function Confirm-AndroidTool {
    if($LASTEXITCODE){throw "Android test tool failed ($LASTEXITCODE)"}
}
$env:JAVA_HOME='C:/Program Files/Android/Android Studio/jbr'
$env:Path="$env:JAVA_HOME/bin;"+$env:Path
$sdk=$env:ANDROID_HOME
if(!$sdk){$sdk=Join-Path $env:USERPROFILE 'AppData/Local/Android/sdk'}
$tools="$sdk/build-tools/36.0.0"
$android="$sdk/platforms/android-36/android.jar"
$work='build/shelf-test'
New-Item -ItemType Directory -Force -Path "$work/classes" | Out-Null
'<manifest xmlns:android="http://schemas.android.com/apk/res/android" package="ru.readex.shelftest"><uses-sdk android:minSdkVersion="26" android:targetSdkVersion="36"/><application android:hasCode="true"/><instrumentation android:name="ru.readex.reader.ShelfTransferTest" android:targetPackage="ru.tapex.reader.debug"/></manifest>' | Set-Content -Encoding Ascii "$work/AndroidManifest.xml"
$currentClasses='app/build/intermediates/javac/debug/compileDebugJavaWithJavac/classes'
if(!(Test-Path "$currentClasses/ru/readex/reader/LibraryTransfer.class")){throw 'Run :app:assembleDebug first.'}
javac --release 11 -encoding UTF-8 -cp "$android;$currentClasses;build/sdk-open-spen/classes.jar;app/build/intermediates/compile_and_runtime_r_class_jar/debug/processDebugResources/R.jar" -d "$work/classes" tests/reader/ShelfTransferTest.java tests/reader/BookFileEditTest.java
if($LASTEXITCODE){throw 'compile failed'}
jar cf "$work/classes.jar" -C "$work/classes" .
Confirm-AndroidTool
& "$tools/d8.bat" --min-api 26 --lib $android --classpath build/sdk-open-spen/classes.jar --output $work "$work/classes.jar"
Confirm-AndroidTool
& "$tools/aapt2.exe" link -I $android --manifest "$work/AndroidManifest.xml" -o "$work/test.apk"
Confirm-AndroidTool
jar uf "$work/test.apk" -C $work classes.dex
Confirm-AndroidTool
& "$tools/zipalign.exe" -f 4 "$work/test.apk" "$work/aligned.apk"
Confirm-AndroidTool
& "$tools/apksigner.bat" sign --ks "$DebugKeystore" --ks-pass pass:android --out "$work/signed.apk" "$work/aligned.apk"
Confirm-AndroidTool
adb install --no-incremental -r "$work/signed.apk"
Confirm-AndroidTool
$result=adb shell am instrument -w -e legacy ($LegacyWebViewOnly.IsPresent.ToString().ToLowerInvariant()) -e storage ($StorageOnly.IsPresent.ToString().ToLowerInvariant()) -e cloud ($CloudOnly.IsPresent.ToString().ToLowerInvariant()) ru.readex.shelftest/ru.readex.reader.ShelfTransferTest
Confirm-AndroidTool
$result
$expected=if($LegacyWebViewOnly){'PASS unavailable WebView'}elseif($StorageOnly){'PASS verified removal'}elseif($CloudOnly){'PASS cloud WebView'}else{'PASS shelf order'}
if(!($result -match $expected)){throw 'Android tests failed'}
