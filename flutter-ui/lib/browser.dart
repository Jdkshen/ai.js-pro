part of 'main.dart';

class FileBrowser extends StatefulWidget {
  final String root, title;
  final ValueChanged<String>? onRootChanged;
  final bool readOnly, active, privateWorkspace;
  final int revision;
  const FileBrowser(
      {Key? key,
      required this.root,
      required this.title,
      this.onRootChanged,
      this.readOnly = false,
      this.privateWorkspace = false,
      this.active = true,
      required this.revision})
      : super(key: key);
  @override
  State<FileBrowser> createState() => _FileBrowserState();
}

// Restore at layout time so returning to a folder never paints its top first.
class _DirectoryScrollController extends ScrollController {
  _DirectoryScrollController() : super(keepScrollOffset: false);

  double nextOffset = 0;

  @override
  double get initialScrollOffset => nextOffset;

  @override
  void attach(ScrollPosition position) {
    super.attach(position);
    nextOffset = 0;
  }
}

class _FileBrowserState extends State<FileBrowser> with WidgetsBindingObserver {
  late String path;
  List<Map<String, dynamic>>? files;
  // Only unfiltered listings describe the directory itself. A search can
  // include manifests from descendants or omit the current manifest.
  bool currentProject = false;
  bool currentAndroidProject = false;
  String? error;
  String search = '';
  final searchInput = TextEditingController();
  bool searching = false;
  bool createExpanded = false, busy = false;
  bool loading = false;
  bool loadingPaused = false;
  Timer? searchTimer;
  Timer? refreshTimer;
  bool foreground = true, automaticPending = false;
  bool optionsReady = false, reloadWhenActive = true;
  int refreshTicks = 0;
  int request = 0, optionsRevision = 0;
  BrowserOptions options = const BrowserOptions();
  final scroll = _DirectoryScrollController();
  final directoryOffsets = <String, double>{};
  final running = <String>{};
  // 示例库按需下载（task-122）：大示例不在 APK 里，未下载时在目录里显示「下载」行。
  List<Map<String, dynamic>> sampleUnits = const [];
  bool sampleLibraryLoaded = false;
  List<Map<String, dynamic>>? sortedSource;
  BrowserOptions? sortedOptions;
  List<Map<String, dynamic>> sortedFiles = const [];
  final downloading = <String, Map<String, dynamic>>{};
  // 批量选择 / 文件剪贴板（复制、剪切、粘贴）
  bool selecting = false;
  final selected = <String>{};
  String clipboardMode = '';
  final clipboardPaths = <String>[];
  String get profile => widget.readOnly ? 'samples' : 'scripts';

  @override
  void initState() {
    super.initState();
    WidgetsBinding.instance.addObserver(this);
    foreground = WidgetsBinding.instance.lifecycleState == null ||
        WidgetsBinding.instance.lifecycleState == AppLifecycleState.resumed;
    path = widget.root;
    restoreOptions();
    loadClipboard();
    refreshTimer = Timer.periodic(const Duration(seconds: 2), (_) {
      // Recursive searches have a larger bounded scan; poll them less often.
      if (options.recursive &&
          search.trim().isNotEmpty &&
          ++refreshTicks % 3 != 0) return;
      refreshAutomatically();
    });
  }

  @override
  void dispose() {
    searchTimer?.cancel();
    refreshTimer?.cancel();
    WidgetsBinding.instance.removeObserver(this);
    request++;
    scroll.dispose();
    searchInput.dispose();
    super.dispose();
  }

  @override
  void didChangeAppLifecycleState(AppLifecycleState state) {
    foreground = state == AppLifecycleState.resumed;
  }

  Future<void> refreshAutomatically() async {
    if (!mounted ||
        !widget.active ||
        !optionsReady ||
        !foreground ||
        automaticPending ||
        loadingPaused ||
        searchTimer?.isActive == true ||
        loading ||
        busy ||
        ModalRoute.of(context)?.isCurrent == false ||
        (scroll.hasClients && scroll.position.isScrollingNotifier.value))
      return;
    automaticPending = true;
    try {
      await load(automatic: true);
    } finally {
      automaticPending = false;
    }
  }

  @override
  void didUpdateWidget(FileBrowser old) {
    super.didUpdateWidget(old);
    if (old.root != widget.root || old.readOnly != widget.readOnly) {
      searchTimer?.cancel();
      path = widget.root;
      searchInput.clear();
      search = '';
      searching = createExpanded = loadingPaused = false;
      scroll.nextOffset = 0;
      files = null;
      currentProject = currentAndroidProject = false;
      request++;
      loading = false;
      selected.clear();
      selecting = false;
      clipboardPaths.clear();
      clipboardMode = '';
      sampleUnits = const [];
      sampleLibraryLoaded = false;
      error = null;
      directoryOffsets.clear();
      if (old.readOnly != widget.readOnly) {
        options = const BrowserOptions();
        optionsRevision = 0;
        optionsReady = false;
        restoreOptions();
      }
      reloadWhenActive = true;
    } else if (old.revision != widget.revision) {
      reloadWhenActive = true;
    }
    if (widget.active && foreground && optionsReady &&
        (reloadWhenActive || !old.active)) {
      load(automatic: files != null);
    }
  }

  Future<void> restoreOptions() async {
    final requestedProfile = profile;
    try {
      final value =
          await LocalBridge.call('browserPreferences', {'profile': profile});
      if (mounted &&
          requestedProfile == profile &&
          optionsRevision == 0 &&
          value is Map) {
        setState(() => options = BrowserOptions.fromJson(value));
      }
    } catch (_) {
      /* Keep usable defaults if an older bridge has no preferences. */
    } finally {
      if (mounted && requestedProfile == profile) {
        optionsReady = true;
        if (widget.active && foreground) load();
      }
    }
  }

  Future<void> setOptions(BrowserOptions value) async {
    setState(() {
      options = value;
      optionsRevision++;
    });
    if (scroll.hasClients) scroll.jumpTo(0);
    final refresh = load();
    try {
      await LocalBridge.call(
          'browserPreferences', {'profile': profile, 'value': value.toJson()});
    } catch (e) {
      if (mounted) message(context, '目录设置未保存：${BridgeCall.readable(e)}');
    }
    await refresh;
  }

  bool sameDirectorySnapshot(List<Map<String, dynamic>> next) {
    final previous = files;
    if (previous == null || previous.length != next.length) return false;
    // The bridge and the pending sample rows both return scalar metadata.
    for (var index = 0; index < next.length; index++) {
      if (!mapEquals(previous[index], next[index])) return false;
    }
    return true;
  }

  Future<void> load({bool automatic = false}) async {
    reloadWhenActive = false;
    searchTimer?.cancel();
    final token = ++request;
    final requestedPath = path;
    final query = search.trim();
    if (!automatic)
      setState(() {
        loading = true;
        loadingPaused = false;
        error = null;
      });
    try {
      if (options.regex && query.isNotEmpty) {
        try {
          RegExp(query);
        } on FormatException {
          throw StateError('正则表达式无效，请修改搜索内容');
        }
      }
      // 示例页先取「示例库」清单（哪些示例包没下载）；旧桥没有这个方法时保持空，
      // 不影响目录列表本身。自动刷新时沿用已缓存的清单，避免每秒都打一次桥。
      List<dynamic>? library;
      if (widget.readOnly && (!automatic || !sampleLibraryLoaded)) {
        try {
          final value = await LocalBridge.call('sampleLibrary');
          if (value is List) {
            library = value;
            sampleLibraryLoaded = true;
          }
        } catch (_) {
          /* 旧桥没有示例库清单时保持空。 */
        }
        if (!mounted || token != request) return;
      }
      final value = await LocalBridge.call('list', {
        'path': requestedPath,
        'owner': profile,
        'showHidden': options.showHidden,
        'recursive': options.recursive && query.isNotEmpty,
        'query': query,
        'regex': options.regex
      });
      if (!mounted || token != request) return;
      final next = List<Map<String, dynamic>>.from(
          (value as List).map((x) => Map<String, dynamic>.from(x)));
      if (widget.readOnly) applySampleUnits(next, library);
      if (!automatic || error != null || !sameDirectorySnapshot(next)) {
        setState(() {
          files = next;
          if (query.isEmpty) {
            const androidFiles = {
              'AndroidManifest.xml', 'build.gradle', 'build.gradle.kts',
              'settings.gradle', 'settings.gradle.kts',
            };
            currentProject = next.any((file) =>
                file['directory'] != true && file['name'] == 'project.json');
            currentAndroidProject = !widget.readOnly && next.any((file) =>
                file['directory'] != true && androidFiles.contains(file['name']));
          }
          error = null;
        });
      }
      if (!automatic) loadClipboard();
    } catch (e) {
      if (!automatic && mounted && token == request) {
        setState(() =>
            error = BridgeCall.readable(e));
      }
    } finally {
      if (!automatic && mounted && token == request)
        setState(() => loading = false);
    }
  }

  void cancelLoad() {
    searchTimer?.cancel();
    request++;
    setState(() {
      loading = false;
      loadingPaused = true;
    });
  }

  void changeSearch(String value) {
    searchTimer?.cancel();
    request++;
    setState(() {
      search = value;
      loading = true;
      error = null;
    });
    searchTimer = Timer(const Duration(milliseconds: 250), () {
      if (mounted) load();
    });
  }

  void navigate(String destination) {
    if (destination == path) return;
    searchTimer?.cancel();
    if (search.trim().isEmpty && scroll.hasClients) {
      directoryOffsets[path] = scroll.position.pixels;
    }
    FocusScope.of(context).unfocus();
    searchInput.clear();
    setState(() {
      path = destination;
      search = '';
      searching = false;
      files = null;
      currentProject = currentAndroidProject = false;
      error = null;
      createExpanded = false;
      final saved = directoryOffsets[destination] ?? 0.0;
      scroll.nextOffset = saved > 0 ? saved : 0;
    });
    load();
  }

  void parent() {
    if (path != widget.root) navigate(File(path).parent.path);
  }

  bool dismissTransient() {
    if (createExpanded) {
      setState(() => createExpanded = false);
      return true;
    }
    if (searching) {
      FocusScope.of(context).unfocus();
      searchInput.clear();
      setState(() {
        searching = false;
        search = '';
      });
      load();
      return true;
    }
    return false;
  }

  Future<void> open(Map<String, dynamic> file) async {
    if (file['pendingSample'] == true) {
      // 未下载的示例包：点一下就是下载（完成后自动刷新成普通示例目录）。
      await downloadSample(file);
      return;
    }
    if (file['directory'] == true) {
      navigate(file['path']);
      return;
    }
    // A script row opens source just like the pencil. Only recordings and
    // sample layout previews need the runner as their default action.
    final extension = fileExtension(file);
    if (extension == 'auto' || (widget.readOnly && extension == 'xml')) {
      await run(file);
      return;
    }
    if (previewableImage(file)) {
      await openImage(file);
      return;
    }
    if (editable(file) && ((file['size'] as num?) ?? 0) >= 1024 * 1024) {
      await openFilePreview(file);
      return;
    }
    if (previewableMarkdown(file)) {
      await openMarkdown(file);
      return;
    }
    if (!editable(file)) {
      await mutation(() =>
          LocalBridge.call('openWith', {'path': file['path']}).then((_) {}));
      return;
    }
    await openNativeEditor(file);
  }

  Future<void> openFilePreview(Map<String, dynamic> file) async {
    final edit = await Navigator.of(context).push<bool>(
      MaterialPageRoute(builder: (_) => FilePreviewPage(
        path: file['path'] as String,
        allowEdit: !widget.readOnly && editable(file),
      )),
    );
    if (mounted && edit == true) await openNativeEditor(file);
  }

  Future<void> openImage(Map<String, dynamic> file) async {
    try {
      await LocalBridge.call('previewImage', {'path': file['path']});
    } catch (error) {
      if (mounted) message(context, '无法预览图片：${BridgeCall.readable(error)}');
    }
  }

  Future<void> openMarkdown(Map<String, dynamic> file) async {
    try {
      await LocalBridge.call('previewMarkdown', {'path': file['path']});
    } catch (error) {
      if (mounted) {
        message(context, '无法预览 Markdown：${BridgeCall.readable(error)}');
      }
    }
  }

  /// Workspace files open for editing. Bundled samples open in source view.
  Future<void> openNativeEditor(Map<String, dynamic> file) async {
    final full = file['path'] as String;
    try {
      final opened = await NativeEditorGate.open(full, sample: widget.readOnly);
      if (mounted && !opened) {
        message(context, '文件不存在：$full');
        await load();
      }
    } catch (e) {
      if (mounted) message(context, BridgeCall.readable(e));
    }
  }

  Future<void> run(Map<String, dynamic> file, {bool hosted = false}) async {
    final full = file['path'] as String;
    if (running.contains(full) || (hosted && !hostable(file))) return;
    setState(() => running.add(full));
    try {
      if (hosted) {
        final accepted = await LocalBridge.call('hostedRun', {'path': full});
        if (mounted && accepted != true) message(context, '未能提交托管运行');
      } else {
        await LocalBridge.call(
            file['project'] == true ? 'runProject' : 'run', {'path': full});
      }
    } catch (e) {
      if (mounted) message(context, BridgeCall.readable(e));
    } finally {
      if (mounted) setState(() => running.remove(full));
    }
  }

  /// 示例下载**已废弃**（task-129：大示例不再从网络下载，sampleLibrary 恒返回空清单、界面不出下载行）。
  ///
  /// 原生侧本来就没有 sampleDownload 这个方法，原来的调用是**死调用**
  /// （F1 契约核对 --strict 会 FAIL：Dart 调了、原生没 case）。
  /// 这里改成明确提示、不再发起不存在的桥调用；进度条/按钮沿用现状（列表为空时根本不渲染，布局不变）。
  Future<void> downloadSample(Map<String, dynamic> file) async {
    if (!mounted) return;
    message(context, '示例下载已禁用：示例库改为内置示例，请直接打开运行');
  }

  Future<void> pollDownload(String id) async {
    try {
      final value = await LocalBridge.call('sampleLibrary');
      if (!mounted || value is! List) return;
      for (final raw in value) {
        if (raw is! Map || raw['id']?.toString() != id) continue;
        if (raw['downloading'] != true) return;
        setState(() => downloading[id] = Map<String, dynamic>.from(raw));
        return;
      }
    } catch (_) {
      /* 下载中查询进度失败不影响下载本身。 */
    }
  }

  Map<String, dynamic>? downloadProgressFor(Map<String, dynamic> file) {
    final id = file['sampleId']?.toString() ?? '';
    return id.isEmpty ? null : downloading[id];
  }

  double? downloadFraction(Map<String, dynamic> file) {
    final progress = downloadProgressFor(file);
    if (progress == null) return null;
    final total = (progress['total'] as num?)?.toDouble() ?? 0;
    final received = (progress['received'] as num?)?.toDouble() ?? 0;
    if (total <= 0) return null;
    return (received / total).clamp(0.0, 1.0).toDouble();
  }

  String pendingSampleText(Map<String, dynamic> file) {
    final progress = downloadProgressFor(file);
    final total = (file['size'] as num?)?.toDouble() ?? 0;
    if (progress != null) {
      final phase = progress['phase']?.toString() ?? '';
      if (phase == 'extracting') return '示例包 · 正在解压…';
      final received = (progress['received'] as num?)?.toDouble() ?? 0;
      final bytes = (progress['total'] as num?)?.toDouble() ?? total;
      final percent = bytes > 0 ? (received / bytes * 100).clamp(0, 100) : 0;
      final text = '示例包 · 下载中 ${percent.toStringAsFixed(0)}%';
      return bytes > 0
          ? '$text（${formatSize(received)} / ${formatSize(bytes)}）'
          : text;
    }
    final description = file['sampleDescription']?.toString() ?? '';
    final size = total > 0 ? '（${formatSize(total)}）' : '';
    return description.isEmpty
        ? '示例包 · 未下载$size'
        : '示例包 · 未下载$size  $description';
  }

  Widget pendingSampleAction(Map<String, dynamic> file) {
    final progress = downloadProgressFor(file);
    if (progress != null) {
      final fraction = downloadFraction(file);
      return SizedBox(
          width: 56,
          height: 48,
          child: Center(
              child: fraction == null
                  ? const SizedBox(
                      width: 20,
                      height: 20,
                      child: CircularProgressIndicator(strokeWidth: 2))
                  : Text('${(fraction * 100).toStringAsFixed(0)}%',
                      style: const TextStyle(fontSize: 12))));
    }
    return ActionIcon(
        tooltip: '下载示例：${file['name']}',
        height: 48,
        icon: const Icon(Icons.file_download_outlined, size: 26),
        onPressed: () => downloadSample(file));
  }

  /// 是否是「按需下载」示例包里的文件（这类示例没有内置版本，不显示重置入口）。
  bool isDownloadedSamplePath(String full) {
    if (full.isEmpty) return false;
    for (final unit in sampleUnits) {
      if (unit['downloaded'] != true) continue;
      final target = unit['path']?.toString() ?? '';
      if (target.isNotEmpty && (full == target || full.startsWith('$target/'))) {
        return true;
      }
    }
    return false;
  }

  /// 把「未下载的示例包」作为虚拟行合进当前目录。
  void applySampleUnits(List<Map<String, dynamic>> items, List<dynamic>? library) {
    if (library != null) {
      final units = <Map<String, dynamic>>[];
      for (final raw in library) {
        if (raw is! Map) continue;
        final unit = Map<String, dynamic>.from(raw);
        if ((unit['id']?.toString() ?? '').isNotEmpty &&
            (unit['path']?.toString() ?? '').isNotEmpty) {
          units.add(unit);
        }
      }
      sampleUnits = units;
    }
    if (search.trim().isNotEmpty || sampleUnits.isEmpty) return;
    final existingCount = items.length;
    final names = items.map((item) => item['name']?.toString() ?? '').toSet();
    for (final unit in sampleUnits) {
      if (unit['downloaded'] == true) continue;
      final target = unit['path']?.toString() ?? '';
      if (target.isEmpty) continue;
      if (File(target).parent.path != path) continue;
      final name = unit['name']?.toString() ?? '';
      if (name.isEmpty || names.contains(name)) continue;
      names.add(name);
      items.add({
        'name': name,
        'path': target,
        'relativePath': name,
        'directory': true,
        'project': false,
        'size': unit['bytes'] ?? 0,
        'modified': 0,
        'pendingSample': true,
        'sampleId': unit['id']?.toString() ?? '',
        'sampleTitle': unit['title']?.toString() ?? name,
        'sampleDescription': unit['description']?.toString() ?? '',
      });
    }
    if (items.length == existingCount) return;
    items.sort((a, b) {
      final aDirectory = a['directory'] == true;
      final bDirectory = b['directory'] == true;
      if (aDirectory != bDirectory) return aDirectory ? -1 : 1;
      return (a['name']?.toString() ?? '')
          .toLowerCase()
          .compareTo((b['name']?.toString() ?? '').toLowerCase());
    });
  }

  Future<void> runOnDisplay(Map<String, dynamic> file) async {
    final full = file['path'] as String;
    if (!hostable(file) || running.contains(full)) return;
    final root = widget.root;
    final owner = profile;
    setState(() => running.add(full));
    try {
      final slot = await _confirmDisplayScript(context, browserFileName(file));
      if (!mounted || slot == null || widget.root != root || profile != owner) return;
      Future<Map> request(String op, Map<String, dynamic> args) =>
          _browserDisplayRequest(op, {
            'slot': slot,
            if (op == 'start') ..._VdSize.startArgs(slot),
            ...args,
          });
      final state = await request('status', const {});
      if (!mounted || widget.root != root || profile != owner) return;
      await _runDisplayScript(context, full, _scriptDisplayId(state), request: request);
    } catch (error) {
      if (mounted) message(context, BridgeCall.readable(error));
    } finally {
      if (mounted) setState(() => running.remove(full));
    }
  }

  /// Shows the floating controller for this script; the
  /// script starts only when the bar's ▶ is pressed.
  Future<void> floatRun(Map<String, dynamic> file) async {
    final full = file['path'] as String;
    if (running.contains(full)) return;
    setState(() => running.add(full));
    try {
      final reply = await LocalBridge.call('floatRun', {'path': full});
      if (mounted && reply is Map && reply['needsPermission'] == true) {
        message(context, '允许悬浮窗权限后返回，控制条会自动打开');
      }
    } catch (e) {
      if (mounted) message(context, BridgeCall.readable(e));
    } finally {
      if (mounted) setState(() => running.remove(full));
    }
  }

  Future<void> mutation(Future<void> Function() action) async {
    if (busy) return;
    setState(() {
      busy = true;
      createExpanded = false;
    });
    try {
      await action();
    } catch (e) {
      if (mounted)
        message(context, BridgeCall.readable(e));
    } finally {
      if (mounted) setState(() => busy = false);
    }
  }

  Future<void> loadClipboard() async {
    try {
      final value = await LocalBridge.call('fileClipboard');
      if (!mounted || value is! Map) return;
      final paths = ((value['paths'] as List?) ?? const [])
          .map((item) => '$item')
          .where((item) => item.isNotEmpty)
          .toList();
      final mode = value['mode']?.toString() ?? '';
      if (mode == clipboardMode &&
          paths.length == clipboardPaths.length &&
          paths.asMap().entries.every(
              (entry) => clipboardPaths[entry.key] == entry.value)) {
        return;
      }
      setState(() {
        clipboardMode = mode;
        clipboardPaths
          ..clear()
          ..addAll(paths);
      });
    } catch (_) {
      /* 旧桥还没有剪贴板时保持空剪贴板。 */
    }
  }

  void startSelection(Map<String, dynamic> file) {
    final full = file['path']?.toString() ?? '';
    if (full.isEmpty) return;
    setState(() {
      selecting = true;
      selected
        ..clear()
        ..add(full);
    });
  }

  void toggleSelection(Map<String, dynamic> file) {
    final full = file['path']?.toString() ?? '';
    if (full.isEmpty) return;
    setState(() {
      selecting = true;
      if (!selected.add(full)) selected.remove(full);
      if (selected.isEmpty) selecting = false;
    });
  }

  void selectAllVisible() {
    setState(() {
      selecting = true;
      selected
        ..clear()
        ..addAll(sortedFiles
            .map((file) => file['path']?.toString() ?? '')
            .where((full) => full.isNotEmpty));
    });
  }

  void clearSelection() {
    setState(() {
      selecting = false;
      selected.clear();
    });
  }

  Future<void> copySelection({required bool move}) async {
    final paths = selected.toList();
    if (paths.isEmpty) return;
    await mutation(() async {
      final value = await LocalBridge.call(
          'fileClipboard', {'mode': move ? 'move' : 'copy', 'paths': paths});
      if (!mounted) return;
      final count = value is Map && value['count'] is int
          ? value['count'] as int
          : paths.length;
      setState(() {
        clipboardMode = move ? 'move' : 'copy';
        clipboardPaths
          ..clear()
          ..addAll(paths);
        selecting = false;
        selected.clear();
      });
      message(context, '${move ? '已剪切' : '已复制'} $count 项，进入目标文件夹后点“粘贴”');
    });
  }

  Future<void> copyOne(Map<String, dynamic> file, {required bool move}) async {
    final full = file['path']?.toString() ?? '';
    if (full.isEmpty) return;
    await mutation(() async {
      await LocalBridge.call('fileClipboard', {
        'mode': move ? 'move' : 'copy',
        'paths': [full]
      });
      if (!mounted) return;
      setState(() {
        clipboardMode = move ? 'move' : 'copy';
        clipboardPaths
          ..clear()
          ..add(full);
      });
      message(context, '${move ? '已剪切' : '已复制'} 1 项，进入目标文件夹后点“粘贴”');
    });
  }

  Future<void> pasteInto(String target) async {
    if (widget.readOnly) return;
    await mutation(() async {
      final value = await LocalBridge.call('pastePaths', {'path': target});
      if (!mounted) return;
      final pasted = value is Map && value['pasted'] is List
          ? (value['pasted'] as List).length
          : 0;
      final errors = value is Map && value['errors'] is List
          ? (value['errors'] as List)
          : const [];
      if (value is Map && value['cleared'] == true) {
        setState(() {
          clipboardMode = '';
          clipboardPaths.clear();
        });
      }
      await load();
      if (!mounted) return;
      message(
          context,
          errors.isEmpty
              ? '已粘贴 $pasted 项到当前目录'
              : '已粘贴 $pasted 项，${errors.length} 项失败：${errors.first}');
    });
  }

  Future<void> deleteSelected() async {
    final paths = selected.toList();
    if (paths.isEmpty) return;
    var decided = false;
    final confirmed = await showDialog<bool>(
        context: context,
        builder: (dialog) => AlertDialog(
                title: Text('移入回收站 ${paths.length} 项？'),
                content: const Text('这些文件和文件夹会移入本地回收站，可在设置中恢复。'),
                actions: [
                  TextButton(
                      onPressed: () {
                        if (decided) return;
                        decided = true;
                        Navigator.pop(dialog, false);
                      },
                      child: const Text('取消')),
                  TextButton(
                      onPressed: () {
                        if (decided) return;
                        decided = true;
                        Navigator.pop(dialog, true);
                      },
                      child: const Text('移入回收站'))
                ]));
    if (!mounted || confirmed != true) return;
    await mutation(() async {
      final value = await LocalBridge.call('deletePaths', {'paths': paths});
      if (!mounted) return;
      final deleted = value is Map && value['deleted'] is List
          ? (value['deleted'] as List).length
          : 0;
      final errors = value is Map && value['errors'] is List
          ? (value['errors'] as List)
          : const [];
      setState(() {
        selecting = false;
        selected.clear();
      });
      await load();
      if (!mounted) return;
      message(
          context,
          errors.isEmpty
              ? '已将 $deleted 项移入回收站'
              : '已移入 $deleted 项，${errors.length} 项失败：${errors.first}');
    });
  }

  Future<String?> nameDialog(String title,
          {String initial = '',
          String? original,
          String confirm = '创建'}) =>
      showDialog<String>(
          context: context,
          builder: (_) => _WorkspaceNameDialog(
              title: title,
              initialName: initial,
              original: original,
              existing:
                  (files ?? []).map((file) => file['name'].toString()).toList(),
              confirm: confirm));

  Future<void> create(String kind) => mutation(() async {
        if (kind == 'import') {
          final value =
              await LocalBridge.call('importWorkspace', {'path': path});
          if (!mounted) return;
          if (value is Map && value['cancelled'] == true) return;
          await load();
          if (mounted) message(context, '文件已导入当前目录');
          return;
        }
        final directory = path;
        final folder = kind == 'folder';
        final project = kind == 'project';
        var engine = 'rhino';
        var engineLocked = false;
        if (kind == 'file') {
          final value =
              await LocalBridge.call('workspaceContext', {'path': directory});
          if (value is! Map ||
              !['node', 'rhino'].contains(value['engine']) ||
              value['locked'] is! bool) {
            throw StateError('无法确认当前项目的脚本引擎');
          }
          engine = value['engine'] as String;
          engineLocked = value['locked'] as bool;
          if (!mounted || directory != path) return;
        }
        final String? name;
        if (folder) {
          name = await nameDialog('新建文件夹', initial: '新文件夹');
        } else {
          final existing = (files ?? []).where((file) {
            final fullPath = file['path'];
            return fullPath is String && File(fullPath).parent.path == directory;
          }).map((file) => file['name'].toString()).toList();
          final value = await showDialog<_WorkspaceCreation>(
              context: context,
              builder: (_) => _WorkspaceCreateDialog(
                  project: project,
                  directory: directory,
                  existing: existing,
                  initialEngine: engine,
                  engineLocked: engineLocked));
          name = value?.name;
          if (value != null) engine = value.engine;
        }
        if (!mounted || name == null) return;
        if (directory != path) {
          message(context, '当前目录已切换，请重新打开新建窗口');
          return;
        }
        final result = await LocalBridge.call(
            folder ? 'createFolder' : project ? 'createProject' : 'createFile',
            {
              'path': directory,
              'name': name,
              if (!folder) 'engine': engine
            });
        if (!mounted) return;
        await load();
        if (!mounted) return;
        if (folder) {
          message(context, '文件夹已创建');
          return;
        }
        final full = result is Map ? result['path'] as String : '$directory/$name';
        await openNativeEditor({'path': full});
        if (mounted) await load();
      });

  Future<void> rename(Map<String, dynamic> file) => mutation(() async {
        final value = await nameDialog('重命名',
            initial: file['name'], original: file['name'], confirm: '保存名称');
        if (!mounted || value == null || value == file['name']) return;
        await LocalBridge.call(
            'rename', {'path': file['path'], 'name': value});
        if (mounted) {
          await load();
          if (mounted) message(context, '名称已更新');
        }
      });

  Future<void> delete(Map<String, dynamic> file) => mutation(() async {
        var decided = false;
        final confirmed = await showDialog<bool>(
            context: context,
            builder: (dialog) => AlertDialog(
                    title: Text('删除“${file['name']}”？'),
                    content: Text(file['directory'] == true
                        ? '将此文件夹及其内容移入本地回收站，可在设置中恢复。'
                        : '将此文件移入本地回收站，可在设置中恢复。'),
                    actions: [
                      TextButton(
                          onPressed: () {
                            if (decided) return;
                            decided = true;
                            Navigator.pop(dialog, false);
                          },
                          child: const Text('取消')),
                      TextButton(
                          onPressed: () {
                            if (decided) return;
                            decided = true;
                            Navigator.pop(dialog, true);
                          },
                          child: const Text('移入回收站'))
                    ]));
        if (!mounted || confirmed != true) return;
        await LocalBridge.call('delete', {'path': file['path']});
        if (mounted) {
          await load();
          if (mounted) message(context, '已移入本地回收站');
        }
      });

  Future<void> workspace(Map<String, dynamic> file) async {
    await openNativeEditor(file);
    if (mounted) await load();
  }

  /// 打开工程编译页（ProjectPage）。
  Future<void> openProjectPage(String path) async {
    if (!mounted) return;
    await Navigator.of(context)
        .push(MaterialPageRoute<void>(builder: (_) => ProjectPage(path: path)));
    if (mounted) await load();
  }

  /// 单文件/示例文件：先让桥把它整理成一个临时项目，再打开编译页。
  Future<void> openPreparedProject(Map<String, dynamic> file) =>
      mutation(() async {
        final value =
            await LocalBridge.call('prepareSingleFile', {'path': file['path']});
        if (value is! Map || value['path'] is! String) {
          throw StateError('无法准备脚本工程');
        }
        if (!mounted) return;
        await openProjectPage(value['path'] as String);
      });

  /// 在项目工作区打开编译页面。
  Future<void> projectSettings(String directory) async {
    if (busy) return;
    await openProjectPage(directory);
  }

  /// 设置任务 hands the script to the original task editor, which owns both the
  /// timed and the intent task forms. It saves through the same TimedTaskManager
  /// table the 任务管理 page polls, so a saved task appears there by itself.
  Future<void> timedTask(Map<String, dynamic> file) => mutation(() async {
        await LocalBridge.call('timedTask', {'path': file['path']});
        if (mounted) message(context, '已打开任务设置，保存后可在任务管理看到这个任务');
      });

  /// 单文件打包：桥把它整理成临时项目后，打开玻璃打包页。
  Future<void> singleFileBuild(Map<String, dynamic> file) =>
      openPreparedProject(file);

  Future<void> resetSample(Map<String, dynamic> file) => mutation(() async {
        final confirmed = await showDialog<bool>(
            context: context,
            builder: (dialog) => AlertDialog(
                    title: Text('重置“${file['name']}”？'),
                    content: const Text('同名内置文件将恢复为安装包版本。自己添加的文件会保留。'),
                    actions: [
                      TextButton(
                          onPressed: () => Navigator.pop(dialog, false),
                          child: const Text('取消')),
                      TextButton(
                          onPressed: () => Navigator.pop(dialog, true),
                          child: const Text('重置'))
                    ]));
        if (!mounted || confirmed != true) return;
        await LocalBridge.call('resetSample', {'path': file['path']});
        if (!mounted) return;
        await load();
        if (mounted) message(context, '已恢复原始示例');
      });

  /// 示例页：打包单个示例（先落盘成临时项目，再打开玻璃打包页）。
  Future<void> sampleBuild(Map<String, dynamic> file) =>
      openPreparedProject(file);

  /// 示例页：带 project.json 的目录按项目模式打包（复制成临时项目后打开玻璃打包页）。
  Future<void> sampleBuildProject(Map<String, dynamic> file) =>
      openPreparedProject(file);

  /// 示例页：导入到我的脚本（文件按原生 importForEdit 复制伴生文件，不覆盖已有）。
  Future<void> sampleImport(Map<String, dynamic> file) => mutation(() async {
        final result = await LocalBridge.call(
            'sampleAction', {'action': 'import', 'path': file['path']});
        if (!mounted) return;
        final imported = result is Map ? result['path'] : null;
        message(context, imported == null ? '示例已导入脚本目录' : '已导入：$imported');
      });

  /// 示例页：把所有内置示例恢复成安装包里的版本（只动 files/sample）。
  Future<void> sampleResetAll() async {
    final confirmed = await showDialog<bool>(
        context: context,
        builder: (dialog) => AlertDialog(
                title: const Text('重置所有示例？'),
                content: const Text('所有同名内置文件将恢复为安装包版本。自己添加的文件和「我的脚本」会保留。'),
                actions: [
                  TextButton(
                      onPressed: () => Navigator.pop(dialog, false),
                      child: const Text('取消')),
                  TextButton(
                      onPressed: () => Navigator.pop(dialog, true),
                      child: const Text('重置'))
                ]));
    if (!mounted || confirmed != true) return;
    await mutation(() async {
      await LocalBridge.call('sampleAction', {'action': 'resetAll'});
      if (!mounted) return;
      await load();
      if (mounted) message(context, '所有示例已恢复为内置版本');
    });
  }

  void details(Map<String, dynamic> file) {
    final date = modifiedDate(file['modified']);
    showDialog<void>(
        context: context,
        builder: (_) => AlertDialog(
                title: Text(file['name']),
                content: SingleChildScrollView(
                    child: SelectableText(
                        '类型：${fileType(file)}\n${file['directory'] == true ? '' : '大小：${formatSize(file['size'])}\n'}${date.isEmpty ? '' : '修改时间：$date\n'}路径：${file['path']}')),
                actions: [
                  TextButton(
                      onPressed: () => Navigator.pop(context),
                      child: const Text('关闭'))
                ]));
  }

  Future<void> itemMenu(Map<String, dynamic> file) async {
    if (busy) return;
    if (file['pendingSample'] == true) {
      if (downloadProgressFor(file) != null) return;
      final confirmed = await showDialog<bool>(
          context: context,
          builder: (dialog) => AlertDialog(
                  title: Text(file['sampleTitle']?.toString() ?? file['name']),
                  content: Column(
                      mainAxisSize: MainAxisSize.min,
                      crossAxisAlignment: CrossAxisAlignment.start,
                      children: [
                        if ((file['sampleDescription']?.toString() ?? '').isNotEmpty)
                          Text(file['sampleDescription'].toString()),
                        if ((file['sampleDescription']?.toString() ?? '').isNotEmpty)
                          const SizedBox(height: 8),
                        const Text('这个示例体积较大，安装包里没有内置；下载到本地示例目录后即可直接运行。')
                      ]),
                  actions: [
                    TextButton(
                        onPressed: () => Navigator.pop(dialog, false),
                        child: const Text('取消')),
                    TextButton(
                        onPressed: () => Navigator.pop(dialog, true),
                        child: const Text('下载'))
                  ]));
      if (!mounted || confirmed != true) return;
      await downloadSample(file);
      return;
    }
    if (createExpanded) setState(() => createExpanded = false);
    final action = await showModalBottomSheet<String>(
      context: context,
      isScrollControlled: true,
      useSafeArea: true,
      constraints: BoxConstraints(
        maxWidth: 480,
        maxHeight: MediaQuery.sizeOf(context).height * .76,
      ),
      backgroundColor: Colors.transparent,
      shape: const RoundedRectangleBorder(),
      builder: (sheet) {
        final theme = Theme.of(sheet);
        return SafeArea(
          top: false,
          minimum: const EdgeInsets.fromLTRB(12, 0, 12, 8),
          child: Material(
            color: GlassStyle.panelColor(theme.brightness == Brightness.dark),
            shape: GlassStyle.shape(theme.brightness == Brightness.dark),
            clipBehavior: Clip.antiAlias,
            child: ListTileTheme(
              data: ListTileThemeData(
                dense: true,
                minTileHeight: 48,
                minVerticalPadding: 6,
                minLeadingWidth: 24,
                horizontalTitleGap: 12,
                contentPadding: const EdgeInsets.symmetric(horizontal: 12),
                titleTextStyle: theme.textTheme.bodyLarge,
              ),
              child: SingleChildScrollView(
                child: Column(
                  mainAxisSize: MainAxisSize.min,
                  crossAxisAlignment: CrossAxisAlignment.stretch,
                  children: [
                    Semantics(
                      header: true,
                      child: Padding(
                        padding: const EdgeInsets.fromLTRB(14, 16, 14, 12),
                        child: Row(
                          children: [
                            WorkspaceFileIcon(file: file, size: 40),
                            const SizedBox(width: 12),
                            Expanded(
                              child: Column(
                                crossAxisAlignment: CrossAxisAlignment.start,
                                children: [
                                  Text(
                                    browserFileName(file),
                                    maxLines: 2,
                                    overflow: TextOverflow.ellipsis,
                                    style: theme.textTheme.titleMedium,
                                  ),
                                  const SizedBox(height: 2),
                                  Text(
                                    fileType(file),
                                    style: theme.textTheme.bodySmall?.copyWith(
                                      color: theme.colorScheme.onSurfaceVariant,
                                    ),
                                  ),
                                ],
                              ),
                            ),
                          ],
                        ),
                      ),
                    ),
                    if (file['directory'] != true)
                      ListTile(
                        leading: const Icon(Icons.find_in_page_outlined),
                        title: const Text('分页预览'),
                        onTap: () => Navigator.pop(sheet, 'previewPage'),
                      ),
                    if (previewableImage(file))
                      ListTile(
                        leading: const Icon(Icons.image_outlined),
                        title: const Text('预览图片'),
                        onTap: () => Navigator.pop(sheet, 'previewImage'),
                      ),
                    if (previewableMarkdown(file))
                      ListTile(
                        leading: const Icon(Icons.article_outlined),
                        title: const Text('预览 Markdown'),
                        onTap: () => Navigator.pop(sheet, 'previewMarkdown'),
                      ),
                    if (file['directory'] == true || editable(file))
                      ListTile(
                        leading: const Icon(Icons.open_in_new_rounded),
                        title: Text(
                          file['directory'] == true
                              ? '打开文件夹'
                              : widget.readOnly
                              ? '查看示例'
                              : '编辑文件',
                        ),
                        onTap: () => Navigator.pop(sheet, 'open'),
                      ),
                    if (runnable(file) || file['project'] == true)
                      ListTile(
                        leading: const Icon(Icons.play_arrow_rounded),
                        title: Text(
                          file['project'] == true
                              ? '运行项目'
                              : widget.readOnly
                              ? '运行示例'
                              : '运行脚本',
                        ),
                        onTap: () => Navigator.pop(sheet, 'run'),
                      ),
                    if (hostable(file))
                      ListTile(
                        leading: const Icon(Icons.web_asset_rounded),
                        title: const Text('托管运行'),
                        subtitle: const Text('在小窗中运行界面脚本，也可长按运行键'),
                        enabled: !running.contains(file['path']),
                        onTap: () => Navigator.pop(sheet, 'hostedRun'),
                      ),
                    if (hostable(file))
                      ListTile(
                        leading: const Icon(Icons.monitor_outlined),
                        title: const Text('在虚拟屏运行'),
                        enabled: !running.contains(file['path']),
                        onTap: () => Navigator.pop(sheet, 'displayRun'),
                      ),
                    if (floatable(file))
                      ListTile(
                        leading: const Icon(
                          Icons.picture_in_picture_alt_outlined,
                        ),
                        title: const Text('悬浮运行'),
                        subtitle: const Text('打开控制条，再点击运行'),
                        onTap: () => Navigator.pop(sheet, 'floatRun'),
                      ),
                    if ((file['directory'] == true || editable(file)) &&
                        !widget.readOnly)
                      ListTile(
                        leading: const Icon(Icons.code_rounded),
                        title: const Text('打开工作区'),
                        onTap: () => Navigator.pop(sheet, 'workspace'),
                      ),
                    if (!widget.readOnly && file['directory'] == true)
                      ListTile(
                        leading: const Icon(Icons.terminal_rounded),
                        title: const Text('终端'),
                        onTap: () => Navigator.pop(sheet, 'terminal'),
                      ),
                    if (!widget.readOnly &&
                        (file['project'] == true || file['directory'] == true))
                      ListTile(
                        leading: const Icon(Icons.android_rounded),
                        title: Text(
                          file['project'] == true ? '项目配置与编译' : '编译此文件夹',
                        ),
                        onTap: () => Navigator.pop(sheet, 'project'),
                      ),
                    if (!widget.readOnly && (file['directory'] == true ||
                        const {'html', 'htm'}.contains(fileExtension(file))))
                      ListTile(
                        leading: const Icon(Icons.web_outlined),
                        title: const Text('网页打包与构建记录'),
                        onTap: () => Navigator.pop(sheet, 'webBuild'),
                      ),
                    // R3-1：项目组 / 文件组 分隔
                    const Divider(height: 1, indent: 12, endIndent: 12),
                    if (!widget.readOnly) ...[
                      ListTile(
                        leading: const Icon(Icons.copy_rounded),
                        title: const Text('复制'),
                        onTap: () => Navigator.pop(sheet, 'copy'),
                      ),
                      ListTile(
                        leading: const Icon(Icons.content_cut_rounded),
                        title: const Text('剪切'),
                        onTap: () => Navigator.pop(sheet, 'cut'),
                      ),
                      if (file['directory'] == true &&
                          clipboardPaths.isNotEmpty)
                        ListTile(
                          leading: const Icon(Icons.content_paste_rounded),
                          title: const Text('粘贴到此处'),
                          onTap: () => Navigator.pop(sheet, 'pasteHere'),
                        ),
                      ListTile(
                        leading: const Icon(
                          Icons.drive_file_rename_outline_rounded,
                        ),
                        title: const Text('重命名'),
                        onTap: () => Navigator.pop(sheet, 'rename'),
                      ),
                    ],
                    if (!widget.readOnly)
                      ListTile(
                        leading: const Icon(Icons.share_outlined),
                        title: Text(
                          file['directory'] == true ? '压缩并发送文件夹' : '发送文件',
                        ),
                        onTap: () => Navigator.pop(sheet, 'share'),
                      ),
                    if (file['directory'] != true) ...[
                      if (packable(file) && !widget.readOnly)
                        ListTile(
                          leading: const Icon(Icons.add_to_home_screen_rounded),
                          title: const Text('快捷方式'),
                          onTap: () => Navigator.pop(sheet, 'shortcut'),
                        ),
                      ListTile(
                        leading: const Icon(Icons.open_in_browser_rounded),
                        title: const Text('其他应用打开'),
                        onTap: () => Navigator.pop(sheet, 'openWith'),
                      ),
                    ],
                    if (packable(file) && !widget.readOnly) ...[
                      ListTile(
                        leading: const Icon(Icons.schedule_rounded),
                        title: const Text('设置任务'),
                        onTap: () => Navigator.pop(sheet, 'timedTask'),
                      ),
                      ListTile(
                        leading: const Icon(Icons.android_rounded),
                        title: const Text('编译单文件'),
                        onTap: () => Navigator.pop(sheet, 'singleFileBuild'),
                      ),
                    ],
                    if (widget.readOnly) ...[
                      if (packable(file))
                        ListTile(
                          leading: const Icon(Icons.android_rounded),
                          title: const Text('编译 APK'),
                          onTap: () => Navigator.pop(sheet, 'sampleBuild'),
                        ),
                      if (file['directory'] != true)
                        ListTile(
                          leading: const Icon(Icons.save_alt_rounded),
                          title: const Text('导入到我的脚本'),
                          onTap: () => Navigator.pop(sheet, 'sampleImport'),
                        ),
                      if (file['directory'] == true && file['project'] == true)
                        ListTile(
                          leading: const Icon(Icons.android_rounded),
                          title: const Text('编译项目'),
                          onTap: () =>
                              Navigator.pop(sheet, 'sampleBuildProject'),
                        ),
                      if (!isDownloadedSamplePath(
                        file['path']?.toString() ?? '',
                      ))
                        ListTile(
                          leading: const Icon(Icons.restore_rounded),
                          title: const Text('重置示例'),
                          onTap: () => Navigator.pop(sheet, 'resetSample'),
                        ),
                      if (file['directory'] == true)
                        ListTile(
                          leading: const Icon(Icons.settings_backup_restore),
                          title: const Text('重置所有示例'),
                          onTap: () => Navigator.pop(sheet, 'sampleResetAll'),
                        ),
                    ],
                    // R3-1：详情组分隔
                    const Divider(height: 1, indent: 12, endIndent: 12),
                    if (!widget.readOnly) ...[
                      ListTile(
                        leading: const Icon(Icons.link_rounded),
                        title: const Text('复制路径'),
                        onTap: () => Navigator.pop(sheet, 'path'),
                      ),
                      ListTile(
                        leading: const Icon(Icons.info_outline_rounded),
                        title: const Text('文件详情'),
                        onTap: () => Navigator.pop(sheet, 'details'),
                      ),
                    ],
                    // R3-1：危险操作单独一组、放最后、危险色（二次确认在动作处理里）
                    if (!widget.readOnly) ...[
                      const Divider(height: 1, indent: 12, endIndent: 12),
                      ListTile(
                        leading: Icon(
                          Icons.delete_outline_rounded,
                          color: Theme.of(context).colorScheme.error,
                        ),
                        title: Text(
                          '删除',
                          style: TextStyle(
                            color: Theme.of(context).colorScheme.error,
                          ),
                        ),
                        onTap: () => Navigator.pop(sheet, 'delete'),
                      ),
                    ],
                  ],
                ),
              ),
            ),
          ),
        );
      },
    );
    if (!mounted || action == null) return;
    if (action == 'open') {
      if (file['directory'] == true) {
        navigate(file['path']);
      } else {
        await openNativeEditor(file);
      }
      return;
    }
    if (action == 'webBuild') {
      final directory = file['directory'] == true;
      final target = file['path'] as String;
      await Navigator.push(context, MaterialPageRoute<void>(builder: (_) => ApkExportsPage(
        path: directory ? target : File(target).parent.path,
        html: directory ? null : file['name'] as String,
      )));
      if (mounted) await load();
      return;
    }
    if (action == 'previewPage') {
      await openFilePreview(file);
      return;
    }
    if (action == 'previewImage') {
      await openImage(file);
      return;
    }
    if (action == 'previewMarkdown') {
      await openMarkdown(file);
      return;
    }
    if (action == 'run' || action == 'hostedRun') {
      await run(file, hosted: action == 'hostedRun');
      return;
    }
    if (action == 'displayRun') {
      await runOnDisplay(file);
      return;
    }
    if (action == 'floatRun') {
      await floatRun(file);
      return;
    }
    if (action == 'openWith' || action == 'shortcut') {
      await mutation(() async {
        await LocalBridge.call(action, {'path': file['path']});
        if (mounted && action == 'shortcut') {
          message(context, '已请求添加桌面快捷方式，请在系统弹窗中确认');
        }
      });
      return;
    }
    if (action == 'workspace') {
      await workspace(file);
      return;
    }
    if (action == 'timedTask') {
      await timedTask(file);
      return;
    }
    if (action == 'singleFileBuild') {
      await singleFileBuild(file);
      return;
    }
    if (action == 'project') {
      final target = file['name'] == 'project.json'
          ? File(file['path'] as String).parent.path
          : file['path'] as String;
      await projectSettings(target);
      return;
    }
    if (action == 'resetSample') {
      await resetSample(file);
      return;
    }
    if (action == 'sampleBuild') {
      await sampleBuild(file);
      return;
    }
    if (action == 'sampleBuildProject') {
      await sampleBuildProject(file);
      return;
    }
    if (action == 'sampleImport') {
      await sampleImport(file);
      return;
    }
    if (action == 'sampleResetAll') {
      await sampleResetAll();
      return;
    }
    if (action == 'copy' || action == 'cut') {
      await copyOne(file, move: action == 'cut');
      return;
    }
    if (action == 'pasteHere') {
      await pasteInto(file['path'] as String);
      return;
    }
    if (action == 'rename') {
      await rename(file);
      return;
    }
    if (action == 'delete') {
      await delete(file);
      return;
    }
    if (action == 'share' || action == 'terminal' || action == 'copyExample') {
      await mutation(() async {
        await LocalBridge.call(
            action == 'share'
                ? 'shareFile'
                : action == 'terminal'
                    ? 'openTerminal'
                    : 'copyExampleTree',
            {'path': file['path']});
        if (mounted && action == 'copyExample')
          message(context, '已复制到脚本目录，同名文件不会覆盖');
      });
      return;
    }
    if (action == 'details') {
      details(file);
      return;
    }
    try {
      if (action == 'path') {
        await Clipboard.setData(ClipboardData(text: file['path']));
        if (mounted) message(context, '路径已复制');
      }
    } catch (e) {
      if (mounted) message(context, BridgeCall.readable(e));
    }
  }

  Future<void> pickDirectory() async {
    if (widget.readOnly || busy) return;
    final root = widget.root;
    final current = path;
    final destination = await _DirectoryPicker.open(context,
        initial: current, root: root, showHidden: options.showHidden);
    if (!mounted || widget.readOnly || root != widget.root || current != path ||
        destination == null) return;
    if (_DirectoryPicker.within(destination, root)) {
      if (destination == current) {
        await load();
      } else {
        navigate(destination);
      }
      return;
    }
    final onRootChanged = widget.onRootChanged;
    if (onRootChanged == null) {
      message(context, '请在设置中更改脚本目录');
      return;
    }
    await mutation(() async {
      final updated = await _saveScriptRoot(destination, root);
      if (mounted) onRootChanged(updated);
    });
  }

  Widget directoryLocation({bool compact = false}) {
    final root = widget.root;
    final current = path;
    final atRoot = current == root;
    final prefix = root.endsWith('/') ? root : '$root/';
    final segments = current.startsWith(prefix)
        ? current
              .substring(prefix.length)
              .split('/')
              .where((name) => name.isNotEmpty)
              .toList()
        : const <String>[];
    final name = atRoot
        ? widget.title
        : segments.isNotEmpty
        ? segments.last
        : current.split('/').last;
    final parentName = segments.length > 1
        ? segments[segments.length - 2]
        : segments.isNotEmpty
        ? widget.title
        : null;
    final theme = Theme.of(context);
    final colors = theme.colorScheme;
    final palette = WorkspacePalette(theme.brightness == Brightness.dark);

    return Row(
      children: [
        if (segments.length > 1)
          ActionIcon(
            tooltip: '返回根目录：${widget.title}',
            width: 44,
            height: 48,
            icon: const Icon(Icons.home_outlined, size: 21),
            onPressed: () => navigate(root),
          ),
        Expanded(
          child: PopupMenuButton<String>(
            key: const ValueKey('browser-location-menu'),
            tooltip: '选择路径',
            borderRadius: BorderRadius.circular(12),
            clipBehavior: Clip.antiAlias,
            onSelected: (destination) {
              if (widget.root != root || path != current) return;
              if (destination == 'pick-directory') {
                pickDirectory();
              } else if (destination == current) {
                copyBreadcrumb(current);
              } else {
                navigate(destination);
              }
            },
            itemBuilder: (context) {
              final parents = <(String, String)>[
                if (!atRoot) (root, widget.title),
              ];
              var destination = root;
              for (var index = 0; index + 1 < segments.length; index++) {
                final segment = segments[index];
                destination = destination.endsWith('/')
                    ? '$destination$segment'
                    : '$destination/$segment';
                parents.add((destination, segment));
              }
              return [
                for (final (destination, label) in parents)
                  PopupMenuItem<String>(
                    value: destination,
                    child: Row(
                      children: [
                        Icon(
                          destination == root
                              ? Icons.home_outlined
                              : Icons.folder_outlined,
                          size: 19,
                        ),
                        const SizedBox(width: 10),
                        Expanded(
                          child: Text(
                            label,
                            maxLines: 2,
                            overflow: TextOverflow.ellipsis,
                          ),
                        ),
                      ],
                    ),
                  ),
                if (parents.isNotEmpty) const PopupMenuDivider(),
                if (!widget.readOnly)
                  const PopupMenuItem<String>(
                    value: 'pick-directory',
                    child: Row(
                      children: [
                        Icon(Icons.drive_folder_upload_outlined, size: 19),
                        SizedBox(width: 10),
                        Flexible(child: Text('选择目录')),
                      ],
                    ),
                  ),
                PopupMenuItem<String>(
                  value: current,
                  child: const Row(
                    children: [
                      Icon(Icons.content_copy_outlined, size: 18),
                      SizedBox(width: 10),
                      Flexible(child: Text('复制当前路径')),
                    ],
                  ),
                ),
              ];
            },
            child: GestureDetector(
              onLongPress: () => copyBreadcrumb(current),
              child: ConstrainedBox(
                constraints: const BoxConstraints(minHeight: 48),
                child: Padding(
                  padding: const EdgeInsets.symmetric(horizontal: 8),
                  child: Row(
                    children: [
                      if (!compact || atRoot) ...[
                        Icon(
                          Icons.folder_open_outlined,
                          size: 20,
                          color: palette.accent,
                        ),
                        const SizedBox(width: 8),
                      ],
                      Expanded(
                        child: Column(
                          mainAxisSize: MainAxisSize.min,
                          crossAxisAlignment: CrossAxisAlignment.start,
                          children: [
                            if (parentName != null)
                              Text(
                                '$parentName ›',
                                maxLines: 1,
                                overflow: TextOverflow.ellipsis,
                                style: theme.textTheme.labelSmall?.copyWith(
                                  color: colors.onSurfaceVariant,
                                ),
                              ),
                            Text(
                              name,
                              maxLines: 2,
                              overflow: TextOverflow.ellipsis,
                              style: theme.textTheme.titleSmall?.copyWith(
                                color: palette.ink,
                                fontWeight: FontWeight.w600,
                              ),
                            ),
                          ],
                        ),
                      ),
                      const SizedBox(width: 4),
                      Icon(
                        Icons.expand_more_rounded,
                        size: 18,
                        color: colors.onSurfaceVariant,
                      ),
                    ],
                  ),
                ),
              ),
            ),
          ),
        ),
        if (!atRoot)
          ActionIcon(
            tooltip: '返回上级目录',
            width: 44,
            height: 48,
            icon: const Icon(Icons.arrow_upward_rounded, size: 21),
            onPressed: parent,
          ),
      ],
    );
  }

  Future<void> setDirectorySort(String value) => setOptions(
    options.copyWith(
      sort: value == 'direction' ? options.sort : value,
      descending: value == 'direction'
          ? !options.descending
          : value == 'modified',
    ),
  );

  List<PopupMenuEntry<String>> directorySortItems() => [
    for (final item in BrowserOptions.sorts.entries)
      PopupMenuItem<String>(
        value: item.key,
        child: Semantics(
          selected: options.sort == item.key,
          child: Row(
            children: [
              Icon(
                options.sort == item.key ? Icons.check_rounded : null,
                size: 20,
              ),
              const SizedBox(width: 12),
              Text(item.value),
            ],
          ),
        ),
      ),
    const PopupMenuDivider(),
    PopupMenuItem<String>(
      value: 'direction',
      child: Text(options.descending ? '改为升序 ↑' : '改为降序 ↓'),
    ),
  ];

  Widget directoryHeader(bool currentProject, bool currentAndroidProject) {
    const actionWidth = 44.0;
    const actionHeight = 48.0;
    final colors = Theme.of(context).colorScheme;
    final directory = path;
    final hasPaste = !widget.readOnly && clipboardPaths.isNotEmpty;
    final hasCompile = !widget.readOnly && (currentProject || currentAndroidProject);
    final paste = ActionIcon(
      tooltip: '粘贴 ${clipboardPaths.length} 项到当前目录',
      width: actionWidth,
      height: actionHeight,
      icon: const Icon(Icons.content_paste_rounded, size: 21),
      onPressed: busy || loading ? null : () => pasteInto(directory),
    );
    final projectEntry = <String, dynamic>{
      'path': directory,
      'name': directory.split('/').where((s) => s.isNotEmpty).lastOrNull ?? directory,
      'project': true,
    };
    final displayProject = ActionIcon(
      tooltip: '在虚拟屏运行',
      width: actionWidth,
      height: actionHeight,
      icon: const Icon(Icons.monitor_outlined, size: 21),
      onPressed: running.contains(directory) ? null : () => runOnDisplay(projectEntry),
    );
    final runProject = ActionIcon(
      tooltip: '运行项目',
      width: actionWidth,
      height: actionHeight,
      icon: Icon(
        Icons.play_arrow_rounded,
        size: 23,
        color: running.contains(directory) ? Theme.of(context).disabledColor : colors.primary,
      ),
      onPressed: running.contains(directory) ? null : () => run(projectEntry),
      onLongPressHint: '托管运行',
      onLongPress: running.contains(directory)
          ? null
          : () => run(projectEntry, hosted: true),
    );
    final compile = ActionIcon(
      tooltip: currentProject ? '项目配置与编译' : '编译当前工程',
      width: actionWidth,
      height: actionHeight,
      icon: const Icon(Icons.android_rounded, size: 21),
      onPressed: busy ? null : () => projectSettings(directory),
    );
    final filter = ActionIcon(
      tooltip: '筛选文件',
      width: actionWidth,
      height: actionHeight,
      icon: Icon(
        Icons.filter_alt_outlined,
        size: 21,
        color: options.allCategories && !options.showHidden
            ? null
            : colors.primary,
      ),
      onPressed: filterDialog,
    );
    final refresh = ActionIcon(
      tooltip: loading ? '停止等待' : '刷新文件',
      width: actionWidth,
      height: actionHeight,
      icon: Icon(
        loading ? Icons.close_rounded : Icons.refresh_rounded,
        size: 21,
      ),
      onPressed: loading ? cancelLoad : load,
    );
    final actions = <Widget>[
      if (hasPaste) paste,
      if (currentProject) ...[runProject, displayProject],
      if (hasCompile) compile,
      SizedBox(
        width: actionWidth,
        height: actionHeight,
        child: PopupMenuButton<String>(
          tooltip: '排序方式',
          padding: EdgeInsets.zero,
          clipBehavior: Clip.antiAlias,
          icon: const Icon(Icons.sort_rounded, size: 21),
          onSelected: setDirectorySort,
          itemBuilder: (_) => directorySortItems(),
        ),
      ),
      filter,
      refresh,
    ];
    return Padding(
      padding: const EdgeInsetsDirectional.fromSTEB(10, 4, 4, 4),
      child: LayoutBuilder(
        builder: (context, bounds) {
          final textScale = MediaQuery.textScalerOf(context).scale(14) / 14;
          final atRoot = directory == widget.root;
          final minimumPathWidth = (atRoot ? 144 : 200) * textScale;
          if (bounds.maxWidth >=
              minimumPathWidth + actionWidth * actions.length) {
            final showHosted = currentProject &&
                bounds.maxWidth >= minimumPathWidth + actionWidth * (actions.length + 1);
            return Row(
              children: [
                Expanded(child: directoryLocation()),
                for (final action in actions) ...[
                  action,
                  if (showHosted && action == runProject)
                    ActionIcon(
                      tooltip: '托管运行',
                      icon: const Icon(Icons.web_asset_rounded, size: 21),
                      width: actionWidth,
                      height: actionHeight,
                      onPressed: runProject.onLongPress,
                    ),
                ],
              ],
            );
          }
          final compactPathWidth = (atRoot ? 104 : 144) * textScale;
          final showPrimaryAction =
              !loading && bounds.maxWidth >= compactPathWidth + 3 * actionWidth;
          final directPaste = hasPaste && showPrimaryAction;
          final directRun = !hasPaste && currentProject && showPrimaryAction;
          final compactActions = <Widget>[
            if (directPaste) paste,
            if (directRun) runProject,
            if (loading) refresh,
            filter,
            SizedBox(
              width: actionWidth,
              height: actionHeight,
              child: PopupMenuButton<String>(
                tooltip: '目录操作',
                padding: EdgeInsets.zero,
                clipBehavior: Clip.antiAlias,
                onSelected: (value) {
                  if (path != directory) return;
                  switch (value) {
                    case 'paste':
                      paste.onPressed?.call();
                    case 'run':
                      runProject.onPressed?.call();
                    case 'hostedRun':
                      runProject.onLongPress?.call();
                    case 'displayRun':
                      displayProject.onPressed?.call();
                    case 'compile':
                      compile.onPressed?.call();
                    case 'refresh':
                      refresh.onPressed?.call();
                    default:
                      setDirectorySort(value);
                  }
                },
                itemBuilder: (_) => [
                  if (hasPaste && !directPaste)
                    PopupMenuItem<String>(
                      value: 'paste',
                      enabled: paste.onPressed != null,
                      child: Text(paste.tooltip),
                    ),
                  if (currentProject && !directRun)
                    PopupMenuItem<String>(
                      value: 'run',
                      enabled: runProject.onPressed != null,
                      child: Text(runProject.tooltip),
                    ),
                  if (currentProject)
                    PopupMenuItem<String>(
                      value: 'hostedRun',
                      enabled: runProject.onLongPress != null,
                      child: const Text('托管运行'),
                    ),
                  if (currentProject)
                    PopupMenuItem<String>(
                      value: 'displayRun',
                      enabled: displayProject.onPressed != null,
                      child: Text(displayProject.tooltip),
                    ),
                  if (hasCompile)
                    PopupMenuItem<String>(
                      value: 'compile',
                      enabled: compile.onPressed != null,
                      child: Text(compile.tooltip),
                    ),
                  if (!loading)
                    PopupMenuItem<String>(
                      value: 'refresh',
                      child: Text(refresh.tooltip),
                    ),
                  const PopupMenuDivider(),
                  ...directorySortItems(),
                ],
              ),
            ),
          ];
          if (bounds.maxWidth >=
              compactPathWidth + compactActions.length * actionWidth) {
            return Row(
              children: [
                Expanded(child: directoryLocation(compact: true)),
                ...compactActions,
              ],
            );
          }
          return Column(
            crossAxisAlignment: CrossAxisAlignment.stretch,
            children: [
              directoryLocation(),
              Wrap(alignment: WrapAlignment.end, children: compactActions),
            ],
          );
        },
      ),
    );
  }

  void toggleSearch() {
    if (searching) {
      dismissTransient();
      return;
    }
    setState(() {
      searching = true;
      createExpanded = false;
    });
  }

  void clearSearchText() {
    searchInput.clear();
    changeSearch('');
  }

  Future<void> copyBreadcrumb(String destination) async {
    await Clipboard.setData(ClipboardData(text: destination));
    if (mounted) message(context, '目录路径已复制');
  }

  Future<void> filterDialog() async {
    final selected = options.selectedCategories;
    var showHidden = options.showHidden;
    // 高级版筛选还有一个「只看项目」快捷开关：等价于只勾选「项目」分类。
    var onlyProjects = selected.length == 1 && selected.contains('projects');
    final result = await showDialog<bool>(
        context: context,
        builder: (dialog) => StatefulBuilder(
            builder: (dialog, update) => AlertDialog(
                    title: const Text('筛选文件'),
                    content: SingleChildScrollView(
                        child:
                            Column(mainAxisSize: MainAxisSize.min, children: [
                      SwitchListTile(
                          contentPadding: EdgeInsets.zero,
                          title: const Text('只看项目（隐藏其它所有文件）'),
                          subtitle: const Text('开启后所有脚本（.js/.auto）都不会显示',
                              style: TextStyle(fontSize: 12)),
                          value: onlyProjects,
                          onChanged: (value) => update(() {
                                onlyProjects = value;
                                selected.clear();
                                if (value) {
                                  selected.add('projects');
                                } else {
                                  selected.addAll(
                                      BrowserOptions.categoryNames.keys);
                                }
                              })),
                      const Divider(),
                      for (final item in BrowserOptions.categoryNames.entries)
                        CheckboxListTile(
                            contentPadding: EdgeInsets.zero,
                            title: Text(item.value),
                            value: selected.contains(item.key),
                            onChanged: (value) => update(() {
                                  onlyProjects = false;
                                  if (value == true) {
                                    selected.add(item.key);
                                  } else {
                                    selected.remove(item.key);
                                  }
                                })),
                      const Divider(),
                      SwitchListTile(
                          contentPadding: EdgeInsets.zero,
                          title: const Text('显示隐藏文件'),
                          value: showHidden,
                          onChanged: (value) =>
                              update(() => showHidden = value)),
                      if (selected.isEmpty)
                        Padding(
                            padding: const EdgeInsets.only(top: 4),
                            child: Text('至少保留一个分类，否则页面不会显示任何文件',
                                style: TextStyle(
                                    fontSize: 12,
                                    color: Theme.of(dialog).colorScheme.error)))
                    ])),
                    actions: [
                      TextButton(
                          onPressed: () => update(() {
                                onlyProjects = false;
                                selected.clear();
                                selected
                                    .addAll(BrowserOptions.categoryNames.keys);
                              }),
                          child: const Text('全部')),
                      TextButton(
                          onPressed: () => Navigator.pop(dialog, false),
                          child: const Text('取消')),
                      TextButton(
                          // 全不勾时「应用」会得到什么都不显示的页面，且被持久化 ✗
                          onPressed:
                              selected.isEmpty ? null : () => Navigator.pop(dialog, true),
                          child: const Text('应用'))
                    ])));
    if (!mounted || result != true) return;
    await setOptions(options.copyWith(
        filter: 'all', categories: selected.toList(), showHidden: showHidden));
  }

  /// 按文件类型生成示例列表的副标题。
  String sampleDescription(Map<String, dynamic> file) {
    final name = (file['name'] ?? '').toString().toLowerCase();
    if (file['directory'] == true) return '文件夹';
    if (name.endsWith('.node.js') || name.endsWith('.mjs')) return 'Node.js 示例';
    if (name.endsWith('.js')) return 'JavaScript 示例';
    if (name.endsWith('.auto')) return '录制脚本 · 需要 Root';
    if (name.endsWith('.xml')) return 'XML 布局 · 可预览';
    if (previewableMarkdown(file)) return 'Markdown 文档';
    if (name.endsWith('.json')) return 'JSON 文件';
    if (name.endsWith('.apk')) return '安装包';
    return '示例资源';
  }

  Widget fileRow(Map<String, dynamic> file, WorkspacePalette palette) {
    final compact = MediaQuery.sizeOf(context).width < 360;
    final actionWidth = compact ? 44.0 : 48.0;
    final iconSize = compact ? 32.0 : 36.0;
    final titleGap = compact ? 8.0 : 10.0;
    final theme = Theme.of(context);
    final directory = file['directory'] == true;
    final project = file['project'] == true;
    final pending = file['pendingSample'] == true;
    final full = file['path']?.toString() ?? '';
    final chosen = selected.contains(full);
    final canEdit = editable(file);
    final previewLayout = fileExtension(file) == 'xml';
    final canPreviewMarkdown = previewableMarkdown(file);
    final progress = pending ? downloadFraction(file) : null;
    final runningHere = !canPreviewMarkdown && running.contains(full);
    const rowRadius = BorderRadius.all(Radius.circular(14));
    final metadataStyle = TextStyle(
      color: palette.muted, fontSize: 12.5, height: 1.35, letterSpacing: 0,
    );
    final date = pending || widget.readOnly
        ? ''
        : modifiedDate(file['modified']);

    String subtitle;
    if (pending) {
      subtitle = pendingSampleText(file);
    } else if (widget.readOnly) {
      subtitle = sampleDescription(file);
    } else {
      final size = formatSize(file['size']);
      subtitle = directory
          ? (project ? '项目' : '文件夹')
          : canPreviewMarkdown ? 'Markdown · $size' : size;
    }

    var relativeParent = '';
    if (search.isNotEmpty && full.isNotEmpty) {
      final parentPath = File(full).parent.path;
      final prefix = path.endsWith('/') ? path : '$path/';
      if (parentPath.startsWith(prefix)) {
        relativeParent = parentPath.substring(prefix.length);
      }
    }

    return Semantics(
      selected: selecting ? chosen : null,
      child: Ink(
        decoration: chosen
            ? BoxDecoration(
                color: palette.active,
                border: Border.all(color: palette.accent.withValues(alpha: .32)),
                borderRadius: rowRadius,
              )
            : null,
        child: InkWell(
          borderRadius: rowRadius,
          onTap: () => selecting ? toggleSelection(file) : open(file),
          onLongPress: () => selecting
              ? toggleSelection(file)
              : (widget.readOnly ? itemMenu(file) : startSelection(file)),
          child: ConstrainedBox(
            constraints: const BoxConstraints(minHeight: 62),
            child: Padding(
              padding: const EdgeInsetsDirectional.fromSTEB(6, 8, 0, 8),
              child: Column(
                mainAxisSize: MainAxisSize.min,
                crossAxisAlignment: CrossAxisAlignment.stretch,
                children: [
                  Row(
                    children: [
                      WorkspaceFileIcon(file: file, size: iconSize),
                      SizedBox(width: titleGap),
                      Expanded(
                        child: Column(
                          crossAxisAlignment: CrossAxisAlignment.start,
                          mainAxisSize: MainAxisSize.min,
                          children: [
                            Text(
                              browserFileName(file),
                              maxLines: 2,
                              overflow: TextOverflow.ellipsis,
                              style: theme.textTheme.titleSmall?.copyWith(
                                color: palette.ink,
                                fontSize: 15.5,
                                height: 1.25,
                                letterSpacing: 0,
                                fontWeight: FontWeight.w600,
                              ),
                            ),
                            const SizedBox(height: 2),
                            Text(
                              subtitle,
                              maxLines: 1,
                              overflow: TextOverflow.ellipsis,
                              style: metadataStyle,
                            ),
                            if (progress != null)
                              Padding(
                                padding: const EdgeInsetsDirectional.only(
                                  top: 6,
                                  end: 8,
                                ),
                                child: LinearProgressIndicator(
                                  value: progress,
                                  minHeight: 3,
                                ),
                              ),
                          ],
                        ),
                      ),
                      const SizedBox(width: 6),
                      if (selecting)
                        SizedBox(
                          width: actionWidth,
                          child: Icon(
                            chosen
                                ? Icons.check_circle
                                : Icons.radio_button_unchecked,
                            size: 22,
                            color: palette.accent,
                          ),
                        )
                      else if (pending)
                        pendingSampleAction(file)
                      else ...[
                        Transform.translate(
                          offset: const Offset(0, -4),
                          child: Row(
                            mainAxisSize: MainAxisSize.min,
                            children: [
                              if (canEdit)
                                ActionIcon(
                                  tooltip:
                                      '${widget.readOnly ? '查看源码' : '编辑'}：${file['name']}',
                                  width: actionWidth,
                                  height: 48,
                                  icon: Icon(
                                    Icons.edit_outlined,
                                    size: 18,
                                    color: palette.muted,
                                  ),
                                  onPressed: () => openNativeEditor(file),
                                ),
                              if (canPreviewMarkdown || runnable(file) || project)
                                ActionIcon(
                                  tooltip:
                                      '${project
                                          ? '运行项目'
                                          : canPreviewMarkdown
                                          ? '预览 Markdown'
                                          : previewLayout
                                          ? '预览布局'
                                          : '运行'}：${file['name']}',
                                  width: actionWidth,
                                  height: 48,
                                  icon: Container(
                                    width: 31,
                                    height: 31,
                                    decoration: BoxDecoration(
                                      shape: BoxShape.circle,
                                      color: runningHere
                                          ? palette.hairline
                                          : palette.active,
                                      border: Border.all(
                                        color: palette.accent.withValues(alpha: .12),
                                      ),
                                    ),
                                    child: Icon(
                                      previewLayout || canPreviewMarkdown
                                          ? Icons.visibility_outlined
                                          : Icons.play_arrow_rounded,
                                      size: previewLayout || canPreviewMarkdown ? 17 : 20,
                                      color: runningHere
                                          ? palette.muted.withValues(alpha: .55)
                                          : palette.accent,
                                    ),
                                  ),
                                  onPressed: canPreviewMarkdown
                                      ? () => openMarkdown(file)
                                      : runningHere
                                      ? null
                                      : () => run(file),
                                  onLongPressHint: '托管运行',
                                  onLongPress: !runningHere && hostable(file)
                                      ? () => run(file, hosted: true)
                                      : null,
                                )
                              else if (canEdit)
                                // Keep the edit column aligned with runnable files.
                                SizedBox(width: actionWidth),
                            ],
                          ),
                        ),
                        ActionIcon(
                          tooltip: '更多操作：${file['name']}',
                          width: actionWidth,
                          height: 48,
                          icon: Icon(
                            Icons.more_vert_rounded,
                            size: 21,
                            color: palette.muted,
                          ),
                          onPressed: () => itemMenu(file),
                        ),
                      ],
                    ],
                  ),
                  // Let timestamps and search paths use the space below the
                  // action buttons, including when the system font is large.
                  if (date.isNotEmpty || relativeParent.isNotEmpty)
                    Padding(
                      padding: EdgeInsetsDirectional.only(
                        start: iconSize + titleGap,
                        end: 6,
                        top: 1,
                      ),
                      child: Column(
                        crossAxisAlignment: CrossAxisAlignment.start,
                        children: [
                          if (date.isNotEmpty)
                            Text('修改于 $date', style: metadataStyle.copyWith(
                              fontSize: 12, color: palette.date,
                              fontFeatures: const [FontFeature.tabularFigures()],
                            )),
                          if (relativeParent.isNotEmpty)
                            Text(
                              relativeParent,
                              maxLines: 1,
                              overflow: TextOverflow.ellipsis,
                              style: metadataStyle,
                            ),
                        ],
                      ),
                    ),
                ],
              ),
            ),
          ),
        ),
      ),
    );
  }

  Widget selectionBar() => Padding(
      padding: const EdgeInsets.fromLTRB(12, 0, 4, 0),
      child: Row(children: [
        Expanded(
            child: Text('已选 ${selected.length} 项',
                style: const TextStyle(fontSize: 15))),
        ActionIcon(
            tooltip: '全选',
            icon: const Icon(Icons.select_all_rounded, size: 21),
            onPressed: selectAllVisible),
        ActionIcon(
            tooltip: '复制',
            icon: const Icon(Icons.copy_rounded, size: 21),
            onPressed:
                selected.isEmpty ? null : () => copySelection(move: false)),
        ActionIcon(
            tooltip: '剪切',
            icon: const Icon(Icons.content_cut_rounded, size: 21),
            onPressed:
                selected.isEmpty ? null : () => copySelection(move: true)),
        ActionIcon(
            tooltip: '移入回收站',
            icon: const Icon(Icons.delete_outline_rounded, size: 21),
            onPressed: selected.isEmpty ? null : deleteSelected),
        ActionIcon(
            tooltip: '取消选择',
            icon: const Icon(Icons.close_rounded, size: 22),
            onPressed: clearSelection),
      ]));

  Widget? storageRecovery(String detail) {
    if (widget.readOnly || widget.privateWorkspace ||
        !(detail.contains('权限') || detail.contains('无法读取目录') ||
          detail.contains('无法创建脚本目录') || detail.contains('Permission denied') ||
          detail.contains('EACCES') || (path == widget.root && detail.contains('目录已经不存在')))) {
      return null;
    }
    final root = widget.root;
    final changed = widget.onRootChanged;
    return Wrap(alignment: WrapAlignment.center, spacing: 8, children: [
      TextButton(
        onPressed: busy ? null : () => mutation(() async {
          if (await LocalBridge.call('storagePermission') != true) {
            throw StateError('系统未提供文件授权入口，可改用应用专属目录');
          }
        }),
        child: const Text('申请存储权限'),
      ),
      if (changed != null)
        OutlinedButton(
          onPressed: busy ? null : () => mutation(() async {
            if (!await _confirmScriptWorkspace(context) || !mounted || widget.root != root) return;
            final updated = await _selectScriptWorkspace(root);
            if (mounted) changed(updated);
          }),
          child: const Text('应用专属目录'),
        ),
    ]);
  }

  Widget browserFeedback({
    required IconData icon,
    required String title,
    String? detail,
    VoidCallback? action,
    String? actionLabel,
    Widget? secondaryAction,
  }) {
    final theme = Theme.of(context);
    return Padding(
      padding: const EdgeInsets.fromLTRB(24, 28, 24, 16),
      child: Center(
        child: Column(
          mainAxisSize: MainAxisSize.min,
          children: [
            Icon(icon, size: 30, color: theme.colorScheme.onSurfaceVariant),
            const SizedBox(height: 10),
            Text(title, textAlign: TextAlign.center, style: theme.textTheme.titleSmall),
            if (detail != null) ...[
              const SizedBox(height: 6),
              Text(detail, textAlign: TextAlign.center,
                  style: theme.textTheme.bodySmall?.copyWith(color: theme.colorScheme.onSurfaceVariant)),
            ],
            if (action != null) ...[
              const SizedBox(height: 8),
              TextButton(onPressed: action, child: Text(actionLabel!)),
            ],
            if (secondaryAction != null) secondaryAction,
          ],
        ),
      ),
    );
  }

  @override
  Widget build(BuildContext context) {
    // The native worker already applies the query with a time limit. Running
    // the same regular expression on Flutter's UI thread could freeze input.
    // Menu/selection/loading updates do not change the directory order.
    if (!identical(sortedSource, files) || !identical(sortedOptions, options)) {
      sortedFiles = browserFiles(files ?? [], options, '');
      sortedSource = files;
      sortedOptions = options;
    }
    final visible = sortedFiles;
    final colors = Theme.of(context).colorScheme;
    final dark = colors.brightness == Brightness.dark;
    final palette = WorkspacePalette(dark);
    final sheetShape = RoundedRectangleBorder(
      borderRadius: BorderRadius.circular(17),
      side: BorderSide(color: palette.outline, width: .8),
    );
    final showCreate = !widget.readOnly && !selecting && !searching &&
        MediaQuery.viewInsetsOf(context).bottom == 0;
    return LayoutBuilder(builder: (context, viewport) {
      final editing = searching && viewport.maxHeight < 275;
      return Stack(children: [
      Positioned.fill(
        child: DecoratedBox(
          decoration: BoxDecoration(
            gradient: LinearGradient(
              begin: Alignment.topCenter,
              end: Alignment.bottomCenter,
              colors: [GlassBackground.colourFor(dark), palette.canvas],
              stops: const [0, .08],
            ),
          ),
        ),
      ),
      Column(children: [
        Padding(
          padding: const EdgeInsets.fromLTRB(8, 6, 8, 5),
          child: Material(
            color: palette.panel,
            shape: sheetShape,
            elevation: 0,
            clipBehavior: Clip.antiAlias,
            child: Column(
              crossAxisAlignment: CrossAxisAlignment.stretch,
              children: [
                if (!editing) ...[
                if (selecting && !widget.readOnly)
                  selectionBar()
                else
                  IconTheme.merge(
                    data: IconThemeData(color: palette.muted),
                    child: directoryHeader(currentProject, currentAndroidProject),
                  ),
                SizedBox(
                  height: 2,
                  child: loading && files != null
                      ? const LinearProgressIndicator(minHeight: 2)
                      : null,
                ),
                ],
                if (searching)
                  Padding(
                    padding: const EdgeInsets.fromLTRB(16, 0, 16, 8),
                    child: Column(
                      crossAxisAlignment: CrossAxisAlignment.start,
                      children: [
                        TextField(
                          controller: searchInput,
                          autofocus: true,
                          textInputAction: TextInputAction.search,
                          onSubmitted: (_) => load(),
                          decoration: InputDecoration(
                            isDense: true,
                            prefixIcon: const Icon(Icons.search_rounded, size: 20),
                            suffixIcon: search.isEmpty ? null : IconButton(
                              tooltip: '清除搜索',
                              onPressed: clearSearchText,
                              icon: const Icon(Icons.close_rounded, size: 20),
                            ),
                            hintText: options.regex ? '搜索文件名（正则表达式）' : '搜索文件名',
                          ),
                          onChanged: changeSearch,
                        ),
                        if (!editing)
                        Wrap(spacing: 8, runSpacing: 2, children: [
                          FilterChip(
                            label: const Text('包含子目录'),
                            selected: options.recursive,
                            onSelected: (value) => setOptions(options.copyWith(recursive: value)),
                          ),
                          FilterChip(
                            label: const Text('正则表达式'),
                            selected: options.regex,
                            onSelected: (value) => setOptions(options.copyWith(regex: value)),
                          ),
                        ]),
                      ],
                    ),
                  ),
                // 分类筛选生效时给一条常驻、可点的提示（用户反馈：筛掉 .js 后页面上毫无线索 ✗）
                if (!editing && !options.allCategories)
                  Container(
                    width: double.infinity,
                    color: Theme.of(context).colorScheme.surfaceContainerHighest,
                    padding: const EdgeInsets.fromLTRB(12, 2, 4, 2),
                    child: Row(children: [
                      Expanded(
                          child: Text(
                              '已按分类筛选：当前 ' +
                                  visible.length.toString() +
                                  ' / ' +
                                  (files ?? []).length.toString() +
                                  ' 项（点右侧可恢复）',
                              style: const TextStyle(fontSize: 12))),
                      TextButton(
                          onPressed: () => setOptions(options.copyWith(
                              filter: 'all',
                              categories:
                                  BrowserOptions.categoryNames.keys.toList())),
                          child: const Text('显示全部'))
                    ])),
              ],
            ),
          ),
        ),
        Expanded(
          child: Padding(
            padding: const EdgeInsets.fromLTRB(8, 0, 8, 8),
            child: Material(
              color: palette.sheet,
              shape: sheetShape,
              elevation: 0,
              clipBehavior: Clip.antiAlias,
              child: error != null
                  ? SingleChildScrollView(
                      child: browserFeedback(
                        icon: Icons.error_outline_rounded,
                        title: '无法读取目录',
                        detail: error,
                        action: load,
                        actionLabel: '重试',
                        secondaryAction: storageRecovery(error!),
                      ),
                    )
                  : files == null
                  ? loadingPaused
                        ? browserFeedback(
                            icon: Icons.pause_circle_outline_rounded,
                            title: '已停止读取',
                            action: load,
                            actionLabel: '重新读取',
                          )
                        : const Center(child: CircularProgressIndicator())
                  : RefreshIndicator(
                      onRefresh: load,
                      child: ListView.separated(
                        key: ValueKey('directory-$path'),
                        controller: scroll,
                        physics: const AlwaysScrollableScrollPhysics(),
                        padding: EdgeInsets.fromLTRB(
                          4,
                          3,
                          4,
                          showCreate ? 104 : 16,
                        ),
                        itemCount: visible.isEmpty ? 1 : visible.length,
                        separatorBuilder: (_, index) => Divider(
                          height: 1,
                          thickness: .8,
                          indent: MediaQuery.sizeOf(context).width < 360 ? 46 : 52,
                          endIndent: 8,
                          color: palette.hairline,
                        ),
                        itemBuilder: (_, index) => visible.isNotEmpty
                            ? fileRow(visible[index], palette)
                            : browserFeedback(
                                icon: search.isNotEmpty
                                    ? Icons.search_off_rounded
                                    : Icons.folder_open_outlined,
                                title:
                                    search.isEmpty && options.allCategories
                                    ? '这里还没有文件'
                                    : '没有匹配的文件',
                                action: search.isNotEmpty
                                    ? clearSearchText
                                    : !options.allCategories
                                    ? filterDialog
                                    : null,
                                actionLabel: search.isNotEmpty
                                    ? '清除搜索'
                                    : !options.allCategories
                                    ? '调整筛选'
                                    : null,
                              ),
                      ),
                    ),
            ),
          ),
        ),
      ]),
      if (showCreate && createExpanded)
        Positioned.fill(
            child: GestureDetector(
                behavior: HitTestBehavior.opaque,
                onTap: () => setState(() => createExpanded = false),
                child: Container(
                    // C2（task-154）：深色主题下「黑 4% 叠在深色上」≈ 看不见 ✗ ⇒ 按主题取色
                    color: dark
                        ? Colors.white.withValues(alpha: .08)
                        : Colors.black.withValues(alpha: .04)))),
      if (showCreate && createExpanded)
        Positioned(
            right: 16,
            bottom: 76,
            top: 4,
            child: Align(
              alignment: Alignment.bottomRight,
              widthFactor: 1,
              child: _WorkspaceCreateMenu(onSelected: busy ? null : create),
            )),
      if (showCreate)
        Positioned(
            right: 16,
            bottom: 16,
            child: Semantics(
                label: busy
                    ? '文件操作处理中'
                    : createExpanded
                        ? '收起新建菜单'
                        : '新建菜单',
                button: true,
                enabled: !busy,
                onTap: busy
                    ? null
                    : () => setState(() => createExpanded = !createExpanded),
                child: ExcludeSemantics(
                  child: _WorkspaceCreateButton(
                    palette: palette,
                    expanded: createExpanded,
                    onPressed: busy
                        ? null
                        : () => setState(() => createExpanded = !createExpanded),
                  ),
                )))
    ]);
    });
  }
}

class _WorkspaceNameDialog extends StatefulWidget {
  final String title, initialName, confirm;
  final String? original;
  final List<String> existing;
  const _WorkspaceNameDialog(
      {required this.title,
      required this.initialName,
      required this.existing,
      required this.confirm,
      this.original});
  @override
  State<_WorkspaceNameDialog> createState() => _WorkspaceNameDialogState();
}

class _WorkspaceNameDialogState extends State<_WorkspaceNameDialog> {
  late final input = TextEditingController(text: widget.initialName);
  String? error;
  bool submitted = false;
  @override
  void dispose() {
    input.dispose();
    super.dispose();
  }

  void submit() {
    if (submitted) return;
    final problem = workspaceNameError(input.text, widget.existing,
        original: widget.original);
    if (problem != null) {
      setState(() => error = problem);
      return;
    }
    submitted = true;
    Navigator.pop(context, input.text.trim());
  }

  @override
  Widget build(BuildContext context) => AlertDialog(
          title: Text(widget.title),
          content: TextField(
                controller: input,
                autofocus: true,
                decoration: InputDecoration(
                    labelText: '名称', errorText: error),
                onChanged: (_) {
                  if (error != null) setState(() => error = null);
                },
                onSubmitted: (_) => submit()),
          actions: [
            TextButton(
                onPressed: () => Navigator.pop(context),
                child: const Text('取消')),
            TextButton(onPressed: submit, child: Text(widget.confirm))
          ]);
}
