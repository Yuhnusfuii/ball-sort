param(
    [string]$Sdk = (Join-Path $env:USERPROFILE 'AppData\Local\Android\Sdk'),
    [string]$Jdk = 'C:\Program Files\Android\openjdk\jdk-21.0.8',
    [string]$BuildToolsVersion = '36.0.0',
    [string]$Platform = 'android-36',
    [int]$VersionCode = 11,
    [string]$VersionName = '1.10',
    [string]$SigningKey = (Join-Path $PSScriptRoot 'build\local-signing.jks'),
    [switch]$CreateSigningKey
)

$ErrorActionPreference = 'Stop'
$build = Join-Path $PSScriptRoot 'build'
$source = Join-Path $PSScriptRoot 'app\src\main'
$toolsDir = Join-Path $Sdk "build-tools\$BuildToolsVersion"
$androidJar = Join-Path $Sdk "platforms\$Platform\android.jar"
$javaBin = Join-Path $Jdk 'bin'
$env:JAVA_HOME = $Jdk

function Run-Tool {
    param([string]$Executable, [string[]]$Arguments)
    & $Executable @Arguments
    if ($LASTEXITCODE -ne 0) { throw "$Executable exited with code $LASTEXITCODE" }
}

foreach ($required in @($androidJar, (Join-Path $toolsDir 'aapt2.exe'), (Join-Path $javaBin 'javac.exe'))) {
    if (-not (Test-Path -LiteralPath $required)) { throw "Missing Android build dependency $required" }
}

$compiled = Join-Path $build 'resources.zip'
$generated = Join-Path $build 'generated'
$classes = Join-Path $build 'classes'
$dex = Join-Path $build 'dex'
$unsigned = Join-Path $build 'unsigned.apk'
$aligned = Join-Path $build 'aligned.apk'
$classJar = Join-Path $build 'classes.jar'
$output = Join-Path $PSScriptRoot 'BallSortBot.apk'
New-Item -ItemType Directory -Force $generated, $classes, $dex | Out-Null

$aapt = Join-Path $toolsDir 'aapt2.exe'
Run-Tool $aapt @('compile', '--dir', (Join-Path $source 'res'), '-o', $compiled)
Run-Tool $aapt @('link', '-I', $androidJar, '--manifest', (Join-Path $source 'AndroidManifest.xml'),
    '--java', $generated, '--version-code', "$VersionCode", '--version-name', $VersionName, '-o', $unsigned, $compiled)
$javaFiles = Get-ChildItem -Path (Join-Path $source 'java'), $generated -Recurse -Filter '*.java' |
    Select-Object -ExpandProperty FullName
Run-Tool (Join-Path $javaBin 'javac.exe') (@('-encoding', 'UTF-8', '--release', '17', '-cp', $androidJar,
    '-d', $classes) + $javaFiles)
Run-Tool (Join-Path $javaBin 'jar.exe') @('cf', $classJar, '-C', $classes, '.')
Run-Tool (Join-Path $toolsDir 'd8.bat') @('--release', '--min-api', '30', '--lib', $androidJar, '--output', $dex, $classJar)
Run-Tool (Join-Path $javaBin 'jar.exe') @('uf', $unsigned, '-C', $dex, 'classes.dex')
Run-Tool (Join-Path $toolsDir 'zipalign.exe') @('-f', '4', $unsigned, $aligned)

if (-not (Test-Path -LiteralPath $SigningKey)) {
    if (-not $CreateSigningKey) { throw 'Missing signing key. Use the original key for compatible updates.' }
    Run-Tool (Join-Path $javaBin 'keytool.exe') @('-genkeypair', '-keystore', $SigningKey, '-storetype', 'PKCS12',
        '-storepass', 'ballsort-local', '-keypass', 'ballsort-local', '-alias', 'ballsort',
        '-dname', 'CN=Ball Sort Bot Local', '-keyalg', 'RSA', '-keysize', '2048', '-validity', '10000')
}
$signer = Join-Path $toolsDir 'apksigner.bat'
Run-Tool $signer @('sign', '--ks', $SigningKey, '--ks-pass', 'pass:ballsort-local',
    '--v2-signing-enabled', 'true', '--v4-signing-enabled', 'false', '--out', $output, $aligned)
Run-Tool $signer @('verify', '--verbose', $output)
