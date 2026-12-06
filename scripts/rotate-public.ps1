#requires -Version 5.1
<#
.SYNOPSIS
    Rotate the public Minecraft tunnel and repoint the session room at the new address.

.DESCRIPTION
    Guest Wi-Fi isolates clients, so the demo publishes port 25565 through a free
    pinggy TCP tunnel. Free tunnels expire after about an hour. This script stops
    the old tunnel, starts a new one, reads the new host:port, and restarts the
    room server with that address so the room page shows it automatically.
#>
[CmdletBinding()]
param(
    [int]$LocalPort = 25565,
    [int]$RoomPort = 8789,
    [int]$Attempts = 4
)

$ErrorActionPreference = 'Continue'
$root = Split-Path $PSScriptRoot -Parent
$runtime = Join-Path $root 'runtime'
$askpass = Join-Path $env:TEMP 'askpass.exe'
$knownHosts = Join-Path $runtime 'tunnel-known-hosts'
$logFile = Join-Path $runtime 'rotate.log'

function Write-Log([string]$message) {
    $line = "{0} {1}" -f (Get-Date).ToString('HH:mm:ss'), $message
    Write-Host $line
    Add-Content -LiteralPath $logFile -Value $line
}

if (-not (Test-Path -LiteralPath $askpass)) {
    $src = Join-Path $env:TEMP 'askpass.cs'
    @'
using System;
class AskPass { static void Main() { Console.WriteLine(""); } }
'@ | Set-Content -LiteralPath $src -Encoding ASCII
    & (Join-Path $env:WINDIR 'Microsoft.NET\Framework64\v4.0.30319\csc.exe') /nologo /out:$askpass $src | Out-Null
}
$env:SSH_ASKPASS = $askpass
$env:SSH_ASKPASS_REQUIRE = 'force'
$env:DISPLAY = ':0'

# Stop only our pinggy forwarders, not any other ssh the user has open.
$old = Get-CimInstance Win32_Process -Filter "Name='ssh.exe'" |
    Where-Object { $_.CommandLine -like '*pinggy*' }
foreach ($process in $old) {
    Write-Log "stopping old tunnel pid $($process.ProcessId)"
    Stop-Process -Id $process.ProcessId -Force -ErrorAction SilentlyContinue
}
Start-Sleep -Seconds 12

$ssh = Join-Path $env:WINDIR 'System32\OpenSSH\ssh.exe'
$address = $null
for ($attempt = 1; $attempt -le $Attempts -and -not $address; $attempt++) {
    $stamp = Get-Date -Format 'HHmmss'
    $out = Join-Path $runtime "tunnel-$stamp.out"
    $err = Join-Path $runtime "tunnel-$stamp.err"
    Write-Log "attempt $attempt"
    $proc = Start-Process -FilePath $ssh -ArgumentList @(
        '-T', '-o', 'PreferredAuthentications=password', '-o', 'NumberOfPasswordPrompts=1',
        '-o', 'StrictHostKeyChecking=accept-new', '-o', "UserKnownHostsFile=$knownHosts",
        '-o', 'ExitOnForwardFailure=yes', '-o', 'ServerAliveInterval=20',
        '-p', '443', "-R0:localhost:$LocalPort", 'tcp@free.pinggy.io'
    ) -RedirectStandardOutput $out -RedirectStandardError $err -WindowStyle Hidden -PassThru

    for ($i = 0; $i -lt 70; $i++) {
        Start-Sleep -Milliseconds 500
        foreach ($path in @($out, $err)) {
            if (Test-Path -LiteralPath $path) {
                $match = Select-String -LiteralPath $path -Pattern 'tcp://([^\s]+)' -ErrorAction SilentlyContinue |
                    Select-Object -First 1
                if ($match) { $address = $match.Matches[0].Groups[1].Value.Trim(); break }
            }
        }
        if ($address) { break }
        if ($proc.HasExited) { break }
    }
    if (-not $address) {
        if (-not $proc.HasExited) { Stop-Process -Id $proc.Id -Force -ErrorAction SilentlyContinue }
        Write-Log "no address on attempt $attempt; waiting"
        Start-Sleep -Seconds 15
    }
}

if (-not $address) {
    Write-Log 'FAILED to obtain a public address'
    exit 1
}

Set-Content -LiteralPath (Join-Path $runtime 'public-address.txt') -Value $address -Encoding ASCII
Write-Log "PUBLIC ADDRESS: $address"

# Restart the standalone room server with the new address.
Get-CimInstance Win32_Process -Filter "Name='node.exe'" |
    Where-Object { $_.CommandLine -like '*tools\room\server.mjs*' } |
    ForEach-Object { Stop-Process -Id $_.ProcessId -Force -ErrorAction SilentlyContinue }
Start-Sleep -Seconds 1

$env:ROOM_PORT = "$RoomPort"
$env:PROXY_URL = 'http://127.0.0.1:8080'
$env:ROOM_NAME = 'PorterShed session'
$env:PUBLIC_MC = $address
$env:PUBLIC_NOTE = 'Public tunnel - works from any network'
Start-Process -FilePath 'C:\Program Files\nodejs\node.exe' `
    -ArgumentList (Join-Path $root 'tools\room\server.mjs') `
    -WorkingDirectory (Join-Path $root 'tools\room') `
    -RedirectStandardOutput (Join-Path $runtime 'room.log') `
    -RedirectStandardError (Join-Path $runtime 'room.err') `
    -WindowStyle Hidden

Start-Sleep -Seconds 3
try {
    $health = Invoke-RestMethod -Uri "http://127.0.0.1:$RoomPort/health" -TimeoutSec 5
    Write-Log "room healthy: devices=$($health.devices) players=$($health.players) proxy=$($health.proxy)"
} catch {
    Write-Log "room health check failed: $($_.Exception.Message)"
}

Write-Host ""
Write-Host "Minecraft address: $address"
Write-Host "Room page:         http://127.0.0.1:$RoomPort/room"
