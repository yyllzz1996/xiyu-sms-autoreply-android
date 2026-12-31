# XiyuSmsAutoReply (`xiyu-sms-autoreply-android`)

息语短信助手 Android 原生工程（Jetpack Compose + Material3），支持示范教学、认可姓名名单、双卡原卡原路回复、国产 ROM 三通道兜底保活、执行日志与 GitHub Releases 手动在线更新。

## Layout
- `app/src/main/java/com/xiyu/smsautoreply/SmartRuleLearner.kt`：示范学习引擎与人员字段识别。
- `app/src/main/java/com/xiyu/smsautoreply/RuleEngine.kt`：规则匹配、提取引擎与 `SharedPreferences` 持久化。
- `app/src/main/java/com/xiyu/smsautoreply/SmsHelper.kt`：双卡 `subId` 短信发送、发送回执绑定与收件箱读取。
- `app/src/main/java/com/xiyu/smsautoreply/AutoReplyDispatcher.kt`：三通道去重分发与日志记录。
- `app/src/main/java/com/xiyu/smsautoreply/AutoReplyForegroundService.kt`：`specialUse` 前台保活、收件箱监听与安全延迟发送。
- `app/src/main/java/com/xiyu/smsautoreply/SmsNotificationListenerService.kt`：通知监听保活与兜底通道。
- `app/src/main/java/com/xiyu/smsautoreply/AppUpdater.kt`：GitHub Releases 手动检查更新与 APK 下载安装。
- `app/src/main/java/com/xiyu/smsautoreply/MainActivity.kt`：规则管理、保活体检、运行日志、手动更新 UI。
- `scripts/build-and-release.ps1` / `.github/workflows/release-apk.yml`：构建归档到 Google Drive 与 GitHub Releases。

## Verify
- 编译校验：`$env:JAVA_HOME = "C:\Program Files\Android\Android Studio\jbr"; .\gradlew.bat :app:assembleDebug`
- 云端备份核验：`gdrive readonly ls 107uFfNyA3Si9GZ-G8yZRfxdcD3dQPUit --max 10`

## Deploy / Workflow
- 本地构建仅归档至 Google Drive（`powershell -ExecutionPolicy Bypass -File .\scripts\build-and-release.ps1` → Folder ID：`107uFfNyA3Si9GZ-G8yZRfxdcD3dQPUit`）。
- 推送 `v*` 标签到 GitHub 时，GitHub Actions 自动发布 Release APK 供 App 内**手动检查更新**下载。

## Guardrails
- 本项目构建的 APK **只存入 Google Drive 备份目录，不再往 OneDrive 复制**。
- 在线更新必须保持**仅手动点击检查与下载安装**，禁止启动时静默自动更新。
- `local.properties`、`.idea/`、`build/` 及生成的 `.apk`/签名密钥禁止提交到 Git。
