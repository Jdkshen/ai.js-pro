part of 'main.dart';

typedef _DisplayApp = ({
  String packageName,
  String label,
  String iconKey,
  bool game,
  List<String> pending,
  String orientation,
});

// Let Flutter's scroll-aware image pipeline defer work during fast flings,
// share in-flight requests and evict decoded icons through its bounded LRU.
class _VdAppIcon extends ImageProvider<_VdAppIcon> {
  const _VdAppIcon(this.packageName, this.revision, this.brightness);

  final String packageName, revision;
  final Brightness brightness;

  @override
  int get hashCode => Object.hash(packageName, revision, brightness);

  @override
  bool operator ==(Object other) =>
      other is _VdAppIcon &&
      packageName == other.packageName &&
      revision == other.revision &&
      brightness == other.brightness;

  @override
  Future<_VdAppIcon> obtainKey(ImageConfiguration configuration) async => this;

  @override
  ImageStreamCompleter loadImage(_VdAppIcon key, ImageDecoderCallback decode) =>
      OneFrameImageStreamCompleter(key._load());

  Future<ImageInfo> _load() async {
    final reply = await LocalBridge.call('virtualDisplayControl', {
      'op': 'appIcon',
      'packageName': packageName,
    });
    if (reply is! Map || reply['ok'] != true || reply['png'] is! String) {
      throw StateError('应用图标暂不可用');
    }
    final bytes = base64Decode(reply['png'] as String);
    return ImageInfo(image: await decodeImageFromList(bytes));
  }
}

Widget _vdAppIcon(_DisplayApp app, ThemeData theme) {
  final placeholder = Icon(
    Icons.apps_rounded,
    color: theme.colorScheme.onSurfaceVariant,
    size: 26,
  );
  return ExcludeSemantics(
    child: SizedBox.square(
      dimension: 38,
      child: app.iconKey.isEmpty
          ? placeholder
          : Image(
              image: _VdAppIcon(app.packageName, app.iconKey, theme.brightness),
              fit: BoxFit.contain,
              frameBuilder: (_, child, frame, _) =>
                  frame == null ? placeholder : child,
              errorBuilder: (_, _, _) => placeholder,
            ),
    ),
  );
}

// The host's selected provider is authoritative. Only older replies without
// a provider use the external Shizuku flags. Standby can start a new display,
// but is never proof of a running service or of ownership of an active one.
class _VdBackend {
  const _VdBackend(this.state);
  final Map? state;

  bool get _legacy => state?.containsKey('backend') == false;
  bool get internal => state?['backend'] == 'internal-adb';
  Object? get _running => state?[_legacy ? 'shizukuRunning' : 'backendRunning'];
  Object? get _authorized =>
      state?[_legacy ? 'shizukuAuthorized' : 'backendAuthorized'];
  bool get valid =>
      (_legacy || internal || state?['backend'] == 'shizuku') &&
      _running is bool &&
      _authorized is bool;
  bool get running => _running == true;
  bool get connected => valid && running && _authorized == true;
  bool get onDemand => internal && state?['backendOnDemand'] == true;
  bool get canStart =>
      connected || (valid && onDemand && !running && state?['active'] == false);
  String get error {
    final message = state?['backendError']?.toString().trim() ?? '';
    if (message.isNotEmpty) return message;
    if (!valid) return '未能确认虚拟屏连接状态，请刷新';
    return internal
        ? '请在「虚拟屏 → 连接设置」通过终端或无线调试启动内置 ADB'
        : '请从侧栏打开「虚拟屏」，启动 Shizuku 并完成授权';
  }
}

// The selected service can be idle while Android still has displays from a
// previous service. A missing or malformed inventory never authorizes cleanup.
class _VdSystemCheck {
  const _VdSystemCheck(this.verified, this.ids, this.error);

  final bool verified;
  final List<int> ids;
  final String error;
  bool get clear => verified && ids.isEmpty;

  static _VdSystemCheck read(Map? state) {
    final check = state?['systemCheck'];
    if (check is! Map) return const _VdSystemCheck(false, [], '');
    final raw = check['residuals'];
    final error = check['error']?.toString().trim() ?? '';
    final ids = <int>{};
    if (raw is List) {
      for (final item in raw.whereType<Map>()) {
        final id = item['displayId'];
        if (id is int && id > 0) ids.add(id);
      }
    }
    final verified =
        check['verified'] == true &&
        error.isEmpty &&
        raw is List &&
        raw.length == ids.length;
    return _VdSystemCheck(verified, ids.toList()..sort(), error);
  }

  // _VdScreen.parse drops malformed and inactive rows, so explicitly
  // check that all three slots are idle before offering a destructive action.
  static bool allIdle(Map? state) {
    final screens = state?['screens'];
    if (state?['active'] != false || screens is! List || screens.length != 3)
      return false;
    final slots = {1, 2, 3};
    return screens.every(
      (row) =>
          row is Map &&
          row['slot'] is int &&
          slots.remove(row['slot']) &&
          row['active'] == false &&
          row['displayId'] == -1,
    );
  }

  // Only echo the process identities confirmed by the user. Neither a PID
  // alone nor an altered inventory after the dialog is a valid target.
  static List<Map<String, Object>> services(Map state) {
    const error = '未能核验旧服务列表，请刷新后再检查';
    final raw = state['legacyServices'];
    if (raw is! List) throw error;
    final pids = <int>{};
    final result = <Map<String, Object>>[];
    for (final item in raw) {
      if (item is! Map) throw error;
      final pid = item['pid'], ticks = item['startTicks'];
      if (pid is! int ||
          pid <= 0 ||
          !pids.add(pid) ||
          ticks is! String ||
          !RegExp(r'^[0-9]+$').hasMatch(ticks))
        throw error;
      result.add({'pid': pid, 'startTicks': ticks});
    }
    return result;
  }
}

/// Displays belong to the service and survive leaving this page.
class VirtualDisplayPage extends StatefulWidget {
  const VirtualDisplayPage({super.key});

  @override
  State<VirtualDisplayPage> createState() => _VirtualDisplayPageState();
}

class _VirtualDisplayPageState extends State<VirtualDisplayPage>
    with WidgetsBindingObserver {
  final _search = TextEditingController();
  List<_DisplayApp>? _apps;
  int _slot = 1;
  Map? _state;
  // Passive status does not start ADB to enumerate processes. Keep a warning
  // from the last explicit inspection, never reuse its identities for cleanup.
  int _lastLegacyCount = 0;
  Map<int, _VdScreen> get _screens => _VdScreen.parse(_state?['screens']);
  String? _busy, _error, _appError;
  bool _loadingApps = false, _refreshPending = false;
  int? _pendingSlot;
  bool _choosingApp = false;
  late final StreamSubscription<Map<String, dynamic>> _previewHidden;
  late final StreamSubscription<Map<String, dynamic>> _taskChanges;
  Timer? _scriptRefresh;
  bool _scriptsChanged = false;
  List<Map> get _scripts =>
      (_state?['scripts'] as List?)
          ?.whereType<Map>()
          .where(
            (task) =>
                task['runId'] is String && (task['runId'] as String).isNotEmpty,
          )
          .toList() ??
      const <Map>[];

  void _syncScripts() {
    _scriptRefresh?.cancel();
    _scriptRefresh = Timer(const Duration(milliseconds: 180), () async {
      final display = _display;
      if (!mounted || display == null) return;
      if (_busy != null) {
        _scriptsChanged = true;
        return;
      }
      final slot = _slot;
      final previous = _state;
      try {
        final reply = await LocalBridge.call('virtualDisplayControl', {
          'op': 'status',
          'slot': slot,
        });
        if (!mounted ||
            slot != _slot ||
            previous != _state ||
            _busy != null ||
            reply is! Map ||
            reply['ok'] != true)
          return;
        if (reply['active'] != true || reply['displayId'] != display) {
          _refresh();
          return;
        }
        setState(
          () => _state = {
            ...?_state,
            'scripts': reply['scripts'],
            'screens': reply['screens'],
            'systemCheck': reply['systemCheck'],
          },
        );
      } catch (_) {
        // An event cannot establish that a script has stopped. Keep the last confirmed state.
      }
    });
  }

  bool get _floatingPreview => _preview
      ? (_state?['floating'] == true)
      : (_state?['floatingAvailable'] == true);

  String _message(Object e) => (e is StateError ? e.message : e.toString())
      .replaceFirst(RegExp(r'^(Bad state: )+'), '');

  int? get _display =>
      _state?['active'] == true ? _state!['displayId'] as int : null;
  bool get _preview => _display != null && _state?['previewActive'] == true;
  bool get _collapsed =>
      _preview && _floatingPreview && _state?['collapsed'] == true;
  bool get _trustedDisplay =>
      _display != null && _state?['trustedDisplay'] == true;
  _VdBackend get _backend => _VdBackend(_state);
  bool get _ready => _backend.canStart;

  @override
  void initState() {
    super.initState();
    WidgetsBinding.instance.addObserver(this);
    _taskChanges = LocalBridge.taskChanged.listen((event) {
      if (!mounted) return;
      if (event['reason'] == 'vd_changed') {
        if (_busy != null) {
          _refreshPending = true;
        } else {
          _run('正在读取状态', () async {
            await _request('status');
          }, reading: true);
        }
      } else if (_display != null) {
        _syncScripts();
      }
    });
    _previewHidden = LocalBridge.vdPreviewHidden.listen((event) {
      if (!mounted) return;
      // Each floating window reports its own Android display, not its UI
      // slot. A delayed hide/collapse from a prior display must not change
      // this screen, even when the slot has since been restarted.
      final id = event['displayId'];
      if (id is! int || id <= 0 || id != _display) return;
      if (_busy != null) {
        _refreshPending = true;
        return;
      }
      final compact = event['collapsed'];
      if (compact is bool && _preview && _floatingPreview) {
        setState(() => _state = {...?_state, 'collapsed': compact});
        return;
      }
      if (event['shown'] == true &&
          _preview &&
          _floatingPreview &&
          !_collapsed) {
        return;
      }
      if (event['shown'] != true && compact == null && !_preview) return;
      _run('正在读取状态', () async {
        await _request('status');
      }, reading: true);
    });
    _refresh();
  }

  @override
  void dispose() {
    WidgetsBinding.instance.removeObserver(this);
    _previewHidden.cancel();
    _taskChanges.cancel();
    _scriptRefresh?.cancel();
    _search.dispose();
    super.dispose();
  }

  @override
  void didChangeAppLifecycleState(AppLifecycleState state) {
    if (state != AppLifecycleState.resumed) return;
    if (_busy == null) {
      _refresh();
    } else {
      _refreshPending = true;
    }
  }

  Future<Map> _request(String op, [Map<String, dynamic>? args]) async {
    final reply = await LocalBridge.call('virtualDisplayControl', {
      'op': op,
      if (op != 'apps' && op != 'appSettings') 'slot': _slot,
      if (op == 'start') ..._VdSize.startArgs(_slot),
      ...?args,
    });
    if (reply is! Map) throw '虚拟屏返回格式异常，请刷新状态';
    if (reply['ok'] != true) throw reply['error']?.toString() ?? '虚拟屏操作未完成';
    if (op == 'apps') return reply;
    if (op == 'appSettings') {
      if (reply['opened'] != true) throw '未能打开应用设置';
      return reply;
    }
    final id = reply['displayId'];
    final backend = _VdBackend(reply);
    if (reply['active'] is! bool ||
        !backend.valid ||
        (reply['active'] == true &&
            (id is! int || id <= 0 || reply['previewActive'] is! bool))) {
      throw '未能确认虚拟屏状态，请刷新';
    }
    if (reply['active'] == true && !backend.connected) throw backend.error;
    if (mounted) setState(() => _state = reply);
    return reply;
  }

  Future<void> _loadApps() async {
    if (_loadingApps) return;
    setState(() {
      _loadingApps = true;
      _appError = null;
    });
    try {
      final rows = (await _request('apps'))['apps'];
      if (rows is! List) throw '无法读取可启动应用';
      _apps = [
        for (final app in rows.whereType<Map>())
          if (app['packageName'] is String &&
              (app['packageName'] as String).isNotEmpty)
            (
              packageName: app['packageName'] as String,
              label: app['label']?.toString() ?? app['packageName'] as String,
              iconKey: app['iconKey']?.toString() ?? '',
              game: app['game'] == true,
              pending: app['pendingPermissions'] is List
                  ? (app['pendingPermissions'] as List)
                        .whereType<String>()
                        .map((item) => item.trim())
                        .where((item) => item.isNotEmpty)
                        .toSet()
                        .toList()
                  : const <String>[],
              orientation: app['orientation'] is String
                  ? app['orientation'] as String
                  : 'unspecified',
            ),
      ];
    } catch (e) {
      _appError = _message(e);
    } finally {
      if (mounted) setState(() => _loadingApps = false);
    }
  }

  Future<void> _run(
    String title,
    Future<void> Function() action, {
    bool reading = false,
  }) async {
    if (_busy != null) return;
    setState(() {
      _busy = title;
      _error = null;
    });
    try {
      await action();
    } catch (e) {
      if (!mounted) return;
      _error = _message(e);
      _state = null;
      if (!reading) {
        // A screen can be removed or replaced while a request is in flight.
        // Re-read its identity. Never retry a mutation on the replacement.
        try {
          await _request('status');
        } catch (_) {
          // Keep the original operation error.
        }
      }
    } finally {
      if (mounted) {
        final pendingSlot = _pendingSlot;
        _pendingSlot = null;
        setState(() => _busy = null);
        if (pendingSlot != null && pendingSlot != _slot) {
          // A screen chosen while busy (returning from the compare page) must win over the
          // background refresh; selecting it re-reads that slot's state.
          _refreshPending = false;
          _scriptsChanged = false;
          await _selectSlot(pendingSlot);
        } else {
          if (_scriptsChanged) {
            _scriptsChanged = false;
            _syncScripts();
          }
          if (_refreshPending) {
            _refreshPending = false;
            if (_error == null) _refresh();
          }
        }
      }
    }
  }

  Future<void> _refresh() => _run('正在读取状态', () async {
    // Grants can change inside the enlarged preview as well as in Settings.
    await _request('status');
    if (mounted) await _loadApps();
  }, reading: true);

  Future<void> _show(int display, bool on) async {
    await _request('preview', {'displayId': display, 'on': on});
    if (mounted && (_display != display || _preview != on)) {
      throw '未确认小窗状态，请刷新';
    }
  }

  Future<void> _chooseScript() async {
    if (!_ready || _busy != null || _choosingApp) return;
    FocusScope.of(context).unfocus();
    final selectedDisplay = _display;
    _choosingApp = true;
    final String? path;
    try {
      path = await Navigator.of(context).push<String>(
        MaterialPageRoute(builder: (_) => _VdScriptPicker(slot: _slot)),
      );
    } finally {
      _choosingApp = false;
    }
    if (!mounted || path == null) return;
    if (!_ready || _display != selectedDisplay || _busy != null) {
      message(context, '虚拟屏状态已变化，请重新选择脚本');
      return;
    }
    final selectedPath = path;
    await _run(
      '正在运行脚本',
      () => _runDisplayScript(
        context,
        selectedPath,
        selectedDisplay,
        request: _request,
      ),
    );
  }

  bool _sampling = false;

  Future<void> _sampleFps(int display) async {
    if (_sampling || _busy != null || display != _display) return;
    final slot = _slot;
    setState(() => _sampling = true);
    String report;
    try {
      final reply = await LocalBridge.call('virtualDisplayControl', {
        'op': 'sampleFps',
        'slot': slot,
        'displayId': display,
      });
      if (reply is! Map) throw '未收到有效帧率';
      if (reply['ok'] != true) throw reply['error'] ?? '暂时无法测量帧率';
      final app = reply['appLayerFps'], preview = reply['previewFps'];
      if (reply['displayId'] != display || reply['slot'] != slot || app is! num) {
        throw '虚拟屏已变化，请刷新后重试';
      }
      report = [
        '${reply['package']}',
        '',
        '应用图层  ${app.toStringAsFixed(1)} 帧/秒',
        if (preview is num) '小窗预览  ${preview.toStringAsFixed(1)} 帧/秒',
        '近 ${reply['spanMs']} 毫秒 · ${reply['frameCount']} 帧',
        '',
        '测量的是系统实际呈现的应用画面。小窗节能只控制预览刷新。',
        if (app > 32)
          '建议先在游戏内选择 30 帧。若更在意发热，可保存进度后停止此屏，在分辨率设置里选择低负载尺寸。',
      ].join('\n');
    } catch (error) {
      report = _message(error);
    } finally {
      if (mounted) setState(() => _sampling = false);
    }
    if (!mounted || _slot != slot || _display != display ||
        ModalRoute.isCurrentOf(context) != true) return;
    await showDialog<void>(
      context: context,
      builder: (ctx) => AlertDialog(
        title: Text('屏 $slot · 帧率检测'),
        scrollable: true,
        content: Text(report),
        actions: [
          TextButton(onPressed: () => Navigator.pop(ctx), child: const Text('关闭')),
        ],
      ),
    );
  }

  Future<void> _gameFps(_DisplayApp app) async {
    if (!_ready || _busy != null || _choosingApp) return;
    FocusScope.of(context).unfocus();
    _choosingApp = true;
    try {
      await showDialog<void>(
        context: context,
        barrierDismissible: false,
        builder: (_) => _VdGameFpsDialog(app: app, preview: _preview),
      );
    } finally {
      _choosingApp = false;
    }
  }

  Future<void> _launch(_DisplayApp app) async {
    if (!_ready || _busy != null || _choosingApp) return;
    FocusScope.of(context).unfocus();
    final (
      :label,
      :packageName,
      :pending,
      :orientation,
      iconKey: _,
      game: _,
    ) = app;
    // Only orient a new display. An existing display may contain background
    // tasks even when no script, preview or recent frame is visible here.
    if (_display == null) {
      await _run('正在启动', () async {
        final size = _VdSize._custom[_slot] ?? _VdSize.parse(_state?['phone']);
        final rotate = size != null &&
            ((orientation == 'landscape' && size.width < size.height) ||
                (orientation == 'portrait' && size.width > size.height));
        await _request('start', {
          if (rotate) ...{'w': size.height, 'h': size.width, 'dpi': size.dpi},
        });
        if (mounted && _display == null) throw '虚拟屏未启动';
      });
      if (!mounted || _error != null || _busy != null || !_ready) return;
    }
    final display = _display;
    if (display == null) return;
    if (pending.isNotEmpty && !_trustedDisplay) {
      _choosingApp = true;
      final String? choice;
      try {
        choice = await showDialog<String>(
          context: context,
          builder: (ctx) => AlertDialog(
            // The system usually places PiP above the bottom right of the page.
            // Keep the confirmation buttons away from that overlay.
            alignment: _preview ? Alignment.topCenter : null,
            scrollable: true,
            title: Text('打开「$label」？'),
            content: Text(
              '尚未授权：${pending.join("、")}。\n\n当前虚拟屏未确认支持系统权限弹窗。若应用申请权限，系统可能切回主屏。也可以先在主屏的应用设置中手动选择权限。',
            ),
            actions: [
              TextButton(
                onPressed: () => Navigator.pop(ctx),
                child: const Text('取消'),
              ),
              TextButton(
                onPressed: () => Navigator.pop(ctx, 'settings'),
                child: const Text('应用设置'),
              ),
              FilledButton(
                onPressed: () => Navigator.pop(ctx, 'launch'),
                child: const Text('继续启动'),
              ),
            ],
          ),
        );
      } finally {
        _choosingApp = false;
      }
      if (!mounted || choice == null || _busy != null) return;
      if (_display != display || !_ready) {
        message(context, '虚拟屏状态已变化，请重新选择应用');
        return;
      }
      if (choice == 'settings') {
        await _run('正在打开应用设置', () async {
          await _request('appSettings', {'packageName': packageName});
        });
        return;
      }
    }
    await _run('正在打开 $label', () async {
      await _request('launch', {
        'displayId': display,
        'packageName': packageName,
      });
      if (!mounted) return;
      if (_display != display) throw '虚拟屏已变化，请重新选择应用';
      if (!_preview) await _show(display, true);
    });
  }

  Future<void> _stopScript(int display, String runId) async {
    if (_busy != null || display != _display) return;
    await _run('正在停止脚本', () async {
      final result = await _request('stopScript', {
        'displayId': display,
        'runId': runId,
      });
      if (result['stopRequested'] != true) throw '停止请求未确认，请刷新';
      if (mounted &&
          _display == display &&
          _scripts.any((t) => t['runId'] == runId)) {
        message(context, '已请求停止，等待脚本退出');
        _syncScripts();
      }
    });
  }

  Widget _runningScripts(BuildContext context, int display) {
    final theme = Theme.of(context);
    return Column(
      crossAxisAlignment: CrossAxisAlignment.stretch,
      children: [
        for (final task in _scripts)
          ListTile(
            key: ValueKey(task['runId'] as String),
            dense: true,
            contentPadding: EdgeInsets.zero,
            title: Text(
              task['name']?.toString() ?? '脚本',
              maxLines: 2,
              overflow: TextOverflow.ellipsis,
            ),
            subtitle: Text(
              [
                task['engine'] ?? '',
                if (task['startedAt'] is int)
                  TimeOfDay.fromDateTime(
                    DateTime.fromMillisecondsSinceEpoch(
                      task['startedAt'] as int,
                    ),
                  ).format(context),
              ].join(' · '),
            ),
            trailing: TextButton.icon(
              icon: const Icon(Icons.stop_rounded, size: 18),
              style: TextButton.styleFrom(
                foregroundColor: theme.colorScheme.error,
              ),
              onPressed: _busy != null || task['stopping'] == true
                  ? null
                  : () => _stopScript(display, task['runId'] as String),
              label: Text(task['stopping'] == true ? '停止中' : '停止'),
            ),
          ),
        const Divider(),
        Text('选择应用', style: theme.textTheme.titleMedium),
      ],
    );
  }

  Future<void> _stop(int display) async {
    final stop = await showDialog<bool>(
      context: context,
      builder: (ctx) => AlertDialog(
        alignment: _preview ? Alignment.topCenter : null,
        scrollable: true,
        title: Text('停止虚拟屏 $_slot？'),
        content: const Text('屏内脚本将停止，应用将关闭，未保存的内容可能丢失。要保留任务，请只隐藏小窗。'),
        actions: [
          TextButton(
            onPressed: () => Navigator.pop(ctx),
            child: const Text('取消'),
          ),
          TextButton(
            onPressed: () => Navigator.pop(ctx, true),
            child: const Text('确认停止'),
          ),
        ],
      ),
    );
    if (!mounted || stop != true || _display != display) return;
    await _run('正在停止', () async {
      final result = await _request('stop', {'displayId': display});
      if (result['active'] == true && result['displayId'] == display) {
        throw '虚拟屏 ID $display 仍在运行，请刷新后检查';
      }
      final check = _VdSystemCheck.read(result);
      if (!check.verified || check.ids.contains(display)) {
        throw '未能确认系统已释放虚拟屏 ID $display，请检查系统状态';
      }
    });
  }

  Future<void> _inspectLegacy() async {
    if (_busy != null || !_ready || _display != null || _screens.isNotEmpty)
      return;
    Map? inspection;
    final services = <Map<String, Object>>[];
    await _run('正在检查旧服务', () async {
      final result = await _request('inspectLegacy');
      final check = _VdSystemCheck.read(result);
      if (!mounted || !check.verified) return;
      if (!_VdSystemCheck.allIdle(result)) throw '无法确认三块虚拟屏均已停止，请刷新';
      services.addAll(_VdSystemCheck.services(result));
      _lastLegacyCount = services.length;
      if (check.clear && services.isEmpty) {
        message(context, '未发现残留虚拟屏或旧服务');
      } else {
        inspection = result;
      }
    });
    final before = inspection;
    if (!mounted || before == null) return;
    if (!identical(_state, before) || _busy != null) {
      message(context, '虚拟屏状态已变化，请重新检查');
      return;
    }
    final check = _VdSystemCheck.read(before);
    final summary = [
      if (services.isNotEmpty) '${services.length} 个旧服务',
      if (check.ids.isNotEmpty) '虚拟屏 ID ${check.ids.join('、')}',
    ].join('，');
    final confirmed = await showDialog<bool>(
      context: context,
      builder: (ctx) => AlertDialog(
        scrollable: true,
        title: const Text('清理旧服务？'),
        content: Text(
          '发现 $summary。清理会结束 AI.js Pro 的旧虚拟屏服务和屏内任务。'
          '未保存的内容可能丢失，请先保存。\n\n'
          '只处理已确认属于本应用的旧服务。不会处理其他应用或归属不明的服务。',
        ),
        actions: [
          TextButton(
            onPressed: () => Navigator.pop(ctx),
            child: const Text('取消'),
          ),
          TextButton(
            onPressed: () => Navigator.pop(ctx, true),
            style: TextButton.styleFrom(
              foregroundColor: Theme.of(ctx).colorScheme.error,
            ),
            child: const Text('确认清理'),
          ),
        ],
      ),
    );
    if (!mounted || confirmed != true) return;
    if (_busy != null || !identical(_state, before)) {
      message(context, '虚拟屏状态已变化，请重新确认');
      return;
    }
    await _run('正在清理并核验', () async {
      final result = await _request('cleanup', {
        'confirm': true,
        'displayIds': check.ids,
        'legacyServices': services,
      });
      if (!_VdSystemCheck.read(result).clear ||
          _VdSystemCheck.services(result).isNotEmpty) {
        throw '未确认清理完成，请检查系统状态';
      }
      _lastLegacyCount = 0;
      if (mounted) message(context, '已核验，未发现残留虚拟屏或旧服务');
    });
  }

  Widget _systemNotice(_VdSystemCheck check) {
    final theme = Theme.of(context);
    final colors = theme.colorScheme;
    return Container(
      margin: const EdgeInsets.only(top: 8),
      decoration: BoxDecoration(
        color: colors.errorContainer,
        borderRadius: BorderRadius.circular(12),
      ),
      padding: const EdgeInsets.all(12),
      child: DefaultTextStyle(
        style: theme.textTheme.bodySmall!.copyWith(
          color: colors.onErrorContainer,
        ),
        child: Column(
          crossAxisAlignment: CrossAxisAlignment.start,
          children: [
            if (check.ids.isNotEmpty)
              Text('系统仍有残留虚拟屏 · ID ${check.ids.join('、')}'),
            if (_lastLegacyCount > 0)
              Text('上次检查发现 $_lastLegacyCount 个旧虚拟屏服务，请重新检查。'),
            if (!check.verified)
              Text(
                check.error.isEmpty
                    ? '未能核验系统虚拟屏列表，请刷新后再确认。'
                    : '系统检查未完成 · ${check.error}',
              ),
            if (check.ids.isNotEmpty || _lastLegacyCount > 0) ...[
              const SizedBox(height: 4),
              if (_display != null || _screens.isNotEmpty)
                const Text('请先确认三块虚拟屏均已停止，再刷新清理。'),
              const Text('如果无法确认归属，请保存任务后重启手机。'),
            ],
          ],
        ),
      ),
    );
  }

  Future<void> _selectSlot(int slot) async {
    if (_busy != null || _choosingApp || slot == _slot) return;
    await _run('正在读取屏幕 $slot', () async {
      setState(() {
        _slot = slot;
        _state = null;
      });
      await _request('status');
    }, reading: true);
  }

  Future<void> _comparing(bool active) async {
    try {
      await LocalBridge.call('virtualDisplayControl', {
        'op': 'comparePage',
        'active': active,
      });
    } catch (e) {
      debugPrint('Comparison overlay: $e');
    }
  }

  Future<void> _connectionSettings() async {
    if (_busy != null || _choosingApp) return;
    FocusScope.of(context).unfocus();
    await _run('正在读取连接状态', () async {
      // The floating screens must not cover pairing or provider selection.
      await _comparing(true);
      try {
        if (!mounted) return;
        await Navigator.of(
          context,
        ).push<void>(MaterialPageRoute(builder: (_) => const PrivilegePage()));
      } finally {
        await _comparing(false);
      }
      if (mounted) await _request('status');
    }, reading: true);
  }

  // Summarise only three explicit failures with distinct slots. A partial,
  // missing or stale receipt must keep the per-screen verification above.
  String? _sharedFailure(Object? result) {
    if (result is! Map || result['ok'] != false) return null;
    final rows = result['screens'];
    if (rows is! List || rows.length != 3) return null;
    final slots = {1, 2, 3};
    final errors = <String>{};
    final codes = <String>{};
    for (final row in rows) {
      if (row is! Map || row['ok'] != false || !slots.remove(row['slot'])) {
        return null;
      }
      final reason = row['error']?.toString().trim() ?? '';
      if (reason.isEmpty || row['code'] == 'VD_SCRIPT_BUSY') return null;
      errors.add(reason);
      codes.add(row['code']?.toString() ?? '');
    }
    if (errors.length != 1 || codes.length != 1) return null;
    return [codes.single, errors.single].where((s) => s.isNotEmpty).join('\n');
  }

  Widget _failureMessage(String error, {bool shared = false}) {
    final mismatch =
        error.contains('VD_PACKAGE_UID_MISMATCH') ||
        error.contains('packageName must match the calling uid') ||
        error.contains('packageName must match the owner uid');
    if (!mismatch && !shared) return Text(error);
    final summary = mismatch
        ? '系统拒绝创建虚拟屏，服务的包名与运行身份不匹配。请在连接设置中重新启动当前服务，或切换连接方式。'
        : '三块屏遇到了同一问题，请检查连接状态后重试。';
    var expanded = false;
    return StatefulBuilder(
      builder: (context, change) => Column(
        crossAxisAlignment: CrossAxisAlignment.start,
        mainAxisSize: MainAxisSize.min,
        children: [
          Text(summary),
          TextButton(
            onPressed: () => change(() => expanded = !expanded),
            child: Text(expanded ? '收起详情' : '查看错误详情'),
          ),
          if (expanded) SelectableText(error),
        ],
      ),
    );
  }

  Future<void> _triple({required bool run}) async {
    if (!_ready || _busy != null || _choosingApp) return;
    if (_state?['screens'] is! List) {
      message(context, '请先刷新虚拟屏状态');
      return;
    }
    final screens = _screens;
    final phone = _VdSize.parse(_state?['phone']);
    final expected = [for (int i = 1; i <= 3; i++) screens[i]?.display ?? -1];
    await _run(run ? '准备三屏同跑' : '正在打开三窗', () async {
      var covered = false;
      try {
        String? path;
        var choices = Map<int, _VdSize>.of(_VdSize._custom);
        if (run) {
          covered = true;
          await _comparing(true);
          if (!mounted) return;
          path = await Navigator.of(context).push<String>(
            MaterialPageRoute(
              builder: (_) => _VdScriptPicker(slot: _slot, triple: true),
            ),
          );
          if (!mounted || path == null) return;
          final sizes = await showDialog<_VdPlan>(
            context: context,
            builder: (_) => _VdTripleDialog(
              screens: screens,
              phone: phone,
              path: path!,
              choices: choices,
              rateSupported: _state?['refreshRateSupported'] == true,
            ),
          );
          if (!mounted || sizes == null) return;
          choices = sizes.sizes;
          // The dialog edits the session's remembered sizes. Persist every slot (null
          // clears it) so a later single-screen start still sends the chosen dimensions.
          for (int i = 1; i <= 3; i++) {
            _VdSize.setChoice(i, choices[i], sizes.game.contains(i));
          }
          setState(() => _busy = '正在三屏运行');
        }
        final result = await LocalBridge.call('virtualDisplayControl', {
          'op': 'triple',
          'mode': run ? 'run' : 'show',
          if (run) 'path': path,
          'expected': expected,
          'sizes': [
            for (int i = 1; i <= 3; i++)
              if (screens[i] == null && _VdSize.startArgs(i).isNotEmpty)
                {'slot': i, ..._VdSize.startArgs(i)},
          ],
        });
        if (!mounted) return;
        final issue = _tripleIssue(result, expected, run);
        await _request('status');
        if (!mounted) return;
        if (issue != null) {
          final common = _sharedFailure(result);
          if (!covered) {
            covered = true;
            await _comparing(true);
          }
          if (!mounted) return;
          await showDialog<void>(
            context: context,
            builder: (ctx) => AlertDialog(
              scrollable: true,
              title: Text(common == null ? '三屏操作未全部确认' : '三块屏均未完成'),
              content: common == null
                  ? Text(issue)
                  : _failureMessage(common, shared: true),
              actions: [
                TextButton(
                  onPressed: () => Navigator.pop(ctx),
                  child: const Text('知道了'),
                ),
              ],
            ),
          );
        }
      } finally {
        if (covered) await _comparing(false);
      }
    });
  }

  Future<void> _compare() async {
    if (_busy != null || !_ready) return;
    int? slot;
    try {
      await _comparing(true);
      if (!mounted) return;
      slot = await Navigator.of(context).push<int>(
        MaterialPageRoute(builder: (_) => _VdComparePage(selected: _slot)),
      );
    } finally {
      await _comparing(false);
    }
    if (!mounted) return;
    if (slot != null && slot != _slot) {
      if (_busy != null) {
        // A background refresh may be in flight. Never drop the user's screen choice:
        // _run's finally selects it as soon as the busy request finishes.
        _pendingSlot = slot;
        return;
      }
      await _selectSlot(slot);
    } else if (_busy != null) {
      _refreshPending = true;
    } else {
      await _run('正在读取状态', () async {
        await _request('status');
      }, reading: true);
    }
  }

  Future<void> _configureSize() async {
    if (_busy != null || _display != null) return;
    final slot = _slot;
    final choice = await showDialog<_VdChoice>(
      context: context,
      builder: (_) => _VdSizeDialog(
        slot: slot,
        phone: _VdSize.parse(_state?['phone']),
        custom: _VdSize._custom[slot],
        game: _VdSize._game.contains(slot),
        rateSupported: _state?['refreshRateSupported'] == true,
      ),
    );
    if (!mounted || choice == null) return;
    if (_slot != slot || _display != null || _busy != null) {
      message(context, '虚拟屏状态已变化，请刷新后重试');
      return;
    }
    setState(() => _VdSize.setChoice(slot, choice.size, choice.game));
  }

  Widget _controls(BuildContext context) {
    final theme = Theme.of(context);
    final colors = theme.colorScheme;
    final display = _display;
    final idle = _busy == null;
    final backend = _backend;
    final check = _VdSystemCheck.read(_state);
    final notice = !check.clear || _lastLegacyCount > 0;
    final backendError = _state?['backendError']?.toString().trim() ?? '';
    final title = _state == null
        ? '状态待确认'
        : backend.internal && !_ready
        ? '内置 ADB 未连接'
        : !_ready && !backend.running
        ? '需要外部 Shizuku'
        : !_ready
        ? '等待 Shizuku 授权'
        : display == null && notice
        ? '当前屏状态待确认'
        : display == null
        ? '尚未启动'
        : _collapsed
        ? '小窗已收起'
        : _preview
        ? '小窗显示中'
        : '后台运行中';
    final detail = display != null
        ? '屏 $_slot · ID $display · ${_state!['width']}×${_state!['height']} · ${_state!['dpi']} DPI'
        : !_ready && backendError.isNotEmpty
        ? backendError
        : !_ready && backend.internal
        ? '请在连接设置中用终端启动，或使用无线调试配对并启动'
        : !_ready
        ? '请启动 Shizuku 并授权 AI.js Pro'
        : _VdSize.describe(_slot, phone: _VdSize.parse(_state?['phone']));
    final canSize = _ready && display == null;
    final measured = _state?['previewFps'];
    final saving = display == null
        ? _VdSize._game.contains(_slot)
        : _state?['requestedRefreshRate'] == 30;
    final rateLabel = display != null && measured is num && measured > 0
        ? '小窗目标 30 帧 · 上次采样 ${measured.toStringAsFixed(1)} 帧'
        : '游戏节能 · 小窗目标 30 帧';
    return Material(
      color: GlassStyle.panelColor(theme.brightness == Brightness.dark),
      shape: GlassStyle.shape(theme.brightness == Brightness.dark),
      child: Padding(
        padding: const EdgeInsets.all(16),
        child: Column(
          crossAxisAlignment: CrossAxisAlignment.stretch,
          children: [
            _VdSlots(current: _slot, screens: _screens, onChanged: _selectSlot),
            if (_state != null)
              TextButton(
                key: const ValueKey('vd-connection-settings'),
                onPressed: _connectionSettings,
                style: TextButton.styleFrom(
                  foregroundColor: colors.onSurfaceVariant,
                  padding: const EdgeInsets.symmetric(horizontal: 4),
                ),
                child: Row(
                  children: [
                    Icon(backend.internal ? Icons.terminal : Icons.link, size: 18),
                    const SizedBox(width: 6),
                    Expanded(
                      child: Text(
                        backend.internal && backend.connected
                            ? '内置 ADB · 已连接'
                            : backend.onDemand && !backend.running
                            ? '内置 ADB · 按需连接'
                            : backend.internal
                            ? '内置 ADB'
                            : '外部 Shizuku',
                        maxLines: 2,
                        overflow: TextOverflow.ellipsis,
                      ),
                    ),
                    const SizedBox(width: 4),
                    Text('连接设置', style: TextStyle(color: colors.primary)),
                    Icon(Icons.chevron_right, color: colors.primary, size: 18),
                  ],
                ),
              ),
            if (_ready && _state?['floatingAvailable'] == true)
              Padding(
                padding: const EdgeInsets.only(top: 6),
                child: Row(
                  children: [
                    Expanded(
                      child: OutlinedButton.icon(
                        style: OutlinedButton.styleFrom(
                          padding: const EdgeInsets.symmetric(horizontal: 4),
                        ),
                        onPressed: () => _triple(run: false),
                        icon: const Icon(Icons.view_week_outlined, size: 18),
                        label: const Text('一键三窗'),
                      ),
                    ),
                    const SizedBox(width: 8),
                    Expanded(
                      child: FilledButton.tonalIcon(
                        style: FilledButton.styleFrom(
                          padding: const EdgeInsets.symmetric(horizontal: 4),
                        ),
                        onPressed: () => _triple(run: true),
                        icon: const Icon(
                          Icons.play_circle_outline_rounded,
                          size: 18,
                        ),
                        label: const Text('三屏同跑'),
                      ),
                    ),
                  ],
                ),
              ),
            const SizedBox(height: 10),
            InkWell(
              borderRadius: BorderRadius.circular(12),
              onTap: canSize ? _configureSize : null,
              child: ConstrainedBox(
                constraints: const BoxConstraints(minHeight: 48),
                child: Row(
                  children: [
                    if (!canSize) ...[
                      Icon(
                        Icons.picture_in_picture_alt_outlined,
                        color: colors.primary,
                        size: 26,
                      ),
                      const SizedBox(width: 10),
                    ],
                    Expanded(
                      child: Column(
                        crossAxisAlignment: CrossAxisAlignment.start,
                        children: [
                          Text(
                            _busy ?? title,
                            maxLines: 1,
                            overflow: TextOverflow.ellipsis,
                            style: theme.textTheme.titleMedium,
                          ),
                          if (_state != null)
                            Tooltip(
                              message: detail,
                              excludeFromSemantics: true,
                              child: Text(
                                detail,
                                maxLines: _ready ? 1 : null,
                                overflow: _ready ? TextOverflow.ellipsis : null,
                                style: theme.textTheme.bodySmall?.copyWith(
                                  color: colors.onSurfaceVariant,
                                ),
                              ),
                            ),
                          if (saving)
                            Text(
                              rateLabel,
                              style: theme.textTheme.bodySmall?.copyWith(
                                color: colors.primary,
                              ),
                            ),
                        ],
                      ),
                    ),
                    if (display != null && _ready)
                      IconButton(
                        tooltip: '检测应用帧率',
                        onPressed: idle && !_sampling ? () => _sampleFps(display) : null,
                        icon: _sampling
                            ? const SizedBox.square(
                                dimension: 18,
                                child: CircularProgressIndicator(strokeWidth: 2),
                              )
                            : const Icon(Icons.speed_outlined),
                      ),
                    if (canSize)
                      IconButton(
                        onPressed: _configureSize,
                        tooltip: '设置分辨率和 DPI',
                        color: colors.primary,
                        icon: const Icon(Icons.tune_rounded),
                      ),
                  ],
                ),
              ),
            ),
            if (_error != null || (_ready && backendError.isNotEmpty))
              Padding(
                padding: const EdgeInsets.only(top: 10),
                child: DefaultTextStyle.merge(
                  style: TextStyle(color: colors.error),
                  child: _failureMessage(_error ?? backendError),
                ),
              ),
            if (_state != null && notice) _systemNotice(check),
            // Never replace the action row with a thin progress bar. That
            // changes the scroll extent under the finger during every request.
            SizedBox(
              height: 12,
              child: idle || ModalRoute.isCurrentOf(context) == false
                  ? null
                  : const Center(child: LinearProgressIndicator(minHeight: 2)),
            ),
            if (_state == null && !idle)
              const SizedBox(height: kMinInteractiveDimension)
            else if (_state == null)
              OutlinedButton(onPressed: _refresh, child: const Text('重试'))
            else if (backend.internal && !_ready)
              FilledButton(
                onPressed: _connectionSettings,
                child: const Text('配对与启动'),
              )
            else if (!_ready && !backend.running)
              FilledButton(
                onPressed: () => _run('正在打开 Shizuku', () async {
                  await LocalBridge.call('shizukuOpen');
                }),
                child: const Text('打开 Shizuku'),
              )
            else if (!_ready)
              FilledButton(
                onPressed: () => _run('等待授权', () async {
                  await _request('authorize');
                }),
                child: const Text('请求授权'),
              )
            else if (display == null)
              Row(
                children: [
                  Expanded(
                    child: FilledButton.icon(
                      style: FilledButton.styleFrom(
                        padding: const EdgeInsets.symmetric(horizontal: 4),
                      ),
                      onPressed: () => _run('正在启动', () async {
                        await _request('start');
                      }),
                      icon: MediaQuery.textScalerOf(context).scale(14) > 16 &&
                              MediaQuery.sizeOf(context).width < 360
                          ? null
                          : const Icon(Icons.play_arrow_rounded),
                      label: const Text('启动虚拟屏'),
                    ),
                  ),
                  const SizedBox(width: 4),
                  Expanded(
                    child: TextButton(
                      onPressed: _screens.isEmpty && idle
                          ? _inspectLegacy
                          : null,
                      child: const Text('检查旧服务'),
                    ),
                  ),
                ],
              )
            else
              Wrap(
                spacing: 4,
                runSpacing: 6,
                children: [
                  FilledButton.icon(
                    onPressed: () => _run(
                      _preview ? '正在隐藏' : '正在显示',
                      () => _show(display, !_preview),
                    ),
                    icon: Icon(
                      _preview
                          ? Icons.visibility_off_outlined
                          : Icons.picture_in_picture_outlined,
                    ),
                    style: FilledButton.styleFrom(
                      padding: const EdgeInsets.symmetric(horizontal: 12),
                    ),
                    label: Text(_preview ? '隐藏小窗' : '显示小窗'),
                  ),
                  TextButton(
                    onPressed: () => _stop(display),
                    style: TextButton.styleFrom(foregroundColor: colors.error),
                    child: const Text('停止虚拟屏'),
                  ),
                ],
              ),
          ],
        ),
      ),
    );
  }

  @override
  Widget build(BuildContext context) {
    final theme = Theme.of(context);
    final query = _search.text.trim().toLowerCase();
    final allApps = _apps ?? const <_DisplayApp>[];
    final apps = query.isEmpty
        ? allApps
        : allApps
              .where(
                (app) =>
                    app.label.toLowerCase().contains(query) ||
                    app.packageName.toLowerCase().contains(query),
              )
              .toList();
    return Scaffold(
      appBar: AppBar(
        title: const Text('虚拟屏'),
        actions: [
          IconButton(
            tooltip: '多屏对比',
            onPressed: !_ready || _busy != null ? null : _compare,
            icon: const Icon(Icons.view_column_outlined),
          ),
          // Keep the log entry clear of the bottom-right floating window.
          IconButton(
            tooltip: '查看运行日志',
            onPressed: _busy != null
                ? null
                : () => Navigator.of(context).push<void>(
                    MaterialPageRoute(builder: (_) => const LogPage()),
                  ),
            icon: const Icon(Icons.assignment_outlined),
          ),
          IconButton(
            tooltip: '刷新虚拟屏和应用',
            onPressed: _busy != null ? null : _refresh,
            icon: const Icon(Icons.refresh),
          ),
        ],
      ),
      body: SafeArea(
        child: CustomScrollView(
          keyboardDismissBehavior: ScrollViewKeyboardDismissBehavior.onDrag,
          slivers: [
            SliverPadding(
              padding: const EdgeInsets.symmetric(horizontal: 16, vertical: 8),
              sliver: SliverList.list(
                children: [
                  AbsorbPointer(
                    absorbing: _busy != null,
                    child: _controls(context),
                  ),
                  const SizedBox(height: 8),
                  Row(
                    children: [
                      Expanded(
                        child: Text(
                          _display != null && _scripts.isNotEmpty
                              ? '运行中脚本'
                              : '选择应用',
                          style: theme.textTheme.titleMedium,
                        ),
                      ),
                      TextButton.icon(
                        onPressed: !_ready || _busy != null
                            ? null
                            : _chooseScript,
                        icon: const Icon(Icons.code_rounded, size: 20),
                        label: const Text('运行脚本'),
                      ),
                    ],
                  ),
                  // Keep the search field at a stable sliver index when the
                  // first background script starts or the last one exits.
                  if (_display != null && _scripts.isNotEmpty)
                    _runningScripts(context, _display!)
                  else
                    const SizedBox.shrink(),
                  const SizedBox(height: 4),
                  // Reserve the taller hint at the user's current font scale.
                  // Showing the preview must not push the app list down.
                  DefaultTextStyle(
                    style:
                        theme.textTheme.bodySmall?.copyWith(
                          color: theme.colorScheme.onSurfaceVariant,
                        ) ??
                        DefaultTextStyle.of(context).style,
                    child: IndexedStack(
                      index: _collapsed
                          ? 4
                          : _floatingPreview
                          ? (_trustedDisplay ? 3 : 2)
                          : (_trustedDisplay ? 1 : 0),
                      children: const [
                        Text('点选应用后在虚拟屏打开。轻点小窗，再点系统放大按钮即可操作。'),
                        Text('点选应用后轻点小窗，再点系统放大按钮。若出现权限请求，请在虚拟屏内手动选择。'),
                        Text('最小档仅预览。拖动画面，松手贴边。拖底角可直接放大。轻点放大后，拖顶部移动，拖底角缩放，从顶部三点菜单收为图标。'),
                        Text('最小档仅预览。拖动画面，松手贴边。拖底角可直接放大。轻点放大后可手动确认权限。拖顶部移动，拖底角缩放，从顶部三点菜单收为图标。'),
                        Text('虚拟屏仍在运行。轻点悬浮图标可展开，恢复原大小。松手即贴边。'),
                      ],
                    ),
                  ),
                  const SizedBox(height: 12),
                  TextField(
                    controller: _search,
                    onChanged: (_) => setState(() {}),
                    decoration: InputDecoration(
                      hintText: '搜索应用名称或包名',
                      prefixIcon: const Icon(Icons.search),
                      suffixIcon: _search.text.isEmpty
                          ? null
                          : IconButton(
                              tooltip: '清空搜索',
                              icon: const Icon(Icons.close),
                              onPressed: () => setState(_search.clear),
                            ),
                    ),
                  ),
                ],
              ),
            ),
            if (_appError != null || apps.isEmpty)
              SliverToBoxAdapter(
                child: Padding(
                  padding: const EdgeInsets.all(20),
                  child: _loadingApps && _apps == null
                      ? const Center(child: CircularProgressIndicator())
                      : _appError != null
                      ? TextButton(
                          onPressed: _busy == null ? _refresh : null,
                          child: Text('$_appError，点击重试'),
                        )
                      : Text(
                          query.isEmpty ? '没有可启动的应用' : '没有匹配的应用',
                          textAlign: TextAlign.center,
                        ),
                ),
              )
            else
              SliverList.builder(
                itemCount: apps.length,
                itemBuilder: (context, index) {
                  final app = apps[index];
                  return AbsorbPointer(
                    absorbing: _busy != null,
                    child: ListTile(
                      enabled: _ready,
                      leading: _vdAppIcon(app, theme),
                      title: Text(
                        app.label,
                        maxLines: 1,
                        overflow: TextOverflow.ellipsis,
                      ),
                      subtitle: Text(
                        app.packageName,
                        maxLines: 1,
                        overflow: TextOverflow.ellipsis,
                      ),
                      trailing: Row(
                        mainAxisSize: MainAxisSize.min,
                        children: [
                          if (app.game)
                            IconButton(
                              tooltip: '游戏限帧',
                              color: theme.colorScheme.primary,
                              onPressed: _ready ? () => _gameFps(app) : null,
                              icon: const Icon(Icons.speed_rounded),
                            ),
                          const Icon(Icons.open_in_new_rounded, size: 20),
                        ],
                      ),
                      onTap: () => _launch(app),
                    ),
                  );
                },
              ),
          ],
        ),
      ),
    );
  }
}

// This changes a package setting, independent of the selected display slot.
// Re-read support and ownership whenever the user opens the dialog.
class _VdGameFpsDialog extends StatefulWidget {
  const _VdGameFpsDialog({required this.app, required this.preview});

  final _DisplayApp app;
  final bool preview;

  @override
  State<_VdGameFpsDialog> createState() => _VdGameFpsDialogState();
}

class _VdGameFpsDialogState extends State<_VdGameFpsDialog> {
  String? _action;
  bool? _enabled;
  String _detail = '';

  @override
  void initState() {
    super.initState();
    _request('status');
  }

  Future<void> _request(String action) async {
    if (_action != null) return;
    setState(() => _action = action);
    bool? current;
    String detail;
    try {
      final reply = await LocalBridge.call('virtualDisplayControl', {
        'op': 'gameFps',
        'package': widget.app.packageName,
        'action': action,
      });
      if (reply is! Map) throw '无法确认游戏限帧状态';
      if (reply['ok'] != true) throw reply['error'] ?? '游戏限帧操作未完成';
      final enabled = reply['enabled'];
      final msg = reply['message']?.toString().trim() ?? '';
      if (reply['supported'] != true || enabled is! bool) {
        detail = msg.isNotEmpty ? msg : '此应用暂不支持系统游戏限帧';
      } else if (action != 'status' && enabled != (action == 'enable')) {
        detail = msg.isNotEmpty ? msg : '未确认设置变更，请重新查看';
      } else {
        if (action == 'status') current = enabled;
        detail = msg.isNotEmpty
            ? msg
            : enabled
            ? '已请求系统限制为 30 帧'
            : action == 'restore'
            ? '已恢复原设置'
            : '尚未开启应用限帧';
      }
    } catch (e) {
      detail = e is StateError ? e.message : e.toString();
    }
    if (!mounted) return;
    setState(() {
      _action = null;
      _enabled = current;
      _detail = detail;
    });
  }

  @override
  Widget build(BuildContext context) {
    final busy = _action != null;
    final saving = busy && _action != 'status';
    return PopScope(
      canPop: !saving,
      child: AlertDialog(
        alignment: widget.preview ? Alignment.topCenter : null,
        scrollable: true,
        title: Text('${widget.app.label} · 游戏限帧'),
        content: Column(
          crossAxisAlignment: CrossAxisAlignment.start,
          mainAxisSize: MainAxisSize.min,
          children: [
            Text(widget.app.packageName, style: Theme.of(context).textTheme.bodySmall),
            const SizedBox(height: 12),
            if (busy) const LinearProgressIndicator() else Text(_detail),
            if (!busy && _enabled != null) ...[
              const SizedBox(height: 12),
              const Text(
                '会同时影响主屏和其他虚拟屏里的同一应用。关闭虚拟屏或重启后仍可能生效，需在这里手动恢复。实际帧率取决于游戏和系统。',
              ),
            ],
          ],
        ),
        actions: [
          TextButton(
            onPressed: saving ? null : () => Navigator.pop(context),
            child: Text(!busy && _enabled != null ? '取消' : '关闭'),
          ),
          if (!busy && _enabled != null)
            FilledButton(
              onPressed: () => _request(_enabled! ? 'restore' : 'enable'),
              child: Text(_enabled! ? '恢复原设置' : '开启 30 帧限制'),
            ),
        ],
      ),
    );
  }
}

/// Read the same workspace as the file manager, without changing its directory.
class _VdScriptPicker extends StatefulWidget {
  final int slot;
  final bool triple;
  const _VdScriptPicker({required this.slot, this.triple = false});
  @override
  State<_VdScriptPicker> createState() => _VdScriptPickerState();
}

class _VdScriptPickerState extends State<_VdScriptPicker> {
  final _filter = TextEditingController();
  final _folders = <({String name, String path})>[];
  List<Map> _files = const [];
  String _scripts = '', _samples = '';
  String? _error;
  bool _examples = false;
  bool _busy = false;
  String get _folder =>
      _folders.isEmpty ? (_examples ? _samples : _scripts) : _folders.last.path;

  @override
  void initState() {
    super.initState();
    _load();
  }

  @override
  void dispose() {
    _filter.dispose();
    super.dispose();
  }

  Future<void> _load() async {
    if (_busy) return;
    setState(() {
      _busy = true;
      _files = const [];
      _error = null;
      _filter.clear();
    });
    try {
      if (_scripts.isEmpty) {
        final roots = await LocalBridge.call('scriptsRoot');
        if (!mounted) return;
        _scripts = roots['path'] as String;
        _samples = roots['samples'] as String? ?? '';
      }
      if (_folder.isEmpty) throw '未找到脚本目录';
      final files = await LocalBridge.call('list', {
        'path': _folder,
        'owner': _examples ? 'samples' : 'scripts',
      });
      _files = (files as List)
          .whereType<Map>()
          .where(
            (f) =>
                f['path'] is String &&
                f['name'] is String &&
                (f['directory'] == true ||
                    RegExp(
                      r'\.(?:mjs|js)$',
                      caseSensitive: false,
                    ).hasMatch(f['name'] as String)),
          )
          .toList();
    } catch (e) {
      _error = e is StateError ? e.message : e.toString();
    } finally {
      if (mounted) setState(() => _busy = false);
    }
  }

  void _up() {
    if (_busy || _folders.isEmpty) return;
    _folders.removeLast();
    _load();
  }

  Future<void> _run(Map row) async {
    if (_busy || ModalRoute.of(context)?.isCurrent != true) return;
    if (widget.triple) {
      Navigator.pop(context, row['path']);
      return;
    }
    final slot = await _confirmDisplayScript(
      context,
      row['name'] as String,
      slot: widget.slot,
    );
    if (slot != null && mounted) Navigator.pop(context, row['path']);
  }

  @override
  Widget build(BuildContext context) {
    final filter = _filter.text.trim().toLowerCase();
    final visible = _files
        .where((f) => (f['name'] as String).toLowerCase().contains(filter))
        .toList();
    return PopScope<String>(
      canPop: _folders.isEmpty,
      onPopInvokedWithResult: (popped, _) {
        if (!popped) _up();
      },
      child: Scaffold(
        appBar: AppBar(
          title: Text(_folders.isEmpty ? '选择脚本' : _folders.last.name),
          leading: _folders.isEmpty ? null : BackButton(onPressed: _up),
          actions: [
            IconButton(
              onPressed: () => Navigator.pop(context),
              tooltip: '关闭',
              icon: const Icon(Icons.close_rounded),
            ),
          ],
        ),
        body: SafeArea(
          child: Column(
            children: [
              if (_samples.isNotEmpty)
                SegmentedButton<bool>(
                  segments: const [
                    ButtonSegment(value: false, label: Text('我的脚本')),
                    ButtonSegment(value: true, label: Text('内置示例')),
                  ],
                  selected: {_examples},
                  onSelectionChanged: _busy
                      ? null
                      : (value) {
                          _examples = value.first;
                          _folders.clear();
                          _load();
                        },
                ),
              Padding(
                padding: const EdgeInsets.fromLTRB(16, 12, 16, 4),
                child: TextField(
                  controller: _filter,
                  enabled: !_busy,
                  decoration: const InputDecoration(
                    hintText: '筛选当前目录',
                    prefixIcon: Icon(Icons.search),
                  ),
                  onChanged: (_) => setState(() {}),
                ),
              ),
              if (_busy)
                const LinearProgressIndicator()
              else if (_error != null)
                TextButton(onPressed: _load, child: Text('$_error，点按重试'))
              else if (visible.isEmpty)
                const Padding(
                  padding: EdgeInsets.all(20),
                  child: Text('没有匹配的脚本或目录'),
                )
              else
                Expanded(
                  child: ListView.builder(
                    key: ValueKey(_folder),
                    keyboardDismissBehavior:
                        ScrollViewKeyboardDismissBehavior.onDrag,
                    itemCount: visible.length,
                    itemBuilder: (_, index) {
                      final row = visible[index];
                      final folder = row['directory'] == true;
                      final project = row['project'] == true;
                      return ListTile(
                        leading: Icon(
                          folder
                              ? Icons.folder_outlined
                              : Icons.javascript_rounded,
                        ),
                        title: Text(
                          row['name'] as String,
                          maxLines: 2,
                          overflow: TextOverflow.ellipsis,
                        ),
                        trailing: project
                            ? IconButton(
                                tooltip: '运行项目入口',
                                icon: const Icon(Icons.play_arrow_rounded),
                                onPressed: () => _run(row),
                              )
                            : Icon(
                                folder
                                    ? Icons.chevron_right
                                    : Icons.play_arrow_rounded,
                              ),
                        onTap: () {
                          FocusScope.of(context).unfocus();
                          if (!folder) {
                            _run(row);
                            return;
                          }
                          _folders.add((
                            name: row['name'] as String,
                            path: row['path'] as String,
                          ));
                          _load();
                        },
                      );
                    },
                  ),
                ),
            ],
          ),
        ),
      ),
    );
  }
}
