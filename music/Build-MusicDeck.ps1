$ErrorActionPreference = 'Stop'

$projDir = Split-Path -Parent $MyInvocation.MyCommand.Path
$androidDir = Join-Path $projDir 'android'
$buildDir = Join-Path $projDir 'build'
$genDir = Join-Path $buildDir 'gen'
$objDir = Join-Path $buildDir 'obj'
$dexDir = Join-Path $buildDir 'dex'

$sdkRoot = @(
    $env:ANDROID_HOME,
    $env:ANDROID_SDK_ROOT,
    (Join-Path $env:USERPROFILE '.codex\toolchains\android-sdk'),
    (Join-Path $env:LOCALAPPDATA 'Android\Sdk')
) | Where-Object { $_ -and (Test-Path $_) } | Select-Object -First 1

if (-not $sdkRoot) {
    throw '未找到 Android SDK，请配置 ANDROID_HOME 或确认 .codex\toolchains\android-sdk 存在'
}

$buildToolsDir = Get-ChildItem (Join-Path $sdkRoot 'build-tools') -Directory |
    Sort-Object Name -Descending | Select-Object -First 1
$platformDir = Get-ChildItem (Join-Path $sdkRoot 'platforms') -Directory |
    Sort-Object Name -Descending | Select-Object -First 1

$aapt = Join-Path $buildToolsDir.FullName 'aapt.exe'
$d8 = Join-Path $buildToolsDir.FullName 'd8.bat'
$zipalign = Join-Path $buildToolsDir.FullName 'zipalign.exe'
$apksigner = Join-Path $buildToolsDir.FullName 'apksigner.bat'
$androidJar = Join-Path $platformDir.FullName 'android.jar'

foreach ($dir in @($buildDir, $genDir, $objDir, $dexDir)) {
    if (Test-Path $dir) {
        Remove-Item -Recurse -Force $dir
    }
    New-Item -ItemType Directory -Force -Path $dir | Out-Null
}

$manifest = Join-Path $androidDir 'AndroidManifest.xml'
$resDir = Join-Path $androidDir 'res'
$unsignedApk = Join-Path $buildDir 'app-unsigned.apk'
$alignedApk = Join-Path $buildDir 'app-aligned.apk'
$finalApk = Join-Path $buildDir 'lx04-musicdeck.apk'

Write-Host '[1/5] 生成 R.java 与资源包...'
& $aapt package -f -m -J $genDir -M $manifest -S $resDir -I $androidJar -F $unsignedApk
if ($LASTEXITCODE -ne 0) { throw 'aapt package 失败' }

Write-Host '[2/5] 编译 Java 8 源码...'
$javaSources = @()
$javaSources += Get-ChildItem -Path (Join-Path $androidDir 'src') -Filter '*.java' -Recurse | ForEach-Object { $_.FullName }
$javaSources += Get-ChildItem -Path $genDir -Filter '*.java' -Recurse | ForEach-Object { $_.FullName }

& javac -encoding UTF-8 -source 8 -target 8 -bootclasspath $androidJar -d $objDir $javaSources
if ($LASTEXITCODE -ne 0) { throw 'javac 编译失败' }

Write-Host '[3/5] 打包 classes.dex...'
$classFiles = Get-ChildItem -Path $objDir -Filter '*.class' -Recurse | ForEach-Object { $_.FullName }
& $d8 --min-api 26 --lib $androidJar --output $dexDir $classFiles
if ($LASTEXITCODE -ne 0) { throw 'd8 打包失败' }

Write-Host '[4/5] 写入 dex 并对齐 APK...'
Push-Location $dexDir
try {
    & $aapt add $unsignedApk 'classes.dex' | Out-Null
    if ($LASTEXITCODE -ne 0) { throw 'aapt add classes.dex 失败' }
} finally {
    Pop-Location
}

& $zipalign -f -p 4 $unsignedApk $alignedApk
if ($LASTEXITCODE -ne 0) { throw 'zipalign 失败' }

Write-Host '[5/5] 签名与校验 APK...'
$projectRoot = Split-Path -Parent $PSScriptRoot
$keystoreCands = @(
    (Join-Path $projectRoot '.android\debug.keystore'),
    (Join-Path $PSScriptRoot '.android\debug.keystore'),
    (Join-Path $env:USERPROFILE '.android\debug.keystore')
)
$keystore = $keystoreCands | Where-Object { Test-Path -LiteralPath $_ } | Select-Object -First 1
if (-not $keystore) { $keystore = $keystoreCands[0] }
if (-not (Test-Path $keystore)) {
    New-Item -ItemType Directory -Force -Path (Split-Path -Parent $keystore) | Out-Null
    & keytool -genkeypair -v -keystore $keystore -storepass android -alias androiddebugkey -keypass android -keyalg RSA -keysize 2048 -validity 10000 -dname 'CN=LX04,O=DIY,C=CN'
    if ($LASTEXITCODE -ne 0) { throw 'keytool 生成 debug keystore 失败' }
}

& $apksigner sign --ks $keystore --ks-pass pass:android --ks-key-alias androiddebugkey --key-pass pass:android --out $finalApk $alignedApk
if ($LASTEXITCODE -ne 0) { throw 'apksigner 签名失败' }

& $apksigner verify --verbose $finalApk
if ($LASTEXITCODE -ne 0) { throw 'apksigner 校验失败' }

$size = (Get-Item $finalApk).Length
Write-Host ("编译完成: {0} ({1} bytes)" -f $finalApk, $size)
