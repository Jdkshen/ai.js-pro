part of 'main.dart';

// Read the intrinsic size from the original frame, without decoding a second
// bitmap. FittedBox and RotatedBox map gestures back to this exact pixel space.
Size _guestSize(Uint8List bytes, {required bool jpeg, required bool vmos}) {
  const invalid = FormatException('虚拟机画面格式异常');
  final data = ByteData.sublistView(bytes);
  final n = bytes.length;
  Size checked(int w, int h) {
    if (w < 1 ||
        h < 1 ||
        (vmos ? w * h > 32000000 : w > 4096 || h > 4096 || w * h > 9000000)) {
      throw const FormatException('虚拟机画面尺寸异常');
    }
    return Size(w.toDouble(), h.toDouble());
  }

  if (!jpeg) {
    if (n < 45 ||
        data.getUint32(0) != 0x89504e47 ||
        data.getUint32(4) != 0x0d0a1a0a ||
        data.getUint32(8) != 13 ||
        data.getUint32(12) != 0x49484452 ||
        data.getUint32(n - 12) != 0 ||
        data.getUint32(n - 8) != 0x49454e44 ||
        data.getUint32(n - 4) != 0xae426082) {
      throw invalid;
    }
    return checked(data.getUint32(16), data.getUint32(20));
  }

  if (n < 20 ||
      data.getUint16(0) != 0xffd8 ||
      data.getUint16(n - 2) != 0xffd9) {
    throw invalid;
  }
  // Skip APP/COM/table segments by their declared lengths. In particular, an
  // embedded thumbnail's SOF marker does not describe the displayed frame.
  Size? size;
  int offset = 2;
  for (int i = 0; i < 256 && offset + 4 <= n - 2; i++) {
    if (bytes[offset++] != 0xff) throw invalid;
    while (offset < n - 2 && bytes[offset] == 0xff) {
      offset++;
    }
    if (offset + 3 > n - 2) throw invalid;
    final marker = bytes[offset++];
    final length = data.getUint16(offset);
    if (length < 2 || offset + length > n - 2) throw invalid;
    if (marker == 0xc0 || marker == 0xc1 || marker == 0xc2) {
      if (size != null ||
          length < 11 ||
          bytes[offset + 2] != 8 ||
          length != 8 + bytes[offset + 7] * 3)
        throw invalid;
      size = checked(data.getUint16(offset + 5), data.getUint16(offset + 3));
    } else if (marker == 0xda) {
      if (size == null ||
          length < 8 ||
          length != 6 + bytes[offset + 2] * 2 ||
          offset + length >= n - 2)
        throw invalid;
      return size;
    }
    offset += length;
  }
  throw invalid;
}

// A cursor is valid only for one session and one displayed frame. Legacy
// non-incremental requests (including VMOS+) still return a plain Base64 PNG.
({Uint8List bytes, int seq, Size size})? _guestFrame(
  dynamic response,
  int sinceSeq, {
  required bool incremental,
  required bool vmos,
}) {
  int seq = -1;
  bool jpeg = false;
  dynamic encoded = response;
  if (incremental) {
    if (response is! Map) throw const FormatException('预览帧状态无效');
    final unchanged = response['unchanged'];
    final id = response['frameSeq'];
    if (unchanged is! bool || id is! int || id < 0) {
      throw const FormatException('预览帧状态无效');
    }
    jpeg = response['jpeg'] != null;
    if (unchanged) {
      if (id != sinceSeq || jpeg || response['png'] != null) {
        throw const FormatException('预览帧与当前画面不匹配');
      }
      return null;
    }
    if (jpeg && response['png'] != null)
      throw const FormatException('重复的预览帧数据');
    seq = id;
    encoded = response[jpeg ? 'jpeg' : 'png'];
  }
  if (encoded is! String || encoded.isEmpty) throw StateError('没有收到虚拟机画面');
  const limit = 32 * 1024 * 1024;
  if (encoded.length > ((limit + 2) ~/ 3) * 4)
    throw const FormatException('虚拟机画面过大');
  final bytes = base64Decode(encoded);
  if (bytes.length > limit) throw const FormatException('虚拟机画面过大');
  return (
    bytes: bytes,
    seq: seq,
    size: _guestSize(bytes, jpeg: jpeg, vmos: vmos),
  );
}

Size? _guestSurfaceSize(Map<String, dynamic> state) {
  if (state['surfacePreview'] != true ||
      state['runtimeInstalled'] != true ||
      state['preview'] != true)
    return null;
  final w = state['width'], h = state['height'];
  if (w is! int ||
      h is! int ||
      w < 1 ||
      h < 1 ||
      w > 4096 ||
      h > 4096 ||
      w * h > 9000000)
    return null;
  return Size(w.toDouble(), h.toDouble());
}

// Each visible route owns a distinct lease. A late release must never free a
// replacement texture, even when both routes display the same guest session.
class _GuestTexture {
  static int _serial = 0;
  String? _key;
  int? id;
  Widget? _display;
  bool _disabled = false;

  void release({bool reset = false}) {
    final key = _key;
    _key = null;
    id = null;
    _display = null;
    if (reset) _disabled = false;
    if (key != null) unawaited(_release(key));
  }

  static Future<void> _release(String key) async {
    try {
      await LocalBridge.call('androidGuestVmControl', {
        'action': 'texture_release',
        'textureKey': key,
      });
    } catch (_) {
      // The owning engine also tears down its producers when detached.
    }
  }

  Future<({int seq, Size size, Uint8List? bytes})?> read({
    required Size? surface,
    required int since,
    required bool incremental,
    required bool fast,
    required bool vmos,
    required bool Function() current,
    required Future<dynamic> Function(Map<String, dynamic>) request,
  }) async {
    if (surface != null && fast && incremental && !vmos && !_disabled) {
      final key = _key ??=
          'g${DateTime.now().microsecondsSinceEpoch}x${++_serial}';
      final cursor = id == null ? -1 : since;
      try {
        final frame = await request({
          'preview': true,
          'fast': true,
          'texture': true,
          'textureKey': key,
          'width': surface.width.toInt(),
          'height': surface.height.toInt(),
          'sinceSeq': cursor,
        });
        if (key != _key) {
          // Release may have overtaken the native allocation in another queue.
          unawaited(_release(key));
          return null;
        }
        if (!current()) return null;
        if (frame is! Map) throw const FormatException('未收到虚拟机纹理');
        final texture = frame['textureId'], seq = frame['frameSeq'];
        final unchanged = frame['unchanged'];
        if (texture is! int ||
            texture < 0 ||
            seq is! int ||
            seq < 0 ||
            unchanged is! bool ||
            frame['width'] != surface.width ||
            frame['height'] != surface.height ||
            (unchanged && (id != texture || seq != cursor))) {
          throw const FormatException('虚拟机纹理与会话不匹配');
        }
        if (unchanged) return null;
        if (id != texture) _display = null;
        id = texture;
        return (seq: seq, size: surface, bytes: null);
      } catch (error) {
        if (key != _key || !current()) return null;
        if (id != null && BridgeCall.readable(error).endsWith('NO_FRAME'))
          rethrow;
        // A failed surface must not trigger allocation attempts on every frame.
        _disabled = true;
        release();
        since = -1;
      }
    }
    if (!current()) return null;
    final frame = await request({
      if (incremental) ...{'preview': true, 'sinceSeq': since},
      if (fast) 'fast': true,
    });
    if (!current()) return null;
    return _guestFrame(frame, since, incremental: incremental, vmos: vmos);
  }

  Widget display(Size size) => _display ??= SizedBox.fromSize(
    size: size,
    child: Texture(textureId: id!, filterQuality: FilterQuality.low),
  );
}

class AndroidGuestVmPage extends StatefulWidget {
  const AndroidGuestVmPage({super.key}) : isVmos = false;
  const AndroidGuestVmPage.vmos({super.key}) : isVmos = true;

  final bool isVmos;

  @override
  State<AndroidGuestVmPage> createState() => _AndroidGuestVmPageState();
}

class _AndroidGuestVmPageState extends State<AndroidGuestVmPage>
    with WidgetsBindingObserver {
  Map<String, dynamic> _state = {};
  final _texture = _GuestTexture();
  final _previewImage = ValueNotifier<MemoryImage?>(null);
  MemoryImage? get _screen => _previewImage.value;
  bool _routeVisible = true;
  Size? _screenSize;
  Offset? _dragOrigin;
  Size? _dragSize;
  Timer? _refreshTimer;
  String? _error;
  String? _readError;
  String _portInput = '';
  bool _foreground = true;
  bool _refreshing = false;
  bool _refreshPending = false;
  int _bootPreviewSkips = 0;
  int _sinceSeq = -1;
  int _statusSkips = 0;
  int _idleFrames = 0;
  // Only old hosts omit capabilities. A supplied action list is authoritative.
  Map? get _caps => _state['capabilities'] as Map?;
  bool _supports(String action) {
    final caps = _caps;
    if (caps != null)
      return (caps['supportedActions'] as List).contains(action);
    return !widget.isVmos ||
        !const {
          'start',
          'stop',
          'pause',
          'resume',
          'create',
          'rename',
          'select',
          'install_runtime',
          'download_rom',
        }.contains(action);
  }

  bool _feature(String key) => _caps == null
      ? (key == 'manualConnection' ? widget.isVmos : !widget.isVmos)
      : _caps![key] == true;
  bool get _manualConnection => _feature('manualConnection');
  bool get _pinned => _feature('sessionPinned');
  bool get _guestHealth => _feature('guestHealth');
  bool get _canManageApps =>
      _feature('guestAppManagement') && _state['guestAppsAvailable'] == true;
  bool get _incremental =>
      _feature('incrementalPreview') &&
      _supports('screenshot') &&
      _state['preview'] == true;
  bool get _fastPreview =>
      _incremental &&
      !_bootPreview &&
      !_floating &&
      _canInteract &&
      _readError == null;
  bool get _fast => _incremental && _state['runtimeInstalled'] == true;
  int _inputs = 0;
  int _swipes = 0;
  int _misses = 0;
  bool get _blockCapture => _fast && _inputs != 0 && _swipes == 0;
  bool _afterInput = false;
  bool _working = false;
  int _generation = 0;
  int _memoryMiB = 4096;
  String _resolution = '720x1280';
  String _graphics = 'auto';

  String? get _status => _state['state'] as String?;
  bool get _paused => _guestPaused(_state);
  bool get _active => _paused || _state['active'] == true;
  bool get _changingImage => _status == 'IMPORTING';
  bool get _idle =>
      !_manualConnection &&
      const {'NO_IMAGE', 'NO_RUNTIME', 'STOPPED', 'FAILED'}.contains(_status) &&
      _readError == null &&
      !_active &&
      !_working;
  bool get _runtimeAvailable =>
      _state['runtimeAvailable'] == true || _state['runtimeInstalled'] == true;
  bool get _canChangeImage => _idle && _runtimeAvailable;
  bool get _installed => _state['imageInstalled'] == true;
  bool get _canReadScreen =>
      _canInteract ||
      (_supports('screenshot') &&
          _status == 'STARTING' &&
          _state['screenAvailable'] == true &&
          !_working &&
          !_paused);

  bool get _canInteract =>
      _supports('screenshot') &&
      _status == 'RUNNING' &&
      !_paused &&
      _state['screenAvailable'] == true &&
      !_working;

  // Document pickers can stay open across a guest restart. Capture the
  // current identity before showing any dialog and recheck it on the host.
  bool get _sessionReady => !_pinned
      ? _canInteract
      : _status == 'RUNNING' &&
            !_working &&
            !_paused &&
            _readError == null &&
            _state['bootCompleted'] == true &&
            _target.length == 2;
  bool get _canInstall => _supports('install_apk') && _sessionReady;
  bool get _fileActions =>
      _supports('files') && _supports('push') && _supports('pull');
  bool get _canTransfer =>
      _fileActions && _sessionReady && _state['storageReady'] != false;

  int? get _connectionPort {
    if (!RegExp(r'^[0-9]{1,5}$').hasMatch(_portInput)) return null;
    final port = int.parse(_portInput);
    return port >= 1 && port <= 65535 ? port : null;
  }

  @override
  void initState() {
    super.initState();
    WidgetsBinding.instance.addObserver(this);
    unawaited(_refresh());
  }

  @override
  void dispose() {
    WidgetsBinding.instance.removeObserver(this);
    _refreshTimer?.cancel();
    _replaceScreen(null, null);
    _previewImage.dispose();
    super.dispose();
  }

  @override
  void didChangeDependencies() {
    super.didChangeDependencies();
    final visible = TickerMode.valuesOf(context).enabled;
    if (_routeVisible == visible) return;
    _routeVisible = visible;
    if (!visible) {
      _generation++;
      _refreshTimer?.cancel();
      _texture.release(reset: true);
      _replaceScreen(null, null);
    } else if (!_childOpen) {
      unawaited(_refresh());
    }
  }

  @override
  void didChangeAppLifecycleState(AppLifecycleState state) {
    final awake = state == AppLifecycleState.resumed;
    if (awake == _foreground) return;
    _foreground = awake;
    if (!awake && _incremental) {
      _generation++;
      _refreshPending = false;
      _texture.release(reset: true);
      _afterInput = false;
      _replaceScreen(null, null);
    }
    if (_foreground) {
      unawaited(_refresh());
    } else {
      _refreshTimer?.cancel();
    }
  }

  // Pin control events to the exact guest that produced the visible frame.
  // A concurrent MCP client may restart even the same instance under a new session.
  Map<String, String> get _target {
    if (widget.isVmos) {
      final id = _state['connectionId'];
      return id is String && id.isNotEmpty ? {'connectionId': id} : const {};
    }
    if (!_pinned) return const {};
    return {
      for (final key in const ['instanceId', 'sessionId'])
        if (_state[key] case final String id when id.isNotEmpty) key: id,
    };
  }

  Future<dynamic> _control(
    String action, [
    Map<String, dynamic> options = const {},
  ]) {
    const targeted = {
      'screen',
      'tap',
      'swipe',
      'key',
      'stop',
      'pause',
      'resume',
      'float',
    };
    final arguments = {
      'action': action,
      ...options,
      if (targeted.contains(action) ||
          (widget.isVmos && action != 'connect' && action != 'status'))
        ..._target,
    };
    return widget.isVmos
        ? LocalBridge.call('androidVmosControl', arguments)
        : LocalBridge.call('androidGuestVmControl', arguments);
  }

  Map<String, dynamic> _parseStatus(dynamic value) {
    if (value is! Map || value['state'] is! String) {
      throw StateError('无法读取虚拟机状态');
    }
    final caps = value['capabilities'];
    if (value['backend'] != null &&
        value['backend'] != (widget.isVmos ? 'vmos' : 'internal')) {
      throw StateError('虚拟机后端已变化，请重新进入');
    }
    // Never downgrade a target-pinned command to control the current instance.
    if (caps != null &&
        (caps is! Map ||
            caps['supportedActions'] is! List ||
            caps['sessionPinned'] != !widget.isVmos)) {
      throw StateError('无法确认虚拟机控制能力，请刷新状态');
    }
    if (widget.isVmos &&
        caps is Map &&
        caps['connectionPinSupported'] == true &&
        value['active'] == true) {
      final id = value['connectionId'];
      if (id is! String || id.trim().isEmpty) {
        throw StateError('缺少 VMOS+ 连接标识，请刷新状态');
      }
    }
    return Map<String, dynamic>.from(value);
  }

  void _updateStatus(Map<String, dynamic> value) {
    final changed =
        _state['connectionId'] != value['connectionId'] ||
        _state['instanceId'] != value['instanceId'] ||
        _state['sessionId'] != value['sessionId'];
    final resized = _guestSurfaceSize(_state) != _guestSurfaceSize(value);
    final wasIncremental = _incremental;
    _state = value;
    final invalidated =
        wasIncremental != _incremental || !_supports('screenshot');
    if (changed || resized || invalidated || _floating || _paused)
      _texture.release(reset: true);
    if (changed ||
        invalidated ||
        resized ||
        _paused ||
        value['screenAvailable'] != true ||
        _floating) {
      _bootPreviewSkips = 0;
      _dragOrigin = null;
      _dragSize = null;
      _replaceScreen(null, null);
    }
  }

  void _replaceScreen(MemoryImage? image, Size? dimensions, {int seq = -1}) {
    final previous = _screen;
    _sinceSeq = seq;
    _misses = 0;
    _idleFrames = 0;
    if (dimensions == null) {
      _texture.release();
      _statusSkips = 0;
      _afterInput = false;
    }
    if (dimensions != _screenSize) {
      _dragOrigin = null;
      _dragSize = null;
    }
    _screenSize = dimensions;
    _previewImage.value = image;
    if (previous != null) unawaited(previous.evict());
  }

  bool get _bootPreview => _guestHealth && _state['bootFinished'] == false;

  Future<void> _refresh({bool periodic = false}) async {
    if (!mounted ||
        _childOpen ||
        !_foreground ||
        !_routeVisible ||
        _working ||
        _blockCapture)
      return;
    if (_refreshing) {
      // Coalesce explicit refreshes behind a slow status read or PNG.
      if (!periodic) _refreshPending = true;
      return;
    }
    _refreshTimer?.cancel();
    _refreshing = true;
    final started = Stopwatch()..start();
    final generation = _generation;
    final fromInput = _afterInput;
    _afterInput = false;
    try {
      // The private provider validates both ids on every frame. Keep heavier
      // network, storage and process diagnostics at the existing 1 Hz cadence.
      if (fromInput && _fast && _canReadScreen) {
        // Never put a diagnostic status request ahead of the first post-input frame.
        _statusSkips = 1;
      } else if (periodic && _fastPreview && _statusSkips > 0) {
        _statusSkips--;
      } else {
        final value = _parseStatus(await _control('status'));
        if (!mounted || generation != _generation) return;
        setState(() {
          _updateStatus(value);
          _readError = null;
          _statusSkips = !_fastPreview
              ? 0
              : _idleFrames >= 6
              ? 1
              : _idleFrames >= 3
              ? (_fast ? 4 : 1)
              : (_fast ? 11 : 4);
        });
      }
      if (!_childOpen && !_floating && _foreground && _canReadScreen) {
        // Keep boot status live each second but skip three automatic PNGs.
        if (periodic && _bootPreview && _bootPreviewSkips > 0) {
          _bootPreviewSkips--;
          return;
        }
        _bootPreviewSkips = _bootPreview ? 3 : 0;
        if (_incremental && _target.length != 2) throw StateError('缺少虚拟机会话标识');
        final previous = _texture.id;
        bool current() =>
            mounted &&
            _foreground &&
            _routeVisible &&
            !_childOpen &&
            !_floating &&
            generation == _generation;
        final frame = await _texture.read(
          surface: _guestSurfaceSize(_state),
          since: _sinceSeq,
          incremental: _incremental,
          fast: _fast,
          vmos: widget.isVmos,
          current: current,
          request: (args) => _control('screen', args),
        );
        if (!current()) return;
        if (frame == null) {
          if (_idleFrames < 6) _idleFrames++;
          if (_idleFrames == 3 || _idleFrames == 6) {
            final skips = _fast && _idleFrames == 3 ? 4 : 1;
            if (_statusSkips > skips) _statusSkips = skips;
          }
          return;
        }
        final bytes = frame.bytes;
        if (bytes == null &&
            previous == _texture.id &&
            _screenSize == frame.size &&
            _screen == null) {
          // The engine composites the new buffer; Dart only advances its cursor.
          _sinceSeq = frame.seq;
          _misses = _idleFrames = 0;
          return;
        }
        final image = bytes == null ? null : MemoryImage(bytes);
        if (image != null && _screen != null && _screenSize == frame.size) {
          // PNG fallback: a new frame does not change controls or hit geometry.
          _replaceScreen(image, frame.size, seq: frame.seq);
        } else {
          setState(() => _replaceScreen(image, frame.size, seq: frame.seq));
        }
      }
    } catch (failure) {
      if (mounted && generation == _generation) {
        if (_fast &&
            (_screen != null || _texture.id != null) &&
            BridgeCall.readable(failure).endsWith('NO_FRAME') &&
            ++_misses <= 6) {
          _sinceSeq = -1;
          _idleFrames = 0;
          return;
        }
        setState(() {
          _readError = BridgeCall.readable(failure);
          _replaceScreen(null, null);
        });
      }
    } finally {
      _refreshing = false;
      if (_refreshPending) {
        _refreshPending = false;
        unawaited(_refresh());
      } else {
        _scheduleRefresh(started.elapsedMilliseconds);
      }
    }
  }

  void _scheduleRefresh([int elapsedMs = 0]) {
    _refreshTimer?.cancel();
    if (mounted &&
        !_childOpen &&
        _foreground &&
        _routeVisible &&
        (_active || _changingImage) &&
        !_working &&
        !_blockCapture) {
      final interval = !_fastPreview
          ? 1000
          : !_fast
          ? (_idleFrames >= 3 ? 500 : 200)
          : _idleFrames >= 6
          ? 500
          : _idleFrames >= 3
          ? 180
          : 83;
      final delay = _fastPreview && _fast
          ? (interval - elapsedMs).clamp(16, interval).toInt()
          : interval;
      _refreshTimer = Timer(
        Duration(milliseconds: delay),
        () => _refresh(periodic: true),
      );
    }
  }

  Widget _setupPanel(ThemeData theme) {
    final needsRuntime =
        _runtimeAvailable && _state['runtimeInstalled'] != true;
    final legacy = _state['legacyCount'];
    final secondary = theme.textTheme.bodySmall?.copyWith(
      color: theme.colorScheme.onSurfaceVariant,
      height: 1.5,
    );
    return Card.outlined(
      margin: const EdgeInsets.only(top: 12),
      child: Padding(
        padding: const EdgeInsets.all(16),
        child: Column(
          crossAxisAlignment: CrossAxisAlignment.stretch,
          children: [
            Text('Android 13 · ARM64', style: theme.textTheme.titleMedium),
            const SizedBox(height: 6),
            Text(
              '实例各有独立桌面和应用数据。客体与手机共享系统内核，使用 AI.js Pro 的应用权限。只运行可信的镜像和应用。',
              style: secondary,
            ),
            if (legacy is int && legacy > 0) ...[
              const SizedBox(height: 8),
              Text('已保留 $legacy 份旧版磁盘。不会转换或覆盖旧数据。', style: secondary),
            ],
            if (!_installed) ...[
              const SizedBox(height: 8),
              Text('旧独立版的实例仍在原组件中，不会自动迁移。若需保留，请勿卸载原组件。', style: secondary),
            ],
            if (needsRuntime && _supports('install_runtime')) ...[
              const Divider(height: 24),
              Text('首次启动前，从局域网下载运行组件 ZIP。校验后由应用加载，无需另装 APK。', style: secondary),
              const SizedBox(height: 10),
              FilledButton.icon(
                onPressed: _idle ? () => _change('install_runtime') : null,
                icon: const Icon(Icons.download_rounded),
                label: const Text('下载运行组件'),
              ),
            ],
            const Divider(height: 24),
            if (_installed && _supports('create')) ...[
              FilledButton.tonalIcon(
                onPressed: _canChangeImage ? _createInstance : null,
                icon: const Icon(Icons.add_rounded),
                label: const Text('新建实例'),
              ),
              const SizedBox(height: 8),
              Text('复用已导入的系统包，各实例的应用数据相互独立。', style: secondary),
            ] else if (!_installed) ...[
              Text('创建实例', style: theme.textTheme.titleSmall),
              const SizedBox(height: 6),
              Text(
                !_runtimeAvailable
                    ? '内置运行环境不可用，请检查设备是否为 Android 10 以上的 64 位 ARM 系统。'
                    : '下载系统包或导入受信任的 Android 13 ARM64 .vrom 文件。首次导入需预留约 5.4 GB 空间。',
                style: secondary,
              ),
              const SizedBox(height: 10),
              Wrap(
                spacing: 8,
                runSpacing: 8,
                children: [
                  if (_supports('download_rom'))
                    FilledButton.tonalIcon(
                      onPressed: _canChangeImage
                          ? () => _change('download_rom')
                          : null,
                      icon: const Icon(Icons.download_outlined),
                      label: const Text('下载系统包'),
                    ),
                  if (_feature('imageImport'))
                    OutlinedButton.icon(
                      onPressed: _canChangeImage
                          ? () => _change('import')
                          : null,
                      icon: const Icon(Icons.file_open_outlined),
                      label: const Text('导入 .vrom'),
                    ),
                ],
              ),
            ],
          ],
        ),
      ),
    );
  }

  Future<void> _change(
    String action, [
    Map<String, dynamic> options = const {},
  ]) async {
    if (_working) return;
    _refreshTimer?.cancel();
    _generation++;
    setState(() {
      _working = true;
      _readError = null;
      _error = null;
    });
    try {
      final result = action == 'import'
          ? await LocalBridge.call('importAndroidGuestImage')
          : await _control(action, options);
      if (mounted && result != null) {
        final value = _parseStatus(result);
        setState(() => _updateStatus(value));
      }
    } catch (failure) {
      if (mounted) setState(() => _error = BridgeCall.readable(failure));
    } finally {
      if (mounted) setState(() => _working = false);
      _scheduleRefresh();
    }
  }

  Future<void> _input(String action, Map<String, dynamic> options) async {
    if (!_supports(action) ||
        !_canInteract ||
        !_foreground ||
        !_routeVisible ||
        _childOpen)
      return;
    final fast = _fast;
    if (fast) {
      // The host serializes input separately from previews. Send every gesture
      // in order and refresh once the last outstanding input is acknowledged.
      _refreshTimer?.cancel();
      _idleFrames = 0;
      _generation++;
    } else if (_inputs != 0) {
      return;
    }
    final swipe = fast && action == 'swipe';
    _inputs++;
    if (swipe) _swipes++;
    final generation = _generation;
    try {
      final sent = _control(action, options);
      if (_swipes > 0 && !_floating) {
        _afterInput = true;
        unawaited(_refresh());
      }
      await sent;
      if (!fast &&
          mounted &&
          generation == _generation &&
          (_bootPreview || _incremental) &&
          _canInteract &&
          !_floating &&
          !_childOpen) {
        _idleFrames = 0;
        _generation++;
        unawaited(_refresh());
      }
    } catch (failure) {
      if (mounted && generation == _generation && _canInteract) {
        setState(() => _error = BridgeCall.readable(failure));
      }
    } finally {
      _inputs--;
      if (swipe) _swipes--;
      if (fast &&
          mounted &&
          _inputs == 0 &&
          _foreground &&
          !_childOpen &&
          !_working) {
        _afterInput = generation == _generation && _canInteract && !_floating;
        if (swipe && _afterInput) {
          _generation++;
          _idleFrames = 0;
        }
        unawaited(_refresh());
      }
    }
  }

  Future<void> _togglePause() async {
    final instance = _state['instanceId'];
    if (!_supports(_paused ? 'resume' : 'pause') ||
        _working ||
        instance is! String ||
        instance.isEmpty)
      return;
    final resume = _paused;
    if (!resume && (_status != 'RUNNING' || _state['canPause'] == false))
      return;
    await _change(resume ? 'resume' : 'pause', {'instanceId': instance});
    // Re-read the real state, also fetching a new frame after resume.
    if (mounted) await _refresh();
  }

  void _beginSwipe(DragDownDetails details) {
    _dragOrigin = details.localPosition;
    _dragSize = _screenSize;
  }

  void _finishSwipe(DragEndDetails details) {
    final from = _dragOrigin;
    final size = _dragSize;
    _dragOrigin = null;
    _dragSize = null;
    if (from == null || size == null || size != _screenSize) return;
    // FittedBox already maps the gesture into the guest image's pixel space.
    final to = details.localPosition;
    int x(Offset p) => p.dx.round().clamp(0, size.width.toInt() - 1).toInt();
    int y(Offset p) => p.dy.round().clamp(0, size.height.toInt() - 1).toInt();
    if (x(from) == x(to) && y(from) == y(to)) return;
    unawaited(
      _input('swipe', {
        'x': x(from),
        'y': y(from),
        'endX': x(to),
        'endY': y(to),
      }),
    );
  }

  bool get _canSwipe => _supports('swipe') && _canInteract;

  Widget _preview(Size size) => Semantics(
    label: 'Android 虚拟机画面',
    child: ConstrainedBox(
      constraints: BoxConstraints(
        maxHeight: (MediaQuery.sizeOf(context).height * .65)
            .clamp(160, 640)
            .toDouble(),
      ),
      child: FittedBox(
        fit: BoxFit.contain,
        child: GestureDetector(
          key: ValueKey((_state['instanceId'], _state['sessionId'])),
          behavior: HitTestBehavior.opaque,
          onVerticalDragDown: _canSwipe ? _beginSwipe : null,
          onVerticalDragEnd: _canSwipe ? _finishSwipe : null,
          onHorizontalDragDown: _canSwipe ? _beginSwipe : null,
          onHorizontalDragEnd: _canSwipe ? _finishSwipe : null,
          onTapUp: _supports('tap') && _canInteract
              ? (details) => _input('tap', {
                  'x': details.localPosition.dx.round().clamp(
                    0,
                    size.width.toInt() - 1,
                  ),
                  'y': details.localPosition.dy.round().clamp(
                    0,
                    size.height.toInt() - 1,
                  ),
                })
              : null,
          child: _screen == null
              ? _texture.display(size)
              : RepaintBoundary(
                  child: ValueListenableBuilder<MemoryImage?>(
                    valueListenable: _previewImage,
                    builder: (context, preview, _) {
                      if (preview == null) return SizedBox.fromSize(size: size);
                      return Image(
                        image: preview,
                        width: size.width,
                        height: size.height,
                        gaplessPlayback: true,
                        errorBuilder: (context, error, stack) {
                          WidgetsBinding.instance.addPostFrameCallback((_) {
                            if (mounted && identical(_screen, preview)) {
                              setState(() {
                                _readError = '虚拟机画面解码失败';
                                _replaceScreen(null, null);
                              });
                            }
                          });
                          return const SizedBox.shrink();
                        },
                      );
                    },
                  ),
                ),
        ),
      ),
    ),
  );

  Widget _key(IconData icon, String title, String key) => IconButton(
    tooltip: title,
    icon: Icon(icon),
    onPressed: _canInteract ? () => _input('key', {'key': key}) : null,
  );

  List<Widget> _connectionControls() {
    if (_active) {
      final port = _state['port'];
      final instance = [
        if (port is int) 'ADB 端口 $port',
        if (_state['model'] case final String model when model.isNotEmpty)
          model,
        if (_state['release'] case final String release when release.isNotEmpty)
          'Android $release',
      ];
      return [
        if (instance.isNotEmpty)
          Padding(
            padding: const EdgeInsets.only(bottom: 10),
            child: Text(instance.join(' · ')),
          ),
        Align(
          alignment: Alignment.centerLeft,
          child: FilledButton.tonalIcon(
            onPressed: _working ? null : () => _change('disconnect'),
            icon: const Icon(Icons.link_off_outlined),
            label: const Text('断开连接'),
          ),
        ),
      ];
    }

    final port = _connectionPort;
    final canConnect = _status == 'DISCONNECTED' && !_working && port != null;
    return [
      const Text(
        '启动 VMOS+ 的 Android 15 实例并开启该实例的 ADB 调试。填写它在此手机使用的 ADB 端口，并在客体中确认调试授权。',
      ),
      const SizedBox(height: 12),
      TextFormField(
        key: const ValueKey('android-vmos-port'),
        initialValue: _portInput,
        enabled: !_working,
        keyboardType: TextInputType.number,
        autocorrect: false,
        enableSuggestions: false,
        decoration: InputDecoration(
          labelText: 'ADB 端口',
          errorText: _portInput.isNotEmpty && port == null
              ? '请输入 1 到 65535 之间的十进制端口'
              : null,
        ),
        onChanged: (value) => setState(() => _portInput = value),
      ),
      const SizedBox(height: 12),
      Align(
        alignment: Alignment.centerLeft,
        child: FilledButton.icon(
          onPressed: canConnect
              ? () {
                  FocusScope.of(context).unfocus();
                  _change('connect', {'port': port});
                }
              : null,
          icon: const Icon(Icons.link_outlined),
          label: const Text('连接虚拟机'),
        ),
      ),
    ];
  }

  bool _childOpen = false;
  bool get _floating => _state['floating'] == true;
  List<Map<String, dynamic>> get _profiles =>
      (_state['instances'] as List? ?? const [])
          .whereType<Map>()
          .map((it) => Map<String, dynamic>.from(it))
          .toList();

  Future<bool> _confirm(
    String title,
    String body,
    String action, {
    bool danger = false,
  }) async {
    return await showDialog<bool>(
          context: context,
          builder: (dialog) => AlertDialog(
            title: Text(title),
            content: Text(body),
            actions: [
              TextButton(
                onPressed: () => Navigator.pop(dialog, false),
                child: const Text('取消'),
              ),
              FilledButton(
                style: danger
                    ? FilledButton.styleFrom(
                        backgroundColor: Theme.of(dialog).colorScheme.error,
                      )
                    : null,
                onPressed: () => Navigator.pop(dialog, true),
                child: Text(action),
              ),
            ],
          ),
        ) ==
        true;
  }

  Future<({String name, String localeMode})?> _instanceDetails({
    String? initial,
  }) async {
    final creating = initial == null;
    var name = initial ?? '';
    var localeMode = 'phone';
    final value = await showDialog<String>(
      context: context,
      builder: (dialog) => AlertDialog(
        title: Text(creating ? '新建独立实例' : '重命名实例'),
        scrollable: true,
        content: Column(
          mainAxisSize: MainAxisSize.min,
          children: [
            TextFormField(
              initialValue: initial,
              decoration: const InputDecoration(labelText: '实例名称'),
              autofocus: true,
              maxLength: 40,
              textInputAction: TextInputAction.done,
              onChanged: (v) => name = v,
              onFieldSubmitted: (v) => Navigator.pop(dialog, v),
            ),
            if (creating) ...[
              const SizedBox(height: 8),
              StatefulBuilder(
                builder: (_, update) => DropdownButtonFormField<String>(
                  initialValue: localeMode,
                  isExpanded: true,
                  decoration: InputDecoration(
                    labelText: '首次语言',
                    helperMaxLines: 3,
                    helperText: switch (localeMode) {
                      'zh-CN' => '首次启动使用简体中文，保留原语言作为备选。',
                      'image' => '保留镜像自带的语言设置。',
                      _ => '跟随手机语言，保留你在虚拟机内的手动调整。',
                    },
                  ),
                  items: const [
                    DropdownMenuItem(value: 'phone', child: Text('跟随手机')),
                    DropdownMenuItem(value: 'zh-CN', child: Text('简体中文')),
                    DropdownMenuItem(value: 'image', child: Text('镜像默认')),
                  ],
                  onChanged: (mode) {
                    if (mode != null) update(() => localeMode = mode);
                  },
                ),
              ),
            ],
          ],
        ),
        actions: [
          TextButton(
            onPressed: () => Navigator.pop(dialog),
            child: const Text('取消'),
          ),
          FilledButton(
            onPressed: () => Navigator.pop(dialog, name),
            child: Text(creating ? '创建' : '保存'),
          ),
        ],
      ),
    );
    if (value == null || !mounted) return null;
    final trimmed = value.trim();
    if (trimmed.isEmpty || trimmed.length > 40) {
      message(context, '实例名称需为 1 到 40 个字符');
      return null;
    }
    return (name: trimmed, localeMode: localeMode);
  }

  Future<void> _createInstance() async {
    if (!_canChangeImage || !_installed) return;
    final source = _state['instanceId'];
    final draft = await _instanceDetails();
    if (!mounted || draft == null || !_canChangeImage || !_installed) return;
    if (source != _state['instanceId']) {
      message(context, '实例已切换，请重新创建。');
      return;
    }
    await _change('create', {
      'name': draft.name,
      'localeMode': draft.localeMode,
    });
  }

  Future<void> _manage(Map<String, dynamic> entry, String op) async {
    if (!_canChangeImage) return;
    final args = <String, dynamic>{'id': entry['id']};
    if (op == 'rename') {
      final draft = await _instanceDetails(initial: entry['name'].toString());
      if (draft == null) return;
      args['name'] = draft.name;
    }
    if (op == 'remove' &&
        !await _confirm(
          '删除「${entry['name']}」？',
          '该实例的应用和用户数据将永久删除，其他实例不受影响。',
          '永久删除',
          danger: true,
        ))
      return;
    if (mounted && _canChangeImage) await _change(op, args);
  }

  Future<void> _install() async {
    if (!_canInstall) return;
    final target = _target;
    if (!await _confirm(
      '安装应用到虚拟机？',
      widget.isVmos
          ? '只安装到当前客体。请选择可信的单个 APK，最大 512 MiB。同包名应用可能被更新。'
          : '安装到当前客体。客体与 AI.js Pro 共享应用权限，只能选择可信的单个 APK，最大 512 MiB。同包名应用可能被更新。',
      '选择 APK',
    ))
      return;
    if (!mounted || !_canInstall) return;
    if (target.entries.any((e) => _state[e.key] != e.value)) {
      message(context, '运行实例已变化，请重新选择');
      return;
    }
    _refreshTimer?.cancel();
    _generation++;
    String? installed;
    setState(() {
      _working = true;
      _readError = null;
      _error = null;
    });
    try {
      final result = await LocalBridge.call('androidVmDocument', {
        'backend': widget.isVmos ? 'vmos' : 'internal',
        'action': 'install',
        ...target,
      });
      if (!mounted || result == null) return;
      if (result['installed'] != true) throw StateError('未确认安装成功，请检查虚拟机内的应用列表');
      if (_canManageApps) {
        installed = result['packageName'] as String?;
      } else {
        message(
          context,
          widget.isVmos
              ? result['cleanupWarning']?.toString() ?? '应用已安装到虚拟机'
              : '已安装 ${result['packageName']} · 运行情况待验证',
        );
      }
    } catch (e) {
      if (mounted) setState(() => _error = BridgeCall.readable(e));
    } finally {
      if (mounted) setState(() => _working = false);
      _scheduleRefresh();
    }
    if (mounted &&
        installed != null &&
        target.entries.every((e) => _target[e.key] == e.value)) {
      await _openApps(installed);
    }
  }

  Future<void> _openApps([String? installed]) async {
    if (!_canManageApps || !_sessionReady || _childOpen) return;
    final target = _target;
    final page = await _openGuestPage<String>(
      _GuestAppsPage(target: target, initialPackage: installed),
    );
    if (!mounted || page == null) return;
    await _showTarget(target);
  }

  Future<void> _showTarget(Map<String, String> target) async {
    if (target.length != 2 ||
        !_canInteract ||
        target.entries.any((e) => _target[e.key] != e.value)) {
      message(context, '虚拟机会话已变化，请重新进入');
      return;
    }
    await _openCast();
  }

  Future<void> _openParameters() async {
    if (_working) return;
    final target = _target;
    bool showSettings = false;
    final value = await _openGuestPage<_GuestOptions>(
      _GuestParametersPage(
        vmos: widget.isVmos,
        onGuestOpened: () => showSettings = true,
        state: {
          ..._state,
          'lastPreview': _texture.id != null
              ? 'Flutter 纹理合成'
              : _screen != null
              ? '图像预览'
              : '待确认',
        },
        options: (
          memory: _memoryMiB,
          resolution: _resolution,
          graphics: _graphics,
        ),
      ),
    );
    if (mounted && showSettings) await _showTarget(target);
    if (value != null && mounted && !_active) {
      setState(() {
        _memoryMiB = value.memory;
        _resolution = value.resolution;
        _graphics = value.graphics;
      });
    }
  }

  Future<void> _openCast() async {
    if (!_canInteract) return;
    final target = _target;
    if (_floating) {
      await _change('float', {'show': false});
      if (!mounted ||
          _floating ||
          !_canInteract ||
          target.entries.any((e) => _state[e.key] != e.value))
        return;
    }
    await _openGuestPage<void>(
      _GuestCastPage(
        vmos: widget.isVmos,
        target: target,
        incremental: _incremental,
        fast: _fast,
        surfaceSize: _guestSurfaceSize(_state),
      ),
    );
  }

  Future<void> _openFiles() async {
    if (_canTransfer) {
      await _openGuestPage<void>(
        _GuestFiles(vmos: widget.isVmos, target: _target),
      );
    }
  }

  Future<T?> _openGuestPage<T>(Widget page) async {
    if (_childOpen) return null;
    // SnackBars follow routes under the same ScaffoldMessenger. Keep the
    // previous action's message clear of the transfer page's upload button.
    ScaffoldMessenger.of(context).removeCurrentSnackBar();
    _childOpen = true;
    _generation++;
    _texture.release(reset: true);
    if (_incremental) {
      _sinceSeq = -1;
      _idleFrames = 0;
      _afterInput = false;
    }
    _refreshTimer?.cancel();
    try {
      return await Navigator.of(context)
          .push<T>(MaterialPageRoute<T>(builder: (_) => page));
    } finally {
      _childOpen = false;
      if (mounted) await _refresh();
    }
  }

  Future<void> _toggleFloat() async {
    if (!_floating && _state['overlayAllowed'] == false) {
      if (await _confirm(
            '允许显示小窗？',
            '请在系统设置中允许 AI.js Pro 显示悬浮窗，返回后再次点「小窗」。',
            '打开设置',
          ) &&
          mounted) {
        try {
          await LocalBridge.call('overlaySettings');
        } catch (e) {
          if (mounted) message(context, BridgeCall.readable(e));
        }
      }
      return;
    }
    await _change('float', {'show': !_floating});
    if (mounted && _fast && !_floating && _canReadScreen) unawaited(_refresh());
  }

  Widget _tools(ThemeData theme) {
    final colors = theme.colorScheme;
    Widget item(String label, IconData icon, VoidCallback? onTap) {
      final enabled = onTap != null;
      return Expanded(
        child: InkWell(
          borderRadius: BorderRadius.circular(14),
          onTap: onTap,
          child: Padding(
            padding: const EdgeInsets.symmetric(vertical: 10, horizontal: 2),
            child: Column(
              children: [
                Icon(
                  icon,
                  size: 23,
                  color: enabled ? colors.primary : theme.disabledColor,
                ),
                const SizedBox(height: 6),
                Text(
                  label,
                  textAlign: TextAlign.center,
                  style: theme.textTheme.labelMedium?.copyWith(
                    color: enabled ? colors.onSurface : theme.disabledColor,
                  ),
                ),
              ],
            ),
          ),
        ),
      );
    }

    return Padding(
      padding: const EdgeInsets.only(top: 10),
      child: Material(
        color: colors.surfaceContainerLow,
        borderRadius: BorderRadius.circular(18),
        child: Row(
          children: [
            if (_supports('install_apk'))
              item(
                '安装应用',
                Icons.install_mobile_outlined,
                _canInstall ? _install : null,
              ),
            if (_canManageApps)
              item(
                '应用权限',
                Icons.admin_panel_settings_outlined,
                _sessionReady ? () => _openApps() : null,
              ),
            if (_fileActions)
              item(
                '文件互传',
                Icons.swap_vert_rounded,
                _canTransfer ? _openFiles : null,
              ),
            if (_supports('screenshot'))
              item(
                _manualConnection ? '投屏' : '全屏',
                Icons.fullscreen_rounded,
                _canInteract ? _openCast : null,
              ),
            if (_supports('float'))
              item(
                _floating ? '收起小窗' : '小窗',
                Icons.picture_in_picture_alt_rounded,
                _canInteract ? _toggleFloat : null,
              ),
          ],
        ),
      ),
    );
  }

  Widget _statusCard(
    ThemeData theme,
    String status,
    String boot,
    List<String> details,
  ) {
    final cs = theme.colorScheme;
    final rows = _profiles;
    final selected = rows.where((v) => v['selected'] == true).firstOrNull;
    final title = widget.isVmos
        ? 'VMOS+ · Android 15'
        : selected?['name']?.toString() ?? '内置 Android';
    final bytes = selected?['bytes'];
    final subtitle = [
      if (details.isNotEmpty) details.join(' · '),
      if (bytes is num && !_active) '共享系统包 ${_diskSize(bytes)}',
    ].join(' · ');
    final fault = _state['guestFault']?.toString();
    final health = _guestHealth ? _state['health'] : null;
    final good =
        _status == 'RUNNING' &&
        !_paused &&
        fault == null &&
        !_bootPreview &&
        (health == null || health == 'READY');
    final accent = _status == 'FAILED' || fault != null
        ? cs.error
        : good
        ? AppTheme.successFor(theme.brightness == Brightness.dark)
        : cs.primary;
    final progress = _state['archiveDone'];
    final total = _state['archiveTotal'];
    return DecoratedBox(
      decoration: BoxDecoration(
        gradient: LinearGradient(
          colors: [
            Color.alphaBlend(cs.primary.withValues(alpha: .08), cs.surface),
            cs.surface,
          ],
        ),
        borderRadius: BorderRadius.circular(22),
        border: Border.all(color: cs.outlineVariant),
      ),
      child: Padding(
        padding: const EdgeInsets.fromLTRB(14, 14, 10, 14),
        child: Column(
          crossAxisAlignment: CrossAxisAlignment.start,
          children: [
            Row(
              children: [
                Container(
                  width: 46,
                  height: 50,
                  decoration: BoxDecoration(
                    color: cs.primaryContainer,
                    borderRadius: BorderRadius.circular(14),
                  ),
                  child: Icon(
                    _paused
                        ? Icons.pause_rounded
                        : widget.isVmos
                        ? Icons.devices_other_rounded
                        : Icons.android_rounded,
                    size: 29,
                    color: cs.onPrimaryContainer,
                  ),
                ),
                const SizedBox(width: 12),
                Expanded(
                  child: Column(
                    crossAxisAlignment: CrossAxisAlignment.start,
                    children: [
                      Text(
                        title,
                        maxLines: 2,
                        overflow: TextOverflow.ellipsis,
                        style: theme.textTheme.titleMedium?.copyWith(
                          fontWeight: FontWeight.w700,
                        ),
                      ),
                      const SizedBox(height: 3),
                      Row(
                        children: [
                          DecoratedBox(
                            decoration: BoxDecoration(
                              color: accent,
                              shape: BoxShape.circle,
                            ),
                            child: const SizedBox.square(dimension: 7),
                          ),
                          const SizedBox(width: 6),
                          Flexible(
                            child: Text(
                              status,
                              style: theme.textTheme.bodyMedium?.copyWith(
                                color: accent,
                              ),
                            ),
                          ),
                        ],
                      ),
                    ],
                  ),
                ),
                if (selected != null && _supports('rename'))
                  IconButton(
                    tooltip: '重命名实例',
                    onPressed: _canChangeImage
                        ? () => _manage(selected, 'rename')
                        : null,
                    icon: const Icon(Icons.edit_outlined, size: 19),
                  ),
              ],
            ),
            if (_guestHealth &&
                !_paused &&
                (_status == 'RUNNING' || _status == 'STARTING') &&
                (health != null || _state['servicesReady'] is bool)) ...[
              const SizedBox(height: 8),
              Text(
                [
                  switch (_state['servicesReady']) {
                    true => '系统服务已响应',
                    false => '系统服务未就绪',
                    _ => '系统服务待确认',
                  },
                  switch (_state['screenAvailable']) {
                    true => '画面可用',
                    false => '等待画面',
                    _ => '画面待确认',
                  },
                ].join(' · '),
                style: theme.textTheme.bodySmall?.copyWith(
                  color: cs.onSurfaceVariant,
                ),
              ),
            ],
            if (_guestHealth && _status == 'RUNNING' && !_paused) ...[
              const SizedBox(height: 8),
              Text(
                [
                  switch (_state['networkReady']) {
                    true => '网络已就绪',
                    false => '网络未就绪',
                    _ => '网络待确认',
                  },
                  switch (_state['storageReady']) {
                    true => '共享存储已就绪',
                    false => '共享存储未就绪',
                    _ => '共享存储待确认',
                  },
                ].join(' · '),
                style: theme.textTheme.bodySmall?.copyWith(
                  color: cs.onSurfaceVariant,
                ),
              ),
            ],
            if (subtitle.isNotEmpty || boot.isNotEmpty || fault != null)
              const SizedBox(height: 8),
            if (subtitle.isNotEmpty)
              Text(
                subtitle,
                style: theme.textTheme.bodySmall?.copyWith(
                  color: cs.onSurfaceVariant,
                ),
              ),
            if (boot.isNotEmpty) Text(boot, style: theme.textTheme.bodyMedium),
            if (fault != null) Text(fault, style: TextStyle(color: cs.error)),
            if (_changingImage) ...[
              const SizedBox(height: 8),
              if (progress is num && total is num && total > 0) ...[
                LinearProgressIndicator(
                  value: (progress / total).clamp(0.0, 1.0),
                ),
                Text(
                  '${_diskSize(progress)} / ${_diskSize(total)}',
                  style: theme.textTheme.bodySmall,
                ),
              ] else
                const LinearProgressIndicator(),
            ],
          ],
        ),
      ),
    );
  }

  String _diskSize(num value) => value >= 1 << 30
      ? '${(value / (1 << 30)).toStringAsFixed(2)} GiB'
      : formatSize(value);

  Widget _otherInstances(ThemeData theme) {
    final rows = _profiles.where((v) => v['selected'] != true);
    if (rows.isEmpty) return const SizedBox.shrink();
    return Column(
      crossAxisAlignment: CrossAxisAlignment.start,
      children: [
        Padding(
          padding: const EdgeInsets.only(top: 16, bottom: 6),
          child: Text(
            '其他实例 · ${rows.length}',
            style: theme.textTheme.titleSmall,
          ),
        ),
        for (final entry in rows)
          Card.outlined(
            margin: const EdgeInsets.only(bottom: 6),
            child: ListTile(
              key: ValueKey('guest-${entry['id']}'),
              leading: const Icon(Icons.phone_android_rounded),
              title: Text(
                entry['name'].toString(),
                maxLines: 1,
                overflow: TextOverflow.ellipsis,
              ),
              subtitle: const Text('已停止'),
              enabled: _canChangeImage,
              onTap: () => _manage(entry, 'select'),
              trailing: PopupMenuButton<String>(
                enabled: _canChangeImage,
                onSelected: (action) => _manage(entry, action),
                itemBuilder: (_) => [
                  const PopupMenuItem(value: 'select', child: Text('切换至此实例')),
                  if (_supports('rename'))
                    const PopupMenuItem(value: 'rename', child: Text('重命名')),
                  if (_feature('instanceRemoval'))
                    const PopupMenuItem(value: 'remove', child: Text('删除实例')),
                ],
              ),
            ),
          ),
        if (!_canChangeImage) const Text('停机并完成当前任务后即可切换实例。'),
      ],
    );
  }

  @override
  Widget build(BuildContext context) {
    final theme = Theme.of(context);
    final builtInRunning =
        _guestHealth &&
        !_paused &&
        (_status == 'RUNNING' || _status == 'STARTING');
    final bootMessage = builtInRunning
        ? _state['bootMessage']?.toString().trim() ?? ''
        : '';
    final width = _state['displayWidth'];
    final height = _state['displayHeight'];
    final details = <String>[
      if (_active) ...[
        if (_state['memoryMiB'] case final int mem) '${mem ~/ 1024} GiB',
        if (width is int && width > 0 && height is int && height > 0)
          '$width × $height',
        if (_guestHealth)
          switch (_state['guestGraphics']) {
            'software' => '软件渲染',
            'gfxstream' => 'gfxstream',
            _ => '渲染待确认',
          },
      ],
    ];
    final statusText = switch (_status) {
      _ when _paused && _state['pauseUnconfirmed'] == true => '暂停状态待确认',
      _ when _paused => '已暂停',
      'IMPORTING' when _state['archiveKind'] == 'runtime' => '正在准备运行组件',
      'IMPORTING' => '正在准备系统包',
      'STOPPED' when _state['runtimeInstalled'] == false && _runtimeAvailable =>
        '待下载运行组件',
      'NO_RUNTIME' => '内置运行环境不可用',
      'NO_IMAGE' => '待创建实例',
      'STOPPED' when !_installed || _state['instanceId'] == '' => '待创建实例',
      'STOPPED' => '已停止',
      'STARTING' => '正在启动 Android',
      'RUNNING' when _manualConnection => '已连接',
      'RUNNING' when _state['health'] == 'DEGRADED' => '正在运行 · 部分功能受限',
      'RUNNING' when _bootPreview => '正在启动 Android',
      'RUNNING' => '正在运行',
      'DISCONNECTED' => '未连接',
      'STOPPING' => '正在关机',
      'FAILED' => '虚拟机运行失败',
      null => '正在读取状态',
      _ => '状态未确认',
    };
    final readyToStart = _supports('start') && _guestCanStart(_state);
    final phonePixels = _guestPhonePixels(_state);
    final canStart =
        _canChangeImage &&
        readyToStart &&
        (_resolution != 'phone' || phonePixels != null);
    final screen = _screen;
    final screenSize = _screenSize;
    final error = _error ?? _readError ?? _state['lastError'] as String?;
    return AnnotatedRegion<SystemUiOverlayStyle>(
      value: utilitySystemBars(context),
      child: Scaffold(
        appBar: AppBar(
          title: Text(widget.isVmos ? 'VMOS+' : 'Android 虚拟机'),
          actions: [
            TextButton.icon(
              icon: const Icon(Icons.tune_rounded, size: 20),
              label: const Text('参数'),
              onPressed: (_working || _status == null) ? null : _openParameters,
            ),
            IconButton(
              tooltip: '刷新虚拟机状态',
              onPressed: _working ? null : _refresh,
              icon: const Icon(Icons.refresh),
            ),
          ],
        ),
        bottomNavigationBar: _supports('key') && _active && !_paused
            ? SafeArea(
                child: Wrap(
                  alignment: WrapAlignment.center,
                  children: [
                    _key(Icons.arrow_back, '返回', 'back'),
                    _key(Icons.home_outlined, '主屏幕', 'home'),
                    _key(Icons.keyboard_return, '回车', 'enter'),
                    _key(Icons.power_settings_new, '电源', 'power'),
                    _key(Icons.volume_down_outlined, '降低音量', 'volume_down'),
                    _key(Icons.volume_up_outlined, '提高音量', 'volume_up'),
                  ],
                ),
              )
            : null,
        body: ListView(
          padding: const EdgeInsets.fromLTRB(16, 8, 16, 24),
          children: [
            if (_working) const LinearProgressIndicator(),
            _statusCard(theme, statusText, bootMessage, details),
            const SizedBox(height: 10),
            if (_paused)
              Padding(
                padding: const EdgeInsets.only(bottom: 10),
                child: Text(
                  _state['pauseUnconfirmed'] == true
                      ? '暂时无法操作客体。请点「继续运行」重新确认状态。'
                      : '暂停仍占用内存。点「继续运行」可接着使用，应用进程结束后未保存的进度会丢失。',
                  style: theme.textTheme.bodySmall?.copyWith(
                    color: theme.colorScheme.onSurfaceVariant,
                    height: 1.5,
                  ),
                ),
              ),
            if (_state['archiveNote'] case final String note
                when note.isNotEmpty)
              Padding(
                padding: const EdgeInsets.only(bottom: 8),
                child: Text(note),
              ),
            if (error != null && error.isNotEmpty)
              DegradedLine(error, error: true, maxLines: 5),
            if (_manualConnection) ..._connectionControls(),
            if (readyToStart)
              Padding(
                padding: const EdgeInsets.only(bottom: 8),
                child: Text(
                  _resolution == 'phone' && phonePixels == null
                      ? '无法获取手机分辨率，请刷新或在参数中选择固定分辨率。'
                      : '本次启动  ${_memoryMiB ~/ 1024} GiB · ${_guestResolutionLabel(_resolution, phonePixels)} · ${_guestGraphics[_graphics]}',
                ),
              ),
            if (_active || readyToStart)
              Wrap(
                spacing: 8,
                runSpacing: 8,
                children: [
                  if (_state['instanceId'] case final String id
                      when id.isNotEmpty &&
                          _active &&
                          _supports(_paused ? 'resume' : 'pause') &&
                          (_paused ||
                              (_status == 'RUNNING' &&
                                  _state['canPause'] != false)))
                    FilledButton.icon(
                      onPressed: _working ? null : _togglePause,
                      icon: Icon(
                        _paused
                            ? Icons.play_arrow_rounded
                            : Icons.pause_rounded,
                      ),
                      label: Text(_paused ? '继续运行' : '暂停虚拟机'),
                    ),
                  if (_active && _supports('stop'))
                    FilledButton.tonalIcon(
                      onPressed: _working || _status == 'STOPPING'
                          ? null
                          : () => _change('stop'),
                      icon: const Icon(Icons.stop_outlined),
                      label: const Text('停止虚拟机'),
                    )
                  else if (!_active && readyToStart)
                    FilledButton.icon(
                      onPressed: canStart
                          ? () => _change('start', {
                              'memoryMiB': _memoryMiB,
                              'resolution': _resolution,
                              if (_graphics != 'auto') 'graphics': _graphics,
                              'instanceId': _state['instanceId'],
                            })
                          : null,
                      icon: const Icon(Icons.play_arrow_outlined),
                      label: const Text('启动虚拟机'),
                    ),
                ],
              ),
            if (_status != null && !_paused && (_manualConnection || _active))
              _tools(theme),
            if (_active && !_paused && _floating)
              const Padding(
                padding: EdgeInsets.symmetric(vertical: 16),
                child: Text('正在小窗中显示，收起小窗后恢复页面预览。'),
              ),
            if (_supports('screenshot') &&
                _active &&
                !_paused &&
                !_floating) ...[
              const SizedBox(height: 12),
              if ((screen != null || _texture.id != null) && screenSize != null)
                _preview(screenSize)
              else
                const Padding(
                  padding: EdgeInsets.symmetric(vertical: 20),
                  child: Center(child: Text('等待 Android 画面')),
                ),
            ],
            if (_supports('select')) _otherInstances(theme),
            if (!_active &&
                _status != null &&
                (_supports('install_runtime') ||
                    _supports('create') ||
                    _supports('download_rom') ||
                    _feature('imageImport')))
              _setupPanel(theme),
            if (_manualConnection)
              Padding(
                padding: const EdgeInsets.only(top: 16),
                child: Text(
                  '实例开关及整机备份、恢复请在 VMOS+ 中操作。',
                  style: theme.textTheme.bodySmall,
                ),
              ),
          ],
        ),
      ),
    );
  }
}
