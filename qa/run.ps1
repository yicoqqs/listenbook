[CmdletBinding()]
param(
    [switch]$Baseline,
    [switch]$Quick,
    [string]$Jdk = $env:JAVA_HOME
)

$ErrorActionPreference = 'Stop'
$root = Split-Path -Parent $PSScriptRoot
$src = Join-Path $root 'app/src/main/java/com/voicetxt/reader'
if (-not $Jdk -and (Test-Path -LiteralPath (Join-Path $root '.tools/jdk17'))) {
    $Jdk = (Get-ChildItem -Directory -LiteralPath (Join-Path $root '.tools/jdk17') |
            Where-Object { Test-Path -LiteralPath (Join-Path $_.FullName 'bin/javac.exe') } |
            Select-Object -First 1).FullName
}
if (-not $Jdk) { throw 'Provide -Jdk with a JDK 17 installation.' }
$javac = Join-Path $Jdk 'bin/javac.exe'
$java = Join-Path $Jdk 'bin/java.exe'

$classes = 'SpeechSegmenter', 'SpeechStartupBuffer', 'SentenceLocator', 'ReadingFollowState',
           'ChapterProgress', 'ReadingMediaState', 'LanguageRules', 'TranslationText',
           'DlnaFileResume', 'DlnaPlaybackClock', 'DlnaHlsPolicy'
$baselineTests = 'SpeechSegmenterTest', 'SentenceLocatorTest', 'SpeechStartupPolicyTest',
                 'ReadingFollowStateTest', 'ChapterLanguageRulesTest', 'TranslationTextTest',
                 'TranslationScriptTest'
$probes = @('LongBookTest', 'DlnaStateTest')
if (-not $Baseline) {
    $classes += 'BookIO', 'SpeechRules', 'SleepPlan', 'PlaybackWindow', 'BookSearch', 'CastPcm',
                'ReadingProgress', 'DlnaPrebuffer', 'DlnaSpeech', 'DlnaYuv', 'DlnaReconnect'
    $probes += 'BookImportTest', 'ListeningTest', 'PlaybackWindowTest', 'BookSearchTest'
}
$sources = @($classes | ForEach-Object {Join-Path $src "$_.java"})
$sources += @($baselineTests | ForEach-Object {Join-Path $PSScriptRoot "baseline/$_.java"})
$sources += @($probes | ForEach-Object {Join-Path $PSScriptRoot "$_.java"})
if (-not $Baseline) {
    $sources += Join-Path $src 'PlaybackQueue.java'
    $sources += Join-Path $src 'DlnaHlsMedia.java'
    $sources += @(Get-ChildItem -LiteralPath (Join-Path $PSScriptRoot 'host') -Recurse -File -Filter '*.java' |
                  ForEach-Object { $_.FullName })
    $probes += 'QueueHostTest', 'DlnaHlsTest', 'DlnaPrebufferTest', 'DlnaYuvTest', 'DlnaReconnectTest'
}

$tmp = [System.IO.Path]::GetTempPath()
$session = Join-Path $tmp ('wats-jvm-' + [Guid]::NewGuid().ToString('N'))
New-Item -ItemType Directory -Path $session | Out-Null
$failures = @()
try {
    if (-not $Baseline) {
        $flows = Join-Path $PSScriptRoot 'flows'
        $generated = Join-Path $session 'FlowHost.java'
        & $javac '-encoding' 'UTF-8' '-d' $session (Join-Path $flows 'ExtractFlows.java')
        if ($LASTEXITCODE -ne 0) { throw 'Could not compile flow reader' }
        & $java '-cp' $session 'ExtractFlows' $src (Join-Path $flows 'FlowHost.java.in') $generated
        if ($LASTEXITCODE -ne 0) { throw 'Could not read production activity methods' }
        $sources += $generated
        $probes += 'FlowHost'
    }
    & $javac '-J-Dfile.encoding=UTF-8' '-encoding' 'UTF-8' '-d' $session @sources
    if ($LASTEXITCODE -ne 0) { throw "javac exit $LASTEXITCODE" }
    $options = @('-Xmx512m', '-Dfile.encoding=UTF-8', "-Djava.io.tmpdir=$session")
    if ($Quick) { $options += '-Dqa.quick=true' }
    $tests = $baselineTests + $probes
    foreach ($name in $tests) {
        Write-Output "[$name]"
        & $java @options '-cp' $session "com.voicetxt.reader.$name"
        if ($LASTEXITCODE -ne 0) { $failures += $name }
    }
    Write-Output ("Suites passed: {0}/{1}" -f ($tests.Count - $failures.Count), $tests.Count)
    if ($failures.Count -gt 0) { throw "Failed suites: $($failures -join ', ')" }
}
finally {
    $target = (Resolve-Path -LiteralPath $session).Path
    $parent = (Resolve-Path -LiteralPath $tmp).Path.TrimEnd('\', '/')
    if ((Split-Path -Parent $target) -eq $parent -and (Split-Path -Leaf $target) -match '^wats-jvm-[a-f0-9]{32}$') {
        Remove-Item -LiteralPath $target -Recurse -Force
    }
}
