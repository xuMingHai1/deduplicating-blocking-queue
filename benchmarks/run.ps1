param(
    [string]$JavaExecutable = 'java',
    [ValidateSet('Queue(Pool|Transfer)Benchmark','QueuePoolBenchmark','QueueTransferBenchmark','QueueCollisionDrainBenchmark')]
    [string]$Suite = 'Queue(Pool|Transfer)Benchmark',
    [string]$ResultDirectory,
    [switch]$Smoke,
    [ValidateSet(1,8,32)]
    [int[]]$Producers = @(1,8,32),
    [ValidateSet(1,8)]
    [int[]]$Workers = @(1,8),
    [switch]$Diagnostic,
    [switch]$FlightRecording,
    [string]$RecordingConfiguration = 'profile',
    [ValidateRange(6,1200)]
    [int]$MaxDurationSeconds = 1200
)
$ErrorActionPreference = 'Stop'
$budgetClock = [Diagnostics.Stopwatch]::StartNew()
# Share the deadline with the version probe and reserve five seconds for cleanup.
$executionBudgetSeconds = $MaxDurationSeconds - 5
. (Join-Path $PSScriptRoot 'tools/Invoke-BoundedProcess.ps1')
$repo = Split-Path $PSScriptRoot -Parent
$jar = Join-Path $PSScriptRoot 'target/benchmarks.jar'
if (!(Test-Path -LiteralPath $jar)) { throw 'Run mvn -B -ntp verify first.' }
if (!$ResultDirectory) {
    $ResultDirectory = Join-Path $repo ('benchmark-runs/' + [DateTime]::UtcNow.ToString('yyyyMMdd-HHmmss-fff'))
}
if (Test-Path -LiteralPath $ResultDirectory) { throw 'ResultDirectory must be a new path.' }
New-Item -ItemType Directory -Path $ResultDirectory | Out-Null
$ResultDirectory = (Resolve-Path -LiteralPath $ResultDirectory).Path
$tmp = Join-Path $ResultDirectory 'tmp'
New-Item -ItemType Directory -Path $tmp | Out-Null
$java = (Get-Command $JavaExecutable -ErrorAction Stop).Source
$drainDiagnostic = $Suite -eq 'QueueCollisionDrainBenchmark'
if ($drainDiagnostic) {
    $filter = $Suite + '.drain$'
    # Invocation fixtures are excluded from drain timing, but not GC accounting.
    # Do not report their allocations as allocations of the isolated drain.
    $workloadArguments = @()
} else {
    $filter = $Suite + '.producers(' + ($Producers -join '|') + ')$'
    if ($Smoke) { $filter = $Suite + '.producers1$'; $Workers = @(1) }
    $workloadArguments = @('-p', 'tokens=0', '-p', ('workers=' + ($Workers -join ',')), '-prof', 'gc')
}
$jmhArguments = @("-Djava.io.tmpdir=$tmp", '-jar', $jar, $filter) + $workloadArguments + @(
    '-foe', 'true', '-rf', 'json',
    '-rff', (Join-Path $ResultDirectory 'results.json'), '-o', (Join-Path $ResultDirectory 'jmh.log'))
if ($Diagnostic -and !$Smoke) {
    $jmhArguments += @('-wi', '2', '-i', '3', '-f', '1')
}
if ($FlightRecording) {
    $jmhArguments += @('-prof', ('jfr:dir=' + (Join-Path $ResultDirectory 'jfr') +
        ';stackDepth=128;configName=' + $RecordingConfiguration))
    # JMH's JFR profiler uses the same profile.jfr path for every fork of a case.
    # A single diagnostic fork preserves the recording instead of overwriting it.
    if (!$Diagnostic -and !$Smoke) { $jmhArguments += @('-f', '1') }
}
if ($Smoke) {
    $jmhArguments += @('-wi', '0', '-i', '1', '-r', '200ms', '-f', '1')
}
$head = & git -C $repo rev-parse HEAD 2>$null
$gitAvailable = $LASTEXITCODE -eq 0
$dirty = if ($gitAvailable) { @(& git -C $repo status --porcelain) } else { @('not a Git checkout') }
if ($gitAvailable -and $LASTEXITCODE -ne 0) { throw 'Cannot record Git status.' }
$sources = @(Get-ChildItem (Join-Path $repo 'queue'),(Join-Path $repo 'examples'),(Join-Path $repo 'benchmarks') -Recurse -File |
    Where-Object { $_.Extension -in '.java','.xml','.ps1' -and $_.FullName -notmatch '[\\/]target[\\/]' })
$sources += Get-Item (Join-Path $repo 'pom.xml')
$metadata = [ordered]@{
    kind = $(if ($Smoke) { 'smoke-not-performance-evidence' }
        elseif ($Diagnostic -or $FlightRecording -or $drainDiagnostic) { 'diagnostic-not-acceptance-evidence' }
        else { 'measurement' })
    startedUtc = [DateTime]::UtcNow.ToString('o')
    gitHead = $head
    gitStatus = $dirty
    java = $java
    javaVersion = $null
    os = [Environment]::OSVersion.ToString()
    processors = [Environment]::ProcessorCount
    arguments = $jmhArguments
    jar = (Get-FileHash -LiteralPath $jar | Select-Object Path,Hash)
    sources = @($sources | Get-FileHash | Select-Object Path,Hash)
    status = 'running'
    exitCode = $null
    stopReason = $null
    maxDurationSeconds = $MaxDurationSeconds
    cleanupReserveSeconds = 5
    runnerSha256 = (Get-FileHash -LiteralPath $PSCommandPath).Hash
    processRunnerSha256 = (Get-FileHash -LiteralPath (Join-Path $PSScriptRoot 'tools/Invoke-BoundedProcess.ps1')).Hash
}
$manifest = Join-Path $ResultDirectory 'manifest.json'
$metadata | ConvertTo-Json -Depth 8 | Set-Content -LiteralPath $manifest -Encoding utf8
try {
    $version = Invoke-BoundedProcess -FilePath $java -ArgumentList @('-version') `
        -StandardOutputPath "$ResultDirectory/java-version.log" -StandardErrorPath "$ResultDirectory/java-version-stderr.log" `
        -BudgetClock $budgetClock -TimeoutSeconds $executionBudgetSeconds
    $metadata.versionProcess = $version
    if ($version.StopReason -ne 'exited' -or $version.ExitCode -ne 0) {
        $metadata.stopReason = if ($version.StopReason -eq 'exited') {'java-version-failed'} else {$version.StopReason}
        throw "Java version probe failed: $($metadata.stopReason)"
    }
    $metadata.javaVersion = ((Get-Content -LiteralPath "$ResultDirectory/java-version.log","$ResultDirectory/java-version-stderr.log" -Raw) -join '').Trim()
    if ((Get-FileHash -LiteralPath $jar).Hash -ne $metadata.jar.Hash) { throw 'JAR changed before execution.' }
    $execution = Invoke-BoundedProcess -FilePath $java -ArgumentList $jmhArguments `
        -StandardOutputPath "$ResultDirectory/launcher.log" -StandardErrorPath "$ResultDirectory/launcher-stderr.log" `
        -BudgetClock $budgetClock -TimeoutSeconds $executionBudgetSeconds
    $metadata.process = $execution
    # A native zero is not success when output collection or validation failed.
    # compare.ps1 also accepts older manifests using only this top-level field.
    if ($null -ne $execution.ExitCode -and $execution.ExitCode -ne 0) { $metadata.exitCode = $execution.ExitCode }
    if ($execution.StopReason -ne 'exited') {
        $metadata.stopReason = $execution.StopReason
        throw "JMH stopped: $($execution.StopReason). Inspect launcher logs."
    }
    if ($execution.ExitCode -ne 0) {
        $metadata.stopReason = 'jmh-failed'
        throw 'JMH failed. Inspect jmh.log and launcher logs.'
    }
    $results = @(Get-Content -LiteralPath "$ResultDirectory/results.json" -Raw | ConvertFrom-Json)
    if ($results.Count -eq 0 -or @($results | Where-Object { !$_.benchmark }).Count -ne 0) {
        throw 'Missing or invalid JMH results.'
    }
    if ((Get-FileHash -LiteralPath $jar).Hash -ne $metadata.jar.Hash) { throw 'JAR changed during execution.' }
    if ($budgetClock.ElapsedMilliseconds -ge $executionBudgetSeconds * 1000L) {
        $metadata.stopReason = 'budget-exhausted-after-run'
        throw 'Run budget exhausted before completion.'
    }
    $metadata.status = 'complete'
    $metadata.stopReason = 'completed'
    $metadata.exitCode = 0
} catch {
    $metadata.status = 'failed'
    if (!$metadata.stopReason) { $metadata.stopReason = 'error' }
    $metadata.error = $_.Exception.Message
    throw
} finally {
    if ($metadata.status -ne 'complete') { $metadata.status = 'failed' }
    $metadata.completedUtc = [DateTime]::UtcNow.ToString('o')
    $metadata.outputs = @(Get-ChildItem -LiteralPath $ResultDirectory -File -Recurse |
        Where-Object FullName -ne $manifest | Get-FileHash | Select-Object Path,Hash)
    $metadata.elapsedMilliseconds = $budgetClock.ElapsedMilliseconds
    $metadata | ConvertTo-Json -Depth 8 | Set-Content -LiteralPath $manifest -Encoding utf8
}
Write-Output ('Results: ' + $ResultDirectory)
