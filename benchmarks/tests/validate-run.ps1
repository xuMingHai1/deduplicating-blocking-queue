param(
    [Parameter(Mandatory)] [string]$JavaExecutable,
    [Parameter(Mandatory)] [string]$ResultDirectory
)
$ErrorActionPreference = 'Stop'
$repo = Split-Path (Split-Path $PSScriptRoot -Parent) -Parent
if (Test-Path -LiteralPath $ResultDirectory) { throw 'ResultDirectory must be a new path.' }
$root = (New-Item -ItemType Directory -Path $ResultDirectory).FullName
$java = (Get-Command $JavaExecutable -ErrorAction Stop).Source
$javaBin = Split-Path $java -Parent
$sandbox = Join-Path $root 'isolated repo'
foreach ($directory in @('queue','examples','benchmarks/target','benchmarks/tools','classes')) {
    New-Item -ItemType Directory -Path (Join-Path $sandbox $directory) -Force | Out-Null
}
# No fixture ever replaces the project's actual target/benchmarks.jar.
Copy-Item -LiteralPath "$repo/benchmarks/run.ps1","$repo/benchmarks/compare.ps1" -Destination "$sandbox/benchmarks"
Copy-Item -LiteralPath "$repo/benchmarks/tools/Invoke-BoundedProcess.ps1","$repo/benchmarks/tools/Get-ComparisonProtocol.ps1" `
    -Destination "$sandbox/benchmarks/tools"
Set-Content -LiteralPath "$sandbox/pom.xml" -Value '<project><!-- synthetic fixture --></project>'
$classes = "$sandbox/classes"
& (Join-Path $javaBin 'javac') -d $classes (Join-Path $PSScriptRoot 'RunBudgetFixture.java')
if ($LASTEXITCODE -ne 0) { throw "Fixture compilation failed: $LASTEXITCODE" }
$jar = "$sandbox/benchmarks/target/benchmarks.jar"
& (Join-Path $javaBin 'jar') --create --file $jar --main-class RunBudgetFixture -C $classes .
if ($LASTEXITCODE -ne 0) { throw "Fixture packaging failed: $LASTEXITCODE" }
$realJar = "$repo/benchmarks/target/benchmarks.jar"
$realJarHash = if (Test-Path -LiteralPath $realJar) { (Get-FileHash -LiteralPath $realJar).Hash } else { $null }
$checks = [Collections.Generic.List[object]]::new()
function Check([string]$Name, [bool]$Condition, $Evidence) {
    if (!$Condition) { throw "FAIL: $Name" }
    $checks.Add([ordered]@{name=$Name;result='PASS';evidence=$Evidence})
    $checks | ConvertTo-Json -Depth 18 | Set-Content -LiteralPath "$root/validation.json"
    Write-Output "PASS: $Name"
}
function Invoke-Run([string]$Name, [string]$Mode, [int]$Seconds = 15, [switch]$ExpectFailure) {
    $env:QUEUE_RUN_FIXTURE_MODE = $Mode
    $directory = Join-Path $root $Name
    $caught = $null
    try {
        & "$sandbox/benchmarks/run.ps1" -JavaExecutable $java -Suite QueueTransferBenchmark -Smoke `
            -MaxDurationSeconds $Seconds -ResultDirectory $directory | Out-Null
    } catch { $caught = $_.Exception.Message }
    if ($ExpectFailure -and !$caught) { throw "Expected run failure: $Name" }
    if (!$ExpectFailure -and $caught) { throw $caught }
    [pscustomobject]@{directory=$directory;error=$caught;manifest=(Get-Content -LiteralPath "$directory/manifest.json" -Raw | ConvertFrom-Json)}
}
function Assert-FailedBindingRejected($Run) {
    $comparison = $Run.directory + '-comparison'
    $caught = $null
    try {
        & "$sandbox/benchmarks/compare.ps1" -BaselineJar $jar -CandidateJar $jar `
            -BaselineManifest "$($Run.directory)/manifest.json" -CandidateManifest "$($Run.directory)/manifest.json" `
            -JavaExecutable $java -Study Control -Smoke -ResultDirectory $comparison | Out-Null
    } catch { $caught = $_.Exception.Message }
    if ($caught -notmatch 'does not match a successful run.ps1 manifest' -or (Test-Path -LiteralPath $comparison)) {
        throw "Failed binding was not rejected before output creation: $($Run.directory): $caught"
    }
}
function Read-OwnedPids([string]$Path) {
    $ids = @(Get-Content -LiteralPath $Path)
    if ($ids.Count -ne 2) { throw "Missing fixture PID evidence: $Path" }
    return $ids
}
function Stop-OwnedFixture([string]$Path) {
    if (Test-Path -LiteralPath $Path) {
        foreach ($ownedId in (Read-OwnedPids $Path)) {
            $owned = Get-Process -Id ([int]$ownedId) -ErrorAction SilentlyContinue
            if ($owned -and !$owned.HasExited) {
                $owned.Kill($true)
                if (!$owned.WaitForExit(5000)) { throw "Owned fixture did not exit: $ownedId" }
            }
        }
    }
}
$oldMode = $env:QUEUE_RUN_FIXTURE_MODE
$oldPids = $env:QUEUE_RUN_FIXTURE_PIDS
$oldJavaOptions = $env:JAVA_TOOL_OPTIONS
try {
    $success = Invoke-Run 'success path [brackets] & literal $value' 'success'
    $m = $success.manifest
    $outputHashesMatch = $true
    foreach ($output in $m.outputs) {
        if ((Get-FileHash -LiteralPath $output.Path).Hash -ne $output.Hash) { $outputHashesMatch = $false }
    }
    $argsReceived = @(Get-Content -LiteralPath "$($success.directory)/received-arguments.txt")
    Check 'successful run retains arguments, logs and output hashes' ($m.status -eq 'complete' -and $m.exitCode -eq 0 -and
        $m.stopReason -eq 'completed' -and $m.process.ExitCode -eq 0 -and $m.process.OutputComplete -and
        $m.versionProcess.ExitCode -eq 0 -and $m.maxDurationSeconds -eq 15 -and $m.cleanupReserveSeconds -eq 5 -and
        $m.kind -eq 'smoke-not-performance-evidence' -and $outputHashesMatch -and $m.outputs.Count -ge 7 -and
        $argsReceived -contains "$($success.directory)/results.json".Replace('/',[IO.Path]::DirectorySeparatorChar) -and
        (Get-Content -LiteralPath "$($success.directory)/launcher.log" -Tail 1) -eq 'stdout-4095' -and
        (Get-Content -LiteralPath "$($success.directory)/launcher-stderr.log" -Tail 1) -eq 'stderr-4095') $m

    $manifestHash = (Get-FileHash -LiteralPath "$($success.directory)/manifest.json").Hash
    $caught = $null
    try { Invoke-Run 'success path [brackets] & literal $value' 'exit' | Out-Null } catch { $caught = $_.Exception.Message }
    Check 'existing result directory remains untouched' ($caught -match 'ResultDirectory must be a new path' -and
        (Get-FileHash -LiteralPath "$($success.directory)/manifest.json").Hash -eq $manifestHash) $caught

    $failed = Invoke-Run 'native failure' 'exit' -ExpectFailure
    Check 'native nonzero exit is retained and cannot bind' ($failed.manifest.status -eq 'failed' -and
        $failed.manifest.exitCode -eq 23 -and $failed.manifest.process.ExitCode -eq 23) $failed.manifest
    Assert-FailedBindingRejected $failed

    foreach ($mode in @('missing','malformed','empty','null','no-benchmark')) {
        $failed = Invoke-Run "$mode results" $mode -ExpectFailure
        Assert-FailedBindingRejected $failed
        Check "$mode results cannot create a successful binding" ($failed.manifest.status -eq 'failed' -and
            $null -eq $failed.manifest.exitCode -and $failed.manifest.process.ExitCode -eq 0 -and
            $failed.manifest.error -and $failed.manifest.outputs.Count -ge 6) $failed.manifest
    }

    # This separate process is also test-owned, but must survive run.ps1's cleanup.
    $sentinelInfo = [Diagnostics.ProcessStartInfo]::new($java)
    $sentinelInfo.UseShellExecute = $false
    $sentinelInfo.CreateNoWindow = $true
    foreach ($argument in @('-cp',$classes,'RunBudgetFixture','sleep')) { $sentinelInfo.ArgumentList.Add($argument) }
    $sentinel = [Diagnostics.Process]::Start($sentinelInfo)
    $env:QUEUE_RUN_FIXTURE_PIDS = "$root/tree-pids.txt"
    try {
        $failed = Invoke-Run 'tree timeout' 'tree' 9 -ExpectFailure
        $ids = Read-OwnedPids $env:QUEUE_RUN_FIXTURE_PIDS
        $allExited = @($ids | Where-Object { Get-Process -Id ([int]$_) -ErrorAction SilentlyContinue }).Count -eq 0
        Assert-FailedBindingRejected $failed
        Check 'timeout stops the owned tree and preserves an unrelated process' ($failed.manifest.status -eq 'failed' -and
            $failed.manifest.process.TimedOut -and $failed.manifest.process.ProcessTreeTerminationRequested -and
            $failed.manifest.process.CleanupSucceeded -and $allExited -and !$sentinel.HasExited -and
            $failed.manifest.elapsedMilliseconds -lt 9000) @{run=$failed.manifest;pids=$ids;sentinelPid=$sentinel.Id}
    } finally {
        Stop-OwnedFixture $env:QUEUE_RUN_FIXTURE_PIDS
        if (!$sentinel.HasExited) { $sentinel.Kill($true); $null = $sentinel.WaitForExit(5000) }
        $sentinel.Dispose()
    }

    # A zero-exit parent can leave a child holding its output pipe. A timeout must
    # not leave exitCode=0 at the manifest top level where compare.ps1 reads it.
    $env:QUEUE_RUN_FIXTURE_PIDS = "$root/orphan-pids.txt"
    try {
        $failed = Invoke-Run 'zero exit output timeout' 'orphan' 8 -ExpectFailure
        $ids = Read-OwnedPids $env:QUEUE_RUN_FIXTURE_PIDS
        Assert-FailedBindingRejected $failed
        Check 'zero native exit with unfinished output cannot bind' ($failed.manifest.status -eq 'failed' -and
            $null -eq $failed.manifest.exitCode -and $failed.manifest.process.ExitCode -eq 0 -and
            $failed.manifest.process.StopReason -eq 'output-timeout' -and
            !$failed.manifest.process.CleanupSucceeded -and !$failed.manifest.process.OutputComplete) @{run=$failed.manifest;pids=$ids}
    } finally { Stop-OwnedFixture $env:QUEUE_RUN_FIXTURE_PIDS }

    $env:JAVA_TOOL_OPTIONS = '-XX:QueueRunInvalidOption'
    $failed = Invoke-Run 'failed version' 'success' -ExpectFailure
    Assert-FailedBindingRejected $failed
    Check 'failed Java version probe prevents benchmark launch' ($failed.manifest.status -eq 'failed' -and
        $failed.manifest.stopReason -eq 'java-version-failed' -and $failed.manifest.versionProcess.ExitCode -ne 0 -and
        !$failed.manifest.process -and !(Test-Path -LiteralPath "$($failed.directory)/launcher.log")) $failed.manifest
    $env:JAVA_TOOL_OPTIONS = $oldJavaOptions

    foreach ($seconds in @(5,1201)) {
        $directory = "$root/invalid-budget-$seconds"
        $caught = $false
        try {
            & "$sandbox/benchmarks/run.ps1" -JavaExecutable $java -Smoke -MaxDurationSeconds $seconds -ResultDirectory $directory | Out-Null
        } catch { $caught = $_.FullyQualifiedErrorId -match 'ParameterArgumentValidationError' }
        Check "budget $seconds is rejected before output creation" ($caught -and !(Test-Path -LiteralPath $directory)) $seconds
    }
    if ($realJarHash) {
        Check 'real benchmark JAR remains unchanged' ((Get-FileHash -LiteralPath $realJar).Hash -eq $realJarHash) $realJarHash
    }
} finally {
    $env:QUEUE_RUN_FIXTURE_MODE = $oldMode
    $env:QUEUE_RUN_FIXTURE_PIDS = $oldPids
    $env:JAVA_TOOL_OPTIONS = $oldJavaOptions
}
