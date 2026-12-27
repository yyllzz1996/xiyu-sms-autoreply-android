# XiyuSmsAutoReply (`xiyu-sms-autoreply-android`)

息语短信助手 Android 原生工程（Jetpack Compose + Material3），支持自定义关键词自动回复及短信数值/编号/指定位置文本智能提取。

## Layout
- `app/src/main/java/com/xiyu/smsautoreply/RuleEngine.kt`：规则匹配、智能/定位提取引擎与 `SharedPreferences` 持久化。
- `app/src/main/java/com/xiyu/smsautoreply/MainActivity.kt`：规则开关、分步编辑、通俗提取向导与实时效果预览 UI。
- `app/src/main/java/com/xiyu/smsautoreply/SmsBroadcastReceiver.kt`：短信广播接收与自动回复发送。
- `app/src/main/java/com/xiyu/smsautoreply/AutoReplyForegroundService.kt`：前台常驻保活通知服务。
- `scripts/build-and-release.ps1`：一键编译并同步备份 APK 到 OneDrive 与 Google Drive。

## Verify
- 编译校验：`$env:JAVA_HOME = "C:\Program Files\Android\Android Studio\jbr"; .\gradlew.bat :app:assembleDebug`
- 云端备份核验：`gdrive readonly ls 107uFfNyA3Si9GZ-G8yZRfxdcD3dQPUit --max 10`

## Deploy / Workflow
- **每次构建产物必须双端归档**（直接运行 `powershell -ExecutionPolicy Bypass -File .\scripts\build-and-release.ps1`）：
  1. 复制一份至 OneDrive：`C:\Users\kfyan\OneDrive\other\sms<yyMMddHHmmss>.apk`
  2. 上传一份至 Google Drive 备份目录：`xiyu-sms-autoreply-android`（Folder ID：`107uFfNyA3Si9GZ-G8yZRfxdcD3dQPUit`）

## Guardrails
- `local.properties`、`.idea/`、`build/` 及生成的 `.apk`/签名密钥禁止提交到 Git。
- Android Studio 打开本工程必须使用 `File -> Open`，切勿使用 `Import Project`。
- 解析中文标签 `【...】` 时，必须保留非系统内置标签（如用户自定义的 `【店铺签名】`）原样输出。
