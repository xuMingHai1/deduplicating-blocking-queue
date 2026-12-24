param([Parameter(Mandatory)][string]$SourceDirectory,
      [Parameter(Mandatory)][string]$OutputDirectory)
$ErrorActionPreference = 'Stop'
$checker = Join-Path $PSScriptRoot 'validate-counts-fork.ps1'
if (Test-Path -LiteralPath $OutputDirectory) { throw 'Output directory must be new' }
New-Item -ItemType Directory -Path $OutputDirectory | Out-Null
& $checker -Directory $SourceDirectory
$cases = @('orphan', 'extra-counts', 'extra-oracle', 'unknown', 'nested', 'wrong-id')
foreach ($case in $cases) {
    $destination = Join-Path $OutputDirectory $case
    Copy-Item -LiteralPath $SourceDirectory -Destination $destination -Recurse
    $count = Get-ChildItem -LiteralPath $destination -Filter 'counts-*.tsv' | Select-Object -First 1
    $oracle = Get-ChildItem -LiteralPath $destination -Filter 'oracle-*.tsv' | Select-Object -First 1
    $suffix = [guid]::NewGuid().ToString()
    switch ($case) {
        'orphan' { Copy-Item $oracle.FullName (Join-Path $destination "oracle-999999999-$suffix.tsv"); $expected = 'Orphan oracle file:' }
        'extra-counts' { Copy-Item $count.FullName (Join-Path $destination "counts-999999999-$suffix.tsv"); $expected = 'Expected two fork output files' }
        'extra-oracle' { Copy-Item $oracle.FullName (Join-Path $destination "oracle-$($oracle.Name.Split('-')[1])-$suffix.tsv"); $expected = 'Expected two thread records per iteration' }
        'unknown' { Set-Content (Join-Path $destination 'foreign.tsv') 'foreign'; $expected = 'Unexpected output entry:' }
        'nested' { New-Item -ItemType Directory (Join-Path $destination 'foreign') | Out-Null; $expected = 'Unexpected output entry:' }
        'wrong-id' {
            $rows = @(Import-Csv $count.FullName -Delimiter "`t")
            $rows[0].benchmarkIdBase64 = [Convert]::ToBase64String([Text.Encoding]::UTF8.GetBytes('foreign-Throughput'))
            $rows | Export-Csv $count.FullName -Delimiter "`t" -NoTypeInformation
            $expected = 'Wrong benchmark ID'
        }
    }
    $failure = $null
    try { & $checker -Directory $destination | Out-Null } catch { $failure = $_.Exception.Message }
    if (!$failure -or !$failure.StartsWith($expected)) { throw "Case $case expected '$expected', got '$failure'" }
    "PASS rejected $case : $failure"
}
