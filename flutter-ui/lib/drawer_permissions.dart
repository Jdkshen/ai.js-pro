part of 'main.dart';

/// One explicit action per row. A setting being open does not mean it was granted.
class _DrawerPermissions extends StatefulWidget {
  const _DrawerPermissions({
    required this.active,
    required this.packageName,
    required this.onDeviceRefresh,
    required this.onConnections,
  });

  final bool active;
  final String? packageName;
  final VoidCallback onDeviceRefresh;
  final VoidCallback onConnections;

  @override
  State<_DrawerPermissions> createState() => _DrawerPermissionsState();
}

typedef _AccessRow = (String, IconData, String);

class _DrawerPermissionsState extends State<_DrawerPermissions>
    with AutomaticKeepAliveClientMixin, WidgetsBindingObserver {
  static const _sections = <String, List<_AccessRow>>{
    '文件与显示': [
      ('storage', Icons.folder_outlined, '存储权限'),
      ('overlay', Icons.layers_outlined, '悬浮窗权限'),
      ('pip', Icons.picture_in_picture_outlined, '画中画'),
      ('install', Icons.install_mobile_outlined, '安装未知应用'),
    ],
    '通知与后台': [
      ('notifications', Icons.notifications_none_rounded, '发送通知'),
      ('promoted', Icons.notifications_active_outlined, '实况通知'),
      ('listener', Icons.mark_email_read_outlined, '读取通知'),
      ('battery', Icons.battery_saver_outlined, '忽略电池优化'),
      ('usage', Icons.bar_chart_rounded, '查看使用统计'),
    ],
    '系统与脚本': [
      ('write', Icons.tune_rounded, '修改系统设置'),
      ('apps', Icons.apps_rounded, '读取应用列表'),
      ('location', Icons.location_on_outlined, '位置信息'),
      ('microphone', Icons.mic_none_rounded, '麦克风'),
      ('phone', Icons.phone_outlined, '电话状态'),
      ('capture', Icons.screenshot_outlined, '截图与录屏'),
    ],
    '辅助授权': [
      ('adb', Icons.terminal_rounded, '内置 ADB'),
      ('shizuku', Icons.link_rounded, '外部 Shizuku'),
      ('secure', Icons.admin_panel_settings_outlined, '写入安全设置'),
    ],
  };

  @override
  bool get wantKeepAlive => true;

  late final StreamSubscription<Map<String, dynamic>> _resume;
  Map<String, String>? _states;
  Map? _backend;
  String? _opening, _failure;
  String? _hintKey, _hint;
  bool _openFailed = false;
  int _revision = 0;
  bool _loading = false;
  bool _foreground = true;
  bool get _observing => widget.active && _foreground;

  @override
  void initState() {
    super.initState();
    WidgetsBinding.instance.addObserver(this);
    _resume = LocalBridge.processResumed.listen((_) {
      if (!mounted || !_observing) return;
      widget.onDeviceRefresh();
      _refresh();
    });
    if (_observing) _refresh();
  }

  @override
  void didUpdateWidget(_DrawerPermissions oldWidget) {
    super.didUpdateWidget(oldWidget);
    if (widget.active == oldWidget.active) return;
    _visibilityChanged();
  }

  @override
  void didChangeAppLifecycleState(AppLifecycleState state) {
    // Android may skip frames between pause and resume. Don't depend on the
    // drawer rebuilding, particularly when its own service state is unchanged.
    final foreground = state == AppLifecycleState.resumed;
    if (_foreground == foreground) return;
    _foreground = foreground;
    _visibilityChanged();
  }

  void _visibilityChanged() {
    if (_observing) {
      _refresh();
    } else {
      _revision++;
    }
  }

  @override
  void dispose() {
    WidgetsBinding.instance.removeObserver(this);
    _resume.cancel();
    super.dispose();
  }

  bool _current(int revision) => mounted && _observing && revision == _revision;

  Future<void> _refresh() async {
    final revision = ++_revision;
    setState(() {
      _loading = true;
      _failure = null;
    });
    // The privileged backend is optional. Reading it must never start a service
    // or block the Android permission list.
    unawaited(_refreshBackend(revision));
    try {
      final reply = await LocalBridge.call('drawerPermissions');
      if (!_current(revision)) return;
      if (reply is! Map || !reply.containsKey('storage')) {
        throw StateError('权限状态格式异常');
      }
      final states = <String, String>{
        for (final entry in reply.entries)
          if (entry.key is String)
            entry.key as String: entry.value is String
                ? entry.value as String
                : 'unknown',
      };
      setState(() {
        _states = states;
        _failure = null;
      });
    } catch (e) {
      if (_current(revision)) {
        setState(() {
          _states = null;
          _failure = '权限状态读取失败，请点刷新重试';
        });
      }
    } finally {
      if (_current(revision)) setState(() => _loading = false);
    }
  }

  Future<void> _refreshBackend(int revision) async {
    Map? state;
    try {
      final result = await LocalBridge.call('shizukuState');
      if (result is Map &&
          result['running'] is bool &&
          result['authorized'] is bool) {
        state = result;
      }
    } catch (_) {
      // Keep the link to connection settings available when the service is off.
    }
    if (_current(revision)) setState(() => _backend = state);
  }

  bool get _internal =>
      _backend?['internalSelected'] == true ||
      _backend?['provider'] == 'internal-adb';
  bool get _backendReady =>
      _backend?['running'] == true &&
      _backend?['authorized'] == true &&
      (!_internal || _backend?['backendUid']?.toString() == '2000');
  bool get _requestShizuku =>
      !_internal &&
      _backend?['running'] == true &&
      _backend?['authorized'] == false;

  String _label(String key) {
    switch (key) {
      case 'details':
        return '';
      case 'capture':
        return '按次确认';
      case 'adb':
        if (!_internal) return '连接设置';
        if (_backend?['backendStopping'] == true) return '停止中';
        if (_backend?['backendStarting'] == true) return '连接中';
        if (_backendReady) return '已连接';
        return _backend?['backendOnDemand'] == true ? '待命' : '未连接';
      case 'shizuku':
        if (_requestShizuku) return '去授权';
        if (!_internal && _backendReady) return '已授权';
        if (_backend?['externalInstalled'] == false) return '去安装';
        return _internal || _backend == null ? '管理' : '未启动';
      default:
        return switch (_states?[key]) {
          'granted' => key == 'battery' ? '已忽略' : '已允许',
          'denied' => key == 'battery' ? '未忽略' : '未允许',
          'partial' => key == 'location' ? '大致位置' : '部分允许',
          _ => '待确认',
        };
    }
  }

  Future<void> _open(String key) async {
    if (_opening != null || !_observing) return;
    setState(() {
      _opening = key;
      _hintKey = key;
      _hint = null;
      _openFailed = false;
    });
    try {
      switch (key) {
        case 'capture':
          await _info(
            '截图与录屏',
            '脚本开始录屏或截取屏幕时，Android 会弹出确认窗口。只在信任脚本时同意。结束共享后，再次使用需要重新确认。',
          );
          return;
        case 'secure':
          await _secureInfo();
          return;
        case 'adb':
          widget.onConnections();
          return;
        case 'shizuku':
          if (_requestShizuku) {
            final reply = await LocalBridge.call('virtualDisplayControl', {
              'op': 'authorize',
            });
            final backend = _VdBackend(reply is Map ? reply : null);
            if (mounted && (!backend.connected || backend.internal)) {
              message(context, '未确认外部 Shizuku 授权，请检查连接设置');
            }
          } else {
            await LocalBridge.call('shizukuOpen');
          }
        default:
          final reply = await LocalBridge.call('drawerPermissionOpen', {
            'key': key,
          });
          if (reply is! Map || reply['opened'] != true) {
            throw StateError('无法打开权限设置');
          }
          if (mounted && reply['hint'] is String) {
            setState(() => _hint = reply['hint'] as String);
          }
      }
      if (mounted && _observing) {
        widget.onDeviceRefresh();
        unawaited(_refresh());
      }
    } catch (e) {
      if (mounted) {
        setState(() {
          _openFailed = true;
          _hint = e is PlatformException && e.message != null
              ? e.message
              : '无法打开，请在系统设置中查看该权限';
        });
      }
    } finally {
      if (mounted) setState(() => _opening = null);
    }
  }

  Future<void> _secureInfo() async {
    final package = widget.packageName;
    if (package == null ||
        !RegExp(r'^[A-Za-z0-9_]+(\.[A-Za-z0-9_]+)+$').hasMatch(package) ||
        !const ['granted', 'denied'].contains(_states?['secure'])) {
      return _info('写入安全设置', '请刷新并确认当前应用和授权状态后再操作。');
    }
    final granted = _states?['secure'] == 'granted';
    final action = granted ? '撤销授权' : '授权';
    final command =
        "adb shell pm ${granted ? 'revoke' : 'grant'} $package android.permission.WRITE_SECURE_SETTINGS";
    await _info(
      '写入安全设置',
      '此权限可修改系统安全设置，用于手动开启无障碍服务。仅在信任本应用时授权。\n\n如需$action，用已授权的电脑执行以下命令，然后返回侧栏刷新。',
      command: command,
    );
  }

  Future<void> _info(String title, String body, {String? command}) =>
      showDialog<void>(
        context: context,
        builder: (ctx) => AlertDialog(
          scrollable: true,
          title: Text(title),
          content: Column(
            crossAxisAlignment: CrossAxisAlignment.start,
            children: [
              Text(body),
              if (command != null) ...[
                const SizedBox(height: 12),
                SelectableText(
                  command,
                  style: const TextStyle(fontFamily: 'monospace', fontSize: 13),
                ),
              ],
            ],
          ),
          actions: [
            TextButton(
              onPressed: () => Navigator.pop(ctx),
              child: const Text('关闭'),
            ),
            if (command != null)
              TextButton(
                onPressed: () async {
                  try {
                    await Clipboard.setData(ClipboardData(text: command));
                    if (ctx.mounted) Navigator.pop(ctx);
                    if (mounted) message(context, '命令已复制，请在电脑上手动执行');
                  } on PlatformException {
                    if (mounted) message(context, '无法访问剪贴板，请长按命令手动复制');
                  }
                },
                child: const Text('复制命令'),
              ),
          ],
        ),
      );

  bool _visible(String key) =>
      (_states?.containsKey(key) ?? false) ||
      const ['adb', 'shizuku', 'capture'].contains(key);

  Widget _row(_AccessRow item) {
    final (key, icon, title) = item;
    final colors = Theme.of(context).colorScheme;
    final label = _label(key);
    final hint = _hintKey == key ? _hint : null;
    final active =
        _states?[key] == 'granted' ||
        (key == (_internal ? 'adb' : 'shizuku') && _backendReady);
    final status = Text(
      label,
      style: TextStyle(
        color: active ? colors.primary : colors.onSurfaceVariant,
        fontSize: 12.5,
        fontWeight: active ? FontWeight.w600 : FontWeight.w400,
        letterSpacing: 0,
      ),
    );
    return LayoutBuilder(
      builder: (context, constraints) {
        final stacked =
            label.isNotEmpty &&
            (hint != null ||
                constraints.maxWidth < 264 ||
                MediaQuery.textScalerOf(context).scale(14) > 17);
        return InkWell(
          key: ValueKey('permission-$key'),
          onTap: widget.active && _opening == null ? () => _open(key) : null,
          child: Container(
            constraints: const BoxConstraints(minHeight: 48),
            padding: const EdgeInsetsDirectional.fromSTEB(16, 7, 10, 7),
            child: Row(
              children: [
                Icon(icon, size: 20, color: colors.onSurfaceVariant),
                const SizedBox(width: 12),
                Expanded(
                  child: Column(
                    crossAxisAlignment: CrossAxisAlignment.start,
                    children: [
                      Text(
                        title,
                        style: TextStyle(
                          color: colors.onSurface,
                          fontSize: 15,
                          fontWeight: FontWeight.w500,
                          letterSpacing: 0,
                        ),
                      ),
                      if (stacked) status,
                      if (hint != null)
                        Text(
                          hint,
                          style: TextStyle(
                            color: _openFailed
                                ? colors.error
                                : colors.onSurfaceVariant,
                            fontSize: 13,
                          ),
                        ),
                    ],
                  ),
                ),
                if (!stacked) status,
                const SizedBox(width: 4),
                if (_opening == key && key != 'secure' && key != 'capture')
                  const SizedBox.square(
                    dimension: 16,
                    child: CircularProgressIndicator(strokeWidth: 1.8),
                  )
                else
                  Icon(
                    Icons.chevron_right_rounded,
                    size: 17,
                    color: colors.onSurfaceVariant,
                  ),
              ],
            ),
          ),
        );
      },
    );
  }

  @override
  Widget build(BuildContext context) {
    super.build(context);
    final colors = Theme.of(context).colorScheme;
    return Padding(
      padding: const EdgeInsets.symmetric(horizontal: 10, vertical: 4),
      child: Material(
        clipBehavior: Clip.antiAlias,
        borderRadius: BorderRadius.circular(16),
        color: Color.alphaBlend(
          colors.primary.withValues(alpha: .045),
          colors.surface,
        ),
        child: Column(
          crossAxisAlignment: CrossAxisAlignment.stretch,
          children: [
            for (final section in _sections.entries.where(
              (s) =>
                  s.key == _sections.keys.first ||
                  s.value.any((row) => _visible(row.$1)),
            )) ...[
              if (section.key != _sections.keys.first)
                Divider(
                  height: 1,
                  indent: 16,
                  endIndent: 16,
                  color: colors.outlineVariant,
                ),
              Padding(
                padding: const EdgeInsetsDirectional.only(start: 16),
                child: Row(
                  children: [
                    Expanded(
                      child: Semantics(
                        header: true,
                        child: Padding(
                          padding: const EdgeInsets.only(top: 12, bottom: 6),
                          child: Text(
                            section.key,
                            style: TextStyle(
                              fontSize: 13,
                              color: colors.primary,
                              fontWeight: FontWeight.w600,
                            ),
                          ),
                        ),
                      ),
                    ),
                    if (section.key == _sections.keys.first)
                      IconButton(
                        tooltip: '刷新权限状态',
                        onPressed:
                            _loading || !widget.active || _opening != null
                            ? null
                            : () {
                                widget.onDeviceRefresh();
                                _refresh();
                              },
                        icon: _loading
                            ? const SizedBox.square(
                                dimension: 16,
                                child: CircularProgressIndicator(
                                  strokeWidth: 2,
                                ),
                              )
                            : const Icon(Icons.refresh_rounded, size: 19),
                      ),
                  ],
                ),
              ),
              if (_failure != null && section.key == _sections.keys.first)
                Padding(
                  padding: const EdgeInsets.symmetric(horizontal: 16),
                  child: Text(
                    _failure!,
                    style: TextStyle(color: colors.error, fontSize: 13),
                  ),
                ),
              for (final item in section.value)
                if (_visible(item.$1)) _row(item),
            ],
            Divider(
              height: 1,
              indent: 16,
              endIndent: 16,
              color: colors.outlineVariant,
            ),
            _row(const ('details', Icons.info_outline_rounded, '应用详情')),
          ],
        ),
      ),
    );
  }
}
