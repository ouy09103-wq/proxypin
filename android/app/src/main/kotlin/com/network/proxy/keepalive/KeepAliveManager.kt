package com.network.proxy.keepalive

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.net.Uri
import android.os.Build
import android.os.PowerManager
import android.provider.Settings
import android.util.Log

/**
 * 保活总开关 + 国产 ROM 自启权限引导。
 *
 * 配置持久化在独立 SP 文件里，和 ProxyPin 自己的 configuration 不冲突。
 */
object KeepAliveManager {

    private const val TAG = "ProxyPin.KeepAlive"
    private const val SP_NAME = "proxypin_keepalive"
    private const val KEY_ENABLED = "keepalive_enabled"
    private const val KEY_OVERLAY_ENABLED = "keepalive_overlay_enabled"
    private const val KEY_OVERLAY_X = "keepalive_overlay_x"
    private const val KEY_OVERLAY_Y = "keepalive_overlay_y"
    private const val KEY_OVERLAY_DP = "keepalive_overlay_dp"
    private const val KEY_BOOT_START = "keepalive_boot_start"

    private const val BOOT_START_REQUEST_CODE = 0x5060

    fun prefs(context: Context): SharedPreferences =
        context.applicationContext.getSharedPreferences(SP_NAME, Context.MODE_PRIVATE)

    // ------------------------------------------------------------ 开关

    fun isKeepAliveEnabled(context: Context): Boolean =
        prefs(context).getBoolean(KEY_ENABLED, false)

    fun setKeepAliveEnabled(context: Context, enabled: Boolean) {
        prefs(context).edit().putBoolean(KEY_ENABLED, enabled).apply()
        if (enabled) {
            OverlayKeepAliveService.start(context)
        } else {
            OverlayKeepAliveService.stop(context)
        }
    }

    fun isOverlayEnabled(context: Context): Boolean =
        prefs(context).getBoolean(KEY_OVERLAY_ENABLED, true)

    fun setOverlayEnabled(context: Context, enabled: Boolean) {
        prefs(context).edit().putBoolean(KEY_OVERLAY_ENABLED, enabled).apply()
        if (isKeepAliveEnabled(context)) {
            // 重进一遍服务让探针按新配置重挂
            OverlayKeepAliveService.start(context)
        }
    }

    fun isBootStartEnabled(context: Context): Boolean =
        prefs(context).getBoolean(KEY_BOOT_START, true)

    fun setBootStartEnabled(context: Context, enabled: Boolean) {
        prefs(context).edit().putBoolean(KEY_BOOT_START, enabled).apply()
    }

    // ------------------------------------------------------------ 探针位置（给"可见小圆点"模式预留）

    fun overlayX(context: Context): Int = prefs(context).getInt(KEY_OVERLAY_X, 0)

    fun overlayY(context: Context): Int = prefs(context).getInt(KEY_OVERLAY_Y, 0)

    fun overlaySizeDp(context: Context): Float = prefs(context).getFloat(KEY_OVERLAY_DP, 1f)

    fun setOverlayGeometry(context: Context, x: Int, y: Int, sizeDp: Float) {
        prefs(context).edit()
            .putInt(KEY_OVERLAY_X, x)
            .putInt(KEY_OVERLAY_Y, y)
            .putFloat(KEY_OVERLAY_DP, sizeDp)
            .apply()
    }

    // ------------------------------------------------------------ 权限状态

    fun canDrawOverlays(context: Context): Boolean =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            Settings.canDrawOverlays(context)
        } else {
            true
        }

    fun isIgnoringBatteryOptimizations(context: Context): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.M) return true
        val pm = context.getSystemService(Context.POWER_SERVICE) as PowerManager
        return pm.isIgnoringBatteryOptimizations(context.packageName)
    }

    fun isExemptFromPowerSave(context: Context): Boolean = isIgnoringBatteryOptimizations(context)

    // ------------------------------------------------------------ 系统页面跳转

    /** 申请"显示在其他应用上层" */
    fun requestOverlayPermission(context: Context): Boolean {
        if (canDrawOverlays(context)) return false
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.M) return false
        return launchSettings(
            context,
            Intent(
                Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                Uri.parse("package:${context.packageName}")
            )
        )
    }

    /** 申请忽略电池优化（直接把本应用加白） */
    fun requestIgnoreBatteryOptimization(context: Context): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.M) return false
        if (isIgnoringBatteryOptimizations(context)) return false

        val direct = Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS).apply {
            data = Uri.parse("package:${context.packageName}")
        }
        if (launchSettings(context, direct)) return true

        return launchSettings(context, Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))
    }

    /** 申请精确闹钟（Android 12+） */
    fun requestExactAlarmPermission(context: Context): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return false
        val am = context.getSystemService(Context.ALARM_SERVICE) as AlarmManager
        if (am.canScheduleExactAlarms()) return false
        return launchSettings(
            context,
            Intent(Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM).apply {
                data = Uri.parse("package:${context.packageName}")
            }
        )
    }

    /** 通知权限设置页（Android 13+ 通知被关会让前台服务降级） */
    fun requestNotificationSettings(context: Context): Boolean {
        val intent = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).apply {
                putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)
            }
        } else {
            Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
                data = Uri.parse("package:${context.packageName}")
            }
        }
        return launchSettings(context, intent)
    }

    // ------------------------------------------------------------ 国产 ROM 自启管理页

    /**
     * 各厂商的"自启动 / 后台运行"管理页组件。
     * 数组按优先级排列，命中第一个可用的就跳。
     */
    private val autostartCandidates: List<ComponentName> = listOf(
        // MIUI / HyperOS
        ComponentName(
            "com.miui.securitycenter",
            "com.miui.permcenter.autostart.AutoStartManagementActivity"
        ),
        // MIUI 省电策略（后台运行限制）
        ComponentName(
            "com.miui.powerkeeper",
            "com.miui.powerkeeper.ui.HiddenAppsConfigActivity"
        ),
        // 华为 EMUI / HarmonyOS
        ComponentName(
            "com.huawei.systemmanager",
            "com.huawei.systemmanager.startupmgr.ui.StartupNormalAppListActivity"
        ),
        ComponentName(
            "com.huawei.systemmanager",
            "com.huawei.systemmanager.appcontrol.activity.StartupAppControlActivity"
        ),
        ComponentName(
            "com.huawei.systemmanager",
            "com.huawei.systemmanager.optimize.process.ProtectActivity"
        ),
        // 荣耀
        ComponentName(
            "com.hihonor.systemmanager",
            "com.hihonor.systemmanager.startupmgr.ui.StartupNormalAppListActivity"
        ),
        // OPPO ColorOS
        ComponentName(
            "com.coloros.safecenter",
            "com.coloros.safecenter.permission.startup.StartupAppListActivity"
        ),
        ComponentName(
            "com.coloros.safecenter",
            "com.coloros.safecenter.startupapp.StartupAppListActivity"
        ),
        ComponentName(
            "com.oppo.safe",
            "com.oppo.safe.permission.startup.StartupAppListActivity"
        ),
        // OPPO / 一加 电量管理
        ComponentName(
            "com.coloros.oppoguardelf",
            "com.coloros.powermanager.fuelgaue.PowerUsageModelActivity"
        ),
        ComponentName(
            "com.oplus.battery",
            "com.oplus.powermanager.fuelgaue.PowerUsageModelActivity"
        ),
        // vivo OriginOS / FuntouchOS
        ComponentName(
            "com.vivo.permissionmanager",
            "com.vivo.permissionmanager.activity.BgStartUpManagerActivity"
        ),
        ComponentName(
            "com.iqoo.secure",
            "com.iqoo.secure.ui.phoneoptimize.BgStartUpManager"
        ),
        ComponentName(
            "com.vivo.abe",
            "com.vivo.abe.ui.appcontrol.StartupManagerActivity"
        ),
        // 三星
        ComponentName(
            "com.samsung.android.lool",
            "com.samsung.android.sm.ui.battery.BatteryActivity"
        ),
        ComponentName(
            "com.samsung.android.sm_cn",
            "com.samsung.android.sm.ui.battery.BatteryActivity"
        ),
        // 魅族
        ComponentName(
            "com.meizu.safe",
            "com.meizu.safe.permission.SmartBGActivity"
        ),
        // 联想 / 摩托
        ComponentName(
            "com.lenovo.security",
            "com.lenovo.security.purebackground.PureBackgroundActivity"
        ),
        // 乐视 / 酷派 等杂项
        ComponentName(
            "com.letv.android.letvsafe",
            "com.letv.android.letvsafe.AutobootManageActivity"
        ),
        ComponentName(
            "com.yulong.android.security",
            "com.yulong.android.seccenter.tabbarmain"
        ),
        // 中兴
        ComponentName(
            "com.zte.heartyservice",
            "com.zte.heartyservice.setting.ClearAppSettingsActivity"
        )
    )

    /** 跳转系统自启管理页，返回是否跳成功 */
    fun openAutostartSettings(context: Context): Boolean {
        for (component in autostartCandidates) {
            val intent = Intent().apply {
                this.component = component
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                // 部分 MIUI 版本要求带这个 extra 才不会闪退
                putExtra("packagename", context.packageName)
                putExtra("packageName", context.packageName)
            }
            if (context.packageManager.resolveActivity(intent, 0) != null) {
                if (launchSettings(context, intent)) {
                    Log.d(TAG, "autostart page: ${component.flattenToShortString()}")
                    return true
                }
            }
        }

        // 全部没命中：退到应用详情页，让用户手动找
        Log.d(TAG, "autostart page not found, fallback to app details")
        return launchSettings(
            context,
            Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
                data = Uri.parse("package:${context.packageName}")
            }
        )
    }

    /** 当前 ROM 能否直接跳自启页 */
    fun hasAutostartSettings(context: Context): Boolean =
        autostartCandidates.any {
            context.packageManager.resolveActivity(
                Intent().setComponent(it).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK), 0
            ) != null
        }

    fun romTag(): String {
        val brand = (Build.BRAND ?: "").lowercase()
        val manufacturer = (Build.MANUFACTURER ?: "").lowercase()
        val fingerprint = (Build.DISPLAY ?: "").uppercase()
        return when {
            brand.contains("xiaomi") || manufacturer.contains("xiaomi") ||
                    fingerprint.contains("MIUI") || fingerprint.contains("HYPEROS") -> "MIUI"

            brand.contains("huawei") || brand.contains("honor") -> "EMUI"
            brand.contains("oppo") || brand.contains("oneplus") || brand.contains("realme") -> "ColorOS"
            brand.contains("vivo") || brand.contains("iqoo") -> "OriginOS"
            brand.contains("samsung") -> "OneUI"
            brand.contains("meizu") -> "Flyme"
            else -> "AOSP"
        }
    }

    // ------------------------------------------------------------ 开机自启

    /** 延迟 3 秒拉起服务，绕开广播期间的前台服务限制 */
    fun scheduleBootStart(context: Context) {
        val am = context.getSystemService(Context.ALARM_SERVICE) as AlarmManager
        val intent = Intent(context, OverlayKeepAliveService::class.java).apply {
            action = OverlayKeepAliveService.ACTION_START
        }
        val flags = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        } else {
            PendingIntent.FLAG_UPDATE_CURRENT
        }
        val pending = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            PendingIntent.getForegroundService(context, BOOT_START_REQUEST_CODE, intent, flags)
        } else {
            PendingIntent.getService(context, BOOT_START_REQUEST_CODE, intent, flags)
        }
        val triggerAt = android.os.SystemClock.elapsedRealtime() + 3000L
        try {
            am.setAndAllowWhileIdle(AlarmManager.ELAPSED_REALTIME_WAKEUP, triggerAt, pending)
        } catch (e: Throwable) {
            Log.w(TAG, "boot schedule failed: ${e.message}")
        }
    }

    // ------------------------------------------------------------ 内部

    private fun launchSettings(context: Context, intent: Intent): Boolean {
        return try {
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            context.startActivity(intent)
            true
        } catch (e: Throwable) {
            Log.w(TAG, "launch settings failed: ${intent.action}/${e.message}")
            false
        }
    }
}