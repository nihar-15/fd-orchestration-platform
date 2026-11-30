<#
.SYNOPSIS
    Walks the eleven mandatory scenarios against a running pair of services.

.EXAMPLE
    .\scripts\smoke-test.ps1
    .\scripts\smoke-test.ps1 -AppPort 18080
#>
[CmdletBinding()]
param(
    [int] $AppPort = 8080,
    [string] $ClientId = 'retail-app'
)

$ErrorActionPreference = 'Continue'

$serviceHost = '127.0.0.1'
$base = "http://${serviceHost}:$AppPort"
$runId = [DateTimeOffset]::UtcNow.ToUnixTimeSeconds()

$script:pass = 0
$script:fail = 0

function Invoke-Deposit {
    param([string] $Key, [decimal] $Amount, [int] $Tenure = 12, [bool] $WithKey = $true)

    $headers = @{ 'X-Client-Id' = $ClientId }
    if ($WithKey) { $headers['Idempotency-Key'] = $Key }

    $body = @{
        customerRef   = 'CUST-1001'
        sourceAccount = '501234567890'
        amount        = $Amount
        tenureMonths  = $Tenure
    } | ConvertTo-Json

    try {
        $response = Invoke-WebRequest -Uri "$base/v1/deposits" -Method Post -Headers $headers `
            -ContentType 'application/json' -Body $body -UseBasicParsing -ErrorAction Stop
        return @{ Code = [int]$response.StatusCode; Body = $response.Content }
    }
    catch {
        $r = $_.Exception.Response
        if ($null -eq $r) { throw }
        $reader = New-Object System.IO.StreamReader($r.GetResponseStream())
        return @{ Code = [int]$r.StatusCode; Body = $reader.ReadToEnd() }
    }
}

function Invoke-Get {
    param([string] $Path)
    try {
        $response = Invoke-WebRequest -Uri "$base$Path" -UseBasicParsing -ErrorAction Stop
        return @{ Code = [int]$response.StatusCode; Body = $response.Content }
    }
    catch {
        $r = $_.Exception.Response
        if ($null -eq $r) { throw }
        $reader = New-Object System.IO.StreamReader($r.GetResponseStream())
        return @{ Code = [int]$r.StatusCode; Body = $reader.ReadToEnd() }
    }
}

function Assert-Code {
    param([string] $Description, [int] $Expected, [int] $Actual)
    if ($Expected -eq $Actual) {
        Write-Host "  PASS  $Description (HTTP $Actual)"
        $script:pass++
    }
    else {
        Write-Host "  FAIL  $Description (expected HTTP $Expected, got $Actual)"
        $script:fail++
    }
}

Write-Host "Deposit Service smoke test against $base"
Write-Host '========================================================'

Write-Host "`n[1] Normal success, amount 25000"
$r = Invoke-Deposit "smoke-$runId-success" 25000; Assert-Code 'created' 201 $r.Code; Write-Host $r.Body

Write-Host "`n[2] Same request again - must replay, not create a second deposit"
$r = Invoke-Deposit "smoke-$runId-success" 25000; Assert-Code 'replayed' 200 $r.Code; Write-Host $r.Body

Write-Host "`n[3] Business failure, amount 13"
$r = Invoke-Deposit "smoke-$runId-failed" 13; Assert-Code 'rejected by bank' 200 $r.Code; Write-Host $r.Body

Write-Host "`n[4] Amount 999 - bank sleeps 5s, read timeout is 2s"
$sw = [Diagnostics.Stopwatch]::StartNew()
$r = Invoke-Deposit "smoke-$runId-pending" 999
$sw.Stop()
Write-Host ("  (took {0:N1}s)" -f $sw.Elapsed.TotalSeconds)
Assert-Code 'pending' 202 $r.Code; Write-Host $r.Body

Write-Host "`n[5] Retrying the 999 deposit - must find the recorded SUCCESS"
$r = Invoke-Deposit "smoke-$runId-pending" 999; Assert-Code 'resolved to success' 200 $r.Code; Write-Host $r.Body

Write-Host "`n[6] Amount 500 - bank answers 503"
$r = Invoke-Deposit "smoke-$runId-unavail" 500; Assert-Code 'bank unavailable' 503 $r.Code; Write-Host $r.Body

Write-Host "`n[7] Five consecutive technical failures open the circuit breaker"
Write-Host '    NOTE: step 6 already put one failure in the 5-call window, so the'
Write-Host '          breaker is expected to open one attempt earlier here.'
foreach ($i in 1..5) {
    $r = Invoke-Deposit "smoke-$runId-cb-$i" 500
    Write-Host "      attempt $i -> HTTP $($r.Code)"
}
$r = Invoke-Deposit "smoke-$runId-cb-6" 500
Assert-Code 'further calls rejected by the breaker' 503 $r.Code
if ($r.Body -match 'CIRCUIT_OPEN') {
    Write-Host '  PASS  breaker reported CIRCUIT_OPEN'; $script:pass++
}
else {
    Write-Host '  FAIL  expected CIRCUIT_OPEN'; $script:fail++
}
Write-Host $r.Body
Write-Host '  (the breaker stays open for 30s; waiting it out)'
Start-Sleep -Seconds 31

Write-Host "`n[8] Invalid tenure"
$r = Invoke-Deposit "smoke-$runId-tenure" 25000 3; Assert-Code 'validation error' 400 $r.Code; Write-Host $r.Body

Write-Host "`n[9] Missing Idempotency-Key"
$r = Invoke-Deposit "smoke-$runId-nokey" 25000 12 $false
Assert-Code 'missing header' 400 $r.Code; Write-Host $r.Body

Write-Host "`n[10] Unknown transaction reference"
$r = Invoke-Get '/v1/deposits/FD0000000000000000ff'
Assert-Code 'not found' 404 $r.Code; Write-Host $r.Body

Write-Host "`n[11] Full account numbers must not appear in the logs"
$logFile = Join-Path (Split-Path -Parent $PSScriptRoot) '.run\orchestrator.log'
if (Test-Path $logFile) {
    $raw = @(Select-String -Path $logFile -Pattern '501234567890' -SimpleMatch).Count
    $masked = @(Select-String -Path $logFile -Pattern '\*\*\*\*7890').Count
    if ($raw -eq 0) {
        Write-Host "  PASS  no full account numbers in the log ($masked masked references present)"
        $script:pass++
    }
    else {
        Write-Host "  FAIL  found $raw occurrences of the raw account number"
        $script:fail++
    }
}
else {
    Write-Host "  SKIP  $logFile not found (services not started by start-all.ps1)"
}

Write-Host "`n========================================================"
Write-Host "passed: $($script:pass)   failed: $($script:fail)"
if ($script:fail -ne 0) { exit 1 }
