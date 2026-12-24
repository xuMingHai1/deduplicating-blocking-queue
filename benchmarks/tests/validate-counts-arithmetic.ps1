param([Parameter(Mandatory)][string]$SourceDirectory,
      [Parameter(Mandatory)][string]$OutputDirectory,
      [string]$Checker = (Join-Path $PSScriptRoot 'validate-counts-fork.ps1'))
$ErrorActionPreference = 'Stop'
if (Test-Path -LiteralPath $OutputDirectory) { throw 'Output directory must be new' }
New-Item -ItemType Directory $OutputDirectory | Out-Null
& $Checker $SourceDirectory
# Decimal strings are independent exact expected values, not the checker's arithmetic.
$cases = @(
    @{ Name='above-double-precision'; Calls='70368744177665'; Total='9007199254741120'; Reject=$false },
    @{ Name='near-long-limit'; Calls='72057594037927935'; Total='9223372036854775680'; Reject=$false },
    @{ Name='off-by-one'; Calls='72057594037927935'; Total='9223372036854775681'; Reject=$true },
    @{ Name='product-overflow'; Calls='72057594037927936'; Total='9223372036854775807'; Reject=$true },
    @{ Name='sum-overflow'; Calls='9223372036854775807'; Total='9223372036854775807'; Reject=$true }
)
foreach ($case in $cases) {
    $destination = Join-Path $OutputDirectory $case.Name
    Copy-Item -LiteralPath $SourceDirectory -Destination $destination -Recurse
    foreach ($file in Get-ChildItem $destination -Filter 'oracle-*.tsv') {
        $fields = (Get-Content $file.FullName).Split("`t")
        $fields[3] = $case.Calls
        Set-Content $file.FullName ($fields -join "`t")
    }
    foreach ($file in Get-ChildItem $destination -Filter 'counts-*.tsv') {
        $lines = @(Get-Content $file.FullName)
        for ($i=1; $i -lt $lines.Count; $i++) {
            $fields = $lines[$i].Split("`t")
            $fields[5] = '64'
            $fields[6] = $case.Total
            $lines[$i] = $fields -join "`t"
        }
        Set-Content $file.FullName $lines
    }
    $failure = $null
    try { & $Checker $destination | Out-Null } catch { $failure = $_.Exception.Message }
    if ($case.Reject) {
        if (!$failure -or !$failure.StartsWith('Independent total mismatch:')) {
            throw "Case $($case.Name) expected exact total rejection, got '$failure'"
        }
    } elseif ($failure) { throw "Case $($case.Name) unexpectedly rejected: $failure" }
    "PASS $($case.Name) reject=$($case.Reject)"
}
