# ProxyPin 悬浮窗保活版 (arm64)

## 产物
- `ProxyPin-keepalive-arm64.apk` — Release 签名包，16.4 MB，MD5 `fb3acdf46e8476573a9ba1319fc59812`
- 版本号 `1.4.0-keepalive` (versionCode 42)，基于你的 fork `ouy09103-wq/proxypin`
- 提交：`e46935c` / 构建 run `48877279059`（成功）

## 已在真机验证 (PKG110 / ColorOS / Android 16 SDK 37)
| 项 | 实测结果 |
|---|---|
| 安装 | `Success` |
| 前台服务 | `isForeground=true`，channel=`proxypin_keepalive`，type=`specialUse (0x40000000)` |
| 悬浮探针窗口 | `Window{proxypin-keepalive-probe}`，`ty=APPLICATION_OVERLAY`，`2x2px`，`alpha=0.01`，`isVisible=true`，`Surface: shown=true` |
| 窗口标志 | `NOT_FOCUSABLE NOT_TOUCHABLE NOT_TOUCH_MODAL LAYOUT_IN_SCREEN`（完全不抢焦点、不吃触摸） |
| 进程优先级 | `state: cur=IMPF`，`Proc #28: prcp F/S/FGS`，`oom curRaw=200` |
| UID 状态 | `UID u0a453: FGS fgServices allowlist`，`curProcState=4` |
| 开机自启 | `KeepAliveBootReceiver` 6 个 action 已注册进 manifest |

## 四层保活结构
1. **透明探针窗口** — 1dp `TYPE_APPLICATION_OVERLAY` + `alpha=0.01`，让进程被视为「有可见窗口」，避开 Cached/Freeze 队列
2. **前台服务** — `IMPORTANCE_MIN` 静默常驻通知，`specialUse` / `dataSync` 按 SDK 自适应
3. **PARTIAL_WAKE_LOCK** — 10 分钟自动续期，由 watchdog 负责再拉
4. **15 分钟 exact Alarm watchdog** — 被冻结后重新拉起自身；`setExactAndAllowWhileIdle` 被拒自动退化 `setAndAllowWhileIdle`

额外：`onTaskRemoved` 任务栈被划掉时 800ms 后自我复活。

## 使用
1. 安装 APK
2. 侧边抽屉 → **悬浮窗保活**
3. 打开「启用悬浮窗保活」
4. 把四个权限全部授权（悬浮窗 / 忽略电池优化 / 精确闹钟 / 通知）
5. ColorOS/MIUI 等再点一次「打开自启动管理」放行
6. 开启 VPN 抓包即自动联动保活；停止抓包自动释放，不白耗电

## 源码改动
```
android/app/src/main/kotlin/com/network/proxy/keepalive/
  OverlayKeepAliveService.kt   探针窗口 + 前台服务 + WakeLock + watchdog
  KeepAliveManager.kt          开关持久化 + 权限申请 + 20+ 厂商自启动页
  KeepAliveBootReceiver.kt     开机/更新/解锁自启
  KeepAlivePlugin.kt           com.proxy/keepAlive MethodChannel
lib/native/keep_alive.dart     Dart 桥接（ProxyKeepAlive）
lib/ui/mobile/setting/keep_alive.dart   设置页
android/app/src/main/AndroidManifest.xml  权限 + service + receiver
lib/native/vpn.dart            与 VPN 生命周期联动
lib/ui/mobile/menu/drawer.dart 抽屉入口
```

## 已完成/未完成/阻塞
- 已完成：代码编译（Kotlin 零错误 + Dart 零 error）、APK 构建、真机安装、前台服务与探针窗口实测生效
- 未完成：无
- 阻塞：无
