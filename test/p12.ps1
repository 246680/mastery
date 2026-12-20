param(
    [string]$Adb = 'adb',
    [string]$Device = 'emulator-5554',
    [switch]$Real
)
# Prepared Windows runner with Android SDK, isolated emulator and local RAG assets.
$ErrorActionPreference = 'Stop'
function Invoke-RegressionStep {
    param([string]$Executable, [string[]]$Arguments)
    & $Executable @Arguments
    if ($LASTEXITCODE -ne 0) { throw "Failed: $Executable $Arguments" }
}
Push-Location (Split-Path $PSScriptRoot)
try {
    $python = 'backend/.venv/Scripts/python.exe'
    $checks = @('verify','verify_advisor','verify_english','verify_campus','verify_memory','verify_library','verify_maps')
    if ($Real) { $checks = @('verify_anki','verify_quizzes') }
    foreach ($test in $checks) {
        Invoke-RegressionStep $python @('-u',"backend/$test.py")
    }
    Invoke-RegressionStep 'android/gradlew.bat' @('-p','android','--offline','-Pintegration','assembleDebug','assembleDebugAndroidTest','--quiet')
    $mobile = @('-u','backend/mobile_verify.py','--adb',$Adb,'--device',$Device)
    if (!$Real) { $mobile += '--fixture' }
    Invoke-RegressionStep $python $mobile
} finally {
    Pop-Location
}
