part of 'main.dart';

/// 「组件管理」页：随包能力裁剪，以及可选组件下载、停用和删除。
///
/// 页面上列的每一样都是打包链路里真实存在的东西，开关也是 project.json 里既有的键：
///   · 内建 OCR          → optimization.removeOcr
///   · OpenCV            → optimization.removeOpenCv
///   · Node.js 运行时    → features.nodejs = disabled
///   · 运行时模板        → 只读（assets/template.apk，没有开关）
///
/// 契约定死三件事（改代码前先读）：
///   1. **大小只由宿主算**（componentsList 扫本机安装包的 zip 条目），页面不自己估、不写死数字；
///      未压缩口径与打包页「大小构成」同源，另外给出「APK 内」压缩口径。
///   2. **裁剪只写那一个键**（componentsTrim 带 revision CAS），不碰任何文件、不下载、不卸载；
///      页面拿到的是写回后**重新读出来**的最新状态，不靠前端猜。
///   3. 拿不到数据就说清楚（[DegradedLine] + 可重试），**绝不**显示假数或静默失败。
///
/// 工程上下文：本页可以带 [projectPath] 进入（从工程页进来时）；
/// 从抽屉进来不带 ⇒ 默认口径（全部随包）+「选择工程」按钮（复用既有 list 桥里的 project=true 目录）。
///
/// task-154 追加：**文件形态组件**（可选下载的 zip 组件）——清单 + 从 zip 安装 + 停用。
/// 与前四张「随包组件」卡的区别：随包组件是打包链路里**本来就有**的东西（开关写 project.json）；
/// 文件组件安装到本机私有目录 files/components/<id>/<version>/。
/// 独立 APK 仅携带工程 components 声明或可识别静态引用所需的组件包；
/// 动态组件名需显式声明，产物首次使用时装到自身目录，不依赖主 App 私有目录。
///
/// 文件选择：flutter-ui/lib 里**没有**可复用的文件浏览器/选择器（全目录 grep 文件选择器类 API
/// 为 0 命中）⇒ 按任务约定用**输入框填绝对路径**（不新造文件浏览器 ✗），
/// 路径边输边校验（componentZipPathError），最终白名单仍由宿主桥判定。
///
/// 页面 widget 结构（本页）：
///   Scaffold
///     ├─ AppBar  标题「组件管理」+ [刷新]（随包清单 + 文件组件清单一起刷）+ [选择工程]
///     └─ RefreshIndicator > ListView
///          ├─ _overviewCard                  随包组件总览（原有，未动）
///          ├─ 清单错误卡 / 4 张随包组件卡（原有，未动）
///          ├─ _fileComponentsHeader          「文件形态组件（可选下载）」标题 + 根目录 +
///          │                                  已装计数 + 扫描问题 + 加载失败可重试 +
///          │                                  自动下载源地址（task-156）
///          ├─ _fileComponentCard × N         每件：状态徽标（已装/未安装 [CODE]）、版本、
///          │                                  目录、大小/文件数、模板摘要、未装点名原因、
///          │                                  待生效版本提示、[停用]（带二次确认）、
///          │                                  **自动下载状态**（进度条/已就绪版本/[CODE]+重试）
///          └─ _fileInstallCard               [从 zip 安装]：路径输入框 + 可选 id + replace 勾选 +
///                                            上次操作成功/失败反馈（含 hint）
class ComponentsPage extends StatefulWidget {
  /// project.json 所在目录；空串 = 还没选工程（只读默认口径）。
  final String projectPath;
  final bool embedded;
  final bool asSliver;
  final bool showPackaging;
  final bool showFiles;
  final bool unified;
  final bool active;
  final String query;
  final bool hasOtherMatches;
  final Set<String> focusedToolkitIds;
  final String focusedToolkitTitle;

  const ComponentsPage({
    Key? key,
    this.projectPath = '',
    this.embedded = false,
    this.asSliver = false,
    this.showPackaging = true,
    this.showFiles = true,
    this.unified = false,
    this.active = true,
    this.query = '',
    this.hasOtherMatches = false,
    this.focusedToolkitIds = const {},
    this.focusedToolkitTitle = '工具组件',
  }) : assert(!asSliver || (embedded && !showPackaging && showFiles && unified)),
       super(key: key);

  @override
  State<ComponentsPage> createState() => _ComponentsPageState();
}

class _ComponentsPageState extends State<ComponentsPage> {
  ComponentSnapshot? snapshot;
  String? error;
  String? actionError;
  bool loading = false;
  bool busy = false;
  String projectPath = '';
  int projectRequest = 0;

  /// 文件形态组件（task-154）：清单 / 清单错误 / 操作反馈 / 忙碌标记。
  FileComponentSnapshot? fileSnapshot;
  String? fileError;
  String? fileActionError;
  String? fileActionNote;
  bool fileBusy = false;
  bool fileLoading = false;
  int _fileRequest = 0;
  Map<String, dynamic>? _fileData, _autoData;
  bool _zipVisited = false;

  // Reuse the lazy row builders when only a toolkit reply, another tab or a
  // bridge timestamp changed. Theme and MediaQuery still reach each Builder.
  (FileComponentSnapshot?, AutoProvisionSnapshot?, bool, bool, bool, bool,
      String?, String)? _rowsKey;
  List<Widget> _rows = const [];

  List<Widget> _scriptRows() {
    final key = (fileSnapshot, autoSnapshot, widget.unified, fileBusy,
        fileLoading, autoBusy, autoActionId, widget.query);
    if (key != _rowsKey) {
      _rowsKey = key;
      _rows = [
        for (final item in visibleFileItems)
          Builder(
            key: ValueKey('file-row-${item.id}'),
            builder: (context) => _fileComponentCard(context, item),
          ),
      ];
    }
    return _rows;
  }

  /// 自动下载状态（task-156）：快照 / 读取失败 / 重试请求反馈 / 忙碌标记。
  ///
  /// 可见页面仅在已知后台任务运行时轮询汇总状态；终态回读真实组件清单。
  AutoProvisionSnapshot? autoSnapshot;
  String? autoError;
  String? autoActionError;
  bool autoBusy = false;
  String? autoActionId;
  Timer? autoPoll;
  Future<void>? autoReadTask;
  int autoGeneration = 0;
  bool autoFileReloadPending = false;

  List<ToolkitComponentEntry> toolkitItems = [];
  final Map<String, ToolkitComponentJob> toolkitJobs = {};
  final Map<String, String> toolkitActionErrors = {};
  final Set<String> toolkitSubmitting = {};
  final Set<String> toolkitRemoving = {};
  String? toolkitError;
  bool toolkitLoading = false;
  bool toolkitLoaded = false;
  Future<void>? _initialToolkitRead;

  // The combined hub may have dozens of local entries before the toolkit.
  // Do not initialize that provider on first paint for an offscreen section.
  bool get _deferToolkit => widget.asSliver && !toolkitLoaded &&
      toolkitError == null && componentCategory != 'toolkit' &&
      widget.query.trim().isEmpty;

  void _requestToolkitIfNeeded() {
    if (!mounted || !widget.active || !widget.unified || toolkitLoaded ||
        toolkitLoading || toolkitError != null || componentCategory == 'scripts') return;
    _initialToolkitRead = loadToolkitComponents();
  }

  Widget _toolkitPlaceholder(BuildContext context) {
    // SliverList mounts this row when it reaches the viewport's cache extent.
    // Reserve the header space until the first response; never start a download.
    if (!toolkitLoading) {
      WidgetsBinding.instance.addPostFrameCallback((_) {
        if (context.mounted) _requestToolkitIfNeeded();
      });
    }
    return const SizedBox(height: 48, child: Align(
      alignment: Alignment.centerLeft, child: Text('正在读取 MCP 工具组件…'),
    ));
  }

  int toolkitRequest = 0;
  Timer? toolkitPoll;
  bool toolkitPolling = false;
  String componentCategory = 'all';
  final Map<Key, PageStorageBucket> detailsExpansionStorage = {};
  final Map<Key, PageStorageBucket> detailsContentStorage = {};

  bool get toolkitFocused => widget.focusedToolkitIds.isNotEmpty;

  List<ToolkitComponentEntry> get visibleToolkitItems => toolkitFocused || widget.query.trim().isEmpty
      ? toolkitItems
      : toolkitItems.where((item) => item.matches(widget.query)).toList();

  /// 「从 zip 安装」的输入（页面不新建文件浏览器：没有可复用的，见类注释）。
  final zipPath = TextEditingController();
  final expectedId = TextEditingController();
  final zipInstallAnchor = GlobalKey();
  bool replaceExisting = false;

  List<FileComponentEntry> get visibleFileItems {
    final byId = <String, FileComponentEntry>{
      for (final item in fileSnapshot?.items ?? const <FileComponentEntry>[])
        item.id: item,
    };
    for (final state in autoSnapshot?.items ?? const <AutoProvisionStatus>[]) {
      byId.putIfAbsent(
        state.id,
        () => FileComponentEntry.fromJson({
          'id': state.id,
          'name': fileComponentNameForId(state.id),
          'installed': state.installed,
          'version': state.version,
          'dir': state.dir,
          'lastError': state.code.isEmpty
              ? ''
              : '[${state.code}] ${state.error}',
        }),
      );
    }
    if (widget.query.trim().isEmpty) return byId.values.toList();
    return byId.values.where((item) => matchesComponentQuery(widget.query, [
      item.id, item.displayName, unifiedComponentName(item), item.version, item.abi,
      fileComponentSearchAliases(item.id),
    ])).toList();
  }

  @override
  void initState() {
    super.initState();
    projectPath = widget.projectPath;
    if (toolkitFocused) {
      loadToolkitComponents();
      return;
    }
    if (widget.showPackaging) load();
    if (widget.showFiles) {
      loadFiles();
      if (widget.active) loadAutoStatus();
      if (widget.unified && widget.active && !_deferToolkit) loadToolkitComponents();
    }
  }

  @override
  void didUpdateWidget(covariant ComponentsPage oldWidget) {
    super.didUpdateWidget(oldWidget);
    if (!widget.active) {
      autoPoll?.cancel();
      toolkitPoll?.cancel();
    } else if (!oldWidget.active && widget.showFiles) {
      if (widget.asSliver && !fileBusy) loadFiles(background: true);
      loadAutoStatus();
      // Resume observation only; downloads are owned by the isolated worker and are never replayed.
      if (widget.unified && !_deferToolkit && !toolkitLoading) {
        loadToolkitComponents(background: widget.asSliver).then((_) {
          if (mounted && widget.active && toolkitJobs.values.any((job) => job.unresolved)) pollToolkitJobs();
        });
      }
    } else if (widget.query.trim().isNotEmpty && oldWidget.query != widget.query) {
      _requestToolkitIfNeeded();
    }
  }

  @override
  void dispose() {
    autoPoll?.cancel();
    toolkitPoll?.cancel();
    zipPath.dispose();
    expectedId.dispose();
    super.dispose();
  }

  Future<void> load() async {
    final request = ++projectRequest;
    if (mounted) {
      setState(() {
        loading = true;
        error = null;
      });
    }
    try {
      final reply = await LocalBridge.call(
        'componentsList',
        projectPath.isEmpty
            ? const <String, dynamic>{}
            : <String, dynamic>{'path': projectPath},
      );
      if (!mounted || request != projectRequest) return;
      if (reply is! Map) throw StateError('组件清单格式异常');
      setState(() {
        snapshot = ComponentSnapshot.fromJson(Map<String, dynamic>.from(reply));
        error = null;
      });
    } catch (failure) {
      if (!mounted || request != projectRequest) return;
      setState(() => error = BridgeCall.readable(failure));
    } finally {
      if (mounted && request == projectRequest) setState(() => loading = false);
    }
  }

  /// 「选择工程」：复用既有 list 桥（它本来就带 project=true 标记），不新增后端方法。
  Future<void> chooseProject() async {
    if (busy || loading) return;
    try {
      final listing = await LocalBridge.call('list', projectListArguments);
      final projects = projectCandidatesOf(listing);
      if (!mounted) return;
      if (projects.isEmpty) {
        message(context, '脚本目录里没有找到带 project.json 的工程');
        return;
      }
      final choice = await showModalBottomSheet<String>(
        context: context,
        showDragHandle: true,
        builder: (sheet) => SafeArea(
          child: ListView(
            shrinkWrap: true,
            children: [
              const ListTile(
                dense: true,
                title: Text(
                  '选择要调整的工程',
                  style: TextStyle(fontWeight: FontWeight.w500),
                ),
              ),
              for (final project in projects)
                ListTile(
                  key: ValueKey('components-project-' + project['path']),
                  leading: const Icon(Icons.folder_outlined),
                  title: Text(project['name']),
                  subtitle: Text(
                    project['path'],
                    maxLines: 1,
                    overflow: TextOverflow.ellipsis,
                  ),
                  trailing: project['path'] == projectPath
                      ? const Icon(Icons.check)
                      : null,
                  onTap: () => Navigator.pop(sheet, project['path']),
                ),
            ],
          ),
        ),
      );
      if (choice == null || !mounted) return;
      setState(() => projectPath = choice);
      await load();
    } catch (failure) {
      if (mounted) message(context, '读取工程列表失败：' + BridgeCall.readable(failure));
    }
  }

  /// 一键裁剪/恢复：只调 componentsTrim 写回 project.json 的既有开关。
  Future<void> toggleComponent(ComponentEntry item) async {
    if (busy || loading || !item.removable) return;
    final enabled = item.trimmed; // 已裁剪 ⇒ 恢复随包
    setState(() {
      busy = true;
      actionError = null;
    });
    try {
      final reply = await LocalBridge.call(
        'componentsTrim',
        trimArguments(
          projectPath: projectPath,
          item: item,
          enabled: enabled,
          revision: snapshot?.revision ?? '',
        ),
      );
      if (!mounted) return;
      if (reply is! Map) throw StateError('裁剪结果格式异常');
      setState(() {
        snapshot = ComponentSnapshot.fromJson(Map<String, dynamic>.from(reply));
      });
      message(
        context,
        item.name + (enabled ? '：已恢复随包' : '：已裁剪（不随包）') + '（下次打包生效）',
      );
    } catch (failure) {
      if (!mounted) return;
      final reason = BridgeCall.readable(failure);
      setState(() => actionError = reason);
      message(context, item.name + ' 操作失败：' + reason);
    } finally {
      if (mounted) setState(() => busy = false);
    }
  }

  // ==================================================================
  // 文件形态组件（task-154）：清单 / 从 zip 安装 / 停用
  // ==================================================================

  /// 刷新整页：随包清单 + 文件形态组件清单（AppBar 刷新与下拉刷新共用）。
  Future<void> refreshAll() async {
    if (toolkitFocused) {
      await loadToolkitComponents();
      return;
    }
    if (busy || fileBusy || loading || fileLoading) return;
    if (widget.showPackaging) await load();
    if (widget.showFiles) {
      await loadFiles();
      await loadAutoStatus();
      if (widget.unified) await loadToolkitComponents();
    }
  }

  Future<Map<String, dynamic>> callToolkitComponent(String action, [Map<String, dynamic> args = const {}]) async {
    final name = const {'status': 'apk_component_status', 'checkUpdates': 'apk_component_status',
      'install': 'apk_component_install', 'remove': 'apk_component_remove',
      'job': 'apk_job_status', 'cancel': 'apk_job_cancel'}[action]!;
    final arguments = {...args};
    final id = arguments.remove('id');
    if (id != null) arguments['component'] = id;
    if (action == 'checkUpdates') arguments['refresh'] = true;
    return toolkitComponentData(await LocalBridge.call('toolkitCall', {'name': name, 'arguments': arguments}));
  }

  /// Read-only inventory. Only an explicit update/download action starts a network job.
  Future<void> loadToolkitComponents({bool background = false}) async {
    if (!widget.active) return;
    final request = ++toolkitRequest;
    final silent = background && toolkitLoaded && !toolkitLoading && toolkitError == null;
    if (mounted && !silent) setState(() => toolkitLoading = true);
    try {
      final data = await callToolkitComponent('status');
      final items = toolkitComponentEntries(data)
          .where((item) => !toolkitFocused || widget.focusedToolkitIds.contains(item.id))
          .toList();
      if (!mounted || request != toolkitRequest) return;
      if (silent && items.length == toolkitItems.length &&
          !toolkitJobs.values.any((job) => job.unresolved) &&
          !items.any((item) => item.job?.unresolved == true) &&
          _sameBridgeSnapshot(
            [for (final item in toolkitItems) item.raw],
            [for (final item in items) item.raw],
          )) {
        return;
      }
      setState(() {
        toolkitItems = items;
        toolkitLoaded = true;
        toolkitError = null;
        for (final item in items) {
          final job = item.job;
          final current = toolkitJobs[item.id];
          // A cached inventory may lag a just-read terminal job; never turn it back into RUNNING.
          if (job != null && !(current?.id == job.id && current?.unresolved == false && job.unresolved)
              ) toolkitJobs[item.id] = job;
        }
      });
      scheduleToolkitPoll();
    } catch (failure) {
      if (mounted && request == toolkitRequest) setState(() => toolkitError = BridgeCall.readable(failure));
    } finally {
      if (!silent && mounted && request == toolkitRequest) setState(() => toolkitLoading = false);
    }
  }

  Future<void> toolkitComponentAction(String id, String action) async {
    if (toolkitSubmitting.contains(id) || toolkitJobs[id]?.unresolved == true) return;
    setState(() { toolkitSubmitting.add(id); toolkitActionErrors.remove(id); });
    try {
      final data = await callToolkitComponent(action, {if (id.isNotEmpty) 'id': id});
      if (!mounted) return;
      final job = ToolkitComponentJob(data);
      if (job.id.isEmpty) throw StateError('后台未返回任务编号，请刷新状态确认');
      setState(() => toolkitJobs[id] = job);
      scheduleToolkitPoll();
      if (!job.unresolved) await loadToolkitComponents();
    } catch (failure) {
      if (mounted) setState(() => toolkitActionErrors[id] = BridgeCall.readable(failure));
    } finally {
      if (mounted) setState(() => toolkitSubmitting.remove(id));
    }
  }

  void scheduleToolkitPoll() {
    toolkitPoll?.cancel();
    if (!mounted || !widget.active || !toolkitJobs.values.any((job) => job.busy)) return;
    toolkitPoll = Timer(const Duration(milliseconds: 800), pollToolkitJobs);
  }

  Future<void> pollToolkitJobs() async {
    if (!mounted || !widget.active || toolkitPolling) return;
    toolkitPoll?.cancel();
    toolkitPolling = true;
    var finished = false;
    try {
      for (final entry in toolkitJobs.entries.toList()) {
        if (!widget.active) break;
        if (!entry.value.unresolved) continue;
        try {
          final data = await callToolkitComponent('job', {'jobId': entry.value.id});
          if (!mounted) return;
          final job = ToolkitComponentJob(data);
          if (job.id != entry.value.id) throw StateError('任务编号不匹配');
          setState(() {
            toolkitJobs[entry.key] = job;
            toolkitActionErrors.remove(entry.key);
          });
          finished = finished || !job.unresolved;
        } catch (failure) {
          if (!mounted) return;
          setState(() {
            toolkitActionErrors[entry.key] = BridgeCall.readable(failure);
            toolkitJobs[entry.key] = ToolkitComponentJob({...entry.value.raw, 'state': 'STATUS_UNKNOWN'});
          });
        }
      }
      if (finished && mounted) await loadToolkitComponents();
    } finally {
      toolkitPolling = false;
      scheduleToolkitPoll();
    }
  }

  Future<void> cancelToolkitJob(String id) async {
    final job = toolkitJobs[id];
    if (job == null || !job.busy || toolkitSubmitting.contains(id)) return;
    setState(() => toolkitSubmitting.add(id));
    try {
      final data = await callToolkitComponent('cancel', {'jobId': job.id});
      if (!mounted) return;
      setState(() => toolkitJobs[id] = ToolkitComponentJob(data));
      scheduleToolkitPoll();
    } catch (failure) {
      if (mounted) setState(() => toolkitActionErrors[id] = BridgeCall.readable(failure));
    } finally {
      if (mounted) setState(() => toolkitSubmitting.remove(id));
    }
  }

  Future<bool> confirmComponentRemoval(String name, {required bool file}) async {
    return await showDialog<bool>(context: context, builder: (dialog) => AlertDialog(
      key: const ValueKey('components-remove-confirm'),
      title: Text('删除 $name？'),
      content: Text('将删除此组件在本机的已安装版本和可清理缓存，释放存储空间。'
          '\n脚本、源工程和其他组件会保留；需要时可以重新下载或从原 ZIP 安装。'
          '${file ? '\n正在使用的组件无法删除，请先停止脚本；已加载的库可能需要重启 App 后再删除。' : ''}'),
      actions: [
        TextButton(key: const ValueKey('components-remove-confirm-cancel'),
          onPressed: () => Navigator.pop(dialog, false), child: const Text('取消')),
        FilledButton(key: const ValueKey('components-remove-confirm-ok'),
          style: FilledButton.styleFrom(backgroundColor: Theme.of(dialog).colorScheme.error,
            foregroundColor: Theme.of(dialog).colorScheme.onError),
          onPressed: () => Navigator.pop(dialog, true), child: const Text('删除')),
      ],
    )) == true;
  }

  String removalFailure(Object failure) {
    final reason = BridgeCall.readable(failure);
    if (reason.contains('COMPONENT_IN_USE')) {
      return '组件正在使用，请先停止相关脚本和终端任务。若仍提示占用，请重启 App 后再删除。\n$reason';
    }
    if (reason.contains('COMPONENT_BUSY')) return '组件正在下载、安装或执行任务，请稍后再删除。\n$reason';
    return reason;
  }

  bool toolkitRemovalBusy(String id) => toolkitSubmitting.contains(id) ||
      (toolkitJobs[id]?.unresolved ?? toolkitItems.where((item) => item.id == id)
          .any((item) => item.job?.unresolved == true));

  Future<void> removeToolkitComponent(ToolkitComponentEntry item) async {
    if (!item.hasLocalFiles || toolkitLoading || toolkitRemovalBusy(item.id)) return;
    if (!await confirmComponentRemoval(item.name, file: false) || !mounted) return;
    if (toolkitLoading || toolkitRemovalBusy(item.id)) return;
    setState(() {
      ++toolkitRequest;
      toolkitSubmitting.add(item.id);
      toolkitRemoving.add(item.id);
      toolkitActionErrors.remove(item.id);
    });
    try {
      final result = await callToolkitComponent('remove', {'id': item.id});
      if (result['installed'] != false) throw StateError('后台未确认组件已删除，请刷新状态后重试');
      if (!mounted) return;
      setState(() => toolkitJobs.remove(item.id));
      await loadToolkitComponents();
      if (!mounted) return;
      message(context, item.name + ' 已删除，可随时重新下载');
    } catch (failure) {
      if (!mounted) return;
      final reason = removalFailure(failure);
      setState(() => toolkitActionErrors[item.id] = reason);
      message(context, '删除失败：' + reason);
    } finally {
      if (mounted) setState(() {
        toolkitSubmitting.remove(item.id);
        toolkitRemoving.remove(item.id);
      });
    }
  }

  bool fileRemovalBusy(String id) => fileBusy || fileLoading || autoBusy ||
      autoSnapshot?.itemOf(id)?.isBusy == true;

  Future<void> removeFileComponent(FileComponentEntry item) async {
    if (!item.hasLocalFiles || fileRemovalBusy(item.id)) return;
    if (!await confirmComponentRemoval(unifiedComponentName(item), file: true) || !mounted) return;
    if (fileRemovalBusy(item.id)) return;
    autoGeneration++;
    autoPoll?.cancel();
    setState(() {
      ++_fileRequest;
      fileBusy = true;
      fileActionError = null;
      fileActionNote = null;
    });
    try {
      final result = toolkitComponentData(await LocalBridge.call('toolkitCall', {
        'name': 'file_component_remove', 'arguments': {'id': item.id},
      }));
      if (result['installed'] != false) throw StateError('后台未确认组件已删除，请刷新状态后重试');
      if (!mounted) return;
      await loadFiles();
      // Wait for an obsolete in-flight snapshot to finish before reading the deletion result.
      await autoReadTask;
      await loadAutoStatus();
      if (!mounted) return;
      final note = unifiedComponentName(item) + ' 已删除，可重新下载或从原 ZIP 安装';
      setState(() => fileActionNote = note);
      message(context, note);
    } catch (failure) {
      if (!mounted) return;
      final reason = removalFailure(failure);
      setState(() => fileActionError = reason);
      message(context, '删除失败：' + reason);
    } finally {
      if (mounted) setState(() => fileBusy = false);
      scheduleAutoPoll();
    }
  }

  /// 拉「文件形态组件」清单。失败**不静默**：写进 fileError，页面给原因 + 重试。
  ///
  /// 容错：宿主契约是「data 是对象」（components 桥），若将来直接回数组也接受
  /// （包成 {items: 数组} 再解析，不为此报错）。
  Future<void> loadFiles({bool background = false}) async {
    if (!mounted || fileLoading) return;
    final request = ++_fileRequest;
    // When returning to a populated tab, do not flash disabled buttons. A
    // foreground refresh or mutation always supersedes the outstanding read.
    final silent = background && fileSnapshot != null && fileError == null;
    if (!silent) {
      setState(() {
        fileLoading = true;
        fileError = null;
      });
    }
    try {
      final reply = await LocalBridge.call('componentsFileList', const {'compact': true});
      if (!mounted || request != _fileRequest) return;
      final Map<String, dynamic> json;
      if (reply is List) {
        json = <String, dynamic>{'items': reply};
      } else if (reply is Map) {
        json = Map<String, dynamic>.from(reply);
      } else {
        throw StateError('文件形态组件清单格式异常');
      }
      final data = {...json}..remove('measuredAt');
      if (fileSnapshot != null && _sameBridgeSnapshot(data, _fileData)) return;
      applyFileSnapshot(FileComponentSnapshot.fromJson(json), data: data);
    } catch (failure) {
      if (!mounted || request != _fileRequest) return;
      setState(() => fileError = BridgeCall.readable(failure));
    } finally {
      if (mounted && request == _fileRequest) {
        if (!silent) setState(() => fileLoading = false);
        if (widget.active && autoFileReloadPending) await reloadAutoFiles();
      }
    }
  }

  void applyFileSnapshot(FileComponentSnapshot next, {Map<String, dynamic>? data}) {
    setState(() {
      if (next.listError.isNotEmpty) {
        fileError = next.listError;
      } else {
        _fileData = data;
        fileSnapshot = next;
        fileError = null;
      }
    });
  }

  void scheduleAutoPoll() {
    autoPoll?.cancel();
    if (!mounted || !widget.active || !widget.showFiles || autoBusy || autoReadTask != null || autoError != null
        || !(autoSnapshot?.items.any((item) => item.isBusy) ?? false)) return;
    autoPoll = Timer(const Duration(milliseconds: 800), loadAutoStatus);
  }

  Future<void> reloadAutoFiles() async {
    autoFileReloadPending = true;
    if (!mounted || !widget.active || fileLoading) return;
    autoFileReloadPending = false;
    await loadFiles();
  }

  Future<void> acceptAutoSnapshot(AutoProvisionSnapshot snapshot, {bool merge = false}) async {
    if (merge) _autoData = null;
    final next = merge ? autoSnapshot?.merge(snapshot) ?? snapshot : snapshot;
    final reload = provisionNeedsInventoryRefresh(autoSnapshot, next);
    setState(() { autoSnapshot = next; autoError = null; });
    if (reload || autoFileReloadPending) await reloadAutoFiles();
  }

  /// At most one aggregate read is in flight. Polling only observes; it never retries downloads.
  Future<void> loadAutoStatus() async {
    if (!mounted || !widget.active) return;
    final existing = autoReadTask;
    if (existing != null) return existing;
    autoPoll?.cancel();
    final task = readAutoStatus(autoGeneration);
    autoReadTask = task;
    try { await task; }
    finally {
      if (identical(autoReadTask, task)) autoReadTask = null;
      scheduleAutoPoll();
    }
  }

  Future<void> readAutoStatus(int generation) async {
    try {
      final reply = await LocalBridge.call(
        'componentsAutoStatus',
        {...provisionStatusArguments(), 'compact': true},
      );
      if (!mounted || generation != autoGeneration) return;
      final Map<String, dynamic> json;
      if (reply is List) {
        // 容错：宿主将来直接回数组也接受（包成 {items: 数组}，不为格式小事整页报错）
        json = <String, dynamic>{'items': reply};
      } else if (reply is Map) {
        json = Map<String, dynamic>.from(reply);
      } else {
        throw StateError('自动下载状态格式异常');
      }
      final data = {...json}..remove('checkedAt');
      if (autoError == null && _sameBridgeSnapshot(data, _autoData)) return;
      final snapshot = AutoProvisionSnapshot.fromJson(json);
      _autoData = data;
      await acceptAutoSnapshot(snapshot);
    } catch (failure) {
      if (!mounted || generation != autoGeneration) return;
      setState(() => autoError = BridgeCall.readable(failure));
    }
  }

  /// 组件页「重试下载 / 立即下载」：**同一个桥方法 + {id, retry:true}**（task-156 只加了 1 个新桥方法）。
  ///
  /// retry 使用 TRIGGER_UI_RETRY 显式重查；宿主允许清单更新后绕过旧失败记录。
  /// 只读刷新不带 retry；动作回包仍以真实状态为准，不假装已开始或已安装。
  Future<void> retryAutoDownload(String id) async {
    if (autoBusy || fileBusy) return;
    autoGeneration++;
    autoPoll?.cancel();
    setState(() {
      autoBusy = true;
      autoActionId = id;
      autoActionError = null;
    });
    try {
      final reply = await LocalBridge.call(
        'componentsAutoStatus',
        provisionRetryArguments(id),
      );
      if (!mounted) return;
      if (reply is! Map) throw StateError('自动下载状态格式异常');
      final snapshot = AutoProvisionSnapshot.fromJson(
        Map<String, dynamic>.from(reply),
      );
      await acceptAutoSnapshot(snapshot, merge: true);
      if (!mounted) return;
      setState(() {
        autoActionError = snapshot.error.trim().isEmpty
            ? null
            : '重试请求未被受理：' + snapshot.error.trim();
      });
      if (snapshot.error.trim().isNotEmpty) {
        message(context, snapshot.error.trim());
      }
    } catch (failure) {
      if (!mounted) return;
      final reason = BridgeCall.readable(failure);
      setState(() => autoActionError = reason);
      message(context, '重试下载失败：' + reason);
    } finally {
      if (mounted) setState(() {
        autoBusy = false;
        autoActionId = null;
      });
      scheduleAutoPoll();
    }
  }

  /// 从 zip 安装：**先在页面校验路径**（早提示），再调 componentsFileInstall。
  ///
  /// 契约（w16 钉死）：失败**不抛异常**，回包 data.ok=false + code/error/hint ⇒
  /// 这里必须按 data.ok 判，并把 code/error/hint 一起显示（不吞）。
  /// 成功/失败回包都带 list（与 componentsFileList 同形）⇒ 直接换页面数据，不再多打一次桥。
  Future<void> installFromZip() async {
    if (fileBusy || fileLoading) return;
    final path = zipPath.text.trim();
    final invalid = componentZipPathError(path);
    if (invalid != null) {
      setState(() => fileActionError = invalid);
      message(context, '不能安装：' + invalid);
      return;
    }
    setState(() {
      ++_fileRequest;
      fileBusy = true;
      fileActionError = null;
      fileActionNote = null;
    });
    try {
      final reply = await LocalBridge.call(
        'componentsFileInstall',
        fileInstallArguments(
          zipPath: path,
          id: expectedId.text,
          replace: replaceExisting,
        ),
      );
      if (!mounted) return;
      if (reply is! Map) throw StateError('安装结果格式异常');
      final result = FileInstallResult.fromJson(
        Map<String, dynamic>.from(reply),
      );
      if (result.list != null) {
        applyFileSnapshot(result.list!);
      }
      if (!result.ok) {
        final text = installFailureText(result);
        setState(() => fileActionError = text);
        message(context, '安装失败：' + text);
        return;
      }
      final text =
          installSuccessText(result) +
          (result.warnings.isEmpty ? '' : '\n' + result.warnings.join('\n'));
      setState(() => fileActionNote = text);
      message(context, installSuccessText(result));
      zipPath.clear();
      if (result.list == null) await loadFiles();
      // 装好了 ⇒ 自动下载状态也会从 ready/failed 收敛（宿主读盘真相），顺手刷新，别让页面留着旧状态
      await loadAutoStatus();
    } catch (failure) {
      if (!mounted) return;
      final reason = BridgeCall.readable(failure);
      setState(() => fileActionError = reason);
      message(context, '安装失败：' + reason);
    } finally {
      if (mounted) setState(() => fileBusy = false);
    }
  }

  /// 停用仅清除 active，保留组件文件；删除通过独立的 remove 工具完成。
  Future<void> deactivateFileComponent(FileComponentEntry item) async {
    if (fileBusy || fileLoading || !item.installed) return;
    final confirmed = await showDialog<bool>(
      context: context,
      builder: (dialog) => AlertDialog(
        key: const ValueKey('components-file-deactivate-confirm'),
        title: const Text('停用组件'),
        content: Text(deactivateConfirmText(item)),
        actions: [
          TextButton(
            onPressed: () => Navigator.pop(dialog, false),
            child: const Text('取消'),
          ),
          FilledButton(
            key: const ValueKey('components-file-deactivate-confirm-ok'),
            onPressed: () => Navigator.pop(dialog, true),
            child: const Text('停用'),
          ),
        ],
      ),
    );
    if (confirmed != true || !mounted || fileLoading || fileBusy) return;
    setState(() {
      ++_fileRequest;
      fileBusy = true;
      fileActionError = null;
      fileActionNote = null;
    });
    try {
      final reply = await LocalBridge.call(
        'componentsFileDeactivate',
        fileDeactivateArguments(item.id),
      );
      if (!mounted) return;
      if (reply is! Map) throw StateError('停用结果格式异常');
      final result = FileDeactivateResult.fromJson(
        Map<String, dynamic>.from(reply),
      );
      if (result.list != null) {
        applyFileSnapshot(result.list!);
      }
      if (!result.ok) {
        setState(() => fileActionError = result.summary);
        message(context, '停用失败：' + result.summary);
        return;
      }
      setState(() => fileActionNote = result.summary);
      message(context, result.summary);
      if (result.list == null) await loadFiles();
      // 停用 ⇒ 自动下载状态应该回到 idle（宿主下次 $ocr 会重新触发）
      await loadAutoStatus();
    } catch (failure) {
      if (!mounted) return;
      final reason = BridgeCall.readable(failure);
      setState(() => fileActionError = reason);
      message(context, '停用失败：' + reason);
    } finally {
      if (mounted) setState(() => fileBusy = false);
    }
  }

  @override
  Widget build(BuildContext context) {
    if (toolkitFocused) {
      return AnnotatedRegion<SystemUiOverlayStyle>(
        value: utilitySystemBars(context),
        child: Scaffold(
          appBar: AppBar(title: Text(widget.focusedToolkitTitle)),
          body: RefreshIndicator(
            onRefresh: refreshAll,
            child: ListView(
              physics: const AlwaysScrollableScrollPhysics(),
              padding: const EdgeInsets.fromLTRB(12, 8, 12, 28),
              children: _toolkitSection(context, visibleToolkitItems),
            ),
          ),
        ),
      );
    }
    final data = snapshot;
    final colors = Theme.of(context).colorScheme;
    final showScriptComponents = componentCategory != 'toolkit';
    final showToolkitComponents = widget.unified && componentCategory != 'scripts';
    final scriptMatches = showScriptComponents && widget.showFiles
        ? _scriptRows() : const <Widget>[];
    final firstRead = widget.asSliver && showScriptComponents &&
        fileSnapshot == null && fileLoading && scriptMatches.isEmpty;
    final toolkitMatches = showToolkitComponents ? visibleToolkitItems : const <ToolkitComponentEntry>[];
    final loadingSelected = (showScriptComponents && fileLoading) ||
        (showToolkitComponents && toolkitLoading);
    final anySourceReadable = (showScriptComponents && fileSnapshot != null) ||
        (showToolkitComponents && toolkitLoaded);
    final sourceReadFailed = (showScriptComponents && fileError != null) ||
        (showToolkitComponents && toolkitError != null);
    final fileWidgets = <Widget>[
      if (widget.unified && widget.showFiles)
        Padding(padding: const EdgeInsets.only(bottom: 12), child: Wrap(spacing: 8, runSpacing: 6, children: [
          for (final category in const {'all': '全部', 'scripts': '脚本组件', 'toolkit': 'MCP 工具'}.entries)
            ChoiceChip(key: ValueKey('components-category-' + category.key),
              label: Text(category.value), selected: componentCategory == category.key,
              onSelected: (_) {
                setState(() => componentCategory = category.key);
                if (category.key == 'toolkit' || widget.query.trim().isNotEmpty) {
                  _requestToolkitIfNeeded();
                }
              }),
        ])),
      if (widget.showFiles) ...[
        if (!widget.unified) _fileComponentsHeader(context),
        if (widget.unified && showScriptComponents && fileLoading && fileSnapshot == null)
          const Padding(
              padding: EdgeInsets.only(bottom: 12),
              child: LinearProgressIndicator(
                  minHeight: 2, semanticsLabel: '正在读取脚本组件')),
        ...scriptMatches,
        if (showToolkitComponents && !firstRead)
          if (_deferToolkit)
            Builder(builder: _toolkitPlaceholder)
          else
            ..._toolkitSection(context, toolkitMatches),
        if (widget.unified && widget.query.trim().isNotEmpty &&
            !widget.hasOtherMatches && scriptMatches.isEmpty && toolkitMatches.isEmpty &&
            anySourceReadable && !loadingSelected)
          GlassSurface(
              padding: const EdgeInsets.all(12),
              child: Row(children: [
                Icon(Icons.search_off, color: colors.onSurfaceVariant),
                const SizedBox(width: 10),
                Expanded(
                    child: Column(
                        crossAxisAlignment: CrossAxisAlignment.start,
                        children: [
                      const Text('没有匹配的组件'),
                      if (sourceReadFailed)
                        Text('部分清单读取失败，结果可能不完整',
                            style: Theme.of(context).textTheme.bodySmall?.copyWith(
                                color: colors.onSurfaceVariant)),
                    ])),
              ])),
        if (widget.unified && !firstRead && componentCategory != 'toolkit') ...[
          if (fileError != null || autoError != null)
            const DegradedLine('组件状态读取失败，请展开来源与诊断查看。', error: true, maxLines: 2),
          _detailsTile(key: const ValueKey('components-file-source-details'),
            title: '来源与诊断', children: [Builder(builder: _fileComponentsHeader)]),
        ],
        if (!widget.asSliver && componentCategory != 'toolkit')
          KeyedSubtree(key: zipInstallAnchor, child: _fileInstallCard(context)),
      ],
    ];
    if (widget.asSliver) {
      return SliverPadding(
        padding: const EdgeInsets.symmetric(horizontal: 12),
        sliver: SliverMainAxisGroup(slivers: [
          SliverList.list(children: fileWidgets),
          // Keep the ZIP shortcut's destination reachable even when it lies
          // well beyond the list's lazy cache extent.
          if (!firstRead && componentCategory != 'toolkit')
            SliverLayoutBuilder(builder: (context, constraints) {
              // Only create the two editable fields near the end of the list.
              // Keep them mounted once visited to preserve focus and selection.
              if (constraints.remainingCacheExtent > 0) _zipVisited = true;
              return SliverToBoxAdapter(
                child: KeyedSubtree(
                  key: zipInstallAnchor,
                  child: _zipVisited ? _fileInstallCard(context) : const SizedBox.shrink(),
                ),
              );
            }),
        ]),
      );
    }
    // The local component section belongs to its parent's single scroll view.
    if (widget.embedded && !widget.showPackaging) {
      return Padding(
        padding: const EdgeInsets.symmetric(horizontal: 12),
        child: Column(
          crossAxisAlignment: CrossAxisAlignment.stretch,
          children: fileWidgets,
        ),
      );
    }
    final content = RefreshIndicator(
      onRefresh: refreshAll,
      child: ListView(
        physics: const AlwaysScrollableScrollPhysics(),
        padding: const EdgeInsets.fromLTRB(12, 8, 12, 28),
        children: [
          if (widget.embedded)
            Align(
              alignment: Alignment.centerRight,
              child: TextButton.icon(
                key: const ValueKey('components-inline-refresh'),
                onPressed: loading || busy ? null : refreshAll,
                icon: const Icon(Icons.refresh, size: 18),
                label: const Text('刷新随包配置'),
              ),
            ),
          if (widget.showPackaging) ...[
            _overviewCard(context, data),
            if (error != null)
              Card(
                color: colors.errorContainer,
                child: Padding(
                  padding: const EdgeInsets.all(12),
                  child: Row(
                    children: [
                      Expanded(
                        child: Text(
                          '组件清单读取失败：' + error!,
                          key: const ValueKey('components-error'),
                          style: TextStyle(
                            fontSize: 12,
                            color: colors.onErrorContainer,
                          ),
                        ),
                      ),
                      TextButton(
                        onPressed: loading ? null : load,
                        child: const Text('重试'),
                      ),
                    ],
                  ),
                ),
              ),
            if (data != null)
              for (final item in data.items) _componentCard(context, item),
            if (data == null && error == null)
              const Padding(
                padding: EdgeInsets.symmetric(vertical: 48),
                child: Center(child: CircularProgressIndicator()),
              ),
            if (actionError != null)
              Padding(
                padding: const EdgeInsets.only(top: 8),
                child: DegradedLine(
                  '上次操作失败：' + actionError!,
                  key: const ValueKey('components-action-error'),
                  error: true,
                ),
              ),
          ],
          ...fileWidgets,
        ],
      ),
    );
    if (widget.embedded) return content;
    return AnnotatedRegion<SystemUiOverlayStyle>(
      value: utilitySystemBars(context),
      child: Scaffold(
        appBar: AppBar(
          title: const Text('组件管理'),
          actions: [
            IconButton(
              key: const ValueKey('components-refresh'),
              tooltip: '刷新',
              onPressed: loading || busy || fileBusy || fileLoading
                  ? null
                  : refreshAll,
              icon: const Icon(Icons.refresh),
            ),
            IconButton(
              key: const ValueKey('components-choose-project'),
              tooltip: '选择工程',
              onPressed: loading ? null : chooseProject,
              icon: const Icon(Icons.folder_open_outlined),
            ),
          ],
        ),
        body: content,
      ),
    );
  }

  /// 概览：当前工程 + 合计体积 + 只读原因（未指定工程时说得明白）。
  Widget _overviewCard(BuildContext context, ComponentSnapshot? data) {
    final colors = Theme.of(context).colorScheme;
    final project = data == null
        ? projectPath
        : (data.projectPath.isEmpty ? projectPath : data.projectPath);
    return Card(
      key: const ValueKey('components-overview'),
      child: Padding(
        padding: const EdgeInsets.all(16),
        child: Column(
          crossAxisAlignment: CrossAxisAlignment.start,
          children: [
            Row(
              children: [
                const Icon(Icons.widgets_outlined, size: 20),
                const SizedBox(width: 8),
                Text('随包组件', style: Theme.of(context).textTheme.titleMedium),
              ],
            ),
            const SizedBox(height: 6),
            const Text(
              '这些组件会随你的打包产物一起分发。移除后产物更小，但对应能力在产物里不可用。',
              style: TextStyle(fontSize: 12),
            ),
            const SizedBox(height: 10),
            Row(
              children: [
                const Icon(Icons.folder_outlined, size: 16),
                const SizedBox(width: 6),
                Expanded(
                  child: Text(
                    project.isEmpty ? '（未选择工程）' : project,
                    key: const ValueKey('components-project-path'),
                    maxLines: 2,
                    overflow: TextOverflow.ellipsis,
                    style: const TextStyle(fontSize: 12),
                  ),
                ),
                TextButton(
                  key: const ValueKey('components-choose-project-inline'),
                  onPressed: loading ? null : chooseProject,
                  child: const Text('选择工程'),
                ),
              ],
            ),
            if (data != null)
              Padding(
                padding: const EdgeInsets.only(top: 4),
                child: Text(
                  (data.packedBytes > 0
                          ? '随包合计 ' + sizeTextOf(data.packedBytes)
                          : data.hasProject
                              ? '随包组件合计 0 B'
                              : '选择工程后查看随包大小') +
                      (data.trimmedBytes > 0
                          ? ' · 已裁剪 ' + sizeTextOf(data.trimmedBytes)
                          : ''),
                  key: const ValueKey('components-total'),
                  style: TextStyle(
                    fontSize: 13,
                    fontWeight: FontWeight.w500,
                    color: colors.primary,
                  ),
                ),
              ),
            if (data != null &&
                !data.hasProject &&
                data.readOnlyReason.isNotEmpty)
              Padding(
                padding: const EdgeInsets.only(top: 6),
                child: DegradedLine(
                  '选择工程后可调整随包内容，下次打包生效。',
                  key: const ValueKey('components-readonly-reason'),
                  maxLines: 3,
                ),
              ),
            if (data != null &&
                (data.hostApk.isNotEmpty || data.sizeNote.isNotEmpty))
              _detailsTile(
                key: const ValueKey('components-statistics-details'),
                title: '统计详情',
                children: [
                  if (data.hostApk.isNotEmpty)
                    SelectableText(
                      '数据来源：本机 App 安装包（${sizeTextOf(data.hostApkBytes)}）\n${data.hostApk}',
                      key: const ValueKey('components-source'),
                      style: const TextStyle(fontSize: 12, height: 1.5),
                    ),
                  if (data.sizeNote.isNotEmpty)
                    Padding(
                      padding: const EdgeInsets.only(top: 6),
                      child: DegradedLine(
                        data.sizeNote,
                        key: const ValueKey('components-size-note'),
                      ),
                    ),
                ],
              ),
          ],
        ),
      ),
    );
  }

  List<Widget> _toolkitSection(BuildContext context, List<ToolkitComponentEntry> matches) {
    final job = toolkitJobs[''];
    final checking = toolkitSubmitting.contains('') || job?.busy == true;
    return [
      if (!toolkitFocused && widget.query.trim().isEmpty)
        const AndroidToolchainEntry(),
      Row(children: [
        Expanded(child: Text(toolkitFocused ? '组件状态' : 'MCP 工具组件',
          style: Theme.of(context).textTheme.titleSmall)),
        if (toolkitFocused)
          TextButton.icon(
            onPressed: toolkitLoading ? null : loadToolkitComponents,
            icon: const Icon(Icons.refresh, size: 17),
            label: const Text('刷新状态'),
          )
        else
          TextButton.icon(key: const ValueKey('components-toolkit-check-all'),
            onPressed: checking ? null : job?.state == 'STATUS_UNKNOWN' ? pollToolkitJobs
                : () => toolkitComponentAction('', 'checkUpdates'),
            icon: const Icon(Icons.update, size: 17),
            label: Text(checking ? '检查中' : job?.state == 'STATUS_UNKNOWN' ? '重读进度' : '检查更新')),
      ]),
      if (job?.busy == true) LinearProgressIndicator(value: job!.percent == null ? null : job.percent! / 100),
      SizedBox(
        height: 2,
        child: toolkitLoading
            ? const LinearProgressIndicator(
                key: ValueKey('components-toolkit-loading'),
                minHeight: 2, semanticsLabel: '正在读取 MCP 工具组件')
            : null,
      ),
      if (toolkitError != null || toolkitActionErrors[''] != null || job?.failed == true)
        _detailsTile(key: const ValueKey('components-toolkit-error'), title: '工具组件读取失败 · 查看详情', children: [
          SelectableText(toolkitError ?? toolkitActionErrors[''] ?? job!.reason),
          TextButton(onPressed: toolkitLoading ? null : loadToolkitComponents, child: const Text('刷新状态')),
        ]),
      if (toolkitLoaded && (toolkitFocused ? matches : toolkitItems).isEmpty &&
          !toolkitLoading && toolkitError == null && widget.query.trim().isEmpty)
        const Padding(padding: EdgeInsets.symmetric(vertical: 8), child: Text('暂无可用工具组件清单')),
      for (final item in matches)
        Builder(
          key: ValueKey('toolkit-row-${item.id}'),
          builder: (context) => _toolkitComponentCard(context, item),
        ),
      const SizedBox(height: 8),
    ];
  }

  Widget _toolkitComponentCard(BuildContext context, ToolkitComponentEntry item) {
    final theme = Theme.of(context);
    final colors = theme.colorScheme;
    final detailStyle = theme.textTheme.bodySmall?.copyWith(
      color: colors.onSurfaceVariant,
      height: 1.4,
    );
    final job = toolkitJobs[item.id] ?? item.job;
    final submitting = toolkitSubmitting.contains(item.id);
    final removing = toolkitRemoving.contains(item.id);
    final updating = submitting || job?.busy == true;
    final unknown = job?.state == 'STATUS_UNKNOWN';
    final failure = toolkitActionErrors[item.id] ?? (job?.failed == true
        ? [job!.errorCode, job.reason].where((value) => value.isNotEmpty).join(' · ')
        : item.raw['error']?.toString() ?? (item.builtin && !item.installed ? item.reason : ''));
    final state = item.builtin ? item.installed ? '内置' : '内置不可用'
        : removing ? '删除中' : updating ? '处理中' : item.installed ? '已安装' : '未安装';
    final stateColor = item.builtin && !item.installed
        ? colors.error
        : updating || removing
        ? colors.primary
        : item.installed
        ? AppTheme.successFor(colors.brightness == Brightness.dark)
        : colors.onSurfaceVariant;
    final updateAvailable = item.installed && item.updateAvailable;
    final button = unknown ? '重读进度' : updating ? '处理中'
        : updateAvailable ? '更新' : item.installed ? '检查更新' : '下载';
    final sources = item.raw['sources'];
    return _ComponentCard(key: ValueKey('components-toolkit-card-' + item.id),
      icon: Icon(item.builtin ? Icons.code : Icons.build_outlined, size: 22,
          color: colors.onPrimaryContainer),
      title: item.name, identity: item.id, state: state,
      stateKey: ValueKey('components-toolkit-state-' + item.id),
      stateColor: stateColor,
      children: [
        if (item.description.isNotEmpty) Text(item.description, maxLines: 2, overflow: TextOverflow.ellipsis,
            style: Theme.of(context).textTheme.bodySmall),
        Text([
          if (item.installed && !item.builtin) item.version.isEmpty ? '版本未知' : '已装 ${item.version}',
          if (item.installedBytes > 0) '占用 ${sizeTextOf(item.installedBytes)}',
          if (!item.builtin && item.availableVersion.isNotEmpty) '可用 ${item.availableVersion}',
          if (item.downloadBytes > 0) '下载 ${sizeTextOf(item.downloadBytes)}',
        ].where((value) => value.isNotEmpty).join(' · '), style: Theme.of(context).textTheme.bodySmall),
        if (item.source.isNotEmpty) Text('来源：${item.source}', maxLines: 1, overflow: TextOverflow.ellipsis,
            style: Theme.of(context).textTheme.bodySmall),
        if (item.installed && !item.available && !item.builtin)
          const Text('已安装，运行条件请查看详情', style: TextStyle(fontSize: 12)),
        if (job?.busy == true) ...[
          const SizedBox(height: 8),
          LinearProgressIndicator(key: ValueKey('components-toolkit-progress-' + item.id),
              value: job!.percent == null ? null : job.percent! / 100),
          Text(job.progressText, style: Theme.of(context).textTheme.bodySmall),
        ],
        if (failure.isNotEmpty) Text('操作未完成，展开详情查看原因', maxLines: 2,
            style: TextStyle(fontSize: 12, color: colors.error)),
        if (!item.builtin || job?.busy == true || item.hasLocalFiles) ...[
          const SizedBox(height: 4),
          Wrap(
            spacing: 6,
            runSpacing: 2,
            crossAxisAlignment: WrapCrossAlignment.center,
            children: [
              if (job?.busy == true)
                TextButton(
                  key: ValueKey('components-toolkit-cancel-' + item.id),
                  onPressed: submitting || job!.state == 'CANCELLING'
                      ? null
                      : () => cancelToolkitJob(item.id),
                  child: const Text('取消'),
                ),
              if (!item.builtin)
                FilledButton.tonal(
                  key: ValueKey('components-toolkit-action-' + item.id),
                  style: FilledButton.styleFrom(
                    backgroundColor: colors.secondaryContainer,
                    foregroundColor: colors.onSecondaryContainer,
                  ),
                  onPressed: updating || !item.installable
                      ? null
                      : unknown
                          ? pollToolkitJobs
                          : () => toolkitComponentAction(
                                item.id,
                                item.installed && !updateAvailable
                                    ? 'checkUpdates'
                                    : 'install',
                              ),
                  child: Text(button),
                ),
              if (item.hasLocalFiles)
                TextButton.icon(
                  key: ValueKey('components-toolkit-remove-' + item.id),
                  style: TextButton.styleFrom(foregroundColor: colors.error),
                  onPressed: toolkitLoading || toolkitRemovalBusy(item.id)
                      ? null
                      : () => removeToolkitComponent(item),
                  icon: const Icon(Icons.delete_outline, size: 18),
                  label: Text(removing ? '删除中' : '删除'),
                ),
            ],
          ),
        ],
        _detailsTile(
          key: ValueKey('components-toolkit-details-' + item.id),
          title: '详情',
          children: [
            if (failure.isNotEmpty)
              SelectableText(
                failure,
                style: detailStyle?.copyWith(color: colors.error),
              ),
            if (item.reason.isNotEmpty && item.reason != failure)
              SelectableText(item.reason, style: detailStyle),
            if (item.manifestUrl.isNotEmpty)
              SelectableText(item.manifestUrl, style: detailStyle),
            if (sources is List)
              for (final source in sources)
                SelectableText(
                  source is Map
                      ? '${source['label'] ?? '下载源'}：${source['url'] ?? ''}'
                      : source.toString(),
                  style: detailStyle,
                ),
            if (item.raw['sourceErrors'] is List)
              for (final error in item.raw['sourceErrors'] as List)
                SelectableText(
                  error is Map
                      ? '${error['source'] ?? error['url'] ?? '下载源'}：${error['message'] ?? error['error'] ?? ''}'
                      : error.toString(),
                  style: detailStyle,
                ),
            if (item.builtin) const Text('随应用提供，无需额外下载。'),
            TextButton.icon(
              key: ValueKey('components-toolkit-copy-' + item.id),
              onPressed: () async {
                try {
                  final diagnostic = const JsonEncoder.withIndent('  ').convert({
                    'component': item.raw,
                    if (job != null) 'job': job.raw,
                    if (failure.isNotEmpty) 'error': failure,
                  });
                  await Clipboard.setData(ClipboardData(text: diagnostic));
                  if (mounted) message(context, '已复制组件诊断');
                } catch (error) {
                  if (mounted) message(context, '复制失败：${BridgeCall.readable(error)}');
                }
              },
              icon: const Icon(Icons.copy_outlined, size: 16),
              label: const Text('复制诊断'),
            ),
          ],
        ),
      ]);
  }

  Widget _detailsTile({
    required Key key,
    required String title,
    required List<Widget> children,
  }) {
    final colors = Theme.of(context).colorScheme;
    // A ValueKey is not a PageStorageKey: without these local boundaries the tile's
    // expanded bool shares the page scroll id, which EditableText restores as double.
    return PageStorage(
      key: PageStorageKey<Key>(key),
      bucket: detailsExpansionStorage.putIfAbsent(key, PageStorageBucket.new),
      child: ExpansionTile(
        key: key,
      tilePadding: EdgeInsets.zero,
      childrenPadding: const EdgeInsets.only(bottom: 8),
      minTileHeight: 40,
      shape: const Border(),
      collapsedShape: const Border(),
      iconColor: colors.onSurfaceVariant,
      collapsedIconColor: colors.onSurfaceVariant,
      title: Text(
        title,
        style: TextStyle(fontSize: 12, color: colors.onSurfaceVariant),
      ),
      children: [
        PageStorage(
          bucket: detailsContentStorage.putIfAbsent(key, PageStorageBucket.new),
          child: SizedBox(
            width: double.infinity,
            child: Column(
              crossAxisAlignment: CrossAxisAlignment.start,
              children: children,
            ),
          ),
        ),
      ],
      ),
    );
  }

  /// The title and short badge share one row; descriptions and details have the full width.
  Widget _componentCard(BuildContext context, ComponentEntry item) {
    final colors = Theme.of(context).colorScheme;
    final installed = !item.trimmed && item.removable;
    final stateColor = !item.removable
        ? colors.onSurfaceVariant
        : item.trimmed
        ? colors.tertiary
        : colors.primary;
    return Card(
      key: ValueKey('component-card-' + item.id),
      child: Padding(
        padding: const EdgeInsets.fromLTRB(16, 14, 16, 10),
        child: Column(
          crossAxisAlignment: CrossAxisAlignment.start,
          children: [
            Row(
              children: [
                Icon(_iconOf(item.id), size: 22, color: colors.primary),
                const SizedBox(width: 10),
                Expanded(
                  child: Text(
                    item.name,
                    key: ValueKey('component-name-' + item.id),
                    style: const TextStyle(
                      fontSize: 16,
                      fontWeight: FontWeight.w500,
                    ),
                    maxLines: 2,
                    overflow: TextOverflow.ellipsis,
                  ),
                ),
                const SizedBox(width: 8),
                Container(
                  key: ValueKey('component-state-' + item.id),
                  padding: const EdgeInsets.symmetric(
                    horizontal: 8,
                    vertical: 3,
                  ),
                  decoration: BoxDecoration(
                    borderRadius: BorderRadius.circular(10),
                    border: Border.all(color: stateColor.withValues(alpha: .24)),
                    color: stateColor.withValues(alpha: .07),
                  ),
                  child: Text(
                    componentStateLabel(item),
                    style: TextStyle(fontSize: 11, color: stateColor),
                  ),
                ),
              ],
            ),
            if (componentDescriptionText(item).isNotEmpty)
              Padding(
                padding: const EdgeInsets.only(top: 6),
                child: Text(
                  componentDescriptionText(item),
                  key: ValueKey('component-description-' + item.id),
                  style: const TextStyle(fontSize: 12, height: 1.5),
                ),
              ),
            const SizedBox(height: 10),
            Text(
              componentSizeText(item),
              key: ValueKey('component-size-' + item.id),
              style: const TextStyle(fontSize: 14),
            ),
            if (!item.presentOnDevice)
              const Padding(
                padding: EdgeInsets.only(top: 4),
                child: DegradedLine('本机 App 里没有这些资产（体积按 0 计）'),
              ),
            if (item.note.isNotEmpty)
              Padding(
                padding: const EdgeInsets.only(top: 4),
                child: DefaultTextStyle(
                  style: DefaultTextStyle.of(context).style,
                  maxLines: null,
                  softWrap: true,
                  overflow: TextOverflow.clip,
                  child: Text(
                    item.note,
                    key: ValueKey('component-note-' + item.id),
                    softWrap: true,
                    maxLines: null,
                    overflow: TextOverflow.clip,
                    style: const TextStyle(fontSize: 12, height: 1.5),
                  ),
                ),
              ),
            _detailsTile(
              key: ValueKey('component-details-' + item.id),
              title: '组件详情',
              children: [
                SelectableText(
                  '判据：' + item.pathPattern,
                  key: ValueKey('component-path-' + item.id),
                  style: const TextStyle(fontSize: 12, height: 1.5),
                ),
                if (item.desc.isNotEmpty)
                  Padding(
                    padding: const EdgeInsets.only(top: 6),
                    child: Text(
                      item.desc,
                      style: const TextStyle(fontSize: 12, height: 1.5),
                    ),
                  ),
                const SizedBox(height: 6),
                Text(
                  '${item.entries} 个条目',
                  style: const TextStyle(fontSize: 12),
                ),
                if (item.toggleKey.isNotEmpty)
                  SelectableText(
                    '配置：' + item.toggleKey,
                    style: const TextStyle(fontSize: 12, height: 1.5),
                  ),
              ],
            ),
            if (item.removable)
              Align(
                alignment: Alignment.centerRight,
                child: installed
                    ? OutlinedButton(
                        key: ValueKey('component-action-' + item.id),
                        onPressed: busy || loading
                            ? null
                            : () => toggleComponent(item),
                        child: Text(componentActionLabel(item)),
                      )
                    : FilledButton.tonal(
                        key: ValueKey('component-action-' + item.id),
                        onPressed: busy || loading
                            ? null
                            : () => toggleComponent(item),
                        child: Text(componentActionLabel(item)),
                      ),
              ),
          ],
        ),
      ),
    );
  }

  // ------------------------------------------------------------------
  // 文件形态组件（task-154）的界面：节标题 / 单件卡 / 从 zip 安装卡
  // ------------------------------------------------------------------

  /// 节标题卡：根目录 + 已装计数 + 扫描问题 + 清单读取失败可重试 + 空状态。
  Widget _fileComponentsHeader(BuildContext context) {
    final colors = Theme.of(context).colorScheme;
    final fileData = fileSnapshot;
    final sourceUrls = {
      for (final item in autoSnapshot?.items ?? const <AutoProvisionStatus>[]) ...item.catalogUrls,
      if (!(autoSnapshot?.items.any((item) => item.catalogUrls.isNotEmpty) ?? false)
          && autoSnapshot?.catalogUrl.isNotEmpty == true) autoSnapshot!.catalogUrl,
    };
    return Card(
      key: const ValueKey('components-file-section'),
      child: Padding(
        padding: const EdgeInsets.all(16),
        child: Column(
          crossAxisAlignment: CrossAxisAlignment.start,
          children: [
            if (!widget.unified) Row(
              children: [
                const Icon(Icons.extension_outlined, size: 20),
                const SizedBox(width: 8),
                Expanded(
                  child: Text(
                    '按需下载',
                    style: Theme.of(context).textTheme.titleMedium,
                  ),
                ),
              ],
            ),
            if (!widget.unified) const SizedBox(height: 6),
            if (!widget.unified) const Text(
              'OCR、打包和象棋组件可下载或从 ZIP 安装。打包时会识别脚本引用，'
              '动态加载的组件请在工程配置 components 中声明。',
              style: TextStyle(fontSize: 12),
            ),
            if (fileData != null && fileData.root.isNotEmpty)
              Padding(
                padding: const EdgeInsets.only(top: 6),
                child: Text(
                  '组件根目录：' + fileData.root,
                  key: const ValueKey('components-file-root'),
                  maxLines: 2,
                  overflow: TextOverflow.ellipsis,
                  style: TextStyle(
                    fontSize: 11,
                    color: colors.onSurfaceVariant,
                  ),
                ),
              ),
            // Custom and public sources are both queried; listing this metadata does not query either.
            if (autoSnapshot != null && autoSnapshot!.catalogUrl.isNotEmpty)
              Padding(
                padding: const EdgeInsets.only(top: 4),
                child: Text(
                  (sourceUrls.length > 1 ? '下载源（同时检查）：' : '自动下载源：') + sourceUrls.join('\n'),
                  key: const ValueKey('components-file-auto-catalog'),
                  maxLines: 2,
                  overflow: TextOverflow.ellipsis,
                  style: TextStyle(
                    fontSize: 11,
                    color: colors.onSurfaceVariant,
                  ),
                ),
              ),
            if (autoError != null)
              Padding(
                padding: const EdgeInsets.only(top: 4),
                child: Row(
                  children: [
                    Expanded(
                      child: DegradedLine(
                        '自动下载状态读取失败：' + autoError!,
                        key: const ValueKey('components-file-auto-error'),
                        error: true,
                        maxLines: 3,
                      ),
                    ),
                    TextButton(
                      key: const ValueKey('components-file-auto-retry-read'),
                      onPressed: autoBusy ? null : loadAutoStatus,
                      child: const Text('重试'),
                    ),
                  ],
                ),
              ),
            if (autoActionError != null)
              Padding(
                padding: const EdgeInsets.only(top: 4),
                child: DegradedLine(
                  autoActionError!,
                  key: const ValueKey('components-file-auto-action-error'),
                  error: true,
                  maxLines: 3,
                ),
              ),
            if (fileError != null)
              Padding(
                padding: const EdgeInsets.only(top: 8),
                child: Row(
                  children: [
                    Expanded(
                      child: DegradedLine(
                        '清单读取失败，已保留上次结果：' + fileError!,
                        key: const ValueKey('components-file-error'),
                        error: true,
                        maxLines: 3,
                      ),
                    ),
                    TextButton(
                      key: const ValueKey('components-file-retry'),
                      onPressed: fileBusy || fileLoading ? null : loadFiles,
                      child: const Text('重试'),
                    ),
                  ],
                ),
              ),
            if (fileData == null && fileError == null)
              const Padding(
                padding: EdgeInsets.only(top: 10),
                child: LinearProgressIndicator(),
              ),
            if (fileData != null && visibleFileItems.isEmpty && widget.query.trim().isEmpty)
              const Padding(
                padding: EdgeInsets.only(top: 8),
                child: DegradedLine(
                  '尚未安装组件包，可从 ZIP 安装',
                  key: ValueKey('components-file-empty'),
                ),
              ),
            if (fileData != null && fileData.items.isNotEmpty)
              Padding(
                padding: const EdgeInsets.only(top: 6),
                child: Text(
                  '已安装 ' +
                      fileData.installedCount.toString() +
                      ' / ' +
                      fileData.items.length.toString() +
                      ' 个',
                  key: const ValueKey('components-file-count'),
                  style: TextStyle(fontSize: 12, color: colors.primary),
                ),
              ),
            if (fileData != null && fileData.problems.isNotEmpty)
              Padding(
                padding: const EdgeInsets.only(top: 6),
                child: DegradedLine(
                  '扫描问题：' + fileData.problems.join('；'),
                  key: const ValueKey('components-file-problems'),
                  maxLines: 4,
                ),
              ),
            if (fileData != null && fileData.ignored.isNotEmpty)
              Padding(
                padding: const EdgeInsets.only(top: 4),
                child: DegradedLine(
                  '已跳过安装临时/回收目录：' + fileData.ignored.join('、'),
                  key: const ValueKey('components-file-ignored'),
                  maxLines: 2,
                ),
              ),
          ],
        ),
      ),
    );
  }

  /// 单个文件形态组件卡：状态徽标 + 版本/目录/大小 + 模板摘要 + 未装点名原因 + 停用按钮。
  Future<void> _showZipInstaller() async {
    // Include the toolkit rows in the scroll extent before targeting the footer.
    if (_deferToolkit && componentCategory == 'all') {
      _requestToolkitIfNeeded();
      await _initialToolkitRead;
      if (!mounted || !widget.active) return;
      await WidgetsBinding.instance.endOfFrame;
      if (!mounted || !widget.active) return;
    }
    final target = zipInstallAnchor.currentContext;
    if (target == null) return;
    final scrollable = Scrollable.of(target);
    final position = scrollable.position;
    if (widget.asSliver) {
      // Mixed-height rows keep changing the estimated scroll extent until
      // SliverList lays out the tail. Scroll once, then use the updated extent
      // after layout. Never continue across a tab change or a user drag.
      bool stillActive() => mounted && widget.active && target.mounted &&
          scrollable.mounted && scrollable.position == position &&
          !position.isScrollingNotifier.value;
      final end = position.maxScrollExtent;
      await position.animateTo(end,
          duration: const Duration(milliseconds: 250), curve: Curves.easeOutCubic);
      await WidgetsBinding.instance.endOfFrame;
      if (!stillActive() || position.pixels + 1 < end.clamp(0.0, position.maxScrollExtent)) return;
      for (var pass = 0; pass < 4 && position.extentAfter >= 1; pass++) {
        position.jumpTo(position.maxScrollExtent);
        await WidgetsBinding.instance.endOfFrame;
        if (!stillActive()) return;
      }
    }
    await position.ensureVisible(target.findRenderObject()!,
        alignment: .1,
        duration: widget.asSliver ? Duration.zero : const Duration(milliseconds: 250));
  }

  Widget _fileComponentCard(BuildContext context, FileComponentEntry item) {
    final colors = Theme.of(context).colorScheme;
    final auto = autoSnapshot?.itemOf(item.id);
    final stateColor = item.installed
        ? AppTheme.successFor(colors.brightness == Brightness.dark)
        : colors.onSurfaceVariant;
    final meta = fileComponentSummaryMeta(item);
    final hint = fileComponentSummaryHint(item, auto);
    final percent = auto == null ? null : provisionPercentOf(auto);
    return _ComponentCard(
      key: ValueKey('components-file-card-' + item.id),
      icon: Icon(_fileIconOf(item.id), size: 22, color: colors.onPrimaryContainer),
      title: widget.unified ? unifiedComponentName(item) : item.displayName,
      titleKey: ValueKey('components-file-name-' + item.id),
      identity: '',
      state: fileComponentStateLabel(item),
      stateKey: ValueKey('components-file-state-' + item.id),
      stateColor: stateColor,
      children: [
        if (meta.isNotEmpty)
          Text(
            meta,
            key: ValueKey('components-file-summary-meta-' + item.id),
            style: Theme.of(context).textTheme.bodySmall?.copyWith(
                  color: colors.onSurfaceVariant,
                ),
          ),
        if (hint.isNotEmpty)
          DegradedLine(
            hint,
            key: ValueKey('components-file-hint-' + item.id),
            error: fileComponentHasDownloadError(auto),
            maxLines: 2,
          ),
        if (auto?.isBusy == true) Padding(
          padding: const EdgeInsets.only(top: 6),
          child: LinearProgressIndicator(
            key: ValueKey('components-file-auto-progress-' + item.id),
            value: percent == null ? null : percent / 100)),
        const SizedBox(height: 4),
        Wrap(spacing: 6, runSpacing: 2, crossAxisAlignment: WrapCrossAlignment.center, children: [
          if (item.id == 'privilege-adb') TextButton.icon(
            icon: const Icon(Icons.security, size: 18), label: const Text('配对与启动'),
            onPressed: () => Navigator.of(context).push(MaterialPageRoute<void>(
              builder: (_) => const PrivilegePage()))),
          if (!item.installed) TextButton(
            key: ValueKey('components-file-local-install-' + item.id),
            onPressed: _showZipInstaller,
            child: const Text('从 ZIP 安装')),
          if (auto != null) FilledButton.tonal(
            key: ValueKey('components-file-auto-retry-' + item.id),
            style: FilledButton.styleFrom(
              backgroundColor: colors.secondaryContainer,
              foregroundColor: colors.onSecondaryContainer,
            ),
            // Ready components use the same explicit catalogue recheck as a retry.
            // Merely reading status must never trigger downloads or upgrades.
            onPressed: !autoBusy && !fileBusy &&
                (auto.state == provisionStateReady || provisionRetryEnabled(auto))
                ? () => retryAutoDownload(item.id) : null,
            child: Text(auto.isBusy || (autoBusy && autoActionId == item.id)
                ? '处理中'
                : auto.state == provisionStateReady ? '检查更新' : provisionRetryText(auto))),
          if (item.installed) TextButton(
            key: ValueKey('components-file-deactivate-' + item.id),
            onPressed: fileBusy || fileLoading ? null : () => deactivateFileComponent(item),
            child: const Text('停用')),
          if (item.hasLocalFiles) TextButton.icon(
            key: ValueKey('components-file-remove-' + item.id),
            style: TextButton.styleFrom(foregroundColor: colors.error),
            onPressed: fileRemovalBusy(item.id) ? null : () => removeFileComponent(item),
            icon: const Icon(Icons.delete_outline, size: 18), label: const Text('删除')),
        ]),
        _detailsTile(
          key: ValueKey('components-file-details-' + item.id),
          title: '技术详情',
          children: [Builder(builder: (context) => _fileTechnicalDetails(context, item))],
        ),
      ],
    );
  }

  Widget _fileTechnicalDetails(BuildContext context, FileComponentEntry item) {
    final colors = Theme.of(context).colorScheme;
    final templateText = fileComponentTemplateText(item);
    final auto = autoSnapshot?.itemOf(item.id);
    String copyText() => [
      '组件：' + item.displayName, 'ID：' + item.id,
      fileComponentVersionText(item), '目录：' + item.dir,
      fileComponentSizeText(item), 'ABI：' + item.abi,
      if (templateText.isNotEmpty) templateText,
      if (item.pendingUpgrade.isNotEmpty) '待生效版本：' + item.pendingUpgrade,
      '旧版本占用：' + sizeTextOf(item.totalBytes),
      if (!item.installed) fileComponentReasonText(item),
      if (item.note.isNotEmpty) item.note,
      if (auto != null) ...[
        '自动下载状态：' + auto.state, provisionDetailText(auto),
        provisionWarningsText(auto), '下载目录：' + auto.dir,
        '临时文件：' + auto.partial, '触发来源：' + auto.trigger,
        if (auto.selectedSource.isNotEmpty) '本次来源：' + auto.selectedSource,
        if (auto.catalogUrls.isNotEmpty) '检查源：' + auto.catalogUrls.join('、'),
      ],
    ].where((line) => line.isNotEmpty).join('\n');
    return Column(
      crossAxisAlignment: CrossAxisAlignment.start,
      children: [
        TextButton.icon(
          key: ValueKey('components-file-copy-' + item.id),
          onPressed: () async {
            await Clipboard.setData(ClipboardData(text: copyText()));
            if (mounted) message(context, '已复制组件详情');
          },
          icon: const Icon(Icons.copy_outlined, size: 16),
          label: const Text('复制详情')),
        Text('ID：' + item.id + (item.abi.isEmpty ? '' : ' · ABI ' + item.abi)),
        if (auto?.selectedSource.isNotEmpty == true) SelectableText('本次来源：${auto!.selectedSource}'),
            Text(
              fileComponentVersionText(item),
              key: ValueKey('components-file-version-' + item.id),
              style: const TextStyle(fontSize: 13),
            ),
            const SizedBox(height: 2),
            Text(
              '目录：' + (item.dir.isEmpty ? '（未知）' : item.dir),
              key: ValueKey('components-file-dir-' + item.id),
              style: TextStyle(
                fontSize: 11,
                color: colors.onSurfaceVariant,
              ),
            ),
            const SizedBox(height: 2),
            Text(
              fileComponentSizeText(item) +
                  (item.abi.isEmpty ? '' : ' · ABI ' + item.abi),
              key: ValueKey('components-file-size-' + item.id),
              style: const TextStyle(fontSize: 12),
            ),
            if (templateText.isNotEmpty)
              Padding(
                padding: const EdgeInsets.only(top: 4),
                child: DegradedLine(
                  templateText,
                  key: ValueKey('components-file-template-' + item.id),
                ),
              ),
            if (item.hasPendingUpgrade)
              Padding(
                padding: const EdgeInsets.only(top: 4),
                child: DegradedLine(
                  '新版本 ' + item.pendingUpgrade + ' 已下载，重启 App 后生效',
                  key: ValueKey('components-file-pending-' + item.id),
                ),
              ),
            if (!item.installed && item.totalBytes > 0)
              Padding(
                padding: const EdgeInsets.only(top: 4),
                child: DegradedLine(
                  '磁盘上还有旧版本占用 ' +
                      sizeTextOf(item.totalBytes) +
                      '（下次启动 App 时 GC 回收）',
                  key: ValueKey('components-file-leftover-' + item.id),
                ),
              ),
            if (!item.installed)
              Padding(
                padding: const EdgeInsets.only(top: 4),
                child: DegradedLine(
                  '未装原因：' + fileComponentReasonText(item),
                  key: ValueKey('components-file-reason-' + item.id),
                  error: true,
                ),
              ),
            // w16 提示：note 已是「有证据的结论」（为什么 0 字节 / 为什么没 active /
            // 有 N 个旧版本可回收多少 MiB），未装行与 lastError 互补 ⇒ 只要有就原样显示。
            if (item.note.isNotEmpty)
              Padding(
                padding: const EdgeInsets.only(top: 4),
                child: DegradedLine(
                  item.note,
                  key: ValueKey('components-file-note-' + item.id),
                ),
              ),
            // task-156：自动下载状态（进度/已就绪版本/[CODE]+重试），数据全部来自 componentsAutoStatus
            ..._autoStatusWidgets(context, item, diagnosticsOnly: true),
      ],
    );
  }

  /// 自动下载状态那几行（task-156）：进度条 + 一句话 + [重试下载]。
  ///
  /// 数据**全部来自宿主**（{@code componentsAutoStatus} → ComponentAutoProvisioner.Status）；页面只决定显示哪些行：
  ///   · downloading / installing ⇒ 进度条（percent 未知就走不确定进度条）+ 一句话；
  ///   · ready ⇒ 已就绪 + 版本号（「装好了」这件事已由上面的徽标表达，这里补的是**自动下载**的口径）；
  ///   · idle + code ⇒ 灰字（瞬态失败，约 N 秒后可重试）+ 重试按钮；
  ///   · failed ⇒ 红字 [CODE] + hint + 重试按钮（宿主播 retriable=false 时按钮禁用并写「不可重试」）；
  ///   · 从未尝试 ⇒ 一句「首次使用 $ocr 时后台下载」+ [立即下载]。
  ///
  /// 没有该 id 的状态（老桥/目录还没建）就**一行都不画** —— 不编造、不假装 idle 是「正常」。
  List<Widget> _autoStatusWidgets(
    BuildContext context,
    FileComponentEntry item, {
    bool diagnosticsOnly = false,
  }) {
    final colors = Theme.of(context).colorScheme;
    final auto = autoSnapshot?.itemOf(item.id);
    final widgets = <Widget>[];
    if (auto == null) return widgets;
    final percent = provisionPercentOf(auto);
    if (auto.isBusy && !diagnosticsOnly) {
      widgets.add(
        Padding(
          padding: const EdgeInsets.only(top: 6),
          child: LinearProgressIndicator(
            key: ValueKey('components-file-auto-progress-' + item.id),
            value: percent == null ? null : percent / 100,
            color: colors.primary,
          ),
        ),
      );
    }
    widgets.add(
      Padding(
        padding: const EdgeInsets.only(top: 4),
        child: DegradedLine(
          provisionDetailText(auto),
          key: ValueKey('components-file-auto-' + item.id),
          error: auto.state == provisionStateFailed,
          maxLines: diagnosticsOnly ? null : 4,
        ),
      ),
    );
    final warnings = provisionWarningsText(auto);
    if (warnings.isNotEmpty) {
      widgets.add(
        Padding(
          padding: const EdgeInsets.only(top: 4),
          child: DegradedLine(
            warnings,
            key: ValueKey('components-file-auto-warnings-' + item.id),
            maxLines: diagnosticsOnly ? null : 3,
          ),
        ),
      );
    }
    if (auto.state != provisionStateReady && !diagnosticsOnly) {
      final enabled = !autoBusy && provisionRetryEnabled(auto);
      widgets.add(
        Padding(
          padding: const EdgeInsets.only(top: 2),
          child: Wrap(
            spacing: 8,
            alignment: WrapAlignment.spaceBetween,
            crossAxisAlignment: WrapCrossAlignment.center,
            children: [
              Text(
                auto.isBusy
                    ? '正在后台处理，可以离开本页'
                    : auto.retriable
                    ? '可手动重新下载'
                    : '请先按上方提示处理',
                style: TextStyle(fontSize: 12, color: colors.onSurfaceVariant),
              ),
              OutlinedButton(
                key: ValueKey('components-file-auto-retry-' + item.id),
                onPressed: enabled ? () => retryAutoDownload(item.id) : null,
                child: Text(
                  provisionRetryText(auto),
                  style: const TextStyle(fontSize: 12),
                ),
              ),
            ],
          ),
        ),
      );
    }
    return widgets;
  }

  /// 「从 zip 安装」卡：路径输入框（本机没有可复用的文件选择器 ⇒ 填路径）+ 可选 id + replace。
  Widget _fileInstallCard(BuildContext context) {
    final colors = Theme.of(context).colorScheme;
    return Card(
      key: const ValueKey('components-file-install-card'),
      child: Padding(
        padding: const EdgeInsets.fromLTRB(16, 14, 16, 12),
        child: Column(
          crossAxisAlignment: CrossAxisAlignment.start,
          children: [
            Text('从 zip 安装', style: Theme.of(context).textTheme.titleMedium),
            const SizedBox(height: 6),
            const Text(
              '填组件包的绝对路径（.zip）。安装由宿主校验：清单、ABI、逐文件 SHA-256。',
              style: TextStyle(fontSize: 12),
            ),
            const SizedBox(height: 8),
            TextField(
              key: const ValueKey('components-file-zip'),
              controller: zipPath,
              enabled: !fileBusy && !fileLoading,
              decoration: const InputDecoration(
                labelText: '组件包路径（.zip）',
                hintText: '/sdcard/Download/ocr-component.zip',
                border: OutlineInputBorder(),
              ),
            ),
            ValueListenableBuilder<TextEditingValue>(
              valueListenable: zipPath,
              builder: (context, value, child) {
                final path = value.text.trim();
                final invalid = path.isEmpty ? null : componentZipPathError(path);
                if (invalid == null) return const SizedBox.shrink();
                return Padding(
                  padding: const EdgeInsets.only(top: 4),
                  child: DegradedLine(
                    invalid,
                    key: const ValueKey('components-file-zip-error'),
                    error: true,
                    maxLines: 3,
                  ),
                );
              },
            ),
            const SizedBox(height: 8),
            TextField(
              key: const ValueKey('components-file-id'),
              controller: expectedId,
              enabled: !fileBusy && !fileLoading,
              decoration: const InputDecoration(
                labelText: '组件 id（可留空）',
                hintText: '留空 = 以组件包自带 id 为准',
                border: OutlineInputBorder(),
              ),
            ),
            CheckboxListTile(
              key: const ValueKey('components-file-replace'),
              contentPadding: EdgeInsets.zero,
              dense: true,
              value: replaceExisting,
              onChanged: fileBusy || fileLoading
                  ? null
                  : (value) => setState(() => replaceExisting = value == true),
              title: const Text(
                '覆盖同版本安装（replace）',
                style: TextStyle(fontSize: 13),
              ),
              subtitle: const Text(
                '默认保留已安装的同版本组件。已加载的原生库无法卸载，升级请使用更高版本。',
                style: TextStyle(fontSize: 11),
              ),
            ),
            const SizedBox(height: 4),
            Wrap(
              spacing: 8,
              alignment: WrapAlignment.spaceBetween,
              crossAxisAlignment: WrapCrossAlignment.center,
              children: [
                Text(
                  '安装后自动刷新列表',
                  style: TextStyle(fontSize: 12, color: colors.onSurfaceVariant),
                ),
                FilledButton.icon(
                  key: const ValueKey('components-file-install'),
                  onPressed: fileBusy || fileLoading ? null : installFromZip,
                  icon: const Icon(Icons.archive_outlined, size: 18),
                  label: const Text('从 zip 安装'),
                ),
              ],
            ),
            if (fileBusy)
              const Padding(
                padding: EdgeInsets.only(top: 8),
                child: LinearProgressIndicator(),
              ),
            if (fileActionError != null)
              Padding(
                padding: const EdgeInsets.only(top: 8),
                child: DegradedLine(
                  '上次操作失败：' + fileActionError!,
                  key: const ValueKey('components-file-action-error'),
                  error: true,
                  maxLines: 4,
                ),
              ),
            if (fileActionNote != null)
              Padding(
                padding: const EdgeInsets.only(top: 8),
                child: DegradedLine(
                  fileActionNote!,
                  key: const ValueKey('components-file-action-note'),
                  maxLines: 5,
                ),
              ),
          ],
        ),
      ),
    );
  }

  IconData _fileIconOf(String id) {
    switch (id) {
      case 'ocr':
        return Icons.document_scanner_outlined;
      case 'apkbuilder':
      case 'apkbuild':
      case 'apk-build':
        return Icons.inventory_2_outlined;
      case 'apk-template':
        return Icons.android_outlined;
      case 'yolo-sample':
        return Icons.center_focus_strong_outlined;
      case 'ffmpeg':
        return Icons.movie_filter_outlined;
      case 'xiangqi':
        return Icons.sports_esports_outlined;
      default:
        return Icons.extension_outlined;
    }
  }

  IconData _iconOf(String id) {
    switch (id) {
      case 'ocr':
        return Icons.document_scanner_outlined;
      case 'opencv':
        return Icons.image_outlined;
      case 'nodejs':
        return Icons.terminal_rounded;
      case 'template':
        return Icons.inbox_outlined;
      default:
        return Icons.widgets_outlined;
    }
  }
}

/// A file component with explicit installation, deactivation and details.
class _ComponentCard extends StatelessWidget {
  const _ComponentCard({
    super.key,
    required this.icon,
    required this.title,
    required this.identity,
    required this.state,
    required this.stateColor,
    required this.children,
    this.titleKey,
    this.stateKey,
  });

  final Widget icon;
  final String title, identity, state;
  final Color stateColor;
  final List<Widget> children;
  final Key? titleKey, stateKey;

  @override
  Widget build(BuildContext context) {
    final theme = Theme.of(context);
    return Card(
      margin: const EdgeInsets.only(bottom: 8),
      clipBehavior: Clip.antiAlias,
      child: Padding(
        padding: const EdgeInsets.fromLTRB(16, 12, 16, 8),
        child: Column(
          crossAxisAlignment: CrossAxisAlignment.start,
          children: [
            Row(
              children: [
                Container(
                  width: 36,
                  height: 36,
                  alignment: Alignment.center,
                  decoration: BoxDecoration(
                    borderRadius: BorderRadius.circular(10),
                    color: theme.colorScheme.primaryContainer,
                  ),
                  child: icon,
                ),
                const SizedBox(width: 10),
                Expanded(
                  child: Column(
                    crossAxisAlignment: CrossAxisAlignment.start,
                    children: [
                      Text(
                        title,
                        key: titleKey,
                        style: theme.textTheme.titleSmall
                            ?.copyWith(fontWeight: FontWeight.w600),
                      ),
                      if (identity.isNotEmpty)
                        Text(
                          identity,
                          maxLines: 2,
                          overflow: TextOverflow.ellipsis,
                          style: theme.textTheme.labelSmall?.copyWith(
                            color: theme.colorScheme.onSurfaceVariant,
                          ),
                        ),
                    ],
                  ),
                ),
                const SizedBox(width: 8),
                ConstrainedBox(
                  constraints: const BoxConstraints(maxWidth: 112),
                  child: Container(
                    key: stateKey,
                    padding: const EdgeInsets.symmetric(horizontal: 8, vertical: 3),
                    decoration: BoxDecoration(
                      borderRadius: BorderRadius.circular(10),
                      border: Border.all(color: stateColor.withValues(alpha: .24)),
                      color: stateColor.withValues(alpha: .07),
                    ),
                    child: Text(
                      state,
                      maxLines: 2,
                      overflow: TextOverflow.ellipsis,
                      style: theme.textTheme.labelSmall?.copyWith(color: stateColor),
                    ),
                  ),
                ),
              ],
            ),
            const SizedBox(height: 8),
            ...children,
          ],
        ),
      ),
    );
  }
}
