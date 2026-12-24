param([Parameter(Mandatory)][string]$Directory)
$ErrorActionPreference = 'Stop'
function Read-CountRecords($Path, [switch]$Oracle) {
    $lines = @(Get-Content -LiteralPath $Path)
    $columns = if ($Oracle) { @('iteration','type','thread','calls') } else {
        @('iteration','type','benchmarkIdBase64','threads','opsPerInvocation','measuredOps','allOps')
    }
    $expectedLines = if ($Oracle) { 1 } else { 4 }
    if ($lines.Count -ne $expectedLines) { throw "TSV row count mismatch: $Path" }
    foreach ($line in $lines) {
        if ($line.Split("`t").Count -ne $columns.Count) { throw "TSV field count mismatch: $Path" }
    }
    $records = if ($Oracle) { @($lines | ConvertFrom-Csv -Delimiter "`t" -Header $columns) } else {
        @($lines | ConvertFrom-Csv -Delimiter "`t")
    }
    if (($records[0].PSObject.Properties.Name -join "`t") -cne ($columns -join "`t")) {
        throw "TSV header mismatch: $Path"
    }
    $numeric = if ($Oracle) { @('iteration','thread','calls') } else {
        @('iteration','threads','opsPerInvocation','measuredOps','allOps')
    }
    foreach ($record in $records) {
        foreach ($column in $numeric) {
            if ($record.$column -cnotmatch '^(0|[1-9][0-9]*)$') { throw "TSV integer format mismatch: $Path" }
            [long]$parsed = 0
            if (![long]::TryParse($record.$column, [ref]$parsed)) { throw "TSV integer overflow: $Path" }
        }
    }
    $records
}
$entries = @(Get-ChildItem -LiteralPath $Directory -Force)
$namePattern = '^(counts|oracle)-([1-9][0-9]*)-[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}\.tsv$'
foreach ($entry in $entries) {
    if ($entry.PSIsContainer -or $entry.Name -cnotmatch $namePattern) {
        throw "Unexpected output entry: $($entry.Name)"
    }
}
$files = @(Get-ChildItem -LiteralPath $Directory -Filter 'counts-*.tsv')
if ($files.Count -ne 2) { throw 'Expected two fork output files' }
$forkIds = @($files | ForEach-Object { $_.Name.Split('-')[1] })
foreach ($entry in $entries) {
    if ($entry.Name.StartsWith('oracle-') -and $entry.Name.Split('-')[1] -notin $forkIds) {
        throw "Orphan oracle file: $($entry.Name)"
    }
}
$pids = @{}
foreach ($file in $files) {
    $forkId = $file.Name.Split('-')[1]
    if ($pids.ContainsKey($forkId)) { throw 'Fork PID reused' }
    $pids[$forkId] = $true
    $rows = @(Read-CountRecords $file.FullName)
    if ($rows.Count -ne 3) { throw 'Expected three iteration callbacks' }
    $oracleFiles = @(Get-ChildItem -LiteralPath $Directory -Filter "oracle-$forkId-*.tsv")
    if ($oracleFiles.Count -ne 6) { throw 'Expected two thread records per iteration' }
    $oracle = @($oracleFiles | ForEach-Object {
        Read-CountRecords $_.FullName -Oracle
    })
    for ($i = 1; $i -le 3; $i++) {
        $row = $rows[$i - 1]
        $expectedType = if ($i -eq 1) { 'WARMUP' } else { 'MEASUREMENT' }
        $id = [Text.Encoding]::UTF8.GetString([Convert]::FromBase64String($row.benchmarkIdBase64))
        if ($id -ne 'io.github.xuminghai1.concurrent.benchmarks.IterationCountsForkFixture.batch-Throughput') { throw 'Wrong benchmark ID' }
        if ([int]$row.iteration -ne $i -or $row.type -ne $expectedType -or $row.threads -ne '2' -or $row.opsPerInvocation -ne '64') { throw 'Callback metadata mismatch' }
        $threads = @($oracle | Where-Object { [int]$_.iteration -eq $i })
        if ($threads.Count -ne 2 -or (@($threads.thread | Sort-Object -Unique) -join ',') -ne '0,1') { throw 'Thread coverage mismatch' }
        # PowerShell promotes overflowing Int64 arithmetic to double. Keep the
        # independent oracle exact, including totals outside the metadata range.
        [System.Numerics.BigInteger]$calls = 0
        foreach ($thread in $threads) {
            if ($thread.type -ne $expectedType -or [long]$thread.calls -le 0) { throw 'Invalid oracle' }
            $calls += [long]$thread.calls
        }
        [long]$all = $row.allOps
        [long]$measured = $row.measuredOps
        if ([System.Numerics.BigInteger]$all -ne $calls * 64) { throw "Independent total mismatch: $all versus $calls * 64" }
        if ($measured -le 0 -or $measured -gt $all -or $measured % 64 -ne 0) { throw 'Measured count bounds/normalization mismatch' }
        "PASS fork=$forkId iteration=$i type=$expectedType allOps=$all measuredOps=$measured"
    }
}
