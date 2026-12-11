package com.network.proxy.keepalive

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Build
import android.util.Log

/**
 * 开机 / 应用更新 / 解锁后自动恢复保活服务。
 *
 * 注意：Android 12+ 从广播里直接 startForegroundService 会抛
 * ForegroundServiceStartNotAllowedException，所以这里延迟 3s 再起，
 * 并做异常兜底；部分 ROM（MIUI/HyperOS）需要在后台弹出界面权限里放行。
 */
class KeepAliveBootReceiver : BroadcastReceiver() {

    companion object {
        private const val TAG = "ProxyPin.KeepAlive"
    }

    override fun onReceive(context: Context, intent: Intent?) {
        val action = intent?.action ?: return
        val watched = setOf(
            Intent.ACTION_BOOT_COMPLETED,
            Intent.ACTION_LOCKED_BOOT_COMPLETED,
            Intent.ACTION_MY_PACKAGE_REPLACED,
            Intent.ACTION_USER_UNLOCKED,
            "android.intent.action.QUICKBOOT_POWERON",
            "com.htc.intent.action.QUICKBOOT_POWERON"
        )
        if (action !in watched) return

        if (!KeepAliveManager.isKeepAliveEnabled(context)) {
            Log.d(TAG, "boot skip: keepalive disabled")
            return
        }

        Log.d(TAG, "boot received ($action), scheduling keepalive start")
        KeepAliveManager.scheduleBootStart(context)
    }
}