#requires -Version 5.1
<#
.SYNOPSIS
    Promote the replicated standby world to a running Paper server.

Run only after the primary is stopped. The standby is a clone of worker-a with
the same ports/identity, so the proxy sees worker-a return on the same address.
#>
[CmdletBinding()]
param(
    [string]$StandbyDir = '',
    [string]$Runtime = '',
    [string]$JavaHome = '',
    [int]$HeapMb = 2048
)
$ErrorActionPreference = 'Stop'
if (-not $Runtime) {
    $Runtime = (Resolve-Path (Join-Path $PSScriptRoot '..\..\runtime')).Path
}
if (-not $StandbyDir) { $StandbyDir = Join-Path $Runtime 'worker-standby' }

$java = if ($JavaHome) { Join-Path $JavaHome 'bin\java.exe' } else { '' }
if (-not $java -or -not (Test-Path $java)) {
    $cmd = Get-Command java -ErrorAction SilentlyContinue
    if (-not $cmd) { throw "java not found; pass -JavaHome" }
    $java = $cmd.Source
}
if (-not (Test-Path (Join-Path $StandbyDir 'paper.jar'))) { throw "paper.jar missing in $StandbyDir" }

# A stale session.lock from a previous run can block the world load.
Get-ChildItem -Path $StandbyDir -Recurse -Filter 'session.lock' -ErrorAction SilentlyContinue |
    Remove-Item -Force -ErrorAction SilentlyContinue

$env:CHUNKSHIFT_WORKER_TOKEN = (Get-Content (Join-Path $Runtime 'secrets\worker-token.txt') -Raw).Trim()
$out = Join-Path $StandbyDir 'standby.log'
$err = Join-Path $StandbyDir 'standby.err.log'
$args = @("-Xms512M", "-Xmx${HeapMb}M", "-XX:+UseG1GC", "-jar", "paper.jar", "--nogui")
$p = Start-Process -FilePath $java -ArgumentList $args -WorkingDirectory $StandbyDir `
    -RedirectStandardOutput $out -RedirectStandardError $err -PassThru -WindowStyle Hidden
$p.Id | Set-Content (Join-Path $StandbyDir 'server.pid')
Write-Output "standby promoted pid=$($p.Id) dir=$StandbyDir"
