# 学有所成 0.23.0

Kotlin 与 Jetpack Compose 客户端，FastAPI、LangGraph、PostgreSQL 和 pgvector 后端。支持目标规划、私人资料检索、逐轮引导、测验与复习、思维导图、单词闪卡和个人中心。

- [下载公网 Android 试用版与校验文件](https://github.com/246680/mastery/releases/tag/v0.23.0)
- [0.23.0 手机学习流程、课程照片及升级步骤](deploy/P23.md)
- [0.22.0 手机作答与可选手写识别](deploy/P22.md)
- [0.21.0 知识点与每日专项](deploy/P21.md)
- [0.20.0 使用反馈改进、升级与回归检查](deploy/P20.md)
- [0.19.0 公网部署与 Android 构建](deploy/P19.md)
- [接口契约](docs/openapi.yaml)
- USB 本地试用使用 deploy/studio.ps1 与 Gradle 的 -Ppilot -Pstudio 参数。公网试用使用匹配服务器证书的云端 APK。
- 运行前请在受限目录准备凭据、模型和签名。真实用户数据、私有资料、API 密钥和安装包不写入 Git 历史。

## 从源码验证 0.23.0

在 Windows 仓库根目录用 PowerShell 执行。准备 uv、Python 3.11、Node.js 24（含 npm）、JDK（本次使用 JBR 25）和 Android SDK 37。设置 `JAVA_HOME` 和 `ANDROID_HOME`。首次安装依赖、下载编码器和 Gradle 发行包需要联网。以下调试构建不需要试用签名、云端密钥或真实用户数据。

~~~powershell
uv venv backend/.venv --python 3.11
uv pip install --python backend/.venv/Scripts/python.exe -r backend/requirements.txt
backend/.venv/Scripts/python.exe backend/fetch_encoder.py
backend/.venv/Scripts/python.exe backend/verify_courses.py

Push-Location android/map
try {
    npm.cmd ci
    if ($LASTEXITCODE) { throw "npm ci failed" }
    node build.mjs
    if ($LASTEXITCODE) { throw "Map build failed" }
} finally { Pop-Location }
android/gradlew.bat -p android testDebugUnitTest assembleDebug assembleDebugAndroidTest
~~~

首次构建任何 APK 前以及修改 `android/map` 后，需重新生成 `map.js`、`math.html` 和 `map-licenses.txt`，以包含学习地图与离线公式渲染资源。调试包输出到 `android/app/build/outputs/apk/debug/`。后端课程测试会启动临时 PostgreSQL，使用模拟教学和视觉模型回复。

公网注册需要邀请码。独立测试环境的临时邀请码通过 MASTERY_LAB_INVITE 和 Android 测试参数 labInvite 提供。
