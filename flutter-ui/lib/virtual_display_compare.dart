part of 'main.dart';

/// Read-only comparison. Never requests an interactive surface, opens a
/// floating window, or injects touch input into any of the displays.
class _VdComparePage extends StatefulWidget {
  const _VdComparePage({required this.selected});
  final int selected;

  @override
  State<_VdComparePage> createState() => _VdComparePageState();
}

typedef _VdCompareFrame = ({String jpeg, MemoryImage image});

class _VdComparePageState extends State<_VdComparePage>
    with WidgetsBindingObserver {
  late int _selected = widget.selected;
  Map<int, _VdScreen> _screens = const {};
  // Only the current cycle's frames are retained, keyed by Android display ID.
  Map<int, _VdCompareFrame> _frames = const {};
  Map<int, String> _errors = const {};
  String? _error;
  bool _systemClear = false;
  bool _auto = true, _busy = false, _foreground = true;
  Timer? _timer;
  int _generation = 0;
  late final StreamSubscription<Map<String, dynamic>> _changes;

  @override
  void initState() {
    super.initState();
    WidgetsBinding.instance.addObserver(this);
    _changes = LocalBridge.taskChanged.listen((event) {
      if (event['reason'] == 'vd_changed' && mounted) _invalidate();
    });
    _refresh();
  }

  void _replaceFrames(Map<int, _VdCompareFrame> next) {
    // Evict retired displays and changed frames, never the current image.
    for (final entry in _frames.entries) {
      if (!identical(next[entry.key]?.image, entry.value.image)) {
        unawaited(entry.value.image.evict());
      }
    }
    _frames = next;
  }

  @override
  void dispose() {
    _replaceFrames(const {});
    WidgetsBinding.instance.removeObserver(this);
    _changes.cancel();
    _timer?.cancel();
    super.dispose();
  }

  @override
  void didChangeAppLifecycleState(AppLifecycleState state) {
    _foreground = state == AppLifecycleState.resumed;
    if (_foreground) {
      _invalidate();
    } else {
      _timer?.cancel();
      _generation++;
    }
  }

  void _invalidate() {
    _generation++;
    setState(() {
      _replaceFrames(const {});
      _screens = const {};
      _errors = const {};
      _systemClear = false;
    });
    _refresh();
  }

  Future<void> _refresh() async {
    if (_busy || !_foreground) return;
    _timer?.cancel();
    final generation = _generation;
    bool valid() => mounted && generation == _generation && _foreground;
    _busy = true;
    try {
      final status = await LocalBridge.call('virtualDisplayControl', {
        'op': 'status',
        'slot': _selected,
      });
      if (!valid()) return;
      if (status is! Map || status['ok'] != true) {
        throw StateError(
          status is Map && status['error'] is String
              ? status['error']
              : '无法读取屏幕，请检查连接设置',
        );
      }
      final backend = _VdBackend(status);
      if (status['screens'] is! List || !backend.canStart)
        throw StateError(backend.error);
      final screens = _VdScreen.parse(status['screens']);
      if (screens.isNotEmpty && !backend.connected)
        throw StateError('未确认虚拟屏连接，请刷新');
      final frames = <int, _VdCompareFrame>{};
      final errors = <int, String>{};
      // The bridge is shared with stop and input requests. Keep at most one
      // thumbnail request in flight, even when the user refreshes or resumes.
      for (final entry in screens.entries) {
        if (!valid()) return;
        final id = entry.value.display;
        try {
          final reply = await LocalBridge.call('virtualDisplayControl', {
            'op': 'thumbnail',
            'slot': entry.key,
            'displayId': id,
          });
          if (!valid()) return;
          if (reply is! Map || reply['ok'] != true) {
            throw StateError(
              reply is Map && reply['error'] is String
                  ? reply['error']
                  : '暂无画面',
            );
          }
          if (reply['displayId'] != id) throw StateError('屏幕已更换');
          final jpg = reply['jpeg'];
          if (jpg is! String || jpg.isEmpty) throw StateError('暂无画面');
          // Reuse the decoded image only for the same display and exact bytes.
          final previous = _frames[id];
          frames[id] = previous != null && previous.jpeg == jpg
              ? previous
              : (jpeg: jpg, image: MemoryImage(base64Decode(jpg)));
        } catch (error) {
          errors[id] = error is StateError ? error.message : '预览读取失败';
        }
      }
      if (!valid()) return;
      final clear = _VdSystemCheck.read(status).clear;
      if (_error == null &&
          _systemClear == clear &&
          mapEquals(_errors, errors) &&
          mapEquals(_frames, frames) &&
          screens.length == _screens.length &&
          screens.entries.every((entry) {
            final previous = _screens[entry.key];
            return previous?.display == entry.value.display &&
                previous?.size?.label == entry.value.size?.label;
          })) {
        return;
      }
      setState(() {
        _screens = screens;
        _systemClear = clear;
        _replaceFrames(frames);
        _errors = errors;
        _error = null;
      });
    } catch (error) {
      if (valid()) {
        setState(() {
          _screens = const {};
          _systemClear = false;
          _replaceFrames(const {});
          _errors = const {};
          _error = error is StateError ? error.message : '预览读取失败，请重试';
        });
      }
    } finally {
      if (mounted) {
        _busy = false;
        if (_foreground && generation != _generation) {
          _refresh();
        } else if (_auto && _foreground) {
          _timer = Timer(const Duration(milliseconds: 2500), _refresh);
        }
      }
    }
  }

  void _toggleAuto() {
    setState(() => _auto = !_auto);
    if (_auto) {
      _refresh();
    } else {
      _timer?.cancel();
    }
  }

  Widget _tile(int slot, double imageHeight) {
    final colors = Theme.of(context).colorScheme;
    final selected = slot == _selected;
    final screen = _screens[slot];
    final frame = _frames[screen?.display]?.image;
    final status = screen != null
        ? '暂无画面'
        : _error != null
        ? '不可用'
        : _systemClear
        ? '未启动'
        : '待核验';
    return Semantics(
      selected: selected,
      button: true,
      label: '查看屏 $slot',
      child: Material(
        color: selected ? colors.primaryContainer : colors.surfaceContainer,
        shape: RoundedRectangleBorder(
          borderRadius: BorderRadius.circular(14),
          side: BorderSide(
            color: selected ? colors.primary : colors.outlineVariant,
            width: selected ? 1.5 : 0.5,
          ),
        ),
        child: InkWell(
          onTap: () => setState(() => _selected = slot),
          borderRadius: BorderRadius.circular(14),
          child: Padding(
            padding: const EdgeInsets.symmetric(vertical: 8, horizontal: 5),
            child: Column(
              children: [
                Text('屏 $slot', style: Theme.of(context).textTheme.labelLarge),
                const SizedBox(height: 6),
                SizedBox(
                  height: imageHeight,
                  child: Align(
                    alignment: frame == null
                        ? Alignment.center
                        : Alignment.topCenter,
                    child: frame != null
                        ? Image(
                            image: frame,
                            key: ValueKey(screen!.display),
                            fit: BoxFit.contain,
                            alignment: Alignment.topCenter,
                            gaplessPlayback: true,
                            errorBuilder: (_, _, _) =>
                                const Icon(Icons.broken_image_outlined),
                          )
                        : Icon(
                            screen == null
                                ? Icons.add_to_queue
                                : Icons.image_not_supported_outlined,
                            color: colors.onSurfaceVariant,
                          ),
                  ),
                ),
                const SizedBox(height: 6),
                FittedBox(
                  fit: BoxFit.scaleDown,
                  child: Text(
                    frame != null ? screen?.size?.dimensions ?? '运行中' : status,
                    style: Theme.of(context).textTheme.bodySmall,
                  ),
                ),
              ],
            ),
          ),
        ),
      ),
    );
  }

  @override
  Widget build(BuildContext context) {
    final theme = Theme.of(context);
    final screen = _screens[_selected];
    final id = screen?.display;
    final frame = _frames[id]?.image;
    final error = _error ?? _errors[id];
    return Scaffold(
      appBar: AppBar(
        title: const Text('多屏对比'),
        actions: [
          IconButton(
            tooltip: _auto ? '暂停刷新' : '自动刷新',
            onPressed: _toggleAuto,
            icon: Icon(_auto ? Icons.pause_rounded : Icons.play_arrow_rounded),
          ),
          IconButton(
            tooltip: '刷新对比图',
            onPressed: _refresh,
            icon: const Icon(Icons.refresh),
          ),
        ],
      ),
      body: SafeArea(
        child: LayoutBuilder(
          builder: (context, constraints) {
            final height = (constraints.maxHeight * .29).clamp(112.0, 300.0);
            return ListView(
              padding: const EdgeInsets.fromLTRB(12, 6, 12, 16),
              children: [
                Row(
                  children: [
                    for (int i = 1; i <= 3; i++) ...[
                      if (i > 1) const SizedBox(width: 8),
                      Expanded(child: _tile(i, height)),
                    ],
                  ],
                ),
                const SizedBox(height: 12),
                Row(
                  children: [
                    Expanded(
                      child: Text(
                        screen?.size?.label ?? '屏 $_selected',
                        style: theme.textTheme.titleSmall,
                      ),
                    ),
                    TextButton.icon(
                      onPressed: () => Navigator.pop(context, _selected),
                      label: Text('管理屏 $_selected'),
                      icon: const Icon(Icons.arrow_outward_rounded, size: 18),
                    ),
                  ],
                ),
                Text(
                  error ??
                      (screen == null && !_systemClear
                          ? '请返回虚拟屏管理页核验系统状态和旧服务。'
                          : screen == null
                          ? '选择要查看的屏幕。可在「管理屏 $_selected」中设置分辨率并启动。'
                          : '${_auto ? '自动刷新' : '已暂停'} · 双指缩放查看细节，预览不会点击屏内控件。'),
                  style: theme.textTheme.bodySmall?.copyWith(
                    color: error != null
                        ? theme.colorScheme.error
                        : theme.colorScheme.onSurfaceVariant,
                  ),
                ),
                const SizedBox(height: 10),
                if (frame != null)
                  SizedBox(
                    height: (constraints.maxHeight - height - 192).clamp(
                      260.0,
                      700.0,
                    ),
                    child: InteractiveViewer(
                      key: ValueKey(id),
                      maxScale: 5,
                      child: Image(
                        image: frame,
                        fit: BoxFit.contain,
                        gaplessPlayback: true,
                        errorBuilder: (_, _, _) =>
                            const Center(child: Text('无法读取预览图')),
                      ),
                    ),
                  ),
              ],
            );
          },
        ),
      ),
    );
  }
}
