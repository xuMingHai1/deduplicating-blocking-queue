param(
    [Parameter(Mandatory)] [string]$ResultDirectory,
    [string]$Summarizer = (Join-Path (Split-Path $PSScriptRoot -Parent) 'summarize-comparison.ps1'),
    [switch]$ReproduceLegacyGap,
    [switch]$ReproduceJvmGap
)
$ErrorActionPreference = 'Stop'
$Summarizer = (Resolve-Path -LiteralPath $Summarizer).Path
if (Test-Path -LiteralPath $ResultDirectory) { throw 'ResultDirectory must be a new path.' }
$root = (New-Item -ItemType Directory -Path $ResultDirectory).FullName
$checks = [Collections.Generic.List[object]]::new()
$notice = 'Synthetic validation fixture; no JMH processes or performance measurements.'
Set-Content -LiteralPath "$root/NOT-PERFORMANCE-EVIDENCE.txt" -Value $notice

function Write-Json($Value, [string]$Path) {
    $Value | ConvertTo-Json -Depth 24 | Set-Content -LiteralPath $Path -Encoding utf8
}

# This independent fixture specification deliberately does not import the runner's protocol helper.
function New-Fixture([string]$Name, [string]$Study, [bool]$Smoke = $false, [bool]$FirstCellOnly = $false) {
    $dir = (New-Item -ItemType Directory -Path "$root/$Name").FullName
    $null = New-Item -ItemType Directory -Path "$dir/artifacts"
    $order = @('baseline','candidate','LBQ','LBQ','candidate','baseline')
    $names = @('Pool-1-1','Pool-1-8','Pool-8-1','Pool-8-8','Pool-32-1','Pool-32-8',
        'Transfer-1-1','Transfer-1-8','Transfer-8-1','Transfer-8-8','Transfer-32-1','Transfer-32-8')
    if ($Study -eq 'Control') {
        $order = @('baselineA','candidate','baselineB','LBQ','LBQ','baselineB','candidate','baselineA')
        $names = @('Transfer-8-1')
    } elseif ($Study -eq 'Drain') { $names = @('drain-false','drain-true') }
    if ($Smoke -or $FirstCellOnly) { $names = @($names[0]) }
    $kind = if ($Smoke) {'smoke-not-performance-evidence'} elseif ($Study -eq 'Reference') {
        'interleaved-reference-measurement'
    } else {'diagnostic-not-acceptance-evidence'}
    $cells = @(foreach ($name in $names) {
        $parts = $name -split '-'
        if ($Study -eq 'Drain') {
            [ordered]@{name=$name;filter='QueueCollisionDrainBenchmark.drain$';parameters=@('-p',"collision=$($parts[1])")}
        } else {
            $parameters = @('-p',"workers=$($parts[2])")
            if ($Study -eq 'Reference') { $parameters += @('-p','tokens=0') }
            [ordered]@{name=$name;filter="Queue$($parts[0])Benchmark.producers$($parts[1])`$";parameters=$parameters}
        }
    })
    $inputs = @{}
    foreach ($label in @('baseline','candidate')) {
        # Distinct text files exercise artifact binding without pretending to execute a JAR.
        Set-Content -LiteralPath "$dir/artifacts/$label.jar" -Value "synthetic-not-performance-evidence $label"
        $hash = (Get-FileHash -LiteralPath "$dir/artifacts/$label.jar").Hash
        Write-Json @{kind='synthetic-not-performance-evidence';exitCode=0;jar=@{Hash=$hash}} "$dir/artifacts/$label-manifest.json"
        $inputs[$label] = @{sha256=$hash;manifestSha256=(Get-FileHash -LiteralPath "$dir/artifacts/$label-manifest.json").Hash}
    }
    $metadata = [ordered]@{kind=$kind;study=$Study;status='complete';java='synthetic-java21-not-executed';
        fixtureNotice=$notice;inputs=$inputs;order=$order;cells=$cells;expectedRuns=$order.Count*$cells.Count;
        completedRuns=$order.Count*$cells.Count}
    foreach ($cell in $cells) {
        $parts = $cell.name -split '-'
        for ($round=0; $round -lt $order.Count; $round++) {
            $label = $order[$round]
            $runDir = (New-Item -ItemType Directory -Path "$dir/$($cell.name)-$round-$label").FullName
            $artifact = if ($label -eq 'candidate') {'candidate'} else {'baseline'}
            $params = [ordered]@{implementation=$(if ($label -eq 'LBQ') {'LBQ'} else {'DEDUP'})}
            if ($Study -eq 'Drain') {
                $params.collision = $parts[1]
                $benchmark = 'io.github.xuminghai1.concurrent.benchmarks.QueueCollisionDrainBenchmark.drain'
                $threads = 1
            } else {
                $params.workers = $parts[2]
                if ($parts[0] -eq 'Pool') { $params.tokens = '0' }
                $benchmark = "io.github.xuminghai1.concurrent.benchmarks.Queue$($parts[0])Benchmark.producers$($parts[1])"
                $threads = [int]$parts[1]
            }
            $samples = if ($Smoke) {1} else {5}
            $warmups = if ($Smoke) {0} elseif ($Study -eq 'Control') {5} else {3}
            $time = if ($Smoke) {'100 ms'} elseif ($Study -eq 'Control') {'2 s'} else {'1 s'}
            $result = [ordered]@{fixtureNotice=$notice;jmhVersion='1.37';jvm=$metadata.java;
                jdkVersion='21.0.12';vmName='OpenJDK 64-Bit Server VM';vmVersion='21.0.12+8-LTS';
                jvmArgs=@("-Djava.io.tmpdir=$runDir/tmp",'-Xms512m','-Xmx512m');
                benchmark=$benchmark;mode='thrpt';threads=$threads;forks=1;params=$params;
                warmupIterations=$warmups;warmupTime='1 s';warmupBatchSize=1;
                measurementIterations=$samples;measurementTime=$time;measurementBatchSize=1;
                primaryMetric=@{score=100.0;scoreUnit='ops/s';scoreConfidence=@(90.0,110.0);rawData=@(,@(1..$samples | ForEach-Object {100.0}))}}
            ConvertTo-Json -InputObject @($result) -Depth 24 | Set-Content -LiteralPath "$runDir/results.json" -Encoding utf8
            $run = [ordered]@{kind=$kind;study=$Study;status='complete';exitCode=0;cell=$cell.name;label=$label;round=$round;
                jar=@{Hash=$inputs[$artifact].sha256};outputs=@(@{Path="$runDir/results.json";Hash=(Get-FileHash -LiteralPath "$runDir/results.json").Hash})}
            Write-Json $run "$runDir/manifest.json"
        }
    }
    Write-Json $metadata "$dir/comparison.json"
    return $dir
}

function Run-Check([string]$Name, [string]$Directory, [bool]$Accept, [int]$Cells = 0, [int]$Runs = 0,
        [string]$ExpectedStudy, [string]$ExpectedError) {
    $output = "$root/$Name.summary.json"
    $errorMessage = $null
    try { & $Summarizer -ResultDirectory $Directory -OutputFile $output *> "$root/$Name.log" }
    catch { $errorMessage = $_.Exception.Message; Add-Content -LiteralPath "$root/$Name.log" -Value $errorMessage }
    if ($Accept) {
        if ($errorMessage -or !(Test-Path -LiteralPath $output)) { throw "FAIL $Name : $errorMessage" }
        $summary = Get-Content -LiteralPath $output -Raw | ConvertFrom-Json
        if ($summary.cells.Count -ne $Cells -or $summary.completedRuns -ne $Runs -or $summary.performanceAcceptance -ne 'not-assessed') {
            throw "FAIL $Name : incorrect summary coverage or acceptance"
        }
        if ($ExpectedStudy -and $summary.study -cne $ExpectedStudy) { throw "FAIL $Name : study was not canonicalized" }
    } elseif (!$errorMessage -or (Test-Path -LiteralPath $output)) { throw "FAIL $Name : invalid fixture produced a summary" }
    if (!$Accept -and $ExpectedError -and $errorMessage -notmatch $ExpectedError) {
        throw "FAIL $Name : unexpected rejection: $errorMessage"
    }
    $checks.Add([ordered]@{name=$Name;result='PASS';expected=$(if ($Accept) {'accepted'} else {'rejected'});error=$errorMessage})
    Write-Output "PASS: $Name"
}

if ($ReproduceLegacyGap) {
    $short = New-Fixture 'reference-one-cell-only' 'Reference' $false $true
    Run-Check 'legacy-accepts-truncated-reference' $short $true 1 6
    Write-Json @{kind='synthetic-regression-reproduction-not-performance-evidence';summarizerSha256=(Get-FileHash $Summarizer).Hash;
        checks=@($checks)} "$root/validation.json"
    return
}

# Runtime mutations deliberately refresh the output hash: rejection must be due to
# incompatible measurement settings, not the already-covered integrity check.
$jvmSeed = New-Fixture 'seed-jvm-control' 'Control'
function Jvm-Check([string]$Name, [scriptblock]$Mutation, [bool]$Accept = $false, [switch]$AllRuns) {
    $dir = "$root/$Name"
    Copy-Item -LiteralPath $jvmSeed -Destination $dir -Recurse
    $manifests = @(Get-ChildItem -LiteralPath $dir -Recurse -File -Filter manifest.json | Sort-Object FullName)
    if (!$AllRuns) { $manifests = @($manifests[0]) }
    foreach ($manifest in $manifests) {
        $runDir = Split-Path $manifest.FullName -Parent
        $result = @(Get-Content -LiteralPath "$runDir/results.json" -Raw | ConvertFrom-Json -AsHashtable)[0]
        & $Mutation $result
        ConvertTo-Json -InputObject @($result) -Depth 24 | Set-Content -LiteralPath "$runDir/results.json" -Encoding utf8
        $run = Get-Content -LiteralPath $manifest.FullName -Raw | ConvertFrom-Json -AsHashtable
        $run.outputs[0].Hash = (Get-FileHash -LiteralPath "$runDir/results.json").Hash
        Write-Json $run $manifest.FullName
    }
    Run-Check $Name $dir ($Accept -or $ReproduceJvmGap) 1 8 -ExpectedError 'JMH (runtime|JVM arguments|heap)'
    if ($Accept -and !$ReproduceJvmGap) {
        $summary = Get-Content -LiteralPath "$root/$Name.summary.json" -Raw | ConvertFrom-Json
        if ($summary.runtime.jdkVersion -cne '21.0.12' -or
                $summary.runtime.normalizedJvmArgs -cnotcontains '-Djava.io.tmpdir=<per-run>') {
            throw "FAIL $Name : runtime evidence missing from summary"
        }
    }
}
Jvm-Check 'mixed-jdk-patch' { param($r) $r.jdkVersion='21.0.13' }
Jvm-Check 'mixed-vm-build' { param($r) $r.vmVersion='21.0.12+9-LTS' }
Jvm-Check 'mixed-vm-name' { param($r) $r.vmName='Another VM' }
Jvm-Check 'mixed-gc-arguments' { param($r) $r.jvmArgs += '-XX:+UseSerialGC' }
Jvm-Check 'overridden-heap-all-runs' { param($r) $r.jvmArgs += '-Xmx1g' } -AllRuns
Jvm-Check 'non-java21-all-runs' { param($r) $r.jdkVersion='27.0.1';$r.vmVersion='27.0.1+3' } -AllRuns
if ($ReproduceJvmGap) {
    Write-Json @{kind='synthetic-runtime-gap-reproduction-not-performance-evidence';summarizerSha256=(Get-FileHash $Summarizer).Hash;
        checks=@($checks)} "$root/validation.json"
    return
}
Jvm-Check 'missing-jdk-version' { param($r) $r.Remove('jdkVersion') }
Jvm-Check 'blank-vm-name' { param($r) $r.vmName=' ' }
Jvm-Check 'missing-vm-version' { param($r) $r.Remove('vmVersion') }
Jvm-Check 'reordered-jvm-arguments' { param($r) $r.jvmArgs=@($r.jvmArgs[1],$r.jvmArgs[0],$r.jvmArgs[2]) }
Jvm-Check 'case-sensitive-vm-name' { param($r) $r.vmName=$r.vmName.ToLowerInvariant() }
Jvm-Check 'duplicate-temp-property' { param($r) $r.jvmArgs += '-Djava.io.tmpdir=elsewhere' }
Jvm-Check 'empty-temp-property' { param($r) $r.jvmArgs[0]='-Djava.io.tmpdir=' }
Jvm-Check 'missing-temp-property' { param($r) $r.jvmArgs=@('-Xms512m','-Xmx512m') }
Jvm-Check 'overridden-initial-heap-all-runs' { param($r) $r.jvmArgs += '-Xms256m' } -AllRuns
Jvm-Check 'heap-alias-all-runs' { param($r) $r.jvmArgs += '-XX:MaxHeapSize=1073741824' } -AllRuns
Jvm-Check 'distinct-temp-paths-valid' { param($r) } $true
Jvm-Check 'shared-extra-jvm-options-valid' { param($r) $r.jvmArgs += @('-XX:+UseG1GC','-Dfixture.case=Value') } $true -AllRuns

$seeds = @{}
foreach ($study in @('Reference','Control','Drain')) {
    foreach ($smoke in @($false,$true)) {
        $name = "$study-$(if ($smoke) {'smoke'} else {'full'})"
        $seeds[$name] = New-Fixture "seed-$name" $study $smoke
        $cells = if ($smoke -or $study -eq 'Control') {1} elseif ($study -eq 'Reference') {12} else {2}
        $runs = $cells * $(if ($study -eq 'Control') {8} else {6})
        Run-Check "valid-$name" $seeds[$name] $true $cells $runs
    }
}

# Unequal fork means distinguish ratio-of-means from mean-of-ratios and
# expose accidental label/round mixing that the constant-score seeds cannot.
$aggregation = "$root/distinct-fork-aggregation"
Copy-Item -LiteralPath $seeds['Control-full'] -Destination $aggregation -Recurse
$scores = @(100,300,200,400,800,600,500,300)
foreach ($manifest in Get-ChildItem -LiteralPath $aggregation -Recurse -File -Filter manifest.json) {
    $run = Get-Content -LiteralPath $manifest.FullName -Raw | ConvertFrom-Json -AsHashtable
    $runDir = Split-Path $manifest.FullName -Parent
    $r = @(Get-Content -LiteralPath "$runDir/results.json" -Raw | ConvertFrom-Json -AsHashtable)[0]
    $score = $scores[$run.round]
    $r.primaryMetric.score = $score
    $r.primaryMetric.rawData = @(,@(-20,-10,0,10,20 | ForEach-Object { $score + $_ }))
    $r.primaryMetric.scoreConfidence = @(($score-50),($score+50))
    ConvertTo-Json -InputObject @($r) -Depth 24 | Set-Content -LiteralPath "$runDir/results.json" -Encoding utf8
    $run.outputs[0].Hash = (Get-FileHash -LiteralPath "$runDir/results.json").Hash
    Write-Json $run $manifest.FullName
}
Run-Check 'distinct-fork-aggregation' $aggregation $true 1 8
$aggregated = (Get-Content "$root/distinct-fork-aggregation.summary.json" -Raw | ConvertFrom-Json).cells[0]
$expectedRounds = @{baselineA=@(0,7);candidate=@(1,6);baselineB=@(2,5);LBQ=@(3,4)}
$expectedMeans = @{baselineA=200;candidate=400;baselineB=400;LBQ=600}
foreach ($label in $expectedRounds.Keys) {
    $stat = $aggregated.stats.$label
    if ($stat.mean -ne $expectedMeans[$label] -or $stat.forks.Count -ne 2 -or $stat.forkMeans.Count -ne 2) {
        throw "FAIL distinct-fork-aggregation : incorrect fork grouping for $label"
    }
    for ($i=0; $i -lt 2; $i++) {
        $round = $expectedRounds[$label][$i]
        $score = $scores[$round]
        $fork = $stat.forks[$i]
        if ($fork.round -ne $round -or $fork.mean -ne $score -or $stat.forkMeans[$i] -ne $score -or
                ($fork.confidenceInterval -join ',') -ne (@(($score-50),($score+50)) -join ',') -or
                ($fork.iterationSamples -join ',') -ne (@(-20,-10,0,10,20 | ForEach-Object { $score + $_ }) -join ',')) {
            throw "FAIL distinct-fork-aggregation : lost per-fork evidence for $label round $round"
        }
    }
}
foreach ($pair in @(@('candidateToBaselinePercent',(400.0/3)),@('candidateToLbqPercent',(200.0/3)),@('sameArtifactAToBPercent',50.0))) {
    if ([math]::Abs($aggregated.($pair[0]) - $pair[1]) -gt 1e-10) {
        throw "FAIL distinct-fork-aggregation : incorrect ratio $($pair[0])"
    }
}

$legacyCase = "$root/legacy-lowercase-study"
Copy-Item -LiteralPath $seeds['Control-full'] -Destination $legacyCase -Recurse
$legacyMetadata = Get-Content -LiteralPath "$legacyCase/comparison.json" -Raw | ConvertFrom-Json -AsHashtable
$legacyMetadata.study = 'control'
Write-Json $legacyMetadata "$legacyCase/comparison.json"
foreach ($manifest in Get-ChildItem -LiteralPath $legacyCase -Recurse -File -Filter manifest.json) {
    $run = Get-Content -LiteralPath $manifest.FullName -Raw | ConvertFrom-Json -AsHashtable
    $run.study = 'control'
    Write-Json $run $manifest.FullName
}
Run-Check 'legacy-lowercase-study' $legacyCase $true 1 8 'Control'

function Mutated-Check([string]$Name, [string]$Seed, [scriptblock]$Mutate, [string]$ExpectedError) {
    $dir = "$root/$Name"
    Copy-Item -LiteralPath $seeds[$Seed] -Destination $dir -Recurse
    $metadata = Get-Content -LiteralPath "$dir/comparison.json" -Raw | ConvertFrom-Json -AsHashtable
    & $Mutate $metadata $dir
    Write-Json $metadata "$dir/comparison.json"
    Run-Check $Name $dir $false -ExpectedError $ExpectedError
}
function Mutate-FirstResult($Metadata, [string]$Directory, [scriptblock]$Mutation) {
    $dir = "$Directory/$($Metadata.cells[0].name)-0-$($Metadata.order[0])"
    $result = @(Get-Content -LiteralPath "$dir/results.json" -Raw | ConvertFrom-Json -AsHashtable)[0]
    & $Mutation $result
    ConvertTo-Json -InputObject @($result) -Depth 24 | Set-Content -LiteralPath "$dir/results.json" -Encoding utf8
    $run = Get-Content -LiteralPath "$dir/manifest.json" -Raw | ConvertFrom-Json -AsHashtable
    $run.outputs[0].Hash = (Get-FileHash -LiteralPath "$dir/results.json").Hash
    Write-Json $run "$dir/manifest.json"
}

$zeroSample = "$root/zero-iteration-rounding-valid"
Copy-Item -LiteralPath $seeds['Control-full'] -Destination $zeroSample -Recurse
$zeroMetadata = Get-Content "$zeroSample/comparison.json" -Raw | ConvertFrom-Json -AsHashtable
Mutate-FirstResult $zeroMetadata $zeroSample { param($r)
    $r.primaryMetric.rawData[0][0] = 0.0
    $r.primaryMetric.score = 80.0 * (1.0 + 1e-12)
    $r.primaryMetric.scoreConfidence = @(0.0,160.0)
}
Run-Check 'zero-iteration-rounding-valid' $zeroSample $true 1 8

foreach ($bad in @($null, 'NaN', 'Infinity', '100', $true, -1.0)) {
    $case = if ($null -eq $bad) {'null'} else { [string]$bad }
    Mutated-Check "invalid-iteration-$case" 'Control-full' {
        param($m,$d)
        Mutate-FirstResult $m $d { param($r) $r.primaryMetric.rawData[0][0]=$bad }
    }
}
foreach ($badScore in @($null, 'NaN', 'Infinity', $true, 0.0, -1.0)) {
    $case = if ($null -eq $badScore) {'null'} else { [string]$badScore }
    Mutated-Check "invalid-score-$case" 'Control-full' { param($m,$d)
        Mutate-FirstResult $m $d { param($r) $r.primaryMetric.score=$badScore }
    }
}
Mutated-Check 'string-score' 'Control-full' { param($m,$d)
    Mutate-FirstResult $m $d { param($r) $r.primaryMetric.score='100' }
}
Mutated-Check 'score-sample-mismatch' 'Control-full' { param($m,$d)
    Mutate-FirstResult $m $d { param($r) $r.primaryMetric.score=200.0 }
}
Mutated-Check 'missing-raw-data' 'Control-full' { param($m,$d)
    Mutate-FirstResult $m $d { param($r) $r.primaryMetric.Remove('rawData') }
}

$intervalIndex = 0
foreach ($badInterval in @($null, 100, @(90), @(90,100,110), @('90','110'), @($null,110), @($true,110), @(110,90), @(101,110), @(90,99), @('NaN','NaN'))) {
    $case = "invalid-confidence-$intervalIndex"
    $intervalIndex++
    Mutated-Check $case 'Control-full' { param($m,$d)
        Mutate-FirstResult $m $d { param($r) $r.primaryMetric.scoreConfidence=$badInterval }
    }
}
Mutated-Check 'missing-confidence' 'Control-full' { param($m,$d)
    Mutate-FirstResult $m $d { param($r) $r.primaryMetric.Remove('scoreConfidence') }
}
foreach ($intervalCase in @(
        @{name='smoke-nan-confidence';seed='Control-smoke';value=@('NaN','NaN')},
        @{name='negative-confidence-bound';seed='Control-full';value=@(-10,210)},
        @{name='zero-width-confidence';seed='Control-full';value=@(100,100)})) {
    $dir = "$root/$($intervalCase.name)"
    Copy-Item -LiteralPath $seeds[$intervalCase.seed] -Destination $dir -Recurse
    $m = Get-Content "$dir/comparison.json" -Raw | ConvertFrom-Json -AsHashtable
    Mutate-FirstResult $m $dir { param($r) $r.primaryMetric.scoreConfidence=$intervalCase.value }
    Run-Check $intervalCase.name $dir $true 1 8
    $summary = Get-Content "$root/$($intervalCase.name).summary.json" -Raw | ConvertFrom-Json
    $actual = $summary.cells[0].stats.baselineA.forks[0].confidenceInterval
    if (($actual -join ',') -cne ($intervalCase.value -join ',')) { throw 'Confidence interval was not preserved.' }
}
Mutated-Check 'smoke-mixed-nan-confidence' 'Control-smoke' { param($m,$d)
    Mutate-FirstResult $m $d { param($r) $r.primaryMetric.scoreConfidence=@('NaN',110) }
}

$short = New-Fixture 'missing-reference-cells' 'Reference' $false $true
Run-Check 'missing-reference-cells' $short $false
$shortDrain = New-Fixture 'missing-drain-cell' 'Drain' $false $true
Run-Check 'missing-drain-cell' $shortDrain $false
Mutated-Check 'duplicate-cell' 'Reference-full' { param($m) $m.cells[1] = $m.cells[0] }
Mutated-Check 'reordered-cells' 'Reference-full' { param($m) $a=$m.cells[0];$m.cells[0]=$m.cells[1];$m.cells[1]=$a }
Mutated-Check 'renamed-cell' 'Reference-full' { param($m) $m.cells[0].name='Pool-1-2' }
Mutated-Check 'changed-filter' 'Reference-full' { param($m) $m.cells[0].filter='.*' }
Mutated-Check 'changed-parameters' 'Reference-full' { param($m) $m.cells[0].parameters=@('-p','workers=1','-p','tokens=1000') }
Mutated-Check 'removed-parameter' 'Reference-full' { param($m) $m.cells[0].parameters=@('-p','workers=1') }
Mutated-Check 'reordered-labels' 'Control-full' { param($m) $a=$m.order[0];$m.order[0]=$m.order[1];$m.order[1]=$a }
Mutated-Check 'missing-label-rounds' 'Control-full' { param($m) $m.order=@('baselineA','baselineB','LBQ','LBQ','baselineB','baselineA');$m.expectedRuns=6;$m.completedRuns=6 }
Mutated-Check 'unknown-study' 'Reference-full' { param($m) $m.study='Unspecified' }
Mutated-Check 'unknown-kind' 'Reference-full' { param($m) $m.kind='custom-complete' }
Mutated-Check 'wrong-kind-for-study' 'Control-full' { param($m) $m.kind='interleaved-reference-measurement' }
Mutated-Check 'smoke-promoted-to-reference' 'Reference-smoke' { param($m) $m.kind='interleaved-reference-measurement' }
Mutated-Check 'control-smoke-promoted-to-diagnostic' 'Control-smoke' { param($m,$d)
    $m.kind='diagnostic-not-acceptance-evidence'
    foreach ($manifest in Get-ChildItem -LiteralPath $d -Recurse -File -Filter manifest.json) {
        $r=Get-Content -LiteralPath $manifest.FullName -Raw | ConvertFrom-Json -AsHashtable
        $r.kind=$m.kind
        Write-Json $r $manifest.FullName
    }
}
Mutated-Check 'reference-labeled-as-smoke' 'Reference-full' { param($m) $m.kind='smoke-not-performance-evidence' }
Mutated-Check 'run-kind-mismatch' 'Control-full' { param($m,$d)
    $p="$d/$($m.cells[0].name)-0-$($m.order[0])/manifest.json"
    $r=Get-Content $p -Raw | ConvertFrom-Json -AsHashtable;$r.kind='smoke-not-performance-evidence';Write-Json $r $p
}
Mutated-Check 'run-study-mismatch' 'Control-full' { param($m,$d)
    $p="$d/$($m.cells[0].name)-0-$($m.order[0])/manifest.json"
    $r=Get-Content $p -Raw | ConvertFrom-Json -AsHashtable;$r.study='Reference';Write-Json $r $p
}
Mutated-Check 'wrong-benchmark-package' 'Control-full' { param($m,$d)
    Mutate-FirstResult $m $d { param($r) $r.benchmark='another.package.QueueTransferBenchmark.producers8' }
}
Mutated-Check 'wrong-jmh-threads' 'Control-full' { param($m,$d) Mutate-FirstResult $m $d { param($r) $r.threads=1 } }
Mutated-Check 'wrong-jmh-iterations' 'Control-full' { param($m,$d) Mutate-FirstResult $m $d { param($r) $r.measurementIterations=1 } }
Mutated-Check 'wrong-jmh-warmup' 'Control-full' { param($m,$d) Mutate-FirstResult $m $d { param($r) $r.warmupIterations=3 } }
# Fixed protocol numbers must not be accepted through PowerShell coercion.
foreach ($numericField in @('threads','forks','warmupIterations','measurementIterations',
        'exitCode','round','expectedRuns','completedRuns')) {
    foreach ($numericFault in @('string','boolean','array','null','missing','fraction')) {
        Mutated-Check "numeric-$numericField-$numericFault" 'Control-full' { param($m,$d)
            $mutateNumber = { param($record)
                $value = $record[$numericField]
                switch ($numericFault) {
                    'string' { $record[$numericField]=[string]$value }
                    'boolean' { $record[$numericField]=[bool]$value }
                    'array' { $record[$numericField]=@($value) }
                    'null' { $record[$numericField]=$null }
                    'missing' { $record.Remove($numericField) }
                    'fraction' { $record[$numericField]=$value + 0.25 }
                }
            }
            if ($numericField -in @('expectedRuns','completedRuns')) {
                & $mutateNumber $m
            } elseif ($numericField -in @('exitCode','round')) {
                $p="$d/$($m.cells[0].name)-0-$($m.order[0])/manifest.json"
                $record=Get-Content $p -Raw | ConvertFrom-Json -AsHashtable
                & $mutateNumber $record
                Write-Json $record $p
            } else {
                Mutate-FirstResult $m $d $mutateNumber
            }
        } -ExpectedError 'Comparison is incomplete|Run status, identity|Unexpected JMH metric|JMH execution settings'
    }
}
foreach ($batchField in @('warmupBatchSize','measurementBatchSize')) {
    foreach ($batchFault in @('string','boolean','array','null','missing','zero','two','fraction')) {
        Mutated-Check "batch-$batchField-$batchFault" 'Control-full' { param($m,$d)
            Mutate-FirstResult $m $d { param($r)
                switch ($batchFault) {
                    'string' { $r[$batchField]='1' }
                    'boolean' { $r[$batchField]=$true }
                    'array' { $r[$batchField]=@(1) }
                    'null' { $r[$batchField]=$null }
                    'missing' { $r.Remove($batchField) }
                    'zero' { $r[$batchField]=0 }
                    'two' { $r[$batchField]=2 }
                    'fraction' { $r[$batchField]=1.5 }
                }
            }
        } -ExpectedError 'JMH execution settings mismatch'
    }
}
Mutated-Check 'wrong-jmh-workers' 'Control-full' { param($m,$d) Mutate-FirstResult $m $d { param($r) $r.params.workers='8' } }
Mutated-Check 'wrong-jmh-tokens' 'Reference-full' { param($m,$d) Mutate-FirstResult $m $d { param($r) $r.params.tokens='1000' } }
Mutated-Check 'extra-jmh-parameter' 'Control-full' { param($m,$d) Mutate-FirstResult $m $d { param($r) $r.params.tokens='0' } }
Mutated-Check 'missing-jmh-parameter' 'Reference-full' { param($m,$d) Mutate-FirstResult $m $d { param($r) $r.params.Remove('tokens') } }
Mutated-Check 'wrong-jmh-collision' 'Drain-full' { param($m,$d) Mutate-FirstResult $m $d { param($r) $r.params.collision='true' } }

foreach ($artifactLabel in @('baseline','candidate')) {
    foreach ($bindingFault in @('jar-hash','failed-exit','missing-exit','failed-status')) {
        Mutated-Check "source-binding-$artifactLabel-$bindingFault" 'Control-full' { param($m,$d)
            $p = "$d/artifacts/$artifactLabel-manifest.json"
            $binding = Get-Content $p -Raw | ConvertFrom-Json -AsHashtable
            switch ($bindingFault) {
                'jar-hash' { $binding.jar.Hash = '0' * 64 }
                'failed-exit' { $binding.exitCode = 1 }
                'missing-exit' { $binding.Remove('exitCode') }
                'failed-status' { $binding.status = 'failed' }
            }
            Write-Json $binding $p
            # Rebind the outer digest to exercise internal consistency, not tamper detection.
            $m.inputs[$artifactLabel].manifestSha256 = (Get-FileHash $p).Hash
        }
    }
}

$existing = "$root/existing-output.json"
Set-Content -LiteralPath $existing -Value 'preserve this existing output'
$before = (Get-FileHash -LiteralPath $existing).Hash
$rejected = $false
try { & $Summarizer -ResultDirectory $seeds['Control-full'] -OutputFile $existing *> "$root/existing-output.log" }
catch { $rejected = $true; Add-Content -LiteralPath "$root/existing-output.log" -Value $_.Exception.Message }
if (!$rejected -or (Get-FileHash -LiteralPath $existing).Hash -ne $before) { throw 'FAIL: existing output preservation' }
$checks.Add([ordered]@{name='existing-output-preserved';result='PASS';expected='rejected';sha256=$before})
Write-Output 'PASS: existing-output-preserved'
Write-Json @{kind='synthetic-regression-not-performance-evidence';summarizerSha256=(Get-FileHash $Summarizer).Hash;
    checks=@($checks)} "$root/validation.json"
