param([Parameter(Mandatory)][string]$ResultDirectory)
$ErrorActionPreference = 'Stop'
$root = (Resolve-Path -LiteralPath $ResultDirectory).Path
$metadata = Get-Content -LiteralPath "$root/comparison.json" -Raw | ConvertFrom-Json
if ($metadata.kind -ne 'DIAGNOSTIC-NOT-ACCEPTANCE' -or $metadata.status -ne 'complete' -or
    $metadata.completedRuns -ne 62 -or $metadata.runs.Count -ne 62) {
    throw 'A complete 62-fork diagnostic is required; smoke is not performance evidence.'
}
foreach ($binding in $metadata.inputs) {
    $path = Join-Path $root ('artifacts/' + [IO.Path]::GetFileName($binding.path))
    if ((Get-FileHash -LiteralPath $path).Hash -ne $binding.sha256) { throw 'Frozen JAR hash mismatch.' }
}
$rows = [Collections.Generic.List[object]]::new()
$runtimeSignature = $null
foreach ($group in ($metadata.runs | Group-Object method,producers,workers,implementation)) {
    if ($group.Count -ne 2) { throw 'Expected two independent JVMs per cell/implementation.' }
    $scores = @(); $allocations = @(); $allCompleted = 0L; $measuredCompleted = 0L
    $first = $group.Group[0]
    foreach ($run in $group.Group) {
        if ($run.status -ne 'complete') { throw 'Failed run found.' }
        foreach ($output in $run.outputs) {
            if ((Get-FileHash -LiteralPath (Join-Path $root $output.path)).Hash -ne $output.sha256) {
                throw "Raw output changed: $($output.path)"
            }
        }
        $result = @(Get-Content -LiteralPath "$root/$($run.name)/results.json" -Raw | ConvertFrom-Json)[0]
        $signature = @($result.jdkVersion,$result.vmName,$result.vmVersion,$run.jvmAvailableProcessors) -join '|'
        if ($null -eq $runtimeSignature) { $runtimeSignature = $signature }
        elseif ($signature -ne $runtimeSignature) { throw 'JVM identity/processor count differs across forks.' }
        $samples = @($result.primaryMetric.rawData[0])
        if ($samples.Count -ne 5 -or $result.primaryMetric.rawData.Count -ne 1) { throw 'Expected five measured samples.' }
        foreach ($sample in $samples) {
            if (![double]::IsFinite($sample) -or $sample -lt 0) { throw 'Invalid throughput sample.' }
        }
        $mean = ($samples | Measure-Object -Average).Average
        if ([Math]::Abs($mean - $run.score) -gt [Math]::Max(1,[Math]::Abs($mean)) * 1e-10) {
            throw 'Recorded score differs from the iteration mean.'
        }
        $allocation = $result.secondaryMetrics.'gc.alloc.rate.norm'.score
        if (![double]::IsFinite($allocation) -or $allocation -lt 0) { throw 'Invalid allocation metric.' }
        $scores += [double]$run.score; $allocations += [double]$allocation
        $allCompleted += [long]$run.allCompleted; $measuredCompleted += [long]$run.measurementCompleted
    }
    $meanScore = ($scores | Measure-Object -Average).Average
    $minimum = ($scores | Measure-Object -Minimum).Minimum
    $maximum = ($scores | Measure-Object -Maximum).Maximum
    $rows.Add([pscustomobject][ordered]@{
        method=$first.method; producers=$first.producers; workers=$first.workers; implementation=$first.implementation
        meanOpsPerSecond=$meanScore; forkOpsPerSecond=$scores; minForkOpsPerSecond=$minimum; maxForkOpsPerSecond=$maximum
        forkSpreadPercent=100*($maximum-$minimum)/$meanScore
        allocatedBytesPerOperation=($allocations | Measure-Object -Average).Average
        forkAllocatedBytesPerOperation=$allocations
        measuredCompleted=$measuredCompleted; allCompleted=$allCompleted
        relativeToArrayPercent=$null; relativeToLbqPercent=$null
    })
}
if ($rows.Count -ne 31) { throw 'Unexpected summary matrix.' }
foreach ($row in $rows) {
    $sameCell = @($rows | Where-Object { $_.method -eq $row.method -and $_.producers -eq $row.producers -and $_.workers -eq $row.workers })
    $array = @($sameCell | Where-Object implementation -eq 'ARRAY')
    $lbq = @($sameCell | Where-Object implementation -eq 'LBQ')
    if ($array.Count -ne 1) { throw 'Missing/duplicate ARRAY baseline.' }
    $row.relativeToArrayPercent = 100*$row.meanOpsPerSecond/$array[0].meanOpsPerSecond
    if ($lbq.Count -eq 1) { $row.relativeToLbqPercent = 100*$row.meanOpsPerSecond/$lbq[0].meanOpsPerSecond }
}
$summary = [ordered]@{
    kind=$metadata.kind; performanceAcceptance='not-assessed'; runtime=$runtimeSignature
    elapsedSeconds=$metadata.elapsedSeconds; completedForks=62
    comparisonManifestSha256=(Get-FileHash -LiteralPath "$root/comparison.json").Hash
    note='Means of two independent JVMs; ranges/spread are descriptive, not confidence bounds. Duplicate hits are lookups, not transfers. All-completed totals include warmup and warmdown; measured counts are JMH metadata.'
    rows=@($rows)
}
$destination = Join-Path $root 'summary.json'
if (Test-Path -LiteralPath $destination) { throw 'Summary already exists; keep prior evidence.' }
$summary | ConvertTo-Json -Depth 8 | Set-Content -LiteralPath $destination -Encoding utf8
$rows | Select-Object method,producers,workers,implementation,@{n='Mops';e={[Math]::Round($_.meanOpsPerSecond/1e6,3)}},@{n='SpreadPct';e={[Math]::Round($_.forkSpreadPercent,1)}},@{n='BytesPerOp';e={[Math]::Round($_.allocatedBytesPerOperation,2)}} | Format-Table -AutoSize
