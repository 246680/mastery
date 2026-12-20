# Mastery 0.15.0

[P15 HTTPS cloud setup and Android build instructions](deploy/P15.md)

The local trial commands below use the earlier USB workflow.

# Mastery Android learning assistant

P14 source release for local trials. Includes Android, FastAPI, PostgreSQL with pgvector, and the week-one assessment workflow.

## Local setup on Windows

Use Python 3.11, Android SDK 37, a compatible JDK and Docker Desktop with Linux containers. Run from the repository root in PowerShell.

```powershell
uv venv backend/.venv --python 3.11
uv pip install --python backend/.venv/Scripts/python.exe -r backend/requirements.txt
.\deploy\init.ps1
backend/.venv/Scripts/python.exe backend/fetch_encoder.py
backend/.venv/Scripts/python.exe backend/setup_tutor.py
.\deploy\week.ps1 build
.\deploy\week.ps1 start
android/gradlew.bat -p android -Ppilot -PweekPilot assembleRelease
adb reverse tcp:8014 tcp:18014
adb install -r android/app/build/outputs/apk/release/app-release.apk
```

Keep .env and signing files private. See .env.example for optional DeepSeek advisor settings. DeepTutor uses a separate local process started by backend/start_tutor.ps1. The mobile trial uses USB forwarding. Internet deployment requires additional work.

Run backend/.venv/Scripts/python.exe backend/verify_week.py for a synthetic cohort test. Use deploy/week.ps1 report for a private local export. Original documents, sample materials and evaluation screenshots are excluded. Tests requiring those fixtures need a local copy.
