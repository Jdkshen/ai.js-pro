part of 'main.dart';

typedef _GuestOptions = ({int memory, String resolution, String graphics});

const _guestGraphics = {
  'auto': '自动',
  'software': '软件渲染',
  'gfxstream': 'gfxstream',
};

bool _guestCanStart(Map<String, dynamic> state) =>
    state['active'] != true &&
    !_guestPaused(state) &&
    const {'STOPPED', 'FAILED'}.contains(state['state']) &&
    state['runtimeInstalled'] == true &&
    state['imageInstalled'] == true &&
    state['instanceId'] is String &&
    (state['instanceId'] as String).trim().isNotEmpty;

bool _guestPaused(Map<String, dynamic> state) =>
    state['state'] == 'PAUSED' || state['pauseUnconfirmed'] == true;

// The host returns full display pixels. Flutter's viewport can be a sub-window.
String? _guestPhonePixels(Map<String, dynamic> state) {
  final size = state['phoneResolution'];
  if (size is! String || !RegExp(r'^[1-9][0-9]*x[1-9][0-9]*$').hasMatch(size)) {
    return null;
  }
  return size.replaceAll('x', ' × ');
}

String _guestResolutionLabel(String mode, String? pixels) => mode == 'phone'
    ? '跟随手机 · ${pixels ?? '暂不可用'}'
    : mode.replaceAll('x', ' × ');

class _GuestParametersPage extends StatefulWidget {
  const _GuestParametersPage({
    required this.vmos,
    required this.state,
    required this.options,
    required this.onGuestOpened,
  });
  final bool vmos;
  final VoidCallback onGuestOpened;
  final Map<String, dynamic> state;
  final _GuestOptions options;

  @override
  State<_GuestParametersPage> createState() => _GuestParametersState();
}

class _GuestParametersState extends State<_GuestParametersPage> {
  late int memory = widget.options.memory;
  late String resolution = widget.options.resolution;
  late String graphics = widget.options.graphics;
  late Map<String, dynamic> guest = widget.state;
  late final Object? _connectionId;
  Map<String, dynamic>? service, diagnostic;
  String? problem, serviceError;
  bool busy = false;
  String get backend => widget.vmos ? 'vmos' : 'internal';
  bool get paused => !widget.vmos && _guestPaused(guest);
  bool get live => guest['state'] == 'RUNNING' && !paused;
  String? get phonePixels => _guestPhonePixels(guest);
  bool get editable =>
      !widget.vmos &&
      !paused &&
      guest['active'] != true &&
      guest['state'] != 'IMPORTING';
  @override
  void initState() {
    super.initState();
    _connectionId = widget.state['connectionId'];
    unawaited(_refreshService());
  }

  Future<void> _refreshService() async {
    try {
      final state = _mcpStateOf(
        await LocalBridge.call('mcpState', {'brief': true}),
      );
      if (mounted)
        setState(() {
          service = state;
          serviceError = null;
        });
    } catch (e) {
      if (mounted)
        setState(() {
          service = null;
          serviceError = BridgeCall.readable(e);
        });
    }
  }

  Future<void> _refreshGuest() async {
    if (!mounted || widget.vmos) return;
    final result = await LocalBridge.call('androidGuestVmControl', {
      'action': 'status',
    });
    if (!mounted) return;
    if (result is! Map || result['state'] is! String) {
      throw StateError('无法读取虚拟机状态');
    }
    setState(() => guest = Map<String, dynamic>.from(result));
  }

  Future<void> _request(String action) async {
    if (!widget.vmos || busy) return;
    setState(() {
      busy = true;
      problem = null;
      diagnostic = null;
    });
    try {
      final id = _connectionId;
      if (id is! String || id.trim().isEmpty) {
        throw StateError('缺少 VMOS+ 连接标识，请返回刷新状态。');
      }
      final current = Map<String, dynamic>.from(
        await LocalBridge.call('androidVmosControl', {'action': 'status'})
            as Map,
      );
      if (!mounted) return;
      if (current['connectionId'] != id ||
          current['instanceId'] != widget.state['instanceId'] ||
          current['port'] != widget.state['port']) {
        throw StateError('实例已切换，请返回虚拟机页面重新选择。');
      }
      setState(() => guest = current);
      if (!live) throw StateError('客体尚未运行，请返回查看启动状态。');
      final result = Map<String, dynamic>.from(
        await LocalBridge.call('androidVmosControl', {
          'action': action,
          'connectionId': id,
        }) as Map,
      );
      if (!mounted) return;
      if (action == 'diagnose') {
        if (result['adbReady'] != true) throw StateError('没有收到客体 ADB 的有效响应。');
        setState(() => diagnostic = result);
      } else {
        if (result['opened'] != true) throw StateError('客体未确认打开设置。');
        Navigator.of(context).pop();
      }
    } catch (e) {
      if (mounted) setState(() => problem = BridgeCall.readable(e));
    } finally {
      if (mounted) setState(() => busy = false);
    }
  }

  Widget _section(String title, List<Widget> children) {
    final theme = Theme.of(context);
    return Padding(
      padding: const EdgeInsets.only(bottom: 16),
      child: Material(
        color: theme.colorScheme.surfaceContainerLow,
        borderRadius: BorderRadius.circular(19),
        child: Padding(
          padding: const EdgeInsets.all(16),
          child: Column(
            crossAxisAlignment: CrossAxisAlignment.stretch,
            children: [
              Text(
                title,
                style: theme.textTheme.titleMedium?.copyWith(
                  fontWeight: FontWeight.w700,
                ),
              ),
              const SizedBox(height: 10),
              ...children,
            ],
          ),
        ),
      ),
    );
  }

  Widget _row(String title, Object? value) => Padding(
    padding: const EdgeInsets.symmetric(vertical: 6),
    child: Row(
      crossAxisAlignment: CrossAxisAlignment.start,
      children: [
        Expanded(
          flex: 4,
          child: Text(
            title,
            style: TextStyle(
              color: Theme.of(context).colorScheme.onSurfaceVariant,
            ),
          ),
        ),
        Expanded(
          flex: 6,
          child: Text(value?.toString() ?? '未知', textAlign: TextAlign.end),
        ),
      ],
    ),
  );
  Widget _note(String value) => Padding(
    padding: const EdgeInsets.symmetric(vertical: 6),
    child: Text(
      value,
      style: Theme.of(context).textTheme.bodySmall?.copyWith(
        color: Theme.of(context).colorScheme.onSurfaceVariant,
        height: 1.5,
      ),
    ),
  );
  Widget _list(List<Widget> children) =>
      ListView(padding: const EdgeInsets.all(16), children: children);
  Widget _choices<T>(
    List<T> values,
    T selected,
    String Function(T) text,
    ValueChanged<T> select, {
    T? disabledValue,
  }) => Wrap(
    spacing: 8,
    runSpacing: 4,
    children: [
      for (final value in values)
        ChoiceChip(
          showCheckmark: false,
          label: Text(text(value)),
          selected: selected == value,
          onSelected: value == disabledValue
              ? null
              : (_) => setState(() => select(value)),
        ),
    ],
  );
  Widget _settingsButton(String title, String action, IconData icon) =>
      OutlinedButton.icon(
        onPressed: live && !busy ? () => _request(action) : null,
        icon: Icon(icon),
        label: Text(title),
      );

  Widget _hardware() => _list([
    if (editable)
      _section('下次启动', [
        _note('内存'),
        _choices(
          [2048, 3072, 4096],
          memory,
          (m) => '${m ~/ 1024} GiB',
          (m) => memory = m,
        ),
        _note('显示模式'),
        _choices(
          ['phone', '800x600', '1024x768', '1280x720', '720x1280'],
          resolution,
          (s) => _guestResolutionLabel(s, phonePixels),
          (s) => resolution = s,
          disabledValue: phonePixels == null ? 'phone' : null,
        ),
        if (phonePixels == null)
          _note('无法读取手机分辨率，请返回刷新状态或选择固定分辨率。')
        else if (resolution == 'phone')
          _note('每次启动时读取手机全屏分辨率。旋转手机后需重启虚拟机才会更新。高分辨率可能让启动和操作变慢。'),
        _note('图形渲染'),
        _choices(
          _guestGraphics.keys.toList(),
          graphics,
          (mode) => _guestGraphics[mode]!,
          (mode) => graphics = mode,
        ),
        _note('自动模式在 GPU 检测通过后优先使用硬件渲染。实际结果请查看启动后的运行参数。'),
        FilledButton(
          onPressed: resolution == 'phone' && phonePixels == null
              ? null
              : () => Navigator.pop(context, (
                  memory: memory,
                  resolution: resolution,
                  graphics: graphics,
                )),
          child: const Text('应用启动参数'),
        ),
      ])
    else
      _section(widget.vmos ? 'VMOS+ · Android 15' : '当前配置', [
        if (widget.vmos) ...[
          _row('机型', guest['model']),
          _note('请在 VMOS+ 中调整实例配置。连接后可到 ADB 与 Root 检测实际参数。'),
        ] else ...[
          _row('内存 MiB', guest['memoryMiB']),
          _row('客体渲染', switch (guest['guestGraphics']) {
            'software' => '软件渲染',
            'gfxstream' => 'gfxstream',
            _ => '待确认',
          }),
          _row('上次预览', widget.state['lastPreview'] ?? '待确认'),
          _note('手机可用 GPU 合成预览，客体仍可能使用软件渲染。'),
          if (guest['gpu'] case final Map gpu) ...[
            if ((gpu['fallbackReason']?.toString().trim() ?? '').isNotEmpty)
              _row('回退原因', gpu['fallbackReason']),
            if (gpu.keys.any((key) => key != 'fallbackReason'))
              ExpansionTile(
                tilePadding: EdgeInsets.zero,
                title: const Text('GPU 检测详情'),
                children: [
                  for (final e in gpu.entries)
                    if (e.key != 'fallbackReason')
                      _row(e.key.toString(), e.value),
                ],
              ),
          ],
          if (guest['resolutionMode'] == 'phone') _row('显示模式', '跟随手机'),
          if (guest['requestedResolution'] case final String requested)
            _row('启动请求', requested.replaceAll('x', ' × ')),
          _note('停止虚拟机后可调整启动参数。'),
        ],
      ]),
    if (!widget.vmos) _GuestRootPanel(state: guest, onRefresh: _refreshGuest),
    _section(widget.vmos ? '显示与投屏' : '画面', [
      _row(
        '当前画面',
        paused
            ? '暂停显示'
            : (guest['displayWidth'] as num? ?? 0) > 0 &&
                  (guest['displayHeight'] as num? ?? 0) > 0 &&
                  (widget.vmos || guest['screenAvailable'] == true)
            ? "${guest['displayWidth']} × ${guest['displayHeight']}"
            : '等待取帧',
      ),
      if (!widget.vmos)
        _note('运行后可在虚拟机页面使用「全屏」或「小窗」。')
      else ...[
        _note('在虚拟机页点「投屏」可在本机全屏操控。连接电视需客体支持无线投屏，并由你在客体中选择接收设备。'),
        _settingsButton(
          '客体显示设置',
          'display_settings',
          Icons.display_settings_outlined,
        ),
        _settingsButton('客体无线投屏设置', 'cast_settings', Icons.cast_rounded),
        if (!live) _note('启动或连接客体后可打开系统设置。'),
        if (busy) const LinearProgressIndicator(),
        if (problem != null)
          Text(
            problem!,
            style: TextStyle(color: Theme.of(context).colorScheme.error),
          ),
      ],
    ]),
  ]);

  String _yes(Object? value) => value == true
      ? '是'
      : value == false
      ? '否'
      : '未知';
  Widget _adb() {
    final d = diagnostic;
    return _list([
      _section('客体 ADB', [
        _row('连接方式', '本机 VMOS+'),
        _row('ADB 端口', guest['port'] ?? '未连接'),
        _row('控制通道', 'ADB'),
        _row(
          'ADB 状态',
          busy
              ? '检测中'
              : d != null
              ? '已响应'
              : problem != null
              ? '未确认'
              : '未检测',
        ),
        _note('先在 VMOS+ 打开目标实例的 ADB 调试，在连接页填写端口。'),
        FilledButton.tonalIcon(
          onPressed: live && !busy ? () => _request('diagnose') : null,
          icon: const Icon(Icons.fact_check_outlined),
          label: Text(busy ? '正在检测' : '检测客体'),
        ),
        if (!live) _note('请先启动或连接虚拟机。'),
        if (problem != null)
          Text(
            problem!,
            style: TextStyle(color: Theme.of(context).colorScheme.error),
          ),
      ]),
      _section('Root 身份', [
        _row('Shell UID', d?['shellUid']),
        _row('ADB 为 Root', _yes(d?['adbRoot'])),
        _row('可找到 su', _yes(d?['suPresent'])),
        _note(
          '仅检测客体。UID 0 表示当前 ADB Shell 有 Root 身份，找到 su 也不能证明应用获权。检测不会执行 su。',
        ),
        _note('VMOS+ Android 15 的 Root 由该实例的 Magisk 插件和授权管理。'),
      ]),
      if (d != null)
        _section('系统实测', [
          _row('启动完成', _yes(d['bootCompleted'])),
          _row('Android', d['release']),
          _row('SDK', d['sdk']),
          _row('厂商', d['manufacturer']),
          _row('机型', d['model']),
          _row('架构', d['abi']),
          _row('CPU 数', d['cpuCount']),
          _row('可见内存 MiB', d['memoryMiB']),
          _row(
            '屏幕像素',
            d['width'] != null && d['height'] != null
                ? "${d['width']} × ${d['height']}"
                : null,
          ),
          _row('密度 DPI', d['densityDpi']),
          if (d['physicalWidth'] != null && d['physicalHeight'] != null)
            _row('物理像素', "${d['physicalWidth']} × ${d['physicalHeight']}"),
          if (d['physicalDensityDpi'] != null)
            _row('物理 DPI', d['physicalDensityDpi']),
          _row('显示设置入口', _yes(d['displaySettingsAvailable'])),
          _row('投屏设置入口', _yes(d['castSettingsAvailable'])),
          _row('检测耗时 ms', d['elapsedMs']),
        ]),
    ]);
  }

  Widget _copy(String label, String value) => ListTile(
    contentPadding: EdgeInsets.zero,
    title: Text(label),
    subtitle: Text(
      value,
      style: const TextStyle(fontFamily: 'monospace', fontSize: 12),
    ),
    trailing: IconButton(
      tooltip: '复制$label',
      icon: const Icon(Icons.copy_outlined),
      onPressed: () async {
        await Clipboard.setData(ClipboardData(text: value));
        if (mounted) message(context, '已复制$label');
      },
    ),
  );

  Widget _mcp() {
    final s = service;
    final liveService = s?['running'] == true;
    final port = s?['port'];
    final url = liveService && s != null && port is int
        ? (s['lanEnabled'] == false
              ? _usableMcpUrl(s['localUrl'])
              : _mcpLanUrlOf(s, port))
        : '';
    return _list([
      _section('MCP 服务', [
        _row(
          '服务状态',
          s == null
              ? (serviceError ?? '读取中')
              : liveService
              ? '运行中'
              : s['stale'] == true
              ? '状态过期'
              : '已停止',
        ),
        _row('控制目标', backend),
        if (url.isNotEmpty) _copy('服务地址', url),
        if (!liveService) _note('请在侧边栏打开 MCP 服务。需要写入或控制时还要允许执行。'),
        if (liveService && s?['lanEnabled'] == false) _note('仅本机可用。'),
        OutlinedButton.icon(
          onPressed: _refreshService,
          icon: const Icon(Icons.refresh),
          label: const Text('刷新服务状态'),
        ),
      ]),
      _section('android_vm', [
        _note('复制参数给 MCP 客户端。先查能力和状态，截图后按客体像素操作。控制需要执行权限。'),
        for (final op in {
          '能力列表': 'capabilities',
          '运行状态': 'status',
          if (editable && phonePixels != null && _guestCanStart(guest))
            '按手机分辨率启动': 'start',
          if (!widget.vmos && live && guest['canPause'] != false)
            '暂停虚拟机': 'pause',
          if (paused) '继续运行': 'resume',
          if (widget.vmos) 'ADB 与 Root': 'diagnose',
          '客体截图': 'screenshot',
          '显示小窗': 'float',
          if (widget.vmos ||
              (live &&
                  !paused &&
                  guest['bootCompleted'] == true &&
                  guest['instanceId'] is String &&
                  guest['sessionId'] is String &&
                  guest['storageReady'] != false))
            '文件列表': 'files',
        }.entries)
          _copy(
            op.key,
            jsonEncode({
              'action': op.value,
              'backend': backend,
              if (op.value == 'float') 'show': true,
              if (op.value == 'start') ...{
                'resolution': 'phone',
                'graphics': graphics,
              },
              if (const {'start', 'pause', 'resume'}.contains(op.value) &&
                  guest['instanceId'] != null)
                'instanceId': guest['instanceId'],
              if (!widget.vmos && op.value == 'files') ...{
                'instanceId': guest['instanceId'],
                'sessionId': guest['sessionId'],
              },
            }),
          ),
      ]),
    ]);
  }

  @override
  Widget build(BuildContext context) => buildTabs(context);

  bool get phone => !widget.vmos && widget.state['phoneIntegration'] == true;

  Widget buildTabs(BuildContext context) => DefaultTabController(
    length: widget.vmos || phone ? 3 : 2,
    child: Scaffold(
      appBar: AppBar(
        title: const Text('虚拟机参数'),
        bottom: TabBar(
          labelPadding: EdgeInsets.symmetric(horizontal: 4),
          tabs: [
            const Tab(text: '运行参数'),
            if (widget.vmos) const Tab(text: 'ADB 与 Root'),
            if (phone) const Tab(text: '手机与系统'),
            const Tab(text: 'MCP 控制'),
          ],
        ),
      ),
      body: SafeArea(
        child: TabBarView(
          children: [
            _hardware(),
            if (widget.vmos) _adb(),
            if (phone)
              _GuestPhoneTab(
                initial: guest,
                onGuestOpened: () {
                  widget.onGuestOpened();
                  Navigator.of(context).pop();
                },
              ),
            _mcp(),
          ],
        ),
      ),
    ),
  );
}
