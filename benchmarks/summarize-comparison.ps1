param(
    [Parameter(Mandatory)] [string]$ResultDirectory,
    [string]$OutputFile
)
$ErrorActionPreference = 'Stop'
. (Join-Path $PSScriptRoot 'tools/Get-ComparisonProtocol.ps1')
function Assert-ProtocolSequence($Actual, $Expected, [string]$Field) {
    $actualItems = @($Actual)
    $expectedItems = @($Expected)
    if ($actualItems.Count -ne $expectedItems.Count) { throw "Comparison protocol mismatch: $Field count." }
    for ($i=0; $i -lt $expectedItems.Count; $i++) {
        if ($actualItems[$i] -cne $expectedItems[$i]) { throw "Comparison protocol mismatch: $Field at index $i." }
    }
}
function Test-FiniteMetricNumber($Value) {
    # JSON strings, booleans and null must not pass via PowerShell numeric coercion.
    return (($Value -is [double] -or $Value -is [long] -or $Value -is [int] -or
        $Value -is [decimal]) -and [double]::IsFinite([double]$Value))
}
function Get-NormalizedJvmArguments($Arguments) {
    $normalized = [Collections.Generic.List[string]]::new()
    $temporaryDirectories = 0
    $initialHeap = 0
    $maximumHeap = 0
    foreach ($argument in @($Arguments)) {
        if ($argument -isnot [string] -or [string]::IsNullOrWhiteSpace($argument)) {
            throw 'JMH JVM arguments must be nonempty strings.'
        }
        if ($argument.StartsWith('-Xms', [StringComparison]::Ordinal)) {
            $initialHeap++
            if ($argument -cne '-Xms512m') { throw 'JMH heap must use -Xms512m exactly once.' }
        }
        if ($argument.StartsWith('-Xmx', [StringComparison]::Ordinal)) {
            $maximumHeap++
            if ($argument -cne '-Xmx512m') { throw 'JMH heap must use -Xmx512m exactly once.' }
        }
        if ($argument -cmatch '^-XX:(InitialHeapSize|MinHeapSize|MaxHeapSize)=') {
            throw 'JMH heap size aliases are outside the fixed heap protocol.'
        }
        if ($argument.StartsWith('-Djava.io.tmpdir=', [StringComparison]::Ordinal)) {
            $temporaryDirectories++
            if ([string]::IsNullOrWhiteSpace($argument.Substring('-Djava.io.tmpdir='.Length))) {
                throw 'JMH JVM arguments contain an empty temporary directory.'
            }
            # Keep argument order and all other values, including case. Evidence can
            # move directories; the original per-run temporary path is not compared.
            $normalized.Add('-Djava.io.tmpdir=<per-run>')
        } else { $normalized.Add($argument) }
    }
    if ($initialHeap -ne 1 -or $maximumHeap -ne 1) { throw 'JMH heap must specify each fixed heap size exactly once.' }
    if ($temporaryDirectories -ne 1) { throw 'JMH JVM arguments must specify one per-run temporary directory.' }
    return $normalized.ToArray()
}
$root = (Resolve-Path -LiteralPath $ResultDirectory).Path
if (!$OutputFile) { $OutputFile = Join-Path $root 'summary.json' }
if (Test-Path -LiteralPath $OutputFile) { throw 'OutputFile must be a new path.' }
$metadata = Get-Content -LiteralPath (Join-Path $root 'comparison.json') -Raw | ConvertFrom-Json
# Older runners preserved ValidateSet's case-insensitive CLI spelling.
$study = @('Reference','Control','Drain') | Where-Object { $_ -eq $metadata.study }
if (!$study) { throw 'Unknown comparison study.' }
$smoke = $metadata.kind -ceq 'smoke-not-performance-evidence'
$protocol = Get-ComparisonProtocol -Study $study -Smoke:$smoke
if ($metadata.kind -cne $protocol.kind) { throw 'Comparison kind does not match the study protocol.' }
Assert-ProtocolSequence $metadata.order $protocol.order 'order'
if (@($metadata.cells).Count -ne $protocol.cells.Count) { throw 'Comparison protocol mismatch: cells count.' }
for ($i=0; $i -lt $protocol.cells.Count; $i++) {
    $actualCell = $metadata.cells[$i]
    $expectedCell = $protocol.cells[$i]
    if ($actualCell.name -cne $expectedCell.name -or $actualCell.filter -cne $expectedCell.filter) {
        throw "Comparison protocol mismatch: cell identity at index $i."
    }
    Assert-ProtocolSequence $actualCell.parameters $expectedCell.parameters "cell $i parameters"
}
$expected = $protocol.order.Count * $protocol.cells.Count
if ($metadata.status -ne 'complete' -or !(Test-FiniteMetricNumber $metadata.expectedRuns) -or $metadata.expectedRuns -ne $expected -or
        !(Test-FiniteMetricNumber $metadata.completedRuns) -or $metadata.completedRuns -ne $expected -or $expected -eq 0) {
    throw 'Comparison is incomplete or failed; no summary will be produced.'
}
foreach ($label in @('baseline','candidate')) {
    $inputArtifact = $metadata.inputs.$label
    $jar = Join-Path $root "artifacts/$label.jar"
    $manifest = Join-Path $root "artifacts/$label-manifest.json"
    if ((Get-FileHash -LiteralPath $jar).Hash -ne $inputArtifact.sha256 -or
            (Get-FileHash -LiteralPath $manifest).Hash -ne $inputArtifact.manifestSha256) {
        throw 'Snapshot artifact or source manifest digest mismatch.'
    }
    $binding = Get-Content -LiteralPath $manifest -Raw | ConvertFrom-Json
    # Legacy run.ps1 manifests have no status; retain their numeric exit-code contract.
    if (!(Test-FiniteMetricNumber $binding.exitCode) -or $binding.exitCode -ne 0 -or
            $binding.jar.Hash -ne $inputArtifact.sha256 -or
            ($binding.PSObject.Properties.Name -contains 'status' -and $binding.status -ne 'complete')) {
        throw 'Source manifest success or JAR binding mismatch.'
    }
}
$rows = @()
$runtime = $null
foreach ($cell in $protocol.cells) {
    for ($round=0; $round -lt $protocol.order.Count; $round++) {
        $label = $protocol.order[$round]
        $dir = Join-Path $root "$($cell.name)-$round-$label"
        $run = Get-Content -LiteralPath (Join-Path $dir 'manifest.json') -Raw | ConvertFrom-Json
        $artifactLabel = if ($label -eq 'candidate') {'candidate'} else {'baseline'}
        if ($run.status -ne 'complete' -or !(Test-FiniteMetricNumber $run.exitCode) -or $run.exitCode -ne 0 -or $run.cell -cne $cell.name -or
                $run.kind -cne $protocol.kind -or $run.study -ne $study -or
                $run.label -cne $label -or !(Test-FiniteMetricNumber $run.round) -or $run.round -ne $round -or
                $run.jar.Hash -ne $metadata.inputs.$artifactLabel.sha256) {
            throw 'Run status, identity, or JAR binding mismatch.'
        }
        $resultHash = @($run.outputs | Where-Object { (Split-Path -Leaf $_.Path) -eq 'results.json' })
        if ($resultHash.Count -ne 1) { throw 'Missing results digest.' }
        foreach ($output in $run.outputs) {
            # Use the local relative layout so a copied evidence directory works.
            $localPath = Join-Path $dir (Split-Path -Leaf $output.Path)
            if ((Get-FileHash -LiteralPath $localPath).Hash -ne $output.Hash) { throw 'Raw output digest mismatch.' }
        }
        $results = @(Get-Content -LiteralPath (Join-Path $dir 'results.json') -Raw | ConvertFrom-Json)
        if ($results.Count -ne 1) { throw 'Expected exactly one JMH result per run.' }
        $r = $results[0]
        $implementation = if ($label -eq 'LBQ') {'LBQ'} else {'DEDUP'}
        $sampleCount = $protocol.measurementIterations
        $warmupCount = $protocol.warmupIterations
        $measurementTime = $protocol.jmhMeasurementTime
        $threads = if ($study -eq 'Drain') {1} else {[int]($cell.name -split '-')[1]}
        $benchmark = 'io.github.xuminghai1.concurrent.benchmarks.' + $cell.filter.TrimEnd('$')
        if ($r.params.implementation -cne $implementation -or $r.mode -ne 'thrpt' -or
                $r.benchmark -cne $benchmark -or
                $r.primaryMetric.scoreUnit -ne 'ops/s' -or !(Test-FiniteMetricNumber $r.forks) -or $r.forks -ne 1 -or
                $r.primaryMetric.rawData.Count -ne 1 -or $r.primaryMetric.rawData[0].Count -ne $sampleCount -or
                !(Test-FiniteMetricNumber $r.primaryMetric.score) -or $r.primaryMetric.score -le 0) {
            throw 'Unexpected JMH metric or sample coverage.'
        }
        $confidence = $r.primaryMetric.scoreConfidence
        if ($confidence -isnot [array] -or $confidence.Count -ne 2) {
            throw 'JMH scoreConfidence must contain two bounds.'
        }
        # JMH serializes undefined single-sample intervals as JSON strings.
        $undefinedConfidence = $smoke -and $sampleCount -eq 1 -and
            $confidence[0] -is [string] -and $confidence[0] -ceq 'NaN' -and
            $confidence[1] -is [string] -and $confidence[1] -ceq 'NaN'
        if (!$undefinedConfidence -and
                (!(Test-FiniteMetricNumber $confidence[0]) -or
                 !(Test-FiniteMetricNumber $confidence[1]) -or
                 $confidence[0] -gt $r.primaryMetric.score -or
                 $confidence[1] -lt $r.primaryMetric.score)) {
            throw 'JMH scoreConfidence must have finite bounds enclosing score, or a single-sample Smoke NaN pair.'
        }
        $sampleMean = 0.0
        foreach ($sample in $r.primaryMetric.rawData[0]) {
            if (!(Test-FiniteMetricNumber $sample) -or $sample -lt 0) {
                throw 'JMH iteration samples must be finite nonnegative numbers.'
            }
            # Divide first to avoid overflow when summing finite positive samples.
            $sampleMean += [double]$sample / $sampleCount
        }
        # One fork, throughput mode: score is the arithmetic iteration mean.
        # Allow relative floating-point rounding, not a changed measurement.
        if ([math]::Abs($sampleMean / [double]$r.primaryMetric.score - 1.0) -gt 1e-10) {
            throw 'JMH score does not match the iteration sample mean.'
        }
        if ($r.jmhVersion -ne '1.37' -or $r.jvm -ne $metadata.java -or !(Test-FiniteMetricNumber $r.threads) -or $r.threads -ne $threads -or
                !(Test-FiniteMetricNumber $r.warmupIterations) -or $r.warmupIterations -ne $warmupCount -or $r.warmupTime -ne '1 s' -or
                !(Test-FiniteMetricNumber $r.measurementIterations) -or $r.measurementIterations -ne $sampleCount -or $r.measurementTime -ne $measurementTime -or
                !(Test-FiniteMetricNumber $r.warmupBatchSize) -or $r.warmupBatchSize -ne 1 -or
                !(Test-FiniteMetricNumber $r.measurementBatchSize) -or $r.measurementBatchSize -ne 1) {
            throw 'JMH execution settings mismatch.'
        }
        foreach ($field in @('jdkVersion','vmName','vmVersion')) {
            if ($r.$field -isnot [string] -or [string]::IsNullOrWhiteSpace($r.$field)) {
                throw "JMH runtime identity is missing: $field."
            }
        }
        if ($r.jdkVersion -cnotmatch '^21(?:\.\d+)*(?:[+-][^\s]+)?$') {
            throw 'JMH runtime must use Java 21 for this protocol.'
        }
        $normalizedArguments = @(Get-NormalizedJvmArguments $r.jvmArgs)
        if ($null -eq $runtime) {
            $runtime = [ordered]@{java=$metadata.java;jdkVersion=$r.jdkVersion;vmName=$r.vmName;
                vmVersion=$r.vmVersion;normalizedJvmArgs=$normalizedArguments}
        } else {
            foreach ($field in @('jdkVersion','vmName','vmVersion')) {
                if ($r.$field -cne $runtime[$field]) { throw "JMH runtime differs between runs: $field." }
            }
            if ($normalizedArguments.Count -ne $runtime.normalizedJvmArgs.Count) {
                throw 'JMH JVM arguments differ between runs: count.'
            }
            for ($a=0; $a -lt $normalizedArguments.Count; $a++) {
                if ($normalizedArguments[$a] -cne $runtime.normalizedJvmArgs[$a]) {
                    throw "JMH JVM arguments differ between runs at index $a."
                }
            }
        }
        $parameterNames = @('implementation')
        for ($p=0; $p -lt $cell.parameters.Count; $p+=2) {
            $pair = $cell.parameters[$p+1] -split '=',2
            if ($pair[0] -eq 'tokens' -and $r.benchmark -match 'QueueTransferBenchmark') { continue }
            $parameterNames += $pair[0]
            if ([string]$r.params.($pair[0]) -cne $pair[1]) { throw 'JMH workload parameter mismatch.' }
        }
        Assert-ProtocolSequence @($r.params.PSObject.Properties.Name | Sort-Object) @($parameterNames | Sort-Object) 'JMH parameter names'
        $rows += [pscustomobject]@{cell=$cell.name;label=$label;round=$round;mean=$r.primaryMetric.score;
            samples=$r.primaryMetric.rawData[0];confidence=$r.primaryMetric.scoreConfidence}
    }
}
$labels = @($protocol.order | Select-Object -Unique)
$cells = @(foreach ($cell in $protocol.cells) {
    $stats = @{}
    foreach ($label in $labels) {
        $runs = @($rows | Where-Object { $_.cell -eq $cell.name -and $_.label -eq $label })
        if ($runs.Count -ne 2) { throw 'Expected two independent JVMs per label and cell.' }
        $stats[$label] = [ordered]@{mean=($runs.mean | Measure-Object -Average).Average;
            forkMeans=@($runs.mean);
            forks=@($runs | ForEach-Object {
                [ordered]@{round=$_.round;mean=$_.mean;confidenceInterval=@($_.confidence);iterationSamples=@($_.samples)}
            })}
    }
    $baseline = if ($study -eq 'Control') {($stats.baselineA.mean+$stats.baselineB.mean)/2} else {$stats.baseline.mean}
    [ordered]@{cell=$cell.name;candidateToBaselinePercent=100*$stats.candidate.mean/$baseline;
        candidateToLbqPercent=100*$stats.candidate.mean/$stats.LBQ.mean;
        sameArtifactAToBPercent=$(if($study -eq 'Control'){100*$stats.baselineA.mean/$stats.baselineB.mean}else{$null});stats=$stats}
})
[ordered]@{kind=$metadata.kind;study=$study;completedRuns=$rows.Count;performanceAcceptance='not-assessed';
    runtime=$runtime;
    comparisonSha256=(Get-FileHash -LiteralPath (Join-Path $root 'comparison.json')).Hash;
    summarizerSha256=(Get-FileHash -LiteralPath $PSCommandPath).Hash;
    protocolSha256=(Get-FileHash -LiteralPath (Join-Path $PSScriptRoot 'tools/Get-ComparisonProtocol.ps1')).Hash;
    limitations='Ratios are point estimates. Per-fork JMH intervals and raw iteration samples are retained; no confidence bound for the ratio or performance acceptance is inferred. Matching recorded JVM identity and arguments does not establish machine stability or equality of all effective VM flags.';
    cells=$cells} | ConvertTo-Json -Depth 12 | Set-Content -LiteralPath $OutputFile -Encoding utf8
$cells | ForEach-Object { [pscustomobject]@{Cell=$_.cell;
    'Candidate/Baseline %'=[math]::Round($_.candidateToBaselinePercent,2);
    'Candidate/LBQ %'=[math]::Round($_.candidateToLbqPercent,2);
    'Same JAR A/B %'=$(if($null -ne $_.sameArtifactAToBPercent){[math]::Round($_.sameArtifactAToBPercent,2)}else{$null})} } | Format-Table
Write-Output "Summary: $OutputFile"
