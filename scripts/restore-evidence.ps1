param(
    [Parameter(Mandatory)][string]$Experiment,
    [string]$Archive,
    [string]$Destination,
    [string]$Manifest = (Join-Path $PSScriptRoot '../docs/baselines/archive-manifest.json')
)
$ErrorActionPreference = 'Stop'
$repo = [IO.Path]::GetFullPath((Join-Path $PSScriptRoot '..'))
$metadata = Get-Content -LiteralPath $Manifest -Raw | ConvertFrom-Json
if ($metadata.schemaVersion -ne 1) { throw 'Unsupported evidence manifest version.' }
$known = @($metadata.experiments | Where-Object { $_.id -ceq $Experiment })
if ($known.Count -ne 1) { throw "Unknown experiment: $Experiment" }
if (!$Archive) {
    $Archive = Join-Path $repo ('work/archives/' + [IO.Path]::GetFileNameWithoutExtension($metadata.archiveFile) + '/' + $metadata.archiveFile)
}
if (!(Test-Path -LiteralPath $Archive -PathType Leaf)) {
    throw "Evidence archive is not included in Git. Supply -Archive with the path to $($metadata.archiveFile)."
}
if ((Get-FileHash -LiteralPath $Archive -Algorithm SHA256).Hash -cne $metadata.archiveSha256) {
    throw 'Evidence archive SHA-256 mismatch.'
}
if (!$Destination) { $Destination = Join-Path $repo "work/restored-evidence/$Experiment" }
$Destination = [IO.Path]::GetFullPath($Destination)
if (Test-Path -LiteralPath $Destination) { throw 'Destination must be a new directory; existing evidence is never overwritten.' }
$prefix = "docs/baselines/$Experiment/"
$files = @($metadata.files | Where-Object { $_.path.StartsWith($prefix, [StringComparison]::Ordinal) })
if ($files.Count -ne $known[0].files) { throw 'Experiment manifest file count mismatch.' }
$zip = [IO.Compression.ZipFile]::OpenRead((Resolve-Path -LiteralPath $Archive).Path)
try {
    # Validate every selected destination before creating any output.
    $targets = @{}
    foreach ($file in $files) {
        $relative = $file.path.Substring($prefix.Length)
        $target = [IO.Path]::GetFullPath((Join-Path $Destination $relative))
        if (!$target.StartsWith($Destination + [IO.Path]::DirectorySeparatorChar, [StringComparison]::OrdinalIgnoreCase) -or $targets.ContainsKey($target)) {
            throw 'Invalid or duplicate evidence destination.'
        }
        $entry = $zip.GetEntry($file.path)
        if (!$entry -or $entry.Length -ne $file.bytes) { throw "Missing or invalid archive entry: $($file.path)" }
        $targets[$target] = @{entry=$entry;file=$file}
    }
    New-Item -ItemType Directory -Path $Destination -ErrorAction Stop | Out-Null
    foreach ($target in $targets.Keys) {
        $record = $targets[$target]
        [IO.Directory]::CreateDirectory([IO.Path]::GetDirectoryName($target)) | Out-Null
        $inputStream = $record.entry.Open()
        try {
            $outputStream = [IO.File]::Open($target, [IO.FileMode]::CreateNew, [IO.FileAccess]::Write)
            try { $inputStream.CopyTo($outputStream) } finally { $outputStream.Dispose() }
        } finally { $inputStream.Dispose() }
        if ((Get-FileHash -LiteralPath $target -Algorithm SHA256).Hash -cne $record.file.sha256) {
            throw "Restored file SHA-256 mismatch: $target. The partial destination was retained for inspection."
        }
    }
} finally { $zip.Dispose() }
[pscustomobject]@{experiment=$Experiment;files=$files.Count;destination=$Destination;archiveSha256=$metadata.archiveSha256;verified=$true}
