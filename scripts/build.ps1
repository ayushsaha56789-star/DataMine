<#
.SYNOPSIS
Build DataMine: the backend jars (Maven wrapper, no Maven install needed) and the UI bundle.

.DESCRIPTION
  .\scripts\build.ps1             backend and UI
  .\scripts\build.ps1 -Backend    backend only        .\scripts\build.ps1 -Ui    UI only
  .\scripts\build.ps1 -Tests      also run the backend tests (mvnw verify instead of package)
#>
param([switch]$Backend, [switch]$Ui, [switch]$Tests)
$ErrorActionPreference = 'Stop'
. (Join-Path $PSScriptRoot 'lib.ps1')

$doBackend = $Backend -or -not $Ui
$doUi = $Ui -or -not $Backend

if ($doBackend) {
    Write-Title 'Backend (Java 21, Maven wrapper)'
    $javaMajor = Get-JavaMajor
    if ($javaMajor -lt 21) { Stop-WithError "Java 21 or later is needed (found: $javaMajor). Run .\scripts\check.ps1." }
    $goal = if ($Tests) { 'verify' } else { 'package' }
    $mvnArgs = @('-B', '-ntp')
    if (-not $Tests) { $mvnArgs += '-DskipTests' }
    $mvnArgs += $goal
    # A full path: PowerShell does not run programs from the current folder by their bare name.
    $wrapper = if ($OnWindows) { [IO.Path]::Combine($Root, 'backend', 'mvnw.cmd') } else { [IO.Path]::Combine($Root, 'backend', 'mvnw') }
    Write-Info "backend\$(Split-Path -Leaf $wrapper) $($mvnArgs -join ' ')"
    Push-Location (Join-Path $Root 'backend')
    try { Invoke-Native $wrapper $mvnArgs } finally { Pop-Location }
    if ($LASTEXITCODE -ne 0) { Stop-WithError "the backend build failed (exit code $LASTEXITCODE)" }
    foreach ($s in $Services) {
        $jar = Get-ServiceJar $s.Name
        if (-not $jar) { Stop-WithError "$($s.Name): no jar after the build" }
        Write-Ok "$($s.Name)  $($jar.Substring($Root.Length + 1))"
    }
}

if ($doUi) {
    Write-Title 'UI (Angular 22)'
    if (-not (Test-NodeCanBuildUi)) {
        Stop-WithError "Node.js 22.22+, 24.15+ or 26+ is needed to build the UI (found: $(Get-NodeVersion)). Run .\scripts\check.ps1."
    }
    $npm = if ($OnWindows) { 'npm.cmd' } else { 'npm' }
    $frontend = Join-Path $Root 'frontend'
    Push-Location $frontend
    try {
        $modules = Join-Path $frontend 'node_modules\.package-lock.json'
        if (-not (Test-Path $modules) -or ((Get-Item 'package-lock.json').LastWriteTime -gt (Get-Item $modules).LastWriteTime)) {
            Write-Info 'npm ci'
            Invoke-Native $npm @('ci', '--no-audit', '--no-fund')
            if ($LASTEXITCODE -ne 0) { Stop-WithError "npm ci failed (exit code $LASTEXITCODE)" }
        }
        Write-Info 'npm run build'
        Invoke-Native $npm @('run', 'build')
        if ($LASTEXITCODE -ne 0) { Stop-WithError "the UI build failed (exit code $LASTEXITCODE)" }
    } finally { Pop-Location }
    if (-not (Test-Path (Join-Path $UiDist 'index.html'))) { Stop-WithError "the UI build did not produce $UiDist\index.html" }
    Write-Ok 'UI bundle  frontend\dist\datamine-ui\browser'
}

Write-Title 'Done'
Write-Info 'Start everything with .\scripts\start.ps1'
