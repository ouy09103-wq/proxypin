import 'package:flutter/material.dart';
import 'package:flutter_toastr/flutter_toastr.dart';
import 'package:proxypin/native/keep_alive.dart';

/// 悬浮窗保活设置页
class MobileKeepAlive extends StatefulWidget {
  const MobileKeepAlive({super.key});

  @override
  State<StatefulWidget> createState() => _MobileKeepAliveState();
}

class _MobileKeepAliveState extends State<MobileKeepAlive> with WidgetsBindingObserver {
  ProxyKeepAliveStatus? _status;
  bool _loading = true;

  @override
  void initState() {
    super.initState();
    WidgetsBinding.instance.addObserver(this);
    _refresh();
  }

  @override
  void dispose() {
    WidgetsBinding.instance.removeObserver(this);
    super.dispose();
  }

  /// 从系统页面返回时刷新权限状态
  @override
  void didChangeAppLifecycleState(AppLifecycleState state) {
    if (state == AppLifecycleState.resumed) _refresh();
  }

  Future<void> _refresh() async {
    if (!ProxyKeepAlive.supported) {
      if (mounted) setState(() => _loading = false);
      return;
    }
    try {
      final s = await ProxyKeepAlive.status();
      if (mounted) {
        setState(() {
          _status = s;
          _loading = false;
        });
      }
    } catch (_) {
      if (mounted) setState(() => _loading = false);
    }
  }

  void _toast(String msg) {
    FlutterToastr.show(msg, context, duration: FlutterToastr.lengthShort, position: FlutterToastr.bottom);
  }

  @override
  Widget build(BuildContext context) {
    final theme = Theme.of(context);
    final divider = theme.dividerColor.withValues(alpha: 0.18);

    return Scaffold(
      appBar: AppBar(title: const Text('悬浮窗保活')),
      body: _loading
          ? const Center(child: CircularProgressIndicator())
          : ListView(
              padding: const EdgeInsets.symmetric(vertical: 8),
              children: [
                _header(theme),
                _sectionTitle('核心开关', theme),
                SwitchListTile(
                  title: const Text('启用悬浮窗保活'),
                  subtitle: const Text('挂一个透明探针窗口，阻止系统冻结进程'),
                  value: _status?.enabled ?? false,
                  onChanged: (v) async {
                    final s = await ProxyKeepAlive.setEnabled(v);
                    await _refresh();
                    _toast(s ? '保活已开启' : '保活已关闭');
                  },
                  secondary: const Icon(Icons.layers_outlined),
                ),
                SwitchListTile(
                  title: const Text('透明探针窗口'),
                  subtitle: const Text('1dp 不可见覆盖层；关闭后只剩前台服务保活'),
                  value: _status?.overlayEnabled ?? true,
                  onChanged: (v) async {
                    await ProxyKeepAlive.setOverlayEnabled(v);
                    await _refresh();
                  },
                  secondary: const Icon(Icons.crop_square),
                ),
                SwitchListTile(
                  title: const Text('开机自动启动'),
                  subtitle: const Text('重启后延迟拉起保活服务'),
                  value: _status?.bootStart ?? true,
                  onChanged: (v) async {
                    await ProxyKeepAlive.setBootStartEnabled(v);
                    await _refresh();
                  },
                  secondary: const Icon(Icons.restart_alt),
                ),
                const Divider(height: 24),
                _sectionTitle('必要权限', theme),
                _permTile(
                  icon: Icons.picture_in_picture_alt_outlined,
                  title: '悬浮窗权限',
                  desc: '不授权则探针无法创建，保活强度大幅下降',
                  granted: _status?.canDrawOverlays ?? false,
                  onTap: () async {
                    await ProxyKeepAlive.requestOverlayPermission();
                    _toast('请在系统页面允许"显示在其他应用上层"');
                  },
                ),
                _permTile(
                  icon: Icons.battery_saver_outlined,
                  title: '忽略电池优化',
                  desc: '授予后系统不会在息屏时杀掉后台进程',
                  granted: _status?.ignoringBatteryOptimizations ?? false,
                  onTap: () async {
                    await ProxyKeepAlive.requestIgnoreBatteryOptimization();
                    _toast('请在弹窗中选择"允许"');
                  },
                ),
                _permTile(
                  icon: Icons.alarm_outlined,
                  title: '精确闹钟',
                  desc: '看门狗每 15 分钟自检；不授权会退化为非精确闹钟',
                  granted: _status?.canScheduleExactAlarms ?? true,
                  onTap: () async {
                    await ProxyKeepAlive.requestExactAlarmPermission();
                    _toast('请在系统页面允许"闹钟和提醒"');
                  },
                ),
                _permTile(
                  icon: Icons.notifications_outlined,
                  title: '通知权限',
                  desc: '前台服务通知被关闭会降低进程优先级',
                  granted: true,
                  onTap: () => ProxyKeepAlive.requestNotificationSettings(),
                  actionText: '去设置',
                ),
                const Divider(height: 24),
                _sectionTitle('厂商自启动 ${_status?.romTag ?? ''}', theme),
                ListTile(
                  leading: const Icon(Icons.rocket_launch_outlined),
                  title: const Text('打开自启动管理'),
                  subtitle: Text(
                    _status?.hasAutostartSettings == true
                        ? '已识别 ${_status?.romTag}，直接跳转到对应管理页'
                        : '未找到厂商管理页，将退到应用详情页手动查找',
                  ),
                  trailing: const Icon(Icons.chevron_right),
                  onTap: () async {
                    final ok = await ProxyKeepAlive.openAutostartSettings();
                    if (!ok) _toast('没有可跳转的系统页面');
                  },
                ),
                _sectionTitle('运行状态', theme),
                _kv('保活服务', (_status?.running ?? false) ? '运行中' : '已停止'),
                _kv('系统版本', 'SDK ${_status?.sdkInt ?? 0}'),
                _kv('综合免疫', (_status?.fullyOptimized ?? false) ? '全部就绪' : '仍有项目未配置'),
                const SizedBox(height: 12),
                Padding(
                  padding: const EdgeInsets.symmetric(horizontal: 16),
                  child: OutlinedButton.icon(
                    icon: const Icon(Icons.refresh),
                    label: const Text('刷新状态'),
                    onPressed: _refresh,
                  ),
                ),
                const SizedBox(height: 32),
              ],
            ),
    );
  }

  Widget _header(ThemeData theme) => Padding(
        padding: const EdgeInsets.fromLTRB(16, 8, 16, 4),
        child: Container(
          padding: const EdgeInsets.all(14),
          decoration: BoxDecoration(
            color: theme.colorScheme.primaryContainer.withValues(alpha: 0.35),
            borderRadius: BorderRadius.circular(12),
            border: Border.all(color: theme.dividerColor.withValues(alpha: 0.15)),
          ),
          child: Row(
            crossAxisAlignment: CrossAxisAlignment.start,
            children: [
              Icon(Icons.info_outline, size: 18, color: theme.colorScheme.primary),
              const SizedBox(width: 10),
              const Expanded(
                child: Text(
                  '保活开启后，ProxyPin 会在锁屏、切后台、划掉任务栈时继续抓包。'
                  '建议把下面四项权限全部放行，否则国产 ROM 仍可能中断。',
                  style: TextStyle(fontSize: 12.5, height: 1.5),
                ),
              ),
            ],
          ),
        ),
      );

  Widget _sectionTitle(String text, ThemeData theme) => Padding(
        padding: const EdgeInsets.fromLTRB(16, 14, 16, 4),
        child: Text(
          text,
          style: theme.textTheme.labelMedium?.copyWith(
            color: theme.colorScheme.primary,
            fontWeight: FontWeight.w600,
            letterSpacing: 0.4,
          ),
        ),
      );

  Widget _permTile({
    required IconData icon,
    required String title,
    required String desc,
    required bool granted,
    required VoidCallback onTap,
    String actionText = '去授权',
  }) =>
      ListTile(
        leading: Icon(icon),
        title: Row(
          children: [
            Flexible(child: Text(title)),
            const SizedBox(width: 8),
            Icon(
              granted ? Icons.check_circle : Icons.error_outline,
              size: 16,
              color: granted ? Colors.green : Colors.orange,
            ),
          ],
        ),
        subtitle: Text(desc, style: const TextStyle(fontSize: 12)),
        trailing: granted
            ? const Text('已授权', style: TextStyle(fontSize: 12, color: Colors.green))
            : Text(actionText, style: const TextStyle(fontSize: 12)),
        onTap: granted ? null : onTap,
      );

  Widget _kv(String k, String v) => Padding(
        padding: const EdgeInsets.symmetric(horizontal: 16, vertical: 6),
        child: Row(
          mainAxisAlignment: MainAxisAlignment.spaceBetween,
          children: [
            Text(k, style: const TextStyle(fontSize: 13)),
            Text(v, style: TextStyle(fontSize: 13, color: Theme.of(context).colorScheme.primary)),
          ],
        ),
      );
}