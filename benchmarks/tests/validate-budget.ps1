param(
    [Parameter(Mandatory)] [string]$JavaExecutable,
    [Parameter(Mandatory)] [string]$ResultDirectory
)
$ErrorActionPreference = 'Stop'
$repo = Split-Path (Split-Path $PSScriptRoot -Parent) -Parent
. (Join-Path $repo 'benchmarks/tools/Invoke-BoundedProcess.ps1')
if (Test-Path -LiteralPath $ResultDirectory) { throw 'ResultDirectory must be a new path.' }
$root = (New-Item -ItemType Directory -Path $ResultDirectory).FullName
$java = (Get-Command $JavaExecutable -ErrorAction Stop).Source
$javaBin = Split-Path $java -Parent
$classes = (New-Item -ItemType Directory -Path "$root/classes").FullName
& (Join-Path $javaBin 'javac') -d $classes (Join-Path $PSScriptRoot 'BoundedProcessFixture.java')
if ($LASTEXITCODE -ne 0) { throw "Fixture compilation failed: $LASTEXITCODE" }
$checks = [Collections.Generic.List[object]]::new()
function Check([string]$Name, [bool]$Condition, $Evidence) {
    if (!$Condition) { throw "FAIL: $Name" }
    $checks.Add([ordered]@{name=$Name;result='PASS';evidence=$Evidence})
    Write-Output "PASS: $Name"
}
function Invoke-Fixture([string]$Name, [string[]]$FixtureArguments, [int]$Seconds = 10,
        [Diagnostics.Stopwatch]$Clock = [Diagnostics.Stopwatch]::StartNew()) {
    Invoke-BoundedProcess -FilePath $java -ArgumentList (@('-cp',$classes,'BoundedProcessFixture') + $FixtureArguments) `
        -StandardOutputPath "$root/$Name.stdout.log" -StandardErrorPath "$root/$Name.stderr.log" `
        -BudgetClock $Clock -TimeoutSeconds $Seconds
}
function Assert-PidsExited([string]$Path) {
    $ids = @(Get-Content -LiteralPath $Path)
    if ($ids.Count -ne 2) { throw 'Missing parent/child PID evidence.' }
    foreach ($ownedId in $ids) {
        $alive = Get-Process -Id ([int]$ownedId) -ErrorAction SilentlyContinue
        if ($alive -and !$alive.HasExited) { throw "Owned fixture process still alive: $ownedId" }
    }
    return $ids
}
$echo = Invoke-Fixture 'echo' @('echo','a path with spaces & literal $value')
Check 'normal exit and simultaneous output draining' ($echo.ExitCode -eq 0 -and $echo.OutputComplete -and
    $echo.StopReason -eq 'exited' -and (Get-Content "$root/echo.stdout.log" -First 1) -eq 'a path with spaces & literal $value' -and
    (Get-Content "$root/echo.stderr.log" -Tail 1) -eq 'stderr-4095') $echo
$failure = Invoke-Fixture 'nonzero' @('exit')
Check 'nonzero native exit retained' ($failure.ExitCode -eq 23 -and $failure.StopReason -eq 'exited') $failure
$originalOutputHash = (Get-FileHash -LiteralPath "$root/echo.stdout.log").Hash
$overwrite = Invoke-Fixture 'echo' @('exit')
Check 'existing process output is preserved' (!$overwrite.ProcessId -and $overwrite.StopReason -eq 'process-start-error' -and
    (Get-FileHash -LiteralPath "$root/echo.stdout.log").Hash -eq $originalOutputHash) $overwrite
$missing = Invoke-BoundedProcess -FilePath "$root/no-such-executable" -ArgumentList @() `
    -StandardOutputPath "$root/missing.stdout.log" -StandardErrorPath "$root/missing.stderr.log" `
    -BudgetClock ([Diagnostics.Stopwatch]::StartNew()) -TimeoutSeconds 3
Check 'process launch failure returns diagnostic evidence' (!$missing.ProcessId -and $missing.StopReason -eq 'process-start-error' -and
    $null -eq $missing.ExitCode -and $missing.Error) $missing
$expiredClock = [Diagnostics.Stopwatch]::StartNew()
Start-Sleep -Milliseconds 1100
$expired = Invoke-Fixture 'expired' @('sleep') 1 $expiredClock
Check 'expired shared budget does not launch a process' ($expired.TimedOut -and !$expired.ProcessId) $expired

# An unrelated process created by this test must survive cleanup of the tested tree.
$sentinelInfo = [Diagnostics.ProcessStartInfo]::new($java)
$sentinelInfo.UseShellExecute = $false
$sentinelInfo.CreateNoWindow = $true
foreach ($arg in @('-cp',$classes,'BoundedProcessFixture','sleep')) { $sentinelInfo.ArgumentList.Add($arg) }
$sentinel = [Diagnostics.Process]::Start($sentinelInfo)
try {
    $tree = Invoke-Fixture 'tree' @('tree',"$root/tree-pids.txt") 3
    $treeIds = Assert-PidsExited "$root/tree-pids.txt"
    Check 'timeout terminates owned parent and child only' ($tree.TimedOut -and $tree.CleanupSucceeded -and
        $tree.OutputComplete -and !$sentinel.HasExited -and $tree.ElapsedMilliseconds -lt 8000) @{process=$tree;pids=$treeIds;sentinelPid=$sentinel.Id}
} finally {
    if (!$sentinel.HasExited) { $sentinel.Kill($true); $null = $sentinel.WaitForExit(5000) }
    $sentinel.Dispose()
}
$sharedClock = [Diagnostics.Stopwatch]::StartNew()
$first = Invoke-Fixture 'shared-first' @('brief') 3 $sharedClock
$second = Invoke-Fixture 'shared-second' @('sleep') 3 $sharedClock
Check 'successive invocations share one deadline' ($first.ExitCode -eq 0 -and $second.TimedOut -and
    $sharedClock.ElapsedMilliseconds -lt 8000) @{first=$first;second=$second;totalMilliseconds=$sharedClock.ElapsedMilliseconds}

# A synthetic sleeping JAR exercises compare.ps1 failure bookkeeping, not JMH performance.
$jar = "$root/fault-fixture.jar"
& (Join-Path $javaBin 'jar') --create --file $jar --main-class BoundedProcessFixture -C $classes .
if ($LASTEXITCODE -ne 0) { throw "Fixture packaging failed: $LASTEXITCODE" }
$binding = "$root/fault-binding.json"
@{exitCode=0;jar=@{Hash=(Get-FileHash -LiteralPath $jar).Hash};kind='test-fixture-not-performance-evidence'} |
    ConvertTo-Json -Depth 4 | Set-Content -LiteralPath $binding
$comparison = "$root/timed-out-comparison"
$oldMode = $env:QUEUE_BUDGET_FIXTURE_MODE
$oldPids = $env:QUEUE_BUDGET_FIXTURE_PIDS
try {
    $env:QUEUE_BUDGET_FIXTURE_MODE = 'tree'
    $env:QUEUE_BUDGET_FIXTURE_PIDS = "$root/comparison-pids.txt"
    $caught = $false
    try {
        & "$repo/benchmarks/compare.ps1" -BaselineJar $jar -BaselineManifest $binding `
            -CandidateJar $jar -CandidateManifest $binding -JavaExecutable $java -Study Control -Smoke `
            -MaxDurationSeconds 10 -ResultDirectory $comparison
    } catch {
        if ($_.Exception.Message -notmatch 'JMH stopped:') { throw }
        $caught = $true
    }
    $m = Get-Content -LiteralPath "$comparison/comparison.json" -Raw | ConvertFrom-Json
    $r = Get-Content -LiteralPath "$comparison/Transfer-8-1-0-baselineA/manifest.json" -Raw | ConvertFrom-Json
    $comparisonIds = Assert-PidsExited "$root/comparison-pids.txt"
    Check 'comparison timeout recorded and later forks skipped' ($caught -and $m.status -eq 'failed' -and
        $m.completedRuns -eq 0 -and $r.status -eq 'failed' -and $r.process.TimedOut -and
        $r.process.CleanupSucceeded -and $m.elapsedMilliseconds -lt 10000 -and
        !(Test-Path -LiteralPath "$comparison/Transfer-8-1-1-candidate")) @{study=$m;run=$r;pids=$comparisonIds}
    $rejected = $false
    try { & "$repo/benchmarks/summarize-comparison.ps1" -ResultDirectory $comparison } catch {
        if ($_.Exception.Message -notmatch 'incomplete or failed') { throw }
        $rejected = $true
    }
    Check 'timed-out comparison cannot produce a summary' ($rejected -and !(Test-Path "$comparison/summary.json")) $m.stopReason
} finally {
    $env:QUEUE_BUDGET_FIXTURE_MODE = $oldMode
    $env:QUEUE_BUDGET_FIXTURE_PIDS = $oldPids
}
$oldJavaOptions = $env:JAVA_TOOL_OPTIONS
try {
    $env:JAVA_TOOL_OPTIONS = '-XX:QueueBudgetInvalidOption'
    $versionComparison = "$root/failed-version-comparison"
    $caught = $false
    try {
        & "$repo/benchmarks/compare.ps1" -BaselineJar $jar -BaselineManifest $binding `
            -CandidateJar $jar -CandidateManifest $binding -JavaExecutable $java -Study Control -Smoke `
            -MaxDurationSeconds 10 -ResultDirectory $versionComparison
    } catch {
        if ($_.Exception.Message -notmatch 'Java version probe failed:') { throw }
        $caught = $true
    }
    $m = Get-Content -LiteralPath "$versionComparison/comparison.json" -Raw | ConvertFrom-Json
    Check 'failed Java version probe is recorded before any fork' ($caught -and $m.status -eq 'failed' -and
        $m.stopReason -eq 'java-version-failed' -and $m.versionProcess.ExitCode -ne 0 -and $m.completedRuns -eq 0 -and
        !(Test-Path -LiteralPath "$versionComparison/Transfer-8-1-0-baselineA")) $m
} finally {
    $env:JAVA_TOOL_OPTIONS = $oldJavaOptions
}
$checks | ConvertTo-Json -Depth 16 | Set-Content -LiteralPath "$root/validation.json"
