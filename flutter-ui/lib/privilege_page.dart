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
  String? error;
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
    if (foreground && !dialogOpen && ModalRoute.of(context)?.isCurrent == true)
      refresh(discover: canRenewDiscovery);
  }

  @override
  void dispose() {
    timer?.cancel();
    discoveryLease?.cancel();
    WidgetsBinding.instance.removeObserver(this);
    super.dispose();
  }

  Future<void> refresh({bool discover = false}) async {
    if (reading) {
      // The 2 s status poll and 10 s renewal can fire on the same tick. Queue one
      // renewal rather than silently dropping every lease extension behind a read.
      if (discover && canRenewDiscovery) discoveryPending = true;
      return;
    }
    reading = true;
    try {
      final reply = await LocalBridge.call('privilegeControl', {
        'action': discover ? 'discover' : 'state',
      });
      if (mounted && reply is Map)
        setState(() => state = Map<String, dynamic>.from(reply));
    } catch (e) {
      if (mounted) setState(() => error = e.toString());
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
    setState(() {
      submitting = true;
      error = null;
    });
    try {
      await LocalBridge.call(method, args);
      await refresh();
    } catch (e) {
      if (mounted) setState(() => error = e.toString());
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
        state = reply;
        error = null;
      });
    await refresh();
  }

  @override
  Widget build(BuildContext context) {
    final colors = Theme.of(context).colorScheme;
    final installed = state['componentInstalled'] == true;
    final supported = state['wirelessSupported'] != false;
    final active = state['available'] == true;
    final helping = assistant['active'] == true;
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
                  active
                      ? '内置 ADB 运行中 · UID 2000'
                      : state['stopping'] == true
                      ? '正在停止服务…'
                      : '内置 ADB 未启动',
                  style: Theme.of(context).textTheme.titleMedium?.copyWith(
                    color: active
                        ? AppTheme.successFor(colors.brightness == Brightness.dark)
                        : colors.onSurface,
                  ),
                ),
                const SizedBox(height: 8),
                const Text('打开系统配对码窗口后，保持窗口可见，直接在通知栏输入配对码。'),
                const SizedBox(height: 12),
                FilledButton.icon(
                  key: const ValueKey('privilege-notification-start'),
                  onPressed: busy || helping || !installed || !supported
                      ? null
                      : startAssistant,
                  icon: const Icon(Icons.notifications_active_outlined),
                  label: const Text('通知栏配对并启动'),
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
                if ((state['operationResult']?.toString() ?? '').isNotEmpty &&
                    !helping)
                  Padding(
                    padding: const EdgeInsets.only(top: 8),
                    child: Text(state['operationResult'].toString()),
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
            onPressed: busy || helping || !supported
                ? null
                : () => manual(false),
            icon: const Icon(Icons.play_arrow),
            label: const Text('输入连接端口并启动'),
          ),
          TextButton.icon(
            key: const ValueKey('privilege-manual-pair'),
            onPressed: busy || helping || !supported
                ? null
                : () => manual(true),
            icon: const Icon(Icons.splitscreen_outlined),
            label: const Text('分屏手动配对'),
          ),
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
                Text(
                  _privilegeDiscoveryHint(state, true),
                  key: const ValueKey('privilege-discovered-pair'),
                ),
                Text(
                  _privilegeDiscoveryHint(state, false),
                  key: const ValueKey('privilege-discovered-connect'),
                ),
                if ((_privilegeDiscovery(state)['message']?.toString() ?? '')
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
                subtitle: Text(
                  state['selected'] == true ? '当前默认：内置 ADB' : '当前默认：外部 Shizuku',
                ),
              ),
              Wrap(
                spacing: 8,
                children: [
                  TextButton(
                    onPressed: busy || helping
                        ? null
                        : () => action('privilegeControl', {
                            'action': 'select',
                            'provider': 'internal-adb',
                          }),
                    child: const Text('使用内置 ADB'),
                  ),
                  TextButton(
                    onPressed: busy || helping
                        ? null
                        : () => action('privilegeControl', {
                            'action': 'select',
                            'provider': 'shizuku',
                          }),
                    child: const Text('使用外部 Shizuku'),
                  ),
                  TextButton(
                    onPressed: busy || !active
                        ? null
                        : () => action('privilegeControl', {'action': 'stop'}),
                    child: const Text('停止服务'),
                  ),
                  TextButton(
                    onPressed: !active
                        ? null
                        : () => action('openTerminal', {'backend': 'adb'}),
                    child: const Text('打开 ADB 终端'),
                  ),
                ],
              ),
              const Padding(
                padding: EdgeInsets.all(12),
                child: Text('已配对时直接填写无线调试主页的连接端口。配对端口与连接端口不同；重启手机后需重新启动服务。'),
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
