<#
.SYNOPSIS
A backup of DataMine while it runs: each service copies its own H2 database, and the key file goes beside them.

.DESCRIPTION
  .\scripts\backup.ps1           a backup now (DataMine running, started by .\scripts\start.ps1)
  .\scripts\backup.ps1 -List     the backups there are

Nothing stops and nobody waits. Into backups\datamine-<date>-<time> (DATAMINE_BACKUP_DIR); the newest
DATAMINE_BACKUP_KEEP (7) are kept. What the clean-ups archived is collected in backups\archive.
Put one back with .\scripts\restore.ps1. With Docker, the backup service of compose.yml makes them (docs\SETUP.md).

Each night, with Task Scheduler (one line):
  schtasks /Create /TN "DataMine backup" /SC DAILY /ST 02:30
    /TR "powershell -ExecutionPolicy Bypass -File C:\path\to\DataMine\scripts\backup.ps1"
#>
param([switch]$List)
$ErrorActionPreference = 'Stop'
. (Join-Path $PSScriptRoot 'lib.ps1')

Import-EnvFile
$Data = if ($env:DATAMINE_DATA_DIR) { $env:DATAMINE_DATA_DIR } else { Join-Path $Runtime 'data' }
$Backups = Get-BackupDir
$keepText = if ($env:DATAMINE_BACKUP_KEEP) { $env:DATAMINE_BACKUP_KEEP } else { '7' }
if ($keepText -notmatch '^\d+$' -or [int]$keepText -lt 1) {
    Stop-WithError "DATAMINE_BACKUP_KEEP is '$keepText': write how many backups to keep, 1 or more"
}
$Keep = [int]$keepText

# Oldest first: the names sort by time.
function Get-Backups([string]$Folder) {
    if (-not (Test-Path -LiteralPath $Folder)) { return @() }
    return @(Get-ChildItem -LiteralPath $Folder -Directory -Filter 'datamine-*' | Sort-Object Name)
}

function Get-Size([string]$Folder) {
    $bytes = (Get-ChildItem -LiteralPath $Folder -Recurse -File | Measure-Object -Property Length -Sum).Sum
    if ($bytes -ge 1MB) { return '{0:N1} MB' -f ($bytes / 1MB) }
    return '{0:N0} KB' -f ($bytes / 1KB)
}

if ($List) {
    Write-Title "Backups in $Backups"
    $all = Get-Backups $Backups
    if (-not $all.Count) { Write-Info "No backups in $Backups yet." }
    foreach ($b in $all) { Write-Host "  $($b.Name)  $(Get-Size $b.FullName)" }
    exit 0
}

# The key every service checks on /internal/... calls: the environment, its _FILE, or the key file.
function Get-InternalKey {
    if ($env:DATAMINE_INTERNAL_KEY) { return $env:DATAMINE_INTERNAL_KEY }
    if ($env:DATAMINE_INTERNAL_KEY_FILE) { return (Get-Content -LiteralPath $env:DATAMINE_INTERNAL_KEY_FILE -Raw).Trim() }
    $file = if ($env:DATAMINE_KEY_FILE) { $env:DATAMINE_KEY_FILE } else { Join-Path $Data 'datamine.keys' }
    if (-not (Test-Path -LiteralPath $file)) { Stop-WithError "Cannot read the key file ${file}: is DataMine started from this folder?" }
    foreach ($line in Get-Content -LiteralPath $file) {
        if ($line -match '^internal-key=(.+)$') { return $Matches[1].Trim() }
    }
    return $null
}

# POST /internal/backup to one service: its answer (folder, file, bytes), or it stops with the service's reason.
function Invoke-Backup([string]$Service, [int]$Port, [string]$Name) {
    $request = @{
        Method          = 'Post'
        Uri             = "http://127.0.0.1:$Port/internal/backup?name=$Name"
        Headers         = @{ 'X-Internal-Key' = $InternalKey }
        TimeoutSec      = 600
        UseBasicParsing = $true
    }
    try {
        return Invoke-RestMethod @request
    } catch {
        $detail = $_.ErrorDetails.Message
        try { $parsed = $detail | ConvertFrom-Json; if ($parsed.detail) { $detail = $parsed.detail } } catch { }
        if (-not $detail) { $detail = $_.Exception.Message }
        Stop-WithError "$Service could not make its copy: $detail"
    }
}

Write-Title 'Backing up DataMine'
$ports = @{}
foreach ($s in $Services) { $ports[$s.Name] = $s.Port }
foreach ($svc in $DataServices.Keys) {
    if (-not (Test-Healthy $ports[$svc])) {
        Stop-WithError "$svc is not running on port $($ports[$svc]): start DataMine (.\scripts\start.ps1), or with DataMine stopped copy the folder $Data"
    }
}
$InternalKey = Get-InternalKey
if (-not $InternalKey) { Stop-WithError 'No internal key found (DATAMINE_INTERNAL_KEY, its _FILE, or the key file)' }

$name = 'datamine-' + (Get-Date -Format 'yyyyMMdd-HHmmss')
$folder = $null
foreach ($svc in $DataServices.Keys) {
    $answer = Invoke-Backup $svc $ports[$svc] $name
    $folder = $answer.folder
    Write-Ok "${svc}: $($answer.file) ($([math]::Floor([double]$answer.bytes / 1024)) KB)"
}

$keys = if ($env:DATAMINE_KEY_FILE) { $env:DATAMINE_KEY_FILE } else { Join-Path $Data 'datamine.keys' }
if (Test-Path -LiteralPath $keys) {
    $copy = Join-Path $folder 'datamine.keys'
    Copy-Item -LiteralPath $keys -Destination $copy
    if (-not $OnWindows) { chmod 600 $copy }
    Write-Ok 'the key file (datamine.keys)'
    $haveKeys = "the installation's key file (datamine.keys)"
} else {
    Write-Warn "No key file at ${keys}: the keys come from the environment. Keep them with this backup."
    $haveKeys = 'no key file: the keys came from the environment'
}
[IO.File]::WriteAllLines((Join-Path $folder 'README.txt'), [string[]]@(
        "DataMine backup $name, made $(Get-Date -Format 'yyyy-MM-dd HH:mm:ss zzz') by scripts\backup.ps1 while DataMine ran.",
        'Databases (H2): auth.mv.db, connections.mv.db, schema.mv.db, migrations.mv.db.',
        "Keys: $haveKeys.",
        "Restore: .\scripts\restore.ps1 $folder (docs\SETUP.md, Backups and restore)."
    ))

$archive = if ($env:DATAMINE_ARCHIVE_DIR) { $env:DATAMINE_ARCHIVE_DIR } else { Join-Path $Data 'archive' }
$backupsRoot = Split-Path -Parent $folder
$files = @(if (Test-Path -LiteralPath $archive) { Get-ChildItem -LiteralPath $archive -Recurse -File })
if ($files.Count) {
    # each archive file once: they never change after a clean-up wrote them
    $base = (Get-Item -LiteralPath $archive).FullName.TrimEnd('\', '/')
    $into = Join-Path $backupsRoot 'archive'
    foreach ($f in $files) {
        $target = Join-Path $into $f.FullName.Substring($base.Length + 1)
        if (Test-Path -LiteralPath $target) { continue }
        New-Item -ItemType Directory -Force -Path (Split-Path -Parent $target) | Out-Null
        Copy-Item -LiteralPath $f.FullName -Destination $target
    }
    Write-Ok "the archive of removed records, in $into"
}

# the newest $Keep stay
$all = Get-Backups $backupsRoot
for ($i = 0; $i -lt $all.Count - $Keep; $i++) {
    Remove-Item -LiteralPath $all[$i].FullName -Recurse -Force
    Write-Info "removed the old backup $($all[$i].Name)"
}

Write-Ok "Backup made: $folder ($(Get-Size $folder))"
Write-Info "Put it back with: .\scripts\restore.ps1 $folder"
