<#
.SYNOPSIS
Start DataMine on this machine: the six services and the UI, in the background.

.DESCRIPTION
  .\scripts\start.ps1            build what is missing, start everything, open http://localhost:4200
  .\scripts\start.ps1 -NoUi      backend only (the API gateway on http://localhost:8080)
  .\scripts\start.ps1 -DevUi     UI with live reload (ng serve) instead of the built bundle
  .\scripts\start.ps1 -Build     build again first (backend and UI)

Logs: .runtime\logs   process ids: .runtime\pids   data (H2 files): .runtime\data
Settings come from the environment or from a .env file in the repository root (see .env.example).
Stop with .\scripts\stop.ps1, check with .\scripts\status.ps1.
If Windows refuses to run scripts: powershell -ExecutionPolicy Bypass -File .\scripts\start.ps1
#>
param([switch]$NoUi, [switch]$DevUi, [switch]$Build)
$ErrorActionPreference = 'Stop'
. (Join-Path $PSScriptRoot 'lib.ps1')

Import-EnvFile
New-Item -ItemType Directory -Force -Path $Logs, $Pids, (Join-Path $Runtime 'data') | Out-Null
if (-not $env:DATAMINE_DATA_DIR) { $env:DATAMINE_DATA_DIR = Join-Path $Runtime 'data' }
# where the services write their copies when .\scripts\backup.ps1 asks
$env:DATAMINE_BACKUP_DIR = Get-BackupDir
$withUi = -not $NoUi

# Encryption in transit (docs\SETUP.md): DATAMINE_TLS=on makes the UI's address HTTPS. The services all run on this
# computer and talk to each other over its loopback interface, which no network reaches: no TLS between them here.
if (Test-On $env:DATAMINE_INTERNAL_TLS) {
    Write-Warn 'DATAMINE_INTERNAL_TLS is for Docker, where the services talk over a network: not used by these scripts.'
}
$env:DATAMINE_INTERNAL_TLS = 'off'
$UiUrl = Get-UiUrl
if ($DevUi -and (Test-On $env:DATAMINE_TLS)) {
    Write-Warn '-DevUi serves the UI over HTTP: DATAMINE_TLS=on applies to the built UI.'
    $UiUrl = "http://localhost:$UiPort"
}

Write-Title 'DataMine'
$javaMajor = Get-JavaMajor
if ($javaMajor -lt 21) { Stop-WithError "Java 21 or later is needed (found: $javaMajor). Run .\scripts\check.ps1." }
$java = (Get-Command java).Source

# ---- build what is missing
$missing = @($Services | Where-Object { -not (Get-ServiceJar $_.Name) }).Count -gt 0
if ($Build -or $missing) {
    Write-Info 'building the backend (first start, or -Build) ...'
    & (Join-Path $PSScriptRoot 'build.ps1') -Backend
    if ($LASTEXITCODE -ne 0) { exit $LASTEXITCODE }
}
if ($withUi -and -not $DevUi -and ($Build -or -not (Test-Path (Join-Path $UiDist 'index.html')))) {
    if (Test-NodeCanBuildUi) {
        Write-Info 'building the UI ...'
        & (Join-Path $PSScriptRoot 'build.ps1') -Ui
        if ($LASTEXITCODE -ne 0) { exit $LASTEXITCODE }
    } else {
        Write-Warn 'the UI is not built and this Node.js cannot build it (needs 22.22+ or 24.15+).'
        Write-Warn 'starting the backend only; install Node.js 24 and run .\scripts\build.ps1 -Ui, or try the demo: cd frontend; npm run start:mock'
        $withUi = $false
    }
}

$started = Get-Date
function Get-Elapsed { return [int]((Get-Date) - $started).TotalSeconds }

function Start-DataMineService([hashtable]$Service) {
    $running = Get-RunningPid $Service.Name
    if ($running) { Write-Ok "$($Service.Name) already running (pid $running)"; return }
    if (Test-PortInUse $Service.Port) {
        Stop-WithError "$($Service.Name): port $($Service.Port) is already in use by another program. Stop it, or run .\scripts\status.ps1."
    }
    $options = @("-Xmx$($Service.Heap)", '-Xss512k', '-XX:+UseSerialGC')
    if ($Service.Name -ne 'migration-service') { $options += '-XX:TieredStopAtLevel=1' }
    if ($env:DATAMINE_JAVA_OPTS) { $options += ($env:DATAMINE_JAVA_OPTS -split '\s+' | Where-Object { $_ }) }
    $options += @('-jar', (Get-ServiceJar $Service.Name))
    $process = Start-Background $java $options $Runtime $Service.Name
    Write-Info "$($Service.Name) starting (pid $($process.Id), log $Logs\$($Service.Name).log)"
}

function Wait-Healthy([hashtable]$Service, [int]$Limit = 180) {
    $waited = 0
    while (-not (Test-Healthy $Service.Port)) {
        if (-not (Get-RunningPid $Service.Name)) {
            Write-Fail "$($Service.Name) stopped while starting. Last lines of its log:"
            Get-Content (Join-Path $Logs "$($Service.Name).log") -Tail 25 -ErrorAction SilentlyContinue
            exit 1
        }
        if ($waited -ge $Limit) { Stop-WithError "$($Service.Name) is not healthy after ${Limit}s (see $Logs)" }
        Start-Sleep -Seconds 2
        $waited += 2
    }
    Write-Ok ("{0}  http://localhost:{1}  (up after {2}s)" -f $Service.Name, $Service.Port, (Get-Elapsed))
}

# The gateway can route once every service is UP in the registry and the gateway has fetched it.
function Wait-Routable {
    $waited = 0
    while ($true) {
        $apps = Get-Http 'http://127.0.0.1:8761/eureka/apps' 'application/xml'
        $missing = @()
        if ($apps) {
            $xml = [xml]$apps
            $up = @($xml.applications.application | Where-Object { @($_.instance | Where-Object { $_.status -eq 'UP' }).Count -gt 0 } | ForEach-Object { $_.name })
            foreach ($s in $Services | Select-Object -Skip 1) {
                if ($up -notcontains $s.Name.ToUpper()) { $missing += $s.Name }
            }
        } else { $missing = @('discovery-server') }
        if ($missing.Count -eq 0) {
            # an empty sign-in reaches auth-service (400) once the gateway knows it; 503 means not yet
            $code = 0
            try {
                Invoke-WebRequest -Uri 'http://127.0.0.1:8080/api/auth/login' -Method Post -ContentType 'application/json' -Body '{}' -UseBasicParsing -TimeoutSec 5 | Out-Null
                $code = 200
            } catch {
                if ($_.Exception.Response) { $code = [int]$_.Exception.Response.StatusCode }
            }
            if ($code -ne 0 -and $code -ne 502 -and $code -ne 503 -and $code -ne 504) {
                Start-Sleep -Seconds 10 # every service's copy of the registry is refreshed every 5 s and cached for 5 s
                break
            }
        }
        if ($waited -ge 90) { Stop-WithError "the services did not register with discovery-server within 90s: $($missing -join ', ')" }
        Start-Sleep -Seconds 2
        $waited += 2
    }
    Write-Ok ("all services registered; the gateway routes requests  ({0}s)" -f (Get-Elapsed))
}

Write-Title 'Services'
Start-DataMineService $Services[0]
Wait-Healthy $Services[0]
foreach ($s in $Services | Select-Object -Skip 1) { Start-DataMineService $s }
foreach ($s in $Services | Select-Object -Skip 1) { Wait-Healthy $s }
Wait-Routable

# ---- the UI
if ($withUi) {
    Write-Title 'UI'
    $running = Get-RunningPid 'ui'
    if ($running) {
        Write-Ok "UI already running (pid $running)"
    } else {
        if (Test-PortInUse $UiPort) { Stop-WithError "UI: port $UiPort is already in use. Set DATAMINE_UI_PORT to use another one." }
        $node = Get-Command node -ErrorAction SilentlyContinue
        if (-not $node) { Stop-WithError 'Node.js is needed to serve the UI' }
        if ($DevUi) {
            if (-not (Test-NodeCanBuildUi)) { Stop-WithError '-DevUi needs Node.js 22.22+ or 24.15+' }
            $frontend = Join-Path $Root 'frontend'
            if (-not (Test-Path (Join-Path $frontend 'node_modules'))) {
                Push-Location $frontend
                try { Invoke-Native $(if ($OnWindows) { 'npm.cmd' } else { 'npm' }) @('ci', '--no-audit', '--no-fund') } finally { Pop-Location }
            }
            $ng = [IO.Path]::Combine($frontend, 'node_modules', '@angular', 'cli', 'bin', 'ng.js')
            Start-Background $node.Source @($ng, 'serve', '--port', "$UiPort") $frontend 'ui' | Out-Null
        } else {
            $serve = Join-Path $PSScriptRoot 'serve-ui.mjs'
            Start-Background $node.Source @($serve, '--root', $UiDist, '--port', "$UiPort", '--api', $GatewayUrl) $Root 'ui' | Out-Null
        }
        $waited = 0
        while (-not (Get-Http (($UiUrl -replace '//localhost:', '//127.0.0.1:') + '/'))) {
            if (-not (Get-RunningPid 'ui')) {
                Get-Content (Join-Path $Logs 'ui.log') -Tail 25 -ErrorAction SilentlyContinue
                Get-Content (Join-Path $Logs 'ui.err.log') -Tail 25 -ErrorAction SilentlyContinue
                Stop-WithError 'the UI stopped while starting'
            }
            if ($waited -ge 180) { Stop-WithError "the UI did not answer after 180s (see $Logs\ui.log)" }
            Start-Sleep -Seconds 1
            $waited += 1
        }
        Write-Ok "UI  $UiUrl  (${waited}s)"
    }
}

Write-Title 'Ready'
$first = if ($env:DATAMINE_ADMIN_PASSWORD) { 'with DATAMINE_ADMIN_PASSWORD' } else { 'with Admin@123, then choose your own' }
if ($withUi) {
    Write-Info "Open $UiUrl and sign in as admin (the first time $first)."
} else {
    Write-Info "API gateway: http://localhost:8080 (sign in as admin, the first time ${first}: docs/API.md)."
}
Write-Info 'Status: .\scripts\status.ps1   Stop: .\scripts\stop.ps1'
