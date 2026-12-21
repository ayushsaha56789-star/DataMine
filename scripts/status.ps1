<#
.SYNOPSIS
Show what is running: each DataMine service and the UI, its process, port and health.
#>
. (Join-Path $PSScriptRoot 'lib.ps1')
Import-EnvFile

function Write-Row([string]$Name, [string]$Port, [string]$ProcessId, [string]$State, [string]$Color = 'Gray') {
    Write-Host ('  {0,-20} {1,-7} {2,-9} ' -f $Name, $Port, $ProcessId) -NoNewline
    Write-Host $State -ForegroundColor $Color
}

Write-Title 'DataMine status'
Write-Row 'COMPONENT' 'PORT' 'PID' 'STATE'
foreach ($s in $Services) {
    $id = Get-RunningPid $s.Name
    $shown = if ($id) { "$id" } else { '-' }
    if (Test-Healthy $s.Port) {
        if ($id) { Write-Row $s.Name $s.Port $shown 'UP' 'Green' } else { Write-Row $s.Name $s.Port $shown 'UP (not started by these scripts)' 'Green' }
    } elseif ($id) {
        Write-Row $s.Name $s.Port $shown "starting or unhealthy (.runtime\logs\$($s.Name).log)" 'Yellow'
    } elseif (Test-PortInUse $s.Port) {
        Write-Row $s.Name $s.Port $shown 'port used by another program' 'Yellow'
    } else {
        Write-Row $s.Name $s.Port $shown 'stopped' 'DarkGray'
    }
}
$id = Get-RunningPid 'ui'
$shown = if ($id) { "$id" } else { '-' }
$uiUrl = Get-UiUrl
if ((Get-Http (($uiUrl -replace '//localhost:', '//127.0.0.1:') + '/')) -or (Get-Http "http://127.0.0.1:$UiPort/")) {
    Write-Row 'ui' $UiPort $shown "UP  $uiUrl" 'Green'
} elseif ($id) {
    Write-Row 'ui' $UiPort $shown 'starting (.runtime\logs\ui.log)' 'Yellow'
} else {
    Write-Row 'ui' $UiPort $shown 'stopped' 'DarkGray'
}
