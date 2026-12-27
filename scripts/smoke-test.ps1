<#
.SYNOPSIS
Builds and starts the whole system from nothing, closes both sample days and compares the results.
.DESCRIPTION
Uses containers, ports and a data directory of its own and removes them at the end. Exit code: 0 passed, 1 failed.
#>
param([int] $Port = 18185, [int] $DatabasePort = 15539)
$ErrorActionPreference = 'Stop'
Set-Location (Join-Path $PSScriptRoot '..')

# Only for this test. It takes precedence over a file named .env.
$password = [Guid]::NewGuid().ToString('N')
$settings = @{
    COMPOSE_PROJECT_NAME = 'nightshift-smoke'; NIGHTSHIFT_PORT = "$Port"; NIGHTSHIFT_DB_PORT = "$DatabasePort"
    NIGHTSHIFT_DATA_DIR = './runtime/smoke'; NIGHTSHIFT_END_OF_DAY_CRON = '-'
    NIGHTSHIFT_DB_PASSWORD = $password; GRAFANA_ADMIN_PASSWORD = $password
}
$before = @{}
foreach ($name in $settings.Keys) {
    $before[$name] = [Environment]::GetEnvironmentVariable($name)
    [Environment]::SetEnvironmentVariable($name, $settings[$name])
}

# Docker writes its progress to the error stream, which Windows PowerShell would take for a failure.
function Invoke-Compose { cmd /c "docker compose $args 2>&1" }

function Clear-Smoke {
    Invoke-Compose --profile '*' down --volumes --remove-orphans | Out-Null
    if (Test-Path runtime/smoke) { Remove-Item -Recurse -Force runtime/smoke }
    if ((Test-Path runtime) -and -not (Get-ChildItem runtime -Force)) { Remove-Item runtime }
}

function Get-Results([string] $directory) {
    $root = (Resolve-Path $directory).Path
    Get-ChildItem $root -Recurse -File | ForEach-Object {
        "$($_.FullName.Substring($root.Length)) $((Get-FileHash $_.FullName).Hash)"
    } | Sort-Object
}

$passed = $false
try {
    Clear-Smoke
    Write-Host '== Start'
    $output = Invoke-Compose up -d --build --wait --quiet-pull nightshift
    if ($LASTEXITCODE -ne 0) { $output | Select-Object -Last 20 | Write-Host; throw 'The system did not start' }

    Write-Host '== Close both days'
    foreach ($day in '2026-12-16', '2026-12-17') {
        & "$PSScriptRoot/run-eod.ps1" -BusinessDate $day
        if ($LASTEXITCODE -gt 0) { throw "$day was not closed" }
    }

    Write-Host '== Compare the results'
    $differences = Compare-Object (Get-Results docs/example-output) (Get-Results runtime/smoke/outbox)
    if ($differences) { $differences | Format-Table -AutoSize | Out-String | Write-Host; throw 'The results differ' }
    Write-Host 'All files are as documented'

    Write-Host '== Command line: a completed day is refused'
    Invoke-Compose run --rm -T nightshift run endOfDayCloseJob 2026-12-17 | Out-Null
    if ($LASTEXITCODE -ne 2) { throw "Expected exit code 2 but got $LASTEXITCODE" }

    Write-Host '== Metrics and logs'
    $metrics = (Invoke-WebRequest -UseBasicParsing "http://127.0.0.1:$Port/actuator/prometheus").Content
    if ("$metrics" -notmatch 'spring_batch_job_seconds_count') { throw 'Metrics are missing' }
    if (-not (Invoke-Compose logs --no-log-prefix nightshift | Select-String '"storeId":"0003"')) { throw 'Logs lack their context' }
    $passed = $true
    Write-Host 'PASSED'
} catch {
    Write-Host "FAILED: $_"
    Invoke-Compose logs --no-log-prefix --tail 30 nightshift | Write-Host
} finally {
    Clear-Smoke
    foreach ($name in $before.Keys) { [Environment]::SetEnvironmentVariable($name, $before[$name]) }
}
if (-not $passed) { exit 1 }
