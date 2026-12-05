#requires -Version 5.1
<#
.SYNOPSIS
    Two-machine laptop launcher: bootstrap if needed, start worker A + proxy.

.DESCRIPTION
    Use this on the laptop after the Raspberry Pi has been bootstrapped and
    worker B is running. The Pi must already contain this repo's shared
    runtime/secrets/worker-token.txt and runtime/proxy/forwarding.secret.

    -WorkerBHost is the Pi's LAN IP or Tailscale IP (for example
    192.168.1.50 or 100.64.0.10). It is written into velocity.toml and the
    proxy plugin config.

.EXAMPLE
    powershell -ExecutionPolicy Bypass -File scripts\two-machine\start-laptop.ps1 -WorkerBHost 100.64.0.10
#>
[CmdletBinding()]
param(
    [Parameter(Mandatory)][string]$WorkerBHost,
    [switch]$NoWait,
    [int]$TimeoutSec = 240,
    [string]$JavaHome = ''
)

$ErrorActionPreference = 'Stop'
Set-StrictMode -Version 2.0
. (Join-Path $PSScriptRoot '..\_common.ps1')

$root = Get-ChunkShiftRoot
$runtime = Get-ChunkShiftRuntime
$bootstrap = Join-Path $root 'scripts\bootstrap.ps1'
$velocityToml = Join-Path $runtime 'proxy\velocity.toml'

$WorkerBHost = $WorkerBHost.Trim()
if ($WorkerBHost -notmatch '^[A-Za-z0-9]([A-Za-z0-9.-]*[A-Za-z0-9])?$') {
    throw "Invalid -WorkerBHost '$WorkerBHost'. Use a hostname or IPv4 address."
}

$needFullBootstrap =
    (-not (Test-Path -LiteralPath $velocityToml)) -or
    (-not (Test-Path -LiteralPath (Join-Path $runtime 'proxy\velocity.jar'))) -or
    (-not (Test-Path -LiteralPath (Join-Path $runtime 'worker-a\paper.jar'))) -or
    (-not (Test-Path -LiteralPath (Join-Path $runtime 'proxy\plugins\chunkshift-proxy.jar'))) -or
    (-not (Test-Path -LiteralPath (Join-Path $runtime 'worker-a\plugins\chunkshift-worker.jar')))

if ($needFullBootstrap) {
    Write-Step 'Runtime incomplete; running full bootstrap'
    & $bootstrap -WorkerBHost $WorkerBHost -JavaHome $JavaHome
}
else {
    $velocityText = [System.IO.File]::ReadAllText($velocityToml)
    if ($velocityText.IndexOf("worker-b = `"${WorkerBHost}:25567`"", [StringComparison]::Ordinal) -lt 0) {
        Write-Step "Worker B host changed to $WorkerBHost; regenerating configs only"
        & $bootstrap -ConfigOnly -Force -WorkerBHost $WorkerBHost -JavaHome $JavaHome
    }
    else {
        Write-Info "velocity.toml already points worker-b at $WorkerBHost"
    }
}

& (Join-Path $root 'scripts\start-worker.ps1') -Worker a -JavaHome $JavaHome
& (Join-Path $root 'scripts\start-proxy.ps1') -JavaHome $JavaHome

if ($NoWait) {
    Write-Ok 'Laptop processes launched (-NoWait).'
    return
}

$token = Get-WorkerToken
$headers = @{}
if ($token) { $headers['X-ChunkShift-Token'] = $token }

Write-Step 'Waiting for worker A and proxy'
if (Wait-ForHttp -Url 'http://127.0.0.1:8081/status' -Headers $headers -TimeoutSec $TimeoutSec) {
    Write-Ok 'worker-a is answering'
}
else {
    Write-Warn 'worker-a did not answer; check runtime\worker-a\console.log'
}
if (Wait-ForHttp -Url 'http://127.0.0.1:8080/api/status' -TimeoutSec 90) {
    Write-Ok 'proxy admin API is answering'
}
else {
    Write-Warn 'proxy admin API did not answer; check runtime\proxy\console.log'
}

Write-Host ""
Write-Host "  Players:  <laptop-LAN-or-Tailscale-IP>:25565"
Write-Host "  Status:   powershell -ExecutionPolicy Bypass -File scripts\status.ps1"
Write-Host "  Worker B: http://${WorkerBHost}:8082/status"
