# Start Mycorrhizal CRM on this computer and open it in the browser (Windows).
# Keep it in the same folder as docker-compose.yml. Safe to run again.
# Guide: https://github.com/DrewBrunning/mycorrhizal-crm/blob/main/docs/run-locally.md
# Must stay compatible with Windows PowerShell 5.1.

# 'Stop' would turn anything docker writes to stderr into a fatal error in 5.1.
$ErrorActionPreference = 'Continue'
trap {
    Write-Host "Error: $_"
    exit 1
}

function Stop-WithMessage([string[]] $Lines) {
    $Lines | ForEach-Object { Write-Host $_ }
    exit 1
}

Set-Location -LiteralPath $PSScriptRoot

$dockerWorks = $false
if (Get-Command docker -ErrorAction SilentlyContinue) {
    docker info *> $null
    $dockerWorks = ($LASTEXITCODE -eq 0)
}
if (-not $dockerWorks) {
    Stop-WithMessage @(
        'Docker is not running.',
        'Start Docker Desktop, or install it from https://docs.docker.com/get-started/get-docker/',
        'and then run this again.')
}

$envFile = Join-Path $PSScriptRoot '.env'
if (-not (Test-Path -LiteralPath $envFile)) {
    # A new key cannot read what the old one protected, so never replace a lost one.
    docker volume inspect mycorrhizal-local_data *> $null
    if ($LASTEXITCODE -eq 0) {
        Stop-WithMessage @(
            "There is already Mycorrhizal data on this computer, but no .env file in $PSScriptRoot.",
            'The .env file holds the key for that data. Copy .env back from your backup',
            'into this folder, then run this again.')
    }
    $bytes = New-Object byte[] 32
    $random = [System.Security.Cryptography.RandomNumberGenerator]::Create()
    $random.GetBytes($bytes)
    $random.Dispose()
    $key = [Convert]::ToBase64String($bytes)
    # No byte order mark: Docker Compose would read it as part of the first name.
    [System.IO.File]::WriteAllText($envFile, "JWT_SECRET_KEY=$key`n", (New-Object System.Text.UTF8Encoding($false)))
    Write-Host 'Created .env. Keep a copy of it with your backups.'
}

docker compose up -d --wait
if ($LASTEXITCODE -ne 0) {
    Stop-WithMessage 'Mycorrhizal CRM did not start. See the messages above.'
}

$address = docker compose port mycorrhizal 8080
if ($LASTEXITCODE -ne 0 -or -not $address) {
    Stop-WithMessage 'Could not find the port the app is using.'
}
$url = 'http://localhost:' + ("$address".Trim() -split ':')[-1]

Write-Host "Mycorrhizal CRM is running at $url"
try {
    Start-Process $url -ErrorAction Stop
} catch {
    Write-Host "Could not open a browser. Open $url yourself."
}
