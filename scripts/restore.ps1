<#
.SYNOPSIS
Puts back a backup made by .\scripts\backup.ps1 (or scripts/backup.sh), with DataMine stopped.

.DESCRIPTION
  .\scripts\restore.ps1 backups\datamine-20261221-023000
  .\scripts\restore.ps1 latest          the newest backup in backups (DATAMINE_BACKUP_DIR)

Its four databases and its key file replace those in the data folder. What was there is moved aside first, to
<data folder>\before-restore-<date>-<time>, and is never deleted. Then start DataMine: each service brings a database
from an older version up to date. Docker's backups are restored by the backup service (docs\SETUP.md).
#>
param([Parameter(Position = 0)][string]$Backup)
$ErrorActionPreference = 'Stop'
. (Join-Path $PSScriptRoot 'lib.ps1')

Import-EnvFile
$Data = if ($env:DATAMINE_DATA_DIR) { $env:DATAMINE_DATA_DIR } else { Join-Path $Runtime 'data' }
$Backups = Get-BackupDir

if (-not $Backup) {
    Stop-WithError 'Which backup? .\scripts\restore.ps1 <folder>, or latest (.\scripts\backup.ps1 -List shows them)'
}
if ($Backup -eq 'latest') {
    $all = @(if (Test-Path -LiteralPath $Backups) {
            Get-ChildItem -LiteralPath $Backups -Directory -Filter 'datamine-*' | Sort-Object Name
        })
    if (-not $all.Count) { Stop-WithError "There is no backup in $Backups" }
    $from = $all[-1].FullName
} else {
    $from = $Backup.TrimEnd('\', '/')
}
if (-not (Test-Path -LiteralPath $from -PathType Container)) { Stop-WithError "There is no folder $from" }
foreach ($db in $DataServices.Values) {
    if (-not (Test-Path -LiteralPath (Join-Path $from "$db.mv.db"))) {
        Stop-WithError "$from has no $db.mv.db: it is not a backup made by .\scripts\backup.ps1 (Docker's backups are restored by its backup service)"
    }
}
foreach ($s in $Services) {
    if ((Get-RunningPid $s.Name) -or (Test-PortInUse $s.Port)) {
        Stop-WithError "DataMine is running ($($s.Name) on port $($s.Port)): stop it first with .\scripts\stop.ps1"
    }
}

Write-Title "Restoring $(Split-Path -Leaf $from)"
New-Item -ItemType Directory -Force -Path $Data | Out-Null
$keys = if ($env:DATAMINE_KEY_FILE) { $env:DATAMINE_KEY_FILE } else { Join-Path $Data 'datamine.keys' }
$backupKeys = Join-Path $from 'datamine.keys'
# First the backup's files beside the current ones (.part): stopped while copying, nothing has changed yet
foreach ($db in $DataServices.Values) {
    Copy-Item -LiteralPath (Join-Path $from "$db.mv.db") -Destination (Join-Path $Data "$db.mv.db.part") -Force
}
if (Test-Path -LiteralPath $backupKeys) {
    New-Item -ItemType Directory -Force -Path (Split-Path -Parent $keys) | Out-Null
    Copy-Item -LiteralPath $backupKeys -Destination "$keys.part" -Force
    if (-not $OnWindows) { chmod 600 "$keys.part" }
}

# Then what is there goes aside, and the copies take its place
$aside = Join-Path $Data ('before-restore-' + (Get-Date -Format 'yyyyMMdd-HHmmss'))
New-Item -ItemType Directory -Force -Path $aside | Out-Null
$moved = $false
foreach ($entry in $DataServices.GetEnumerator()) {
    $db = $entry.Value
    foreach ($file in "$db.mv.db", "$db.trace.db") {
        $path = Join-Path $Data $file
        if (Test-Path -LiteralPath $path) {
            Move-Item -LiteralPath $path -Destination $aside
            $moved = $true
        }
    }
    Move-Item -LiteralPath (Join-Path $Data "$db.mv.db.part") -Destination (Join-Path $Data "$db.mv.db")
    Write-Ok "$($entry.Key): $db.mv.db"
}
if (Test-Path -LiteralPath "$keys.part") {
    if (Test-Path -LiteralPath $keys) {
        Move-Item -LiteralPath $keys -Destination $aside
        $moved = $true
    }
    Move-Item -LiteralPath "$keys.part" -Destination $keys
    Write-Ok "the key file ($keys)"
} else {
    Write-Warn 'The backup has no key file: start DataMine with the keys it was made with (DATAMINE_*_KEY or their _FILE).'
}

if ($moved) { Write-Info "What was there before is in $aside" } else { Remove-Item -LiteralPath $aside }
Write-Ok 'Restored. Start DataMine: .\scripts\start.ps1'
