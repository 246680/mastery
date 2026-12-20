$ErrorActionPreference = 'Stop'
$port = if ($env:MASTERY_TUTOR_PORT) { [int]$env:MASTERY_TUTOR_PORT } else { 18091 }
$base = "http://127.0.0.1:$port"
$exe = Join-Path $PSScriptRoot '.deps/llama/llama-server.exe'
$model = Join-Path $PSScriptRoot '.deps/model.gguf'
if (!(Test-Path -LiteralPath $exe) -or !(Test-Path -LiteralPath $model)) {
    throw 'Run backend/.venv/Scripts/python.exe backend/setup_tutor.py first.'
}
$ready = $false
try {
    $ready = (Invoke-RestMethod "$base/health" -TimeoutSec 2).status -eq 'ok'
} catch { $ready = $false }
if (!$ready) {
    $service = Start-Process -FilePath $exe -ArgumentList @('-m', ('"' + $model + '"'), '--host', '127.0.0.1', '--port', $port, '-c', '4096', '-t', '6', '-np', '1', '--alias', 'Qwen2.5-1.5B-Instruct-Q4_K_M') -WindowStyle Hidden -PassThru
    for ($i=0; $i -lt 60; $i++) {
        if ($service.HasExited) { throw 'Local inference failed to start.' }
        Start-Sleep -Seconds 1
        try {
            if ((Invoke-RestMethod "$base/health" -TimeoutSec 2).status -eq 'ok') { $ready = $true; break }
        } catch { continue }
    }
    if (!$ready) { throw 'Inference startup timeout' }
    Write-Output "Local inference PID $($service.Id)"
}
$ids = (Invoke-RestMethod "$base/v1/models").data.id
if ($ids -notcontains 'Qwen2.5-1.5B-Instruct-Q4_K_M') { throw 'Check the local model alias or MASTERY_TUTOR_PORT.' }
Write-Output "Ready: $base"
