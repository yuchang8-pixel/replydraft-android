param(
    [string]$Sdk = $env:ANDROID_HOME,
    [string]$OutFile,
    [string]$ReleaseKeystore
)

$ErrorActionPreference = 'Stop'
if (-not $Sdk) { throw 'Set ANDROID_HOME or pass -Sdk to the Android SDK directory.' }
if (-not $OutFile) { $OutFile = Join-Path $PSScriptRoot 'build/ReplyDraft-dev.apk' }
$OutFile = $ExecutionContext.SessionState.Path.GetUnresolvedProviderPathFromPSPath($OutFile)
$platform = Join-Path $Sdk 'platforms/android-35/android.jar'
$tools = Join-Path $Sdk 'build-tools/35.0.1'
if (-not (Test-Path -LiteralPath $platform) -or -not (Test-Path -LiteralPath "$tools/aapt2.exe")) {
    throw 'Install Android SDK Platform 35 and Build Tools 35.0.1.'
}

function Invoke-BuildTool([string]$Program, [string[]]$Arguments) {
    & $Program @Arguments
    if ($LASTEXITCODE -ne 0) { throw "$Program exited with code $LASTEXITCODE." }
}

$alias = 'replydraft'
if ($ReleaseKeystore) {
    $keystore = (Resolve-Path -LiteralPath $ReleaseKeystore).ProviderPath
    if (-not $env:REPLYDRAFT_KEYSTORE_PASSWORD) {
        throw 'Set REPLYDRAFT_KEYSTORE_PASSWORD in the build process to sign a release.'
    }
    $password = 'env:REPLYDRAFT_KEYSTORE_PASSWORD'
} else {
    $keystoreDirectory = Join-Path $env:LOCALAPPDATA 'ReplyDraft'
    $keystore = Join-Path $keystoreDirectory 'dev.keystore'
    $password = 'pass:android'
    if (-not (Test-Path -LiteralPath $keystore)) {
        New-Item -ItemType Directory -Path $keystoreDirectory -Force | Out-Null
        Invoke-BuildTool 'keytool' @('-genkeypair', '-keystore', $keystore, '-storetype', 'PKCS12',
            '-storepass', 'android', '-alias', $alias, '-dname', 'CN=ReplyDraft Development',
            '-keyalg', 'RSA', '-keysize', '3072', '-validity', '10000')
    }
}

$temp = (Resolve-Path -LiteralPath $env:TEMP).ProviderPath
$stage = Join-Path $temp ('replydraft-build-' + [guid]::NewGuid().ToString('N'))
$generated = Join-Path $stage 'generated'
$classes = Join-Path $stage 'classes'
$dex = Join-Path $stage 'dex'

try {
    New-Item -ItemType Directory -Path $generated, $classes, $dex -Force | Out-Null
    $buildPlatform = Join-Path $stage 'android.jar'
    Copy-Item -LiteralPath $platform -Destination $buildPlatform
    $resources = Join-Path $stage 'resources.zip'
    $rawApk = Join-Path $stage 'unsigned.apk'
    $alignedApk = Join-Path $stage 'aligned.apk'
    $signedApk = Join-Path $stage 'signed.apk'

    Copy-Item -LiteralPath "$PSScriptRoot/res", "$PSScriptRoot/src", "$PSScriptRoot/AndroidManifest.xml" -Destination $stage -Recurse
    Invoke-BuildTool "$tools/aapt2.exe" @('compile', '--dir', "$stage\res", '-o', $resources)
    Invoke-BuildTool "$tools/aapt2.exe" @('link', '-o', $rawApk, '--manifest', "$stage\AndroidManifest.xml",
        '-I', $buildPlatform, '--java', $generated, $resources)
    $sources = Get-ChildItem -LiteralPath "$stage\src", $generated -Recurse -Filter '*.java' -File |
        ForEach-Object FullName
    Invoke-BuildTool 'javac' (@('--release', '8', '-encoding', 'UTF-8', '-classpath', $buildPlatform, '-d', $classes) + $sources)
    $compiled = Get-ChildItem -LiteralPath $classes -Recurse -Filter '*.class' -File | ForEach-Object FullName
    Invoke-BuildTool 'java' (@('-cp', "$tools/lib/d8.jar", 'com.android.tools.r8.D8', '--lib', $buildPlatform,
        '--min-api', '28', '--output', $dex) + $compiled)

    Add-Type -AssemblyName System.IO.Compression
    Add-Type -AssemblyName System.IO.Compression.FileSystem
    $zip = [IO.Compression.ZipFile]::Open($rawApk, [IO.Compression.ZipArchiveMode]::Update)
    try {
        [IO.Compression.ZipFileExtensions]::CreateEntryFromFile($zip, "$dex/classes.dex", 'classes.dex') | Out-Null
    } finally {
        $zip.Dispose()
    }
    Invoke-BuildTool "$tools/zipalign.exe" @('-f', '4', $rawApk, $alignedApk)
    Invoke-BuildTool 'java' @('-jar', "$tools/lib/apksigner.jar", 'sign', '--ks', $keystore, '--ks-key-alias',
        $alias, '--ks-pass', $password, '--v3-signing-enabled', 'true', '--v4-signing-enabled', 'false',
        '--out', $signedApk, $alignedApk)
    Invoke-BuildTool 'java' @('-jar', "$tools/lib/apksigner.jar", 'verify', '--verbose', $signedApk)
    New-Item -ItemType Directory -Path (Split-Path -Parent $OutFile) -Force | Out-Null
    Copy-Item -LiteralPath $signedApk -Destination $OutFile -Force
    Write-Output $OutFile
} finally {
    if (Test-Path -LiteralPath $stage) {
        $resolved = (Resolve-Path -LiteralPath $stage).ProviderPath
        if ((Split-Path -Parent $resolved) -eq $temp -and (Split-Path -Leaf $resolved) -match '^replydraft-build-[0-9a-f]{32}$') {
            Remove-Item -LiteralPath $resolved -Recurse -Force
        }
    }
}
