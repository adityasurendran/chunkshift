#requires -Version 5.1
<#
.SYNOPSIS
    Generate a two-node Nebula mesh (CA, host certs, configs, bundles).

.DESCRIPTION
    Produces mesh\out\pki and mesh\out\bundle-a.zip / bundle-b.zip for the two
    demo laptops. This machine is not part of the mesh. The CA private key stays
    in mesh\out\pki and must never be committed or copied to a laptop.

.PARAMETER LaptopAIp
    The real reachable address of laptop-a (LAN IP or public IP/DNS).

.PARAMETER LaptopBIp
    The real reachable address of laptop-b.

.EXAMPLE
    powershell -ExecutionPolicy Bypass -File mesh\generate-nebula.ps1 -LaptopAIp 192.0.2.50 -LaptopBIp 192.0.2.60
#>
[CmdletBinding()]
param(
    [string]$OutDir = (Join-Path $PSScriptRoot 'out'),
    [string]$NebulaZip = '',
    [string]$NebulaVersion = '1.12.0',
    [string]$LaptopAIp = '<OTHER_LAN_IP>',
    [string]$LaptopBIp = '<OTHER_LAN_IP>'
)
$ErrorActionPreference = 'Stop'
New-Item -ItemType Directory -Force -Path $OutDir | Out-Null

$zip = if ($NebulaZip) { $NebulaZip } else { Join-Path $OutDir "nebula-$NebulaVersion.zip" }
if (-not (Test-Path $zip)) {
    $url = "https://github.com/slackhq/nebula/releases/download/v$NebulaVersion/nebula-windows-amd64.zip"
    Write-Host "Downloading $url"
    Invoke-WebRequest -UseBasicParsing -Uri $url -OutFile $zip
}
$bin = Join-Path $OutDir 'bin'
if (Test-Path $bin) { Remove-Item $bin -Recurse -Force }
Expand-Archive -Path $zip -DestinationPath $bin -Force

$nebula = Join-Path $bin 'nebula.exe'
$nest = Join-Path $bin 'nebula-cert.exe'
$wintun = Join-Path $bin 'dist\windows\wintun\bin\amd64\wintun.dll'
if (-not (Test-Path $wintun)) { throw "wintun.dll not found in $bin" }

$pki = Join-Path $OutDir 'pki'
if (-not (Test-Path (Join-Path $pki 'ca.crt'))) {
    New-Item -ItemType Directory -Force -Path $pki | Out-Null
    Push-Location $pki
    & $nest ca -name 'chunkshift-mesh'
    & $nest sign -name 'laptop-a' -ip '10.42.0.1/24' -groups 'demo'
    & $nest sign -name 'laptop-b' -ip '10.42.0.2/24' -groups 'demo'
    Pop-Location
}

function Write-HostBundle {
    param(
        [string]$Name,
        [string]$ThisIp,
        [string]$OtherName,
        [string]$OtherIp,
        [string]$OtherReal,
        [bool]$Lighthouse
    )
    $dir = Join-Path $OutDir "bundle-$($Name.Substring($Name.Length - 1))"
    if (Test-Path $dir) { Remove-Item $dir -Recurse -Force }
    New-Item -ItemType Directory -Force -Path $dir | Out-Null
    Copy-Item $nebula $dir
    Copy-Item $wintun $dir
    Copy-Item (Join-Path $pki 'ca.crt') $dir
    Copy-Item (Join-Path $pki "$Name.crt") $dir
    Copy-Item (Join-Path $pki "$Name.key") $dir

    $lh = if ($Lighthouse) { 'true' } else { 'false' }
    $hosts = if ($Lighthouse) { '[]' } else { '["' + $OtherIp + '"]' }
    $config = @"
pki:
  ca: ca.crt
  cert: $Name.crt
  key: $Name.key

static_host_map:
  "$OtherIp": ["${OtherReal}:4242"]

lighthouse:
  am_lighthouse: $lh
  interval: 60
  hosts: $hosts

listen:
  host: 0.0.0.0
  port: 4242

punchy:
  punch: true

relay:
  am_relay: false
  use_relays: false

tun:
  dev: nebula1
  drop_local_broadcast: false
  drop_multicast: false
  tx_queue: 500
  mtu: 1300

logging:
  level: info
  format: text

firewall:
  outbound:
    - port: any
      proto: any
      host: any
  inbound:
    - port: any
      proto: any
      group: demo
"@
    Set-Content -Path (Join-Path $dir 'config.yml') -Value $config -Encoding UTF8

    $readme = @"
# Nebula bundle: $Name

You are **$Name** with Nebula IP **$ThisIp**. The other node is $OtherName ($OtherIp).

## Run

1. Put both laptops on the same network (or make one address reachable).
2. Allow **UDP 4242** through Windows Firewall.
3. Right-click ``run-nebula.cmd`` -> **Run as administrator**.
   (Nebula needs admin to create the Wintun adapter.)
4. Test: ``ping $OtherIp``

## If the other address changed

Edit ``config.yml`` -> ``static_host_map`` and replace the host with the other
laptop's real LAN/public address. Port stays ``:4242``.

## Use

- Minecraft proxy: ``${OtherIp}:25565``
- Panel / RCON / SSH: ``$OtherIp``

## Notes

- Laptop-a is the lighthouse. Start laptop-a first, then laptop-b.
- Two nodes need one reachable address; two different NATs without a
  port-forward cannot rendezvous.
- Keep the CA key off the laptops.
"@
    Set-Content -Path (Join-Path $dir 'README.md') -Value $readme -Encoding UTF8
    Set-Content -Path (Join-Path $dir 'run-nebula.cmd') -Value "@echo off`r`ncd /d `"%~dp0`"`r`nnebula.exe -config config.yml`r`npause`r`n" -Encoding ASCII

    $zipOut = Join-Path $OutDir "bundle-$($Name.Substring($Name.Length - 1)).zip"
    if (Test-Path $zipOut) { Remove-Item $zipOut -Force }
    Compress-Archive -Path (Join-Path $dir '*') -DestinationPath $zipOut
    Write-Host "bundle: $zipOut"
}

Write-HostBundle -Name 'laptop-a' -ThisIp '10.42.0.1' -OtherName 'laptop-b' -OtherIp '10.42.0.2' -OtherReal $LaptopBIp -Lighthouse $true
Write-HostBundle -Name 'laptop-b' -ThisIp '10.42.0.2' -OtherName 'laptop-a' -OtherIp '10.42.0.1' -OtherReal $LaptopAIp -Lighthouse $false

Write-Host ""
Write-Host "CA and host certs: $pki"
Write-Host "Give bundle-a.zip to laptop-a and bundle-b.zip to laptop-b."
Write-Host "Do NOT commit pki\ or the bundles; they contain private keys."
