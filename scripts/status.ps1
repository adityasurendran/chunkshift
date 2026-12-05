#requires -Version 5.1
<#
.SYNOPSIS
    Print ChunkShift proxy /api/status plus direct worker telemetry.

.DESCRIPTION
    The proxy dashboard API is public on the trusted LAN (publicStatus: true).
    Worker /status requires the shared X-ChunkShift-Token header, which this
    script reads from runtime/secrets/worker-token.txt.

.EXAMPLE
    powershell -ExecutionPolicy Bypass -File scripts\status.ps1

.EXAMPLE
    powershell -ExecutionPolicy Bypass -File scripts\status.ps1 -Raw
#>
[CmdletBinding()]
param(
    [string]$Url = 'http://127.0.0.1:8080/api/status',
    [switch]$Raw,
    [switch]$NoWorkers
)

$ErrorActionPreference = 'Stop'
Set-StrictMode -Version 2.0
. (Join-Path $PSScriptRoot '_common.ps1')

function Get-JsonProperty {
    param(
        [Parameter(Mandatory)]$Object,
        [Parameter(Mandatory)][string]$Name,
        $Default = $null
    )
    $property = $Object.PSObject.Properties[$Name]
    if ($null -ne $property) {
        return $property.Value
    }
    return $Default
}

$runtime = Get-ChunkShiftRuntime
$token = Get-WorkerToken

Write-Host ""
Write-Host "ChunkShift status" -ForegroundColor White
Write-Host "  $Url"

foreach ($service in (Get-ChunkShiftServices)) {
    $pidFile = Join-Path $service.Directory 'server.pid'
    $managed = Get-ManagedProcess -PidFile $pidFile -RuntimeRoot $runtime
    if ($managed) {
        Write-Host ("  {0,-9} pid {1}" -f $service.Name, $managed.Id) -ForegroundColor Green
    }
    else {
        Write-Host ("  {0,-9} not running" -f $service.Name) -ForegroundColor DarkGray
    }
}

Write-Step 'Proxy /api/status'
$proxy = Invoke-HttpProbe -Url $Url -TimeoutSec 5
if ($proxy.Ok) {
    if ($Raw) {
        Write-Host $proxy.Body
    }
    else {
        try {
            $parsed = $proxy.Body | ConvertFrom-Json
            $parsed | ConvertTo-Json -Depth 12
        }
        catch {
            Write-Host $proxy.Body
        }
    }
}
else {
    Write-Warn "Proxy status failed: $($proxy.Error)"
    Write-Warn 'If the proxy plugin is still starting, wait a few seconds and retry. Check runtime\proxy\console.log.'
}

if (-not $NoWorkers) {
    Write-Step 'Direct worker telemetry'
    $headers = @{}
    if ($token) { $headers['X-ChunkShift-Token'] = $token }
    $workers = @(
        @{ Name = 'worker-a'; Url = 'http://127.0.0.1:8081/status' },
        @{ Name = 'worker-b'; Url = 'http://127.0.0.1:8082/status' }
    )
    foreach ($worker in $workers) {
        $probe = Invoke-HttpProbe -Url $worker.Url -Headers $headers -TimeoutSec 4
        if (-not $probe.Ok) {
            Write-Host ("  {0,-9} {1}" -f $worker.Name, $probe.Error) -ForegroundColor Yellow
            continue
        }
        try {
            $data = $probe.Body | ConvertFrom-Json
            $sessions = Get-JsonProperty -Object $data -Name 'activeSessions' -Default '?'
            $capacity = Get-JsonProperty -Object $data -Name 'capacity' -Default '?'
            $msptRaw = Get-JsonProperty -Object $data -Name 'msptMedian' -Default $null
            $tpsRaw = Get-JsonProperty -Object $data -Name 'tps' -Default $null
            $arena = Get-JsonProperty -Object $data -Name 'arenaLoaded' -Default '?'
            $reported = Get-JsonProperty -Object $data -Name 'reportedAtEpochMs' -Default 0
            $mspt = if ($null -ne $msptRaw) { ('{0:N1}' -f [double]$msptRaw) } else { '?' }
            $tps = if ($null -ne $tpsRaw) { ('{0:N1}' -f [double]$tpsRaw) } else { '?' }
            $age = if ($null -ne $reported -and [long]$reported -gt 0) {
                [Math]::Round(((Get-Date).ToUniversalTime() - [DateTimeOffset]::FromUnixTimeMilliseconds([long]$reported).UtcDateTime).TotalMilliseconds)
            }
            else { '?' }
            Write-Host ("  {0,-9} sessions={1}/{2} msptMedian={3} tps={4} arena={5} ageMs={6}" -f `
                    $worker.Name, $sessions, $capacity, $mspt, $tps, $arena, $age) -ForegroundColor Green
        }
        catch {
            Write-Host $probe.Body
        }
    }
}

Write-Host ""
