<#
.SYNOPSIS
Closes a business day and waits for the result.
.DESCRIPTION
Continues the last run of the day if it has failed. Exit code: 0 completed, 1 failed, 2 not started.
.EXAMPLE
./scripts/run-eod.ps1 -BusinessDate 2026-12-17
.EXAMPLE
./scripts/run-eod.ps1 -BusinessDate 2026-12-17 -Rerun
#>
param(
    [Parameter(Mandatory)] [ValidatePattern('^\d{4}-\d{2}-\d{2}$')] [string] $BusinessDate,
    [switch] $Rerun,
    [int] $Port = $(if ($env:NIGHTSHIFT_PORT) { $env:NIGHTSHIFT_PORT } else { 8085 })
)
$ErrorActionPreference = 'Stop'
$api = "http://127.0.0.1:$Port/api/v1"

$body = @{ businessDate = $BusinessDate; rerun = [bool] $Rerun } | ConvertTo-Json
try {
    $execution = Invoke-RestMethod -Method Post "$api/jobs/endOfDayCloseJob/executions" -ContentType 'application/json' -Body $body
} catch {
    $reason = $_.Exception.Message
    $answer = $_.ErrorDetails.Message
    if (-not $answer -and $_.Exception.Response -is [Net.HttpWebResponse]) {
        # Windows PowerShell does not hand over the content of an error, but it can be read again.
        $stream = $_.Exception.Response.GetResponseStream()
        $stream.Position = 0
        $answer = (New-Object IO.StreamReader($stream)).ReadToEnd()
    }
    if ($answer) { $reason = ($answer | ConvertFrom-Json).detail }
    Write-Host "Not started: $reason"
    exit 2
}

Write-Host "Execution $($execution.id) is running ..."
do {
    Start-Sleep -Seconds 1
    $execution = Invoke-RestMethod "$api/executions/$($execution.id)"
} until ($execution.endedAt)

Write-Host "Job: $($execution.status), $($execution.result)"
$execution.steps | Where-Object problem | ForEach-Object { Write-Host "  $($_.name): $($_.problem)" }
Write-Host "Business day ${BusinessDate}: $((Invoke-RestMethod "$api/business-days/$BusinessDate").status)"
if ($execution.status -ne 'COMPLETED') { exit 1 }
