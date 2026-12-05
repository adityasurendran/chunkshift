#requires -Version 5.1
<#
.SYNOPSIS
    Start proxy + worker A + worker B on this machine (single-machine demo).

.DESCRIPTION
    Workers are started before the proxy so the first telemetry poll succeeds.
    Logs go to runtime/<name>/console.log and PIDs to server.pid in the same
    folder. Use -NoWait to return immediately instead of waiting for health.

.EXAMPLE
    powershell -ExecutionPolicy Bypass -File scripts\run-local.ps1

.EXAMPLE
    powershell -ExecutionPolicy Bypass -File scripts\run-local.ps1 -NoWait
#>
[CmdletBinding()]
param(
    [switch]$NoWait,
    [int]$TimeoutSec = 180,
    [string]$JavaHome = ''
)

$ErrorActionPreference = 'Stop'
Set-StrictMode -Version 2.0
. (Join-Path $PSScriptRoot '_common.ps1')

$runtime = Get-ChunkShiftRuntime
$token = Get-WorkerToken

foreach ($required in @(
        'proxy\velocity.jar',
        'proxy\plugins\chunkshift-proxy.jar',
        'worker-a\paper.jar',
        'worker-b\paper.jar',
        'worker-a\plugins\chunkshift-worker.jar',
        'worker-b\plugins\chunkshift-worker.jar'
    )) {
    if (-not (Test-Path -LiteralPath (Join-Path $runtime $required))) {
        throw "runtime/$required is missing. Run scripts\bootstrap.ps1 first."
    }
}

Write-Step 'Starting local ChunkShift stack'
& (Join-Path $PSScriptRoot 'start-worker.ps1') -Worker a -JavaHome $JavaHome
& (Join-Path $PSScriptRoot 'start-worker.ps1') -Worker b -JavaHome $JavaHome
& (Join-Path $PSScriptRoot 'start-proxy.ps1') -JavaHome $JavaHome

if ($NoWait) {
    Write-Host ""
    Write-Ok 'Processes launched (-NoWait).'
    Write-Host "  status: powershell -ExecutionPolicy Bypass -File scripts\status.ps1"
    return
}

Write-Step 'Waiting for worker status endpoints'
$workerHeaders = @{ 'X-ChunkShift-Token' = $token }
$workerA = Wait-ForHttp -Url 'http://127.0.0.1:8081/status' -Headers $workerHeaders -TimeoutSec $TimeoutSec -Label 'worker-a'
$workerB = Wait-ForHttp -Url 'http://127.0.0.1:8082/status' -Headers $workerHeaders -TimeoutSec $TimeoutSec -Label 'worker-b'

if ($workerA) { Write-Ok 'worker-a /status is answering' } else { Write-Warn 'worker-a did not answer; check runtime\worker-a\console.log' }
if ($workerB) { Write-Ok 'worker-b /status is answering' } else { Write-Warn 'worker-b did not answer; check runtime\worker-b\console.log' }

Write-Step 'Waiting for proxy admin API'
$proxyOk = Wait-ForHttp -Url 'http://127.0.0.1:8080/api/status' -TimeoutSec 90 -Label 'proxy'
if ($proxyOk) {
    Write-Ok 'proxy /api/status is answering'
}
else {
    Write-Warn 'proxy /api/status did not answer. If the proxy plugin is still starting, check runtime\proxy\console.log.'
    Write-Warn 'Worker endpoints above are the source of truth for telemetry.'
}

Write-Host ""
Write-Host "  Players:  <this-machine-LAN-IP>:25565"
Write-Host "  Status:   http://127.0.0.1:8080/api/status"
Write-Host "  Workers:  http://127.0.0.1:8081/status  http://127.0.0.1:8082/status"
Write-Host "  Logs:     runtime\proxy\console.log, runtime\worker-a\console.log, runtime\worker-b\console.log"
Write-Host "  Stop:     powershell -ExecutionPolicy Bypass -File scripts\stop-all.ps1"
