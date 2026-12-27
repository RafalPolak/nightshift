<#
.SYNOPSIS
Creates the file .env from .env.example, with a random password wherever one is missing.
.DESCRIPTION
An existing file is never changed, because the database keeps the password it was created with.
#>
$ErrorActionPreference = 'Stop'
$root = (Resolve-Path (Join-Path $PSScriptRoot '..')).Path
$target = Join-Path $root '.env'

if (Test-Path $target) {
    Write-Host '.env exists already and stays as it is'
    exit 0
}

function New-Password {
    $bytes = New-Object byte[] 24
    $random = [Security.Cryptography.RandomNumberGenerator]::Create()
    try { $random.GetBytes($bytes) } finally { $random.Dispose() }
    -join ($bytes | ForEach-Object { $_.ToString('x2') })
}

$lines = Get-Content (Join-Path $root '.env.example') | ForEach-Object {
    if ($_ -match '_PASSWORD=$') { $_ + (New-Password) } else { $_ }
}
# Not Set-Content: Windows PowerShell would add a byte order mark, which Docker Compose takes for a part of the first line.
[IO.File]::WriteAllText($target, ($lines -join "`n") + "`n")
Write-Host 'Created .env with random passwords'
