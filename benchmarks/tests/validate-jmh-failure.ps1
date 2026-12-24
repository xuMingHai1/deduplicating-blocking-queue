param(
    [Parameter(Mandatory)] [string]$JavaExecutable,
    [Parameter(Mandatory)] [string]$ResultDirectory
)
$ErrorActionPreference = 'Stop'
$repo = Split-Path (Split-Path $PSScriptRoot -Parent) -Parent
if (Test-Path -LiteralPath $ResultDirectory) { throw 'ResultDirectory must be new.' }
$root = (New-Item -ItemType Directory -Path $ResultDirectory).FullName
$java = (Get-Command $JavaExecutable).Source
$bin = Split-Path $java -Parent
$sandbox = "$root/isolated"
foreach ($dir in @('queue','examples','benchmarks/target','benchmarks/tools','classes')) {
    New-Item -ItemType Directory -Path "$sandbox/$dir" -Force | Out-Null
}
Copy-Item "$repo/benchmarks/run.ps1","$repo/benchmarks/compare.ps1" "$sandbox/benchmarks"
Copy-Item "$repo/benchmarks/tools/Invoke-BoundedProcess.ps1","$repo/benchmarks/tools/Get-ComparisonProtocol.ps1" "$sandbox/benchmarks/tools"
Set-Content "$sandbox/pom.xml" '<project><!-- isolated diagnostic --></project>'
$originalJar = "$repo/benchmarks/target/benchmarks.jar"
$before = (Get-FileHash $originalJar).Hash
$jar = "$sandbox/benchmarks/target/benchmarks.jar"
Copy-Item $originalJar $jar
$processor = "$repo/work/m2/org/openjdk/jmh/jmh-generator-annprocess/1.37/jmh-generator-annprocess-1.37.jar"
Copy-Item "$PSScriptRoot/FailureQueueTransferBenchmark.java" "$sandbox/benchmarks"
& "$bin/javac.exe" -cp $jar -processorpath "$processor;$jar" -d "$sandbox/classes" "$sandbox/benchmarks/FailureQueueTransferBenchmark.java"
if ($LASTEXITCODE -ne 0) { throw 'Fixture compilation failed.' }
# Replace only the isolated JAR's benchmark inventory with the fixture inventory.
& "$bin/jar.exe" --update --file $jar -C "$sandbox/classes" .
if ($LASTEXITCODE -ne 0) { throw 'Fixture packaging failed.' }
$caught = $null
try {
    & "$sandbox/benchmarks/run.ps1" -JavaExecutable $java -Suite QueueTransferBenchmark -Smoke -MaxDurationSeconds 30 -ResultDirectory "$root/run" | Out-Null
} catch { $caught = $_.Exception.Message }
$m = Get-Content "$root/run/manifest.json" -Raw | ConvertFrom-Json
$log = Get-Content "$root/run/jmh.log" -Raw
if (!$caught -or $m.status -ne 'failed' -or $m.stopReason -ne 'jmh-failed' -or
    $m.process.ExitCode -eq 0 -or $m.process.TimedOut -or
    $log -notmatch 'intentional-real-jmh-fork-failure' -or $log -notmatch 'Fork: 1 of 1') {
    throw "Real fork failure not detected as expected: $caught"
}
$rejected = $null
try {
    & "$sandbox/benchmarks/compare.ps1" -BaselineJar $jar -CandidateJar $jar -BaselineManifest "$root/run/manifest.json" -CandidateManifest "$root/run/manifest.json" -JavaExecutable $java -Study Control -Smoke -ResultDirectory "$root/rejected-comparison" | Out-Null
} catch { $rejected = $_.Exception.Message }
if ($rejected -notmatch 'does not match a successful run.ps1 manifest' -or (Test-Path "$root/rejected-comparison")) {
    throw "Failed run was not rejected before comparison: $rejected"
}
if ((Get-FileHash $originalJar).Hash -ne $before) { throw 'Original JAR changed.' }
[ordered]@{
    result='PASS'; failure=$caught; comparisonRejection=$rejected
    originalJarSha256=$before; fixtureJarSha256=(Get-FileHash $jar).Hash
    elapsedMilliseconds=$m.elapsedMilliseconds; exitCode=$m.process.ExitCode
    resultsPresent=(Test-Path "$root/run/results.json")
    scope='One real failing JMH fork; no throughput or acceptance claim'
} | ConvertTo-Json | Set-Content "$root/validation.json"
Get-Content "$root/validation.json"
