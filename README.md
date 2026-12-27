# 息语短信助手 — Android 原生工程

本工程由「息语短信助手」实时生成，已同步您配置的 5 条关键词自动回复规则。

## 构建与安装步骤

1. 解压压缩包后，在 Android Studio 中点击 **File -> Open**，直接选择解压后的 `xiyu-sms-autoreply-android` 文件夹（切勿使用 Import Project）。
2. 等待 Gradle 自动同步依赖完成，连接开启 USB 调试的 Android 8.0+ 真机（或点击 `Build -> Build Bundle(s) / APK(s) -> Build APK(s)` 生成 APK）。
3. 首次启动应用时授予 `RECEIVE_SMS` 与 `SEND_SMS` 权限。
4. 建议在系统「电池优化」中将本应用设为「无限制」，并在 MIUI / ColorOS / HarmonyOS 权限管理中允许「后台弹出/通知类短信读取」。
