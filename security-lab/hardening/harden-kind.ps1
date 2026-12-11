<#
.SYNOPSIS
Limited A5-4 hardening of kind-tiko-security-lab only. Default: read-only plan.
.EXAMPLE
.\security-lab\hardening\harden-kind.ps1
.EXAMPLE
.\security-lab\hardening\harden-kind.ps1 -Mode Apply
.EXAMPLE
.\security-lab\hardening\harden-kind.ps1 -Mode Rollback -BackupDirectory C:\Users\user\devsecops-private-backups\A5-4\run
.NOTES
Requires Docker, kubectl, Python 3 and PyYAML. Rollback never calls Kubernetes.
Backups are outside Git and Static Pods, protected by Windows user/SYSTEM ACLs.
#>
[CmdletBinding()]
param(
    [ValidateSet('Plan', 'Apply', 'Rollback')][string]$Mode = 'Plan',
    [string]$BackupDirectory
)
$ErrorActionPreference = 'Stop'
$helper = Join-Path $PSScriptRoot 'harden_kind.py'
$arguments = @($helper, $Mode.ToLowerInvariant())
if ($BackupDirectory) { $arguments += @('--backup-directory', $BackupDirectory) }
& python @arguments
if ($LASTEXITCODE -ne 0) { throw "A5-4 $Mode stopped. See the recorded evidence; no further node will be changed." }
