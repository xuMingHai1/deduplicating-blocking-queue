param(
    [Parameter(Mandatory)][string]$BenchmarkJar,
    [Parameter(Mandatory)][string]$RuntimeJar,
    [Parameter(Mandatory)][string]$JavaExecutable,
    [Parameter(Mandatory)][string]$ResultDirectory,
    [ValidateRange(10,1200)][int]$MaxDurationSeconds = 1200,
    [switch]$Smoke
)
$ErrorActionPreference = 'Stop'
. (Join-Path $PSScriptRoot '../tools/Invoke-BoundedProcess.ps1')
if (Test-Path -LiteralPath $ResultDirectory) { throw 'ResultDirectory must be new.' }
New-Item -ItemType Directory -Path $ResultDirectory | Out-Null
$root = (Resolve-Path -LiteralPath $ResultDirectory).Path
$artifacts = Join-Path $root 'artifacts'
New-Item -ItemType Directory -Path $artifacts | Out-Null
$bindings = @()
foreach ($spec in @(@('comparison.jar',$BenchmarkJar), @('runtime.jar',$RuntimeJar))) {
    $source = (Resolve-Path -LiteralPath $spec[1]).Path
    $destination = Join-Path $artifacts $spec[0]
    $hash = (Get-FileHash -LiteralPath $source).Hash
    Copy-Item -LiteralPath $source -Destination $destination
    if ((Get-FileHash -LiteralPath $destination).Hash -ne $hash) { throw 'Input changed during copy.' }
    $bindings += [ordered]@{ source=$source; path=$destination; sha256=$hash }
}
$classPath = ($bindings.path -join [IO.Path]::PathSeparator)
$java = (Get-Command $JavaExecutable).Source
$benchmark = 'io.github.xuminghai1.concurrent.MapQueueComparisonBenchmark'
$cells = @()
foreach ($producers in @(1,8,32)) {
    foreach ($workers in @(1,8)) {
        if (!$Smoke -or ($producers -eq 32 -and $workers -eq 8)) {
            $cells += [ordered]@{ method='transfer'; producers=$producers; workers=$workers }
        }
    }
}
$cells += [ordered]@{ method='roundTrip'; producers=1; workers=0 }
$cells += [ordered]@{ method='duplicateHit'; producers=1; workers=0 }
$repetitions = if ($Smoke) { 1 } else { 2 }
$warmups = if ($Smoke) { 0 } else { 3 }
$measurements = if ($Smoke) { 1 } else { 5 }
$measurementTime = if ($Smoke) { '100ms' } else { '1s' }
$runs = [Collections.Generic.List[object]]::new()
$metadata = [ordered]@{
    kind = $(if ($Smoke) { 'SMOKE-NOT-PERFORMANCE' } else { 'DIAGNOSTIC-NOT-ACCEPTANCE' })
    status='running'; startedUtc=[DateTime]::UtcNow.ToString('o'); java=$java
    os=[Environment]::OSVersion.ToString(); logicalProcessors=[Environment]::ProcessorCount
    processorIdentifier=$env:PROCESSOR_IDENTIFIER
    cells=$cells; repetitions=$repetitions; warmups=$warmups; measurements=$measurements
    measurementTime=$measurementTime; maxDurationSeconds=$MaxDurationSeconds
    expectedRuns=$(if ($Smoke) { 11 } else { 62 }); completedRuns=0; inputs=$bindings
    runnerSha256=(Get-FileHash -LiteralPath $PSCommandPath).Hash
    boundedRunnerSha256=(Get-FileHash -LiteralPath (Join-Path $PSScriptRoot '../tools/Invoke-BoundedProcess.ps1')).Hash
    runs=$runs
}
$manifest = Join-Path $root 'comparison.json'
$metadata | ConvertTo-Json -Depth 12 | Set-Content -LiteralPath $manifest -Encoding utf8
$budgetClock = [Diagnostics.Stopwatch]::StartNew()
try {
    $version = Invoke-BoundedProcess -FilePath $java -ArgumentList @('-version') `
        -StandardOutputPath "$root/java-version.log" -StandardErrorPath "$root/java-version-stderr.log" `
        -BudgetClock $budgetClock -TimeoutSeconds ($MaxDurationSeconds - 5)
    $metadata.versionProcess = $version
    if ($version.StopReason -ne 'exited' -or $version.ExitCode -ne 0) { throw 'Java probe failed.' }
    foreach ($cell in $cells) {
        for ($repeat = 0; $repeat -lt $repetitions; $repeat++) {
            $order = if ($repeat -eq 0) { @('LBQ','ARRAY','LHM','CHM') } else { @('CHM','LHM','ARRAY','LBQ') }
            if ($cell.method -eq 'duplicateHit') { $order = @($order | Where-Object { $_ -ne 'LBQ' }) }
            foreach ($implementation in $order) {
                foreach ($binding in $bindings) {
                    if ((Get-FileHash -LiteralPath $binding.path).Hash -ne $binding.sha256) {
                        throw 'Frozen input changed.'
                    }
                }
                $name = '{0:D2}-{1}-p{2}-c{3}-r{4}-{5}' -f $runs.Count,$cell.method,$cell.producers,$cell.workers,$repeat,$implementation
                $dir = Join-Path $root $name
                New-Item -ItemType Directory -Path "$dir/tmp","$dir/counts" | Out-Null
                $arguments = @("-Djava.io.tmpdir=$dir/tmp", "-Dmap.comparison.completed=$dir/completed.json",
                    '-cp',$classPath,'org.openjdk.jmh.Main',"^$benchmark.$($cell.method)$",
                    '-p',"implementation=$implementation",'-t',[string]$cell.producers,
                    '-wi',[string]$warmups,'-w','1s','-i',[string]$measurements,'-r',$measurementTime,
                    '-f','1','-foe','true','-rf','json','-rff',"$dir/results.json",'-o',"$dir/jmh.log",
                    '-prof','gc','-prof',"io.github.xuminghai1.concurrent.benchmarks.IterationCountsProfiler:$dir/counts")
                if ($cell.method -eq 'transfer') { $arguments += @('-p',"workers=$($cell.workers)") }
                $run = [ordered]@{ name=$name; method=$cell.method; producers=$cell.producers
                    workers=$cell.workers; implementation=$implementation; repeat=$repeat
                    status='running'; startedUtc=[DateTime]::UtcNow.ToString('o'); arguments=$arguments }
                $runs.Add($run)
                $metadata | ConvertTo-Json -Depth 12 | Set-Content -LiteralPath $manifest -Encoding utf8
                try {
                    $process = Invoke-BoundedProcess -FilePath $java -ArgumentList $arguments `
                        -StandardOutputPath "$dir/launcher.log" -StandardErrorPath "$dir/launcher-stderr.log" `
                        -BudgetClock $budgetClock -TimeoutSeconds ($MaxDurationSeconds - 5)
                    $run.process = $process
                    if ($process.StopReason -ne 'exited' -or $process.ExitCode -ne 0) {
                        throw "JMH failed: $name ($($process.StopReason), $($process.ExitCode))"
                    }
                    $results = @(Get-Content -LiteralPath "$dir/results.json" -Raw | ConvertFrom-Json)
                    if ($results.Count -ne 1) { throw 'Expected exactly one benchmark result.' }
                    $result = $results[0]
                    if ($result.benchmark -ne "$benchmark.$($cell.method)" -or
                        $result.params.implementation -ne $implementation -or
                        $result.threads -ne $cell.producers -or $result.forks -ne 1 -or
                        $result.warmupIterations -ne $warmups -or $result.measurementIterations -ne $measurements -or
                        $result.mode -ne 'thrpt' -or $result.primaryMetric.scoreUnit -ne 'ops/s' -or
                        ![double]::IsFinite($result.primaryMetric.score) -or $result.primaryMetric.score -le 0) {
                        throw 'Benchmark metadata/score mismatch.'
                    }
                    if ($cell.method -eq 'transfer' -and $result.params.workers -ne [string]$cell.workers) {
                        throw 'Consumer count mismatch.'
                    }
                    if (@($result.jvmArgs | Where-Object { $_ -ceq '-Xms512m' }).Count -ne 1 -or
                        @($result.jvmArgs | Where-Object { $_ -ceq '-Xmx512m' }).Count -ne 1 -or
                        $result.jdkVersion -notmatch '^21\.') { throw 'JVM configuration mismatch.' }
                    $countFiles = @(Get-ChildItem -LiteralPath "$dir/counts" -Filter 'counts-*.tsv')
                    if ($countFiles.Count -ne 1) { throw 'Expected one counts file.' }
                    $counts = @(Import-Csv -LiteralPath $countFiles[0].FullName -Delimiter "`t")
                    if ($counts.Count -ne $warmups + $measurements) { throw 'Iteration counts mismatch.' }
                    [long]$all = 0; [long]$measured = 0
                    for ($i=0; $i -lt $counts.Count; $i++) {
                        $row = $counts[$i]
                        $type = if ($i -lt $warmups) { 'WARMUP' } else { 'MEASUREMENT' }
                        if ($row.iteration -ne [string]($i+1) -or $row.type -ne $type -or
                            $row.threads -ne [string]$cell.producers -or $row.opsPerInvocation -ne '64' -or
                            [long]$row.allOps -le 0 -or [long]$row.measuredOps -le 0 -or
                            [long]$row.measuredOps -gt [long]$row.allOps -or [long]$row.allOps % 64 -ne 0 -or
                            [long]$row.measuredOps % 64 -ne 0) { throw 'Invalid completion counters.' }
                        $all += [long]$row.allOps
                        if ($type -eq 'MEASUREMENT') { $measured += [long]$row.measuredOps }
                    }
                    $completed = Get-Content -LiteralPath "$dir/completed.json" -Raw | ConvertFrom-Json
                    if ($completed.implementation -ne $implementation -or $completed.kind -ne $cell.method -or
                        $completed.completed -ne $all -or $countFiles[0].Name -notlike "counts-$($completed.pid)-*") {
                        throw 'Independent completed work differs from JMH allOps.'
                    }
                    if ($cell.method -ne 'duplicateHit' -and $completed.consumed -ne $all) {
                        throw 'Consumed work differs from completed work.'
                    }
                    $run.score = $result.primaryMetric.score
                    $run.allCompleted = $all; $run.measurementCompleted = $measured
                    $run.allocatedBytesPerOp = $result.secondaryMetrics.'gc.alloc.rate.norm'.score
                    $run.jvmAvailableProcessors = $completed.availableProcessors
                    $run.status = 'complete'; $metadata.completedRuns++
                } finally {
                    if ($run.status -ne 'complete') { $run.status = 'failed' }
                    $run.completedUtc = [DateTime]::UtcNow.ToString('o')
                    $run.outputs = @(Get-ChildItem -LiteralPath $dir -Recurse -File | ForEach-Object {
                        [ordered]@{ path=[IO.Path]::GetRelativePath($root,$_.FullName); sha256=(Get-FileHash -LiteralPath $_.FullName).Hash }
                    })
                    $metadata | ConvertTo-Json -Depth 12 | Set-Content -LiteralPath $manifest -Encoding utf8
                }
                Write-Output "Completed $($metadata.completedRuns)/$($metadata.expectedRuns): $name"
            }
        }
    }
    if ($metadata.completedRuns -ne $metadata.expectedRuns) { throw 'Incomplete matrix.' }
    foreach ($binding in $bindings) {
        if ((Get-FileHash -LiteralPath $binding.path).Hash -ne $binding.sha256) { throw 'Frozen input changed.' }
    }
    $metadata.status = 'complete'
} catch {
    $metadata.status = 'failed'; $metadata.error = $_.Exception.Message
    throw
} finally {
    $metadata.completedUtc = [DateTime]::UtcNow.ToString('o')
    $metadata.elapsedSeconds = $budgetClock.Elapsed.TotalSeconds
    $metadata | ConvertTo-Json -Depth 12 | Set-Content -LiteralPath $manifest -Encoding utf8
}
Write-Output "Diagnostic results: $root"
