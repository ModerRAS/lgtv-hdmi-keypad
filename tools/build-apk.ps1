# 不依赖 Gradle：直接用 build-tools 里的 aapt2 / d8 / zipalign / apksigner 打包。
# Windows 与 Linux/macOS 通用（GitHub Actions 用的就是这份）。
param(
    [string]$Sdk = "",
    [string]$Out = "build/lgtv-hdmi.apk"
)

$ErrorActionPreference = "Stop"
$root = Split-Path -Parent $PSScriptRoot
Set-Location $root
$isWin = [System.Environment]::OSVersion.Platform -eq "Win32NT"

if (-not $Sdk) {
    foreach ($cand in @($env:ANDROID_HOME, $env:ANDROID_SDK_ROOT, $env:ANDROID_SDK, "$env:LOCALAPPDATA\Android\Sdk")) {
        if ($cand -and (Test-Path $cand)) { $Sdk = $cand; break }
    }
}
if (-not $Sdk -or -not (Test-Path $Sdk)) { throw "找不到 Android SDK，请用 -Sdk 指定，或设置 ANDROID_HOME" }

$buildTools = Get-ChildItem (Join-Path $Sdk "build-tools") -Directory | Sort-Object Name -Descending | Select-Object -First 1
if (-not $buildTools) { throw "找不到 build-tools（$Sdk）" }
$bt = $buildTools.FullName

$platform = Get-ChildItem (Join-Path $Sdk "platforms") -Directory | Sort-Object Name -Descending | Select-Object -First 1
if (-not $platform) { throw "找不到 platforms（$Sdk）" }
$androidJar = Join-Path $platform.FullName "android.jar"

function Get-Tool([string]$name) {
    $names = if ($isWin) { @("$name.exe", "$name.bat", $name) } else { @($name, "$name.exe", "$name.bat") }
    foreach ($n in $names) {
        $p = Join-Path $bt $n
        if (Test-Path $p) { return $p }
    }
    throw "找不到 $name（$bt）"
}

Write-Host "sdk         : $Sdk"
Write-Host "build-tools : $bt"
Write-Host "android.jar : $androidJar"

$outDir = Join-Path $root "build"
$clsDir = Join-Path $outDir "classes"
$dexDir = Join-Path $outDir "dex"
Remove-Item $outDir -Recurse -Force -ErrorAction SilentlyContinue
New-Item -ItemType Directory -Force -Path $clsDir, $dexDir | Out-Null

# 1) 编译 Java
$sources = Get-ChildItem (Join-Path $root "app/src/main/java") -Recurse -Filter *.java | ForEach-Object { $_.FullName }
& javac -encoding UTF-8 -source 11 -target 11 -nowarn -classpath $androidJar -d $clsDir $sources
if ($LASTEXITCODE -ne 0) { throw "javac 失败" }

# 2) 资源 + manifest -> 基础 APK
$baseApk = Join-Path $outDir "base.apk"
$manifest = Join-Path $root "app/src/main/AndroidManifest.xml"
$resDir = Join-Path $root "app/src/main/res"
$resZip = Join-Path $outDir "res.zip"
$aapt2 = Get-Tool "aapt2"
& $aapt2 compile --dir $resDir -o $resZip
if ($LASTEXITCODE -ne 0) { throw "aapt2 compile 失败" }
& $aapt2 link -o $baseApk -I $androidJar --manifest $manifest -R $resZip --auto-add-overlay --min-sdk-version 21 --target-sdk-version 33
if ($LASTEXITCODE -ne 0) { throw "aapt2 link 失败" }

# 3) classes -> dex
$classFiles = Get-ChildItem $clsDir -Recurse -Filter *.class | ForEach-Object { $_.FullName }
$d8 = Get-Tool "d8"
& $d8 --release --lib $androidJar --min-api 21 --output $dexDir $classFiles
if ($LASTEXITCODE -ne 0) { throw "d8 失败" }

# 4) 把 classes.dex 塞进 APK
Add-Type -AssemblyName System.IO.Compression.FileSystem
$zip = [System.IO.Compression.ZipFile]::Open($baseApk, "Update")
try {
    $entry = $zip.GetEntry("classes.dex")
    if ($entry) { $entry.Delete() }
    [void][System.IO.Compression.ZipFileExtensions]::CreateEntryFromFile($zip, (Join-Path $dexDir "classes.dex"), "classes.dex")
} finally { $zip.Dispose() }

# 5) 对齐 + 签名（首次跑会生成 debug keystore）
$aligned = Join-Path $outDir "aligned.apk"
$zipalign = Get-Tool "zipalign"
& $zipalign -f -p 4 $baseApk $aligned
if ($LASTEXITCODE -ne 0) { throw "zipalign 失败" }

$ks = Join-Path (Join-Path $root "tools") "debug.jks"
if (-not (Test-Path $ks)) {
    & keytool -genkeypair -v -keystore $ks -storepass android -keypass android -alias androiddebugkey -keyalg RSA -keysize 2048 -validity 10000 -dname "CN=Android Debug,O=Android,C=US" | Out-Null
    if ($LASTEXITCODE -ne 0) { throw "keytool 失败" }
}

$final = Join-Path $root $Out
$apksigner = Get-Tool "apksigner"
& $apksigner sign --ks $ks --ks-pass pass:android --key-pass pass:android --out $final $aligned
if ($LASTEXITCODE -ne 0) { throw "apksigner 失败" }

Write-Host ""
Write-Host ("APK  : " + $final) -ForegroundColor Green
Write-Host ("大小 : " + [math]::Round((Get-Item $final).Length / 1KB, 1) + " KB")