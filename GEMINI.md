# XiyuSmsAutoReply (`xiyu-sms-autoreply-android`)

息语短信助手 Android 原生工程（Jetpack Compose + Material3），支持示范教学、认可姓名名单、双卡原卡原路回复、持久化补漏与看门狗保活、国产 ROM 设置直达及 GitHub Releases 手动在线更新。

## Layout
- `app/src/main/java/com/xiyu/smsautoreply/SmartRuleLearner.kt`：示范学习引擎与人员字段识别。
- `app/src/main/java/com/xiyu/smsautoreply/RuleEngine.kt`：规则匹配、提取引擎与 `SharedPreferences` 持久化。
- `app/src/main/java/com/xiyu/smsautoreply/ReplyPersistenceStore.kt`：30 分钟持久化去重账本与待发延迟队列。
- `app/src/main/java/com/xiyu/smsautoreply/SmsHelper.kt`：双卡 `subId` 短信发送、回执绑定与收件箱时间窗查询。
- `app/src/main/java/com/xiyu/smsautoreply/AutoReplyDispatcher.kt`：三通道去重分发、待发队列排空与 10 分钟补漏扫描。
- `app/src/main/java/com/xiyu/smsautoreply/AutoReplyForegroundService.kt`：`specialUse` 前台保活、划卡自愈与队列调度。
- `app/src/main/java/com/xiyu/smsautoreply/KeepAliveWatchdogWorker.kt`：`WorkManager` 15 分钟周期看门狗与自愈唤醒。
- `app/src/main/java/com/xiyu/smsautoreply/SmsNotificationListenerService.kt`：通知监听兜底与断连 `requestRebind`。
- `app/src/main/java/com/xiyu/smsautoreply/OemSettingsNavigator.kt`：小米/华为/OPPO/vivo/三星保活设置直达。
- `app/src/main/java/com/xiyu/smsautoreply/AppUpdater.kt`：GitHub Releases 手动检查更新与 APK 下载安装。
- `app/src/main/java/com/xiyu/smsautoreply/MainActivity.kt`：规则管理、保活自愈体检、运行日志、手动更新 UI。
- `.github/workflows/release-apk.yml`：统一签名构建与 GitHub Releases 自动发版。

## Verify
- Linux / Antigravity Remote：`./gradlew :app:testDebugUnitTest :app:assembleDebug`
- Windows 本地：`$env:JAVA_HOME = "C:\Program Files\Android\Android Studio\jbr"; .\gradlew.bat :app:testDebugUnitTest :app:assembleDebug`

## Deploy & Unified Signing (Remote-First)
- **统一签名红线**：所有对外发布的 APK 必须与历史签名一致（SHA-256：`b107f00f4dc38a995b1c927abd1a8134a8bf4bbd341e9d1e3b76e0dfb1dc9ff8`）。
- **Remote / 云端发版**：改完代码并升级 `app/build.gradle.kts` 的 `versionCode` / `versionName` 后，推送到 `main` 并打 `v*` 标签推送；GitHub Actions 自动通过 `DEBUG_KEYSTORE_BASE64` 恢复统一签名并做 `apksigner` 校验后发布到 GitHub Releases。**禁止直接分发 Remote 容器内默认随机签名编出的 APK**。
- Windows 本地如需同步 Google Drive 归档，运行 `powershell -ExecutionPolicy Bypass -File .\scripts\build-and-release.ps1`（Folder ID：`107uFfNyA3Si9GZ-G8yZRfxdcD3dQPUit`，不存 OneDrive）。

## Guardrails
- 在线更新必须保持**仅手动点击检查与下载安装**，禁止启动时静默自动更新。
- 严禁修改或绕过 `.github/workflows/release-apk.yml` 中的 `DEBUG_KEYSTORE_BASE64` 与 SHA-256 校验。
- `local.properties`、`.idea/`、`build/` 及生成的 `.apk`/签名密钥禁止提交到 Git。
