$ErrorActionPreference = 'Stop'
Push-Location (Split-Path $PSScriptRoot)
try {
    New-Item -ItemType Directory -Force deploy/local | Out-Null
    if (!(Test-Path .env)) {
        $password = [guid]::NewGuid().ToString('N') + [guid]::NewGuid().ToString('N')
        (Get-Content .env.example -Raw).Replace('GENERATE_LOCALLY',$password) | Set-Content .env -Encoding ascii
    }
    if (!(Test-Path deploy/local/trial.p12)) {
        if (!(Test-Path deploy/local/key.pass)) {
            [guid]::NewGuid().ToString('N') | Set-Content deploy/local/key.pass -Encoding ascii
        }
        & "$env:JAVA_HOME/bin/keytool.exe" -genkeypair -keystore deploy/local/trial.p12 -storetype PKCS12 -alias trial -keyalg RSA -keysize 3072 -validity 3650 -dname "CN=Mastery Internal Trial" -storepass:file deploy/local/key.pass
        if ($LASTEXITCODE) { throw 'Trial signing setup failed' }
    }
} finally { Pop-Location }
