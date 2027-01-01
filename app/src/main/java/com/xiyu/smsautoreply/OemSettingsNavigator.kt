package com.xiyu.smsautoreply

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings

enum class OemBrand(val displayName: String) {
    XIAOMI("小米 / 红米 / HyperOS"),
    HUAWEI("华为 / 荣耀"),
    OPPO("OPPO / 一加 / 真我"),
    VIVO("vivo / iQOO"),
    SAMSUNG("三星"),
    OTHER("通用 Android")
}

data class OemShortcut(
    val title: String,
    val subtitle: String,
    val candidates: List<(Context) -> Intent>
)

object OemSettingsNavigator {

    fun detectBrand(): OemBrand {
        val m = "${Build.MANUFACTURER} ${Build.BRAND}".lowercase()
        return when {
            m.contains("xiaomi") || m.contains("redmi") || m.contains("poco") -> OemBrand.XIAOMI
            m.contains("huawei") || m.contains("honor") -> OemBrand.HUAWEI
            m.contains("oppo") || m.contains("oneplus") || m.contains("realme") -> OemBrand.OPPO
            m.contains("vivo") || m.contains("iqoo") -> OemBrand.VIVO
            m.contains("samsung") -> OemBrand.SAMSUNG
            else -> OemBrand.OTHER
        }
    }

    fun shortcutsForCurrentDevice(): List<OemShortcut> {
        return when (detectBrand()) {
            OemBrand.XIAOMI -> listOf(
                OemShortcut(
                    title = "小米自启动管理",
                    subtitle = "开启「自启动」后，被杀后台或重启才能被短信广播拉起",
                    candidates = listOf(
                        { componentIntent("com.miui.securitycenter", "com.miui.permcenter.autostart.AutoStartManagementActivity") }
                    )
                ),
                OemShortcut(
                    title = "小米省电策略（无限制）",
                    subtitle = "在省电策略里把本 App 改为「无限制」（独立于安卓电池白名单）",
                    candidates = listOf(
                        { ctx ->
                            componentIntent("com.miui.powerkeeper", "com.miui.powerkeeper.ui.HiddenAppsConfigActivity").apply {
                                putExtra("package_name", ctx.packageName)
                                putExtra("package_label", "息语短信助手")
                            }
                        },
                        { componentIntent("com.miui.powerkeeper", "com.miui.powerkeeper.ui.HiddenAppsContainerManagementActivity") }
                    )
                ),
                OemShortcut(
                    title = "小米权限与后台弹出",
                    subtitle = "检查「后台弹出界面」「发送短信」「通知类短信」设为始终允许",
                    candidates = listOf(
                        { ctx ->
                            Intent("miui.intent.action.APP_PERM_EDITOR").apply {
                                putExtra("extra_pkgname", ctx.packageName)
                            }
                        },
                        { ctx ->
                            componentIntent("com.miui.securitycenter", "com.miui.permcenter.permissions.PermissionsEditorActivity").apply {
                                putExtra("extra_pkgname", ctx.packageName)
                            }
                        }
                    )
                )
            )
            OemBrand.HUAWEI -> listOf(
                OemShortcut(
                    title = "华为/荣耀应用启动管理",
                    subtitle = "关闭自动管理，手动开启「允许自启动」「允许后台活动」",
                    candidates = listOf(
                        { componentIntent("com.huawei.systemmanager", "com.huawei.systemmanager.startupmgr.ui.StartupNormalAppListActivity") },
                        { componentIntent("com.huawei.systemmanager", "com.huawei.systemmanager.optimize.process.ProtectActivity") }
                    )
                )
            )
            OemBrand.OPPO -> listOf(
                OemShortcut(
                    title = "OPPO/一加自启动与耗电管理",
                    subtitle = "允许自启动并设为「允许完全后台行为」",
                    candidates = listOf(
                        { componentIntent("com.coloros.safecenter", "com.coloros.safecenter.permission.startup.StartupAppListActivity") },
                        { componentIntent("com.oplus.safecenter", "com.oplus.safecenter.permission.startup.StartupAppListActivity") },
                        { componentIntent("com.coloros.safecenter", "com.coloros.safecenter.startupapp.StartupAppListActivity") }
                    )
                )
            )
            OemBrand.VIVO -> listOf(
                OemShortcut(
                    title = "vivo/iQOO 后台高耗电与自启动",
                    subtitle = "开启「允许后台高耗电」与「自启动」",
                    candidates = listOf(
                        { componentIntent("com.vivo.permissionmanager", "com.vivo.permissionmanager.activity.BgStartUpManagerActivity") },
                        { componentIntent("com.iqoo.secure", "com.iqoo.secure.ui.phoneoptimize.BgStartUpManager") }
                    )
                )
            )
            OemBrand.SAMSUNG -> listOf(
                OemShortcut(
                    title = "三星电池与不受限制后台",
                    subtitle = "在应用电池选项中选择「不受限制」",
                    candidates = listOf(
                        { componentIntent("com.samsung.android.lool", "com.samsung.android.sm.ui.battery.BatteryActivity") }
                    )
                )
            )
            OemBrand.OTHER -> emptyList()
        }
    }

    /**
     * 依次尝试打开厂商专属设置页；若系统版本改了 Activity 路径，自动兜底打开本应用系统详情页。
     */
    fun openShortcut(context: Context, shortcut: OemShortcut): Boolean {
        for (factory in shortcut.candidates) {
            val intent = factory(context).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            val started = runCatching {
                context.startActivity(intent)
                true
            }.getOrDefault(false)
            if (started) return true
        }
        return openAppDetails(context)
    }

    fun openAppDetails(context: Context): Boolean {
        val intent = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
            data = Uri.parse("package:${context.packageName}")
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        return runCatching {
            context.startActivity(intent)
            true
        }.getOrDefault(false)
    }

    private fun componentIntent(pkg: String, cls: String): Intent {
        return Intent().setComponent(ComponentName(pkg, cls))
    }
}
