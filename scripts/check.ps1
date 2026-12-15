<#
.SYNOPSIS
Check this machine before building or starting DataMine: tools, versions, free ports, disk and memory.

.DESCRIPTION
Exits with 1 when something required is missing; optional tools only produce warnings.
#>
. (Join-Path $PSScriptRoot 'lib.ps1')
$problems = 0

Write-Title 'Required'
$javaMajor = Get-JavaMajor
if ($javaMajor -ge 21) {
    Write-Ok "Java $javaMajor  $((Get-Command java).Source)"
} else {
    Write-Fail "Java 21 or later is needed (found: $(if ($javaMajor) { $javaMajor } else { 'none' })). Install a JDK 21, e.g. https://adoptium.net, and put it on PATH."
    $problems = 1
}
Write-Info 'Maven is not needed: backend\mvnw.cmd downloads it on the first build.'

Write-Title 'UI'
$node = Get-NodeVersion
if (-not $node) {
    Write-Warn 'Node.js not found: install Node.js 24 LTS to build and serve the UI (https://nodejs.org).'
} elseif (Test-NodeCanBuildUi) {
    Write-Ok "Node.js $node  (builds and serves the UI)"
} else {
    Write-Warn "Node.js $node can serve a built UI but cannot build it: Angular 22 needs 22.22+, 24.15+ or 26+."
}
if (Get-Command npm -ErrorAction SilentlyContinue) { Write-Ok 'npm found' } else { Write-Warn 'npm not found (comes with Node.js)' }

Write-Title 'Optional'
if (Get-Command docker -ErrorAction SilentlyContinue) {
    $info = Invoke-Quiet 'docker' @('info', '--format', '{{.ServerVersion}}')
    if ($LASTEXITCODE -eq 0 -and $info.Trim()) {
        Write-Ok "Docker $($info.Trim()), daemon reachable"
    } else {
        Write-Warn 'Docker is installed but its engine does not answer: start Docker Desktop.'
    }
    $compose = Invoke-Quiet 'docker' @('compose', 'version')
    if ($LASTEXITCODE -eq 0) { Write-Ok $compose.Trim() } else { Write-Warn 'Docker Compose v2 (docker compose) not found' }
} else {
    Write-Info 'Docker not found: only needed for compose.yml (whole platform) and compose.samples.yml (sample databases).'
}
$chrome = @($env:CHROME_PATH, "$env:ProgramFiles\Google\Chrome\Application\chrome.exe",
    "${env:ProgramFiles(x86)}\Google\Chrome\Application\chrome.exe",
    "$env:LOCALAPPDATA\Google\Chrome\Application\chrome.exe") | Where-Object { $_ -and (Test-Path $_) } | Select-Object -First 1
if ($chrome) { Write-Ok "Chrome  $chrome (browser tests in tests\)" } else { Write-Info 'Chrome not found: only the browser tests in tests\ need it.' }

Write-Title 'Ports'
$busy = @()
foreach ($s in $Services + @(@{ Name = 'ui'; Port = $UiPort })) {
    if (Test-PortInUse $s.Port) {
        if (Get-RunningPid $s.Name) { Write-Info "in use by DataMine: $($s.Port) ($($s.Name))" } else { $busy += $s.Port }
    }
}
if ($busy.Count -eq 0) { Write-Ok "8761, 8080-8084 and $UiPort are free (or used by DataMine)" } else { Write-Warn "ports in use by another program: $($busy -join ', ')" }

Write-Title 'Disk and memory'
try {
    $drive = (Get-Item $Root).PSDrive
    $freeMb = [int]($drive.Free / 1MB)
    if ($freeMb -ge 2048) { Write-Ok "$freeMb MB free where the repository is" } else { Write-Warn "$freeMb MB free where the repository is: a first build needs about 1.5 GB." }
} catch { Write-Info 'free disk space unknown' }
if ($OnWindows) {
    try {
        $memMb = [int]((Get-CimInstance Win32_ComputerSystem).TotalPhysicalMemory / 1MB)
        if ($memMb -ge 6000) { Write-Ok "$memMb MB memory (the six services need about 2 GB)" } else { Write-Warn "$memMb MB memory: the six services need about 2 GB." }
    } catch { Write-Info 'memory size unknown' }
}

Write-Host ''
if ($problems -eq 0) { Write-Ok 'Ready. Next: .\scripts\start.ps1' } else { Write-Fail 'Fix the problems above first.' }
exit $problems
