# XiyuSmsAutoReply (`xiyu-sms-autoreply-android`)

息语短信助手 Android 原生工程（Jetpack Compose + Material3），支持“示范一条真短信即自动学会提取规律”的傻瓜式自动回复，以及自定义关键词与数值/编号智能提取。

## Layout
- `app/src/main/java/com/xiyu/smsautoreply/SmartRuleLearner.kt`：示范学习引擎（对比原短信与用户示范回复，自动反推特征词与提取标签）。
- `app/src/main/java/com/xiyu/smsautoreply/RuleEngine.kt`：规则匹配（含 `CONTAINS_ALL`）、智能/定位提取引擎与 `SharedPreferences` 持久化。
- `app/src/main/java/com/xiyu/smsautoreply/SmsHelper.kt`：短信发送封装、系统收件箱读取与最近接收短信缓存。
- `app/src/main/java/com/xiyu/smsautoreply/MainActivity.kt`：傻瓜式两步教学页、即时回复并记住规律、高级编辑与模拟测试 UI。
- `app/src/main/java/com/xiyu/smsautoreply/SmsBroadcastReceiver.kt`：短信广播接收、缓存记录与自动回复发送。
- `scripts/build-and-release.ps1`：一键编译并上传备份 APK 到 Google Drive。

## Verify
- 编译校验：`$env:JAVA_HOME = "C:\Program Files\Android\Android Studio\jbr"; .\gradlew.bat :app:assembleDebug`
- 云端备份核验：`gdrive readonly ls 107uFfNyA3Si9GZ-G8yZRfxdcD3dQPUit --max 10`

## Deploy / Workflow
- **每次构建产物仅归档至 Google Drive**（运行 `powershell -ExecutionPolicy Bypass -File .\scripts\build-and-release.ps1`）：
  - 以 `sms<yyMMddHHmmss>.apk` 命名上传至 Google Drive 备份目录：`xiyu-sms-autoreply-android`（Folder ID：`107uFfNyA3Si9GZ-G8yZRfxdcD3dQPUit`）。

## Guardrails
- 本项目构建的 APK **只存入 Google Drive 备份目录，不再往 OneDrive 复制**。
- `local.properties`、`.idea/`、`build/` 及生成的 `.apk`/签名密钥禁止提交到 Git。
- Android Studio 打开本工程必须使用 `File -> Open`，切勿使用 `Import Project`。
- 解析中文标签 `【...】` 时，必须保留非系统内置标签（如用户自定义的 `【店铺签名】`）原样输出。
