#requires -Version 5.1
<#
.SYNOPSIS
    Show the replicated evidence state on the proxy and every worker.
#>
[CmdletBinding()]
param([string]$ProxyUrl = 'http://127.0.0.1:8080')

$ErrorActionPreference = 'Stop'
Set-StrictMode -Version 2.0
. (Join-Path $PSScriptRoot '_common.ps1')

$admin = Get-AdminToken
$workerToken = Get-WorkerToken
$headers = @{}
if ($admin) { $headers['X-Admin-Token'] = $admin }

Write-Step 'Proxy replicated state'
$status = Invoke-RestMethod -Uri "$ProxyUrl/api/status" -Headers $headers -TimeoutSec 5
$state = $status.stateReplication
if ($state) {
    Write-Host ("  local: {0} rows, latest seq {1}" -f $state.localDecisionCount, $state.localLatestSeq)
    Write-Host ("  mode:  {0}" -f $state.mode)
    Write-Host ("  note:  {0}" -f $state.note)
}
else {
    Write-Warn 'proxy did not expose stateReplication; is the new proxy jar installed?'
}

Write-Step 'Worker SQLite mirrors'
$workerHeaders = @{ 'X-ChunkShift-Token' = $workerToken }
foreach ($pair in @('worker-a:8081', 'worker-b:8082')) {
    $name = $pair.Split(':')[0]
    $port = $pair.Split(':')[1]
    try {
        $summary = Invoke-RestMethod -Uri "http://127.0.0.1:$port/mirror/summary" -Headers $workerHeaders -TimeoutSec 4
        Write-Ok ("{0}: {1} rows, latest seq {2}, {3} bytes" -f $name,
            $summary.decisionCount, $summary.latestSeq, $summary.dbSizeBytes)
    }
    catch {
        Write-Warn "$name mirror unreachable on $port"
    }
}

Write-Host ""
Write-Host "  Recover after losing the proxy machine: start the proxy, or run scripts\state-recover.ps1."
