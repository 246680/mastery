param([ValidateSet('build','start','report','stop','status')][string]$Action='status')
$ErrorActionPreference='Stop'
$tag=$env:PILOT_TAG
$port=$env:PILOT_PORT
Push-Location (Join-Path $PSScriptRoot '..')
try {
    $env:PILOT_TAG='0.14.0'
    $env:PILOT_PORT='18014'
    switch ($Action) {
        build { docker compose -p mastery14pilot build api }
        start { docker compose -p mastery14pilot up -d --no-build --wait }
        stop { docker compose -p mastery14pilot stop }
        status { docker compose -p mastery14pilot ps }
        report {
            $dir='backups/week'
            New-Item -ItemType Directory -Force $dir | Out-Null
            $file=Join-Path $dir ("week-"+[guid]::NewGuid().ToString('N')+".json")
            $lines=docker compose -p mastery14pilot exec -T api python -c "import runpy,sys; sys.stdout.reconfigure(encoding='ascii',errors='backslashreplace'); runpy.run_path('week_report.py',run_name='__main__')"
            if ($LASTEXITCODE) { throw 'Export failed' }
            $data=($lines -join "`n") | ConvertFrom-Json
            if ($data.protocol -ne 'week-1') { throw 'Unexpected protocol' }
            $lines | Set-Content -Encoding UTF8 -LiteralPath $file
            Write-Output $file
        }
    }
    if ($LASTEXITCODE) { throw "Compose failed: $Action" }
} finally {
    Pop-Location
    $env:PILOT_TAG=$tag
    $env:PILOT_PORT=$port
}
