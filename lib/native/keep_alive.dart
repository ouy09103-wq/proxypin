/*
 * 悬浮窗保活 —— Dart 侧桥接
 */
import 'dart:io';

import 'package:flutter/services.dart';

class ProxyKeepAliveStatus {
  final bool enabled;
  final bool running;
  final bool overlayEnabled;
  final bool bootStart;
  final bool canDrawOverlays;
  final bool ignoringBatteryOptimizations;
  final bool canScheduleExactAlarms;
  final bool hasAutostartSettings;
  final String romTag;
  final int sdkInt;

  const ProxyKeepAliveStatus({
    required this.enabled,
    required this.running,
    required this.overlayEnabled,
    required this.bootStart,
    required this.canDrawOverlays,
    required this.ignoringBatteryOptimizations,
    required this.canScheduleExactAlarms,
    required this.hasAutostartSettings,
    required this.romTag,
    required this.sdkInt,
  });

  factory ProxyKeepAliveStatus.fromMap(Map<dynamic, dynamic> m) => ProxyKeepAliveStatus(
        enabled: m['enabled'] as bool? ?? false,
        running: m['running'] as bool? ?? false,
        overlayEnabled: m['overlayEnabled'] as bool? ?? true,
        bootStart: m['bootStart'] as bool? ?? true,
        canDrawOverlays: m['canDrawOverlays'] as bool? ?? false,
        ignoringBatteryOptimizations: m['ignoringBatteryOptimizations'] as bool? ?? false,
        canScheduleExactAlarms: m['canScheduleExactAlarms'] as bool? ?? true,
        hasAutostartSettings: m['hasAutostartSettings'] as bool? ?? false,
        romTag: m['romTag'] as String? ?? 'AOSP',
        sdkInt: m['sdkInt'] as int? ?? 0,
      );

  /// 所有关键项都放行了才算"完全免疫"
  bool get fullyOptimized =>
      enabled &&
      running &&
      (!overlayEnabled || canDrawOverlays) &&
      ignoringBatteryOptimizations;

  ProxyKeepAliveStatus copyWith({bool? enabled, bool? running}) => ProxyKeepAliveStatus(
        enabled: enabled ?? this.enabled,
        running: running ?? this.running,
        overlayEnabled: overlayEnabled,
        bootStart: bootStart,
        canDrawOverlays: canDrawOverlays,
        ignoringBatteryOptimizations: ignoringBatteryOptimizations,
        canScheduleExactAlarms: canScheduleExactAlarms,
        hasAutostartSettings: hasAutostartSettings,
        romTag: romTag,
        sdkInt: sdkInt,
      );
}

class ProxyKeepAlive {
  static const MethodChannel _channel = MethodChannel('com.proxy/keepAlive');

  static bool get supported => Platform.isAndroid;

  /// 完整状态快照
  static Future<ProxyKeepAliveStatus> status() async {
    if (!supported) return _fallback;
    final map = await _channel.invokeMethod<Map>('status');
    return ProxyKeepAliveStatus.fromMap(map ?? const {});
  }

  /// VPN 开抓时调用：只在用户已开启保活开关时才真正拉起
  static Future<bool> ensure() async =>
      supported ? (await _channel.invokeMethod<bool>('ensure') ?? false) : false;

  /// VPN 停抓时调用：释放服务但不改动用户开关
  static Future<bool> release() async =>
      supported ? (await _channel.invokeMethod<bool>('release') ?? false) : false;

  static Future<bool> isEnabled() async =>
      supported ? (await _channel.invokeMethod<bool>('isEnabled') ?? false) : false;

  static Future<bool> setEnabled(bool enabled) async =>
      supported ? (await _channel.invokeMethod<bool>('setEnabled', {'enabled': enabled}) ?? false) : false;

  static Future<bool> isRunning() async =>
      supported ? (await _channel.invokeMethod<bool>('isRunning') ?? false) : false;

  static Future<bool> start() async =>
      supported ? (await _channel.invokeMethod<bool>('start') ?? false) : false;

  static Future<bool> stop() async =>
      supported ? (await _channel.invokeMethod<bool>('stop') ?? false) : false;

  static Future<bool> isOverlayEnabled() async =>
      supported ? (await _channel.invokeMethod<bool>('isOverlayEnabled') ?? true) : false;

  static Future<void> setOverlayEnabled(bool enabled) async {
    if (!supported) return;
    await _channel.invokeMethod('setOverlayEnabled', {'enabled': enabled});
  }

  static Future<bool> isBootStartEnabled() async =>
      supported ? (await _channel.invokeMethod<bool>('isBootStartEnabled') ?? true) : false;

  static Future<void> setBootStartEnabled(bool enabled) async {
    if (!supported) return;
    await _channel.invokeMethod('setBootStartEnabled', {'enabled': enabled});
  }

  // ---------------------------------------------------------- 权限引导

  static Future<bool> canDrawOverlays() async =>
      supported ? (await _channel.invokeMethod<bool>('canDrawOverlays') ?? false) : true;

  static Future<bool> requestOverlayPermission() async =>
      supported ? (await _channel.invokeMethod<bool>('requestOverlayPermission') ?? false) : false;

  static Future<bool> isIgnoringBatteryOptimizations() async => supported
      ? (await _channel.invokeMethod<bool>('isIgnoringBatteryOptimizations') ?? false)
      : true;

  static Future<bool> requestIgnoreBatteryOptimization() async => supported
      ? (await _channel.invokeMethod<bool>('requestIgnoreBatteryOptimization') ?? false)
      : false;

  static Future<bool> requestExactAlarmPermission() async =>
      supported ? (await _channel.invokeMethod<bool>('requestExactAlarmPermission') ?? false) : false;

  static Future<bool> requestNotificationSettings() async =>
      supported ? (await _channel.invokeMethod<bool>('requestNotificationSettings') ?? false) : false;

  static Future<bool> openAutostartSettings() async =>
      supported ? (await _channel.invokeMethod<bool>('openAutostartSettings') ?? false) : false;

  static Future<String> romTag() async =>
      supported ? (await _channel.invokeMethod<String>('romTag') ?? 'AOSP') : 'AOSP';

  static const ProxyKeepAliveStatus _fallback = ProxyKeepAliveStatus(
    enabled: false,
    running: false,
    overlayEnabled: false,
    bootStart: false,
    canDrawOverlays: true,
    ignoringBatteryOptimizations: true,
    canScheduleExactAlarms: true,
    hasAutostartSettings: false,
    romTag: 'AOSP',
    sdkInt: 0,
  );
}
