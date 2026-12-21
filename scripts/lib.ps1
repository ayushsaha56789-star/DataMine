# Shared helpers for the DataMine PowerShell scripts (Windows PowerShell 5.1 and PowerShell 7). Dot-sourced.

$Root = Split-Path -Parent $PSScriptRoot
$Runtime = if ($env:DATAMINE_RUNTIME_DIR) { $env:DATAMINE_RUNTIME_DIR } else { Join-Path $Root '.runtime' }
$Logs = Join-Path $Runtime 'logs'
$Pids = Join-Path $Runtime 'pids'
$UiDist = [IO.Path]::Combine($Root, 'frontend', 'dist', 'datamine-ui', 'browser')
$UiPort = if ($env:DATAMINE_UI_PORT) { [int]$env:DATAMINE_UI_PORT } else { 4200 }
$GatewayUrl = if ($env:DATAMINE_GATEWAY_URL) { $env:DATAMINE_GATEWAY_URL } else { 'http://127.0.0.1:8080' }
$OnWindows = ($PSVersionTable.PSEdition -eq 'Desktop') -or $IsWindows
# Windows PowerShell 5.1 draws a progress bar for every web request, which makes the health checks very slow.
$ProgressPreference = 'SilentlyContinue'

# In start order: discovery first, the gateway last.
$Services = @(
    @{ Name = 'discovery-server'; Port = 8761; Heap = '192m' },
    @{ Name = 'auth-service'; Port = 8081; Heap = '256m' },
    @{ Name = 'connection-service'; Port = 8082; Heap = '256m' },
    @{ Name = 'schema-service'; Port = 8083; Heap = '256m' },
    @{ Name = 'migration-service'; Port = 8084; Heap = '512m' },
    @{ Name = 'api-gateway'; Port = 8080; Heap = '256m' }
)

# The services that keep data: each has its own H2 database, named after it, in the data folder.
$DataServices = [ordered]@{
    'auth-service'       = 'auth'
    'connection-service' = 'connections'
    'schema-service'     = 'schema'
    'migration-service'  = 'migrations'
}

# Where backups go: DATAMINE_BACKUP_DIR, or backups in the repository (a relative path is taken from it).
function Get-BackupDir {
    $dir = if ($env:DATAMINE_BACKUP_DIR) { $env:DATAMINE_BACKUP_DIR } else { 'backups' }
    if (-not [IO.Path]::IsPathRooted($dir)) { $dir = Join-Path $Root $dir }
    return $dir
}

function Write-Ok([string]$Text) { Write-Host '  [ok]   ' -ForegroundColor Green -NoNewline; Write-Host $Text }
function Write-Warn([string]$Text) { Write-Host '  [warn] ' -ForegroundColor Yellow -NoNewline; Write-Host $Text }
function Write-Fail([string]$Text) { Write-Host '  [fail] ' -ForegroundColor Red -NoNewline; Write-Host $Text }
function Write-Info([string]$Text) { Write-Host "  $Text" -ForegroundColor DarkGray }
function Write-Title([string]$Text) { Write-Host ''; Write-Host $Text -ForegroundColor White }
function Stop-WithError([string]$Text) { Write-Fail $Text; exit 1 }

# on, true, yes or 1, in any case
function Test-On([string]$Value) { return $Value -match '^(?i)(on|true|yes|1)$' }

# The UI's address: HTTPS with DATAMINE_TLS=on (scripts/serve-ui.mjs).
function Get-UiUrl {
    $scheme = if (Test-On $env:DATAMINE_TLS) { 'https' } else { 'http' }
    return "${scheme}://localhost:$UiPort"
}

# Reads KEY=VALUE lines from .env in the repository root (the file Docker Compose reads too). Variables already
# set in the environment win; an empty value means "not set".
function Import-EnvFile {
    $file = Join-Path $Root '.env'
    if (-not (Test-Path $file)) { return }
    foreach ($line in Get-Content $file) {
        if ($line -match '^\s*(#|$)') { continue }
        if ($line -notmatch '^\s*(export\s+)?([A-Za-z_][A-Za-z0-9_]*)=(.*)$') { continue }
        $key = $Matches[2]
        $value = $Matches[3].Trim().Trim('"').Trim("'")
        if ($value -eq '') { continue }
        if (-not [Environment]::GetEnvironmentVariable($key)) { [Environment]::SetEnvironmentVariable($key, $value) }
    }
}

# The executable jar Maven built last for a service, or $null. The newest one: after an upgrade the previous
# version's jar is still in target\ (the build does not clean), and its name may sort first.
function Get-ServiceJar([string]$Name) {
    $dir = [IO.Path]::Combine($Root, 'backend', $Name, 'target')
    if (-not (Test-Path $dir)) { return $null }
    $jar = Get-ChildItem -Path $dir -Filter "$Name-*.jar" -File | Sort-Object LastWriteTime -Descending |
        Select-Object -First 1
    if ($jar) { return $jar.FullName }
    return $null
}

# Runs a native program and returns its output as text, also what it writes to stderr (java -version does),
# without Windows PowerShell 5.1 turning stderr lines into errors.
function Invoke-Quiet([string]$Program, [string[]]$Arguments) {
    $old = $ErrorActionPreference
    $ErrorActionPreference = 'Continue'
    try { return (& $Program @Arguments 2>&1 | Out-String) } catch { return '' } finally { $ErrorActionPreference = $old }
}

# Runs a native program (npm, mvnw) with its output shown as it comes. Its stderr lines never stop the script
# (Windows PowerShell 5.1 turns them into errors when the output is redirected, as in CI): check $LASTEXITCODE.
function Invoke-Native([string]$Program, [string[]]$Arguments) {
    $old = $ErrorActionPreference
    $ErrorActionPreference = 'Continue'
    try { & $Program @Arguments } finally { $ErrorActionPreference = $old }
}

# Java major version, 0 when Java is missing.
function Get-JavaMajor {
    if (-not (Get-Command java -ErrorAction SilentlyContinue)) { return 0 }
    $out = Invoke-Quiet 'java' @('-version')
    if ($out -match 'version "(\d+)(\.(\d+))?') {
        if ($Matches[1] -eq '1') { return [int]$Matches[3] }
        return [int]$Matches[1]
    }
    return 0
}

# Node.js version, or $null.
function Get-NodeVersion {
    if (-not (Get-Command node -ErrorAction SilentlyContinue)) { return $null }
    $out = (Invoke-Quiet 'node' @('--version')).Trim().TrimStart('v')
    try { return [version]$out } catch { return $null }
}

# True when this Node.js can build the UI (Angular 22 needs 22.22+, 24.15+ or 26+).
function Test-NodeCanBuildUi {
    $v = Get-NodeVersion
    if (-not $v) { return $false }
    return ($v.Major -ge 26) -or ($v.Major -eq 24 -and $v.Minor -ge 15) -or ($v.Major -eq 22 -and $v.Minor -ge 22)
}

# GET a URL; returns the body as text, or $null when it does not answer with success. Asks for $Accept: Spring
# Boot otherwise answers health checks as application/vnd.spring-boot.actuator.v3+json, which PowerShell does not
# treat as text (the body would come back as bytes).
# The scripts only ask this computer's own services, whose certificate may come from DataMine's own authority: it is
# not checked here.
function Get-Http([string]$Url, [string]$Accept = 'application/json, text/html;q=0.9, */*;q=0.8') {
    $request = @{ Uri = $Url; UseBasicParsing = $true; TimeoutSec = 3; Headers = @{ Accept = $Accept } }
    $callback = [Net.ServicePointManager]::ServerCertificateValidationCallback
    try {
        if ($Url -like 'https://*') {
            if ($PSVersionTable.PSVersion.Major -ge 6) {
                $request.SkipCertificateCheck = $true
            } else {
                [Net.ServicePointManager]::SecurityProtocol = [Net.ServicePointManager]::SecurityProtocol -bor [Net.SecurityProtocolType]::Tls12
                [Net.ServicePointManager]::ServerCertificateValidationCallback = { $true }
            }
        }
        $content = (Invoke-WebRequest @request).Content
        if ($content -is [byte[]]) { $content = [Text.Encoding]::UTF8.GetString($content) }
        return [string]$content
    } catch {
        return $null
    } finally {
        if ($PSVersionTable.PSVersion.Major -lt 6) { [Net.ServicePointManager]::ServerCertificateValidationCallback = $callback }
    }
}

# 127.0.0.1 rather than localhost: Windows tries IPv6 (::1) first.
function Test-Healthy([int]$Port) {
    $body = Get-Http "http://127.0.0.1:$Port/actuator/health"
    return [bool]($body -and $body -match '"UP"')
}

# True when something listens on a local TCP port.
function Test-PortInUse([int]$Port) {
    $client = New-Object System.Net.Sockets.TcpClient
    try {
        $wait = $client.BeginConnect('127.0.0.1', $Port, $null, $null)
        if (-not $wait.AsyncWaitHandle.WaitOne(300)) { return $false }
        $client.EndConnect($wait)
        return $true
    } catch { return $false } finally { $client.Close() }
}

function Get-CommandLineOf([int]$ProcessId) {
    if (Get-Command Get-CimInstance -ErrorAction SilentlyContinue) {
        try { return (Get-CimInstance Win32_Process -Filter "ProcessId=$ProcessId" -ErrorAction Stop).CommandLine } catch { }
    }
    try { return (Get-Process -Id $ProcessId -ErrorAction Stop).CommandLine } catch { return $null }
}

# The pid from a pid file when that process is still alive and is ours (its command line names the component,
# or for the UI its server), so a pid reused by another program is never touched. $null otherwise.
function Get-RunningPid([string]$Name) {
    $file = Join-Path $Pids "$Name.pid"
    if (-not (Test-Path $file)) { return $null }
    $id = 0
    if (-not [int]::TryParse((Get-Content $file -Raw).Trim(), [ref]$id)) { return $null }
    if (-not (Get-Process -Id $id -ErrorAction SilentlyContinue)) { return $null }
    $cmd = Get-CommandLineOf $id
    if (-not $cmd) { return $null }
    if ($Name -eq 'ui') {
        if ($cmd -match 'serve-ui\.mjs' -or $cmd -match 'ng\.js.*serve') { return $id }
        return $null
    }
    if ($cmd -like "*$Name*") { return $id }
    return $null
}

# Starts a program in the background with its output in a log file; returns the process.
function Start-Background([string]$Program, [string[]]$Arguments, [string]$WorkDir, [string]$Name) {
    # Start-Process joins the arguments with spaces, so quote the ones that contain spaces.
    $quoted = $Arguments | ForEach-Object { if ($_ -match '\s') { '"' + $_ + '"' } else { $_ } }
    $options = @{
        FilePath               = $Program
        ArgumentList           = $quoted
        WorkingDirectory       = $WorkDir
        RedirectStandardOutput = (Join-Path $Logs "$Name.log")
        RedirectStandardError  = (Join-Path $Logs "$Name.err.log")
        PassThru               = $true
    }
    if ($OnWindows) { $options.WindowStyle = 'Hidden' }
    $process = Start-Process @options
    Set-Content -Path (Join-Path $Pids "$Name.pid") -Value $process.Id -Encoding Ascii
    return $process
}
