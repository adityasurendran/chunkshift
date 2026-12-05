# ChunkShift shared PowerShell helpers.
#
# Dot-source this file from every script:
#   . (Join-Path $PSScriptRoot '_common.ps1')
#
# Everything here is written for Windows PowerShell 5.1 and PowerShell 7.
# It only uses native PowerShell/.NET APIs (no mkdir/ls/cat/head/tail), so it
# works in the bare Windows environment the repo targets.

$script:ChunkShiftRepoRoot = (Resolve-Path (Join-Path $PSScriptRoot '..')).Path
$script:ChunkShiftRuntimeDir = Join-Path $script:ChunkShiftRepoRoot 'runtime'
$script:ChunkShiftSecretsDir = Join-Path $script:ChunkShiftRuntimeDir 'secrets'

function Get-ChunkShiftRoot {
    return $script:ChunkShiftRepoRoot
}

function Get-ChunkShiftRuntime {
    return $script:ChunkShiftRuntimeDir
}

function Write-Step {
    param([Parameter(Mandatory)][string]$Message)
    Write-Host ""
    Write-Host "==> $Message" -ForegroundColor Cyan
}

function Write-Ok {
    param([Parameter(Mandatory)][string]$Message)
    Write-Host "  ok    $Message" -ForegroundColor Green
}

function Write-Info {
    param([Parameter(Mandatory)][string]$Message)
    Write-Host "  info  $Message" -ForegroundColor Gray
}

function Write-Warn {
    param([Parameter(Mandatory)][string]$Message)
    Write-Host "  warn  $Message" -ForegroundColor Yellow
}

function Write-Fail {
    param([Parameter(Mandatory)][string]$Message)
    Write-Host "  fail  $Message" -ForegroundColor Red
}

# ---------------------------------------------------------------------------
# Files and secrets
# ---------------------------------------------------------------------------

function Write-Utf8NoBom {
    param(
        [Parameter(Mandatory)][string]$Path,
        [Parameter(Mandatory)][AllowEmptyString()][string]$Content
    )
    $dir = Split-Path -Parent $Path
    if ($dir) {
        [System.IO.Directory]::CreateDirectory($dir) | Out-Null
    }
    $encoding = New-Object System.Text.UTF8Encoding($false)
    [System.IO.File]::WriteAllText($Path, $Content, $encoding)
}

# Writes a generated file. Existing files are kept unless -Force is given.
# -Derived files (env files, java-home.txt, copied jars) are always refreshed
# when their content changed because the user is not expected to edit them.
function Write-GeneratedFile {
    param(
        [Parameter(Mandatory)][string]$Path,
        [Parameter(Mandatory)][AllowEmptyString()][string]$Content,
        [switch]$Force,
        [switch]$Derived
    )
    $exists = Test-Path -LiteralPath $Path
    if ($exists -and -not $Force -and -not $Derived) {
        $previous = [System.IO.File]::ReadAllText($Path)
        if ($previous -ceq $Content) {
            Write-Info "unchanged $Path"
        }
        else {
            Write-Warn "kept existing $Path (content differs; rerun with -Force to regenerate)"
        }
        return $false
    }
    if ($exists) {
        $previous = [System.IO.File]::ReadAllText($Path)
        if ($previous -ceq $Content) {
            Write-Info "unchanged $Path"
            return $false
        }
    }
    Write-Utf8NoBom -Path $Path -Content $Content
    Write-Ok "wrote     $Path"
    return $true
}

function New-HexSecret {
    param([int]$Bytes = 32)
    $buffer = New-Object byte[] $Bytes
    $rng = [System.Security.Cryptography.RandomNumberGenerator]::Create()
    try {
        $rng.GetBytes($buffer)
    }
    finally {
        $rng.Dispose()
    }
    return (($buffer | ForEach-Object { $_.ToString('x2') }) -join '')
}

function Get-SecretFingerprint {
    param([AllowEmptyString()][string]$Secret)
    if ([string]::IsNullOrEmpty($Secret)) {
        return 'empty'
    }
    $sha = [System.Security.Cryptography.SHA256]::Create()
    try {
        $hash = $sha.ComputeHash([System.Text.Encoding]::UTF8.GetBytes($Secret))
    }
    finally {
        $sha.Dispose()
    }
    $short = (($hash[0..5] | ForEach-Object { $_.ToString('x2') }) -join '')
    return "sha256/$short len=$($Secret.Length)"
}

function Read-SecretFile {
    param([Parameter(Mandatory)][string]$Path)
    if (-not (Test-Path -LiteralPath $Path)) {
        return $null
    }
    return ([System.IO.File]::ReadAllText($Path)).Trim()
}

function Import-ChunkShiftEnv {
    param([Parameter(Mandatory)][string]$Path)
    if (-not (Test-Path -LiteralPath $Path)) {
        return
    }
    foreach ($line in [System.IO.File]::ReadAllLines($Path)) {
        $trimmed = $line.Trim()
        if ($trimmed.Length -eq 0 -or $trimmed.StartsWith('#')) {
            continue
        }
        if ($trimmed -match '^(?:export\s+)?([A-Za-z_][A-Za-z0-9_]*)=(.*)$') {
            $name = $Matches[1]
            $value = $Matches[2].Trim()
            if ($value.Length -ge 2) {
                $first = $value.Substring(0, 1)
                $last = $value.Substring($value.Length - 1, 1)
                if (($first -eq '"' -and $last -eq '"') -or ($first -eq "'" -and $last -eq "'")) {
                    $value = $value.Substring(1, $value.Length - 2)
                }
            }
            Set-Item -Path "Env:$name" -Value $value
        }
    }
}

function Get-WorkerToken {
    $fromEnv = [Environment]::GetEnvironmentVariable('CHUNKSHIFT_WORKER_TOKEN')
    if (-not [string]::IsNullOrWhiteSpace($fromEnv)) {
        return $fromEnv.Trim()
    }
    return Read-SecretFile -Path (Join-Path $script:ChunkShiftSecretsDir 'worker-token.txt')
}

function Get-AdminToken {
    $fromFile = Read-SecretFile -Path (Join-Path $script:ChunkShiftSecretsDir 'admin-token.txt')
    if (-not [string]::IsNullOrWhiteSpace($fromFile)) {
        return $fromFile
    }
    $fromEnv = [Environment]::GetEnvironmentVariable('CHUNKSHIFT_ADMIN_TOKEN')
    if (-not [string]::IsNullOrWhiteSpace($fromEnv)) {
        return $fromEnv.Trim()
    }
    return $null
}

# ---------------------------------------------------------------------------
# Java detection
# ---------------------------------------------------------------------------

function Get-JavaVersionInfo {
    param([Parameter(Mandatory)][string]$JavaExe)
    if (-not (Test-Path -LiteralPath $JavaExe)) {
        return $null
    }
    $psi = New-Object System.Diagnostics.ProcessStartInfo
    $psi.FileName = $JavaExe
    $psi.Arguments = '-version'
    $psi.UseShellExecute = $false
    $psi.RedirectStandardOutput = $true
    $psi.RedirectStandardError = $true
    $psi.CreateNoWindow = $true
    try {
        $process = [System.Diagnostics.Process]::Start($psi)
        $stderr = $process.StandardError.ReadToEnd()
        $stdout = $process.StandardOutput.ReadToEnd()
        $process.WaitForExit()
    }
    catch {
        return $null
    }
    $text = ($stdout + "`n" + $stderr).Trim()
    $match = [regex]::Match($text, 'version\s+"([^"]+)"')
    if (-not $match.Success) {
        return $null
    }
    $version = $match.Groups[1].Value
    $major = 0
    if ($version -match '^1\.(\d+)') {
        $major = [int]$Matches[1]
    }
    elseif ($version -match '^(\d+)') {
        $major = [int]$Matches[1]
    }
    $binDir = Split-Path -Parent $JavaExe
    $javaHome = Split-Path -Parent $binDir
    return [pscustomobject]@{
        Exe     = $JavaExe
        Home    = $javaHome
        Version = $version
        Major   = $major
        Raw     = $text
    }
}

# Searches JAVA_HOME, the path recorded by bootstrap, PATH and common install
# locations for a Java 21+ runtime. Returns $null when nothing suitable exists.
function Find-ChunkShiftJava {
    param([string]$PreferredHome = '')

    $candidates = New-Object System.Collections.Generic.List[string]
    $seen = New-Object 'System.Collections.Generic.HashSet[string]' ([StringComparer]::OrdinalIgnoreCase)

    function Add-Candidate {
        param([string]$CandidateHome)
        if ([string]::IsNullOrWhiteSpace($CandidateHome)) { return }
        $trimmed = $CandidateHome.Trim().TrimEnd('\', '/')
        if (-not $seen.Add($trimmed)) { return }
        $exe = Join-Path (Join-Path $trimmed 'bin') 'java.exe'
        if (Test-Path -LiteralPath $exe) {
            $candidates.Add($exe) | Out-Null
        }
    }

    Add-Candidate $PreferredHome
    Add-Candidate ([Environment]::GetEnvironmentVariable('JAVA_HOME'))

    $marker = Join-Path $script:ChunkShiftRuntimeDir 'java-home.txt'
    if (Test-Path -LiteralPath $marker) {
        Add-Candidate ([System.IO.File]::ReadAllText($marker).Trim())
    }

    $javaCommand = Get-Command java.exe -ErrorAction SilentlyContinue
    if ($javaCommand -and $javaCommand.Source) {
        $binDir = Split-Path -Parent $javaCommand.Source
        Add-Candidate (Split-Path -Parent $binDir)
    }

    $searchRoots = @(
        (Join-Path $env:USERPROFILE '.jdks'),
        (Join-Path $env:ProgramFiles 'Eclipse Adoptium'),
        (Join-Path $env:ProgramFiles 'Java'),
        (Join-Path $env:ProgramFiles 'Microsoft'),
        (Join-Path $env:LOCALAPPDATA 'Programs\Eclipse Adoptium'),
        (Join-Path $env:LOCALAPPDATA 'Programs\Microsoft')
    )
    foreach ($root in $searchRoots) {
        if (-not $root) { continue }
        if (-not (Test-Path -LiteralPath $root)) { continue }
        try {
            $dirs = Get-ChildItem -LiteralPath $root -Directory -ErrorAction Stop |
                Sort-Object Name -Descending
        }
        catch {
            continue
        }
        foreach ($dir in $dirs) {
            if ($dir.Name -match '21|jdk|jre') {
                Add-Candidate $dir.FullName
            }
        }
    }

    $found = New-Object System.Collections.Generic.List[object]
    foreach ($exe in $candidates) {
        $info = Get-JavaVersionInfo -JavaExe $exe
        if ($info) {
            $found.Add($info) | Out-Null
            if ($info.Major -ge 21) {
                return $info
            }
        }
    }

    if ($found.Count -gt 0) {
        $list = ($found | ForEach-Object { "$($_.Version) at $($_.Exe)" }) -join '; '
        Write-Warn "Found Java, but none is version 21 or newer: $list"
    }
    return $null
}

function Get-JavaInstallInstructions {
    return @"
Java 21 or newer is required (Minecraft 1.21.11 / Paper 1.21.11).

Windows:
  winget install EclipseAdoptium.Temurin.21.JDK
  or download from https://adoptium.net/temurin/releases/?version=21
  Then open a new terminal and run: java -version
  If java is still old, set JAVA_HOME to the JDK 21 folder, for example:
    setx JAVA_HOME "C:\Program Files\Eclipse Adoptium\jdk-21.0.x-hotspot"

Debian 13 / Raspberry Pi OS:
  sudo apt update
  sudo apt install openjdk-21-jre-headless
  java -version

The build also needs a full JDK 21 (not just a JRE). The bootstrap script
accepts -JavaHome <path> if Java 21 is installed in a non-standard location.
"@
}

function Require-ChunkShiftJava {
    param([string]$PreferredHome = '')
    $java = Find-ChunkShiftJava -PreferredHome $PreferredHome
    if (-not $java) {
        throw ("Java 21+ was not found.`n`n" + (Get-JavaInstallInstructions))
    }
    $env:JAVA_HOME = $java.Home
    $javaBin = Join-Path $java.Home 'bin'
    $env:PATH = "$javaBin;$env:PATH"
    return $java
}

# ---------------------------------------------------------------------------
# HTTP probes
# ---------------------------------------------------------------------------

function Invoke-HttpProbe {
    param(
        [Parameter(Mandatory)][string]$Url,
        [hashtable]$Headers = @{},
        [int]$TimeoutSec = 3
    )
    try {
        $response = Invoke-WebRequest -Uri $Url -Headers $Headers -UseBasicParsing `
            -TimeoutSec $TimeoutSec -Method Get
        return [pscustomobject]@{
            Ok     = $true
            Status = [int]$response.StatusCode
            Body   = [string]$response.Content
            Error  = $null
        }
    }
    catch {
        $status = 0
        try {
            if ($_.Exception.Response) {
                $status = [int]$_.Exception.Response.StatusCode
            }
        }
        catch {
            $status = 0
        }
        return [pscustomobject]@{
            Ok     = $false
            Status = $status
            Body   = $null
            Error  = $_.Exception.Message
        }
    }
}

function Wait-ForHttp {
    param(
        [Parameter(Mandatory)][string]$Url,
        [hashtable]$Headers = @{},
        [int]$TimeoutSec = 60,
        [string]$Label = ''
    )
    if (-not $Label) { $Label = $Url }
    $deadline = (Get-Date).AddSeconds($TimeoutSec)
    while ((Get-Date) -lt $deadline) {
        $result = Invoke-HttpProbe -Url $Url -Headers $Headers -TimeoutSec 3
        if ($result.Ok) {
            return $true
        }
        Start-Sleep -Milliseconds 1000
    }
    return $false
}

# ---------------------------------------------------------------------------
# Ports and managed processes
# ---------------------------------------------------------------------------

function Test-PortListening {
    param(
        [string]$TargetHost = '127.0.0.1',
        [Parameter(Mandatory)][int]$Port,
        [int]$TimeoutMs = 400
    )
    $client = New-Object System.Net.Sockets.TcpClient
    try {
        $async = $client.BeginConnect($TargetHost, $Port, $null, $null)
        if (-not $async.AsyncWaitHandle.WaitOne($TimeoutMs)) {
            return $false
        }
        $client.EndConnect($async)
        return $true
    }
    catch {
        return $false
    }
    finally {
        $client.Close()
    }
}

function Get-ManagedProcess {
    param(
        [Parameter(Mandatory)][string]$PidFile,
        [Parameter(Mandatory)][string]$RuntimeRoot
    )
    if (-not (Test-Path -LiteralPath $PidFile)) {
        return $null
    }
    $text = ([System.IO.File]::ReadAllText($PidFile)).Trim()
    if ($text -notmatch '^\d+$') {
        return $null
    }
    $processId = [int]$text
    $wmi = Get-CimInstance Win32_Process -Filter "ProcessId=$processId" -ErrorAction SilentlyContinue
    if (-not $wmi) {
        return $null
    }
    if ($wmi.Name -notmatch '^java(w)?\.exe$') {
        return $null
    }
    if (-not $wmi.CommandLine) {
        # Cannot prove this is ours; never touch it.
        return $null
    }
    if ($wmi.CommandLine.IndexOf($RuntimeRoot, [StringComparison]::OrdinalIgnoreCase) -lt 0) {
        # PID was reused by an unrelated Java process. Never touch it.
        return $null
    }
    return [pscustomobject]@{
        Id          = $processId
        Name        = $wmi.Name
        CommandLine = $wmi.CommandLine
    }
}

function Show-LogTail {
    param(
        [Parameter(Mandatory)][string]$Path,
        [int]$Lines = 25
    )
    if (-not (Test-Path -LiteralPath $Path)) {
        return
    }
    Write-Warn "last $Lines lines of $Path"
    $all = [System.IO.File]::ReadAllLines($Path)
    $start = [Math]::Max(0, $all.Count - $Lines)
    for ($i = $start; $i -lt $all.Count; $i++) {
        Write-Host "    $($all[$i])" -ForegroundColor DarkGray
    }
}

function Start-ManagedJava {
    param(
        [Parameter(Mandatory)][string]$Name,
        [Parameter(Mandatory)][string]$WorkingDirectory,
        [Parameter(Mandatory)][string]$JarPath,
        [Parameter(Mandatory)][string[]]$JavaOptions,
        [string[]]$ServerArgs = @(),
        [hashtable]$EnvironmentOverrides = @{},
        [string]$PreferredJavaHome = ''
    )

    $java = Require-ChunkShiftJava -PreferredHome $PreferredJavaHome
    [System.IO.Directory]::CreateDirectory($WorkingDirectory) | Out-Null

    $logPath = Join-Path $WorkingDirectory 'console.log'
    $errPath = Join-Path $WorkingDirectory 'console.error.log'
    $pidPath = Join-Path $WorkingDirectory 'server.pid'

    $saved = @{}
    foreach ($key in $EnvironmentOverrides.Keys) {
        $saved[$key] = [Environment]::GetEnvironmentVariable($key)
        [Environment]::SetEnvironmentVariable($key, [string]$EnvironmentOverrides[$key])
    }

    try {
        $arguments = @()
        $arguments += $JavaOptions
        $arguments += @('-jar', ('"' + $JarPath + '"'))
        $arguments += $ServerArgs

        $process = Start-Process -FilePath $java.Exe -ArgumentList $arguments `
            -WorkingDirectory $WorkingDirectory -RedirectStandardOutput $logPath `
            -RedirectStandardError $errPath -WindowStyle Hidden -PassThru
    }
    finally {
        foreach ($key in $saved.Keys) {
            [Environment]::SetEnvironmentVariable($key, $saved[$key])
        }
    }

    Write-Utf8NoBom -Path $pidPath -Content ([string]$process.Id)
    Start-Sleep -Milliseconds 1200
    $process.Refresh()
    if ($process.HasExited) {
        Write-Fail "$Name exited immediately (code $($process.ExitCode))."
        Show-LogTail -Path $logPath -Lines 30
        Show-LogTail -Path $errPath -Lines 30
        throw "$Name failed to start. See $logPath"
    }
    Write-Ok "$Name started (pid $($process.Id), java $($java.Version))"
    Write-Info "log: $logPath"
    return $process
}

function Stop-ManagedJava {
    param(
        [Parameter(Mandatory)][string]$Name,
        [Parameter(Mandatory)][string]$WorkingDirectory,
        [Parameter(Mandatory)][string]$RuntimeRoot,
        [int]$GraceSeconds = 12
    )
    $pidPath = Join-Path $WorkingDirectory 'server.pid'
    $managed = Get-ManagedProcess -PidFile $pidPath -RuntimeRoot $RuntimeRoot
    if (-not $managed) {
        if (Test-Path -LiteralPath $pidPath) {
            Remove-Item -LiteralPath $pidPath -Force -ErrorAction SilentlyContinue
            Write-Info "$Name not running (removed stale pid file)"
        }
        else {
            Write-Info "$Name not running"
        }
        return
    }

    $processId = $managed.Id
    Write-Info "stopping $Name (pid $processId)"

    # Best effort graceful shutdown on Windows. taskkill without /F asks the
    # process to close; Java shutdown hooks are not guaranteed on Windows.
    # Native taskkill errors (for example a child that already exited) must not
    # abort the whole stop script under $ErrorActionPreference='Stop'.
    $previousEap = $ErrorActionPreference
    $ErrorActionPreference = 'Continue'
    & taskkill.exe /PID $processId /T 2>$null | Out-Null
    $deadline = (Get-Date).AddSeconds($GraceSeconds)
    while ((Get-Date) -lt $deadline) {
        $alive = Get-Process -Id $processId -ErrorAction SilentlyContinue
        if (-not $alive) { break }
        Start-Sleep -Milliseconds 500
    }
    $alive = Get-Process -Id $processId -ErrorAction SilentlyContinue
    if ($alive) {
        Write-Warn "$Name did not stop gracefully; forcing termination"
        & taskkill.exe /PID $processId /T /F 2>$null | Out-Null
        Start-Sleep -Milliseconds 500
    }
    $ErrorActionPreference = $previousEap
    $stillAlive = Get-Process -Id $processId -ErrorAction SilentlyContinue
    if ($stillAlive) {
        Stop-Process -Id $processId -Force -ErrorAction SilentlyContinue
    }
    Remove-Item -LiteralPath $pidPath -Force -ErrorAction SilentlyContinue
    Write-Ok "$Name stopped"
}

function Get-ChunkShiftServices {
    return @(
        [pscustomobject]@{ Name = 'proxy'; Directory = (Join-Path $script:ChunkShiftRuntimeDir 'proxy'); Url = 'http://127.0.0.1:8080/api/status' },
        [pscustomobject]@{ Name = 'worker-a'; Directory = (Join-Path $script:ChunkShiftRuntimeDir 'worker-a'); Url = 'http://127.0.0.1:8081/status' },
        [pscustomobject]@{ Name = 'worker-b'; Directory = (Join-Path $script:ChunkShiftRuntimeDir 'worker-b'); Url = 'http://127.0.0.1:8082/status' }
    )
}
