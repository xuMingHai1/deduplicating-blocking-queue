param(
    [Parameter(Mandatory)] [string]$BaselineJar,
    [Parameter(Mandatory)] [string]$BaselineManifest,
    [Parameter(Mandatory)] [string]$CandidateJar,
    [Parameter(Mandatory)] [string]$CandidateManifest,
    [ValidateSet('Reference','Control','Drain')] [string]$Study = 'Reference',
    [string]$JavaExecutable = 'java',
    [string]$ResultDirectory,
    [ValidateRange(6,1200)] [int]$MaxDurationSeconds = 1200,
    [switch]$Smoke
)
$ErrorActionPreference = 'Stop'
# ValidateSet accepts case-insensitive CLI values; persist the canonical protocol name.
$Study = @('Reference','Control','Drain') | Where-Object { $_ -eq $Study }
$budgetClock = [Diagnostics.Stopwatch]::StartNew()
# Reserve five seconds within the study budget for process/output cleanup.
$executionBudgetSeconds = $MaxDurationSeconds - 5
. (Join-Path $PSScriptRoot 'tools/Invoke-BoundedProcess.ps1')
. (Join-Path $PSScriptRoot 'tools/Get-ComparisonProtocol.ps1')
$repo = Split-Path $PSScriptRoot -Parent
$java = (Get-Command $JavaExecutable -ErrorAction Stop).Source
$inputs = @{}
foreach ($label in @('baseline','candidate')) {
    $jarPath = (Resolve-Path -LiteralPath $(if ($label -eq 'baseline') {$BaselineJar} else {$CandidateJar})).Path
    $manifestPath = (Resolve-Path -LiteralPath $(if ($label -eq 'baseline') {$BaselineManifest} else {$CandidateManifest})).Path
    $binding = Get-Content -LiteralPath $manifestPath -Raw | ConvertFrom-Json
    $hash = (Get-FileHash -LiteralPath $jarPath).Hash
    if ($binding.exitCode -ne 0 -or !$binding.jar.Hash -or $binding.jar.Hash -ne $hash) {
        throw "$label JAR does not match a successful run.ps1 manifest."
    }
    $inputs[$label] = [ordered]@{jar=$jarPath;manifest=$manifestPath;sha256=$hash}
}
if (!$ResultDirectory) {
    $ResultDirectory = Join-Path $repo ('benchmark-runs/compare-' + [DateTime]::UtcNow.ToString('yyyyMMdd-HHmmss-fff'))
}
if (Test-Path -LiteralPath $ResultDirectory) { throw 'ResultDirectory must be a new path.' }
New-Item -ItemType Directory -Path $ResultDirectory | Out-Null
$root = (Resolve-Path -LiteralPath $ResultDirectory).Path
$artifacts = Join-Path $root 'artifacts'
New-Item -ItemType Directory -Path $artifacts | Out-Null
foreach ($label in @('baseline','candidate')) {
    $inputArtifact = $inputs[$label]
    $frozenJar = Join-Path $artifacts "$label.jar"
    $frozenManifest = Join-Path $artifacts "$label-manifest.json"
    Copy-Item -LiteralPath $inputArtifact.jar -Destination $frozenJar
    Copy-Item -LiteralPath $inputArtifact.manifest -Destination $frozenManifest
    if ((Get-FileHash -LiteralPath $frozenJar).Hash -ne $inputArtifact.sha256) { throw 'JAR changed while copying.' }
    $frozenBinding = Get-Content -LiteralPath $frozenManifest -Raw | ConvertFrom-Json
    if ($frozenBinding.exitCode -ne 0 -or $frozenBinding.jar.Hash -ne $inputArtifact.sha256) { throw 'Manifest changed while copying.' }
    $inputArtifact.snapshot = $frozenJar
    $inputArtifact.manifestSnapshot = $frozenManifest
    $inputArtifact.manifestSha256 = (Get-FileHash -LiteralPath $frozenManifest).Hash
}
$protocol = Get-ComparisonProtocol -Study $Study -Smoke:$Smoke
$order = $protocol.order
$cells = $protocol.cells
$kind = $protocol.kind
$metadata = [ordered]@{kind=$kind;study=$Study;status='running';startedUtc=[DateTime]::UtcNow.ToString('o');
    java=$java;javaVersion=$null;os=[Environment]::OSVersion.ToString();
    processors=[Environment]::ProcessorCount;processorIdentifier=$env:PROCESSOR_IDENTIFIER;inputs=$inputs;
    order=$order;cells=$cells;expectedRuns=$order.Count*$cells.Count;completedRuns=0;
    maxDurationSeconds=$MaxDurationSeconds;cleanupReserveSeconds=5;stopReason=$null;
    protocolSha256=(Get-FileHash -LiteralPath (Join-Path $PSScriptRoot 'tools/Get-ComparisonProtocol.ps1')).Hash;
    processRunnerSha256=(Get-FileHash -LiteralPath (Join-Path $PSScriptRoot 'tools/Invoke-BoundedProcess.ps1')).Hash;
    runnerSha256=(Get-FileHash -LiteralPath $PSCommandPath).Hash}
$studyManifest = Join-Path $root 'comparison.json'
$metadata | ConvertTo-Json -Depth 12 | Set-Content -LiteralPath $studyManifest -Encoding utf8
try {
    $version = Invoke-BoundedProcess -FilePath $java -ArgumentList @('-version') `
        -StandardOutputPath "$root/java-version.log" -StandardErrorPath "$root/java-version-stderr.log" `
        -BudgetClock $budgetClock -TimeoutSeconds $executionBudgetSeconds
    $metadata.versionProcess = $version
    if ($version.StopReason -ne 'exited' -or $version.ExitCode -ne 0) {
        $metadata.stopReason = if ($version.StopReason -eq 'exited') {'java-version-failed'} else {$version.StopReason}
        throw "Java version probe failed: $($metadata.stopReason)"
    }
    $metadata.javaVersion = ((Get-Content -LiteralPath "$root/java-version.log","$root/java-version-stderr.log" -Raw) -join '').Trim()
    foreach ($cell in $cells) {
        for ($round=0; $round -lt $order.Count; $round++) {
            $label = $order[$round]
            $inputArtifact = $inputs[$(if ($label -eq 'candidate') {'candidate'} else {'baseline'})]
            if ((Get-FileHash -LiteralPath $inputArtifact.snapshot).Hash -ne $inputArtifact.sha256) { throw 'Snapshot JAR changed.' }
            $implementation = if ($label -eq 'LBQ') {'LBQ'} else {'DEDUP'}
            $dir = Join-Path $root "$($cell.name)-$round-$label"
            New-Item -ItemType Directory -Path "$dir/tmp" -Force | Out-Null
            $arguments = @("-Djava.io.tmpdir=$dir/tmp",'-jar',$inputArtifact.snapshot,$cell.filter) + $cell.parameters +
                @('-p',"implementation=$implementation",'-wi',[string]$protocol.warmupIterations,'-w','1s',
                '-i',[string]$protocol.measurementIterations,'-r',$protocol.measurementTime,'-f','1',
                '-foe','true','-rf','json','-rff',"$dir/results.json",'-o',"$dir/jmh.log")
            if ($Study -ne 'Drain') { $arguments += @('-prof','gc') }
            $run = [ordered]@{kind=$kind;study=$Study;cell=$cell.name;label=$label;round=$round;
                startedUtc=[DateTime]::UtcNow.ToString('o');arguments=$arguments;
                jar=[ordered]@{Path=$inputArtifact.snapshot;Hash=$inputArtifact.sha256};exitCode=$null;status='running'}
            $runManifest = Join-Path $dir 'manifest.json'
            $run | ConvertTo-Json -Depth 8 | Set-Content -LiteralPath $runManifest -Encoding utf8
            try {
                $execution = Invoke-BoundedProcess -FilePath $java -ArgumentList $arguments `
                    -StandardOutputPath "$dir/launcher.log" -StandardErrorPath "$dir/launcher-stderr.log" `
                    -BudgetClock $budgetClock -TimeoutSeconds $executionBudgetSeconds
                $run.process = $execution
                $run.exitCode = $execution.ExitCode
                if ($execution.StopReason -ne 'exited') {
                    $metadata.stopReason = $execution.StopReason
                    throw "JMH stopped: $($execution.StopReason): $dir"
                }
                if ($run.exitCode -ne 0) { throw "JMH failed: $dir" }
                $results=@(Get-Content -LiteralPath "$dir/results.json" -Raw | ConvertFrom-Json)
                if ($results.Count -ne 1 -or $results[0].params.implementation -ne $implementation) { throw 'Unexpected JMH result.' }
                if ((Get-FileHash -LiteralPath $inputArtifact.snapshot).Hash -ne $inputArtifact.sha256) { throw 'Snapshot JAR changed during execution.' }
                $run.status='complete'
                $metadata.completedRuns++
            } finally {
                if ($run.status -ne 'complete') { $run.status='failed' }
                $run.completedUtc=[DateTime]::UtcNow.ToString('o')
                $run.outputs=@(Get-ChildItem -LiteralPath $dir -File | Where-Object Name -ne 'manifest.json' | Get-FileHash | Select-Object Path,Hash)
                $run | ConvertTo-Json -Depth 8 | Set-Content -LiteralPath $runManifest -Encoding utf8
            }
            Write-Output "Completed $($metadata.completedRuns)/$($metadata.expectedRuns): $($cell.name) $label"
        }
    }
    if ($budgetClock.ElapsedMilliseconds -ge $executionBudgetSeconds * 1000L) {
        $metadata.stopReason='budget-exhausted-after-run'
        throw 'Study budget exhausted before completion.'
    }
    $metadata.status='complete'
    $metadata.stopReason='completed'
} catch {
    $metadata.status='failed'
    if (!$metadata.stopReason) { $metadata.stopReason='error' }
    $metadata.error=$_.Exception.Message
    throw
} finally {
    $metadata.elapsedMilliseconds=$budgetClock.ElapsedMilliseconds
    $metadata.completedUtc=[DateTime]::UtcNow.ToString('o')
    $metadata.outputs=@(Get-ChildItem -LiteralPath $root -File | Where-Object Name -ne 'comparison.json' | Get-FileHash | Select-Object Path,Hash)
    $metadata | ConvertTo-Json -Depth 12 | Set-Content -LiteralPath $studyManifest -Encoding utf8
}
Write-Output "Comparison: $root"
