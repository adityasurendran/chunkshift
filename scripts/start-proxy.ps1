#requires -Version 5.1
<#
.SYNOPSIS
    Start the ChunkShift Velocity proxy on port 25565.
#>
[CmdletBinding()]
param(
    [string]$JavaHome = '',
    [int]$HeapMb = 1024
)

$ErrorActionPreference = 'Stop'
Set-StrictMode -Version 2.0
. (Join-Path $PSScriptRoot '_common.ps1')

$root = Get-ChunkShiftRoot
$runtime = Get-ChunkShiftRuntime
$proxyDir = Join-Path $runtime 'proxy'
$pidFile = Join-Path $proxyDir 'server.pid'

if (-not (Test-Path -LiteralPath (Join-Path $proxyDir 'velocity.jar'))) {
    throw "runtime/proxy/velocity.jar is missing. Run scripts\bootstrap.ps1 first."
}
if (-not (Test-Path -LiteralPath (Join-Path $proxyDir 'plugins\chunkshift-proxy.jar'))) {
    throw "runtime/proxy/plugins/chunkshift-proxy.jar is missing. Run scripts\bootstrap.ps1 first."
}

$existing = Get-ManagedProcess -PidFile $pidFile -RuntimeRoot $runtime
if ($existing) {
    Write-Ok "proxy already running (pid $($existing.Id))"
    Write-Host "  status: http://127.0.0.1:8080/api/status"
    return
}

if (Test-PortListening -TargetHost '127.0.0.1' -Port 25565) {
    throw "Port 25565 is already in use. Stop the other server or proxy first (ChunkShift uses 25565 for players)."
}

Import-ChunkShiftEnv -Path (Join-Path $runtime 'proxy.env')
$workerToken = Get-WorkerToken
$adminToken = Get-AdminToken
if ([string]::IsNullOrWhiteSpace($workerToken)) {
    throw "Worker token missing. Run scripts\bootstrap.ps1."
}
if ([string]::IsNullOrWhiteSpace($adminToken)) {
    throw "Admin token missing. Run scripts\bootstrap.ps1."
}

$java = Require-ChunkShiftJava -PreferredHome $JavaHome
Write-Step "Starting proxy (Velocity)"
Write-Info "java: $($java.Exe)"

$options = @(
    "-Xms256M",
    "-Xmx${HeapMb}M",
    "-XX:+UseG1GC"
)

Start-ManagedJava -Name 'proxy' -WorkingDirectory $proxyDir `
    -JarPath (Join-Path $proxyDir 'velocity.jar') `
    -JavaOptions $options `
    -EnvironmentOverrides @{
        CHUNKSHIFT_WORKER_TOKEN = $workerToken
        CHUNKSHIFT_ADMIN_TOKEN  = $adminToken
    } `
    -PreferredJavaHome $JavaHome | Out-Null

Write-Host ""
Write-Host "  players connect to: 0.0.0.0:25565 (use this machine's LAN/Tailscale IP)"
Write-Host "  admin/status API:    http://127.0.0.1:8080/api/status"
Write-Host "  log:                 $proxyDir\console.log"
