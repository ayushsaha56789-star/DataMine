<#
.SYNOPSIS
Stop what .\scripts\start.ps1 started (the UI first, then the services in reverse order).

.DESCRIPTION
Only processes recorded in .runtime\pids are stopped, and only while their command line is still DataMine's.
#>
$ErrorActionPreference = 'Stop'
. (Join-Path $PSScriptRoot 'lib.ps1')

function Stop-Component([string]$Name) {
    $file = Join-Path $Pids "$Name.pid"
    $id = Get-RunningPid $Name
    if ($id) {
        Stop-Process -Id $id -ErrorAction SilentlyContinue
        $waited = 0
        while ((Get-Process -Id $id -ErrorAction SilentlyContinue) -and $waited -lt 30) {
            Start-Sleep -Seconds 1
            $waited += 1
        }
        if (Get-Process -Id $id -ErrorAction SilentlyContinue) {
            Write-Warn "$Name did not stop within 30s; forcing it (pid $id)"
            Stop-Process -Id $id -Force -ErrorAction SilentlyContinue
        }
        Write-Ok "$Name stopped"
    }
    Remove-Item -Path $file -ErrorAction SilentlyContinue
}

Write-Title 'Stopping DataMine'
Stop-Component 'ui'
for ($i = $Services.Count - 1; $i -ge 0; $i--) { Stop-Component $Services[$i].Name }
Write-Info "Data is kept in $Runtime\data; .\scripts\start.ps1 starts again where you left off."
