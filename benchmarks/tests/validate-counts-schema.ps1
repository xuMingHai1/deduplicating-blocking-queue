param([Parameter(Mandatory)][string]$SourceDirectory,
      [Parameter(Mandatory)][string]$OutputDirectory)
$ErrorActionPreference = 'Stop'
$checker = Join-Path $PSScriptRoot 'validate-counts-fork.ps1'
if (Test-Path $OutputDirectory) { throw 'Output directory must be new' }
New-Item -ItemType Directory $OutputDirectory | Out-Null
& $checker $SourceDirectory
foreach ($case in @('extra-column','header','oracle-extra-row','oracle-extra-column','blank-row','missing-field','fractional','overflow')) {
    $destination = Join-Path $OutputDirectory $case
    Copy-Item $SourceDirectory $destination -Recurse
    $pattern = if ($case.StartsWith('oracle')) { 'oracle-*' } else { 'counts-*' }
    $file = Get-ChildItem $destination -Filter $pattern | Select-Object -First 1
    $lines = @(Get-Content $file.FullName)
    switch ($case) {
        'extra-column' { $lines = @($lines | ForEach-Object { "$_`textra" }); $expected='TSV field count mismatch:' }
        'header' { $lines[0]=$lines[0].Replace('allOps','foreign'); $expected='TSV header mismatch:' }
        'oracle-extra-row' { $lines += "99`tMEASUREMENT`t0`t1"; $expected='TSV row count mismatch:' }
        'oracle-extra-column' { $lines[0]+="`textra"; $expected='TSV field count mismatch:' }
        'blank-row' { $lines += ''; $expected='TSV row count mismatch:' }
        'missing-field' { $lines[1]=$lines[1].Substring(0,$lines[1].LastIndexOf("`t")); $expected='TSV field count mismatch:' }
        'fractional' { $lines[1]=$lines[1] -replace '^1\t', "1.0`t"; $expected='TSV integer format mismatch:' }
        'overflow' { $lines[1]=$lines[1] -replace '^1\t', "9223372036854775808`t"; $expected='TSV integer overflow:' }
    }
    Set-Content $file.FullName $lines
    $failure=$null
    try { & $checker $destination | Out-Null } catch { $failure=$_.Exception.Message }
    if (!$failure -or !$failure.StartsWith($expected)) { throw "Case $case expected $expected got $failure" }
    "PASS rejected $case : $failure"
}
