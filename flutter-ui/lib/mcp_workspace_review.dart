part of 'main.dart';

// Read the private workspace through Android even when the HTTP server is off.
// Only the store computes the diff and validates hashes, revisions and cursors.
Future<Map<String, dynamic>> _reviewCall(
  String action, {
  String? workspaceId,
  String? revision,
  String? cursor,
}) async {
  final data = await LocalBridge.call('mcpWorkspaceReview', {
    'action': action,
    if (workspaceId != null) 'workspaceId': workspaceId,
    if (revision != null) 'expectedStagedRevision': revision,
    if (cursor != null) 'cursor': cursor,
  });
  if (data is! Map<String, dynamic>) throw StateError('未收到工作区结果');
  return data;
}

String _reviewError(Object error) {
  if (error is TimeoutException) return '请求超时，请刷新确认工作区状态。';
  final text = error is StateError ? error.message : error.toString();
  if (text.contains('STAGED_REVISION_CONFLICT')) {
    return '审阅期间暂存内容有变化。请重新查看改动后再操作。';
  }
  if (text.contains('SOURCE_CHANGED')) return '原文件已被修改，无法覆盖。\n$text';
  return text;
}

class _ReviewItem {
  final String id, path, state, revision;
  final int count, updated;
  final bool? backup;
  final List<String> paths;

  _ReviewItem(Map<String, dynamic> json)
    : id = (json['workspaceId'] ?? json['id']) as String,
      path = json['targetPath'] as String,
      state = json['state'] as String,
      revision = json['stagedRevision'] as String,
      count = json['changedFiles'] as int,
      updated = json['updatedAt'] as int,
      backup = json['hasBackup'] as bool?,
      paths = (json['changedPaths'] as List? ?? []).whereType<String>().toList();

  bool get staged => state == 'OPEN' || state == 'PENDING_APPROVAL';
  bool get history => state == 'APPLIED' || state == 'ROLLED_BACK';
  String get title => path.split('/').where((s) => s.isNotEmpty).lastOrNull ?? path;
  String get date => DateTime.fromMillisecondsSinceEpoch(updated).toString().substring(0, 16);
  String get status => switch (state) {
    'OPEN' => '已暂存',
    'PENDING_APPROVAL' => '待确认',
    'APPLIED' => '已应用',
    'ROLLED_BACK' => '已回退',
    'RECOVERY_REQUIRED' => '需恢复',
    _ => state,
  };
}

class _WorkspaceReviewIndex {
  final List<_ReviewItem> drafts, history;
  _WorkspaceReviewIndex(List<_ReviewItem> items)
    : drafts = items
          .where((e) => e.staged && e.count > 0 || e.state == 'RECOVERY_REQUIRED')
          .toList(),
      history = items.where((e) => e.history).toList();

  static Future<_WorkspaceReviewIndex> load() async {
    final data = await _reviewCall('list');
    final items =
        (data['items'] as List)
            .where((e) => e['discarded'] != true)
            .map((e) => _ReviewItem(e))
            .toList()
          ..sort((a, b) => b.updated.compareTo(a.updated));
    return _WorkspaceReviewIndex(items);
  }

  int get pending => drafts.where((e) => e.staged).fold(0, (n, e) => n + e.count);
}

class _WorkspaceReviewLink extends StatefulWidget {
  const _WorkspaceReviewLink({super.key});
  @override
  State<_WorkspaceReviewLink> createState() => _WorkspaceReviewLinkState();
}

class _WorkspaceReviewLinkState extends State<_WorkspaceReviewLink> {
  late Future<_WorkspaceReviewIndex> _index = _WorkspaceReviewIndex.load();

  @override
  Widget build(BuildContext context) => FutureBuilder<_WorkspaceReviewIndex>(
    future: _index,
    builder: (context, snapshot) {
      final pending = snapshot.data?.pending;
      final theme = Theme.of(context);
      return InkWell(
        borderRadius: BorderRadius.circular(10),
        onTap: () async {
          await Navigator.push<void>(
            context,
            MaterialPageRoute(
              builder: (_) => McpWorkspaceReviewPage(
                history:
                    snapshot.data?.drafts.isEmpty == true && snapshot.data!.history.isNotEmpty,
              ),
            ),
          );
          if (mounted)
            setState(() {
              _index = _WorkspaceReviewIndex.load();
            });
        },
        child: ConstrainedBox(
          constraints: const BoxConstraints(minHeight: 48),
          child: Row(
            children: [
              Icon(Icons.difference_outlined, size: 22, color: theme.colorScheme.primary),
              const SizedBox(width: 10),
              Expanded(
                child: Wrap(
                  spacing: 10,
                  crossAxisAlignment: WrapCrossAlignment.center,
                  children: [
                    Text('代码改动', style: theme.textTheme.titleSmall),
                    Text(
                      snapshot.hasError
                          ? '点按重试'
                          : pending == null
                          ? '读取中…'
                          : pending > 0
                          ? '待审 $pending 个文件'
                          : snapshot.data!.drafts.isNotEmpty
                          ? '需恢复'
                          : '查看历史',
                      style: theme.textTheme.bodySmall?.copyWith(
                        color: (pending ?? 0) > 0
                            ? theme.colorScheme.primary
                            : theme.colorScheme.onSurfaceVariant,
                      ),
                    ),
                  ],
                ),
              ),
              const Icon(Icons.chevron_right),
            ],
          ),
        ),
      );
    },
  );
}

class McpWorkspaceReviewPage extends StatefulWidget {
  final bool history;
  const McpWorkspaceReviewPage({super.key, this.history = false});
  @override
  State<McpWorkspaceReviewPage> createState() => _WorkspaceReviewPageState();
}

class _WorkspaceReviewPageState extends State<McpWorkspaceReviewPage> {
  late Future<_WorkspaceReviewIndex> _index = _WorkspaceReviewIndex.load();

  void _refresh() => setState(() {
    _index = _WorkspaceReviewIndex.load();
  });

  @override
  Widget build(BuildContext context) => DefaultTabController(
    length: 2,
    initialIndex: widget.history ? 1 : 0,
    child: Scaffold(
      appBar: AppBar(
        title: const Text('代码改动'),
        actions: [
          IconButton(tooltip: '刷新工作区', onPressed: _refresh, icon: const Icon(Icons.refresh)),
        ],
        bottom: const TabBar(
          tabs: [
            Tab(text: '待审阅'),
            Tab(text: '应用历史'),
          ],
        ),
      ),
      body: SafeArea(
        child: FutureBuilder<_WorkspaceReviewIndex>(
          future: _index,
          builder: (context, snapshot) {
            if (snapshot.connectionState != ConnectionState.done) {
              return const Center(child: CircularProgressIndicator());
            }
            if (snapshot.hasError)
              return _ReviewNotice(_reviewError(snapshot.error!), onRetry: _refresh);
            final index = snapshot.requireData;
            return TabBarView(
              children: [_list(index.drafts, '暂无待审阅的改动'), _list(index.history, '暂无应用历史')],
            );
          },
        ),
      ),
    ),
  );

  Widget _list(List<_ReviewItem> items, String empty) {
    if (items.isEmpty) return _ReviewNotice(empty);
    final theme = Theme.of(context);
    return ListView.separated(
      padding: const EdgeInsets.all(12),
      itemCount: items.length,
      separatorBuilder: (_, _) => const SizedBox(height: 10),
      itemBuilder: (context, i) {
        final item = items[i];
        return Material(
          color: theme.colorScheme.surfaceContainer,
          shape: GlassStyle.shape(theme.brightness == Brightness.dark),
          clipBehavior: Clip.antiAlias,
          child: ListTile(
            key: ValueKey('workspace-${item.id}'),
            contentPadding: const EdgeInsets.symmetric(horizontal: 16, vertical: 8),
            title: Text(item.title, style: theme.textTheme.titleMedium),
            subtitle: Column(
              crossAxisAlignment: CrossAxisAlignment.start,
              children: [
                Text(item.path, maxLines: 2, overflow: TextOverflow.ellipsis),
                const SizedBox(height: 6),
                Text(
                  '${item.status} · ${item.count} 个文件 · ${item.date}',
                  style: theme.textTheme.bodySmall?.copyWith(
                    color: item.state == 'RECOVERY_REQUIRED'
                        ? theme.colorScheme.error
                        : theme.colorScheme.primary,
                  ),
                ),
                if (item.history && item.paths.isNotEmpty)
                  Text(item.paths.join(' · '), maxLines: 2, overflow: TextOverflow.ellipsis),
                if (item.state == 'APPLIED')
                  Text(
                    item.backup == true
                        ? '备份可用'
                        : item.backup == false
                        ? '备份不可用'
                        : '回退前将核对备份',
                  ),
              ],
            ),
            trailing: const Icon(Icons.chevron_right),
            onTap: () async {
              ScaffoldMessenger.of(context).removeCurrentSnackBar();
              final notice = await Navigator.push<String>(
                context,
                MaterialPageRoute(builder: (_) => _WorkspaceChanges(item: item)),
              );
              if (!mounted) return;
              _refresh();
              if (notice != null) message(this.context, notice);
            },
          ),
        );
      },
    );
  }
}

class _ReviewNotice extends StatelessWidget {
  final String text;
  final VoidCallback? onRetry;
  const _ReviewNotice(this.text, {this.onRetry});

  @override
  Widget build(BuildContext context) => Center(
    child: SingleChildScrollView(
      padding: const EdgeInsets.all(20),
      child: Column(
        mainAxisSize: MainAxisSize.min,
        children: [
          Icon(
            onRetry == null ? Icons.difference_outlined : Icons.info_outline,
            color: Theme.of(context).colorScheme.onSurfaceVariant,
          ),
          const SizedBox(height: 10),
          SelectableText(text, textAlign: TextAlign.center),
          if (onRetry != null) TextButton(onPressed: onRetry, child: const Text('重新加载')),
        ],
      ),
    ),
  );
}

class _ReviewLine {
  final String kind;
  final int? oldLine, newLine;
  final StringBuffer text;
  bool continued;
  String? eol;
  int visible = 320;

  _ReviewLine(Map<String, dynamic> line)
    : kind = line['kind'] as String,
      oldLine = line['oldLine'] as int?,
      newLine = line['newLine'] as int?,
      text = StringBuffer(line['text'] as String),
      eol = line['eol'] as String?,
      continued = line['continued'] == true;
}

class _ReviewFile {
  final String path, kind;
  final int additions, deletions;
  final bool precise;
  final lines = <_ReviewLine>[];
  bool expanded = true;
  int? first;
  int _lastOld = 0;

  _ReviewFile(Map<String, dynamic> file)
    : path = file['path'] as String,
      kind = file['kind'] as String,
      additions = file['additions'] as int,
      deletions = file['deletions'] as int,
      precise = file['precise'] != false;

  void append(List<_ReviewLine> page) {
    for (final line in page) {
      if (line.kind == 'add' || line.kind == 'remove') {
        first ??= line.newLine ?? line.oldLine;
      }
      if (lines.isNotEmpty && lines.last.continued) {
        if (lines.last.kind != line.kind ||
            lines.last.oldLine != line.oldLine ||
            lines.last.newLine != line.newLine) {
          throw StateError('差异的长行分段与上一页不匹配。');
        }
        lines.last.text.write(line.text);
        lines.last.continued = line.continued;
        lines.last.eol = line.eol;
      } else {
        if (line.kind == 'hunk') {
          final match = RegExp(r'^@@ -(\d+),(\d+)').firstMatch(line.text.toString());
          if (match != null) {
            final skipped = int.parse(match[1]!) - _lastOld - (match[2] == '0' ? 0 : 1);
            if (skipped > 0) line.text.write(' · 省略 $skipped 行');
          }
        }
        if (line.oldLine != null) _lastOld = line.oldLine!;
        lines.add(line);
      }
    }
  }

  String get label => switch (kind) {
    'added' => '新增',
    'deleted' => '删除',
    _ => '修改',
  };
}

class _WorkspaceChanges extends StatefulWidget {
  final _ReviewItem item;
  const _WorkspaceChanges({required this.item});

  @override
  State<_WorkspaceChanges> createState() => _WorkspaceChangesState();
}

class _WorkspaceChangesState extends State<_WorkspaceChanges> {
  late _ReviewItem _item = widget.item;
  final _files = <String, _ReviewFile>{};
  final _scroll = ScrollController();
  String? _cursor, _error;
  bool _loading = false, _writing = false, _wrap = false, _full = false;

  bool get _complete =>
      !_loading &&
      !_writing &&
      _error == null &&
      _cursor == null &&
      _files.length == _item.count &&
      _item.revision.isNotEmpty;
  bool get _precise => _files.values.every((file) => file.precise);

  @override
  void initState() {
    super.initState();
    unawaited(_load());
  }

  @override
  void dispose() {
    _scroll.dispose();
    super.dispose();
  }

  Future<void> _load({bool reset = false}) async {
    if (_loading || _writing) return;
    setState(() {
      _loading = true;
      _error = null;
      if (reset) {
        _cursor = null;
        _files.clear();
        if (_scroll.hasClients) _scroll.jumpTo(0);
      }
    });
    try {
      if (reset) {
        final index = await _WorkspaceReviewIndex.load();
        if (!mounted) return;
        final item = [
          ...index.drafts,
          ...index.history,
        ].where((e) => e.id == _item.id).firstOrNull;
        if (item == null) throw StateError('工作区已关闭或已没有暂存改动，请返回列表。');
        _item = item;
      }
      if (_item.revision.isEmpty) throw StateError('缺少暂存版本，无法核对改动。');
      final page = await _reviewCall(
        'diff',
        workspaceId: _item.id,
        revision: _item.revision,
        cursor: _cursor,
      );
      if (!mounted) return;
      if (page['workspaceId'] != _item.id || page['stagedRevision'] != _item.revision) {
        throw StateError('STAGED_REVISION_CONFLICT');
      }
      final next = page['nextCursor'] as String?;
      if (page['truncated'] == true && (next == null || next.isEmpty || next == _cursor)) {
        throw StateError('差异未完整返回，无法继续读取。');
      }
      for (final file in page['files'] as List) {
        final target = _files.putIfAbsent(file['path'] as String, () => _ReviewFile(file));
        target.append((file['lines'] as List).map((line) => _ReviewLine(line)).toList());
      }
      _cursor = next == null || next.isEmpty ? null : next;
      if (_cursor == null &&
          (_files.length != _item.count ||
              _files.values.any((e) => e.lines.lastOrNull?.continued == true))) {
        throw StateError('差异不完整，请重新查看改动。');
      }
    } catch (error) {
      if (mounted) _error = _reviewError(error);
    } finally {
      if (mounted) setState(() => _loading = false);
    }
  }

  Future<void> _change(String action) async {
    if (!_complete) return;
    final item = _item;
    final (verb, explanation, expected, notice) = switch (action) {
      'apply' => (
        '应用改动',
        '将写入已审阅的 ${item.count} 个文件，并保存回退备份。请先保存编辑器中未保存的内容。',
        'APPLIED',
        '已应用 ${item.count} 个文件',
      ),
      'rollback' => ('回退改动', '将核对写入后的文件并从备份恢复。之后修改过的文件不会被覆盖。', 'ROLLED_BACK', '已回退改动'),
      'discard' => ('放弃暂存', '将放弃这个工作区的全部暂存改动，项目原文件保持不变。此操作无法撤销。', 'ROLLED_BACK', '已放弃暂存'),
      'cancel' => ('取消申请', '保留暂存内容，取消本次应用申请。', 'OPEN', '已取消申请，暂存内容已保留'),
      _ => throw ArgumentError.value(action),
    };
    final accepted = await showDialog<bool>(
      context: context,
      builder: (ctx) => AlertDialog(
        scrollable: true,
        title: Text(verb),
        content: Text('${item.path}\n\n$explanation'),
        actions: [
          TextButton(onPressed: () => Navigator.pop(ctx), child: const Text('返回审阅')),
          FilledButton(onPressed: () => Navigator.pop(ctx, true), child: Text(verb)),
        ],
      ),
    );
    if (accepted != true || !mounted || !_complete || !identical(item, _item)) return;
    setState(() => _writing = true);
    try {
      final response = await _reviewCall(action, workspaceId: item.id, revision: item.revision);
      if (!mounted) return;
      if ((response['workspaceId'] ?? response['id']) != item.id ||
          response['state'] != expected &&
              !(action == 'discard' && response['state'] == 'DISCARDED')) {
        throw StateError('未能核实操作结果，请刷新确认当前状态。');
      }
      Navigator.pop(context, notice);
    } catch (error) {
      if (mounted)
        setState(() {
          _writing = false;
          _error = _reviewError(error);
        });
    }
  }

  @override
  Widget build(BuildContext context) {
    final theme = Theme.of(context);
    final rows = <Object>[
      for (final file in _files.values) ...[file, if (file.expanded) ...file.lines],
    ];
    return PopScope(
      canPop: !_writing,
      child: Scaffold(
        appBar: AppBar(
          title: Text(_item.title, overflow: TextOverflow.ellipsis),
          actions: [
            IconButton(
              tooltip: _wrap ? '横向滚动' : '自动换行',
              icon: Icon(_wrap ? Icons.swap_horiz : Icons.wrap_text),
              onPressed: () => setState(() => _wrap = !_wrap),
            ),
            IconButton(
              tooltip: _full ? '退出全屏' : '全屏差异',
              icon: Icon(_full ? Icons.fullscreen_exit : Icons.fullscreen),
              onPressed: () => setState(() => _full = !_full),
            ),
          ],
        ),
        body: SafeArea(
          child: Column(
            children: [
              if (!_full) _summary(theme),
              if (_loading || _writing) const LinearProgressIndicator(minHeight: 2),
              Expanded(
                child: SelectionArea(
                  child: ListView.builder(
                    controller: _scroll,
                    padding: EdgeInsets.symmetric(horizontal: _full ? 0 : 8, vertical: 4),
                    itemCount: rows.length + 1,
                    itemBuilder: (context, i) {
                      if (i < rows.length) {
                        final row = rows[i];
                        if (row is _ReviewFile) return _fileHeader(theme, row);
                        return _code(theme, row as _ReviewLine);
                      }
                      if (_loading || _error != null) return const SizedBox.shrink();
                      if (_cursor != null) {
                        return TextButton.icon(
                          icon: const Icon(Icons.expand_more),
                          label: const Text('继续读取改动'),
                          onPressed: _writing ? null : _load,
                        );
                      }
                      return Padding(
                        padding: const EdgeInsets.all(16),
                        child: Text(
                          !_precise
                              ? '大文件仅显示可确认的改动，统计不完整'
                              : rows.isEmpty
                              ? '没有文件改动'
                              : '已显示全部改动',
                          textAlign: TextAlign.center,
                          style: theme.textTheme.bodySmall,
                        ),
                      );
                    },
                  ),
                ),
              ),
              if (_error != null) _errorBar(theme) else if (!_full) _actions(theme),
            ],
          ),
        ),
      ),
    );
  }

  Widget _summary(ThemeData theme) {
    final added = _files.values.fold(0, (n, file) => n + file.additions);
    final removed = _files.values.fold(0, (n, file) => n + file.deletions);
    final collapse = _files.values.any((file) => file.expanded);
    return Padding(
      padding: const EdgeInsets.only(left: 16, right: 4),
      child: Row(
        children: [
          Expanded(
            child: Wrap(
              crossAxisAlignment: WrapCrossAlignment.center,
              spacing: 8,
              children: [
                Text('${_item.count} 个文件'),
                if (_files.isNotEmpty) ...[
                  if (!_precise || _cursor != null) const Text('已加载'),
                  _totals(theme, added, removed),
                ],
              ],
            ),
          ),
          IconButton(
            tooltip: collapse ? '全部折叠' : '全部展开',
            icon: Icon(collapse ? Icons.unfold_less : Icons.unfold_more),
            onPressed: () => setState(() {
              for (final file in _files.values) {
                file.expanded = !collapse;
              }
            }),
          ),
          IconButton(
            tooltip: '重新读取差异',
            icon: const Icon(Icons.refresh),
            onPressed: _loading || _writing ? null : () => _load(reset: true),
          ),
        ],
      ),
    );
  }

  Widget _totals(ThemeData theme, int added, int removed) => Text.rich(
    TextSpan(
      children: [
        TextSpan(
          text: '+$added',
          style: TextStyle(color: AppTheme.successFor(theme.brightness == Brightness.dark)),
        ),
        TextSpan(
          text: '  −$removed',
          style: TextStyle(color: theme.colorScheme.error),
        ),
      ],
    ),
    style: theme.textTheme.labelLarge,
  );

  Widget _fileHeader(ThemeData theme, _ReviewFile file) {
    return Padding(
      key: ValueKey('file-${file.path}'),
      padding: const EdgeInsets.only(top: 8),
      child: Material(
        color: theme.colorScheme.surfaceContainer,
        borderRadius: BorderRadius.vertical(
          top: const Radius.circular(12),
          bottom: Radius.circular(file.expanded ? 0 : 12),
        ),
        clipBehavior: Clip.antiAlias,
        child: ListTile(
          dense: true,
          contentPadding: const EdgeInsets.symmetric(horizontal: 12),
          title: Text(file.path, style: theme.textTheme.titleSmall),
          subtitle: Wrap(
            spacing: 8,
            crossAxisAlignment: WrapCrossAlignment.center,
            children: [
              Text(file.label),
              if (file.first != null) Text('第 ${file.first} 行'),
              if (!file.precise) const Text('部分统计'),
              _totals(theme, file.additions, file.deletions),
            ],
          ),
          trailing: Icon(file.expanded ? Icons.expand_less : Icons.expand_more),
          onTap: () => setState(() => file.expanded = !file.expanded),
        ),
      ),
    );
  }

  Widget _code(ThemeData theme, _ReviewLine line) {
    final colors = theme.colorScheme;
    final dark = theme.brightness == Brightness.dark;
    final (sign, color) = switch (line.kind) {
      'add' => ('+', AppTheme.successFor(dark)),
      'remove' => ('−', colors.error),
      'hunk' => ('…', colors.primary),
      _ => (' ', colors.onSurfaceVariant),
    };
    final raw = line.text.toString();
    var end = line.visible.clamp(0, raw.length);
    if (end > 0 && end < raw.length && (raw.codeUnitAt(end - 1) & 0xfc00) == 0xd800) end--;
    final code = Text(
      raw.substring(0, end),
      softWrap: _wrap,
      style: TextStyle(
        color: line.kind == 'context' ? colors.onSurface : color,
        fontFamily: 'monospace',
        fontFamilyFallback: monoFontFallback,
        fontSize: 13,
        height: 1.6,
      ),
    );
    Widget number(int? n) => SizedBox(
      width: 36,
      child: Align(
        alignment: Alignment.topRight,
        child: FittedBox(
          fit: BoxFit.scaleDown,
          child: Text(
            n?.toString() ?? '',
            style: TextStyle(color: colors.onSurfaceVariant, fontSize: 11, height: 1.85),
          ),
        ),
      ),
    );
    return ColoredBox(
      color: line.kind == 'context' ? colors.surface : color.withValues(alpha: dark ? .15 : .09),
      child: Row(
        crossAxisAlignment: CrossAxisAlignment.start,
        children: [
          if (line.kind != 'hunk') ...[number(line.oldLine), number(line.newLine)],
          SizedBox(
            width: 22,
            child: Text(
              sign,
              textAlign: TextAlign.center,
              style: TextStyle(color: color, fontWeight: FontWeight.bold),
            ),
          ),
          Expanded(
            child: Column(
              crossAxisAlignment: CrossAxisAlignment.start,
              children: [
                if (_wrap || line.kind == 'hunk')
                  code
                else
                  SingleChildScrollView(
                    scrollDirection: Axis.horizontal,
                    primary: false,
                    child: code,
                  ),
                if (end < raw.length)
                  TextButton(
                    onPressed: () => setState(() => line.visible += 1024),
                    child: Text('展开长行 · 剩余 ${raw.length - end} 字符'),
                  )
                else if (line.continued)
                  const Text('此行未完，请继续读取')
                else if (line.eol == '' ||
                    line.kind != 'context' && line.eol != null && line.eol != '\n')
                  Text(
                    line.eol == ''
                        ? '文件末尾无换行'
                        : line.eol == '\r\n'
                        ? 'CRLF'
                        : 'CR',
                    style: theme.textTheme.labelSmall?.copyWith(color: colors.onSurfaceVariant),
                  ),
              ],
            ),
          ),
        ],
      ),
    );
  }

  Widget _errorBar(ThemeData theme) => Container(
    padding: const EdgeInsets.symmetric(horizontal: 16, vertical: 6),
    color: theme.colorScheme.errorContainer,
    constraints: BoxConstraints(maxHeight: MediaQuery.sizeOf(context).height * .38),
    child: SingleChildScrollView(
      child: Column(
        children: [
          SelectableText(_error!, style: TextStyle(color: theme.colorScheme.onErrorContainer)),
          FilledButton.tonal(onPressed: () => _load(reset: true), child: const Text('重新查看改动')),
        ],
      ),
    ),
  );

  Widget _actions(ThemeData theme) {
    if (!_item.staged && _item.state != 'APPLIED') return const SizedBox.shrink();
    return Material(
      color: theme.colorScheme.surfaceContainer,
      child: Padding(
        padding: const EdgeInsets.symmetric(horizontal: 12, vertical: 8),
        child: Row(
          children: [
            if (_item.staged) ...[
              if (_item.state == 'PENDING_APPROVAL')
                PopupMenuButton<String>(
                  tooltip: '更多操作',
                  enabled: _complete,
                  onSelected: _change,
                  itemBuilder: (_) => [
                    const PopupMenuItem(value: 'cancel', child: Text('取消申请并保留暂存')),
                  ],
                ),
              Flexible(
                child: TextButton(
                  onPressed: _complete ? () => _change('discard') : null,
                  style: TextButton.styleFrom(foregroundColor: theme.colorScheme.error),
                  child: const Text('放弃暂存'),
                ),
              ),
              const SizedBox(width: 8),
              Expanded(
                flex: 2,
                child: FilledButton(
                  key: const ValueKey('review-apply'),
                  onPressed: _complete && _item.count > 0 ? () => _change('apply') : null,
                  child: Text('应用这 ${_item.count} 个文件', textAlign: TextAlign.center),
                ),
              ),
            ] else
              Expanded(
                child: FilledButton.tonalIcon(
                  key: const ValueKey('review-rollback'),
                  icon: const Icon(Icons.restore),
                  onPressed: _complete && _item.backup != false
                      ? () => _change('rollback')
                      : null,
                  label: Text(_item.backup == false ? '备份不可用' : '回退改动'),
                ),
              ),
          ],
        ),
      ),
    );
  }
}
