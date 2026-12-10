param([string]$SdkRoot, [switch]$PrepareAssets)
$ErrorActionPreference = 'Stop'
if (-not $SdkRoot) { $SdkRoot = Join-Path $env:USERPROFILE '.codex\toolchains\android-sdk' }
if ($PrepareAssets -or -not (Test-Path -LiteralPath "$PSScriptRoot\android\assets\pet-manifest.json")) {
    & python "$PSScriptRoot\prepare_assets.py"
    if ($LASTEXITCODE -ne 0) { throw 'Pet asset preparation failed.' }
}
$platform = Get-ChildItem -LiteralPath (Join-Path $SdkRoot 'platforms') -Directory | Sort-Object { [int]($_.Name -replace '\D','') } -Descending | Select-Object -First 1
$buildTools = Get-ChildItem -LiteralPath (Join-Path $SdkRoot 'build-tools') -Directory | Sort-Object { [version]$_.Name } -Descending | Select-Object -First 1
$androidJar = Join-Path $platform.FullName 'android.jar'
$output = Join-Path $PSScriptRoot 'build'
$classes = Join-Path $output 'classes'
$dex = Join-Path $output 'dex'
New-Item -ItemType Directory -Force -Path $output,$classes,$dex | Out-Null
function Check-Exit([string]$Step) { if ($LASTEXITCODE -ne 0) { throw "$Step failed ($LASTEXITCODE)" } }
$sources = @(Get-ChildItem -LiteralPath "$PSScriptRoot\android\src" -Recurse -Filter '*.java' | ForEach-Object FullName)
& javac -encoding UTF-8 -source 8 -target 8 -Xlint:-options -bootclasspath $androidJar -classpath (Join-Path $buildTools.FullName 'core-lambda-stubs.jar') -d $classes @sources
Check-Exit 'javac'
& jar cf (Join-Path $output 'classes.jar') -C $classes .
Check-Exit 'jar'
& (Join-Path $buildTools.FullName 'd8.bat') --lib $androidJar --min-api 26 --output $dex (Join-Path $output 'classes.jar')
Check-Exit 'd8'
$unsigned = Join-Path $output 'unsigned.apk'
# 资源目录里必须有 pet_icon（AndroidManifest 引用 @drawable/pet_icon），缺失时自动从素材里补一张
$icon = Join-Path $PSScriptRoot 'android\res\drawable\pet_icon.png'
if (-not (Test-Path -LiteralPath $icon)) {
    New-Item -ItemType Directory -Force -Path (Split-Path -Parent $icon) | Out-Null
    Copy-Item (Join-Path $PSScriptRoot 'android\assets\mascots\codex_cat.png') $icon
}
& (Join-Path $buildTools.FullName 'aapt.exe') package -f -M "$PSScriptRoot\android\AndroidManifest.xml" -I $androidJar -S "$PSScriptRoot\android\res" -A "$PSScriptRoot\android\assets" -0 webp -F $unsigned
Check-Exit 'aapt'
& jar uf $unsigned -C $dex classes.dex
Check-Exit 'add dex'
$key = Join-Path $output 'lx04-codexpet.keystore'
if (-not (Test-Path -LiteralPath $key)) {
    & keytool -genkeypair -keystore $key -storepass android -keypass android -alias lx04 -keyalg RSA -keysize 2048 -validity 10000 -dname 'CN=LX04 Local Codex Pet'
    Check-Exit 'keytool'
}
$aligned = Join-Path $output 'aligned.apk'
& (Join-Path $buildTools.FullName 'zipalign.exe') -f 4 $unsigned $aligned
Check-Exit 'zipalign'
$apk = Join-Path $output 'lx04-codex-pet.apk'
& (Join-Path $buildTools.FullName 'apksigner.bat') sign --ks $key --ks-pass pass:android --key-pass pass:android --out $apk $aligned
Check-Exit 'apksigner'
& (Join-Path $buildTools.FullName 'apksigner.bat') verify --verbose $apk
Check-Exit 'signature verification'
Get-Item -LiteralPath $apk | Select-Object FullName,Length
