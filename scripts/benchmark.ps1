#requires -Version 5.1
<#
.SYNOPSIS
    Run the Node benchmark harness in tools/bench.

.DESCRIPTION
    The bench tool lives in tools\bench and is invoked as:
        node tools/bench/bench.mjs [args...]

    Install its dependencies once:
        cd tools\bench ; npm install

    Tokens/admin URL are loaded from runtime env files so the bench can query
    /api/status and worker telemetry. Any arguments after the script name are
    passed through unchanged.

.EXAMPLE
    powershell -ExecutionPolicy Bypass -File scripts\benchmark.ps1 --bots 4 --dry-run

.EXAMPLE
    powershell -ExecutionPolicy Bypass -File scripts\benchmark.ps1 --mode adaptive --bots 4 --repeat 2 --out evidence\bench
#>
[CmdletBinding()]
param(
    [Parameter(ValueFromRemainingArguments = $true)][string[]]$BenchArgs = @()
)

$ErrorActionPreference = 'Stop'
Set-StrictMode -Version 2.0
. (Join-Path $PSScriptRoot '_common.ps1')

$root = Get-ChunkShiftRoot
$runtime = Get-ChunkShiftRuntime
$benchScript = Join-Path $root 'tools\bench\bench.mjs'

$nodeCommand = Get-Command node.exe -ErrorAction SilentlyContinue
if (-not $nodeCommand -or -not $nodeCommand.Source) {
    throw "Node.js was not found on PATH. Install Node 20+ and reopen the terminal."
}
if (-not (Test-Path -LiteralPath $benchScript)) {
    throw "tools\bench\bench.mjs was not found; see tools\bench\README.md."
}

Import-ChunkShiftEnv -Path (Join-Path $runtime 'proxy.env')
if (-not $env:CHUNKSHIFT_ADMIN_URL) {
    $env:CHUNKSHIFT_ADMIN_URL = 'http://127.0.0.1:8080'
}

Write-Step 'ChunkShift benchmark'
Write-Info "node $(& $nodeCommand.Source --version)"
Write-Info "script $benchScript"
if ($BenchArgs.Count -gt 0) {
    Write-Info ("args " + ($BenchArgs -join ' '))
}

Push-Location $root
try {
    & $nodeCommand.Source $benchScript @BenchArgs
    $exitCode = $LASTEXITCODE
}
finally {
    Pop-Location
}

if ($exitCode -ne 0) {
    throw "benchmark exited with code $exitCode"
}
