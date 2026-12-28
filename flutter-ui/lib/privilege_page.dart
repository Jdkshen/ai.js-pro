part of 'main.dart';

class PrivilegePage extends StatefulWidget {
  const PrivilegePage({super.key});
  @override
  State<PrivilegePage> createState() => _PrivilegePageState();
}

Map<String, dynamic> _privilegeDiscovery(Map<String, dynamic> state) =>
    state['discovery'] is Map
    ? Map<String, dynamic>.from(state['discovery'] as Map)
    : {};

String _privilegeDeviceIp(Map<String, dynamic> state) {
  final value = state['deviceIp']?.toString().trim() ?? '';
  if (value.isEmpty ||
      value == 'null' ||
      value.startsWith('127.') ||
      value == '::1' ||
      value == '0:0:0:0:0:0:0:1')
    return '';
  return value;
}

String _privilegeAutomaticHost(Map<String, dynamic> state) {
  final deviceIp = _privilegeDeviceIp(state);
  if (deviceIp.isNotEmpty) return deviceIp;
  final execution = state['executionHost']?.toString().trim() ?? '';
  return execution.isEmpty || execution == 'null' ? '127.0.0.1' : execution;
}

int _privilegeDiscoveredPort(Map<String, dynamic> state, bool pair) {
  final value = state[pair ? 'pairPort' : 'connectPort'];
  final port = value is num ? value.toInt() : int.tryParse('$value') ?? 0;
  return port > 0 && port <= 65535 ? port : 0;
}

List<Map<String, dynamic>> _privilegeCandidates(
  Map<String, dynamic> state,
  bool pair,
) {
  final services = state['services'];
  if (services is! List) return [];
  final unique = <String, Map<String, dynamic>>{};
  for (final value in services.whereType<Map>()) {
    if (value['kind'] != (pair ? 'pair' : 'connect')) continue;
    final host = value['host']?.toString().trim() ?? '';
    final port = value['port'] is num ? (value['port'] as num).toInt() : 0;
    if (host.isNotEmpty && port > 0 && port <= 65535)
      unique['$host:$port'] = Map<String, dynamic>.from(value);
  }
  return unique.values.toList();
}

String _privilegeDiscoveryHint(Map<String, dynamic> state, bool pair) {
  final kind = pair ? '配对' : '连接';
  final port = _privilegeDiscoveredPort(state, pair);
  if (port > 0) return '已自动发现$kind端口 $port';
  if (_privilegeCandidates(state, pair).length > 1)
    return '发现多个$kind地址，请选择系统当前显示的一项，或手动填写。';
  final active = _privilegeDiscovery(state)['active'] == true;
  if (pair) return '${active ? '正在搜索' : '尚未发现'}配对端口，请打开系统“使用配对码配对设备”窗口并保持可见。';
  return '${active ? '正在搜索' : '尚未发现'}连接端口，请打开无线调试主页；连接端口与配对端口不同。';
}

class _PrivilegePageState extends State<PrivilegePage>
    with WidgetsBindingObserver {
  Map<String, dynamic> state = {};
  Timer? timer, discoveryLease;
  String? error, _modeError, _pcError;
  bool _phone = false;
  int _stateGeneration = 0;
  bool reading = false,
      submitting = false,
      foreground = true,
      dialogOpen = false,
      discoveryPending = false;
  Map<String, dynamic> get assistant => state['pairingAssistant'] is Map
      ? Map<String, dynamic>.from(state['pairingAssistant'] as Map)
      : {};
  bool get notificationsAllowed =>
      assistant['notificationsAllowed'] != false &&
      assistant['channelAllowed'] != false;
  bool get busy =>
      submitting || state['busy'] == true || state['stopping'] == true;
  Map? get _pc => state['pcActivation'] is Map ? state['pcActivation'] as Map : null;
  bool get _terminalActive =>
      state['available'] == true && state['activationSource'] == 'terminal';
  bool get canRenewDiscovery =>
      mounted &&
      foreground &&
      !dialogOpen &&
      !busy &&
      state['available'] != true &&
      ModalRoute.of(context)?.isCurrent == true;
  @override
  void initState() {
    super.initState();
    WidgetsBinding.instance.addObserver(this);
    refresh(discover: true);
    timer = Timer.periodic(const Duration(seconds: 2), (_) {
      if (foreground &&
          !submitting &&
          !dialogOpen &&
          ModalRoute.of(context)?.isCurrent != false)
        refresh();
    });
    discoveryLease = Timer.periodic(const Duration(seconds: 10), (_) {
      if (canRenewDiscovery) refresh(discover: true);
    });
  }

  @override
  void didChangeAppLifecycleState(AppLifecycleState value) {
    foreground = value == AppLifecycleState.resumed;
    if (foreground && !submitting && !dialogOpen && ModalRoute.of(context)?.isCurrent == true)
      refresh(discover: canRenewDiscovery);
  }

  @override
  void dispose() {
    timer?.cancel();
    discoveryLease?.cancel();
    WidgetsBinding.instance.removeObserver(this);
    super.dispose();
  }

  void _applyState(Map<String, dynamic> next) {
    final previous = _pc?['enabled'];
    state = next;
    if (previous != _pc?['enabled'] || state['selected'] != true) _pcError = null;
  }

  Future<void> refresh({bool discover = false}) async {
    if (reading) {
      // The 2 s status poll and 10 s renewal can fire on the same tick. Queue one
      // renewal rather than silently dropping every lease extension behind a read.
      if (discover && canRenewDiscovery) discoveryPending = true;
      return;
    }
    reading = true;
    final generation = _stateGeneration;
    try {
      final reply = await LocalBridge.call('privilegeControl', {
        'action': discover ? 'discover' : 'state',
      });
      if (mounted && generation == _stateGeneration && reply is Map)
        setState(() => _applyState(Map<String, dynamic>.from(reply)));
    } catch (e) {
      if (mounted && generation == _stateGeneration)
        setState(() => error = e.toString());
    } finally {
      reading = false;
      if (discoveryPending) {
        discoveryPending = false;
        if (canRenewDiscovery) await refresh(discover: true);
      }
    }
  }

  Future<void> action(String method, Map<String, dynamic> args) async {
    if (submitting) return;
    final op = args['action'];
    final policy = op == 'keepAliveMode';
    final terminal = op == 'pcDirect';
    setState(() {
      _stateGeneration++;
      submitting = true;
      error = null;
      if (policy) _modeError = null;
      if (terminal) _pcError = null;
    });
    try {
      final reply = await LocalBridge.call(method, args);
      if (!mounted) return;
      if (policy || terminal) {
        if (reply is! Map) throw '未收到操作结果，请刷新状态';
        if (reply['ok'] == false) throw reply['error'] ?? '操作失败，请重试';
        if (policy && reply['keepAliveMode'] != args['mode']) {
          final reason = reply['keepAliveStatus']?.toString().trim() ?? '';
          throw reason.isEmpty ? '保活模式未切换，请重试' : '保活模式未切换。$reason';
        }
        if (terminal) {
          final direct = reply['pcActivation'];
          if (direct is! Map || direct['enabled'] != args['enabled']) {
            throw '终端直接启动设置未保存，请刷新后重试';
          }
        }
      }
      if (method == 'privilegeControl' && reply is Map) {
        // An older poll may still be in flight when the switch is tapped.
        _stateGeneration++;
        setState(() => _applyState(Map<String, dynamic>.from(reply)));
      } else {
        await refresh();
      }
    } catch (e) {
      if (mounted) setState(() {
        if (policy) {
          _modeError = BridgeCall.readable(e);
        } else if (terminal) {
          _pcError = BridgeCall.readable(e);
        } else {
          error = e.toString();
        }
      });
    } finally {
      if (mounted) setState(() => submitting = false);
    }
  }

  Future<void> startAssistant() async {
    if (submitting) return;
    if (!notificationsAllowed) {
      setState(() => error = '请先开启应用和配对助手的通知，才能在系统配对窗口中输入。');
      return;
    }
    setState(() {
      submitting = true;
      error = null;
    });
    try {
      final reply = await LocalBridge.call('privilegePairingControl', {
        'action': 'start',
      });
      if (reply is! Map) throw StateError('配对助手状态异常');
      var helper = Map<String, dynamic>.from(reply);
      final clock = Stopwatch()..start();
      while (mounted) {
        setState(() => state = {...state, 'pairingAssistant': helper});
        if (helper['notificationsAllowed'] == false ||
            helper['channelAllowed'] == false)
          throw StateError('请开启配对助手通知');
        if ((helper['error']?.toString() ?? '').isNotEmpty)
          throw StateError(helper['error'].toString());
        if (helper['active'] != true)
          throw StateError(
            helper['message']?.toString().isNotEmpty == true
                ? helper['message'].toString()
                : '配对助手未启动',
          );
        if (helper['notificationReady'] == true) break;
        if (clock.elapsedMilliseconds >= 6000)
          throw StateError('配对通知尚未显示，请检查通知设置后重试。');
        await Future<void>.delayed(const Duration(milliseconds: 100));
        if (!mounted) return;
        final next = await LocalBridge.call('privilegePairingControl', {
          'action': 'state',
        });
        if (next is! Map) throw StateError('配对助手状态异常');
        helper = Map<String, dynamic>.from(next);
      }
      if (!mounted) return;
      await LocalBridge.call('wirelessDebugSettings');
    } catch (e) {
      if (mounted) setState(() => error = e.toString());
    } finally {
      if (mounted) setState(() => submitting = false);
    }
  }

  Future<void> manual(bool pair) async {
    if (dialogOpen) return;
    dialogOpen = true;
    final reply = await showDialog<Map<String, dynamic>>(
      context: context,
      barrierDismissible: false,
      builder: (_) => _PrivilegeInputDialog(pair: pair, initialState: state),
    );
    dialogOpen = false;
    if (!mounted) return;
    if (reply != null)
      setState(() {
        _applyState(reply);
        error = null;
      });
    await refresh();
  }

  Widget _keepAlive(BuildContext context, bool enabled) {
    final theme = Theme.of(context);
    final mode = state['keepAliveMode'];
    final effective = state['effectiveKeepAliveMode'];
    final paused = mode == 'continuous' && effective == 'eco';
    final direct = _pc?['enabled'] == true;
    final status = state['keepAliveStatus']?.toString().trim() ?? '';
    const choices = {'eco': '省电', 'smart': '智能', 'continuous': '持续保活'};
    return Column(
      crossAxisAlignment: CrossAxisAlignment.start,
      children: [
        const Divider(),
        Text('内置服务保活', style: theme.textTheme.titleSmall),
        const SizedBox(height: 6),
        Wrap(
          spacing: 8,
          runSpacing: 4,
          children: [
            for (final choice in choices.entries)
              ChoiceChip(
                key: ValueKey('privilege-keep-alive-${choice.key}'),
                label: Text(choice.value),
                selected: mode == choice.key,
                onSelected: !enabled ? null : (changed) {
                  if (changed || (paused && choice.key == mode)) {
                    action('privilegeControl', {
                      'action': 'keepAliveMode', 'mode': choice.key,
                    });
                  }
                },
              ),
          ],
        ),
        const SizedBox(height: 4),
        Text(
          '已选 ${choices[mode] ?? '未知'} · 当前生效 ${choices[effective] ?? '待确认'}',
          style: theme.textTheme.bodyMedium,
        ),
        Text(
          mode == 'continuous' && _terminalActive
              ? direct
                  ? '已记住选择。请保持保活通知可用，覆盖安装时会尝试接续终端连接。'
                  : '已关闭终端直接启动，当前服务可继续使用，覆盖安装时不会接续终端连接。'
              : mode == 'continuous'
              ? '已记住选择。无线调试已配对并开启自动重连时，覆盖安装后会尝试恢复连接。请保持无线调试和保活通知可用。系统仍可能回收服务，遇到后台限制请打开应用。'
              : '省电模式空闲 30 秒后释放，智能模式空闲 15 分钟后释放。两者都按需连接，覆盖安装后打开应用不会主动启动服务。',
          style: theme.textTheme.bodySmall,
        ),
        if (mode == 'continuous')
          Text('在通知中点「结束保活」会切回省电并关闭自动重连，保留运行中的任务和屏幕。',
              style: theme.textTheme.bodySmall),
        if (status.isNotEmpty)
          Text(status, style: TextStyle(color: theme.colorScheme.primary)),
        if (paused && enabled)
          TextButton.icon(
            key: const ValueKey('privilege-keep-alive-retry'),
            onPressed: () => action('privilegeControl', {
              'action': 'keepAliveMode', 'mode': 'continuous',
            }),
            icon: const Icon(Icons.refresh, size: 18),
            label: const Text('恢复持续保活'),
          ),
        if (_modeError != null)
          Text(_modeError!, style: TextStyle(color: theme.colorScheme.error)),
        const SizedBox(height: 8),
      ],
    );
  }

  Future<void> _copyCommand(String command) async {
    try {
      await Clipboard.setData(ClipboardData(text: command));
      if (mounted) message(context, '已复制启动命令');
    } catch (_) {
      if (mounted) message(context, '复制失败，请长按命令手动复制');
    }
  }

  Widget _terminalStart(BuildContext context) {
    final theme = Theme.of(context);
    final direct = _pc!;
    final enabled = direct['enabled'] == true;
    final canResume = _terminalActive &&
        state['selected'] == true &&
        enabled &&
        state['stopping'] != true &&
        state['keepAliveMode'] == 'continuous' &&
        state['effectiveKeepAliveMode'] == 'continuous';
    final command = direct[_phone ? 'phoneCommand' : 'command'];
    return GlassSurface(
      padding: const EdgeInsets.symmetric(horizontal: 12, vertical: 6),
      child: Column(
        crossAxisAlignment: CrossAxisAlignment.start,
        children: [
          SwitchListTile(
            key: const ValueKey('privilege-pc-direct'),
            contentPadding: EdgeInsets.zero,
            title: const Text('允许终端直接启动'),
            subtitle: const Text('已获 ADB Shell 权限的终端可用命令启动内置服务，无需无线配对。'),
            value: enabled,
            onChanged: submitting
                ? null
                : (value) => action('privilegeControl', {
                    'action': 'pcDirect', 'enabled': value,
                  }),
          ),
          if (_pcError != null)
            Text(_pcError!, style: TextStyle(color: theme.colorScheme.error)),
          if (enabled || _terminalActive)
            Text('关闭开关不会停止当前服务，只会禁用下次终端启动和更新接续。',
                style: theme.textTheme.bodySmall),
          if (enabled) ...[
            if (state.containsKey('activationSource')) ...[
              const SizedBox(height: 6),
              Text(
                canResume
                    ? '当前终端服务在覆盖安装时可尝试接续，请保持持续保活通知可用。'
                    : '要在覆盖安装时尝试接续，请选用内置 ADB，允许终端直接启动，保持持续保活通知有效，并用下方命令启动服务。',
                key: const ValueKey('privilege-pc-update'),
                style: theme.textTheme.bodySmall,
              ),
              Text('手动停止、手机重启、系统中止服务或接续超时后，请重新执行启动命令。',
                  style: theme.textTheme.bodySmall),
            ],
            Wrap(
              spacing: 8,
              children: [
                for (final phone in [false, true])
                  ChoiceChip(
                    key: ValueKey(phone ? 'privilege-pc-phone' : 'privilege-pc-desktop'),
                    selected: _phone == phone,
                    onSelected: (_) => setState(() => _phone = phone),
                    label: Text(phone ? '手机' : '电脑'),
                  ),
              ],
            ),
            const SizedBox(height: 6),
            Text(_phone
                ? '在已获 ADB Shell 权限的手机终端中运行。'
                : '用 USB 连接已授权的电脑，在 PowerShell 中运行。'),
            const SizedBox(height: 8),
            if (command is String && command.trim().isNotEmpty) ...[
              SelectableText(command,
                key: const ValueKey('privilege-pc-command'),
                maxLines: 5,
                style: theme.textTheme.bodySmall?.copyWith(fontFamily: 'monospace'),
              ),
              TextButton.icon(
                key: const ValueKey('privilege-pc-copy'),
                onPressed: () => _copyCommand(command),
                icon: const Icon(Icons.copy, size: 18),
                label: const Text('复制命令'),
              ),
            ] else
              Text('暂未获取启动命令，请稍后重试。', style: TextStyle(color: theme.colorScheme.error)),
            Text('重装应用后请重新复制。',
                style: theme.textTheme.bodySmall),
            const SizedBox(height: 6),
          ],
        ],
      ),
    );
  }

  @override
  Widget build(BuildContext context) {
    final colors = Theme.of(context).colorScheme;
    final installed = state['componentInstalled'] == true;
    final supported = state['wirelessSupported'] != false;
    final active = state['available'] == true;
    final helping = assistant['active'] == true;
    final selected = state['selected'] == true;
    final paired = state['paired'] == true;
    final terminal = _terminalActive;
    final terminalOption = terminal ||
        (selected && !active && _pc?['enabled'] == true && !paired);
    final showPairing = helping || (!paired && !terminalOption);
    final reconnect = state['autoReconnect'] == true;
    final onDemand = selected && state['backendOnDemand'] == true;
    final hasPolicy = state.containsKey('keepAliveMode');
    final continuous = state['keepAliveMode'] == 'continuous';
    final locked = busy || helping || state['starting'] == true;
    final timeout = state['idleTimeoutMs'];
    final release = hasPolicy
        ? ''
        : timeout is int && timeout > 0
        ? '空闲 ${(timeout / 1000).ceil()} 秒后自动释放内置服务，保留配对。'
        : '内置服务空闲后自动释放，保留配对。';
    final operationResult = state['operationResult']?.toString().trim() ?? '';
    final reconnectStatus = state['reconnectStatus']?.toString().trim() ?? '';
    final canEnable =
        installed && supported && paired && selected && !locked;
    final helperMessage = assistant['message']?.toString() ?? '';
    final message =
        error ??
        (assistant['error']?.toString().isNotEmpty == true
            ? assistant['error'].toString()
            : state['operationError']?.toString() ?? '');
    return Scaffold(
      appBar: AppBar(title: const Text('配对与启动')),
      body: ListView(
        padding: const EdgeInsets.all(16),
        children: [
          GlassSurface(
            child: Column(
              crossAxisAlignment: CrossAxisAlignment.stretch,
              children: [
                Text(
                  state['stopping'] == true
                      ? '正在停止服务…'
                      : active
                      ? '内置 ADB 运行中 · UID 2000'
                      : state['starting'] == true
                      ? '正在连接内置 ADB…'
                      : onDemand && paired && continuous && reconnect
                      ? '内置 ADB 待连接'
                      : onDemand
                      ? '内置 ADB 待命 · 按需连接'
                      : '内置 ADB 未启动',
                  style: Theme.of(context).textTheme.titleMedium?.copyWith(
                    color: active
                        ? AppTheme.successFor(
                            colors.brightness == Brightness.dark,
                          )
                        : colors.onSurface,
                  ),
                ),
                const SizedBox(height: 8),
                if (active && (terminal || state['activationSource'] == 'wireless'))
                  Text(
                    terminal
                        ? state['resumedAfterUpdate'] == true
                            ? '当前连接 · 终端启动 · 更新后已接续'
                            : '当前连接 · 终端启动'
                        : '当前连接 · 无线调试',
                    key: const ValueKey('privilege-activation-source'),
                    style: Theme.of(context).textTheme.titleSmall,
                  ),
                Text(
                  showPairing
                      ? '打开系统配对码窗口后，保持窗口可见，直接在通知栏输入配对码。'
                      : terminalOption
                      ? '终端启动和更新接续无需无线配对。无线自动重连可单独设置。'
                      : active
                      ? '已配对，无需重新配对。'
                      : '已配对，无需重新配对。请保持无线调试开启，也可输入连接端口手动启动。',
                ),
                const SizedBox(height: 12),
                FilledButton.icon(
                  key: const ValueKey('privilege-notification-start'),
                  onPressed: locked || !installed || !supported
                      ? null
                      : startAssistant,
                  icon: const Icon(Icons.notifications_active_outlined),
                  label: Text(paired
                      ? '重新配对（可选）'
                      : terminalOption
                      ? '无线配对（可选）'
                      : '通知栏配对并启动'),
                ),
                if (!notificationsAllowed)
                  TextButton(
                    key: const ValueKey('privilege-notification-settings'),
                    onPressed: () =>
                        action('privilegeNotificationSettings', {}),
                    child: const Text('打开通知设置'),
                  ),
                if (helping)
                  TextButton(
                    onPressed: submitting
                        ? null
                        : () => action('privilegePairingControl', {
                            'action': 'stop',
                          }),
                    child: const Text('结束通知栏配对'),
                  ),
                if (helperMessage.isNotEmpty)
                  Padding(
                    padding: const EdgeInsets.only(top: 8),
                    child: Text(helperMessage),
                  ),
                if (!installed)
                  TextButton.icon(
                    onPressed: busy
                        ? null
                        : () =>
                              action('privilegeControl', {'action': 'install'}),
                    icon: const Icon(Icons.download_outlined),
                    label: const Text('先下载配对组件'),
                  ),
                if (!supported) const Text('无线配对需要 Android 11 及以上。'),
                if (message.isNotEmpty)
                  Padding(
                    padding: const EdgeInsets.only(top: 8),
                    child: Text(message, style: TextStyle(color: colors.error)),
                  ),
                if (operationResult.isNotEmpty && !helping)
                  Padding(
                    padding: const EdgeInsets.only(top: 8),
                    child: Text('上次操作 · $operationResult'),
                  ),
                if (busy)
                  const Padding(
                    padding: EdgeInsets.only(top: 12),
                    child: LinearProgressIndicator(),
                  ),
              ],
            ),
          ),
          const SizedBox(height: 12),
          OutlinedButton.icon(
            key: const ValueKey('privilege-manual-connect'),
            onPressed: locked || !supported
                ? null
                : () => manual(false),
            icon: const Icon(Icons.play_arrow),
            label: const Text('输入连接端口并启动'),
          ),
          TextButton.icon(
            key: const ValueKey('privilege-manual-pair'),
            onPressed: locked || !supported
                ? null
                : () => manual(true),
            icon: const Icon(Icons.splitscreen_outlined),
            label: const Text('分屏手动配对'),
          ),
          const SizedBox(height: 8),
          GlassSurface(
            padding: const EdgeInsets.symmetric(horizontal: 12, vertical: 6),
            child: Column(
              crossAxisAlignment: CrossAxisAlignment.start,
              children: [
                Wrap(
                  alignment: WrapAlignment.spaceBetween,
                  crossAxisAlignment: WrapCrossAlignment.center,
                  children: [
                    Text(
                      selected ? '当前默认：内置 ADB' : '当前默认：外部 Shizuku',
                      style: Theme.of(context).textTheme.titleSmall,
                    ),
                    TextButton(
                      onPressed: locked
                          ? null
                          : () => action('privilegeControl', {
                              'action': 'select',
                              'provider': selected ? 'shizuku' : 'internal-adb',
                            }),
                      child: Text(selected ? '使用外部 Shizuku' : '使用内置 ADB'),
                    ),
                  ],
                ),
                SwitchListTile(
                  key: const ValueKey('privilege-auto-reconnect'),
                  contentPadding: EdgeInsets.zero,
                  title: const Text('无线自动重连'),
                  subtitle: Text(
                    !selected
                        ? '选择内置 ADB 后可开启'
                        : !installed
                        ? '无线重连需要配对组件'
                        : !paired
                        ? terminalOption ? '仅无线重连需要配对' : '请先完成本机配对'
                        : continuous
                        ? '开启后，持续保活可在更新后尝试重连'
                        : '需要时自动连接，开机后不主动启动',
                  ),
                  value: reconnect,
                  onChanged: submitting || (!reconnect && !canEnable)
                      ? null
                      : (enabled) => action('privilegeControl', {
                          'action': 'autoReconnect',
                          'enabled': enabled,
                        }),
                ),
                if (reconnectStatus.isNotEmpty)
                  Text(
                    reconnectStatus,
                    style: TextStyle(color: colors.primary),
                  ),
                Padding(
                  padding: const EdgeInsets.only(top: 4, bottom: 8),
                  child: Text(
                    '$release${reconnect ? '手动停止会关闭无线自动重连。' : '关闭无线自动重连不影响终端启动。'}重启手机后请重新打开虚拟屏和任务。',
                    style: Theme.of(context).textTheme.bodySmall,
                  ),
                ),
                if (hasPolicy) _keepAlive(context, selected && !locked),
              ],
            ),
          ),
          if (selected && _pc?['enabled'] is bool) ...[
            const SizedBox(height: 8),
            _terminalStart(context),
          ],
          const SizedBox(height: 8),
          GlassSurface(
            padding: const EdgeInsets.all(12),
            child: Column(
              crossAxisAlignment: CrossAxisAlignment.start,
              children: [
                Text(
                  _privilegeDeviceIp(state).isEmpty
                      ? '尚未获取本机网络 IP · 回环备用 127.0.0.1'
                      : '本机网络 IP：${_privilegeDeviceIp(state)}',
                  key: const ValueKey('privilege-device-ip'),
                ),
                const SizedBox(height: 4),
                if (showPairing)
                  Text(
                    _privilegeDiscoveryHint(state, true),
                    key: const ValueKey('privilege-discovered-pair'),
                  ),
                if ((!active && !terminalOption) ||
                    _privilegeDiscoveredPort(state, false) > 0)
                  Text(
                    _privilegeDiscoveryHint(state, false),
                    key: const ValueKey('privilege-discovered-connect'),
                  ),
                if (showPairing &&
                    (_privilegeDiscovery(state)['message']?.toString() ?? '')
                        .isNotEmpty)
                  Text(
                    _privilegeDiscovery(state)['message'].toString(),
                    style: Theme.of(context).textTheme.bodySmall,
                  ),
                if ((_privilegeDiscovery(state)['error']?.toString() ?? '')
                    .isNotEmpty)
                  Text(
                    _privilegeDiscovery(state)['error'].toString(),
                    style: TextStyle(color: colors.error),
                  ),
                TextButton.icon(
                  key: const ValueKey('privilege-refresh-discovery'),
                  onPressed: busy
                      ? null
                      : () =>
                            action('privilegeControl', {'action': 'discover'}),
                  icon: const Icon(Icons.refresh, size: 18),
                  label: const Text('刷新本机地址与端口'),
                ),
              ],
            ),
          ),
          const SizedBox(height: 8),
          ExpansionTile(
            title: const Text('状态与高级选项'),
            tilePadding: const EdgeInsets.symmetric(horizontal: 8),
            children: [
              ListTile(
                title: Text(
                  installed
                      ? '配对组件 ' + (state['componentVersion']?.toString() ?? '')
                      : '配对组件未安装',
                ),
              ),
              Wrap(
                spacing: 8,
                children: [
                  TextButton(
                    onPressed: busy || !active
                        ? null
                        : () => action('privilegeControl', {'action': 'stop'}),
                    child: const Text('停止服务'),
                  ),
                  TextButton(
                    onPressed: busy || (!active && !onDemand)
                        ? null
                        : () => action('openTerminal', {'backend': 'adb'}),
                    child: const Text('打开 ADB 终端'),
                  ),
                ],
              ),
              const Padding(
                padding: EdgeInsets.all(12),
                child: Text('已配对时直接填写无线调试主页的连接端口。连接端口与配对端口不同，重启后可能变化。'),
              ),
            ],
          ),
        ],
      ),
    );
  }
}

class _PrivilegeInputDialog extends StatefulWidget {
  const _PrivilegeInputDialog({required this.pair, required this.initialState});
  final bool pair;
  final Map<String, dynamic> initialState;
  @override
  State<_PrivilegeInputDialog> createState() => _PrivilegeInputDialogState();
}

class _PrivilegeInputDialogState extends State<_PrivilegeInputDialog>
    with WidgetsBindingObserver {
  final form = GlobalKey<FormState>();
  late final TextEditingController host, port;
  final code = TextEditingController();
  late Map<String, dynamic> state;
  Timer? timer, discoveryLease;
  bool submitting = false,
      reading = false,
      showHost = false,
      completed = false,
      discovering = false,
      portEdited = false,
      hostEdited = false,
      foreground = true;
  String? error, acceptedId;
  bool get canRenewDiscovery =>
      mounted &&
      foreground &&
      !completed &&
      !submitting &&
      !discovering &&
      state['busy'] != true &&
      state['stopping'] != true &&
      ModalRoute.of(context)?.isCurrent == true;
  @override
  void initState() {
    super.initState();
    WidgetsBinding.instance.addObserver(this);
    state = widget.initialState;
    host = TextEditingController(text: _privilegeAutomaticHost(state));
    final initialPort = _privilegeDiscoveredPort(state, widget.pair);
    port = TextEditingController(
      text: initialPort > 0 ? initialPort.toString() : '',
    );
    timer = Timer.periodic(const Duration(milliseconds: 500), (_) => poll());
    discoveryLease = Timer.periodic(const Duration(seconds: 10), (_) {
      if (canRenewDiscovery) discover();
    });
    Future<void>.microtask(discover);
  }

  @override
  void didChangeAppLifecycleState(AppLifecycleState value) {
    foreground = value == AppLifecycleState.resumed;
    if (canRenewDiscovery) discover();
  }

  @override
  void dispose() {
    timer?.cancel();
    discoveryLease?.cancel();
    WidgetsBinding.instance.removeObserver(this);
    host.dispose();
    port.dispose();
    code.clear();
    code.dispose();
    super.dispose();
  }

  void applyAutomatic(Map<String, dynamic> next) {
    if (submitting || completed) return;
    if (!hostEdited) {
      final address = _privilegeAutomaticHost(next);
      if (host.text != address) host.text = address;
    }
    if (!portEdited) {
      final discovered = _privilegeDiscoveredPort(next, widget.pair);
      final text = discovered > 0 ? discovered.toString() : '';
      if (port.text != text) port.text = text;
    }
  }

  Future<void> discover() async {
    if (!canRenewDiscovery) return;
    setState(() {
      discovering = true;
      error = null;
    });
    try {
      final value = await LocalBridge.call('privilegeControl', {
        'action': 'discover',
      });
      if (!mounted || completed || value is! Map) return;
      final next = Map<String, dynamic>.from(value);
      setState(() {
        state = next;
        applyAutomatic(next);
      });
    } catch (e) {
      if (mounted && !completed) setState(() => error = e.toString());
    } finally {
      if (mounted && !completed) setState(() => discovering = false);
    }
  }

  Future<void> poll() async {
    if (reading || completed || discovering) return;
    reading = true;
    try {
      final value = await LocalBridge.call('privilegeControl', {
        'action': 'state',
      });
      if (!mounted || value is! Map) return;
      final next = Map<String, dynamic>.from(value);
      applyAutomatic(next);
      if (acceptedId != null) {
        final actual = next['operationId']?.toString();
        if (actual == null || actual.isEmpty || actual != acceptedId) {
          setState(() {
            submitting = false;
            acceptedId = null;
            error = '操作状态已更新，请检查服务状态后重试。';
            state = next;
          });
        } else if (next['busy'] != true) {
          final problem = next['operationError']?.toString() ?? '';
          final confirmed =
              next['operationOutcome'] == 'succeeded' &&
              (widget.pair
                  ? next['paired'] == true
                  : next['available'] == true && next['backendUid'] == 2000);
          if (problem.isNotEmpty || !confirmed)
            setState(() {
              submitting = false;
              acceptedId = null;
              error = problem.isNotEmpty ? problem : '未确认操作成功，请检查状态后重试。';
              state = next;
            });
          else {
            timer?.cancel();
            discoveryLease?.cancel();
            setState(() {
              completed = true;
              acceptedId = null;
              submitting = false;
            });
            WidgetsBinding.instance.addPostFrameCallback((_) {
              if (mounted && ModalRoute.of(context)?.isCurrent == true)
                Navigator.of(context).pop(next);
            });
          }
        } else {
          setState(() => state = next);
        }
      } else {
        setState(() => state = next);
      }
    } catch (e) {
      if (mounted) setState(() => error = e.toString());
    } finally {
      reading = false;
    }
  }

  Future<void> submit() async {
    if (submitting || !form.currentState!.validate()) return;
    setState(() {
      submitting = true;
      error = null;
    });
    try {
      final value = await LocalBridge.call('privilegeControl', {
        'action': widget.pair ? 'pair' : 'activate',
        'host': host.text.trim(),
        'port': int.parse(port.text),
        if (widget.pair) 'code': code.text,
      });
      if (!mounted) return;
      if (value is! Map) throw StateError('操作状态异常');
      final next = Map<String, dynamic>.from(value);
      acceptedId =
          next['acceptedOperationId']?.toString() ??
          next['operationId']?.toString();
      if (acceptedId == null || acceptedId!.isEmpty)
        throw StateError('操作编号缺失，请刷新后重试。');
      code.clear();
      setState(() => state = next);
      await poll();
    } catch (e) {
      if (mounted)
        setState(() {
          submitting = false;
          error = e.toString();
        });
    }
  }

  String? portError(String? value) {
    final parsed = int.tryParse(value ?? '');
    return parsed == null || parsed < 1 || parsed > 65535
        ? '请输入 1–65535 的端口号'
        : null;
  }

  @override
  Widget build(BuildContext context) {
    final colors = Theme.of(context).colorScheme;
    final helping =
        state['pairingAssistant'] is Map &&
        (state['pairingAssistant'] as Map)['active'] == true;
    final installed = state['componentInstalled'] == true;
    final automaticPort = _privilegeDiscoveredPort(state, widget.pair);
    final candidates = _privilegeCandidates(state, widget.pair);
    return PopScope(
      canPop: !submitting,
      child: AlertDialog(
        title: Text(widget.pair ? '分屏手动配对' : '连接并启动'),
        scrollable: true,
        insetPadding: const EdgeInsets.symmetric(horizontal: 16, vertical: 16),
        content: SizedBox(
          width: 360,
          child: Form(
            key: form,
            child: Column(
              mainAxisSize: MainAxisSize.min,
              crossAxisAlignment: CrossAxisAlignment.stretch,
              children: [
                Text(
                  widget.pair
                      ? '请用分屏同时显示系统配对码窗口和本输入框。配对码可在通知栏输入，保持系统窗口可见。'
                      : '填写无线调试主页“IP 地址与端口”中的连接端口。',
                ),
                const SizedBox(height: 12),
                TextFormField(
                  key: ValueKey(
                    widget.pair
                        ? 'privilege-pair-port'
                        : 'privilege-connect-port',
                  ),
                  controller: port,
                  enabled: !submitting,
                  onChanged: (_) => setState(() => portEdited = true),
                  keyboardType: TextInputType.number,
                  inputFormatters: [
                    FilteringTextInputFormatter.digitsOnly,
                    LengthLimitingTextInputFormatter(5),
                  ],
                  validator: portError,
                  decoration: InputDecoration(
                    labelText: widget.pair ? '配对端口' : '连接端口',
                    helperText: portEdited
                        ? '手动填写，自动刷新不会覆盖'
                        : automaticPort > 0
                        ? '已自动填入当前发现的端口'
                        : null,
                    helperMaxLines: 2,
                    border: const OutlineInputBorder(),
                  ),
                ),
                if (widget.pair)
                  Padding(
                    padding: const EdgeInsets.only(top: 12),
                    child: TextFormField(
                      key: const ValueKey('privilege-pair-code'),
                      controller: code,
                      enabled: !submitting,
                      obscureText: true,
                      autocorrect: false,
                      enableSuggestions: false,
                      keyboardType: TextInputType.number,
                      inputFormatters: [
                        FilteringTextInputFormatter.digitsOnly,
                        LengthLimitingTextInputFormatter(6),
                      ],
                      validator: (v) =>
                          v != null && RegExp(r'^\d{6}$').hasMatch(v)
                          ? null
                          : '请输入六位配对码',
                      decoration: const InputDecoration(
                        labelText: '六位配对码',
                        border: OutlineInputBorder(),
                      ),
                    ),
                  ),
                Padding(
                  padding: const EdgeInsets.only(top: 8),
                  child: Text(
                    _privilegeDiscoveryHint(state, widget.pair),
                    key: const ValueKey('privilege-dialog-discovery-status'),
                    style: Theme.of(context).textTheme.bodySmall,
                  ),
                ),
                if ((_privilegeDiscovery(state)['error']?.toString() ?? '')
                    .isNotEmpty)
                  Text(
                    _privilegeDiscovery(state)['error'].toString(),
                    style: TextStyle(color: colors.error),
                  ),
                Wrap(
                  spacing: 8,
                  children: [
                    TextButton.icon(
                      key: const ValueKey('privilege-dialog-refresh-discovery'),
                      onPressed: submitting || discovering ? null : discover,
                      icon: const Icon(Icons.refresh, size: 18),
                      label: Text(discovering ? '正在刷新…' : '刷新自动发现'),
                    ),
                    if (automaticPort > 0 && (portEdited || hostEdited))
                      TextButton(
                        key: const ValueKey('privilege-use-discovered'),
                        onPressed: submitting
                            ? null
                            : () => setState(() {
                                portEdited = false;
                                hostEdited = false;
                                applyAutomatic(state);
                              }),
                        child: const Text('使用自动发现结果'),
                      ),
                  ],
                ),
                if (automaticPort == 0 && candidates.isNotEmpty)
                  for (final candidate in candidates)
                    TextButton(
                      onPressed: submitting
                          ? null
                          : () => setState(() {
                              host.text = candidate['host'].toString();
                              port.text = candidate['port'].toString();
                              hostEdited = true;
                              portEdited = true;
                            }),
                      child: Text(
                        '使用 ${candidate['host']}:${candidate['port']}',
                      ),
                    ),
                TextButton(
                  key: const ValueKey('privilege-toggle-host'),
                  onPressed: submitting
                      ? null
                      : () => setState(() => showHost = !showHost),
                  child: Text(showHost ? '收起本机地址' : '本机地址：' + host.text),
                ),
                if (showHost)
                  TextFormField(
                    key: const ValueKey('privilege-host'),
                    controller: host,
                    enabled: !submitting,
                    onChanged: (_) => setState(() => hostEdited = true),
                    autocorrect: false,
                    validator: (v) =>
                        v == null || v.trim().isEmpty ? '请输入本机地址' : null,
                    decoration: const InputDecoration(
                      labelText: '本机地址',
                      border: OutlineInputBorder(),
                    ),
                  ),
                if (!installed)
                  TextButton(
                    onPressed: submitting
                        ? null
                        : () async {
                            await LocalBridge.call('privilegeControl', {
                              'action': 'install',
                            });
                            await poll();
                          },
                    child: const Text('先下载配对组件'),
                  ),
                if (helping) const Text('通知栏配对正在进行，请先结束助手再手动提交。'),
                if (submitting)
                  const Padding(
                    padding: EdgeInsets.only(top: 8),
                    child: LinearProgressIndicator(),
                  ),
                if (error != null)
                  Padding(
                    padding: const EdgeInsets.only(top: 8),
                    child: Text(error!, style: TextStyle(color: colors.error)),
                  ),
              ],
            ),
          ),
        ),
        actions: [
          TextButton(
            key: const ValueKey('privilege-dialog-cancel'),
            onPressed: submitting ? null : () => Navigator.of(context).pop(),
            child: const Text('取消'),
          ),
          FilledButton(
            key: ValueKey(
              widget.pair
                  ? 'privilege-pair-submit'
                  : 'privilege-connect-submit',
            ),
            onPressed: submitting || helping || !installed ? null : submit,
            child: Text(
              submitting
                  ? '处理中…'
                  : widget.pair
                  ? '配对'
                  : '启动',
            ),
          ),
        ],
      ),
    );
  }
}
