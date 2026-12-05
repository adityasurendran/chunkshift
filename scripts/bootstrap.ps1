#requires -Version 5.1
<#
.SYNOPSIS
    Prepare the ChunkShift demo runtime on Windows (proxy + worker A + worker B).

.DESCRIPTION
    Downloads pinned Paper/Velocity jars (SHA256 verified), builds the plugin
    jars with the Gradle wrapper, generates secrets and per-server configs, and
    copies everything into runtime/. Safe to re-run.

    By default an existing config/secret is never overwritten. Use -Force to
    regenerate configs and re-download jars; -RotateSecrets is a separate,
    explicit switch because rotating tokens or the forwarding secret breaks a
    second machine until the new files are copied there.

.PARAMETER WorkerBHost
    Hostname/IP of the Raspberry Pi that runs worker B. Defaults to
    WORKER_B_HOST or 127.0.0.1 (single-machine demo). Used in velocity.toml and
    the proxy plugin config.

.PARAMETER JavaHome
    Optional Java 21 home. Otherwise JAVA_HOME, runtime/java-home.txt, PATH and
    the usual Temurin install folders are searched.

.PARAMETER ConfigOnly
    Skip jar downloads/build and only generate configs, env files and secrets.
    Intended for editing/validating configs and for CI.

.EXAMPLE
    powershell -ExecutionPolicy Bypass -File scripts\bootstrap.ps1 -WorkerBHost 192.168.1.50

.EXAMPLE
    powershell -ExecutionPolicy Bypass -File scripts\bootstrap.ps1 -Force -WorkerBHost 100.64.0.10
#>
[CmdletBinding()]
param(
    [switch]$Force,
    [switch]$RotateSecrets,
    [switch]$SkipBuild,
    [switch]$SkipDownload,
    [switch]$ConfigOnly,
    [string]$WorkerBHost = '',
    [string]$JavaHome = '',
    [string]$WorkerToken = '',
    [string]$ForwardingSecret = ''
)

$ErrorActionPreference = 'Stop'
Set-StrictMode -Version 2.0

. (Join-Path $PSScriptRoot '_common.ps1')

$ForceConfigs = $Force -or $RotateSecrets

# Merges a direct child key under the top-level `settings:` block of a Paper
# config without disturbing the rest of the file. Used for spigot.yml and
# bukkit.yml, which Paper rewrites with its own defaults on first start.
function Set-YamlSettingsValue {
    param(
        [Parameter(Mandatory)][string]$Path,
        [Parameter(Mandatory)][string]$Key,
        [Parameter(Mandatory)][string]$Value
    )
    if (-not (Test-Path -LiteralPath $Path)) {
        return $false
    }
    $lines = New-Object System.Collections.Generic.List[string]
    foreach ($line in [System.IO.File]::ReadAllLines($Path)) {
        $lines.Add($line) | Out-Null
    }

    $settingsIndex = -1
    for ($i = 0; $i -lt $lines.Count; $i++) {
        if ($lines[$i] -match '^settings:\s*(#.*)?$') {
            $settingsIndex = $i
            break
        }
    }

    if ($settingsIndex -lt 0) {
        $lines.Add('') | Out-Null
        $lines.Add('settings:') | Out-Null
        $lines.Add("  ${Key}: ${Value}") | Out-Null
    }
    else {
        $end = $lines.Count
        for ($i = $settingsIndex + 1; $i -lt $lines.Count; $i++) {
            if ($lines[$i].Trim().Length -eq 0) { continue }
            if ($lines[$i] -match '^\S') {
                $end = $i
                break
            }
        }

        $indent = 2
        for ($i = $settingsIndex + 1; $i -lt $end; $i++) {
            if ($lines[$i].Trim().Length -gt 0 -and $lines[$i] -match '^(\s+)\S') {
                $indent = $Matches[1].Length
                break
            }
        }

        $keyPattern = '^' + (' ' * $indent) + [regex]::Escape($Key) + ':\s*(.*)$'
        $found = -1
        for ($i = $settingsIndex + 1; $i -lt $end; $i++) {
            if ($lines[$i] -match $keyPattern) {
                $found = $i
                break
            }
        }

        $desired = (' ' * $indent) + "${Key}: ${Value}"
        if ($found -ge 0) {
            $lines[$found] = $desired
        }
        else {
            $lines.Insert($settingsIndex + 1, $desired)
        }
    }

    $newText = ($lines -join "`n") + "`n"
    if ([System.IO.File]::ReadAllText($Path) -ceq $newText) {
        return $false
    }
    Write-Utf8NoBom -Path $Path -Content $newText
    return $true
}

# Ensures login-ratelimit = 0 under [advanced] in an existing velocity.toml.
# Velocity's per-IP limit (default 3000 ms) rejects bots/players that connect
# from the same laptop IP during the demo and benchmark.
function Set-TomlLoginRatelimit {
    param([Parameter(Mandatory)][string]$Path)
    if (-not (Test-Path -LiteralPath $Path)) {
        return $false
    }
    $lines = New-Object System.Collections.Generic.List[string]
    foreach ($line in [System.IO.File]::ReadAllLines($Path)) {
        $lines.Add($line) | Out-Null
    }

    $changed = $false
    $found = $false
    for ($i = 0; $i -lt $lines.Count; $i++) {
        if ($lines[$i] -match '^\s*login-ratelimit\s*=') {
            $desired = 'login-ratelimit = 0'
            if ($lines[$i] -cne $desired) {
                $lines[$i] = $desired
                $changed = $true
            }
            $found = $true
            break
        }
    }
    if (-not $found) {
        for ($i = 0; $i -lt $lines.Count; $i++) {
            if ($lines[$i] -match '^\[advanced\]\s*$') {
                $lines.Insert($i + 1, 'login-ratelimit = 0') | Out-Null
                $changed = $true
                break
            }
        }
    }

    if (-not $changed) {
        return $false
    }
    Write-Utf8NoBom -Path $Path -Content (($lines -join "`n") + "`n")
    return $true
}

$root = Get-ChunkShiftRoot
$runtime = Get-ChunkShiftRuntime
$secretsDir = Join-Path $runtime 'secrets'
$downloadsDir = Join-Path $runtime 'downloads'

$PAPER_URL = 'https://fill-data.papermc.io/v1/objects/5ffef465eeeb5f2a3c23a24419d97c51afd7dbb4923ff42df9a3f58bba1ccfba/paper-1.21.11-132.jar'
$PAPER_SHA = '5ffef465eeeb5f2a3c23a24419d97c51afd7dbb4923ff42df9a3f58bba1ccfba'
$VELOCITY_URL = 'https://fill-data.papermc.io/v1/objects/b4e3164df5377346854dc6cb9e6a78022b1946ff69e89676313f5f6f1c6f0fb3/velocity-3.5.1-615.jar'
$VELOCITY_SHA = 'b4e3164df5377346854dc6cb9e6a78022b1946ff69e89676313f5f6f1c6f0fb3'

if (-not $WorkerBHost -and $env:WORKER_B_HOST) {
    $WorkerBHost = $env:WORKER_B_HOST
}
if (-not $WorkerBHost) {
    $WorkerBHost = '127.0.0.1'
}
$WorkerBHost = $WorkerBHost.Trim()
if ($WorkerBHost -notmatch '^[A-Za-z0-9]([A-Za-z0-9.-]*[A-Za-z0-9])?$') {
    throw "Invalid -WorkerBHost '$WorkerBHost'. Use a hostname or IPv4 address without a scheme, path or port."
}

if (-not $WorkerToken -and $env:CHUNKSHIFT_WORKER_TOKEN) {
    $WorkerToken = $env:CHUNKSHIFT_WORKER_TOKEN
}
if (-not $ForwardingSecret -and $env:CHUNKSHIFT_FORWARDING_SECRET) {
    $ForwardingSecret = $env:CHUNKSHIFT_FORWARDING_SECRET
}

Write-Host ""
Write-Host "ChunkShift bootstrap (Windows)" -ForegroundColor White
Write-Host "repo:        $root"
Write-Host "worker-b:    ${WorkerBHost}:25567 (status 8082)"
Write-Host "pinned:      Paper 1.21.11 build 132 / Velocity 3.5.1 build 615 / Java 21"

# ---------------------------------------------------------------------------
# 1. Java
# ---------------------------------------------------------------------------
Write-Step 'Checking Java 21'
$java = Require-ChunkShiftJava -PreferredHome $JavaHome
Write-Ok "using Java $($java.Version) at $($java.Exe)"
Write-Utf8NoBom -Path (Join-Path $runtime 'java-home.txt') -Content $java.Home

# ---------------------------------------------------------------------------
# 2. Directories
# ---------------------------------------------------------------------------
foreach ($dir in @(
        $runtime,
        $secretsDir,
        $downloadsDir,
        (Join-Path $runtime 'proxy'),
        (Join-Path $runtime 'proxy\plugins\chunkshift'),
        (Join-Path $runtime 'worker-a'),
        (Join-Path $runtime 'worker-a\plugins\ChunkShiftWorker'),
        (Join-Path $runtime 'worker-a\config'),
        (Join-Path $runtime 'worker-b'),
        (Join-Path $runtime 'worker-b\plugins\ChunkShiftWorker'),
        (Join-Path $runtime 'worker-b\config')
    )) {
    [System.IO.Directory]::CreateDirectory($dir) | Out-Null
}

# ---------------------------------------------------------------------------
# 3. Secrets
# ---------------------------------------------------------------------------
Write-Step 'Secrets (existing files are preserved unless -RotateSecrets)'

function Resolve-SecretFile {
    param(
        [Parameter(Mandatory)][string]$Path,
        [Parameter(Mandatory)][int]$Bytes,
        [string]$Provided = '',
        [Parameter(Mandatory)][string]$Label,
        [Parameter(Mandatory)][string]$Hint
    )
    $existing = Read-SecretFile -Path $Path
    if ($existing -and -not $RotateSecrets) {
        if ($existing.Length -lt 32) {
            throw "Existing $Label in $Path is shorter than 32 characters. Rerun with -RotateSecrets to replace it (then update the other machine)."
        }
        if ($Provided -and $Provided.Trim() -ne $existing) {
            Write-Warn "Provided $Label differs from $Path; keeping the existing file. Use -RotateSecrets to replace it."
        }
        Write-Info "$Label existing: $Path ($(Get-SecretFingerprint $existing))"
        return $existing
    }
    if ($Provided) {
        $value = $Provided.Trim()
    }
    else {
        $value = New-HexSecret -Bytes $Bytes
    }
    if ($value.Length -lt 32) {
        throw "$Label must be at least 32 characters (got $($value.Length))."
    }
    Write-Utf8NoBom -Path $Path -Content $value
    Write-Ok "$Label generated: $Path ($(Get-SecretFingerprint $value))"
    Write-Info $Hint
    return $value
}

$workerTokenPath = Join-Path $secretsDir 'worker-token.txt'
$adminTokenPath = Join-Path $secretsDir 'admin-token.txt'
$forwardingSecretPath = Join-Path $runtime 'proxy\forwarding.secret'

$workerTokenValue = Resolve-SecretFile -Path $workerTokenPath -Bytes 32 -Provided $WorkerToken `
    -Label 'worker token' `
    -Hint 'Copy this file to the Pi before bootstrapping it, or both sides will use different tokens.'
$adminTokenValue = Resolve-SecretFile -Path $adminTokenPath -Bytes 32 `
    -Label 'admin token' `
    -Hint 'Only the proxy uses the admin token. Keep it on the laptop.'
$forwardingSecretValue = Resolve-SecretFile -Path $forwardingSecretPath -Bytes 32 -Provided $ForwardingSecret `
    -Label 'Velocity forwarding secret' `
    -Hint 'Copy this file to the Pi before bootstrapping it; Paper workers must use the same secret as Velocity.'

Write-Host ""
Write-Host "  worker token fingerprint:     $(Get-SecretFingerprint $workerTokenValue)" -ForegroundColor DarkCyan
Write-Host "  admin token fingerprint:      $(Get-SecretFingerprint $adminTokenValue)" -ForegroundColor DarkCyan
Write-Host "  forwarding secret fingerprint: $(Get-SecretFingerprint $forwardingSecretValue)" -ForegroundColor DarkCyan
Write-Host "  (full secrets live in runtime/secrets and runtime/proxy; they are never printed)"

# ---------------------------------------------------------------------------
# 4. Env files (derived; regenerated when values change)
# ---------------------------------------------------------------------------
Write-Step 'Environment files'
$proxyEnv = @"
# Generated by scripts/bootstrap.ps1. Do not commit. Source this before starting.
CHUNKSHIFT_WORKER_TOKEN=$workerTokenValue
CHUNKSHIFT_ADMIN_TOKEN=$adminTokenValue
CHUNKSHIFT_ADMIN_URL=http://127.0.0.1:8080
CHUNKSHIFT_PROXY_BIND=0.0.0.0:25565
"@
Write-GeneratedFile -Path (Join-Path $runtime 'proxy.env') -Content ($proxyEnv + "`n") -Derived | Out-Null

foreach ($side in @(
        @{ Name = 'worker-a'; Id = 'worker-a' },
        @{ Name = 'worker-b'; Id = 'worker-b' }
    )) {
    $workerEnv = @"
# Generated by scripts/bootstrap.ps1. Do not commit.
CHUNKSHIFT_WORKER_TOKEN=$workerTokenValue
CHUNKSHIFT_WORKER_ID=$($side.Id)
CHUNKSHIFT_WORKER_STATUS_URL=http://127.0.0.1:$(if ($side.Id -eq 'worker-a') { '8081' } else { '8082' })/status
"@
    Write-GeneratedFile -Path (Join-Path $runtime "$($side.Name).env") -Content ($workerEnv + "`n") -Derived | Out-Null
}

# ---------------------------------------------------------------------------
# 5. Server jars
# ---------------------------------------------------------------------------
function Get-FileSha256 {
    param([Parameter(Mandatory)][string]$Path)
    if (-not (Test-Path -LiteralPath $Path)) {
        return $null
    }
    return (Get-FileHash -LiteralPath $Path -Algorithm SHA256).Hash.ToLowerInvariant()
}

function Test-ArtifactHash {
    param([string]$Path, [string]$Sha256)
    $hash = Get-FileSha256 -Path $Path
    if (-not $hash) { return $false }
    return ($hash -eq $Sha256.ToLowerInvariant())
}

function Invoke-Download {
    param(
        [Parameter(Mandatory)][string]$Url,
        [Parameter(Mandatory)][string]$Destination
    )
    $temp = "$Destination.download"
    if (Test-Path -LiteralPath $temp) {
        Remove-Item -LiteralPath $temp -Force -ErrorAction SilentlyContinue
    }
    $curl = Get-Command curl.exe -ErrorAction SilentlyContinue
    if ($curl -and $curl.Source) {
        Write-Info "GET $Url"
        $curlArgs = @('-fL', '--retry', '3', '--connect-timeout', '20', '--progress-bar',
            '-o', ('"' + $temp + '"'), ('"' + $Url + '"'))
        $process = Start-Process -FilePath $curl.Source -ArgumentList $curlArgs `
            -NoNewWindow -PassThru -Wait
        if ($process.ExitCode -ne 0) {
            Remove-Item -LiteralPath $temp -Force -ErrorAction SilentlyContinue
            throw "curl failed with exit code $($process.ExitCode) for $Url"
        }
    }
    else {
        Write-Info "GET $Url (Invoke-WebRequest fallback)"
        Invoke-WebRequest -Uri $Url -OutFile $temp -UseBasicParsing
    }
    return $temp
}

function Ensure-Artifact {
    param(
        [Parameter(Mandatory)][string]$Name,
        [Parameter(Mandatory)][string]$Url,
        [Parameter(Mandatory)][string]$Sha256,
        [Parameter(Mandatory)][string]$CachePath,
        [Parameter(Mandatory)][string[]]$Destinations
    )
    $cacheOk = Test-ArtifactHash -Path $CachePath -Sha256 $Sha256

    if (-not $ConfigOnly) {
        if ($Force -or -not $cacheOk) {
            if ($SkipDownload) {
                if (-not $cacheOk) {
                    $allDestOk = $true
                    foreach ($dest in $Destinations) {
                        if (-not (Test-ArtifactHash -Path $dest -Sha256 $Sha256)) { $allDestOk = $false }
                    }
                    if (-not $allDestOk) {
                        throw "$Name is missing and -SkipDownload was specified. Remove -SkipDownload to fetch it."
                    }
                    Write-Warn "-SkipDownload: using existing copies of $Name"
                    return
                }
            }
            else {
                $temp = Invoke-Download -Url $Url -Destination $CachePath
                $actual = Get-FileSha256 -Path $temp
                if ($actual -ne $Sha256.ToLowerInvariant()) {
                    Remove-Item -LiteralPath $temp -Force -ErrorAction SilentlyContinue
                    throw "$Name SHA256 mismatch. expected $Sha256 got $actual"
                }
                Move-Item -LiteralPath $temp -Destination $CachePath -Force
                Write-Ok "$Name downloaded and verified"
            }
        }
        else {
            Write-Ok "$Name cached and verified"
        }

        foreach ($dest in $Destinations) {
            if ($Force -or -not (Test-ArtifactHash -Path $dest -Sha256 $Sha256)) {
                [System.IO.Directory]::CreateDirectory((Split-Path -Parent $dest)) | Out-Null
                Copy-Item -LiteralPath $CachePath -Destination $dest -Force
                Write-Ok "installed $dest"
            }
            else {
                Write-Info "verified  $dest"
            }
        }
    }
    elseif ($ConfigOnly) {
        Write-Info "config-only: skipping $Name"
    }
}

Write-Step 'Paper + Velocity jars (SHA256 verified)'
$paperCache = Join-Path $downloadsDir 'paper-1.21.11-132.jar'
$velocityCache = Join-Path $downloadsDir 'velocity-3.5.1-615.jar'

Ensure-Artifact -Name 'Paper 1.21.11 build 132' -Url $PAPER_URL -Sha256 $PAPER_SHA `
    -CachePath $paperCache `
    -Destinations @(
        (Join-Path $runtime 'worker-a\paper.jar'),
        (Join-Path $runtime 'worker-b\paper.jar')
    )
Ensure-Artifact -Name 'Velocity 3.5.1 build 615' -Url $VELOCITY_URL -Sha256 $VELOCITY_SHA `
    -CachePath $velocityCache `
    -Destinations @(
        (Join-Path $runtime 'proxy\velocity.jar')
    )

# ---------------------------------------------------------------------------
# 6. Build plugins and install jars
# ---------------------------------------------------------------------------
Write-Step 'Plugin jars'
$distDir = Join-Path $root 'dist'
$proxyDist = Join-Path $distDir 'chunkshift-proxy.jar'
$workerDist = Join-Path $distDir 'chunkshift-worker.jar'
$proxyBuildJar = Join-Path $root 'proxy-plugin\build\libs\chunkshift-proxy.jar'
$workerBuildJar = Join-Path $root 'worker-plugin\build\libs\chunkshift-worker.jar'

$proxyArtifact = $null
$workerArtifact = $null

if ($ConfigOnly) {
    Write-Info 'config-only: skipping Gradle build and plugin copy'
}
else {
    $needBuild = $Force -or (-not (Test-Path -LiteralPath $proxyDist)) -or (-not (Test-Path -LiteralPath $workerDist))

    if ($SkipBuild) {
        Write-Info '-SkipBuild: not invoking Gradle'
    }
    elseif ($needBuild) {
        if (-not (Test-Path -LiteralPath (Join-Path $root 'worker-plugin'))) {
            throw "worker-plugin/ does not exist yet, so the worker plugin cannot be built. Rerun later, or use -ConfigOnly to generate configs only."
        }
        if (-not (Test-Path -LiteralPath (Join-Path $root 'gradlew.bat'))) {
            throw "gradlew.bat not found in $root"
        }
        $env:JAVA_HOME = $java.Home
        $env:PATH = "$(Join-Path $java.Home 'bin');$env:PATH"
        Write-Info 'running gradlew.bat shadowJar --console=plain'
        Push-Location $root
        try {
            & (Join-Path $root 'gradlew.bat') 'shadowJar' '--console=plain'
            $buildExit = $LASTEXITCODE
        }
        finally {
            Pop-Location
        }
        if ($buildExit -ne 0) {
            throw "Gradle shadowJar failed with exit code $buildExit. Fix the build before bootstrapping."
        }
        if (-not (Test-Path -LiteralPath $proxyBuildJar)) {
            throw "Build succeeded but $proxyBuildJar is missing."
        }
        if (-not (Test-Path -LiteralPath $workerBuildJar)) {
            throw "Build succeeded but $workerBuildJar is missing."
        }
        [System.IO.Directory]::CreateDirectory($distDir) | Out-Null
        Copy-Item -LiteralPath $proxyBuildJar -Destination $proxyDist -Force
        Copy-Item -LiteralPath $workerBuildJar -Destination $workerDist -Force
        Write-Ok "dist jars refreshed in $distDir"
    }
    else {
        Write-Info 'dist jars already present (use -Force to rebuild)'
    }

    if (Test-Path -LiteralPath $proxyDist) {
        $proxyArtifact = $proxyDist
    }
    elseif (Test-Path -LiteralPath $proxyBuildJar) {
        $proxyArtifact = $proxyBuildJar
    }
    else {
        throw "No proxy plugin jar found. Build with gradlew.bat shadowJar (or drop -SkipBuild)."
    }

    if (Test-Path -LiteralPath $workerDist) {
        $workerArtifact = $workerDist
    }
    elseif (Test-Path -LiteralPath $workerBuildJar) {
        $workerArtifact = $workerBuildJar
    }
    else {
        throw "No worker plugin jar found. Build with gradlew.bat shadowJar (or drop -SkipBuild)."
    }

    function Install-PluginJar {
        param([string]$Source, [string]$DestinationDir, [string]$Pattern)
        [System.IO.Directory]::CreateDirectory($DestinationDir) | Out-Null
        Get-ChildItem -LiteralPath $DestinationDir -Filter $Pattern -File -ErrorAction SilentlyContinue |
            Remove-Item -Force -ErrorAction SilentlyContinue
        $target = Join-Path $DestinationDir (Split-Path $Source -Leaf)
        Copy-Item -LiteralPath $Source -Destination $target -Force
        Write-Ok "installed $target"
    }

    Install-PluginJar -Source $proxyArtifact -DestinationDir (Join-Path $runtime 'proxy\plugins') -Pattern 'chunkshift-proxy*.jar'
    Install-PluginJar -Source $workerArtifact -DestinationDir (Join-Path $runtime 'worker-a\plugins') -Pattern 'chunkshift-worker*.jar'
    Install-PluginJar -Source $workerArtifact -DestinationDir (Join-Path $runtime 'worker-b\plugins') -Pattern 'chunkshift-worker*.jar'
}

# ---------------------------------------------------------------------------
# 7. Velocity
# ---------------------------------------------------------------------------
Write-Step 'Proxy configuration (Velocity + ChunkShift plugin)'

$velocityTemplate = @'
# ChunkShift Velocity configuration.
# Generated by scripts/bootstrap.ps1. Re-run with -Force to regenerate.
#
# Demo defaults use online-mode = false (offline LAN). To require Mojang
# authentication, set online-mode = true here AND set proxies.velocity.online-mode
# to true in every worker's config/paper-global.yml, then restart everything.

config-version = "2.8"
bind = "0.0.0.0:25565"
motd = "<aqua>ChunkShift</aqua> <gray>Dungeon Network</gray>"
show-max-players = 100

online-mode = false
force-key-authentication = false
prevent-client-proxy-connections = false
player-info-forwarding-mode = "modern"
forwarding-secret-file = "forwarding.secret"
announce-forge = false
kick-existing-players = false
ping-passthrough = "DISABLED"
enable-player-address-logging = true

[servers]
# Worker Paper servers. worker-b is the Raspberry Pi in the two-machine setup;
# in the single-machine demo it runs locally on 127.0.0.1.
worker-a = "127.0.0.1:25566"
worker-b = "__WORKER_B_HOST__:25567"
# ChunkShift handles initial placement, so Velocity must not pick a default.
try = []

[forced-hosts]

[advanced]
compression-threshold = 256
compression-level = -1
# LAN demo / benchmark: several bots or players connect from the same laptop
# IP, so Velocity's per-IP login rate limit must be off. Raise this (for
# example 3000) again before exposing the proxy to the public internet.
login-ratelimit = 0
connection-timeout = 5000
read-timeout = 30000
haproxy-protocol = false
tcp-fast-open = false
bungee-plugin-message-channel = true
show-ping-requests = false
failover-on-unexpected-server-disconnect = true
announce-proxy-commands = true
log-command-executions = false
log-player-connections = true
accepts-transfers = false

[query]
enabled = false
port = 25565
map = "ChunkShift"
show-plugins = false
'@
$velocityToml = $velocityTemplate.Replace('__WORKER_B_HOST__', $WorkerBHost)
$velocityPath = Join-Path $runtime 'proxy\velocity.toml'
Write-GeneratedFile -Path $velocityPath -Content ($velocityToml + "`n") -Force:$ForceConfigs | Out-Null
if (Set-TomlLoginRatelimit -Path $velocityPath) {
    Write-Ok "merged login-ratelimit = 0 into $velocityPath"
}

$proxyConfigTemplate = @'
# ChunkShift proxy plugin configuration.
# Generated by scripts/bootstrap.ps1. Secrets are resolved from environment
# variables by the plugin: start the proxy through scripts/start-proxy.ps1,
# which loads runtime/proxy.env.

mode: adaptive

# Telemetry / scheduler
pollIntervalMs: 1000
staleAfterMs: 4000
httpTimeoutMs: 750
minWindowTicks: 20
maxMspt: 45.0
utilizationWeight: 0.65
msptWeight: 0.35
pinnedAWorkerId: worker-a
pinnedBWorkerId: worker-b
reservationTtlMs: 15000
transferConfirmTimeoutMs: 12000
retryAlternativeOnFailedConnect: true

# Worker status endpoints. Tokens are never written here.
workers:
  worker-a:
    server: worker-a
    adminUrl: http://127.0.0.1:8081
    token: ${CHUNKSHIFT_WORKER_TOKEN}
  worker-b:
    server: worker-b
    adminUrl: http://__WORKER_B_HOST__:8082
    token: ${CHUNKSHIFT_WORKER_TOKEN}

admin:
  bind: 0.0.0.0
  port: 8080
  token: ${CHUNKSHIFT_ADMIN_TOKEN}
  dashboard: true
  publicStatus: true

decisionLog: decisions.jsonl
exportDir: exports
'@
$proxyConfig = $proxyConfigTemplate.Replace('__WORKER_B_HOST__', $WorkerBHost)
Write-GeneratedFile -Path (Join-Path $runtime 'proxy\plugins\chunkshift\config.yml') -Content ($proxyConfig + "`n") -Force:$ForceConfigs | Out-Null

# ---------------------------------------------------------------------------
# 8. Paper worker configs
# ---------------------------------------------------------------------------
Write-Step 'Worker A + B configuration (Paper)'

$paperGlobalTemplate = @'
# Generated by scripts/bootstrap.ps1.
# Paper fills in the remaining defaults on first start. Keep this secret in
# sync with runtime/proxy/forwarding.secret (Velocity's secret file).
proxies:
  velocity:
    enabled: true
    online-mode: false
    secret: "__FORWARDING_SECRET__"
'@
$paperGlobal = $paperGlobalTemplate.Replace('__FORWARDING_SECRET__', $forwardingSecretValue)

$spigotYml = @'
# Generated by scripts/bootstrap.ps1.
# Velocity modern forwarding is used, so legacy BungeeCord forwarding must be off.
#
# connection-throttle used to live here. Paper 1.21.11 reads the effective
# value from bukkit.yml (settings.connection-throttle) and also auto-disables
# it when Velocity forwarding is enabled. This copy is defense-in-depth for
# older Paper builds and for operators who look here first.
settings:
  bungeecord: false
  connection-throttle: -1
'@

$bukkitYml = @'
# Generated by scripts/bootstrap.ps1.
# Paper 1.21.11 reads the login throttle from bukkit.yml and also auto-disables
# it when Velocity forwarding is enabled. All players reach Paper through
# Velocity, so they share the proxy IP; -1 is explicit defense-in-depth against
# the "You are logging in too fast" kick for the LAN demo and benchmark.
settings:
  connection-throttle: -1
'@

$workerConfigTemplate = @'
# ChunkShift worker plugin configuration.
# Generated by scripts/bootstrap.ps1.
#
# The worker's HTTP status endpoint is read by the proxy with the header
# X-ChunkShift-Token. Keep the token identical on both machines.

workerId: __WORKER_ID__
label: "__WORKER_LABEL__"
machine: "__MACHINE__"
serverName: __SERVER_NAME__
platform: minecraft-paper
capacity: __CAPACITY__

http:
  # Bind all interfaces so the laptop proxy can reach the Pi over the LAN or
  # Tailscale. Protect this port with a firewall; it is not internet-facing.
  bind: 0.0.0.0
  port: __HTTP_PORT__
  token: "__WORKER_TOKEN__"

telemetry:
  # Rolling median/p95 window. Minimum effective value is 20 ticks.
  windowTicks: 100

mirror:
  # Every worker keeps a full SQLite copy of proxy decisions. If the leader
  # laptop dies, a new proxy can recover the history from any worker.
  enabled: true
  path: chunkshift-state.db

arena:
  # Dedicated world owned by this worker. Never point this at a shared world.
  world: chunkshift_arena
  centerX: 0
  centerY: 70
  centerZ: 0
  gamemode: survival

load:
  # The arena is disposable; the proxy/operator chooses a bounded count.
  maxMobs: 5000
  defaultMobs: 600
  defaultSeconds: 60
'@

$workerBIsLocal = @('127.0.0.1', 'localhost', '::1') -contains $WorkerBHost
$workerBLabel = if ($workerBIsLocal) { 'Worker B (local sandbox)' } else { 'Worker B (Raspberry Pi 5)' }
$workerBMachine = if ($workerBIsLocal) { 'local-worker-b' } else { 'raspberry-pi-5-8gb' }

$workerSpecs = @(
    [pscustomobject]@{
        Key      = 'a'
        Name     = 'worker-a'
        Id       = 'worker-a'
        Label    = 'Worker A (laptop)'
        Machine  = 'laptop-nucbox-k10'
        Capacity = 4
        HttpPort = 8081
        PaperPort = 25566
        Motd     = 'ChunkShift Worker A'
    },
    [pscustomobject]@{
        Key      = 'b'
        Name     = 'worker-b'
        Id       = 'worker-b'
        Label    = $workerBLabel
        Machine  = $workerBMachine
        Capacity = 3
        HttpPort = 8082
        PaperPort = 25567
        Motd     = 'ChunkShift Worker B'
    }
)

foreach ($spec in $workerSpecs) {
    $writerDir = Join-Path $runtime $spec.Name

    $eulaPath = Join-Path $writerDir 'eula.txt'
    $eula = @"
# Generated by scripts/bootstrap.ps1.
# eula=true means the server operator accepts the Minecraft EULA:
# https://aka.ms/MinecraftEULA
eula=true
"@
    $eulaWritten = Write-GeneratedFile -Path $eulaPath -Content ($eula + "`n") -Force:$ForceConfigs
    if ($eulaWritten) {
        Write-Warn "EULA notice: eula=true in $eulaPath means you accept https://aka.ms/MinecraftEULA"
    }

    $serverProperties = @"
# Minecraft server properties for $($spec.Name).
# Generated by scripts/bootstrap.ps1.
server-ip=0.0.0.0
server-port=$($spec.PaperPort)
motd=$($spec.Motd)
max-players=$($spec.Capacity + 2)
online-mode=false
enforce-secure-profile=false
allow-nether=false
generate-structures=false
spawn-protection=0
view-distance=6
simulation-distance=4
difficulty=normal
gamemode=survival
enable-rcon=false
enable-query=false
enable-status=true
network-compression-threshold=256
sync-chunk-writes=false
level-name=world
white-list=false
"@
    Write-GeneratedFile -Path (Join-Path $writerDir 'server.properties') -Content ($serverProperties + "`n") -Force:$ForceConfigs | Out-Null

    Write-GeneratedFile -Path (Join-Path $writerDir 'config\paper-global.yml') -Content ($paperGlobal + "`n") -Force:$ForceConfigs | Out-Null
    Write-GeneratedFile -Path (Join-Path $writerDir 'spigot.yml') -Content ($spigotYml + "`n") -Force:$ForceConfigs | Out-Null
    Write-GeneratedFile -Path (Join-Path $writerDir 'bukkit.yml') -Content ($bukkitYml + "`n") -Force:$ForceConfigs | Out-Null

    $spigotPath = Join-Path $writerDir 'spigot.yml'
    $bukkitPath = Join-Path $writerDir 'bukkit.yml'
    if (Set-YamlSettingsValue -Path $spigotPath -Key 'bungeecord' -Value 'false') {
        Write-Ok "merged settings.bungeecord = false into $spigotPath"
    }
    if (Set-YamlSettingsValue -Path $spigotPath -Key 'connection-throttle' -Value '-1') {
        Write-Ok "merged settings.connection-throttle = -1 into $spigotPath (legacy key)"
    }
    if (Set-YamlSettingsValue -Path $bukkitPath -Key 'connection-throttle' -Value '-1') {
        Write-Ok "merged settings.connection-throttle = -1 into $bukkitPath (effective Paper 1.21.11 key)"
    }

    $workerConfig = $workerConfigTemplate
    $workerConfig = $workerConfig.Replace('__WORKER_ID__', $spec.Id)
    $workerConfig = $workerConfig.Replace('__WORKER_LABEL__', $spec.Label)
    $workerConfig = $workerConfig.Replace('__MACHINE__', $spec.Machine)
    $workerConfig = $workerConfig.Replace('__SERVER_NAME__', $spec.Id)
    $workerConfig = $workerConfig.Replace('__CAPACITY__', [string]$spec.Capacity)
    $workerConfig = $workerConfig.Replace('__HTTP_PORT__', [string]$spec.HttpPort)
    $workerConfig = $workerConfig.Replace('__WORKER_TOKEN__', $workerTokenValue)
    Write-GeneratedFile -Path (Join-Path $writerDir 'plugins\ChunkShiftWorker\config.yml') -Content ($workerConfig + "`n") -Force:$ForceConfigs | Out-Null
}

# ---------------------------------------------------------------------------
# 9. Summary
# ---------------------------------------------------------------------------
Write-Step 'Done'
Write-Host "  Player address:   <this-laptop-LAN-IP>:25565  (or Tailscale IP:25565)"
Write-Host "  Proxy admin API:  http://127.0.0.1:8080/api/status"
Write-Host "  Worker A status:  http://127.0.0.1:8081/status"
Write-Host "  Worker B status:  http://${WorkerBHost}:8082/status"
Write-Host ""
Write-Host "  Secrets (never commit/copy into docs):" -ForegroundColor DarkCyan
Write-Host "    $workerTokenPath"
Write-Host "    $adminTokenPath"
Write-Host "    $forwardingSecretPath"
Write-Host ""
Write-Host "  Next (single machine):" -ForegroundColor White
Write-Host "    powershell -ExecutionPolicy Bypass -File scripts\run-local.ps1"
Write-Host "  Next (two machines):" -ForegroundColor White
Write-Host "    1. copy runtime\secrets\worker-token.txt and runtime\proxy\forwarding.secret to the Pi"
Write-Host "    2. on the Pi: ./scripts/bootstrap.sh   then   ./scripts/start-worker.sh b"
Write-Host "    3. on the laptop: powershell -ExecutionPolicy Bypass -File scripts\start-worker.ps1 -Worker a"
Write-Host "                      powershell -ExecutionPolicy Bypass -File scripts\start-proxy.ps1"
Write-Host ""
Write-Host "  online-mode is false for the LAN demo. See docs/TWO-MACHINE.md to enable Mojang auth."
