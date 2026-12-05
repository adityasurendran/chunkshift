#requires -Version 5.1
<#
.SYNOPSIS
    Reset one or both worker arenas through the ChunkShift admin API.

.DESCRIPTION
    Sends POST /api/reset to the proxy admin port with the admin bearer token.
    Targets: a (worker-a), b (worker-b), all.

.EXAMPLE
    powershell -ExecutionPolicy Bypass -File scripts\reset-arenas.ps1 -Target all

.EXAMPLE
    powershell -ExecutionPolicy Bypass -File scripts\reset-arenas.ps1 -Target b -DryRun
#>
[CmdletBinding()]
param(
    [ValidateSet('a', 'b', 'all')][string]$Target = 'all',
    [string]$AdminUrl = '',
    [switch]$DryRun
)

$ErrorActionPreference = 'Stop'
Set-StrictMode -Version 2.0
. (Join-Path $PSScriptRoot '_common.ps1')

if (-not $AdminUrl) {
    $AdminUrl = [Environment]::GetEnvironmentVariable('CHUNKSHIFT_ADMIN_URL')
}
if (-not $AdminUrl) {
    $AdminUrl = 'http://127.0.0.1:8080'
}
$AdminUrl = $AdminUrl.TrimEnd('/')

$token = Get-AdminToken
if ([string]::IsNullOrWhiteSpace($token)) {
    throw "Admin token missing. Run scripts\bootstrap.ps1 (looks for runtime\secrets\admin-token.txt)."
}

$worker = switch ($Target) {
    'a' { 'worker-a' }
    'b' { 'worker-b' }
    default { 'all' }
}

$body = @{ worker = $worker } | ConvertTo-Json -Compress
$headers = @{
    Authorization        = "Bearer $token"
    'X-Admin-Token'      = $token
    'X-ChunkShift-Token' = $token
}

Write-Step "Reset arenas: $worker"
Write-Info "POST $AdminUrl/api/reset"
Write-Info "body $body"

if ($DryRun) {
    Write-Ok 'dry run: request not sent'
    return
}

try {
    $response = Invoke-RestMethod -Method Post -Uri "$AdminUrl/api/reset" `
        -Headers $headers -ContentType 'application/json' -Body $body -TimeoutSec 30
    if ($null -ne $response) {
        $response | ConvertTo-Json -Depth 12
    }
    else {
        Write-Ok 'reset request accepted (empty response)'
    }
}
catch {
    Write-Fail "reset failed: $($_.Exception.Message)"
    try {
        if ($_.Exception.Response) {
            $reader = New-Object System.IO.StreamReader($_.Exception.Response.GetResponseStream())
            $text = $reader.ReadToEnd()
            $reader.Dispose()
            if ($text) { Write-Host "  response: $text" }
        }
    }
    catch {
        # Best effort only.
    }
    throw
}
