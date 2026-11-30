param(
    [string]$Sdk = $env:ANDROID_HOME,
    [string]$Jdk = $env:JAVA_HOME,
    [string]$ReleaseKeystore,
    [string]$SigningLineage,
    [string]$SigningAlias = 'bandorilovepet',
    [string]$Live2DRuntime = $env:LOVEPET_LIVE2D_RUNTIME,
    [string]$SpineRuntime = $env:LUVPET_SPINE_RUNTIME
)
$ErrorActionPreference = 'Stop'
$PSNativeCommandUseErrorActionPreference = $true
if (!$Sdk -or !$Jdk) { throw 'Set ANDROID_HOME and JAVA_HOME, or pass -Sdk and -Jdk.' }
if (!$Live2DRuntime) { throw 'Pass -Live2DRuntime or set LOVEPET_LIVE2D_RUNTIME to the directory with both Live2D runtimes.' }
$runtimeHashes = @{
    'live2d.min.js' = 'e4ea1f18bdd44b65394ffd5a1bab16982e88757d45134d1bd0737c8a6b3ddd08'
    'live2dcubismcore.min.js' = '913e10e881aa7abec8e65bbb8c2540db3fe9acf987c7537befa521f8a7f51009'
}
foreach ($name in $runtimeHashes.Keys) {
    $script = Join-Path $Live2DRuntime $name
    if (!(Test-Path -LiteralPath $script -PathType Leaf) -or (Get-FileHash -LiteralPath $script -Algorithm SHA256).Hash -ne $runtimeHashes[$name]) {
        throw "Missing or unsupported Live2D runtime: $script"
    }
}
$release = [bool]$ReleaseKeystore
if ($release) {
    $passwordVariable = if ($env:LUVPET_ANDROID_KEYSTORE_PASS) { 'LUVPET_ANDROID_KEYSTORE_PASS' } else { 'BANDORILOVEPET_ANDROID_KEYSTORE_PASS' }
    if (!$SigningLineage -or ![Environment]::GetEnvironmentVariable($passwordVariable)) {
        throw 'Release builds require the signing lineage and LUVPET_ANDROID_KEYSTORE_PASS.'
    }
    $ReleaseKeystore = (Resolve-Path -LiteralPath $ReleaseKeystore).Path
    $SigningLineage = (Resolve-Path -LiteralPath $SigningLineage).Path
}
$api = Join-Path $Sdk 'platforms/android-35/android.jar'
$tools = Join-Path $Sdk 'build-tools/35.0.0'
$work = Join-Path $PSScriptRoot $(if ($release) { 'build/release' } else { 'build/debug' })
if ($SpineRuntime) { $work += '-spine' }
$dist = Join-Path $PSScriptRoot 'dist'
$source = Join-Path $PSScriptRoot 'src'
$assets = Join-Path $work 'assets'
$classes = Join-Path $work 'classes'
$dex = Join-Path $work 'dex'
New-Item -ItemType Directory -Force $work,$dist,$assets,$classes,$dex | Out-Null
Copy-Item -Path (Join-Path $PSScriptRoot 'web/*') -Destination $assets -Force
Copy-Item -Path (Join-Path $PSScriptRoot 'vendor/*') -Destination $assets -Force
Copy-Item -LiteralPath (Join-Path $PSScriptRoot 'THIRD_PARTY_NOTICES.txt') -Destination $assets -Force
foreach ($name in $runtimeHashes.Keys) {
    Copy-Item -LiteralPath (Join-Path $Live2DRuntime $name) -Destination $assets -Force
}
if ($SpineRuntime) {
    $spineName = 'pixi-spine.js'
    $spineHash = '76F45EDF421C8BB408EC1BE94338862E069E1E7F57CD20628DC60F6E5D009426'
    if (!(Test-Path -LiteralPath (Join-Path $SpineRuntime $spineName) -PathType Leaf)) {
        $spineName = 'pixi-spine-3.8.js'
        $spineHash = '60C6A0F32D6B391015C2FFF0C112C89AB3823AA495D79483FEE59BCF2035F3EF'
    }
    $script = Join-Path $SpineRuntime $spineName
    $notice = Join-Path $SpineRuntime 'SPINE-LICENSE'
    if (!(Test-Path -LiteralPath $notice -PathType Leaf) -or !(Test-Path -LiteralPath $script -PathType Leaf) -or
        (Get-FileHash -LiteralPath $script -Algorithm SHA256).Hash -ne $spineHash) {
        throw 'Pass pixi-spine 4.0.6 (or @pixi-spine/all-3.8 4.0.6) with its SPINE-LICENSE.'
    }
    $spineDestination = $assets
    Copy-Item -LiteralPath $script -Destination (Join-Path $spineDestination 'pixi-spine.js') -Force
    Copy-Item -LiteralPath $notice -Destination $spineDestination -Force
}
$compiled = Join-Path $work 'resources.zip'
$unsigned = Join-Path $work 'base.apk'
$aligned = Join-Path $work 'aligned.apk'
$output = Join-Path $dist $(if ($release) { 'LuvPet.apk' } else { 'LuvPet-debug.apk' })
$versionName = if ($release) { '1.0.2' } else { '1.0.2-dev' }
$debugLink = @()
if (!$release) { $debugLink += '--debug-mode' }
$env:JAVA_HOME = $Jdk
$env:PATH = (Join-Path $Jdk 'bin') + [IO.Path]::PathSeparator + $env:PATH
& (Join-Path $tools 'aapt2.exe') compile --dir (Join-Path $PSScriptRoot 'res') -o $compiled
& (Join-Path $tools 'aapt2.exe') link -I $api --manifest (Join-Path $PSScriptRoot 'AndroidManifest.xml') @debugLink --version-code 15 --version-name $versionName --java $work -A $assets -0 js -o $unsigned $compiled
$javaSources = @(Get-ChildItem -LiteralPath $source -Recurse -Filter '*.java' | ForEach-Object FullName)
$javaSources += Join-Path $work 'io/bandorilove/lovepet/R.java'
$classesPath = (Resolve-Path -LiteralPath $classes).Path
$buildPath = (Resolve-Path -LiteralPath $work).Path.TrimEnd('\', '/') + [IO.Path]::DirectorySeparatorChar
if (!$classesPath.StartsWith($buildPath, [StringComparison]::OrdinalIgnoreCase)) {
    throw 'Compiled classes path is outside the build directory.'
}
Get-ChildItem -LiteralPath $classesPath -Recurse -File -Filter '*.class' | ForEach-Object {
    Remove-Item -LiteralPath $_.FullName
}
& (Join-Path $Jdk 'bin/javac.exe') --release 11 -encoding UTF-8 -cp $api -d $classes @javaSources
$classArchive = Join-Path $work 'classes.jar'
& (Join-Path $Jdk 'bin/jar.exe') cf $classArchive -C $classes .
& (Join-Path $tools 'd8.bat') --min-api 30 --lib $api --output $dex $classArchive
Push-Location $dex
try { & (Join-Path $Jdk 'bin/jar.exe') uf $unsigned classes.dex } finally { Pop-Location }
& (Join-Path $tools 'zipalign.exe') -f 4 $unsigned $aligned
$signer = Join-Path $tools 'apksigner.bat'
if ($release) {
    & $signer sign --ks $ReleaseKeystore --ks-key-alias $SigningAlias --ks-pass "env:$passwordVariable" --key-pass "env:$passwordVariable" --lineage $SigningLineage --rotation-min-sdk-version 28 --v1-signing-enabled false --v2-signing-enabled false --v3-signing-enabled true --v4-signing-enabled false --out $output $aligned
} else {
    $debugWork = Join-Path $PSScriptRoot 'build/debug'
    New-Item -ItemType Directory -Force $debugWork | Out-Null
    $key = Join-Path $debugWork 'debug.keystore'
    if (!(Test-Path -LiteralPath $key)) {
        & (Join-Path $Jdk 'bin/keytool.exe') -genkeypair -keystore $key -storepass android -keypass android -alias androiddebugkey -keyalg RSA -keysize 2048 -validity 10000 -dname 'CN=Android Debug,O=LuvPet,C=US'
    }
    & $signer sign --ks $key --ks-pass pass:android --key-pass pass:android --out $output $aligned
}
& $signer verify --verbose --print-certs $output
if ($release -and ((& (Join-Path $tools 'aapt.exe') dump badging $output) -match '^application-debuggable$')) {
    throw 'The production APK enables application debugging.'
}
Get-Item -LiteralPath $output
