$ErrorActionPreference = 'Stop'
Set-Location (Join-Path $PSScriptRoot '..')
if (Test-Path .env) { throw 'Existing .env preserved. Reuse it with docker compose up --build.' }
function New-HisaabSecret {
    $bytes = New-Object byte[] 32
    $rng = [Security.Cryptography.RandomNumberGenerator]::Create()
    try { $rng.GetBytes($bytes) } finally { $rng.Dispose() }
    [Convert]::ToBase64String($bytes)
}
New-Item -ItemType Directory -Force -Path .sandbox | Out-Null
@("DB_OWNER_PASSWORD=$(New-HisaabSecret)", "DB_APP_PASSWORD=$(New-HisaabSecret)", "HD_SECRET=$(New-HisaabSecret)") | Set-Content -Encoding ascii .env
Write-Output 'Created .env and .sandbox. Keep both private.'
