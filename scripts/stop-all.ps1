#requires -Version 5.1
<#
.SYNOPSIS
    Stop the ChunkShift proxy and workers that were started by these scripts.

.DESCRIPTION
    Only processes whose PID file points at a java process running from this
    repo's runtime directory are stopped. Unrelated Java processes are never
    touched. Tries a graceful close first, then forces after -GraceSeconds.
#>
[CmdletBinding()]
param(
    [int]$GraceSeconds = 12
)

$ErrorActionPreference = 'Stop'
Set-StrictMode -Version 2.0
. (Join-Path $PSScriptRoot '_common.ps1')

$runtime = Get-ChunkShiftRuntime

Write-Step 'Stopping ChunkShift services'
foreach ($service in (Get-ChunkShiftServices)) {
    Stop-ManagedJava -Name $service.Name -WorkingDirectory $service.Directory `
        -RuntimeRoot $runtime -GraceSeconds $GraceSeconds
}

Write-Host ""
Write-Ok 'Stop pass complete.'
