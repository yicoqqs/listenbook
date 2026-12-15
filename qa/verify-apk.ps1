[CmdletBinding()]
param(
    [Parameter(Mandatory = $true)][string]$Apk,
    [Parameter(Mandatory = $true)][string]$Previous,
    [string]$Sdk = $env:ANDROID_HOME,
    [string]$Jdk = $env:JAVA_HOME
)

$ErrorActionPreference = 'Stop'
$root = Split-Path -Parent $PSScriptRoot
if (-not $Sdk -or -not $Jdk) { throw 'Set ANDROID_HOME and JAVA_HOME, or specify -Sdk and -Jdk.' }
$build = Join-Path $Sdk 'build-tools/35.0.0'
$java = Join-Path $Jdk 'bin/java.exe'

function Read-ReleaseIdentity([string]$Path) {
    $file = (Resolve-Path -LiteralPath $Path).Path
    $cert = & $java '-Dfile.encoding=UTF-8' -jar (Join-Path $build 'lib/apksigner.jar') verify --print-certs $file
    if ($LASTEXITCODE -ne 0) { throw 'Invalid APK signature' }
    $signers = @($cert | Where-Object {$_ -match '^Signer #\d+ certificate SHA-256 digest: '})
    if ($signers.Count -ne 1 -or $signers[0] -notmatch '([0-9a-f]{64})$') { throw 'Expected one signing certificate' }
    $digest = $Matches[1]
    $info = & (Join-Path $build 'aapt2.exe') dump badging $file
    if ($LASTEXITCODE -ne 0 -or $info[0] -notmatch "^package: name='com\.voicetxt\.reader' versionCode='(\d+)' versionName='([^']+)'") {
        throw "Unrecognized APK or package: $file"
    }
    $code = [int]$Matches[1]
    $name = $Matches[2]
    if ($info -match '^application-debuggable') { throw 'Debug flag is enabled' }
    $labels = @($info | Where-Object {$_ -match '^application-label'})
    if ($labels.Count -lt 1 -or ($labels -notmatch ":'我爱听书'$")) { throw 'Missing or inconsistent app name' }
    if (-not ($info -match "^launchable-activity: name='com\.voicetxt\.reader\.ShelfActivity'")) {
        throw 'Launcher missing'
    }
    if (-not ($info -match "^native-code: 'arm64-v8a'$")) { throw 'Unexpected ABI list' }
    if (-not ($info -match "^minSdkVersion:'26'$")) { throw 'Android 8 compatibility changed' }
    & (Join-Path $build 'zipalign.exe') -c -P 16 4 $file
    if ($LASTEXITCODE -ne 0) { throw 'APK alignment failed' }
    $archive = [System.IO.Compression.ZipFile]::OpenRead($file)
    try {
        foreach ($lib in (Get-ChildItem -LiteralPath (Join-Path $root 'app/src/main/jniLibs/arm64-v8a') -Filter '*.so')) {
            $entry = $archive.GetEntry('lib/arm64-v8a/' + $lib.Name)
            if ($null -eq $entry -or $entry.Length -le 0) { throw "Missing runtime library $($lib.Name)" }
        }
    }
    finally { $archive.Dispose() }
    return [pscustomobject]@{Version=$name;Code=$code;Signature=$digest;Labels=$labels.Count;Path=$file}
}

$base = Read-ReleaseIdentity $Previous
$current = Read-ReleaseIdentity $Apk
if ($current.Signature -ne $base.Signature) { throw 'Signing certificate changed' }
if ($current.Code -le $base.Code) { throw 'Release versionCode must increase' }
$gradle = Get-Content -Raw -LiteralPath (Join-Path $root 'app/build.gradle')
if (-not $gradle.Contains("versionCode $($current.Code);") -or -not $gradle.Contains("versionName '$($current.Version)'")) {
    throw 'Build and APK version mismatch'
}
Write-Output "PASS: com.voicetxt.reader $($base.Version) -> $($current.Version), code $($current.Code), unchanged release signing certificate"
Write-Output "PASS: $($current.Labels) app labels, launcher, no debuggable flag, arm64 runtime libraries, APK 16 KiB ZIP alignment"
Write-Output ("SHA256 " + (Get-FileHash -LiteralPath $current.Path -Algorithm SHA256).Hash.ToLowerInvariant())
