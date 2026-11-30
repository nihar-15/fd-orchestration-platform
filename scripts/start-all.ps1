<#
.SYNOPSIS
    Starts the Fake Bank and the Deposit Service on Windows, then waits until
    both report healthy.

.EXAMPLE
    .\scripts\start-all.ps1
    .\scripts\start-all.ps1 -BankPort 18081 -AppPort 18080

.NOTES
    Stop them again with .\scripts\stop-all.ps1
#>
[CmdletBinding()]
param(
    [int] $BankPort = 8081,
    [int] $AppPort = 8080,
    [int] $StartupTimeoutSeconds = 120
)

$ErrorActionPreference = 'Stop'

$repoRoot = Split-Path -Parent $PSScriptRoot
Set-Location $repoRoot

$logDir = Join-Path $repoRoot '.run'
New-Item -ItemType Directory -Force -Path $logDir | Out-Null

# 127.0.0.1 rather than "localhost": where a local proxy owns the IPv4 loopback
# the two names do not necessarily reach the same process.
$bankHost = '127.0.0.1'

foreach ($pair in @(@{ Name = 'bank'; Port = $BankPort }, @{ Name = 'deposit service'; Port = $AppPort })) {
    $inUse = Get-NetTCPConnection -State Listen -LocalPort $pair.Port -ErrorAction SilentlyContinue
    if ($inUse) {
        Write-Warning "Port $($pair.Port) (needed for the $($pair.Name)) is already in use."
        Write-Warning "Override it, for example:  .\scripts\start-all.ps1 -BankPort 18081 -AppPort 18080"
    }
}

Write-Host '==> Building boot jars'
& .\gradlew.bat --quiet :fd-bank-simulator:bootJar :fd-orchestrator-service:bootJar
if ($LASTEXITCODE -ne 0) { throw 'Gradle build failed' }

# A full `gradle build` also emits a "-plain.jar" (the library jar, which the
# e2eTest source set depends on). It has no Main-Class, and it sorts BEFORE the
# executable jar, so it must be filtered out rather than picked by luck.
function Find-BootJar([string] $Module) {
    $jar = Get-ChildItem "$Module\build\libs\*.jar" -ErrorAction SilentlyContinue |
        Where-Object { $_.Name -notlike '*-plain.jar' } |
        Sort-Object Name | Select-Object -First 1
    if (-not $jar) { throw "Could not locate the executable jar for $Module. Try .\gradlew.bat clean bootJar" }
    return $jar.FullName
}

$bankJar = Find-BootJar 'fd-bank-simulator'
$appJar = Find-BootJar 'fd-orchestrator-service'

Write-Host "==> Starting Fake Bank on ${bankHost}:$BankPort"
$bank = Start-Process -FilePath 'java' -PassThru -NoNewWindow `
    -ArgumentList '-jar', $bankJar, "--server.port=$BankPort" `
    -RedirectStandardOutput (Join-Path $logDir 'bank.log') `
    -RedirectStandardError (Join-Path $logDir 'bank.err.log')
$bank.Id | Out-File -Encoding ascii (Join-Path $logDir 'bank.pid')

Write-Host "==> Starting Deposit Service on ${bankHost}:$AppPort"
$app = Start-Process -FilePath 'java' -PassThru -NoNewWindow `
    -ArgumentList '-jar', $appJar, "--server.port=$AppPort", "--fdplatform.bank.base-url=http://${bankHost}:$BankPort" `
    -RedirectStandardOutput (Join-Path $logDir 'orchestrator.log') `
    -RedirectStandardError (Join-Path $logDir 'orchestrator.err.log')
$app.Id | Out-File -Encoding ascii (Join-Path $logDir 'orchestrator.pid')

Write-Host "==> Waiting for both services to report healthy (timeout ${StartupTimeoutSeconds}s)"

function Test-Health([int] $Port) {
    try {
        $response = Invoke-WebRequest -Uri "http://${bankHost}:$Port/actuator/health" `
            -UseBasicParsing -TimeoutSec 3 -ErrorAction Stop
        return $response.StatusCode -eq 200
    }
    catch {
        return $false
    }
}

for ($i = 1; $i -le $StartupTimeoutSeconds; $i++) {
    if ((Test-Health $BankPort) -and (Test-Health $AppPort)) {
        Write-Host ''
        Write-Host "Both services are up after ${i}s."
        Write-Host "  Fake Bank       http://${bankHost}:$BankPort      (swagger: /swagger-ui.html)"
        Write-Host "  Deposit Service http://${bankHost}:$AppPort      (swagger: /swagger-ui.html)"
        Write-Host "  Logs            $logDir\"
        Write-Host ''
        Write-Host 'Try it:  .\scripts\smoke-test.ps1'
        exit 0
    }
    Start-Sleep -Seconds 1
}

Write-Error "Services did not become healthy in ${StartupTimeoutSeconds}s. Check $logDir\*.log"
exit 1
