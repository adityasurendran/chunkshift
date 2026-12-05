#requires -Version 5.1
<#
.SYNOPSIS
    Ask the running proxy to pull decision history from every reachable worker.
.DESCRIPTION
    The proxy also does this automatically at startup. This endpoint is useful
    when the local JSONL was deleted while the proxy stayed up.
#>
[CmdletBinding()]
param([string]$ProxyUrl = 'http://127.0.0.1:8080')

$ErrorActionPreference = 'Stop'
Set-StrictMode -Version 2.0
. (Join-Path $PSScriptRoot '_common.ps1')

$admin = Get-AdminToken
if ([string]::IsNullOrWhiteSpace($admin)) {
    throw 'Admin token missing. Run scripts\bootstrap.ps1.'
}

Write-Step 'Recovering proxy decision history from worker mirrors'
$response = Invoke-RestMethod -Uri "$ProxyUrl/api/state/recover" -Method Post `
    -Headers @{ 'X-Admin-Token' = $admin } -ContentType 'application/json' -Body '{}' -TimeoutSec 15
Write-Ok ("rebuilt {0} row(s); local copy now {1} rows, latest seq {2}" -f
    $response.rebuilt, $response.localDecisionCount, $response.localLatestSeq)
