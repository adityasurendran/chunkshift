#requires -Version 5.1
<#
.SYNOPSIS
    Start a ChunkShift Paper worker (A on 25566/8081, B on 25567/8082).
#>
[CmdletBinding()]
param(
    [Parameter(Mandatory)][ValidateSet('a', 'b', 'c')][string]$Worker,
    [string]$JavaHome = '',
    [int]$HeapMb = 0
)

$ErrorActionPreference = 'Stop'
Set-StrictMode -Version 2.0
. (Join-Path $PSScriptRoot '_common.ps1')

$root = Get-ChunkShiftRoot
$runtime = Get-ChunkShiftRuntime
$name = "worker-$Worker"
$workerDir = Join-Path $runtime $name
$pidFile = Join-Path $workerDir 'server.pid'

if ($Worker -eq 'a') {
    $paperPort = 25566
    $httpPort = 8081
    if ($HeapMb -le 0) { $HeapMb = 2048 }
}
elseif ($Worker -eq 'b') {
    $paperPort = 25567
    $httpPort = 8082
    if ($HeapMb -le 0) { $HeapMb = 1536 }
}
else {
    # worker-c: third table laptop in the 3-machine demo.
    $paperPort = 25568
    $httpPort = 8083
    if ($HeapMb -le 0) { $HeapMb = 1536 }
}

if (-not (Test-Path -LiteralPath (Join-Path $workerDir 'paper.jar'))) {
    throw "runtime/$name/paper.jar is missing. Run scripts\bootstrap.ps1 first."
}
if (-not (Test-Path -LiteralPath (Join-Path $workerDir 'plugins\chunkshift-worker.jar'))) {
    throw "runtime/$name/plugins/chunkshift-worker.jar is missing. Run scripts\bootstrap.ps1 first."
}
if (-not (Test-Path -LiteralPath (Join-Path $workerDir 'plugins\ChunkShiftWorker\config.yml'))) {
    throw "runtime/$name/plugins/ChunkShiftWorker/config.yml is missing. Run scripts\bootstrap.ps1 first."
}

$existing = Get-ManagedProcess -PidFile $pidFile -RuntimeRoot $runtime
if ($existing) {
    Write-Ok "$name already running (pid $($existing.Id))"
    Write-Host "  status: http://127.0.0.1:$httpPort/status"
    return
}

if (Test-PortListening -TargetHost '127.0.0.1' -Port $paperPort) {
    throw "Port $paperPort is already in use. Stop the other server first ($name expects $paperPort)."
}

Import-ChunkShiftEnv -Path (Join-Path $runtime "$name.env")
$workerToken = Get-WorkerToken
if ([string]::IsNullOrWhiteSpace($workerToken)) {
    throw "Worker token missing. Run scripts\bootstrap.ps1."
}

$java = Require-ChunkShiftJava -PreferredHome $JavaHome
Write-Step "Starting $name (Paper, port $paperPort)"
Write-Info "java: $($java.Exe)"

$options = @(
    "-Xms512M",
    "-Xmx${HeapMb}M",
    "-XX:+UseG1GC",
    "-XX:+ParallelRefProcEnabled",
    "-XX:MaxGCPauseMillis=200"
)

Start-ManagedJava -Name $name -WorkingDirectory $workerDir `
    -JarPath (Join-Path $workerDir 'paper.jar') `
    -JavaOptions $options `
    -ServerArgs @('--nogui') `
    -EnvironmentOverrides @{
        CHUNKSHIFT_WORKER_TOKEN = $workerToken
        CHUNKSHIFT_WORKER_ID    = $name
    } `
    -PreferredJavaHome $JavaHome | Out-Null

Write-Host ""
Write-Host "  $name Paper port:   $paperPort"
Write-Host "  $name status:       http://127.0.0.1:$httpPort/status"
Write-Host "  proxy header:       X-ChunkShift-Token: <runtime/secrets/worker-token.txt>"
Write-Host "  log:                $workerDir\console.log"
Write-Host ""
Write-Host "  First Paper start generates the world and can take 30-90 seconds." -ForegroundColor Gray
