package com.network.proxy.keepalive

import io.flutter.plugin.common.MethodCall
import io.flutter.plugin.common.MethodChannel
import io.flutter.embedding.engine.plugins.FlutterPlugin
import io.flutter.embedding.engine.plugins.activity.ActivityAware
import io.flutter.embedding.engine.plugins.activity.ActivityPluginBinding

/**
 * 悬浮窗保活 MethodChannel
 *
 * 通道名：com.proxy/keepAlive
 * Dart 侧见 lib/native/keep_alive.dart
 */
class KeepAlivePlugin : FlutterPlugin, ActivityAware, MethodChannel.MethodCallHandler {

    companion object {
        const val CHANNEL = "com.proxy/keepAlive"
    }

    private var channel: MethodChannel? = null
    private var applicationContext: android.content.Context? = null
    private var binding: ActivityPluginBinding? = null

    override fun onAttachedToEngine(binding: FlutterPlugin.FlutterPluginBinding) {
        applicationContext = binding.applicationContext
        channel = MethodChannel(binding.binaryMessenger, CHANNEL).also {
            it.setMethodCallHandler(this)
        }
    }

    override fun onDetachedFromEngine(binding: FlutterPlugin.FlutterPluginBinding) {
        channel?.setMethodCallHandler(null)
        channel = null
        applicationContext = null
    }

    override fun onAttachedToActivity(binding: ActivityPluginBinding) {
        this.binding = binding
    }

    override fun onDetachedFromActivityForConfigChanges() {
        binding = null
    }

    override fun onReattachedToActivityForConfigChanges(binding: ActivityPluginBinding) {
        this.binding = binding
    }

    override fun onDetachedFromActivity() {
        binding = null
    }

    private fun ctx(): android.content.Context? = applicationContext ?: binding?.activity?.applicationContext

    override fun onMethodCall(call: MethodCall, result: MethodChannel.Result) {
        val context = ctx()
        if (context == null) {
            result.error("NO_CONTEXT", "application context unavailable", null)
            return
        }

        when (call.method) {
            // ------------------------------------------------ 开关
            "isEnabled" -> result.success(KeepAliveManager.isKeepAliveEnabled(context))

            "setEnabled" -> {
                val enabled = call.argument<Boolean>("enabled") ?: false
                KeepAliveManager.setKeepAliveEnabled(context, enabled)
                result.success(KeepAliveManager.isKeepAliveEnabled(context))
            }

            "isRunning" -> result.success(OverlayKeepAliveService.isRunning)

            "start" -> {
                KeepAliveManager.setKeepAliveEnabled(context, true)
                result.success(true)
            }

            "stop" -> {
                KeepAliveManager.setKeepAliveEnabled(context, false)
                result.success(true)
            }

            // VPN 联动：只在用户已开启保活时才启动，不改动用户偏好
            "ensure" -> {
                if (KeepAliveManager.isKeepAliveEnabled(context)) {
                    OverlayKeepAliveService.start(context)
                }
                result.success(OverlayKeepAliveService.isRunning)
            }

            // VPN 停止联动：只释放服务，保留开关，下次抓包自动恢复
            "release" -> {
                if (KeepAliveManager.isKeepAliveEnabled(context)) {
                    OverlayKeepAliveService.stop(context)
                }
                result.success(true)
            }

            // ------------------------------------------------ 探针配置
            "isOverlayEnabled" -> result.success(KeepAliveManager.isOverlayEnabled(context))

            "setOverlayEnabled" -> {
                val enabled = call.argument<Boolean>("enabled") ?: true
                KeepAliveManager.setOverlayEnabled(context, enabled)
                result.success(KeepAliveManager.isOverlayEnabled(context))
            }

            "getOverlayGeometry" -> result.success(
                mapOf(
                    "x" to KeepAliveManager.overlayX(context),
                    "y" to KeepAliveManager.overlayY(context),
                    "sizeDp" to KeepAliveManager.overlaySizeDp(context).toDouble()
                )
            )

            "setOverlayGeometry" -> {
                val x = call.argument<Int>("x") ?: 0
                val y = call.argument<Int>("y") ?: 0
                val sizeDp = (call.argument<Double>("sizeDp") ?: 1.0).toFloat()
                KeepAliveManager.setOverlayGeometry(context, x, y, sizeDp)
                result.success(true)
            }

            // ------------------------------------------------ 开机自启
            "isBootStartEnabled" -> result.success(KeepAliveManager.isBootStartEnabled(context))

            "setBootStartEnabled" -> {
                val enabled = call.argument<Boolean>("enabled") ?: true
                KeepAliveManager.setBootStartEnabled(context, enabled)
                result.success(KeepAliveManager.isBootStartEnabled(context))
            }

            // ------------------------------------------------ 权限状态
            "status" -> result.success(statusMap(context))

            "canDrawOverlays" -> result.success(KeepAliveManager.canDrawOverlays(context))

            "isIgnoringBatteryOptimizations" ->
                result.success(KeepAliveManager.isIgnoringBatteryOptimizations(context))

            "hasAutostartSettings" -> result.success(KeepAliveManager.hasAutostartSettings(context))

            // ------------------------------------------------ 跳系统页
            "requestOverlayPermission" -> result.success(KeepAliveManager.requestOverlayPermission(context))

            "requestIgnoreBatteryOptimization" ->
                result.success(KeepAliveManager.requestIgnoreBatteryOptimization(context))

            "requestExactAlarmPermission" ->
                result.success(KeepAliveManager.requestExactAlarmPermission(context))

            "requestNotificationSettings" ->
                result.success(KeepAliveManager.requestNotificationSettings(context))

            "openAutostartSettings" -> result.success(KeepAliveManager.openAutostartSettings(context))

            "romTag" -> result.success(KeepAliveManager.romTag())

            else -> result.notImplemented()
        }
    }

    private fun statusMap(context: android.content.Context): Map<String, Any?> {
        val am = context.getSystemService(android.content.Context.ALARM_SERVICE)
                as android.app.AlarmManager
        val canExact = if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.S) {
            am.canScheduleExactAlarms()
        } else {
            true
        }
        return mapOf(
            "enabled" to KeepAliveManager.isKeepAliveEnabled(context),
            "running" to OverlayKeepAliveService.isRunning,
            "overlayEnabled" to KeepAliveManager.isOverlayEnabled(context),
            "bootStart" to KeepAliveManager.isBootStartEnabled(context),
            "canDrawOverlays" to KeepAliveManager.canDrawOverlays(context),
            "ignoringBatteryOptimizations" to KeepAliveManager.isIgnoringBatteryOptimizations(context),
            "canScheduleExactAlarms" to canExact,
            "hasAutostartSettings" to KeepAliveManager.hasAutostartSettings(context),
            "romTag" to KeepAliveManager.romTag(),
            "sdkInt" to android.os.Build.VERSION.SDK_INT
        )
    }
}