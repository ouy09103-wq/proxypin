package com.network.proxy.keepalive

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.Color
import android.graphics.PixelFormat
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import android.provider.Settings
import android.util.Log
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.FrameLayout
import kotlin.math.abs

/**
 * 悬浮窗保活服务
 *
 * 原理：Android 10+ 对后台进程判定"可见性"时，只要进程持有可见的 Window
 * （TYPE_APPLICATION_OVERLAY 悬浮窗即可），进程重要性会被提升到 PERCEPTIBLE 以上，
 * 从而避开 Cached/Freeze 队列，不会被省电策略冻结或瞬间回收。
 * 这里用一个 1dp x 1dp、alpha=0.01 的透明探针 View 挂在 TYPE_APPLICATION_OVERLAY 上，
 * 用户视觉上不可见，但系统侧仍认为是可见窗口。
 *
 * 同时叠加三层兜底：
 * 1) startForeground 常驻通知（foregroundServiceType 按系统版本自适应）
 * 2) WakeLock（PARTIAL_WAKE_LOCK，只在守卫开启时持有，释放干净）
 * 3) AlarmManager 15 分钟一次的 exact watchdog，被冻结后重新拉起自身
 * 4) onTaskRemoved 被划掉任务栈时立刻重启
 */
class OverlayKeepAliveService : Service() {

    companion object {
        private const val TAG = "ProxyPin.KeepAlive"

        const val ACTION_START = "com.network.proxy.keepalive.START"
        const val ACTION_STOP = "com.network.proxy.keepalive.STOP"
        const val ACTION_WATCHDOG = "com.network.proxy.keepalive.WATCHDOG"

        const val CHANNEL_ID = "proxypin_keepalive"
        const val CHANNEL_NAME = "ProxyPin 保活"
        const val NOTIFICATION_ID = 0x5050
        const val WATCHDOG_REQUEST_CODE = 0x5051
        const val WATCHDOG_INTERVAL_MS = 15 * 60 * 1000L

        /** 探针尺寸，单位 dp。1dp 足够，有的 ROM 会过滤 0px 窗口 */
        private const val PROBE_SIZE_DP = 1f

        /** 探针透明度。0 会被部分 ROM 判定为不可见，0.01 几乎不可见但算可见 */
        private const val PROBE_ALPHA = 0.01f

        @Volatile
        var isRunning: Boolean = false
            private set

        fun start(context: Context) {
            val intent = Intent(context, OverlayKeepAliveService::class.java).apply {
                action = ACTION_START
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                context.startForegroundService(intent)
            } else {
                context.startService(intent)
            }
        }

        fun stop(context: Context) {
            val intent = Intent(context, OverlayKeepAliveService::class.java).apply {
                action = ACTION_STOP
            }
            try {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    context.startForegroundService(intent)
                } else {
                    context.startService(intent)
                }
            } catch (e: Throwable) {
                Log.w(TAG, "stop request failed: ${e.message}")
            }
        }
    }

    private var windowManager: WindowManager? = null
    private var probeView: View? = null
    private var layoutParams: WindowManager.LayoutParams? = null
    private var wakeLock: PowerManager.WakeLock? = null
    private val mainHandler = Handler(Looper.getMainLooper())

    /** 探针被系统移除后延迟重挂 */
    private val reattachRunnable = Runnable { attachProbe() }

    /**
     * Android 11+ 规定向 WindowManager 添加窗口必须使用带 display 的 Context，
     * 直接拿 Service 的 getSystemService(WINDOW_SERVICE) 会报 "Unable to add window"。
     */
    private fun obtainWindowManager(): WindowManager? {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            return try {
                createWindowContext(overlayWindowType(), null)
                    .getSystemService(Context.WINDOW_SERVICE) as WindowManager
            } catch (e: Throwable) {
                Log.w(TAG, "createWindowContext failed: ${e.message}")
                getSystemService(Context.WINDOW_SERVICE) as? WindowManager
            }
        }
        @Suppress("DEPRECATION")
        return getSystemService(Context.WINDOW_SERVICE) as? WindowManager
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        isRunning = true
        windowManager = obtainWindowManager()
        ensureChannel()
        startForegroundCompat()
        acquireWakeLock()
        scheduleWatchdog()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> {
                releaseAll()
                stopForegroundCompat()
                stopSelf()
                return START_NOT_STICKY
            }

            ACTION_WATCHDOG -> {
                // 被闹钟唤醒：确认前台通知还在、探针还挂着
                Log.d(TAG, "watchdog fired, ensuring foreground")
                startForegroundCompat()
                attachProbe()
                scheduleWatchdog()
            }

            else -> {
                startForegroundCompat()
                attachProbe()
                scheduleWatchdog()
            }
        }
        return START_STICKY
    }

    override fun onTaskRemoved(rootIntent: Intent?) {
        super.onTaskRemoved(rootIntent)
        // 任务栈被划掉：立刻重排一次闹钟，尽力自我复活
        scheduleWatchdog()
        if (canDrawOverlays()) {
            mainHandler.postDelayed({
                runCatching { start(this) }
            }, 800)
        }
    }

    override fun onDestroy() {
        isRunning = false
        releaseAll()
        super.onDestroy()
    }

    // ---------------------------------------------------------------- 悬浮窗

    private fun canDrawOverlays(): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            Settings.canDrawOverlays(this)
        } else {
            true
        }
    }

    private fun attachProbe() {
        mainHandler.removeCallbacks(reattachRunnable)

        // 用户关掉"透明探针窗口"时，只剩前台服务 + WakeLock + watchdog 三层
        if (!KeepAliveManager.isOverlayEnabled(this)) {
            detachProbe()
            Log.d(TAG, "probe disabled by user")
            return
        }

        if (!canDrawOverlays()) {
            Log.w(TAG, "overlay permission missing, probe skipped")
            return
        }

        val wm = windowManager ?: return
        if (probeView != null && probeView!!.isAttachedToWindow) return

        detachProbe()

        val density = resources.displayMetrics.density
        val size = (PROBE_SIZE_DP * density).toInt().coerceAtLeast(1)

        val params = WindowManager.LayoutParams(
            size,
            size,
            overlayWindowType(),
            // 不可聚焦、不拦截触摸、不进入安全区计算
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                    or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
                    or WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL
                    or WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS
                    or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = 0
            y = 0
            alpha = PROBE_ALPHA
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                layoutInDisplayCutoutMode =
                    WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
            }
            // 明确声明这是"工具类"覆盖层，部分 ROM 会对 utility 放行
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                title = "proxypin-keepalive-probe"
            }
        }

        val view = FrameLayout(this).apply {
            setBackgroundColor(Color.TRANSPARENT)
            // 让 View 自身也被视为"有内容绘制"，避免窗口被判空
            alpha = PROBE_ALPHA
        }

        try {
            wm.addView(view, params)
            probeView = view
            layoutParams = params
            Log.d(TAG, "probe attached type=${params.type} size=$size")
        } catch (e: Throwable) {
            // BadTokenException / WindowManagerException 都会走这里
            Log.w(TAG, "probe attach failed: ${e.message}")
            probeView = null
            layoutParams = null
            // 稍后重试，避免死循环
            mainHandler.postDelayed(reattachRunnable, 5000)
        }
    }

    private fun detachProbe() {
        val view = probeView ?: return
        val wm = windowManager
        runCatching { wm?.removeViewImmediate(view) }
        probeView = null
        layoutParams = null
    }

    private fun overlayWindowType(): Int {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
        } else {
            @Suppress("DEPRECATION")
            WindowManager.LayoutParams.TYPE_SYSTEM_ALERT
        }
    }

    // ---------------------------------------------------------------- 前台通知

    private fun ensureChannel() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val manager = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        if (manager.getNotificationChannel(CHANNEL_ID) != null) return

        val channel = NotificationChannel(CHANNEL_ID, CHANNEL_NAME, NotificationManager.IMPORTANCE_MIN).apply {
            description = "保持抓包代理后台常驻"
            setShowBadge(false)
            enableLights(false)
            enableVibration(false)
            setSound(null, null)
            lockscreenVisibility = Notification.VISIBILITY_SECRET
        }
        manager.createNotificationChannel(channel)
    }

    private fun buildNotification(): Notification {
        val launchIntent = packageManager.getLaunchIntentForPackage(packageName)
        val pendingFlags = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        } else {
            PendingIntent.FLAG_UPDATE_CURRENT
        }
        val contentIntent = launchIntent?.let {
            PendingIntent.getActivity(this, 0, it, pendingFlags)
        }

        val builder = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            Notification.Builder(this, CHANNEL_ID)
        } else {
            @Suppress("DEPRECATION")
            Notification.Builder(this)
        }

        builder.setContentTitle("ProxyPin 运行中")
            .setContentText("抓包代理与悬浮窗保活已开启")
            .setSmallIcon(android.R.drawable.stat_sys_download_done)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setShowWhen(false)

        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) {
            @Suppress("DEPRECATION")
            builder.setPriority(Notification.PRIORITY_MIN)
        }
        contentIntent?.let { builder.setContentIntent(it) }

        return builder.build()
    }

    private fun startForegroundCompat() {
        val notification = buildNotification()
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                // Android 10+ 必须声明 type。抓到 Android 14 用 specialUse，低版本用 dataSync
                val type = when {
                    Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE ->
                        ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE

                    Build.VERSION.SDK_INT >= Build.VERSION_CODES.S ->
                        ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC

                    else -> 0
                }
                if (type != 0) {
                    startForeground(NOTIFICATION_ID, notification, type)
                } else {
                    startForeground(NOTIFICATION_ID, notification)
                }
            } else {
                startForeground(NOTIFICATION_ID, notification)
            }
        } catch (e: Throwable) {
            Log.w(TAG, "foreground ensure failed: ${e.message}")
        }
    }

    private fun stopForegroundCompat() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
            stopForeground(STOP_FOREGROUND_REMOVE)
        } else {
            @Suppress("DEPRECATION")
            stopForeground(true)
        }
    }

    // ---------------------------------------------------------------- WakeLock

    private fun acquireWakeLock() {
        if (wakeLock?.isHeld == true) return
        val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
        wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "ProxyPin::KeepAlive").apply {
            setReferenceCounted(false)
            try {
                // 10 分钟自动续期，避免死锁；由 watchdog 负责再拉
                acquire(10 * 60 * 1000L)
                Log.d(TAG, "wake lock acquired")
            } catch (e: Throwable) {
                Log.w(TAG, "wake lock acquire failed: ${e.message}")
            }
        }
    }

    private fun releaseWakeLock() {
        runCatching {
            if (wakeLock?.isHeld == true) wakeLock?.release()
        }
        wakeLock = null
    }

    // ---------------------------------------------------------------- 闹钟看门狗

    private fun scheduleWatchdog() {
        val am = getSystemService(Context.ALARM_SERVICE) as android.app.AlarmManager
        val intent = Intent(this, OverlayKeepAliveService::class.java).apply {
            action = ACTION_WATCHDOG
        }
        val flags = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        } else {
            PendingIntent.FLAG_UPDATE_CURRENT
        }
        val pending = PendingIntent.getService(this, WATCHDOG_REQUEST_CODE, intent, flags)
        val triggerAt = android.os.SystemClock.elapsedRealtime() + WATCHDOG_INTERVAL_MS

        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                am.setExactAndAllowWhileIdle(android.app.AlarmManager.ELAPSED_REALTIME_WAKEUP, triggerAt, pending)
            } else {
                am.setExact(android.app.AlarmManager.ELAPSED_REALTIME_WAKEUP, triggerAt, pending)
            }
            Log.d(TAG, "watchdog scheduled in 15 min")
        } catch (e: SecurityException) {
            // Android 12+ 精确闹钟需要 SCHEDULE_EXACT_ALARM，被拒就退化成非精确
            Log.w(TAG, "exact alarm denied, fallback to inexact")
            am.setAndAllowWhileIdle(android.app.AlarmManager.ELAPSED_REALTIME_WAKEUP, triggerAt, pending)
        } catch (e: Throwable) {
            Log.w(TAG, "watchdog schedule failed: ${e.message}")
        }
    }

    // ---------------------------------------------------------------- 清理

    private fun releaseAll() {
        mainHandler.removeCallbacks(reattachRunnable)
        detachProbe()
        releaseWakeLock()
        runCatching {
            val am = getSystemService(Context.ALARM_SERVICE) as android.app.AlarmManager
            val intent = Intent(this, OverlayKeepAliveService::class.java).apply {
                action = ACTION_WATCHDOG
            }
            val flags = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            } else {
                PendingIntent.FLAG_UPDATE_CURRENT
            }
            val pending = PendingIntent.getService(this, WATCHDOG_REQUEST_CODE, intent, flags)
            am.cancel(pending)
        }
    }
}
