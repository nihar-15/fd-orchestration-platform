<#
.SYNOPSIS
    Stops whatever .\scripts\start-all.ps1 started.
#>
[CmdletBinding()]
param()

$ErrorActionPreference = 'Stop'

$repoRoot = Split-Path -Parent $PSScriptRoot
$logDir = Join-Path $repoRoot '.run'

foreach ($name in @('orchestrator', 'bank')) {
    $pidFile = Join-Path $logDir "$name.pid"

    if (Test-Path $pidFile) {
        $processId = [int](Get-Content $pidFile | Select-Object -First 1)
        $process = Get-Process -Id $processId -ErrorAction SilentlyContinue

        if ($process) {
            Write-Host "Stopping $name (pid $processId)"
            Stop-Process -Id $processId -Force
        }
        else {
            Write-Host "$name (pid $processId) was not running"
        }

        Remove-Item $pidFile -Force
    }
    else {
        Write-Host "No pid file for $name"
    }
}

Write-Host 'Done.'
