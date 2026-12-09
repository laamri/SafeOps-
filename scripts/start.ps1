<#
.SYNOPSIS
  Starts the whole Tiko stack with one command (Windows PowerShell 5.1 or PowerShell 7).

.DESCRIPTION
  1. Creates .env from .env.example when it does not exist, or completes it: a missing key is
     added, and a value still equal to a "replace-with-..." placeholder gets a random secret.
     A value you have set is NEVER changed. No secret is printed.
  2. Builds and starts every container (docker compose up -d --build --wait).

  The system starts EMPTY: no organization, no user, no ticket. Create the first organization
  at http://localhost:<FRONTEND_PORT>/signup.

.PARAMETER Fresh
  Deletes this stack's containers AND data volumes first (database, Keycloak). Asks no question.

.EXAMPLE
  powershell -ExecutionPolicy Bypass -File scripts\start.ps1
#>
param([switch]$Fresh)

$ErrorActionPreference = 'Stop'
$root = Split-Path -Parent $PSScriptRoot
Set-Location $root

function New-Secret([int]$length = 40) {
  $alphabet = [char[]]'ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789'
  $bytes = New-Object byte[] $length
  [System.Security.Cryptography.RandomNumberGenerator]::Create().GetBytes($bytes)
  -join ($bytes | ForEach-Object { $alphabet[$_ % $alphabet.Length] })
}

$envFile = Join-Path $root '.env'
$lines = New-Object System.Collections.Generic.List[string]
if (Test-Path $envFile) { [System.IO.File]::ReadAllLines($envFile) | ForEach-Object { $lines.Add($_) } }

$index = @{}
for ($i = 0; $i -lt $lines.Count; $i++) {
  if ($lines[$i] -match '^\s*([A-Z0-9_]+)=(.*)$') { $index[$Matches[1]] = $i }
}

$added = 0; $generated = 0
foreach ($line in [System.IO.File]::ReadAllLines((Join-Path $root '.env.example'))) {
  if ($line -notmatch '^([A-Z0-9_]+)=(.*)$') { continue }
  $key = $Matches[1]; $example = $Matches[2]
  $placeholder = $example -like 'replace-with-*'
  if (-not $index.ContainsKey($key)) {
    $value = if ($placeholder) { $generated++; New-Secret } else { $example }
    $lines.Add("$key=$value"); $index[$key] = $lines.Count - 1; $added++
  } elseif ($placeholder) {
    $current = ($lines[$index[$key]] -split '=', 2)[1]
    if ($current -like 'replace-with-*') { $lines[$index[$key]] = "$key=$(New-Secret)"; $generated++ }
  }
}
# UTF-8 without BOM: docker compose would read a BOM as part of the first key
[System.IO.File]::WriteAllLines($envFile, $lines, (New-Object System.Text.UTF8Encoding $false))
Write-Host ".env ready ($added key(s) added, $generated secret(s) generated; existing values kept, nothing printed)."

if ($Fresh) {
  Write-Host 'Deleting this stack''s containers and data volumes (-Fresh)...'
  docker compose down -v --remove-orphans
  if ($LASTEXITCODE -ne 0) { throw 'docker compose down failed' }
}

docker compose up -d --build --wait
if ($LASTEXITCODE -ne 0) { throw 'docker compose up failed: see "docker compose ps" and "docker compose logs <service>"' }

$values = @{}
foreach ($l in $lines) { if ($l -match '^([A-Z0-9_]+)=(.*)$') { $values[$Matches[1]] = $Matches[2] } }
# a port set in the shell wins over .env, as it does for docker compose
$port = { param($name, $fallback)
  $fromShell = [Environment]::GetEnvironmentVariable($name)
  if ($fromShell) { $fromShell } elseif ($values[$name]) { $values[$name] } else { $fallback } }
Write-Host ''
Write-Host "Tiko is up."
Write-Host "  Web app        http://localhost:$(& $port 'FRONTEND_PORT' 3000)        (start with /signup)"
Write-Host "  API gateway    http://localhost:$(& $port 'GATEWAY_PORT' 8888)"
Write-Host "  Keycloak       http://localhost:$(& $port 'KEYCLOAK_PORT' 8080)        (admin user: KC_ADMIN in .env)"
Write-Host "  Smoke test     bash scripts/smoke.sh"
