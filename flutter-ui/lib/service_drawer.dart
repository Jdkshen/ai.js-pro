part of 'main.dart';

// The drawer and the device page use the same permission snapshot. A native
// event only invalidates the snapshot. Only an explicit tap may enable a service.
mixin _DevicePermissions<T extends StatefulWidget> on State<T> {
  static const _settings = 'accessibilitySettings';
  Map<String, dynamic>? device;
  String? deviceError;
  final permissionErrors = <String, String>{};
  final openingPermissions = <String>{};
  bool requestingShizuku = false;
  bool _disablingAccessibility = false;
  bool? _failedAccessibilityTarget;
  Future<bool>? _readingDevice;
  int _deviceRevision = 0;
  late final StreamSubscription<Map<String, dynamic>> _accessibilityEvents;

  bool get observing;
  bool get accessibilityBusy =>
      requestingShizuku || _disablingAccessibility ||
      openingPermissions.contains(_settings);
  bool get accessibilityReadable =>
      deviceError == null && device?['accessibilityEnabled'] is bool &&
      device?['accessibilitySettingsReadable'] != false;
  bool get accessibilityConnected =>
      accessibilityReadable && device?['accessibilityEnabled'] == true &&
      device?['accessibilityConnected'] == true;
  bool get _accessibilityDisconnected =>
      accessibilityReadable && device?['accessibilityEnabled'] == false &&
      device?['accessibilityConnected'] == false;
  // A configured but unbound service must still be switchable off. Likewise
  // a lingering connection is not a confirmed shutdown.
  bool get accessibilitySwitchOn => device?['accessibilityEnabled'] == true ||
      device?['accessibilityConnected'] == true ||
      ((_disablingAccessibility || _failedAccessibilityTarget == false) &&
          !_accessibilityDisconnected);
  bool get secureSettingsGranted =>
      deviceError == null && device?['hasSecureSettingsPermission'] == true;
  bool get accessibilityAdbOnDemand => device?['accessibilityAdbOnDemand'] == true;
  bool get mayEnableAccessibility => accessibilityReadable &&
      (secureSettingsGranted || device?['shizukuAuthorized'] == true ||
          accessibilityAdbOnDemand);

  String get accessibilityLabel {
    if (_disablingAccessibility) return '正在关闭并确认断开…';
    if (requestingShizuku) return '正在启用并确认连接…';
    if (!accessibilityReadable) return '权限状态未确认 · 点击打开系统设置';
    if (accessibilityConnected) return '已连接 · 拨动开关关闭';
    if (device?['accessibilityEnabled'] == true) {
      return device?['accessibilityConnected'] == false
          ? '系统已开启 · 服务未连接'
          : '系统已开启 · 连接待确认';
    }
    if (accessibilitySwitchOn) return '尚未确认服务断开 · 点击检查系统设置';
    if (mayEnableAccessibility) {
      if (secureSettingsGranted) return 'ADB 已授权 · 拨动开关一键开启';
      if (accessibilityAdbOnDemand && device?['shizukuAuthorized'] != true) {
        return '内置 ADB 待命 · 拨动开关连接并开启';
      }
      return 'Shizuku / ADB 已授权 · 一键开启';
    }
    return '未启用 · 点击打开系统设置';
  }

  @override
  void initState() {
    super.initState();
    _accessibilityEvents = LocalBridge.accessibilityState.listen((_) {
      if (mounted && observing) refreshDevice(fresh: true);
    });
  }

  @override
  void dispose() {
    _accessibilityEvents.cancel();
    super.dispose();
  }

  // A poll already in flight must not undo a confirmed action, resume, or
  // native state change. Concurrent passive polls still share one request.
  Future<bool> refreshDevice({bool fresh = false}) {
    if (!observing) return Future.value(false);
    if (!fresh && _readingDevice != null) return _readingDevice!;
    final revision = ++_deviceRevision;
    final request = _readDevice(revision);
    _readingDevice = request;
    request.whenComplete(() {
      if (identical(_readingDevice, request)) _readingDevice = null;
    });
    return request;
  }

  Future<bool> _readDevice(int revision) async {
    try {
      final reply = await LocalBridge.call('deviceState');
      if (reply is! Map ||
          ['accessibilityEnabled', 'overlayGranted', 'storageGranted']
              .any((key) => reply[key] is! bool)) {
        throw StateError('系统授权状态格式异常');
      }
      if (!mounted || revision != _deviceRevision) return false;
      final next = Map<String, dynamic>.from(reply);
      if (deviceError == null &&
          _failedAccessibilityTarget == null &&
          mapEquals(device, next)) {
        return true;
      }
      setState(() {
        device = next;
        deviceError = null;
        if (_failedAccessibilityTarget == true && accessibilityConnected ||
            _failedAccessibilityTarget == false && _accessibilityDisconnected) {
          permissionErrors.remove(_settings);
          _failedAccessibilityTarget = null;
        }
      });
      return true;
    } catch (e) {
      if (mounted && revision == _deviceRevision && deviceError != BridgeCall.readable(e)) {
        setState(() => deviceError = BridgeCall.readable(e));
      }
      return false;
    }
  }

  Future<void> permission(String method) async {
    if (openingPermissions.contains(method) ||
        method == _settings && accessibilityBusy) return;
    setState(() {
      openingPermissions.add(method);
      permissionErrors.remove(method);
    });
    try {
      await LocalBridge.call(method);
      if (mounted && observing) await refreshDevice(fresh: true);
    } catch (e) {
      if (mounted) {
        setState(() => permissionErrors[method] = BridgeCall.readable(e));
        message(context, BridgeCall.readable(e));
      }
    } finally {
      if (mounted) setState(() => openingPermissions.remove(method));
    }
  }

  void changeAccessibility(bool enable) {
    if (accessibilityBusy || !observing) return;
    if (!enable || mayEnableAccessibility) {
      _setAccessibility(enable, authorizedOnly: true);
    } else {
      permission(_settings);
    }
  }

  void acceptAccessibilityReply(Map<String, dynamic> reply) {}

  Future<void> enableAccessibilityWithShizuku() =>
      _setAccessibility(true, authorizedOnly: false);

  Future<void> _setAccessibility(bool enable, {required bool authorizedOnly}) async {
    if (accessibilityBusy || !observing) return;
    setState(() {
      requestingShizuku = enable;
      _disablingAccessibility = !enable;
      _failedAccessibilityTarget = null;
      permissionErrors.remove(_settings);
    });
    try {
      final reply = enable
          ? await LocalBridge.call('shizukuEnableAccessibility', {
              if (authorizedOnly) 'authorizedOnly': true,
            })
          : await LocalBridge.call('disableAccessibility');
      if (!mounted) return;
      if (reply is! Map) throw StateError('无障碍操作结果格式异常');
      if (enable) acceptAccessibilityReply(Map<String, dynamic>.from(reply));
      final refreshed = await refreshDevice(fresh: true);
      if (!mounted || !observing) return;
      if (reply['phase'] != 'success' || reply['busy'] == true) {
        final hint = reply['hint']?.toString() ?? '尚未确认无障碍请求';
        throw enable ? hint : '$hint。可点击无障碍服务一行，在系统设置中关闭';
      }
      if (!refreshed && _readingDevice != null) await _readingDevice;
      if (!enable && !_accessibilityDisconnected) {
        throw '尚未确认服务已断开，可点击无障碍服务一行，在系统设置中关闭';
      }
      if (enable && !accessibilityConnected) {
        throw '尚未确认无障碍服务已连接，请检查系统设置';
      }
    } catch (e) {
      if (mounted && observing) {
        setState(() {
          _failedAccessibilityTarget = enable;
          permissionErrors[_settings] = BridgeCall.readable(e);
        });
        message(context, BridgeCall.readable(e));
      }
    } finally {
      if (mounted) {
        setState(() {
          requestingShizuku = false;
          _disablingAccessibility = false;
        });
      }
    }
  }
}

class ServiceDrawer extends StatefulWidget {
  final bool active;
  final String root;
  final ValueChanged<bool> onTheme;
  final VoidCallback openWorkspace;
  final ValueChanged<int> onTab;
  final void Function(Widget) openPage;
  const ServiceDrawer(
      {Key? key,
      required this.active,
      required this.root,
      required this.onTheme,
      required this.openWorkspace,
      required this.onTab,
      required this.openPage})
      : super(key: key);
  @override
  State<ServiceDrawer> createState() => _ServiceDrawerState();
}

class _ServiceDrawerState extends State<ServiceDrawer>
    with WidgetsBindingObserver, _DevicePermissions<ServiceDrawer> {
  Map<String, dynamic>? state;
  String? error, operationError;
  Timer? timer;
  Future<bool>? reading;
  bool foreground = true, pending = false;
  bool? target;
  bool? failedTarget;
  int mcpStateRevision = 0;
  // 抽屉"开发"组：对齐原版的远程调试链路（允许远程调试 → 主动连接电脑）。
  // remoteDebug 是原厂调试服务器（MODE_LISTENING）的真实监听状态；
  // 本地 drawerPreferences 只在桥的状态读不到时作为回退。
  bool remoteDebug = false, keepScreenOn = false, devPluginTipDismissed = false;
  bool debugServerKnown = false, debugServerPending = false;
  // computerPluginState 里的状态机：抽屉直接显示 ServerState/ClientState，
  // 不用再点开“主动连接电脑”才知道连接结果。
  ComputerServerState? debugServerState;
  ComputerClientState? debugClientState;
  String? debugProtocol;
  List<String> debugDiscovery = const [];
  bool debugClientKnown = false;
  Future<bool>? readingDebugServer;
  bool debugExpanded = false, permissionsExpanded = false;

  bool get observing => widget.active && foreground;

  bool get mcpRunning => state?['running'] == true;

  bool get mcpStale =>
      state?['stale'] == true || state?['state'] == 'stale';

  bool get mcpLiveRunning => state?['liveRunning'] == true;

  int get mcpPort {
    final value = state?['port'];
    if (value is num) {
      final parsed = value.toInt();
      if (parsed > 0) return parsed;
    }
    return _mcpDefaultPort;
  }

  @override
  void initState() {
    super.initState();
    WidgetsBinding.instance.addObserver(this);
    observe();
    loadDrawerPreferences();
  }

  @override
  void didUpdateWidget(ServiceDrawer old) {
    super.didUpdateWidget(old);
    if (old.active != widget.active) observe();
  }

  @override
  void didChangeAppLifecycleState(AppLifecycleState value) {
    foreground = value == AppLifecycleState.resumed;
    observe();
  }

  void observe() {
    timer?.cancel();
    if (!observing) return;
    refresh();
    refreshDevice(fresh: true);
    refreshDebugServer();
    timer = Timer.periodic(const Duration(seconds: 2), (_) {
      if (!pending) refresh();
      refreshDevice();
      // 官方插件从后台重连后，抽屉打开期间也要跟上真实调试服务器状态；
      // refreshDebugServer 自带 observing/readingDebugServer 去重，
      // 启停命令未确认时不读，避免和 setRemoteDebug 的乐观状态争抢。
      if (!debugServerPending) refreshDebugServer();
    });
  }

  @override
  void dispose() {
    timer?.cancel();
    WidgetsBinding.instance.removeObserver(this);
    super.dispose();
  }

  Future<bool> refresh() {
    if (reading != null) return reading!;
    if (!observing) return Future.value(false);
    final request = readState();
    reading = request;
    request.whenComplete(() {
      if (identical(reading, request)) reading = null;
    });
    return request;
  }

  DateTime? lastExitPressed;

  Future<void> exitApplication() async {
    final now = DateTime.now();
    if (lastExitPressed == null ||
        now.difference(lastExitPressed!) > const Duration(seconds: 2)) {
      lastExitPressed = now;
      message(context, '再按一次退出应用');
      return;
    }
    try {
      await LocalBridge.call('exitApp');
    } catch (error) {
      if (mounted) message(context, '退出失败：${BridgeCall.readable(error)}');
    }
  }

  Future<void> loadDrawerPreferences() async {
    try {
      final reply = await LocalBridge.call('drawerPreferences');
      if (!mounted || reply is! Map) return;
      setState(() {
        // 桥的调试服务器状态优先；本地偏好只在状态尚未读到时作回退。
        if (!debugServerKnown) remoteDebug = reply['remoteDebug'] == true;
        keepScreenOn = reply['keepScreenOn'] == true;
        devPluginTipDismissed = reply['devPluginTipDismissed'] == true;
      });
      await LocalBridge.call('keepScreenOn', {'enabled': keepScreenOn});
    } catch (_) {
      // 读取失败保持默认关闭，不影响抽屉其它功能
    }
  }

  Future<void> saveDrawerPreferences() async {
    try {
      await LocalBridge.call('drawerPreferences', {
        'value': {
          'remoteDebug': remoteDebug,
          'keepScreenOn': keepScreenOn,
          'devPluginTipDismissed': devPluginTipDismissed
        }
      });
    } catch (error) {
      if (mounted) message(context, '抽屉设置保存失败：${BridgeCall.readable(error)}');
    }
  }

  /// 原厂调试服务器是否在监听。新桥同时提供 debugServerListening 与 listening，
  /// 优先采用前者，兼容只返回 listening 的旧桥。
  bool? debugListening(Map<String, dynamic> value) {
    final fresh = value['debugServerListening'];
    if (fresh is bool) return fresh;
    final state = computerServerStateOf(value);
    if (state != ComputerServerState.unknown) {
      return state == ComputerServerState.listening;
    }
    final legacy = value['listening'];
    return legacy is bool ? legacy : null;
  }

  Future<bool> refreshDebugServer() {
    if (readingDebugServer != null) return readingDebugServer!;
    if (!observing) return Future.value(false);
    final request = readDebugServer();
    readingDebugServer = request;
    request.whenComplete(() {
      if (identical(readingDebugServer, request)) readingDebugServer = null;
    });
    return request;
  }

  Future<bool> readDebugServer() async {
    try {
      final reply = await LocalBridge.call('computerPluginState');
      if (reply is! Map) throw StateError('调试服务状态格式异常');
      final value = Map<String, dynamic>.from(reply);
      final listening = debugListening(value);
      if (listening == null) throw StateError('调试服务状态格式异常');
      final clientKnown = value['clientStateKnown'] == true;
      if (!mounted) return false;
      final server = computerServerStateOf(value);
      final client = computerClientStateOf(value);
      final protocol = computerProtocolTypeOf(value);
      final discovery = computerDiscoveryMethodsOf(value);
      if (debugServerKnown &&
          (debugServerPending || remoteDebug == listening) &&
          debugServerState == server &&
          debugClientKnown == clientKnown &&
          debugClientState == client &&
          debugProtocol == protocol &&
          mapEquals(debugDiscovery.asMap(), discovery.asMap())) {
        return true;
      }
      setState(() {
        debugServerKnown = true;
        debugServerState = server;
        debugClientKnown = clientKnown;
        debugClientState = client;
        debugProtocol = protocol;
        debugDiscovery = discovery;
        // 开关命令还在路上时，别用轮询结果覆盖乐观状态。
        if (!debugServerPending) remoteDebug = listening;
      });
      return true;
    } catch (_) {
      // 读不到时保留本地偏好里的值，不影响抽屉其它功能。
      return false;
    }
  }

  /// 「允许远程调试」= 真正启停原厂调试服务器（MODE_LISTENING，mode 2）。
  Future<void> setRemoteDebug(bool value) async {
    if (debugServerPending) return;
    final previous = remoteDebug;
    setState(() {
      remoteDebug = value;
      debugServerPending = true;
    });
    try {
      final reply = await LocalBridge.call(
          'computerPluginSet', {'mode': 2, 'enabled': value});
      if (reply is! Map) throw StateError('远程调试服务状态未确认');
      final stateValue = Map<String, dynamic>.from(reply);
      final listening = debugListening(stateValue);
      if (!mounted) return;
      setState(() {
        debugServerKnown = true;
        debugServerState = computerServerStateOf(stateValue);
        debugProtocol = computerProtocolTypeOf(stateValue);
        debugDiscovery = computerDiscoveryMethodsOf(stateValue);
        debugClientKnown = stateValue['clientStateKnown'] == true;
        debugClientState = computerClientStateOf(stateValue);
        remoteDebug = listening ?? value;
      });
      if (listening != null && listening != value) {
        message(context, value ? '远程调试服务未能启动，请重试' : '远程调试服务尚未停止，请刷新重试');
      }
      await saveDrawerPreferences();
    } catch (e) {
      if (mounted) {
        setState(() => remoteDebug = previous);
        message(context, '远程调试${value ? '开启' : '关闭'}失败：${BridgeCall.readable(e)}');
      }
    } finally {
      if (mounted) setState(() => debugServerPending = false);
    }
  }

  Future<void> setKeepScreenOn(bool value) async {
    setState(() => keepScreenOn = value);
    await LocalBridge.call('keepScreenOn', {'enabled': value});
    await saveDrawerPreferences();
  }

  Future<void> showDevPluginTips() async {
    if (devPluginTipDismissed) {
      message(context, '已设置不再提示 AI.js Pro VS Code 扩展介绍');
      return;
    }
    final choice = await showDialog<String>(
        context: context,
        builder: (dialog) => AlertDialog(
                title: const Text('AI.js Pro VS Code 扩展'),
                content: const SingleChildScrollView(
                    child: Text('在 VS Code 中安装并启用 AI.js Pro 扩展后，可以：\n'
                        '🔗 连接手机，查看设备状态\n'
                        '📁 浏览、同步手机脚本文件\n'
                        '🖥 打开手机终端并执行命令\n'
                        '⚡ 配合 MCP 使用脚本、文件和任务工具')),
                actions: [
                  TextButton(
                      onPressed: () => Navigator.pop(dialog, 'never'),
                      child: const Text('不再提示')),
                  TextButton(
                      onPressed: () => Navigator.pop(dialog, 'docs'),
                      child: const Text('查看连接教程'))
                ]));
    if (!mounted) return;
    if (choice == 'never') {
      setState(() => devPluginTipDismissed = true);
      await saveDrawerPreferences();
    } else if (choice == 'docs') {
      page(const GuidePage());
    }
  }

  void acceptMcpState(Map<String, dynamic> value) {
    // 侧栏只显示这些字段。心跳时间变化无需重建，错误恢复仍要更新。
    final current = state;
    if (current != null &&
        error == null &&
        failedTarget == null &&
        const ['running', 'port', 'stale', 'state', 'liveRunning', 'error']
            .every((key) => current[key] == value[key])) {
      return;
    }
    setState(() {
      state = value;
      error = null;
      if (failedTarget != null && _mcpSwitchOnOf(value) == failedTarget) {
        operationError = null;
        failedTarget = null;
      }
    });
  }

  Future<bool> readState() async {
    final revision = mcpStateRevision;
    try {
      final value = _mcpStateOf(await LocalBridge.call('mcpState', {'brief': true}));
      if (!mounted || revision != mcpStateRevision) return false;
      acceptMcpState(value);
      return true;
    } catch (e) {
      if (mounted && revision == mcpStateRevision && error != BridgeCall.readable(e)) {
        setState(() => error = BridgeCall.readable(e));
      }
      return false;
    }
  }

  /// Shows or hides the script control button. The floating window is owned by
  /// the original runtime receiver, so the bridge broadcasts to it; there is no
  /// way to create it from Dart.
  Future<void> setFloatingWindow(bool value) async {
    const action = 'floatingWindow';
    if (openingPermissions.contains(action)) return;
    setState(() {
      openingPermissions.add(action);
      permissionErrors.remove(action);
    });
    try {
      final reply = await LocalBridge.call(action, {'enabled': value});
      if (mounted && observing) await refreshDevice(fresh: true);
      if (mounted && reply is Map && reply['granted'] == false) {
        message(context, '请先授予悬浮窗权限');
      }
    } catch (e) {
      if (mounted) {
        setState(() => permissionErrors[action] = BridgeCall.readable(e));
        message(context, BridgeCall.readable(e));
      }
    } finally {
      if (mounted) setState(() => openingPermissions.remove(action));
    }
  }

  Future<void> toggleMcp(bool value) async {
    if (pending || error != null || state?['running'] is! bool) return;
    mcpStateRevision++;
    setState(() {
      pending = true;
      target = value;
      operationError = null;
      failedTarget = null;
    });
    try {
      final confirmed = _mcpStateOf(await LocalBridge.call('mcpSet', {
        'enabled': value,
        'brief': true,
      }));
      if (!mounted) return;
      acceptMcpState(confirmed);
      _checkMcpTarget(confirmed, value);
    } catch (e) {
      if (mounted) {
        setState(() {
          operationError = BridgeCall.readable(e);
          failedTarget = value;
        });
        if (observing) unawaited(readState());
      }
    } finally {
      if (mounted) {
        setState(() {
          pending = false;
          target = null;
        });
      }
    }
  }

  void navigate(VoidCallback action) {
    Navigator.of(context).pop();
    try {
      action();
    } catch (e) {
      if (mounted) message(context, BridgeCall.readable(e));
    }
  }

  void page(Widget value) => navigate(() => widget.openPage(value));

  /// task-155：创建桌面快捷方式。**如实**：返回的 `requested` 只表示「已请求」（系统弹窗还得用户确认 ✓），
  /// 不代表已创建；不支持/失败/异常都给可读提示（不静默 ✓）。
  Future<void> createShortcut() async {
    try {
      final reply = await LocalBridge.call('createLauncherShortcut', const {});
      if (!mounted) return;
      final map = reply is Map ? Map<String, dynamic>.from(reply) : <String, dynamic>{};
      final data = map['data'] is Map
          ? Map<String, dynamic>.from(map['data'] as Map)
          : <String, dynamic>{};
      if (map['ok'] != true) {
        final reason = (map['error'] ?? map['message'] ?? '').toString().trim();
        message(context, reason.isEmpty ? '创建桌面快捷方式失败（原因未提供）' : reason);
        return;
      }
      if (data['supported'] == false) {
        message(context, '当前系统/桌面不支持快捷方式');
        return;
      }
      if (data['requested'] == true) {
        message(context, '已请求添加到主屏幕：请在系统弹窗中确认');
        return;
      }
      message(context, '已请求创建快捷方式（结果以系统桌面为准）');
    } catch (error) {
      if (mounted) message(context, '创建桌面快捷方式失败：${BridgeCall.readable(error)}');
    }
  }

  Future<void> terminal() async {
    Navigator.of(context).pop();
    try {
      await LocalBridge.call('openTerminal', {'path': widget.root});
    } catch (e) {
      if (mounted) message(context, BridgeCall.readable(e));
    }
  }

  Widget heading(String value, ColorScheme colors) {
    final theme = Theme.of(context);
    return Padding(
      padding: const EdgeInsets.fromLTRB(16, 14, 16, 5),
      child: Row(children: [
        Semantics(
          header: true,
          child: Text(value,
              style: theme.textTheme.labelLarge?.copyWith(
                  fontSize: 15, color: colors.primary, fontWeight: FontWeight.w600)),
        ),
        const SizedBox(width: 12),
        Expanded(child: Divider(height: 1, color: colors.outlineVariant)),
      ]),
    );
  }

  Widget link(IconData icon, String title, VoidCallback action, {Key? key}) =>
      ListTile(
      key: key,
      dense: true,
      minVerticalPadding: 8,
      minTileHeight: 48,
      leading: Icon(icon, size: 22),
      // task-152：标题单行 + ellipsis（避免换行不整齐 ✗）
      title: Text(title,
          maxLines: 1,
          overflow: TextOverflow.ellipsis,
          style: const TextStyle(fontSize: 17)),
      onTap: action);

  Widget groupTile(ColorScheme colors,
          {required IconData icon,
          required String title,
          required bool expanded,
          required VoidCallback onTap,
          String? subtitle}) =>
      ListTile(
          dense: true,
          minVerticalPadding: 5,
          minTileHeight: 48,
          leading: Icon(icon, size: 22, color: expanded ? colors.primary : null),
          title: Text(title,
              maxLines: 1,
              overflow: TextOverflow.ellipsis,
              style: const TextStyle(fontSize: 17)),
          subtitle: subtitle == null
              ? null
              : Text(subtitle,
                  maxLines: 2, // task-152：副标题最多两行，超出省略
                  overflow: TextOverflow.ellipsis,
                  style: drawerTheme.listTileTheme.subtitleTextStyle),
          trailing: AnimatedRotation(
              turns: expanded ? .5 : 0,
              duration: const Duration(milliseconds: 170),
              curve: Curves.easeOutCubic,
              child: Icon(Icons.expand_more,
                  size: 20, color: expanded ? colors.primary : null)),
          onTap: onTap);

  String get _accessibilitySummary {
    if (accessibilityBusy || !accessibilityReadable) return accessibilityLabel;
    if (accessibilityConnected) return '已连接';
    if (accessibilitySwitchOn) return accessibilityLabel;
    if (!mayEnableAccessibility) return '未启用';
    if (secureSettingsGranted) return '未启用 · ADB 已授权';
    if (device?['shizukuAuthorized'] == true) return '未启用 · 可直接开启';
    return '内置 ADB 待命';
  }

  Widget service(ColorScheme colors, String label, String key, String method, IconData icon,
      {bool toggle = false}) {
    final known = device?[key] is bool;
    final accessibility = key == 'accessibilityEnabled';
    final action = toggle ? 'floatingWindow' : method;
    final enabled = accessibility
        ? !accessibilityBusy : !openingPermissions.contains(action);
    final checked = accessibility ? accessibilitySwitchOn : device?[key] == true;
    final granted = device?['overlayGranted'] == true;
    final grantStatus = accessibility
        ? _accessibilitySummary
        : deviceError != null
        ? '权限状态未确认'
        : !known
            ? '正在读取状态'
            : !granted ? '需要悬浮窗权限' : checked ? '已显示' : '已隐藏';
    final status = permissionErrors.containsKey(action)
        ? '$grantStatus · 操作失败'
        : grantStatus;
    final failed = deviceError != null || permissionErrors.containsKey(action);
    return ListTile(
        dense: true,
        minVerticalPadding: 5,
        minTileHeight: 48,
        leading: Icon(icon, size: 22),
        title: Text(label,
            maxLines: 1,
            overflow: TextOverflow.ellipsis,
            style: const TextStyle(fontSize: 17)),
        subtitle: Text(status,
            maxLines: 2,
            overflow: TextOverflow.ellipsis,
            style: drawerTheme.listTileTheme.subtitleTextStyle?.copyWith(
                color: failed
                    ? colors.error
                    : checked && (!toggle || granted)
                        ? colors.primary
                        : colors.onSurfaceVariant)),
        trailing: known
            ? Semantics(
                label: '$label开关',
                child: Switch(
                    key: ValueKey('service-$key'),
                    value: checked,
                    onChanged: !enabled
                        ? null
                        : accessibility
                            ? changeAccessibility
                            : setFloatingWindow))
            : SizedBox(
                width: 48,
                child: Center(
                    child: deviceError == null && device == null
                        ? const SizedBox(
                            width: 16,
                            height: 16,
                            child: CircularProgressIndicator(strokeWidth: 2))
                        : const Text('未知', style: TextStyle(fontSize: 14)))),
        onTap: enabled
            ? () => toggle ? setFloatingWindow(!checked) : permission(method)
            : null);
  }

  /// 抽屉里的 ServerState/ClientState 摘要：不再只说“允许/连上”两个布尔态。
  String get _debugGroupSubtitle {
    if (!debugServerKnown) return 'AI.js Pro VS Code 扩展';
    final server = computerServerStateLabel(
        debugServerState ?? ComputerServerState.unknown);
    final client = computerClientStateLabel(debugClientKnown
        ? (debugClientState ?? ComputerClientState.unknown)
        : ComputerClientState.unknown);
    // task-152：抽屉副标题只留**短状态**（原来把协议描述也拼进来 ⇒ 真机三行 ✗）；
    // 协议/端口这些细节在展开后的「允许远程调试」里已经显示 ✓。
    return '服务器$server · 电脑$client';
  }

  // Only the compact subtitle typography is local. The drawer inherits the
  // same control colors as the pages it opens, including disabled states.
  late ThemeData drawerTheme;

  @override
  void didChangeDependencies() {
    super.didChangeDependencies();
    final host = Theme.of(context);
    drawerTheme = host.copyWith(
      listTileTheme: host.listTileTheme.copyWith(
        textColor: host.colorScheme.onSurface,
        subtitleTextStyle: TextStyle(
            fontFamily: 'sans-serif', color: host.colorScheme.onSurfaceVariant,
            fontSize: 13, height: 1.35, letterSpacing: 0),
      ),
    );
  }

  @override
  Widget build(BuildContext context) {
    final colors = drawerTheme.colorScheme;
    final dark = colors.brightness == Brightness.dark;
    Color tinted(double opacity) =>
        Color.alphaBlend(colors.primary.withValues(alpha: opacity), colors.surface);
    final running = mcpRunning;
    final stale = mcpStale;
    final liveRunning = mcpLiveRunning;
    final switchOn = running || (stale && liveRunning);
    final known = state?['running'] is bool;
    final port = mcpPort;
    final stateError = state?['error']?.toString().trim() ?? '';
    final mcpError =
        operationError ?? error ?? (stateError.isEmpty ? null : stateError);
    return Theme(
      data: drawerTheme,
      child: Drawer(
        width: (MediaQuery.sizeOf(context).width * .89).clamp(0.0, 304.0).toDouble(),
        backgroundColor: colors.surface,
        shape: RoundedRectangleBorder(
            side: BorderSide(color: colors.outlineVariant),
            borderRadius: const BorderRadiusDirectional.only(
                bottomEnd: Radius.circular(GlassStyle.panelRadius))),
        clipBehavior: Clip.antiAlias,
        child: SafeArea(
            // task-152：底部留白（原来最后一项「设置」被抽屉下边缘切掉 ✗）
            child: ListView(
                padding: const EdgeInsets.only(bottom: 28), children: [
          Container(
              key: const ValueKey('drawer-header'),
              margin: const EdgeInsets.fromLTRB(12, 12, 12, 2),
              padding: const EdgeInsets.all(14),
              decoration: BoxDecoration(
                  borderRadius: BorderRadius.circular(GlassStyle.panelRadius),
                  border: Border.all(color: tinted(.12)),
                  gradient: LinearGradient(
                      begin: Alignment.topLeft,
                      end: Alignment.bottomRight,
                      colors: [tinted(.10), tinted(.03)])),
              child: Row(children: [
                Container(
                    width: 44,
                    height: 44,
                    decoration: BoxDecoration(
                        gradient: WorkspacePalette(dark).actionGradient,
                        boxShadow: const [
                          BoxShadow(color: Color(0x22211a59), blurRadius: 5, offset: Offset(0, 2)),
                        ],
                        borderRadius: BorderRadius.circular(12)),
                    child: Icon(Icons.code_rounded, color: colors.onPrimary, size: 24)),
                const SizedBox(width: 12),
                Expanded(
                    child: Column(
                        crossAxisAlignment: CrossAxisAlignment.start,
                        children: [
                      Semantics(
                          header: true,
                          child: Text(_appDisplayName,
                              style: TextStyle(
                                  color: colors.onSurface,
                                  fontSize: 21,
                                  fontWeight: FontWeight.w600))),
                      const SizedBox(height: 2),
                      Text('脚本工作区',
                          style: TextStyle(color: colors.onSurfaceVariant, fontSize: 13)),
                    ])),
              ])),
          heading('服务', colors),
          service(colors, '无障碍服务', 'accessibilityEnabled', 'accessibilitySettings',
              Icons.accessibility_new_rounded),
          service(colors, '悬浮窗', 'floatingWindowShowing', 'overlaySettings',
              Icons.picture_in_picture_alt_outlined,
              toggle: true),
          groupTile(colors,
              icon: Icons.shield_outlined,
              title: '权限管理',
              expanded: permissionsExpanded,
              onTap: () => setState(() => permissionsExpanded = !permissionsExpanded)),
          if (permissionsExpanded)
            _DrawerPermissions(
                active: widget.active,
                packageName: device?['packageName'] as String?,
                onDeviceRefresh: () => refreshDevice(fresh: true),
                onConnections: () => page(const PrivilegePage())),
          if (deviceError != null)
            Padding(
                padding: const EdgeInsets.fromLTRB(16, 4, 8, 4),
                child: Row(children: [
                  Expanded(
                      child: Text(deviceError!,
                          maxLines: 3,
                          overflow: TextOverflow.ellipsis,
                          style: TextStyle(
                              fontSize: 11,
                              color: Theme.of(context).colorScheme.error))),
                  TextButton(onPressed: refreshDevice, child: const Text('重试'))
                ])),
          heading('开发', colors),
          ListTile(
              dense: true,
              minVerticalPadding: 5,
              minTileHeight: 48,
              leading: const Icon(Icons.hub_outlined, size: 22),
              title: const Text('MCP 服务', style: TextStyle(fontSize: 17)),
              onTap: pending ? null : () => page(const DeviceSettingsPage()),
              subtitle: Text(
                  pending
                      ? target == true
                          ? '正在启动…'
                          : '正在停止…'
                      : error != null
                          ? '状态未确认'
                          : !known
                              ? '正在读取状态'
                              : stale
                                  ? (liveRunning
                                      ? '心跳过期 · 端口 $port'
                                      : '心跳过期 · 待确认')
                                  : running
                                      ? '运行中 · 端口 $port'
                                      : '已停止 · 端口 $port',
                  maxLines: 2,
                  overflow: TextOverflow.ellipsis,
                  style: drawerTheme.listTileTheme.subtitleTextStyle?.copyWith(
                      color: mcpError != null || stale
                          ? colors.error
                          : running && !pending
                              ? colors.primary
                              : colors.onSurfaceVariant)),
              trailing: known
                  ? Semantics(
                      label: '侧栏 MCP 服务开关',
                      child: Switch(
                          key: const ValueKey('drawer-mcp'),
                          value: target ?? switchOn,
                          onChanged:
                              pending || error != null ? null : toggleMcp))
                  : const SizedBox(
                      width: 48,
                      child: Center(
                          child: Text('未知', style: TextStyle(fontSize: 14))))),
          if (mcpError != null)
            Padding(
                padding: const EdgeInsets.fromLTRB(16, 4, 8, 4),
                child: Row(children: [
                  Expanded(
                      child: Text(mcpError,
                          maxLines: 3,
                          overflow: TextOverflow.ellipsis,
                          style: TextStyle(
                              fontSize: 11,
                              color: Theme.of(context).colorScheme.error))),
                  TextButton(
                      onPressed: pending
                          ? null
                          : () async {
                              final ok = await refresh();
                              if (mounted && !ok) {
                                message(context, '刷新 MCP 状态失败，请稍后重试');
                              }
                            },
                      child: const Text('刷新 MCP'))
                ])),
          groupTile(colors,
              icon: Icons.bug_report_outlined,
              title: '开发者调试',
              subtitle: _debugGroupSubtitle,
              expanded: debugExpanded,
              onTap: () {
                setState(() => debugExpanded = !debugExpanded);
                if (debugExpanded) {
                  // 展开时补读一次真实监听状态，避免显示抽屉打开前的旧值。
                  refreshDebugServer();
                  showDevPluginTips();
                }
              }),
          if (debugExpanded)
            Material(
              color: tinted(.048),
              child: Column(children: [
                SwitchListTile(
                    key: const ValueKey('drawer-remote-debug'),
                    dense: true,
                    secondary: debugServerPending
                        ? const SizedBox(
                            width: 22,
                            height: 22,
                            child: CircularProgressIndicator(strokeWidth: 2))
                        : const Icon(Icons.cable_outlined, size: 22),
                    title: const Text('允许远程调试', style: TextStyle(fontSize: 17)),
                    subtitle: Text(
                        '手机服务器 $computerLegacyPort · 电脑扩展 $computerDefaultClientPort',
                        style: drawerTheme.listTileTheme.subtitleTextStyle),
                    value: remoteDebug,
                    onChanged: debugServerPending ? null : setRemoteDebug),
                if (debugServerKnown)
                  Padding(
                      padding: const EdgeInsets.fromLTRB(16, 0, 16, 6),
                      child: Text(
                          '协议类型 ${debugProtocol ?? '未上报'} · 发现方式 '
                          '${debugDiscovery.isEmpty ? '未上报' : debugDiscovery.join(' / ')}',
                          style: TextStyle(
                              fontSize: 12,
                              color: colors.onSurfaceVariant))),
                ListTile(
                    dense: true,
                    minVerticalPadding: 5,
                    enabled: remoteDebug,
                    leading: const Icon(Icons.desktop_windows_outlined, size: 22),
                    title: const Text('主动连接电脑', style: TextStyle(fontSize: 17)),
                    subtitle: Text(
                        remoteDebug
                            ? '手机回连电脑 · $computerDefaultClientPort'
                                '${debugClientKnown ? ' · ${computerClientStateLabel(debugClientState ?? ComputerClientState.unknown)}' : ''}'
                            : '需先开启“允许远程调试”（电脑扩展默认 $computerDefaultClientPort）',
                        style: drawerTheme.listTileTheme.subtitleTextStyle),
                    onTap: remoteDebug
                        ? () {
                            Navigator.pop(context);
                            showDialog<void>(
                                context: context,
                                builder: (_) => ComputerPluginSheet(
                                    activeConnectOnly: true,
                                    // 电脑端插件未安装/未就绪时，对话框里“打开组件页”
                                    // 直接切到底部的本机组件页（同样的安装/管理入口）。
                                    openPluginPage: () => widget.onTab(3)));
                          }
                        : null),
                SwitchListTile(
                    dense: true,
                    secondary: const Icon(Icons.lightbulb_outline, size: 22),
                    title: const Text('前台时保持屏幕常亮', style: TextStyle(fontSize: 17)),
                    value: keepScreenOn,
                    onChanged: setKeepScreenOn),
                link(Icons.menu_book_outlined, '连接教程',
                    () => page(const GuidePage())),
              ]),
            ),
          link(Icons.picture_in_picture_alt_outlined, '虚拟屏',
              () => page(const VirtualDisplayPage())),
          link(Icons.terminal, '终端', terminal),
          link(Icons.construction_outlined, '文件与 APK 工具', () => page(const ToolkitPage())),
          heading('其他', colors),
          SwitchListTile(
              dense: true,
              secondary: const Icon(Icons.dark_mode_outlined, size: 22),
              title: const Text('深色主题', style: TextStyle(fontSize: 17)),
              value: Theme.of(context).brightness == Brightness.dark,
              onChanged: ThemePreferenceScope.isSaving(context)
                  ? null
                  : (value) {
                      try {
                        widget.onTheme(value);
                      } catch (e) {
                        message(context, BridgeCall.readable(e));
                      }
                    }),
          // task-155：桌面快捷方式入口（W2 的 createLauncherShortcut 桥；pin 只是**请求** ✓）
          link(Icons.add_to_home_screen_outlined, '创建桌面快捷方式',
              createShortcut,
              key: const ValueKey('drawer-create-shortcut')),
          link(
              Icons.settings_outlined,
              '设置',
              () => page(GeneralSettingsPage(
                  root: widget.root, onTheme: widget.onTheme))),
          link(Icons.logout_outlined, '退出', exitApplication),
          const SizedBox(height: 20),
        ]))),
    );
  }
}
