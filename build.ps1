param(
    [string]$AndroidSdk = $env:ANDROID_HOME,
    [string]$BuildToolsVersion = "36.1.0",
    [ValidatePattern('^[a-zA-Z0-9._-]+\.apk$')]
    [string]$OutputName = "Nightpane-local.apk"
)

$ErrorActionPreference = "Stop"
if (-not $AndroidSdk) { $AndroidSdk = $env:ANDROID_SDK_ROOT }
if (-not $AndroidSdk) { $AndroidSdk = Join-Path $env:LOCALAPPDATA "Android\Sdk" }
$platform = Join-Path $AndroidSdk "platforms\android-36\android.jar"
$buildTools = Join-Path $AndroidSdk "build-tools\$BuildToolsVersion"
if (-not (Test-Path -LiteralPath $platform) -or -not (Test-Path -LiteralPath $buildTools)) {
    throw "Android SDK Platform 36 and Build Tools $BuildToolsVersion are required."
}

function Invoke-Checked {
    param([string]$Program, [string[]]$Arguments)
    & $Program @Arguments
    if ($LASTEXITCODE -ne 0) { throw "$Program exited with code $LASTEXITCODE." }
}

$source = Join-Path $PSScriptRoot "app\src\main"
$build = Join-Path $PSScriptRoot ".build"
$stage = Join-Path $build ([guid]::NewGuid().ToString("N"))
$classes = Join-Path $stage "classes"
$dex = Join-Path $stage "dex"
$generated = Join-Path $stage "generated"
New-Item -ItemType Directory -Path $classes, $dex, $generated -Force | Out-Null

try {
    $compiledResources = Join-Path $stage "resources.zip"
    $unsigned = Join-Path $stage "unsigned.apk"
    $aligned = Join-Path $stage "aligned.apk"
    $signed = Join-Path $stage "signed.apk"
    $classJar = Join-Path $stage "classes.jar"
    $key = Join-Path $build "debug.jks"
    Invoke-Checked (Join-Path $buildTools "aapt2.exe") @("compile", "--dir", (Join-Path $source "res"), "-o", $compiledResources)
    Invoke-Checked (Join-Path $buildTools "aapt2.exe") @("link", "-o", $unsigned, "-I", $platform, "--manifest", (Join-Path $source "AndroidManifest.xml"), "--java", $generated, $compiledResources)
    $javaSources = Get-ChildItem -LiteralPath (Join-Path $source "java"), $generated -Recurse -Filter "*.java" |
        ForEach-Object FullName
    Invoke-Checked "javac" (@("-encoding", "UTF-8", "--release", "17", "-classpath", $platform, "-d", $classes) + $javaSources)
    Invoke-Checked "jar" @("--create", "--file", $classJar, "-C", $classes, ".")
    Invoke-Checked (Join-Path $buildTools "d8.bat") @("--min-api", "34", "--lib", $platform, "--output", $dex, $classJar)
    Invoke-Checked "jar" @("--update", "--file", $unsigned, "-C", $dex, "classes.dex")
    Invoke-Checked (Join-Path $buildTools "zipalign.exe") @("-f", "4", $unsigned, $aligned)

    if (-not (Test-Path -LiteralPath $key)) {
        Invoke-Checked "keytool" @("-genkeypair", "-keystore", $key, "-storetype", "JKS", "-storepass", "android", "-keypass", "android", "-alias", "androiddebugkey", "-keyalg", "RSA", "-keysize", "2048", "-validity", "10000", "-dname", "CN=Android Debug,O=Nightpane,C=US")
    }
    Invoke-Checked (Join-Path $buildTools "apksigner.bat") @("sign", "--ks", $key, "--ks-pass", "pass:android", "--v4-signing-enabled", "false", "--out", $signed, $aligned)
    Invoke-Checked (Join-Path $buildTools "apksigner.bat") @("verify", "--verbose", $signed)
    Invoke-Checked (Join-Path $buildTools "zipalign.exe") @("-c", "4", $signed)
    $output = Join-Path $PSScriptRoot $OutputName
    Copy-Item -LiteralPath $signed -Destination $output -Force
    Get-FileHash -LiteralPath $output -Algorithm SHA256
} finally {
    $resolvedBuild = (Resolve-Path -LiteralPath $build).Path
    $resolvedStage = (Resolve-Path -LiteralPath $stage).Path
    $expectedBuild = [System.IO.Path]::GetFullPath((Join-Path $PSScriptRoot ".build"))
    if ($resolvedBuild -eq $expectedBuild -and (Split-Path -Parent $resolvedStage) -eq $resolvedBuild) {
        Remove-Item -LiteralPath $resolvedStage -Recurse -Force
    }
}
