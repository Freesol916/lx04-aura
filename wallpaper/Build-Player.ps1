param([string]$SdkRoot)
$ErrorActionPreference = 'Stop'
if (-not $SdkRoot) {
    $sdkCandidates = @($env:ANDROID_HOME, $env:ANDROID_SDK_ROOT, "$env:LOCALAPPDATA\Android\Sdk", "$env:USERPROFILE\.codex\toolchains\android-sdk")
    $SdkRoot = $sdkCandidates | Where-Object { $_ -and (Test-Path -LiteralPath (Join-Path $_ 'platforms')) } | Select-Object -First 1
}
if (-not $SdkRoot) { throw 'Android SDK not found. Pass -SdkRoot with a platform and build-tools installed.' }
$platform = Get-ChildItem -LiteralPath (Join-Path $SdkRoot 'platforms') -Directory | Sort-Object { [int]($_.Name -replace '\D','') } -Descending | Select-Object -First 1
$buildTools = Get-ChildItem -LiteralPath (Join-Path $SdkRoot 'build-tools') -Directory | Sort-Object { [version]$_.Name } -Descending | Select-Object -First 1
$androidJar = Join-Path $platform.FullName 'android.jar'
$output = Join-Path $PSScriptRoot 'build'
$classes = Join-Path $output 'classes'
$dex = Join-Path $output 'dex'
New-Item -ItemType Directory -Force -Path $output,$classes,$dex | Out-Null
function Check-Exit([string]$Step) { if ($LASTEXITCODE -ne 0) { throw "$Step failed ($LASTEXITCODE)" } }
$source = Join-Path $PSScriptRoot 'android\src\io\lx04\wallpaper\MainActivity.java'
& javac -encoding UTF-8 -source 8 -target 8 -Xlint:-options -bootclasspath $androidJar -classpath (Join-Path $buildTools.FullName 'core-lambda-stubs.jar') -d $classes $source
Check-Exit 'javac'
& jar cf (Join-Path $output 'classes.jar') -C $classes .
Check-Exit 'jar'
& (Join-Path $buildTools.FullName 'd8.bat') --lib $androidJar --min-api 26 --output $dex (Join-Path $output 'classes.jar')
Check-Exit 'd8'
$unsigned = Join-Path $output 'unsigned.apk'
& (Join-Path $buildTools.FullName 'aapt.exe') package -f -M (Join-Path $PSScriptRoot 'android\AndroidManifest.xml') -I $androidJar -F $unsigned
Check-Exit 'aapt'
& jar uf $unsigned -C $dex classes.dex
Check-Exit 'add dex'
$key = Join-Path $output 'lx04-player.keystore'
if (-not (Test-Path -LiteralPath $key)) {
    & keytool -genkeypair -keystore $key -storepass android -keypass android -alias lx04 -keyalg RSA -keysize 2048 -validity 10000 -dname 'CN=LX04 Local Player'
    Check-Exit 'keytool'
}
$aligned = Join-Path $output 'aligned.apk'
& (Join-Path $buildTools.FullName 'zipalign.exe') -f 4 $unsigned $aligned
Check-Exit 'zipalign'
$apk = Join-Path $output 'lx04-wallpaper.apk'
& (Join-Path $buildTools.FullName 'apksigner.bat') sign --ks $key --ks-pass pass:android --key-pass pass:android --out $apk $aligned
Check-Exit 'apksigner'
& (Join-Path $buildTools.FullName 'apksigner.bat') verify --verbose $apk
Check-Exit 'signature verification'
Get-Item -LiteralPath $apk | Select-Object FullName,Length
