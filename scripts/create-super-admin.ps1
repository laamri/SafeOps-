<#
.SYNOPSIS
  Creates the FIRST SUPER_ADMIN of the platform, once. No default password.

.DESCRIPTION
  Asks for the e-mail and the password (the password is typed hidden), puts them in this
  process's environment only, and runs the one-time bootstrap in the organization-service image.
  Nothing is written to .env or to a file; the password goes to Keycloak only.
  The stack must be running (scripts\start.ps1).
#>
$ErrorActionPreference = 'Stop'
Set-Location (Split-Path -Parent $PSScriptRoot)

if (-not $env:SUPER_ADMIN_EMAIL) { $env:SUPER_ADMIN_EMAIL = Read-Host 'SUPER_ADMIN e-mail' }
if (-not $env:SUPER_ADMIN_NAME) { $env:SUPER_ADMIN_NAME = 'Super Admin' }
if (-not $env:SUPER_ADMIN_PASSWORD) {
  $secure = Read-Host 'SUPER_ADMIN password (12+ characters)' -AsSecureString
  $env:SUPER_ADMIN_PASSWORD = [Runtime.InteropServices.Marshal]::PtrToStringBSTR([Runtime.InteropServices.Marshal]::SecureStringToBSTR($secure))
}
try {
  docker compose run --rm --no-deps -e SUPER_ADMIN_EMAIL -e SUPER_ADMIN_PASSWORD -e SUPER_ADMIN_NAME `
    organization-service --platform.bootstrap.super-admin=true --spring.main.web-application-type=none --platform.billing.scheduler-enabled=false
  switch ($LASTEXITCODE) {
    0 { Write-Host 'SUPER_ADMIN created. Sign in at the web app with that e-mail.' }
    3 { Write-Host 'A SUPER_ADMIN already exists: nothing created.' }
    2 { Write-Host 'SUPER_ADMIN_EMAIL and SUPER_ADMIN_PASSWORD (12+ characters) are required.' }
    default { Write-Host "The bootstrap failed (exit $LASTEXITCODE): see the output above." }
  }
} finally {
  Remove-Item Env:SUPER_ADMIN_PASSWORD -ErrorAction SilentlyContinue
}
