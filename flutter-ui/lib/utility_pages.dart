part of 'main.dart';

final logRouteObserver = RouteObserver<ModalRoute<dynamic>>();

SystemUiOverlayStyle utilitySystemBars(BuildContext context) {
  final dark = Theme.of(context).brightness == Brightness.dark;
  return GlassBackground.systemBarsFor(dark, transparentStatusBar: true);
}

/// 一条日志。对齐原版 `FileConsoleView$MutableLogItem`：
/// 它存的**不是原始行**，而是重拼过的 `时间戳/级别缩写: 正文`，
/// 以及解析不出的后续行（堆栈）用 `appendln` 并进来的追加内容。
class LogItem {
  LogItem(this.text, this.level);
  String text;
  final String? level;
}

/// 任务维度日志读到的一份运行日志文件内容。
class _TaskLogFile {
  _TaskLogFile(this.text);
  final String text;
}

/// 原版 LOG_PATTERN，逐字照抄（Pro log4j 格式：yyyy-MM-dd HH:mm:ss.SSS/INFO: 正文）。
final _logPattern =
    RegExp(r'^(\d+)-(\d+)-(\d+) (\d+):(\d+):(\d+).(\d+)/([A-Z]+): (.*)$');

/// FusionIDE 引擎自己写的运行日志（ScriptRunLog）格式：
/// `15:30:12.123 [I] 正文` —— 没有年月日、级别是 [短写]。
///
/// 之前 Flutter 日志页只认上面的 Pro log4j 格式，:script 进程写出的每一行都匹配不上，
/// 按「匹配不上且没有上一条就丢弃」的规则整篇被丢空 → 页面空白、无错误文字。
final _scriptLogPattern =
    RegExp(r'^(\d{2}):(\d{2}):(\d{2})\.(\d{3}) \[([A-Z])\] (.*)$');
final _consoleLogPattern =
    RegExp(r'^(\d{2}):(\d{2}):(\d{2})\.(\d{3})/([VDIWEA]): (.*)$');
final _displayLogPrefix = RegExp(r'^[^\n]*?/[VDIWEA]: ');
Map<String, Color> _nativeLogDark = {};
Map<String, Color> _nativeLogLight = {};

/// log4j 承认的长写级别。
const _longLevels = <String>{
  'TRACE',
  'DEBUG',
  'INFO',
  'WARN',
  'ERROR',
  'FATAL'
};

/// 原版 parseLevel 额外承认的短写。二者都映射到长写再上色。
const _shortLevels = <String, String>{
  'V': 'TRACE',
  'D': 'DEBUG',
  'I': 'INFO',
  'W': 'WARN',
  'E': 'ERROR',
  'A': 'FATAL',
};

/// 原版 FileConsoleViewKt.toShortString。
const _levelShort = <String, String>{
  'TRACE': 'V',
  'DEBUG': 'D',
  'INFO': 'I',
  'WARN': 'W',
  'ERROR': 'E',
  'FATAL': 'A',
};

/// 日志面板与工作区共用背景、文本和操作色。等级色优先使用宿主
/// ConsoleLogStyle，与编辑器和悬浮日志一致，旧宿主使用相同的默认值。
class LogPalette {
  final bool dark;
  final Color background;
  final Color bodyText;
  final Color trace;
  final Color debug;
  final Color info;
  final Color warn;
  final Color error;
  final Color fatal;
  final Color rawText;
  final Color timestamp;
  final Color secondaryText;
  final Color errorText;
  final Color divider;
  final Color searchHighlightBackground;
  final Color searchHighlightForeground;
  final Color refreshIndicator;
  final Color refreshBackground;
  final Color selectionColor;
  final Color cursorColor;

  const LogPalette({
    required this.dark,
    required this.background,
    required this.bodyText,
    required this.trace,
    required this.debug,
    required this.info,
    required this.warn,
    required this.error,
    required this.fatal,
    required this.rawText,
    required this.timestamp,
    required this.secondaryText,
    required this.errorText,
    required this.divider,
    required this.searchHighlightBackground,
    required this.searchHighlightForeground,
    required this.refreshIndicator,
    required this.refreshBackground,
    required this.selectionColor,
    required this.cursorColor,
  });

  /// 等级行颜色；RAW/未识别行（level==null）用 rawText。
  Color levelColor(String? level) {
    final shared = (dark ? _nativeLogDark : _nativeLogLight)[level];
    if (shared != null) return shared;
    switch (level) {
      case 'TRACE':
        return trace;
      case 'DEBUG':
        return debug;
      case 'INFO':
        return info;
      case 'WARN':
        return warn;
      case 'ERROR':
        return error;
      case 'FATAL':
        return fatal;
      default:
        return rawText;
    }
  }

  /// 跟随 App 主题选调色板（Theme.of 依赖保证换主题时 LogPage 立即重建配色）。
  static LogPalette of(BuildContext context) =>
      Theme.of(context).brightness == Brightness.dark
          ? logPaletteDark
          : logPaletteLight;
}

final logPaletteDark = _logPalette(const WorkspacePalette(true));
final logPaletteLight = _logPalette(const WorkspacePalette(false));

LogPalette _logPalette(WorkspacePalette colors) {
  final dark = colors.dark;
  return LogPalette(
    dark: dark,
    background: colors.sheet,
    bodyText: colors.ink,
    trace: colors.muted,
    debug: colors.ink,
    info: dark ? const Color(0xff83d9b6) : const Color(0xff166448),
    warn: dark ? const Color(0xffffcf81) : const Color(0xff924809),
    error: dark ? const Color(0xffff969e) : const Color(0xffad223a),
    fatal: dark ? const Color(0xffffaa83) : const Color(0xff961527),
    rawText: colors.muted,
    timestamp: colors.date,
    secondaryText: colors.muted,
    errorText: colors.error,
    divider: colors.hairline,
    searchHighlightBackground: dark ? const Color(0xffffd54f) : const Color(0xffffe082),
    searchHighlightForeground: const WorkspacePalette(false).ink,
    refreshIndicator: colors.accent,
    refreshBackground: colors.panel,
    selectionColor: colors.accent.withValues(alpha: dark ? .30 : .19),
    cursorColor: colors.accent,
  );
}

/// Pro ConsoleActions.logLevels / FileConsoleViewKt.toAndroidLogString：
/// 共 6 档（TRACE/DEBUG/INFO/WARN/ERROR/FATAL），UI 文案
/// Verbose/Debug/Info/Warn/Error/Assert（log4j FATAL 在 Android 显示为 Assert）。
/// Pro 默认 TRACE（等价「全部」，过滤语义 level.isGreaterOrEqual(selected)）；
/// log4j 的 ALL/OFF 不在日志页 UI 里（task-24 已勘误：不是八档）。
const logLevelNames = <String, String>{
  'TRACE': 'Verbose',
  'DEBUG': 'Debug',
  'INFO': 'Info',
  'WARN': 'Warn',
  'ERROR': 'Error',
  'FATAL': 'Assert',
};

String logLevelLabel(String? level) =>
    level == null ? logLevelNames['TRACE']! : (logLevelNames[level] ?? level);

/// 级别高低，用于「显示 X 及以上」过滤（原版 isGreaterOrEqual）。
const logLevelOrder = <String, int>{
  'TRACE': 0,
  'DEBUG': 1,
  'INFO': 2,
  'WARN': 3,
  'ERROR': 4,
  'FATAL': 5,
};

/// 原版 console_max_log_count 默认 10000（最小 256）。
const logMaxLines = 10000;

/// 原版 console_initial_read_file_size 默认 256 KB（最小 4 KB）。
const logWindowBytes = 256 * 1024;

/// reverse 列表里 offset≈0 就是最新一行；小于该阈值视为仍跟随最新日志。
const double _logFollowThreshold = 24;

/// 照着原版 addLog + parseLog 把一段日志文本切成要显示的条目。
///
/// 三条规则，全部来自 smali：
/// 1. 能匹配 LOG_PATTERN **且**级别被承认 → 新建一条，文字是
///    `时间戳/级别缩写: 正文`，时间戳取 `substring(start(2), end(7))`（**不含年份**）；
/// 2. 匹配不上、或级别不认识的 → 并入**上一条**（堆栈续行）；
/// 3. 没有上一条可并 → 保留非空的原始行。
List<LogItem> parseLogItems(String text) => _appendLogItems(const [], text);

List<LogItem> _appendLogItems(List<LogItem> previous, String text) {
  final items = List<LogItem>.of(previous);
  StringBuffer? continuation;
  void flushContinuation() {
    final pending = continuation;
    if (pending == null) return;
    // 不改动上一帧的条目，长堆栈一次拼接。
    items.last = LogItem(pending.toString(), items.last.level);
    continuation = null;
  }

  for (final raw in text.split('\n')) {
    // 原版用 RandomAccessFile.readLine()：**只去掉行终止符**，保留行内和行尾空格。
    // 这里绝不能 trimRight —— 消息为空的记录（`.../TRACE: `）去掉尾空格后
    // 就不匹配 `: ` 了，会被误判成续行而原样显示。
    final line = raw.endsWith('\r') ? raw.substring(0, raw.length - 1) : raw;

    // 格式①：Pro log4j（yyyy-MM-dd HH:mm:ss.SSS/INFO: 正文）。
    final pro = _logPattern.firstMatch(line);
    if (pro != null) {
      final levelText = pro.group(8)!;
      final level =
          _longLevels.contains(levelText) ? levelText : _shortLevels[levelText];
      if (level != null) {
        // 原版取 line.substring(start(2), end(7))：从"月"开头到"毫秒"结尾，
        // 也就是**去掉年份、到级别之前为止**。Dart 的 Match 没有按组取下标的
        // 方法（start(2) 是 Java API），所以用等价写法：砍掉第一个 '-' 之前
        // 的部分，再截到 `/{级别}: ` 之前。
        final noYear = line.substring(line.indexOf('-') + 1);
        final marker = '/$levelText: ';
        final cut = noYear.indexOf(marker);
        final stamp = cut >= 0 ? noYear.substring(0, cut) : noYear;
        final body = pro.group(9) ?? '';
        flushContinuation();
        items.add(LogItem('$stamp/${_levelShort[level]}: $body', level));
        continue;
      }
    }

    // 格式②：本项目 ScriptRunLog（HH:mm:ss.SSS [I] 正文），即 :script 进程写出的格式。
    final script = _scriptLogPattern.firstMatch(line) ?? _consoleLogPattern.firstMatch(line);
    if (script != null) {
      final short = script.group(5)!;
      final level = _shortLevels[short];
      if (level != null) {
        final stamp = '${script.group(1)}:${script.group(2)}:${script.group(3)}'
            '.${script.group(4)}';
        final body = script.group(6) ?? '';
        flushContinuation();
        items.add(LogItem('$stamp/$short: $body', level));
        continue;
      }
    }

    // 其余行（堆栈续行、文件头/尾分隔线）：有上一条就并进去；**没有上一条时保留为
    // 普通行**（灰色、级别未知）。旧实现直接丢弃，导致整份格式不认识的日志整页空白。
    if (items.isNotEmpty) {
      final buffer = continuation ??= StringBuffer(items.last.text);
      buffer..writeln()..write(line);
    } else if (line.trim().isNotEmpty) {
      items.add(LogItem(line, null));
    }
  }
  flushContinuation();
  return items;
}

class LogPage extends StatefulWidget {
  /// 任务入口只订阅该 token，普通入口显示全部日志。无输出时读取对应的运行日志文件。
  final String? token;

  /// 脚本名/任务名：标题与「回退运行日志文件」时按文件名匹配用；仅 [token] 非空时生效。
  final String? name;

  const LogPage({Key? key, this.token, this.name}) : super(key: key);
  @override
  State<LogPage> createState() => _LogPageState();
}

/// 主入口与任务入口共用一条日志流。文件仅在无输出时用作回退，清空不删除文件。
class _LogPageState extends State<LogPage>
    with WidgetsBindingObserver, RouteAware {
  String? error;
  bool foreground = true, currentRoute = false;
  int observationEpoch = 0;
  final _reads = BridgeReadScope();
  Timer? timer;
  StreamSubscription<dynamic>? logSubscription;
  ModalRoute<dynamic>? route;
  final scroll = ScrollController();
  final searchInput = TextEditingController();

  /// 是否跟随最新日志：reverse 列表 offset=0 时新行自然停在底部；
  /// 用户上翻后不再抢滚动，改由右下角按钮提示“有新日志/回到最新”。
  bool followTail = true;
  bool unseenLogs = false;

  /// 非空 = 任务维度日志（任务页「查看日志」）：只显示该 token 的统一实时流。
  String? get taskToken {
    final value = widget.token;
    return (value == null || value.isEmpty) ? null : value;
  }

  bool get taskMode => taskToken != null;

  String liveText = '';

  /// 实时流增量位置：liveLogs 返回的 version，下次作为 since 传回。
  int liveVersion = 0;
  int? liveGeneration;
  bool clearingLive = false;
  bool taskLiveCleared = false;

  /// 当前显示的是「回退的历史运行日志文件」而不是实时行。
  bool liveShowingFile = false;

  /// 用户点过「清空显示」：实时流暂时没有新行时不要立刻把回退文件又刷回来。
  bool liveSuppressFallback = false;

  /// 内容相同但来源从文件变成了任务流时也要更新显示。
  bool appliedShowingFile = false;
  Future<void>? liveReading;

  /// 合并当前请求期间的增量通知。
  bool liveReread = false;
  bool refreshPending = false;

  List<LogItem> allLines = const [];
  /// 解析结果缓存。必须在数据变化时算一次，而不是每次 build 都算。
  List<LogItem> parsed = const [];

  /// 缓存对应的原始文本，用来判断要不要重算。
  String parsedFrom = '';

  /// 缓存对应的级别过滤值。
  String? parsedFilter;

  /// 搜索关键字（原版 ConsoleActions.setUpSearchMenuItem）。null = 不搜索。
  String? searchText;

  /// 搜索框是否展开（Pro 是 Toolbar 里的 SearchView，这里替换 AppBar 标题）。
  bool searching = false;

  /// 缓存对应的搜索关键字。
  String? parsedSearch;

  /// 级别过滤：null = 全部（Pro 默认 TRACE=Verbose）；否则显示该级别及以上。
  String? levelFilter;

  // RouteAware can run before Navigator updates isCurrent. Use the live route
  // value so an early cached false cannot leave an on-screen log page frozen.
  bool get observing => foreground && (route?.isCurrent ?? currentRoute);

  @override
  void initState() {
    super.initState();
    WidgetsBinding.instance.addObserver(this);
    scroll.addListener(_onLogScroll);
    logSubscription = LocalBridge.logEvents.listen((event) {
      if (!mounted || !observing || clearingLive) return;
      if (event is Map && event['version'] == liveVersion &&
          event['generation'] == liveGeneration) return;
      if (liveReading != null) liveReread = true;
      else loadLive();
    }, onError: (Object error) {
      // Older hosts keep working through the bounded fallback timer.
    });
    loadLogAppearance();
    final lifecycle = WidgetsBinding.instance.lifecycleState;
    foreground = lifecycle != AppLifecycleState.paused && lifecycle != AppLifecycleState.detached;
    // 首帧后兜底：正常路径是 didChangeDependencies -> routeVisibility -> observe -> load；
    // 但如果 RouteAware/生命周期事件晚到或当前 route 判定瞬间不 current，旧实现会一直停在
    // 「无内容也无错误」的空白页（刷新按钮也会被 observing 挡住）。这里再主动触发一次，
    // 必要时（仍不可观测）强制读一次，保证首次进入一定有结果或明确错误。
    WidgetsBinding.instance.addPostFrameCallback((_) {
      if (!mounted) return;
      observe();
      if (!observing && !loaded) {
        loadLive(fresh: true, force: true);
      }
    });
  }

  @override
  void didChangeDependencies() {
    super.didChangeDependencies();
    final next = ModalRoute.of(context);
    if (!identical(route, next)) {
      logRouteObserver.unsubscribe(this);
      route = next;
      if (next != null) logRouteObserver.subscribe(this, next);
    }
    routeVisibility();
  }

  void routeVisibility() {
    final active = route?.isCurrent ?? true;
    if (active != currentRoute) {
      currentRoute = active;
      observe();
    }
  }

  @override
  void didPush() => routeVisibility();
  @override
  void didPushNext() => routeVisibility();
  @override
  void didPopNext() => routeVisibility();
  @override
  void didPop() {
    currentRoute = false;
    observe();
  }

  @override
  void didChangeAppLifecycleState(AppLifecycleState value) {
    final active = value != AppLifecycleState.paused && value != AppLifecycleState.detached;
    if (active == foreground) return;
    foreground = active;
    observe();
  }

  void observe() {
    timer?.cancel();
    timer = null;
    ++observationEpoch;
    _reads.cancelPending();
    if (!observing) {
      liveReread = false;
      return;
    }
    // 弹出菜单、切换前后台后沿用已读位置，避免重新拉取、解析整份日志。
    if (liveReading == null) {
      loadLive();
    } else {
      liveReread = true;
    }
    // Native notifications update immediately; this also recovers missed events
    // and supports older APKs without the event channel.
    timer = Timer.periodic(const Duration(seconds: 1), (_) {
      loadLive();
    });
  }

  /// reverse 列表的 offset 越小越靠近最新；只有回到阈值内才恢复跟随。
  void _onLogScroll() {
    if (!mounted || !scroll.hasClients) return;
    final atLatest = scroll.offset <= _logFollowThreshold;
    if (atLatest == followTail && (!atLatest || !unseenLogs)) return;
    setState(() {
      followTail = atLatest;
      if (atLatest) unseenLogs = false;
    });
  }

  /// 新内容到达且用户仍在底部时，把 reverse 列表钉回 offset=0；
  /// 用户上翻期间不抢滚动，只标记有新行。
  ///
  /// 除了可见条数增长，也用 [contentChanged] 兜底：环形缓冲到 10000 行上限后
  /// 新行会挤掉旧行，条数不变但确实有新日志到达。
  void _noteIncoming(int previousVisible, {bool contentChanged = false}) {
    final grew = parsed.length > previousVisible;
    if (!grew && !(contentChanged && parsed.isNotEmpty)) return;
    if (!followTail) {
      unseenLogs = true;
      return;
    }
    WidgetsBinding.instance.addPostFrameCallback((_) {
      if (!mounted || !followTail || !scroll.hasClients) return;
      if (scroll.offset <= 0.5) return;
      scroll.jumpTo(0);
    });
  }

  void _jumpToLatest() {
    setState(() {
      followTail = true;
      unseenLogs = false;
    });
    if (scroll.hasClients) scroll.jumpTo(0);
  }

  @override
  void dispose() {
    ++observationEpoch;
    _reads.dispose();
    timer?.cancel();
    logSubscription?.cancel();
    logRouteObserver.unsubscribe(this);
    scroll.dispose();
    searchInput.dispose();
    WidgetsBinding.instance.removeObserver(this);
    super.dispose();
  }

  Future<void> loadLogAppearance() async {
    try {
      final value = await LocalBridge.call('logAppearance');
      if (!mounted || value is! Map) return;
      Map<String, Color> colors(dynamic values) {
        if (values is! Map) return {};
        return {for (final key in logLevelOrder.keys)
          if (values[key] is num) key: Color((values[key] as num).toInt())};
      }
      setState(() {
        _nativeLogDark = colors(value['dark']);
        _nativeLogLight = colors(value['light']);
      });
    } catch (_) { /* Keep the existing palette with older hosts. */ }
  }

  Future<void> loadLive({bool fresh = false, bool force = false}) {
    if (clearingLive || (!observing && !force)) return Future.value();
    if (liveReading != null) {
      if (fresh) refreshPending = true;
      return liveReading!;
    }
    final epoch = observationEpoch;
    late Future<void> request;
    request = readLiveStream(epoch, fresh: fresh, force: force).whenComplete(() async {
      if (identical(liveReading, request)) liveReading = null;
      if (!mounted || !observing || clearingLive) return;
      if (liveReread || refreshPending) {
        final refresh = refreshPending;
        liveReread = refreshPending = false;
        return loadLive(fresh: refresh);
      }
    });
    liveReading = request;
    return request;
  }

  /// 实时统一流：liveLogs 增量拉取（主进程 + :script + :native 同一落点）。
  ///
  /// 任务页传 token=只显示该任务的行；普通页不传 token=显示全部行。
  /// 无实时行时回退运行日志文件（任务页按 token 过滤、普通页=最近一次脚本运行日志）；
  /// 都拿不到就给空态提示。
  Future<void> readLiveStream(int epoch, {required bool fresh, bool force = false}) async {
    // 刷新成功才替换旧内容，读取失败不能让用户正在查看的日志消失。
    final reload = fresh && !taskLiveCleared;
    try {
      final value = await _reads.read('liveLogs', {
        'textOnly': true,
        // 任务页只订阅该 token 的行；普通日志页不传 token = 主进程/:script/:native 全部行。
        if (taskToken != null) 'token': taskToken,
        if (liveGeneration != null) 'generation': liveGeneration,
        if (!reload && liveVersion > 0)
          'since': liveVersion
        else
          'window': logMaxLines,
      });
      if (!mounted || epoch != observationEpoch || (!observing && !force)) return;
      if (value is! Map || value['content'] is! String) {
        throw StateError('日志数据格式异常');
      }
      final version = value['version'] is num
          ? (value['version'] as num).toInt()
          : liveVersion;
      final chunk = value['content'] as String;
      final generation = value['generation'] is num
          ? (value['generation'] as num).toInt() : liveGeneration;
      final reset = value['reset'] == true ||
          (liveGeneration != null && generation != liveGeneration);
      if (reset || reload) {
        liveText = '';
        liveShowingFile = false;
        liveSuppressFallback = reset;
      }
      liveGeneration = generation;
      if (!reload && version < liveVersion) {
        // 主进程环形缓冲被清空/回绕：从头重拉，避免把新行接在旧文本后面。
        liveVersion = 0;
        liveText = '';
        liveShowingFile = false;
        return await readLiveStream(epoch, fresh: true, force: force);
      }
      liveVersion = version;
      if (value['more'] == true) liveReread = true;
      if (generation != null && generation > 0 && chunk.isEmpty) liveSuppressFallback = true;
      if (chunk.isNotEmpty) {
        // 实时行来了：如果之前显示的是回退文件，整体切回实时流。
        liveText = liveShowingFile ? chunk : appendLiveText(liveText, chunk);
        liveShowingFile = false;
        liveSuppressFallback = false;
        applyLiveText();
        return;
      }
      if (liveText.isEmpty && !liveSuppressFallback) {
        final file = await readRunLogFile(epoch);
        if (!mounted || epoch != observationEpoch) return;
        if (file != null) {
          liveText = file.text;
          liveShowingFile = true;
        }
      }
      applyLiveText();
    } catch (e) {
      if (!mounted || epoch != observationEpoch) return;
      final failure = BridgeCall.readable(e);
      // 轮询偶发失败时不能把已经显示的行清空（旧实现会整页变空），先保留内容并报错。
      if (liveText.isNotEmpty) {
        if (error != failure) setState(() => error = failure);
        return;
      }
      // A cleared view must not restore the historical fallback on a failed poll.
      final file = liveSuppressFallback ? null : await readRunLogFile(epoch);
      if (!mounted || epoch != observationEpoch) return;
      liveText = file?.text ?? '';
      liveShowingFile = file != null;
      if (file != null) {
        applyLiveText();
      } else {
        // 保留 error 避免下一轮同一错误时 applyLiveText 先清空再设回造成闪动。
        applyLiveText(clearError: false);
        if (error != failure) setState(() => error = failure);
      }
    }
  }

  /// 读运行日志文件：任务页带 token 过滤（task-28 契约），普通页不传过滤参数
  /// （= 原来的「最近一次脚本运行日志」行为）。读不到返回 null，由调用方决定空态提示。
  Future<_TaskLogFile?> readRunLogFile(int epoch) async {
    try {
      // 契约（task-28）：logs 的 token 会自动映射到运行中任务名并模糊匹配运行日志文件名；
      // 主进程任务在任务页是纯数字 token（实时流里统一是 main），映射不到名字，用 name 兜底。
      final token = taskToken;
      final hostToken = token != null &&
          (token.startsWith('script:') || token.startsWith('native:'));
      final value = await _reads.read('logs', {
        'window': logWindowBytes,
        if (token != null) 'token': token,
        if (!hostToken && widget.name != null && widget.name!.isNotEmpty)
          'name': widget.name,
      });
      if (!mounted || epoch != observationEpoch) return null;
      if (value is! Map || value['content'] is! String) return null;
      // 任务页：旧桥没有 token 过滤时会返回「最近一次脚本日志」（可能是别的脚本）：文件名与
      // 任务名对不上就当没找到，宁可空态也不要显示错的任务日志。task-28 新桥按名匹配，正常通过。
      // 普通页本来就要「最近一次运行日志」，不做名字守卫。
      final fileName = value['name']?.toString() ?? '';
      if (taskMode && fileName.isNotEmpty && !logNameMatches(fileName)) {
        return null;
      }
      final content = value['content'] as String;
      if (content.trim().isEmpty) return null;
      return _TaskLogFile(content);
    } catch (_) {
      return null;
    }
  }

  /// 运行日志文件名（`yyyy-MM-dd_HH-mm-ss_脚本名.log`）是否对应当前任务名。
  ///
  /// 两边都归一化成「小写字母/数字/中文」，避免 ScriptRunLog.sanitize 把空格/标点换成 `-`
  /// 后与任务名对不上。
  bool logNameMatches(String fileName) {
    final name = scriptDisplayName;
    if (name.isEmpty || fileName.isEmpty) return false;
    final needle = normalizeLogName(name);
    if (needle.isEmpty) return false;
    return normalizeLogName(fileName).contains(needle);
  }

  String normalizeLogName(String value) {
    final buffer = StringBuffer();
    for (final code in value.toLowerCase().codeUnits) {
      final digit = code >= 0x30 && code <= 0x39;
      final letter = code >= 0x61 && code <= 0x7a;
      if (digit || letter || code > 0x2e80) {
        buffer.writeCharCode(code);
      }
    }
    return buffer.toString();
  }

  /// 实时文本追加：多行拼接 + 字符上限（超长丢最旧，避免常驻任务把内存撑爆）。
  String appendLiveText(String current, String chunk) {
    final next = current.isEmpty ? chunk : '$current\n$chunk';
    final limit = 512 * 1024;
    if (next.length <= limit) return next;
    return next.substring(next.length - limit);
  }

  /// 把实时流/回退文件的原始文本交给既有解析/过滤/渲染管线（复用 6 档过滤/搜索/等级着色）。
  ///
  /// [clearError] 为 false 时保留上一轮错误（调用方随后按需设置），避免轮询失败时
  /// “先清空再设回”导致每秒重建两次。
  void applyLiveText({bool clearError = true}) {
    final contentChanged = parsedFrom != liveText;
    if (loaded &&
        !contentChanged &&
        appliedShowingFile == liveShowingFile &&
        (!clearError || error == null)) {
      return;
    }
    appliedShowingFile = liveShowingFile;
    final previousVisible = parsed.length;
    final previousLast = parsed.lastOrNull;
    reparseIfNeeded();
    // A hidden log (below the selected level or outside the search) must
    // not light up the new-message indicator while reading older results.
    _noteIncoming(
      previousVisible,
      contentChanged: contentChanged &&
          (levelFilter == null && searchText == null ||
              parsed.lastOrNull?.text != previousLast?.text),
    );
    if (mounted) {
      setState(() {
        loaded = true;
        if (clearError) error = null;
      });
    }
  }

  /// 任务模式标题里的脚本名：去掉目录与 .js 扩展名，只留文件名。
  String get scriptDisplayName {
    final raw = widget.name?.trim() ?? '';
    if (raw.isEmpty) return '';
    var name = raw.split(RegExp(r'[\\/]')).last;
    if (name.toLowerCase().endsWith('.js')) {
      name = name.substring(0, name.length - 3);
    }
    return name;
  }

  /// 只在原始文本真的变了才重新解析，并把条目总数压到上限内（Pro console_max_log_count=10000）。
  void reparseIfNeeded() {
    if (liveText != parsedFrom) {
      // 仅在原始文本完整保留且按行追加时复用解析结果。
      // 环形缓冲截断、清空或切换来源均由完整解析兜底。
      final offset = parsedFrom.length;
      final appending = offset > 0 &&
          liveText.length > offset &&
          liveText.codeUnitAt(offset) == 10 &&
          liveText.startsWith(parsedFrom);
      final items = appending
          ? _appendLogItems(allLines, liveText.substring(offset + 1))
          : parseLogItems(liveText);
      allLines = items.length > logMaxLines
          ? items.sublist(items.length - logMaxLines)
          : items;
      parsedFrom = liveText;
    } else if (levelFilter == parsedFilter && searchText == parsedSearch) {
      return;
    }
    parsedFilter = levelFilter;
    parsedSearch = searchText;
    if (levelFilter == null && searchText == null) {
      parsed = allLines;
      return;
    }
    final floor =
        levelFilter == null ? null : (logLevelOrder[levelFilter] ?? 0);
    final keyword = searchText;
    // 级别过滤 + 搜索过滤后的结果直接作为要显示的列表（Pro 也是过滤后再进 RecyclerView）。
    parsed = allLines.where((item) {
      if (floor != null && (logLevelOrder[item.level] ?? 0) < floor)
        return false;
      if (keyword != null &&
          keyword.isNotEmpty &&
          !item.text.contains(keyword)) {
        return false;
      }
      return true;
    }).toList();
  }

  List<LogItem> get visibleLines => parsed;

  bool get ready => liveText.isNotEmpty;

  /// 成功读过一次（即便读到的是空文件）——用来区分"还没读到"和"确实没有日志"。
  bool loaded = false;

  // ---- 工具栏动作 -------------------------------------------------------

  /// Pro ConsoleActions 的等级 Spinner：6 档，下拉文案 Verbose/Debug/Info/Warn/Error/Assert，
  /// 默认 Verbose（TRACE=全部）。
  Widget _levelButton({required bool narrow}) {
    final effective = levelFilter ?? 'TRACE';
    return PopupMenuButton<String>(
      tooltip: '日志级别（6 档：Verbose/Debug/Info/Warn/Error/Assert）',
      initialValue: effective,
      onSelected: _setLevel,
      itemBuilder: (context) {
        final palette = LogPalette.of(context);
        return [
          for (final level in logLevelOrder.keys)
            CheckedPopupMenuItem<String>(
              value: level,
              checked: level == effective,
              height: 44,
              child: Text(logLevelNames[level]!,
                  style: TextStyle(
                      fontSize: 16, color: palette.levelColor(level))),
            ),
        ];
      },
      child: ConstrainedBox(
        constraints: BoxConstraints(maxWidth: narrow ? 64 : 96, minHeight: 48),
        child: Padding(
          padding: const EdgeInsets.symmetric(horizontal: 6),
          child: FittedBox(
            fit: BoxFit.scaleDown,
            child: Row(mainAxisSize: MainAxisSize.min, children: [
              Text(
                logLevelLabel(effective),
                style: TextStyle(
                  fontSize: 15,
                  color: LogPalette.of(context).levelColor(effective),
                ),
              ),
              const Icon(Icons.arrow_drop_down, size: 20),
            ]),
          ),
        ),
      ),
    );
  }

  void _setLevel(String level) {
    // 默认档 TRACE 等价于「全部」，UI 上仍显示 Verbose。
    levelFilter = level == 'TRACE' ? null : level;
    unseenLogs = false;
    reparseIfNeeded();
    setState(() {});
  }

  void _toggleSearch() {
    if (searching) searchInput.clear();
    setState(() {
      searching = !searching;
      if (!searching) {
        searchText = null;
        reparseIfNeeded();
      }
    });
  }

  void _updateSearch(String value) {
    setState(() {
      searchText = value.isEmpty ? null : value;
      unseenLogs = false;
      reparseIfNeeded();
    });
  }

  Future<void> _clearDisplay() async {
    if (clearingLive) return;
    ++observationEpoch;
    if (taskMode) {
      // Keep the task's cursor so the next poll only displays subsequent rows.
      taskLiveCleared = true;
    } else {
      setState(() => clearingLive = true);
      try {
        final result = await LocalBridge.call('clearLiveLogs');
        if (!mounted) return;
        if (result is! Map || result['cleared'] != true) {
          throw StateError('清空结果未确认');
        }
        liveVersion = (result['version'] as num?)?.toInt() ?? liveVersion;
        liveGeneration =
            (result['generation'] as num?)?.toInt() ?? liveGeneration;
      } catch (e) {
        if (mounted) message(context, '清空日志失败：$e');
        return;
      } finally {
        if (mounted) setState(() => clearingLive = false);
      }
    }
    setState(() {
      followTail = true;
      unseenLogs = false;
      liveText = '';
      liveShowingFile = appliedShowingFile = false;
      liveSuppressFallback = true;
      refreshPending = false;
      error = null;
      reparseIfNeeded();
    });
    if (liveReading == null) {
      loadLive();
    } else {
      liveReread = true;
    }
    message(context, taskMode ? '已清空该任务的日志显示' : '已清空日志显示');
  }

  Future<void> _refresh() {
    taskLiveCleared = false;
    return loadLive(fresh: true, force: true);
  }

  // Use the current task's parsed buffer, not the virtualized rows or their
  // shortened source paths. Capture the list before a live refresh replaces it.
  Future<void> _copyLogs({required bool all}) async {
    final lines = all ? allLines : visibleLines;
    if (lines.isEmpty || clearingLive) {
      if (mounted) message(context, '当前没有可复制的日志');
      return;
    }
    final text = lines.map((item) => item.text).join('\n');
    try {
      await Clipboard.setData(ClipboardData(text: text));
    } catch (_) {
      if (mounted) message(context, '复制日志失败，请缩小筛选范围后复制显示日志');
      return;
    }
    if (mounted) {
      message(context, all ? '已复制全部 ${lines.length} 条日志' : '已复制 ${lines.length} 条显示日志');
    }
  }

  String get _visibleText => visibleLines.map((item) => item.text).join('\n');

  Future<void> _shareLogs() async {
    if (visibleLines.isEmpty) {
      if (mounted) message(context, '当前没有可分享的日志');
      return;
    }
    try {
      await LocalBridge.call('shareLogText', {'text': _visibleText});
    } catch (e) {
      if (mounted) message(context, '分享日志失败：$e');
    }
  }

  Widget _logMenu({required bool includeClear, required bool includeCopy}) {
    PopupMenuItem<VoidCallback> action(
      IconData icon,
      String label,
      VoidCallback? run,
    ) => PopupMenuItem<VoidCallback>(
      value: run,
      enabled: run != null,
      child: Row(
        mainAxisSize: MainAxisSize.min,
        children: [
          Icon(icon, size: 20),
          const SizedBox(width: 12),
          Flexible(child: Text(label)),
        ],
      ),
    );
    return PopupMenuButton<VoidCallback>(
      tooltip: '更多日志操作',
      icon: const Icon(Icons.more_vert),
      onSelected: (run) => run(),
      itemBuilder: (context) => [
        if (includeCopy)
          action(Icons.copy_all_outlined, '复制全部日志',
              allLines.isEmpty || clearingLive ? null : () => _copyLogs(all: true)),
        action(Icons.content_copy_outlined, '复制显示日志',
            visibleLines.isEmpty || clearingLive ? null : () => _copyLogs(all: false)),
        action(Icons.share_outlined, '分享显示日志',
            visibleLines.isEmpty ? null : _shareLogs),
        action(Icons.refresh, '刷新日志', clearingLive ? null : _refresh),
        if (includeClear)
          action(Icons.delete_outline, '清空日志显示',
              ready && !clearingLive ? _clearDisplay : null),
      ],
    );
  }

  Widget _buildTitle(LogPalette palette) {
    if (!searching) {
      final title = taskMode && scriptDisplayName.isNotEmpty
          ? scriptDisplayName
          : '日志';
      return Tooltip(
        message: title,
        child: Text(
          title,
          maxLines: 1,
          overflow: TextOverflow.ellipsis,
          style: const TextStyle(fontSize: 18),
        ),
      );
    }
    return TextField(
      controller: searchInput,
      autofocus: true,
      style: TextStyle(fontSize: 15, color: palette.bodyText),
      cursorColor: palette.cursorColor,
      onChanged: _updateSearch,
      decoration: InputDecoration(
        isDense: true,
        border: InputBorder.none,
        hintText: '搜索日志内容',
        hintStyle: TextStyle(fontSize: 15, color: palette.secondaryText),
        suffixIconConstraints: const BoxConstraints(
          minWidth: 36,
          minHeight: 44,
        ),
        suffixIcon: searchText == null
            ? null
            : IconButton(
                tooltip: '清除搜索内容',
                icon: const Icon(Icons.cancel_outlined, size: 17),
                onPressed: () {
                  searchInput.clear();
                  _updateSearch('');
                },
              ),
      ),
    );
  }

  // ---- 界面 ------------------------------------------------------------

  @override
  Widget build(BuildContext context) {
    // Theme.of(context) 建立依赖：系统/App 切换深色浅色主题时本页立即重建并换调色板。
    final palette = LogPalette.of(context);
    // 在小窗或放大字体下给标题留空间，清空仍能从更多菜单访问。
    final width = MediaQuery.sizeOf(context).width -
        MediaQuery.paddingOf(context).horizontal;
    final narrow = width < 320 || MediaQuery.textScalerOf(context).scale(20) > 26;
    final compact = narrow || width < 360;
    final menuCopy = width < 280;
    return PopScope(
      canPop: !searching,
      onPopInvokedWithResult: (didPop, _) {
        if (!didPop && searching) _toggleSearch();
      },
      child: GlassBackground(
        child: Scaffold(
          appBar: AppBar(
            systemOverlayStyle: utilitySystemBars(context),
            foregroundColor: palette.bodyText,
            leadingWidth: 48,
            leading: BackButton(
              onPressed: () {
                if (searching) {
                  _toggleSearch();
                } else if (Navigator.of(context).canPop()) {
                  Navigator.pop(context);
                } else {
                  SystemNavigator.pop();
                }
              },
            ),
            titleSpacing: 0,
            title: _buildTitle(palette),
            actions: [
              if (!searching) ...[
                _levelButton(narrow: narrow),
                ActionIcon(
                  tooltip: '搜索日志',
                  icon: const Icon(Icons.search),
                  width: 44,
                  height: 48,
                  onPressed: _toggleSearch,
                ),
              ],
              if (!menuCopy)
                ActionIcon(
                  tooltip: '复制全部日志',
                  icon: const Icon(Icons.copy_all_outlined),
                  width: 44,
                  height: 48,
                  onPressed: allLines.isEmpty || clearingLive
                      ? null
                      : () => _copyLogs(all: true),
                ),
              if (!searching && !compact)
                ActionIcon(
                  tooltip: '清空日志显示',
                  icon: const Icon(Icons.delete_outline),
                  width: 44,
                  height: 48,
                  onPressed: ready && !clearingLive ? _clearDisplay : null,
                ),
              _logMenu(includeClear: searching || compact, includeCopy: menuCopy),
            ],
          ),
          body: Column(
            children: [
              if (error != null)
                Padding(
                  padding: const EdgeInsets.fromLTRB(12, 8, 4, 0),
                  child: Row(
                    children: [
                      Expanded(
                        child: Text(
                          ready ? '读取日志失败，保留上次日志：$error' : '读取日志失败：$error',
                          maxLines: 2,
                          overflow: TextOverflow.ellipsis,
                          style: TextStyle(
                            fontSize: 12,
                            color: palette.errorText,
                          ),
                        ),
                      ),
                      TextButton(onPressed: _refresh, child: const Text('重试')),
                    ],
                  ),
                ),
              if (liveShowingFile && ready)
                Padding(
                  padding: const EdgeInsets.symmetric(vertical: 4),
                  child: Text(
                    '上次运行的日志',
                    style: TextStyle(fontSize: 12, color: palette.secondaryText),
                  ),
                ),
              Expanded(
                key: const ValueKey('log-content-area'),
                child: _buildContent(context, palette),
              ),
            ],
          ),
          // 上翻查看旧日志时新行不抢滚动；按钮提示有新日志并一键回到底部。
          floatingActionButton: !followTail && visibleLines.isNotEmpty
              ? FloatingActionButton.extended(
                  key: const ValueKey('log-follow-latest'),
                  heroTag: 'log-follow-latest',
                  tooltip: unseenLogs ? '有新日志，回到最新' : '回到最新日志',
                  elevation: 2,
                  onPressed: _jumpToLatest,
                  icon: const Icon(Icons.arrow_downward, size: 18),
                  label: Text(
                    unseenLogs ? '有新日志' : '回到最新',
                    style: const TextStyle(fontSize: 12),
                  ),
                )
              : null,
        ),
      ),
    );
  }

  // ---- 内容渲染（调色板 + 搜索高亮） ------------------------------------

  Widget _buildContent(BuildContext context, LogPalette palette) {
    if (!ready && !loaded) {
      return _stateView(
        palette,
        error == null
            ? CircularProgressIndicator(color: palette.refreshIndicator)
            : Text(
                '日志暂不可读，点刷新重试',
                style: TextStyle(color: palette.secondaryText),
              ),
      );
    }
    if (!ready) {
      return _stateView(
        palette,
        Text(
          taskMode ? '该任务暂无日志' : '暂无日志',
          textAlign: TextAlign.center,
          style: TextStyle(color: palette.secondaryText),
        ),
      );
    }
    if (visibleLines.isEmpty) {
      return _stateView(
        palette,
        Text(
          searchText != null && searchText!.isNotEmpty
              ? '没有匹配“$searchText”的日志'
              : levelFilter != null
              ? '没有达到 ${logLevelNames[levelFilter]} 级别的日志'
              : '暂无日志',
          textAlign: TextAlign.center,
          style: TextStyle(color: palette.secondaryText),
        ),
      );
    }
    final theme = Theme.of(context);
    // P1：Pro 的 SwipeRefreshLayout（global_console_view.xml）→ RefreshIndicator + ListView.builder。
    // 原版是 RecyclerView：虚拟化，只排版可见行；reverse 让最新的在底部。
    // 背景/文字/刷新指示器/选择色全部来自调色板，避免跟随系统主题时同色不可读。
    return Container(
      color: palette.background,
      child: Theme(
        data: theme.copyWith(
          textSelectionTheme: TextSelectionThemeData(
            cursorColor: palette.cursorColor,
            selectionColor: palette.selectionColor,
            selectionHandleColor: palette.refreshIndicator,
          ),
        ),
        child: RefreshIndicator(
          color: palette.refreshIndicator,
          backgroundColor: palette.refreshBackground,
          onRefresh: _refresh,
          child: CustomScrollView(
            key: const ValueKey('log-scroll'),
            controller: scroll,
            reverse: true,
            physics: const AlwaysScrollableScrollPhysics(),
            slivers: [
              // Keep short logs at the top and retain a virtual list as they grow.
              if (visibleLines.length <= 24 &&
                  visibleLines.every((item) => item.text.length <= 512))
                SliverFillRemaining(
                  hasScrollBody: false,
                  child: Padding(
                    padding: const EdgeInsets.symmetric(horizontal: 10, vertical: 6),
                    child: Align(
                      alignment: AlignmentDirectional.topStart,
                      child: Column(
                        crossAxisAlignment: CrossAxisAlignment.stretch,
                        mainAxisSize: MainAxisSize.min,
                        children: [
                          for (final item in visibleLines)
                            _logRow(item, palette),
                        ],
                      ),
                    ),
                  ),
                )
              else
                SliverPadding(
                  padding: const EdgeInsets.symmetric(horizontal: 10, vertical: 6),
                  sliver: SliverList.builder(
                    itemCount: visibleLines.length,
                    itemBuilder: (context, index) => _logRow(
                      visibleLines[visibleLines.length - 1 - index],
                      palette,
                    ),
                  ),
                ),
            ],
          ),
        ),
      ),
    );
  }

  Widget _stateView(LogPalette palette, Widget child) => ColoredBox(
    color: palette.background,
    child: RefreshIndicator(
      onRefresh: _refresh,
      color: palette.refreshIndicator,
      backgroundColor: palette.refreshBackground,
      child: CustomScrollView(
        physics: const AlwaysScrollableScrollPhysics(),
        slivers: [
          SliverFillRemaining(hasScrollBody: false, child: Center(child: child)),
        ],
      ),
    ),
  );

  Widget _logRow(LogItem item, LogPalette palette) => Padding(
    padding: const EdgeInsets.only(bottom: 1),
    child: SelectableText.rich(
      _logLineSpan(item, palette),
      contextMenuBuilder: (context, editable) {
        final items = editable.contextMenuButtonItems.toList();
        final copy = items.indexWhere((item) => item.type == ContextMenuButtonType.copy);
        items.insert(
          copy + 1,
          ContextMenuButtonItem(
            label: '复制全部日志',
            onPressed: () {
              editable.hideToolbar();
              _copyLogs(all: true);
            },
          ),
        );
        return AdaptiveTextSelectionToolbar.buttonItems(
          anchors: editable.contextMenuAnchors,
          buttonItems: items,
        );
      },
      style: const TextStyle(
        // Match the standard 15sp Android console row, including CJK fallback.
        fontFamily: 'sans-serif',
        fontWeight: FontWeight.normal,
        letterSpacing: 0,
        fontSize: 15,
        height: 1.25,
      ),
    ),
  );

  TextSpan _logLineSpan(LogItem item, LogPalette palette) {
    final text = item.text;
    final match = item.level == null
        ? null
        : _displayLogPrefix.firstMatch(text);
    final prefix = match?.group(0) ?? '';
    var body = text.substring(prefix.length);
    final spans = <TextSpan>[];
    if (prefix.isNotEmpty) {
      spans.addAll(_highlightSpans(prefix, palette.timestamp, palette));
    }

    // Shorten live source paths in the preview. Keep the original for search,
    // copy and sharing, and show it whenever a search matches the hidden path.
    if (match != null &&
        !liveShowingFile &&
        body.startsWith('/')) {
      final delimiter = body.indexOf(': ');
      if (delimiter > 0) {
        final source = body.substring(0, delimiter);
        final separator = source.lastIndexOf('/');
        if (separator > 0 &&
            separator < source.length - 1 &&
            !source.contains('\n')) {
          final name = source.substring(separator + 1);
          final message = body.substring(delimiter + 2);
          final keyword = searchText;
          if (keyword == null || '$prefix$name: $message'.contains(keyword)) {
            spans.addAll(
              _highlightSpans('$name: ', palette.secondaryText, palette),
            );
            body = message;
          }
        }
      }
    }
    if (body.isNotEmpty || prefix.isEmpty) {
      spans.addAll(
        _highlightSpans(body, palette.levelColor(item.level), palette),
      );
    }
    return TextSpan(children: spans);
  }

  /// 搜索命中高亮：命中片段用「高亮底 + 深色字」，深/浅主题下对比度都 >11。
  List<TextSpan> _highlightSpans(String text, Color color, LogPalette palette) {
    final keyword = searchText;
    if (!searching || keyword == null || keyword.isEmpty) {
      return [TextSpan(text: text, style: TextStyle(color: color))];
    }
    final spans = <TextSpan>[];
    var start = 0;
    while (start < text.length) {
      final index = text.indexOf(keyword, start);
      if (index < 0) break;
      if (index > start) {
        spans.add(TextSpan(
            text: text.substring(start, index),
            style: TextStyle(color: color)));
      }
      spans.add(TextSpan(
        text: text.substring(index, index + keyword.length),
        style: TextStyle(
          color: palette.searchHighlightForeground,
          backgroundColor: palette.searchHighlightBackground,
        ),
      ));
      start = index + keyword.length;
    }
    if (start < text.length) {
      spans.add(TextSpan(
          text: text.substring(start), style: TextStyle(color: color)));
    }
    if (spans.isEmpty) {
      spans.add(TextSpan(text: text, style: TextStyle(color: color)));
    }
    return spans;
  }
}

Future<void> openApiDocumentation(BuildContext context) async {
  try {
    await LocalBridge.call('openUrl', {
      'url': 'file:///android_asset/docs/api-reference.html',
    });
  } catch (error) {
    if (context.mounted) message(context, '打开 API 文档失败：$error');
  }
}

class GuidePage extends StatelessWidget {
  const GuidePage({Key? key}) : super(key: key);
  @override
  Widget build(BuildContext context) => GlassBackground(
    child: Scaffold(
      appBar: AppBar(
        systemOverlayStyle: utilitySystemBars(context),
        foregroundColor: Theme.of(context).colorScheme.onSurface,
        title: const Text('本地使用指南'),
      ),
      body: ListView(
        padding: const EdgeInsets.all(16),
        children: [
          Padding(
            padding: const EdgeInsets.only(bottom: 12),
            child: FilledButton.icon(
              onPressed: () => openApiDocumentation(context),
              icon: const Icon(Icons.menu_book_outlined),
              label: const Text('三引擎 API 文档 · 离线搜索'),
            ),
          ),
          const _GuideEntry(
            'API 文档',
            '按 Rhino、QuickJS、Node.js 选择引擎，搜索方法名或用途，展开查看参数、返回值、代码和兼容差异。文档已内置，断网也能使用；传统 API 与 Node 专题分开标注。',
          ),
          const _GuideEntry(
            '脚本和示例',
            '点击名称打开文件，长按或点击右侧更多进行重命名、分享或删除。右下角新建菜单可创建文件、文件夹和 Rhino / Node.js 项目，也可导入文件或 ZIP。删除的内容可在设置的回收站恢复。示例只读，可复制文件或整个目录到脚本目录后修改。',
          ),
          _GuideEntry(
            '编辑和运行',
            '点顶部 <> 进入编辑器，可从文件树打开多个文档。切换标签会保留草稿、光标和撤销记录。运行前会保存当前脚本，保存失败时保留内容并显示错误。可用查找定位代码，用底部符号栏在光标处插入字符。Rhino、QuickJS 和 Node.js 使用本机脚本引擎。',
          ),
          _GuideEntry(
            '资源和组件',
            '资源来自本机目录，可搜索、分类、导入脚本或 ZIP；点击保存按钮解包到脚本目录。“我的”显示本机导入记录。同名内容保留，可换名后导入。组件卡片显示本机已安装的 SDK 组件；安装本地 APK 后需完成系统安装确认。',
          ),
          _GuideEntry(
            '设备权限',
            '打开侧栏，在“服务”里控制无障碍和悬浮窗。展开“权限管理”可逐项查看或调整授权，回到应用后会刷新状态。位置、麦克风和电话状态请在应用详情的“权限”里调整。截图与录屏由脚本按需申请。',
          ),
          _GuideEntry(
            'MCP 服务',
            '在侧栏“开发”打开 MCP 服务管理页。连接时可选轻量地址 /mcp/core 或完整地址 /mcp，地址和客户端配置会随切换更新。实际端口以管理页为准，默认从 8765 开始。服务免令牌，请在可信网络中使用。读取控件和截屏需要无障碍服务。',
          ),
          _GuideEntry(
            '连接电脑',
            '电脑连接使用 AI.js Pro 的 VS Code 扩展：电脑端扩展监听 8327，手机端服务器使用 9317。两端需网络互通，电脑防火墙要放行对应端口；连接状态以设备连接页显示为准。',
          ),
          _GuideEntry(
            '任务管理',
            '第五个导航图标打开管理页。列表显示正在运行的 Rhino、QuickJS、Node.js 脚本，以及已有的定时和意图任务，可搜索、折叠分组、查看路径、停止脚本或取消计划。右下角按钮停止确认时的全部运行脚本。管理页右上角也可打开设备连接。',
          ),
          _GuideEntry(
            '运行日志',
            '打开即可查看所有脚本的输出。点击顶部级别筛选日志，点搜索查找内容。更多菜单可复制或分享当前显示的日志。任务页的日志图标只显示该任务的输出。上翻时新日志不会打断阅读，点右下角按钮回到最新。下拉刷新，清空不会删除日志文件。读取失败保留上次日志并可重试。',
          ),
          _GuideEntry(
            '导航',
            '点击图标选择页面，或按住导航横向拖动。拖动距离控制页面进度，松手后停在最近一页。内容区域也支持左右滑动，目录和列表滚动位置会保留。',
          ),
        ],
      ),
    ),
  );
}

class _GuideEntry extends StatelessWidget {
  final String title, body;
  const _GuideEntry(this.title, this.body);
  @override
  Widget build(BuildContext context) => Padding(
      padding: const EdgeInsets.only(bottom: 8),
      child: GlassSurface(
          blur: false,
          child:
              Column(crossAxisAlignment: CrossAxisAlignment.start, children: [
            Text(title, style: const TextStyle(fontSize: 18)),
            const SizedBox(height: 8),
            Text(body, style: const TextStyle(fontSize: 14, height: 1.6))
          ])));
}
