param([ValidateSet("start","stop","status","build","connect","install")][string]$Action="status",[string]$Device="")
$ErrorActionPreference="Stop"
Push-Location (Join-Path $PSScriptRoot "..")
$previous=@{}
try {
    $names=@("DB_PASSWORD","PILOT_TAG","PILOT_PORT","DEEPSEEK_API_KEY","MASTERY_MODELS","MASTERY_INVITE","COMPOSE_PROGRESS")
    foreach ($name in $names){$previous[$name]=[Environment]::GetEnvironmentVariable($name)}
    if ($Action -in @("install","connect")) {
        $adb=(Get-Content android/local.properties | Where-Object {$_ -match '^sdk.dir='} | Select-Object -First 1).Substring(8)
        $target=@("-d")
        if ($Device) {$target=@("-s",$Device)}
        if ($Action -eq "install") {
            $apk="android/app/build/outputs/pilot/mastery-0.20.0-local.apk"
            if (!(Test-Path $apk)) {throw "Local studio APK missing: $apk"}
            & "$adb/platform-tools/adb.exe" @target install -r $apk
            if ($LASTEXITCODE) {throw "Install failed. Check USB debugging and authorize this computer."}
        }
        & "$adb/platform-tools/adb.exe" @target reverse tcp:8016 tcp:18016
    } else {
        $settings="deploy/local/.env.studio"
        New-Item -ItemType Directory -Force deploy/local | Out-Null
        if (!(Test-Path $settings)) {
            "DB_PASSWORD=$([guid]::NewGuid().ToString('N'))" | Set-Content $settings -Encoding ascii
        }
        $env:DB_PASSWORD=(Get-Content $settings -Raw).Trim().Substring(12)
        $env:PILOT_TAG="0.20.0"
        $env:PILOT_PORT="18016"
        $env:MASTERY_INVITE="local"
        $env:COMPOSE_PROGRESS="quiet"
        $env:MASTERY_MODELS='[{"base_url":"https://api.deepseek.com","model":"deepseek-flash","key_env":"DEEPSEEK_API_KEY"}]'
        if (Test-Path deploy/local/deepseek.key){$env:DEEPSEEK_API_KEY=(Get-Content deploy/local/deepseek.key -Raw).Trim()}
        $dc=@("compose","--env-file",$settings,"-p","mastery16studio","-f","compose.yaml","-f","deploy/cloud.yaml","-f","deploy/studio.yaml")
        switch ($Action) {
            "build" { docker @dc build api }
            "start" { docker @dc up -d --no-build --wait }
            "stop" { docker @dc stop }
            "status" { docker @dc ps }
        }
    }
    if ($LASTEXITCODE) {throw "Studio action failed ($Action)"}
} finally {
    foreach ($name in $previous.Keys){[Environment]::SetEnvironmentVariable($name,$previous[$name])}
    Pop-Location
}
