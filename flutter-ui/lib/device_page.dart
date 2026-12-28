part of 'main.dart';

const int _mcpDefaultPort = 8765;
const int _mcpMaxPort = 8795;
const String _mcpProtocolLabel = 'MCP 2025-06-18（兼容 2024-11-05 / 2025-03-26）';

enum _McpConnectionProfile {
  core('轻量连接', '/mcp/core'),
  full('完整连接', '/mcp');

  const _McpConnectionProfile(this.label, this.path);
  final String label;
  final String path;

  String address(String value) {
    if (value.isEmpty) return '';
    return Uri.parse(value).replace(path: path).toString();
  }
}

/// 空值与旧宿主的 `<本机局域网IP>` 占位符视为未获取。
String _usableMcpUrl(dynamic value) {
  final text = value?.toString().trim() ?? '';
  if (text.contains('<')) return '';
  final uri = Uri.tryParse(text);
  return uri != null && (uri.scheme == 'http' || uri.scheme == 'https') &&
          uri.host.isNotEmpty
      ? text
      : '';
}

int _mcpPortOf(Map<String, dynamic> value) {
  final port = value['port'];
  if (port is num) {
    final parsed = port.toInt();
    if (parsed > 0) return parsed;
  }
  return _mcpDefaultPort;
}

Map<String, dynamic> _mcpStateOf(dynamic reply) {
  if (reply is! Map || reply['running'] is! bool) {
    throw StateError('MCP 服务状态格式异常');
  }
  return Map<String, dynamic>.from(reply);
}

bool _mcpSwitchOnOf(Map<String, dynamic> value) =>
    value['running'] == true ||
    ((value['stale'] == true || value['state'] == 'stale') &&
        value['liveRunning'] == true);

void _checkMcpTarget(Map<String, dynamic> confirmed, bool target) {
  if (_mcpSwitchOnOf(confirmed) == target) return;
  final reason = confirmed['error']?.toString().trim() ?? '';
  throw StateError(reason.isEmpty ? 'MCP 服务状态尚未确认' : reason);
}

/// 局域地址优先用桥的 lanUrl；旧桥/开关关闭时 lanUrl 可能为空，但 mcpState.lanIp
/// 仍由宿主枚举真实 WiFi 地址。服务实际 bind 0.0.0.0，所以可从 IP 补出可用地址。
String _mcpLanUrlOf(Map<String, dynamic> value, int port) {
  final direct = _usableMcpUrl(value['lanUrl']);
  if (direct.isNotEmpty) return direct;
  final ip = value['lanIp']?.toString().trim() ?? '';
  if (ip.isEmpty || ip == 'null' || ip.startsWith('<')) return '';
  return _usableMcpUrl('http://$ip:$port/mcp');
}

// Native replies are JSON-decoded on each poll. Lists and nested objects
// (e.g. addresses or engine diagnostics) have new identities every time.
bool _sameBridgeSnapshot(Object? a, Object? b) {
  if (a == b) return true;
  if (a is List && b is List && a.length == b.length) {
    for (var i = 0; i < a.length; i++) {
      if (!_sameBridgeSnapshot(a[i], b[i])) return false;
    }
    return true;
  }
  if (a is Map && b is Map && a.length == b.length) {
    for (final key in a.keys) {
      if (!b.containsKey(key) || !_sameBridgeSnapshot(a[key], b[key])) {
        return false;
      }
    }
    return true;
  }
  return false;
}

class DevicePage extends StatefulWidget {
  const DevicePage({Key? key}) : super(key: key);
  @override
  State<DevicePage> createState() => _DevicePageState();
}

class _DevicePageState extends State<DevicePage>
    with WidgetsBindingObserver, _DevicePermissions<DevicePage> {
  Map<String, dynamic> state = {};
  Map<String, dynamic>? shizuku;
  String? shizukuError;
  Future<void>? refreshingShizuku;
  int _backendRevision = 0;
  bool _repairing = false;

  @override
  bool get observing => foreground;
  @override
  bool get accessibilityBusy => super.accessibilityBusy ||
      _repairing || shizuku?['busy'] == true;

  /// 「修复无障碍授权」的结果提示；null 表示还没点过。
  String? repairHint;
  bool repairRepeats = false;
  Timer? timer;
  bool busy = false;
  bool manualRefreshing = false;
  bool? target;
  bool? failedTarget;
  int mcpStateRevision = 0;
  String? error;
  String? operationError;
  _McpConnectionProfile mcpProfile = _McpConnectionProfile.core;

  /// 电脑连接（AI.js Pro VS Code 扩展）：设备页直接给入口和摘要，
  /// 不必先进抽屉“开发者调试”。字段来自 computerPluginState 桥。
  Map<String, dynamic>? computer;
  String? computerError;
  bool computerLoading = false;
  Future<bool>? refreshing;
  bool foreground = true;
  @override
  void initState() {
    super.initState();
    WidgetsBinding.instance.addObserver(this);
    refresh();
    refreshDevice();
    refreshShizuku();
    refreshComputer();
    timer = Timer.periodic(const Duration(seconds: 2), (_) {
      if (foreground && ModalRoute.of(context)?.isCurrent != false) {
        if (!busy) refresh();
        refreshDevice();
        refreshShizuku();
      }
    });
  }

  @override
  void dispose() {
    timer?.cancel();
    _heartbeat.dispose();
    WidgetsBinding.instance.removeObserver(this);
    super.dispose();
  }

  @override
  void didChangeAppLifecycleState(AppLifecycleState value) {
    foreground = value == AppLifecycleState.resumed;
    if (foreground) {
      refresh();
      refreshDevice(fresh: true);
      refreshShizuku();
      refreshComputer();
    }
  }

  bool get mcpRunning => state['running'] == true;

  /// 进程可能还在，但持久化心跳已过期（McpStateStore 10s）；不能当成健康运行中。
  bool get mcpStale => state['stale'] == true || state['state'] == 'stale';

  bool get mcpLiveRunning => state['liveRunning'] == true;

  int get mcpPort => _mcpPortOf(state);

  /// 开关显示真实进程：心跳过期时如果进程仍在，仍显示开，用户才能主动关掉。
  bool get mcpSwitchOn => mcpRunning || (mcpStale && mcpLiveRunning);

  String get mcpStatusText {
    if (busy) return target == true ? '正在启动并等待实际状态…' : '正在停止并等待实际状态…';
    if (error != null && state['running'] is! bool) return '服务状态未确认';
    if (state['running'] is! bool) return '正在读取服务状态…';
    if (error != null) {
      return '保留上次状态：${mcpSwitchOn ? '运行中' : '已停止'} · 未确认';
    }
    if (mcpStale) {
      return mcpLiveRunning ? '心跳过期 · 进程仍在，实际状态待确认' : '心跳过期 · 服务可能已被系统回收';
    }
    if (mcpRunning) return '服务运行中';
    if (state['state'] == 'stopped') return '服务已停止';
    return '服务已停止';
  }

  /// 心跳年龄（后端 mcpState.heartbeatAgeMs）；没有可靠数据时为 null。
  final _heartbeat = ValueNotifier<String?>(null);

  String? _heartbeatText(dynamic age) {
    if (age is! num || age < 0) return null;
    final seconds = (age / 1000).clamp(0, 86400).round();
    if (seconds < 1) return '最近心跳 <1 秒前';
    if (seconds < 60) return '最近心跳 $seconds 秒前';
    return '最近心跳 ${(seconds / 60).floor()} 分钟前';
  }

  String get mcpPortText {
    final port = mcpPort;
    return port == _mcpDefaultPort
        ? '端口 $port（默认）'
        : '端口 $port';
  }

  Future<bool> refresh() =>
      refreshing ??= readState().whenComplete(() => refreshing = null);

  Future<void> refreshManual() async {
    if (manualRefreshing) return;
    setState(() {
      manualRefreshing = true;
      operationError = null;
    });
    final ok = await refresh();
    if (!mounted) return;
    setState(() => manualRefreshing = false);
    if (!ok) message(context, '刷新 MCP 状态失败，请稍后重试');
  }

  // Only the heartbeat label needs updating every two seconds. The time
  // the diagnostic snapshot was taken is not displayed by the engine panel.
  bool _sameMcpDetails(Map<String, dynamic> next) {
    for (final key in const [
      'running', 'state', 'stale', 'liveRunning', 'port', 'error',
      'deviceId', 'deviceModel', 'deviceShortCode', 'localUrl', 'lanIp',
      'lanUrl', 'requestCount', 'recentEvents',
    ]) {
      if (!_sameBridgeSnapshot(state[key], next[key])) return false;
    }
    final oldPanel = state['engineDiagnostics'];
    final newPanel = next['engineDiagnostics'];
    if (oldPanel is! Map || newPanel is! Map) return oldPanel == newPanel;
    return _sameBridgeSnapshot(
      {...oldPanel}..remove('capturedAt'),
      {...newPanel}..remove('capturedAt'),
    );
  }

  void acceptMcpState(Map<String, dynamic> value) {
    _heartbeat.value = _heartbeatText(value['heartbeatAgeMs']);
    if (error == null && failedTarget == null && _sameMcpDetails(value)) return;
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
      final value = _mcpStateOf(await LocalBridge.call('mcpState'));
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

  Future<void> refreshShizuku() => refreshingShizuku ??=
      readShizuku().whenComplete(() => refreshingShizuku = null);

  Future<void> readShizuku() async {
    final revision = _backendRevision;
    try {
      final reply = await LocalBridge.call('shizukuState');
      if (reply is! Map ||
          reply['running'] is! bool ||
          reply['authorized'] is! bool) {
        throw StateError('权限后端状态格式异常');
      }
      if (!mounted || revision != _backendRevision) return;
      final next = Map<String, dynamic>.from(reply);
      if (shizukuError == null && mapEquals(shizuku, next)) return;
      setState(() {
        shizuku = next;
        shizukuError = null;
      });
    } catch (error) {
      if (mounted && revision == _backendRevision && shizukuError != BridgeCall.readable(error)) {
        setState(() => shizukuError = BridgeCall.readable(error));
      }
    }
  }

  @override
  void acceptAccessibilityReply(Map<String, dynamic> reply) {
    _backendRevision++;
    setState(() {
      shizuku = reply;
      shizukuError = null;
    });
  }

  /// 打开仓库里的完整 MCP 连接指南（GitHub 页面）。
  Future<void> openFullGuide() async {
    try {
      await LocalBridge.call('openUrl', {
        'url': 'file:///android_asset/docs/mcp-guide.html',
      });
    } catch (error) {
      if (mounted) message(context, '打开指南失败：${BridgeCall.readable(error)}');
    }
  }

  Future<void> openShizuku() async {
    try {
      await LocalBridge.call('shizukuOpen');
    } catch (error) {
      if (mounted) setState(() => shizukuError = BridgeCall.readable(error));
    }
  }

  Widget shizukuControls() {
    final pending = requestingShizuku || shizuku?['busy'] == true;
    final internal = shizuku?['provider'] == 'internal-adb' ||
        shizuku?['internalSelected'] == true;
    final backendLabel = internal ? '内置 ADB' : '外部 Shizuku';
    final supported = shizuku?['supported'] == true;
    final externalInstalled =
        (shizuku?['externalInstalled'] ?? shizuku?['installed']) == true;
    final uid = shizuku?['backendUid'];
    final verifiedShell = uid == 2000 || uid == '2000';
    final running = shizuku?['running'] == true && (!internal || verifiedShell);
    final authorized = shizuku?['authorized'] == true;
    final standby = internal &&
        shizuku?['running'] == false &&
        shizuku?['backendOnDemand'] == true;
    // Native phase is the previous request result and persists after a manual
    // shutdown. The permission row shows the current, verified connection.
    final hint = shizuku?['phase'] == 'success' || accessibilityConnected
        ? '' : shizuku?['hint']?.toString() ?? '';
    final lastError = shizuku?['lastError']?.toString() ?? '';
    final status = shizuku == null
        ? '正在读取权限后端状态'
        : !supported
            ? internal
                ? '内置 ADB 无线配对需要 Android 11 及以上'
                : '外部 Shizuku 需要 Android 6.0 及以上'
            : internal
                ? running && authorized
                    ? '内置 ADB 运行中 · UID 2000'
                    : standby
                        ? '内置 ADB 待命 · 按需连接'
                        : '内置 ADB 未激活，请在组件页配对并启动'
                : running
                    ? authorized
                        ? '外部 Shizuku 运行中 · 已授权${uid == null ? '' : ' · UID $uid'}'
                        : '外部 Shizuku 运行中 · 首次使用需授权'
                    : externalInstalled
                        ? '外部 Shizuku 未运行，请在外部应用中启动服务'
                        : '外部服务未连接 · 未检测到 Shizuku 应用';
    return Padding(
        padding: const EdgeInsets.only(bottom: 12),
        child: Column(crossAxisAlignment: CrossAxisAlignment.start, children: [
          Text('$status${shizukuError == null ? '' : ' · 状态未确认'}',
              style: const TextStyle(fontSize: 12)),
          Wrap(spacing: 8, children: [
            TextButton.icon(
                key: const ValueKey('shizuku-accessibility'),
                onPressed: !accessibilityBusy &&
                        (secureSettingsGranted || (supported &&
                        (standby || (running && (!internal || authorized))) &&
                        shizukuError == null))
                    ? enableAccessibilityWithShizuku
                    : null,
                icon: pending
                    ? const SizedBox(
                        width: 18,
                        height: 18,
                        child: CircularProgressIndicator(strokeWidth: 2))
                    : const Icon(Icons.bolt, size: 18),
                label: Text(pending ? '正在启用无障碍…'
                    : secureSettingsGranted ? 'ADB 授权启动无障碍' : '$backendLabel 启动无障碍')),
            TextButton(
                onPressed: externalInstalled && !pending ? openShizuku : null,
                child: const Text('打开外部 Shizuku')),
            TextButton.icon(
                onPressed: () async {
                  await Navigator.of(context).push(MaterialPageRoute<void>(
                      builder: (_) => const PrivilegePage()));
                  if (mounted) {
                    await refreshDevice(fresh: true);
                    if (mounted) await refreshShizuku();
                  }
                },
                icon: const Icon(Icons.security, size: 18),
                label: const Text('内置 ADB 组件')),
          ]),
          if (hint.isNotEmpty)
            Text(hint,
                key: const ValueKey('shizuku-result'),
                style: const TextStyle(fontSize: 12, height: 1.5)),
          if (lastError.isNotEmpty && lastError != hint)
            Text(lastError,
                style: const TextStyle(fontSize: 12, height: 1.5)),
          if (shizukuError != null)
            Row(children: [
              Expanded(
                  child: Text(shizukuError!,
                      style: TextStyle(
                          fontSize: 12,
                          color: Theme.of(context).colorScheme.error))),
              TextButton(
                  onPressed: pending ? null : refreshShizuku,
                  child: const Text('重试')),
            ]),
        ]));
  }

  /// 仅响应主动修复。重新读取连接状态后再显示结果。
  Future<void> repairAccessibility() async {
    if (!observing || accessibilityBusy) return;
    setState(() {
      _repairing = true;
      repairHint = null;
      repairRepeats = false;
    });
    try {
      final reply = await LocalBridge.call('repairAccessibility');
      if (reply is! Map) throw StateError('修复结果格式异常');
      if (!mounted) return;
      final refreshed = await refreshDevice(fresh: true);
      if (!mounted) return;
      setState(() {
        repairRepeats = refreshed && accessibilityConnected;
        repairHint = repairRepeats
            ? '已确认无障碍服务连接'
            : reply['repaired'] == true || reply['hint'] == '无障碍服务已启用'
                ? '尚未确认无障碍服务已连接，请检查系统设置'
                : reply['hint']?.toString() ?? '未发生改变';
      });
    } catch (e) {
      if (mounted) setState(() => repairHint = BridgeCall.readable(e));
    } finally {
      if (mounted) setState(() => _repairing = false);
    }
  }

  /// 读取电脑连接状态（电脑插件是否已连接/未就绪、服务器模式地址）。
  /// 失败不影响 MCP/权限区，只在“电脑连接”卡片上显示可重试提示。
  Future<void> refreshComputer() async {
    if (computerLoading) return;
    computerLoading = true;
    try {
      final reply = await LocalBridge.call('computerPluginState');
      if (!mounted) return;
      if (computerError == null && reply is Map && _sameBridgeSnapshot(computer, reply)) return;
      setState(() {
        if (reply is Map) {
          computer = Map<String, dynamic>.from(reply);
          computerError = null;
        } else {
          computerError = '电脑连接状态格式异常';
        }
      });
    } catch (failure) {
      if (mounted) setState(() => computerError = BridgeCall.readable(failure));
    } finally {
      computerLoading = false;
    }
  }

  /// 设备页入口：弹“设备连接信息”（与抽屉、组件页同一个 ComputerPluginSheet），
  /// 关闭后立即回读状态，避免摘要停在旧值。
  Future<void> openComputerConnection() async {
    await showDialog<void>(
        context: context,
        builder: (_) => ComputerPluginSheet(
              openPluginPage: () {
                Navigator.of(context).push(MaterialPageRoute<void>(
                    builder: (_) => Scaffold(
                        appBar: AppBar(title: const Text('本机组件')),
                        body: const CatalogPage(plugin: true, revision: 0))));
              },
            ));
    if (!mounted) return;
    await refreshComputer();
  }

  Widget permissionRow(String key, String method, IconData icon, String title,
      String granted, String missing) {
    final known = device?[key] is bool;
    final accessibility = key == 'accessibilityEnabled';
    final locked =
        accessibility ? accessibilityBusy : openingPermissions.contains(method);
    final grantStatus = accessibility
        ? accessibilityLabel
        : !known
        ? '授权状态未知 · 点击打开系统设置'
        : deviceError != null
            ? '保留上次状态：${device?[key] == true ? '已授权' : '未授权'} · 点击打开系统设置'
            : device?[key] == true
                ? granted
                : missing;
    final status = permissionErrors.containsKey(method)
        ? '$grantStatus · 上次操作未确认'
        : grantStatus;
    return ListTile(
        key: ValueKey('device-permission-$key'),
        contentPadding: EdgeInsets.zero,
        leading: Icon(icon),
        title: Text(title),
        subtitle: Text(status),
        trailing: accessibility && known
            ? Switch(
                key: const ValueKey('device-accessibility-switch'),
                value: accessibilitySwitchOn,
                onChanged: locked ? null : changeAccessibility,
              )
            : openingPermissions.contains(method)
            ? const SizedBox(
                width: 16,
                height: 16,
                child: CircularProgressIndicator(strokeWidth: 2))
            : null,
        onTap: locked
            ? null
            : () => permission(method));
  }

  Future<void> toggle(bool value) async {
    if (busy || state['running'] is! bool || error != null) return;
    mcpStateRevision++;
    setState(() {
      busy = true;
      target = value;
      operationError = null;
      failedTarget = null;
    });
    try {
      final confirmed = _mcpStateOf(await LocalBridge.call('mcpSet', {'enabled': value}));
      if (!mounted) return;
      acceptMcpState(confirmed);
      _checkMcpTarget(confirmed, value);
    } catch (e) {
      if (mounted) {
        setState(() {
          operationError = BridgeCall.readable(e);
          failedTarget = value;
        });
        if (foreground && ModalRoute.of(context)?.isCurrent != false) {
          unawaited(readState());
        }
      }
    } finally {
      if (mounted) {
        setState(() {
          busy = false;
          target = null;
        });
      }
    }
  }

  Future<void> _copyText(String text, String label) async {
    if (text.isEmpty) {
      message(context, '没有可复制的$label');
      return;
    }
    try {
      await Clipboard.setData(ClipboardData(text: text));
      if (mounted) message(context, '已复制$label');
    } catch (e) {
      if (mounted) message(context, '复制$label失败：${BridgeCall.readable(e)}');
    }
  }

  /// 一个地址块：标题 + 用途说明 + 可选中地址 + 复制按钮。
  Widget _address(
      BuildContext context, String title, String hint, String address) {
    final muted = TextStyle(
        fontSize: 12,
        color: Theme.of(context).colorScheme.onSurfaceVariant);
    final available = address.isNotEmpty && !address.startsWith('<');
    return Row(crossAxisAlignment: CrossAxisAlignment.start, children: [
      Expanded(
          child: Column(crossAxisAlignment: CrossAxisAlignment.start, children: [
        Text(title, style: Theme.of(context).textTheme.titleSmall),
        const SizedBox(height: 4),
        SelectableText(available ? address : '等待获取地址',
            key: ValueKey('mcp-address-$title'),
            style: const TextStyle(
                fontFamily: 'monospace',
                fontFamilyFallback: monoFontFallback,
                fontSize: 14)),
        const SizedBox(height: 4),
        Text(hint, style: muted),
      ])),
      IconButton(
          key: ValueKey('mcp-copy-$title'),
          tooltip: '复制$title',
          onPressed: available && !busy ? () => _copyText(address, title) : null,
          icon: const Icon(Icons.copy_outlined, size: 20)),
    ]);
  }

  /// 标准 AI 客户端接入指引。原来只给一个开关和地址，用户还得自己查客户端
  /// 该怎么填；这里提供真实地址、端点路径和配置示例。
  Widget _clientSection(BuildContext context, String localUrl, String lan) {
    final running = error == null && mcpRunning;
    final available = error == null && mcpSwitchOn;
    final stale = mcpStale;
    final port = mcpPort;
    final primary = lan.isNotEmpty ? lan : localUrl;
    final primaryLabel = lan.isNotEmpty ? '局域网' : '本机';
    String configFor(String url) => const JsonEncoder.withIndent('  ').convert({
          'mcpServers': {
            'ai-js-pro': {'url': url}
          }
        });
    final config = configFor(primary);
    final localConfig = configFor(localUrl);
    final muted = TextStyle(
        fontSize: 12,
        color: Theme.of(context).colorScheme.onSurfaceVariant);
    return GlassSurface(
        child: Column(crossAxisAlignment: CrossAxisAlignment.start, children: [
      Row(children: [
        Icon(Icons.extension_outlined,
            color: Theme.of(context).colorScheme.primary),
        const SizedBox(width: 10),
        const Expanded(
            child: Text('接入 AI 客户端',
                style: TextStyle(fontSize: 18, fontWeight: FontWeight.w500))),
      ]),
      const SizedBox(height: 6),
      Text(
          running
              ? '服务运行中 · 实际监听 0.0.0.0:$port · 无需访问令牌。'
              : available
                  ? '心跳过期但进程仍在：地址可能仍可用，请先点右上角刷新确认。'
                  : (stale || error != null || state['running'] is! bool)
                      ? '状态未确认，请先刷新；确认后可复制客户端配置。'
                      : '服务已停止；开启后地址才会生效。',
          style: const TextStyle(fontSize: 13)),
      const SizedBox(height: 4),
      Text('$_mcpProtocolLabel · ${mcpProfile.label} POST ${mcpProfile.path}',
          style: muted),
      const SizedBox(height: 12),
      SelectableText(available ? primary : '开启服务后显示实际地址（默认端口 8765）',
          key: const ValueKey('mcp-client-url'),
          style: const TextStyle(
              fontFamily: 'monospace',
              fontFamilyFallback: monoFontFallback,
              fontSize: 14)),
      const SizedBox(height: 8),
      Wrap(children: [
        TextButton.icon(
            key: const ValueKey('mcp-copy-client-url'),
            onPressed: available && primary.isNotEmpty
                ? () => _copyText(primary, '$primaryLabel接入地址')
                : null,
            icon: const Icon(Icons.copy_outlined, size: 18),
            label: Text('复制$primaryLabel接入地址')),
        TextButton.icon(
            key: const ValueKey('mcp-copy-client-config'),
            onPressed: available
                ? () => _copyText(config, '$primaryLabel客户端配置')
                : null,
            icon: const Icon(Icons.content_paste_outlined, size: 18),
            label: const Text('复制客户端配置')),
        if (available && lan.isNotEmpty)
          TextButton.icon(
              key: const ValueKey('mcp-copy-local-config'),
              onPressed: () => _copyText(localConfig, '本机客户端配置'),
              icon: const Icon(Icons.usb_outlined, size: 18),
              label: const Text('复制本机配置')),
      ]),
      const SizedBox(height: 8),
      Text('客户端配置示例（当前为$primaryLabel地址，按客户端支持的 HTTP 连接方式添加）：', style: muted),
      const SizedBox(height: 6),
      Container(
          width: double.infinity,
          padding: const EdgeInsets.all(10),
          decoration: BoxDecoration(
              color: Theme.of(context).colorScheme.surfaceContainerLow,
              borderRadius: BorderRadius.circular(8)),
          child: SelectableText(config,
              style: const TextStyle(
                  fontFamily: 'monospace',
                  fontFamilyFallback: monoFontFallback,
                  fontSize: 12))),
      Padding(
          padding: const EdgeInsets.only(top: 8),
          child: Text(
              '本机地址配合 USB 转发（adb forward）；局域网地址需电脑与手机在同一 WiFi。'
              '启动后实际端口会显示在此页。',
              style: muted)),
      const SizedBox(height: 2),
      TextButton.icon(
          key: const ValueKey('mcp-full-guide-link'),
          onPressed: openFullGuide,
          icon: const Icon(Icons.menu_book_outlined, size: 18),
          label: const Text('查看完整连接指南（含 Rikkahub 截图）')),
    ]));
  }

  @override
  Widget build(BuildContext context) {
    final theme = Theme.of(context);
    final colors = theme.colorScheme;
    final running = mcpRunning;
    final switchOn = mcpSwitchOn;
    final stale = mcpStale;
    final port = mcpPort;
    // 心跳过期但进程仍在时，地址通常仍可用；UI 保留地址但明确标注未确认。
    final endpointsAvailable = running || (stale && mcpLiveRunning);
    final deviceId = state['deviceId']?.toString().trim() ?? '';
    final deviceLabel = [state['deviceModel'], state['deviceShortCode']]
        .whereType<String>().map((s) => s.trim()).where((s) => s.isNotEmpty).join(' · ');
    final lanUrl = mcpProfile.address(_mcpLanUrlOf(state, port));
    final hostLocalUrl = _usableMcpUrl(state['localUrl']);
    final localUrl = mcpProfile.address(
        hostLocalUrl.isNotEmpty ? hostLocalUrl : 'http://127.0.0.1:$port/mcp');
    // USB 转发提示里的端口跟本机地址保持一致，避免两处对不上。
    final parsedForwardPort = Uri.tryParse(localUrl)?.port ?? 0;
    final forwardPort = parsedForwardPort > 0 ? parsedForwardPort : port;
    final stateError = state['error']?.toString().trim() ?? '';
    final computerDetail = computerConnectionDetail(computer);
    // 用 SingleChildScrollView 而不是 ListView：ListView 只给可见区域建元素，
    // 页面加了接入指引以后下面的权限行在元素树里就不存在了。
    return SingleChildScrollView(
        padding: const EdgeInsets.fromLTRB(6, 6, 6, 24),
        child:
            Column(crossAxisAlignment: CrossAxisAlignment.stretch, children: [
          GlassSurface(
              child: Column(
                  crossAxisAlignment: CrossAxisAlignment.start,
                  children: [
                Row(children: [
                  Icon(Icons.hub_outlined,
                      color: colors.primary),
                  const SizedBox(width: 10),
                  const Expanded(
                      child: Text('MCP 服务',
                          style: TextStyle(
                              fontSize: 18, fontWeight: FontWeight.w500))),
                  IconButton(
                      key: const ValueKey('device-mcp-refresh'),
                      tooltip: '刷新 MCP 状态',
                      onPressed:
                          manualRefreshing || busy ? null : refreshManual,
                      icon: manualRefreshing
                          ? const SizedBox(
                              width: 18,
                              height: 18,
                              child: CircularProgressIndicator(strokeWidth: 2))
                          : const Icon(Icons.refresh, size: 20)),
                  if (state['running'] is bool)
                    Semantics(
                        container: true,
                        label: 'MCP 服务开关',
                        child: Switch(
                            key: const ValueKey('device-mcp-toggle'),
                            value: target ?? switchOn,
                            onChanged: busy || manualRefreshing || error != null
                                ? null
                                : toggle))
                  else
                    const Text('未知', style: TextStyle(fontSize: 12))
                ]),
                if (deviceLabel.isNotEmpty || deviceId.isNotEmpty)
                  Tooltip(
                    message: deviceId.isEmpty ? '本机设备' : '复制完整设备 ID',
                    child: InkWell(
                      key: const ValueKey('mcp-copy-device-id'),
                      borderRadius: BorderRadius.circular(10),
                      onTap: deviceId.isEmpty ? null : () => _copyText(deviceId, '设备 ID'),
                      child: ConstrainedBox(
                        constraints: const BoxConstraints(minHeight: 48),
                        child: Row(children: [
                          Icon(Icons.phone_android_outlined, size: 18, color: colors.primary),
                          const SizedBox(width: 8),
                          Expanded(child: Text(deviceLabel.isEmpty ? '本机设备' : deviceLabel,
                            style: theme.textTheme.titleSmall)),
                          if (deviceId.isNotEmpty)
                            Icon(Icons.copy_outlined, size: 18, color: colors.primary),
                        ]),
                      ),
                    ),
                  ),
                Semantics(
                    liveRegion: true,
                    child: Text(mcpStatusText,
                        style: theme.textTheme.bodyMedium?.copyWith(
                            color: error != null || stale || stateError.isNotEmpty
                                ? colors.error
                                : running && !busy
                                    ? colors.primary
                                    : colors.onSurfaceVariant))),
                if (state['running'] is bool) ...[
                  const SizedBox(height: 2),
                  ValueListenableBuilder<String?>(
                    valueListenable: _heartbeat,
                    builder: (context, heartbeat, child) => Text(
                        running || stale
                            ? '$mcpPortText${heartbeat == null ? '' : ' · $heartbeat'}'
                            : '默认端口 $_mcpDefaultPort，占用时顺延至 $_mcpMaxPort',
                        style: theme.textTheme.bodySmall?.copyWith(
                            color: colors.onSurfaceVariant)),
                  ),
                ],
                Padding(
                    padding: const EdgeInsets.only(top: 8, bottom: 10),
                    child: Row(
                        crossAxisAlignment: CrossAxisAlignment.start,
                        children: [
                          Icon(Icons.shield_outlined,
                              size: 16,
                              color: colors.onSurfaceVariant),
                          const SizedBox(width: 6),
                          Expanded(
                              child: Text('无需访问令牌。电脑使用局域网地址，USB 连接可使用本机地址。',
                                  style: TextStyle(
                                      fontSize: 12,
                                      height: 1.4,
                                      color: colors.onSurfaceVariant)))
                        ])),
                Wrap(
                    spacing: 8,
                    children: _McpConnectionProfile.values
                        .map((profile) => ChoiceChip(
                            key: ValueKey('mcp-profile-${profile.name}'),
                            label: Text(profile.label),
                            selected: mcpProfile == profile,
                            onSelected: (_) => setState(() => mcpProfile = profile)))
                        .toList()),
                Padding(
                    padding: const EdgeInsets.only(top: 4, bottom: 10),
                    child: Text(
                        mcpProfile == _McpConnectionProfile.core
                            ? '加载常用工具，减少 AI 客户端的上下文用量。'
                            : '加载全部工具，兼容只读取文本结果的客户端。',
                        style: TextStyle(
                            fontSize: 12,
                            color: colors.onSurfaceVariant))),
                // 心跳过期但进程仍在时保留地址，同时由上方状态明确标注未确认。
                if (endpointsAvailable && error == null) ...[
                  if (lanUrl.isNotEmpty)
                    _address(
                        context, '局域网地址', '电脑与手机连接同一可信 WiFi 后，直接使用此地址', lanUrl)
                  else
                    // 旧宿主会返回 `<本机局域网IP>` 占位符：不显示假地址，给可操作提示。
                    Padding(
                        padding: const EdgeInsets.only(bottom: 10),
                        child: Text('未检测到可用局域网地址（请确认手机已连接 WiFi/热点）；可先用下方本机地址',
                            style: TextStyle(
                                fontSize: 12,
                                color: colors.onSurfaceVariant))),
                  const SizedBox(height: 10),
                  _address(
                      context,
                      '本机地址',
                      'USB 连接时先执行 adb forward tcp:$forwardPort tcp:$forwardPort',
                      localUrl),
                ] else if (error != null || stale || state['running'] is bool)
                  Text(
                      error != null || stale
                          ? '地址状态未确认，请刷新'
                          : '开启服务后显示连接地址',
                      style: theme.textTheme.bodySmall?.copyWith(
                          color: colors.onSurfaceVariant)),
                if (error != null)
                  Padding(
                      padding: const EdgeInsets.only(top: 6),
                      child: Text('状态读取失败：$error',
                          style: TextStyle(
                              color: colors.error))),
                if (operationError != null)
                  Padding(
                      padding: const EdgeInsets.only(top: 6),
                      child: Text('操作失败：$operationError',
                          style: TextStyle(
                              color: colors.error))),
                if (stateError.isNotEmpty &&
                    stateError != error &&
                    stateError != operationError)
                  Padding(
                      padding: const EdgeInsets.only(top: 6),
                      child: Text('服务错误：$stateError',
                          style: TextStyle(
                              color: colors.error))),
              ])),
          const SizedBox(height: 6),
          GlassSurface(
              blur: false,
              child: EngineDiagnosticsPanel(
                  data: state['engineDiagnostics'],
                  stale: mcpStale || error != null)),
          const SizedBox(height: 6),
          // 电脑连接（VSCode / 旧版开发者插件）：不进抽屉也能看到真实状态并管理。
          GlassSurface(
              blur: false,
              child: ListTile(
                  key: const ValueKey('device-computer-connection'),
                  contentPadding: const EdgeInsets.symmetric(horizontal: 12),
                  leading: Icon(
                      computer != null &&
                              computerClientStateOf(computer) ==
                                  ComputerClientState.connected
                          ? Icons.desktop_windows
                          : Icons.desktop_windows_outlined,
                      color: colors.primary),
                  title: const Text('电脑连接', style: TextStyle(fontSize: 16)),
                  subtitle: Column(
                      crossAxisAlignment: CrossAxisAlignment.start,
                      children: [
                        Text(
                            computerConnectionStatus(computer,
                                error: computerError),
                            style: const TextStyle(fontSize: 13)),
                        if (computerDetail != null)
                          Padding(
                              padding: const EdgeInsets.only(top: 2),
                              // task-152：统一成副标题样式（原 11 号裸小字 ✗）：与状态行同级、最多两行省略
                              child: Text(computerDetail,
                                  maxLines: 2,
                                  overflow: TextOverflow.ellipsis,
                                  style: TextStyle(
                                      fontSize: 13,
                                      color: colors.onSurfaceVariant))),
                      ]),
                  trailing: computerLoading
                      ? const SizedBox(
                          width: 18,
                          height: 18,
                          child: CircularProgressIndicator(strokeWidth: 2))
                      : const Icon(Icons.chevron_right),
                  onTap: openComputerConnection)),
          const SizedBox(height: 6),
          GlassSurface(
              blur: false,
              child: Column(children: [
                permissionRow(
                    'accessibilityEnabled',
                    'accessibilitySettings',
                    Icons.accessibility_new_rounded,
                    '无障碍服务',
                    '已启用 · 控件读取和自动操作',
                    '未启用 · 点击打开系统设置'),
                shizukuControls(),
                permissionRow(
                    'storageGranted',
                    'storagePermission',
                    Icons.folder_outlined,
                    '存储权限',
                    '已授权 · 共享存储',
                    '点击申请，也可在设置中使用应用专属目录'),
                permissionRow(
                    'overlayGranted',
                    'overlaySettings',
                    Icons.picture_in_picture_alt_rounded,
                    '悬浮窗权限',
                    '已授权 · 点击打开系统设置',
                    '未授权 · 点击打开系统设置'),
                if (deviceError != null)
                  Text(deviceError!,
                      style: TextStyle(
                          color: colors.error)),
                Align(
                    alignment: Alignment.centerLeft,
                    child: TextButton(
                        onPressed: () => refreshDevice(fresh: true), child: const Text('刷新权限状态'))),
                const Divider(height: 18),
                const Text(
                    '无障碍关闭后会保持关闭，不再后台自动补回。需要控件操作时，'
                    '可手动开启，或通过所选权限后端启动/下方修复按钮恢复。',
                    style: TextStyle(fontSize: 12, height: 1.5)),
                const SizedBox(height: 6),
                Align(
                    alignment: Alignment.centerLeft,
                    child: TextButton.icon(
                        onPressed: busy || accessibilityBusy ? null : repairAccessibility,
                        icon: const Icon(Icons.build_outlined, size: 18),
                        label: const Text('修复无障碍授权'))),
                if (repairHint != null && repairRepeats == accessibilityConnected)
                  SelectableText(repairHint!,
                      style: TextStyle(
                          fontSize: 12,
                          height: 1.5,
                          fontFamily: 'monospace',
                          fontFamilyFallback: monoFontFallback,
                          color: repairRepeats
                              ? colors.primary
                              : colors.onSurface)),
              ])),
          const SizedBox(height: 6),
          // 接入指引放在权限之后：先看系统授权状态，再看怎么接客户端。
          _clientSection(context, localUrl, lanUrl),
          const SizedBox(height: 6),
          GlassSurface(
              child: ExpansionTile(
            tilePadding: EdgeInsets.zero,
            title: const Text('MCP 请求日志', style: TextStyle(fontSize: 16)),
            subtitle: Text('本次进程 ${state['requestCount'] ?? 0} 次请求 · 最新记录在上'),
            children: [
              if ((state['recentEvents'] as List?)?.isNotEmpty == true)
                Padding(
                    padding: const EdgeInsets.only(bottom: 12),
                    child: SelectableText(
                        (state['recentEvents'] as List).take(15).join('\n'),
                        style: const TextStyle(
                            fontSize: 12,
                            height: 1.6,
                            fontFamily: 'monospace',
                            fontFamilyFallback: monoFontFallback)))
              else
                const Padding(
                    padding: EdgeInsets.only(bottom: 12),
                    child: Text('暂无请求记录')),
            ],
          )),
        ]));
  }
}
