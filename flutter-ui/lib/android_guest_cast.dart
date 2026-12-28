part of 'main.dart';

/// Presents the selected guest's framebuffer. No host screen capture or local
/// input injection is involved. Frame rate is a ceiling, not a delivery SLA.
class _GuestCastPage extends StatefulWidget {
  const _GuestCastPage({
    required this.vmos,
    required this.target,
    required this.incremental,
    required this.fast,
    required this.surfaceSize,
  });
  final Size? surfaceSize;
  final bool incremental;
  final bool fast;
  final Map<String, String> target;
  final bool vmos;

  @override
  State<_GuestCastPage> createState() => _GuestCastPageState();
}

class _GuestCastPageState extends State<_GuestCastPage>
    with WidgetsBindingObserver {
  Timer? _timer;
  final _texture = _GuestTexture();
  bool _routeVisible = true;
  MemoryImage? _image;
  bool get _hasFrame => _image != null || _texture.id != null;
  Size? _size;
  Offset? _from;
  String? _failure;
  int _epoch = 0;
  int _sinceSeq = -1;
  late int _fps = widget.fast
      ? 20
      : widget.incremental
      ? 4
      : 2;
  int _idleFrames = 0;
  bool _capturePending = false;
  int _misses = 0;
  bool _paused = false;
  bool _foreground = true;
  bool _reading = false;
  int _inputs = 0;
  bool get _sending => _inputs != 0;
  int _swipes = 0;
  bool get _blockCapture => _sending && _swipes == 0;
  bool _rotate = false;
  bool _controls = true;

  bool get _playing =>
      mounted && _foreground && _routeVisible && !_paused && _failure == null;
  bool get _interactive =>
      _playing && _hasFrame && (widget.fast || (_misses == 0 && !_sending));

  @override
  void initState() {
    super.initState();
    WidgetsBinding.instance.addObserver(this);
    unawaited(_capture());
  }

  @override
  void didChangeDependencies() {
    super.didChangeDependencies();
    final visible = TickerMode.valuesOf(context).enabled;
    if (visible == _routeVisible) return;
    _routeVisible = visible;
    _invalidate();
    if (!visible) {
      _discard();
    } else if (_playing) {
      unawaited(_capture());
    }
  }

  @override
  void didChangeAppLifecycleState(AppLifecycleState state) {
    final awake = state == AppLifecycleState.resumed;
    if (_foreground == awake) return;
    _foreground = awake;
    _invalidate();
    if (!awake) {
      _discard();
    } else if (!_paused) {
      setState(_discard);
      unawaited(_capture());
    }
  }

  void _invalidate() {
    _timer?.cancel();
    _epoch++;
    _from = null;
    _idleFrames = 0;
    _capturePending = false;
  }

  void _discard() {
    _texture.release(reset: true);
    final old = _image;
    if (old != null) unawaited(old.evict());
    _image = null;
    _size = null;
    _sinceSeq = -1;
  }

  @override
  void dispose() {
    WidgetsBinding.instance.removeObserver(this);
    _invalidate();
    _discard();
    super.dispose();
  }

  Future<dynamic> _call(Map<String, dynamic> args) => widget.vmos
      ? LocalBridge.call('androidVmosControl', {...args, ...widget.target})
      : LocalBridge.call('androidGuestVmControl', {...args, ...widget.target});

  void _schedule([int elapsedMs = 0]) {
    _timer?.cancel();
    if (!_playing || _reading || _blockCapture) return;
    final idle = !widget.fast
        ? 0
        : _idleFrames >= 8
        ? 500
        : _idleFrames >= 4
        ? 160
        : 0;
    final interval = 1000 ~/ _fps;
    final remaining = (idle > interval ? idle : interval) - elapsedMs;
    _timer = Timer(
      Duration(milliseconds: remaining < 16 ? 16 : remaining),
      _capture,
    );
  }

  void _fail(int epoch, Object error) {
    if (!mounted || _epoch != epoch) return;
    _invalidate();
    setState(() {
      _discard();
      _controls = true;
      _failure = BridgeCall.readable(error);
    });
  }

  Future<void> _capture() async {
    if (!_playing || _blockCapture) return;
    if (_reading) {
      _capturePending = true;
      return;
    }
    _timer?.cancel();
    _capturePending = false;
    _reading = true;
    final epoch = _epoch;
    final started = Stopwatch()..start();
    try {
      final previous = _texture.id;
      bool current() => _playing && _epoch == epoch && !_blockCapture;
      final frame = await _texture.read(
        surface: widget.surfaceSize,
        since: _sinceSeq,
        incremental: widget.incremental,
        fast: widget.fast,
        vmos: widget.vmos,
        current: current,
        request: (args) => _call({'action': 'screen', ...args}),
      );
      if (!current()) return;
      if (frame == null) {
        if (_idleFrames < 8) _idleFrames++;
        return;
      }
      _idleFrames = 0;
      final size = frame.size;
      final bytes = frame.bytes;
      _misses = 0;
      _sinceSeq = frame.seq;
      if (bytes == null &&
          previous == _texture.id &&
          _size == size &&
          _image == null)
        return;
      setState(() {
        if (_size != size) _from = null;
        final old = _image;
        if (old != null) unawaited(old.evict());
        _image = bytes == null ? null : MemoryImage(bytes);
        _size = size;
      });
    } catch (error) {
      if (!_playing || epoch != _epoch || _blockCapture) return;
      // A busy producer may have changed the frame mid-read. The scheduler
      // requests a new frame in the same session. Do not replay gestures.
      if (!widget.vmos && BridgeCall.readable(error).endsWith('NO_FRAME')) {
        if (++_misses <= 6) {
          if (widget.fast) {
            // A producer fence may miss one read. Keep the last valid image
            // visible and request a full replacement, including during swipes.
            _sinceSeq = -1;
            _idleFrames = 0;
          } else {
            _from = null;
            if (_misses == 1) setState(_discard);
          }
          return;
        }
        _fail(epoch, StateError('暂时没有收到虚拟机画面，请检查实例状态'));
      } else {
        _fail(epoch, error);
      }
    } finally {
      _reading = false;
      if (_capturePending && _playing && !_blockCapture) {
        unawaited(_capture());
      } else {
        _schedule(started.elapsedMilliseconds);
      }
    }
  }

  Future<void> _send(Map<String, dynamic> args) async {
    if (!_interactive) return;
    // An already requested screenshot predates this gesture. Do not publish it.
    _invalidate();
    final epoch = _epoch;
    final swipe = widget.fast && args['action'] == 'swipe';
    _inputs++;
    if (swipe) _swipes++;
    try {
      final sent = _call(args);
      if (_swipes > 0) unawaited(_capture());
      await sent;
    } catch (error) {
      _fail(epoch, error);
    } finally {
      _inputs--;
      if (swipe) _swipes--;
      if (_playing && !_sending) {
        if (swipe) {
          _epoch++;
          _idleFrames = 0;
        }
        unawaited(_capture());
      }
    }
  }

  void _resume() {
    _invalidate();
    setState(() {
      _misses = 0;
      _failure = null;
      _paused = false;
      _discard();
    });
    unawaited(_capture());
  }

  void _gesture(Offset to, [Offset? start]) {
    final size = _size;
    if (size == null || !_interactive) return;
    int x(Offset p) => p.dx.floor().clamp(0, size.width.toInt() - 1).toInt();
    int y(Offset p) => p.dy.floor().clamp(0, size.height.toInt() - 1).toInt();
    if (start == null) {
      unawaited(_send({'action': 'tap', 'x': x(to), 'y': y(to)}));
    } else if (x(start) != x(to) || y(start) != y(to)) {
      unawaited(
        _send({
          'action': 'swipe',
          'x': x(start),
          'y': y(start),
          'endX': x(to),
          'endY': y(to),
        }),
      );
    }
  }

  Widget _display() {
    if (_failure != null) {
      return Center(
        child: SingleChildScrollView(
          padding: const EdgeInsets.all(24),
          child: Column(
            mainAxisSize: MainAxisSize.min,
            children: [
              Text(
                _failure!,
                textAlign: TextAlign.center,
                style: const TextStyle(color: Colors.white),
              ),
              const SizedBox(height: 16),
              FilledButton.icon(
                onPressed: _resume,
                icon: const Icon(Icons.refresh),
                label: const Text('重新获取画面'),
              ),
            ],
          ),
        ),
      );
    }
    final size = _size;
    final image = _image;
    if (size == null || !_hasFrame)
      return _paused
          ? const Center(
              child: Text('投屏已暂停', style: TextStyle(color: Colors.white)),
            )
          : const Center(child: CircularProgressIndicator());
    final epoch = _epoch;
    // Hit-test *inside* both transforms so letterboxing never generates input.
    return FittedBox(
      fit: BoxFit.contain,
      child: RotatedBox(
        quarterTurns: _rotate ? 1 : 0,
        child: GestureDetector(
          key: const ValueKey('guest-cast-frame'),
          behavior: HitTestBehavior.opaque,
          onTapUp: (d) => _gesture(d.localPosition),
          onPanDown: (d) => _from = _interactive ? d.localPosition : null,
          onPanCancel: () => _from = null,
          onPanEnd: (d) {
            final from = _from;
            _from = null;
            if (from != null) _gesture(d.localPosition, from);
          },
          child: image == null
              ? Semantics(label: '虚拟机投屏画面', child: _texture.display(size))
              : Image(
                  image: image,
                  width: size.width,
                  height: size.height,
                  gaplessPlayback: true,
                  semanticLabel: '虚拟机投屏画面',
                  errorBuilder: (context, error, stack) {
                    WidgetsBinding.instance.addPostFrameCallback((_) {
                      if (_image == image)
                        _fail(epoch, const FormatException('虚拟机画面解码失败'));
                    });
                    return const SizedBox.shrink();
                  },
                ),
        ),
      ),
    );
  }

  Widget _navigation() => SingleChildScrollView(
    scrollDirection: Axis.horizontal,
    child: Row(
      children: [
        for (final command in const [
          ('back', '客体返回', Icons.arrow_back_rounded),
          ('home', '客体主页', Icons.home_outlined),
          ('enter', '客体回车', Icons.keyboard_return_rounded),
          ('volume_down', '客体音量减', Icons.volume_down_outlined),
          ('volume_up', '客体音量加', Icons.volume_up_outlined),
          ('power', '客体电源', Icons.power_settings_new_rounded),
        ])
          IconButton(
            tooltip: command.$2,
            icon: Icon(command.$3),
            onPressed: _playing && _hasFrame
                ? () => _send({'action': 'key', 'key': command.$1})
                : null,
          ),
      ],
    ),
  );

  @override
  Widget build(BuildContext context) {
    final size = _size;
    final subtitle = _paused
        ? '已暂停'
        : size == null
        ? ''
        : '${size.width.toInt()} × ${size.height.toInt()}';
    return AnnotatedRegion<SystemUiOverlayStyle>(
      value: SystemUiOverlayStyle.light,
      child: Scaffold(
        backgroundColor: Colors.black,
        body: SafeArea(
          child: IconButtonTheme(
            data: IconButtonThemeData(
              style: IconButton.styleFrom(
                foregroundColor: Colors.white,
                disabledForegroundColor: Colors.white38,
              ),
            ),
            child: Column(
              children: [
                if (_controls)
                  Row(
                    children: [
                      IconButton(
                        tooltip: '退出投屏',
                        icon: const Icon(Icons.close_rounded),
                        onPressed: () => Navigator.of(context).pop(),
                      ),
                      Expanded(
                        child: Text(
                          widget.vmos ? 'VMOS+' : 'Android',
                          maxLines: 1,
                          overflow: TextOverflow.ellipsis,
                          style: const TextStyle(
                            color: Colors.white,
                            fontWeight: FontWeight.w600,
                          ),
                        ),
                      ),
                      Flexible(
                        flex: 2,
                        child: PopupMenuButton<int>(
                          tooltip: '刷新上限',
                          initialValue: _fps,
                          itemBuilder: (_) => [
                            for (final rate in [
                              1,
                              2,
                              4,
                              if (widget.incremental) 8,
                              if (widget.fast) ...[12, 20, 30],
                            ])
                              PopupMenuItem(
                                value: rate,
                                child: Text('每秒最多 $rate 帧'),
                              ),
                          ],
                          onSelected: (rate) {
                            setState(() => _fps = rate);
                            _schedule();
                          },
                          child: Padding(
                            padding: const EdgeInsets.symmetric(
                              horizontal: 6,
                              vertical: 12,
                            ),
                            child: FittedBox(
                              fit: BoxFit.scaleDown,
                              child: Text(
                                '$_fps FPS',
                                style: const TextStyle(color: Colors.white70),
                              ),
                            ),
                          ),
                        ),
                      ),
                      IconButton(
                        tooltip: _paused ? '继续投屏' : '暂停投屏',
                        icon: Icon(_paused ? Icons.play_arrow : Icons.pause),
                        onPressed: _failure != null
                            ? null
                            : _paused
                            ? _resume
                            : () {
                                _invalidate();
                                setState(() {
                                  _paused = true;
                                  if (widget.surfaceSize != null) _discard();
                                });
                              },
                      ),
                      IconButton(
                        tooltip: '旋转画面',
                        icon: const Icon(Icons.rotate_right_rounded),
                        onPressed: () {
                          _from = null;
                          setState(() => _rotate = !_rotate);
                        },
                      ),
                      IconButton(
                        tooltip: '隐藏工具栏',
                        icon: const Icon(Icons.fullscreen_rounded),
                        onPressed: _playing
                            ? () => setState(() => _controls = false)
                            : null,
                      ),
                    ],
                  ),
                Expanded(
                  child: Stack(
                    fit: StackFit.expand,
                    children: [
                      _display(),
                      if (!_controls)
                        Positioned(
                          right: 4,
                          top: 4,
                          child: IconButton(
                            tooltip: '显示工具栏',
                            style: IconButton.styleFrom(
                              backgroundColor: Colors.black54,
                            ),
                            icon: const Icon(Icons.fullscreen_exit_rounded),
                            onPressed: () => setState(() => _controls = true),
                          ),
                        ),
                    ],
                  ),
                ),
                if (_controls) ...[
                  if (subtitle.isNotEmpty)
                    Text(
                      subtitle,
                      style: const TextStyle(
                        color: Colors.white70,
                        fontSize: 12,
                      ),
                    ),
                  _navigation(),
                ],
              ],
            ),
          ),
        ),
      ),
    );
  }
}
