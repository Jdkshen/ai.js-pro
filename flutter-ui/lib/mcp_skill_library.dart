part of 'main.dart';

Future<Map<String, dynamic>> _skillCall(
  String action, [
  Map<String, dynamic> args = const {},
]) async {
  final result = await LocalBridge.call('mcpSkillLibrary', {'action': action, ...args});
  if (result is! Map<String, dynamic> || result['ok'] == false) {
    throw StateError(result is Map ? (result['message'] ?? '技能书操作失败').toString() : '未收到技能书结果');
  }
  return result;
}

class McpSkillLibraryPage extends StatefulWidget {
  const McpSkillLibraryPage({super.key});
  @override
  State<McpSkillLibraryPage> createState() => _SkillLibraryState();
}

class _SkillLibraryState extends State<McpSkillLibraryPage> {
  late Future<Map<String, dynamic>> _list = _skillCall('list');
  String _query = '';
  String _source = '';

  void _reload() => setState(() {
    _list = _skillCall('list');
  });

  Future<void> _open([Map<String, dynamic>? item]) async {
    ScaffoldMessenger.of(context).removeCurrentSnackBar();
    final notice = await Navigator.push<String>(
      context,
      MaterialPageRoute(
        builder: (_) => _SkillEditor(name: item?['name'], source: item?['source']),
      ),
    );
    if (!mounted || notice == null) return;
    _reload();
    message(context, notice);
  }

  @override
  Widget build(BuildContext context) => Scaffold(
    appBar: AppBar(
      title: const Text('技能书'),
      actions: [
        IconButton(onPressed: _reload, tooltip: '刷新技能书', icon: const Icon(Icons.refresh)),
      ],
    ),
    floatingActionButton: FloatingActionButton.extended(
      onPressed: _open,
      icon: const Icon(Icons.add),
      label: const Text('新建技能'),
    ),
    body: SafeArea(
      child: FutureBuilder<Map<String, dynamic>>(
        future: _list,
        builder: (context, snapshot) {
          if (snapshot.hasError)
            return _ReviewNotice(_reviewError(snapshot.error!), onRetry: _reload);
          if (!snapshot.hasData) return const Center(child: CircularProgressIndicator());
          final items = (snapshot.data!['items'] as List? ?? [])
              .whereType<Map<String, dynamic>>()
              .where(
                (item) =>
                    (_source.isEmpty || item['source'] == _source) &&
                    [
                      item['name'],
                      item['description'],
                      item['engines'],
                      item['version'],
                    ].join(' ').toLowerCase().contains(_query),
              )
              .toList();
          return ListView.separated(
            keyboardDismissBehavior: ScrollViewKeyboardDismissBehavior.onDrag,
            padding: const EdgeInsets.fromLTRB(14, 8, 14, 96),
            itemCount: items.isEmpty ? 2 : items.length + 1,
            separatorBuilder: (_, _) => const SizedBox(height: 8),
            itemBuilder: (context, i) {
              if (i == 0)
                return Column(
                  crossAxisAlignment: CrossAxisAlignment.start,
                  children: [
                    TextField(
                      decoration: const InputDecoration(
                        prefixIcon: Icon(Icons.search),
                        hintText: '搜索名称、说明、引擎或版本',
                      ),
                      onChanged: (s) => setState(() => _query = s.trim().toLowerCase()),
                    ),
                    const SizedBox(height: 8),
                    Wrap(
                      spacing: 8,
                      children: [
                        for (final entry in const {
                          '': '全部',
                          'personal': '个人',
                          'builtin': '内置',
                        }.entries)
                          ChoiceChip(
                            showCheckmark: false,
                            label: Text(entry.value),
                            selected: _source == entry.key,
                            onSelected: (_) => setState(() => _source = entry.key),
                          ),
                      ],
                    ),
                  ],
                );
              if (items.isEmpty)
                return Padding(
                  padding: const EdgeInsets.symmetric(vertical: 48),
                  child: Text(
                    _query.isNotEmpty
                        ? '没有匹配的技能'
                        : _source == 'personal'
                        ? '尚未创建个人技能，可新建或从内置技能另存。'
                        : '暂无技能',
                    textAlign: TextAlign.center,
                  ),
                );
              final item = items[i - 1];
              final personal = item['source'] == 'personal';
              final version = (item['version'] ?? '').toString().trim();
              final theme = Theme.of(context);
              return Material(
                shape: GlassStyle.shape(theme.brightness == Brightness.dark),
                clipBehavior: Clip.antiAlias,
                color: theme.colorScheme.surfaceContainer,
                child: ListTile(
                  leading: Icon(personal ? Icons.edit_note : Icons.menu_book_outlined),
                  title: Text(item['name'].toString()),
                  subtitle: Text(
                    [
                      personal ? '个人' : version.isEmpty ? '内置' : '内置 $version',
                      if ((item['description'] ?? '').toString().isNotEmpty) item['description'],
                      if ((item['engines'] ?? '').toString().isNotEmpty) item['engines'],
                    ].join(' · '),
                    maxLines: 3,
                    overflow: TextOverflow.ellipsis,
                  ),
                  trailing: const Icon(Icons.chevron_right),
                  onTap: () => _open(item),
                ),
              );
            },
          );
        },
      ),
    ),
  );
}

class _SkillEditor extends StatefulWidget {
  final String? name, source;
  const _SkillEditor({this.name, this.source});
  @override
  State<_SkillEditor> createState() => _SkillEditorState();
}

class _SkillEditorState extends State<_SkillEditor> {
  final _name = TextEditingController();
  final _text = TextEditingController();
  String? _sha, _error;
  bool _loading = false, _busy = false, _copy = false, _dirty = false;
  bool get _builtin => !_copy && widget.source == 'builtin';
  bool get _existing => !_copy && widget.source == 'personal';
  bool get _editable => !_builtin && !_busy && !_loading;

  @override
  void initState() {
    super.initState();
    if (widget.name != null) unawaited(_read());
  }

  @override
  void dispose() {
    _text.dispose();
    _name.dispose();
    super.dispose();
  }

  Future<void> _read() async {
    setState(() {
      _loading = true;
      _error = null;
    });
    try {
      final data = await _skillCall('read', {'name': widget.name, 'source': widget.source});
      if (!mounted) return;
      final hash = data['sha256'] as String?;
      if (data['name'] != widget.name ||
          hash == null ||
          hash.isEmpty ||
          data['text'] is! String) {
        throw StateError('无法核对技能内容和版本，请重新读取。');
      }
      _name.text = widget.name!;
      _text.text = data['text'];
      _sha = hash;
    } catch (e) {
      if (mounted) _error = _reviewError(e);
    } finally {
      if (mounted) setState(() => _loading = false);
    }
  }

  Future<bool> _confirm(String title, String button) async {
    final ok = await showDialog<bool>(
      context: context,
      builder: (ctx) => AlertDialog(
        title: Text(title),
        actions: [
          TextButton(onPressed: () => Navigator.pop(ctx), child: const Text('取消')),
          FilledButton(onPressed: () => Navigator.pop(ctx, true), child: Text(button)),
        ],
      ),
    );
    return ok == true && mounted;
  }

  Future<void> _write({bool delete = false}) async {
    if (!_editable || (_existing && _sha == null)) return;
    final name = _name.text.trim();
    if (delete) {
      if (!_existing || !await _confirm('删除个人技能「$name」？', '删除')) return;
    } else {
      if (!RegExp(r'^[\u3400-\u9fffA-Za-z0-9_-]{1,64}$').hasMatch(name)) {
        setState(() => _error = '名称限 1–64 个汉字、字母、数字、下划线或短横线。');
        return;
      }
      if (_text.text.trim().isEmpty || utf8.encode(_text.text).length > 128 * 1024) {
        setState(() => _error = '请输入技能内容，UTF-8 编码后不能超过 128 KiB。');
        return;
      }
    }
    setState(() {
      _busy = true;
      _error = null;
    });
    try {
      final result = await _skillCall(delete ? 'delete' : 'save', {
        'name': name,
        if (!delete) 'text': _text.text,
        if (_existing) 'expectedSha256': _sha,
      });
      if (result['ok'] != true) throw StateError('操作结果未确认，请刷新技能书。');
      if (mounted) Navigator.pop(context, delete ? '已删除个人技能' : '已保存个人技能');
    } catch (e) {
      if (mounted)
        setState(() {
          _busy = false;
          _error = _reviewError(e);
        });
    }
  }

  void _markDirty(String _) {
    if (!_dirty) setState(() => _dirty = true);
  }

  @override
  Widget build(BuildContext context) {
    final failedRead = widget.name != null && _sha == null;
    return PopScope<String>(
      canPop: !_busy && !_dirty,
      onPopInvokedWithResult: (didPop, _) async {
        if (!didPop && !_busy && _dirty && await _confirm('放弃未保存的改动？', '放弃') && context.mounted) {
          Navigator.pop(context);
        }
      },
      child: Scaffold(
        appBar: AppBar(
          title: Text(
            _builtin
                ? '内置技能'
                : _existing
                ? '编辑个人技能'
                : '新建个人技能',
          ),
          actions: [
            if (!failedRead && _existing)
              IconButton(
                tooltip: '删除个人技能',
                icon: const Icon(Icons.delete_outline),
                onPressed: _busy ? null : () => _write(delete: true),
              ),
            if (!failedRead && !_builtin)
              TextButton(onPressed: _editable ? _write : null, child: const Text('保存')),
          ],
        ),
        body: SafeArea(
          child: _loading
              ? const Center(child: CircularProgressIndicator())
              : failedRead
              ? _ReviewNotice(_error ?? '读取失败', onRetry: _read)
              : Padding(
                  padding: const EdgeInsets.fromLTRB(16, 4, 16, 10),
                  child: Column(
                    crossAxisAlignment: CrossAxisAlignment.stretch,
                    children: [
                      if (_existing || _builtin)
                        Text(
                          _name.text,
                          style: Theme.of(context).textTheme.titleMedium,
                          maxLines: 2,
                          overflow: TextOverflow.ellipsis,
                        )
                      else
                        TextField(
                          controller: _name,
                          enabled: _editable,
                          onChanged: _markDirty,
                          decoration: const InputDecoration(labelText: '技能名称'),
                        ),
                      const SizedBox(height: 10),
                      Expanded(
                        child: TextField(
                          controller: _text,
                          onChanged: _markDirty,
                          expands: true,
                          maxLines: null,
                          minLines: null,
                          textAlignVertical: TextAlignVertical.top,
                          readOnly: !_editable,
                          style: const TextStyle(
                            fontFamily: 'monospace',
                            fontFamilyFallback: monoFontFallback,
                            height: 1.45,
                          ),
                          decoration: InputDecoration(
                            hintText: '使用 Markdown 编写操作说明和示例',
                            filled: true,
                            fillColor: Theme.of(context).colorScheme.surfaceContainerLow,
                          ),
                        ),
                      ),
                      if (_builtin)
                        FilledButton.tonalIcon(
                          onPressed: () => setState(() {
                            _copy = true;
                            _name.clear();
                          }),
                          icon: const Icon(Icons.copy_outlined),
                          label: const Text('另存为个人技能'),
                        ),
                      if (_busy) const LinearProgressIndicator(),
                      if (_error != null)
                        Text(
                          _error!,
                          maxLines: 3,
                          overflow: TextOverflow.ellipsis,
                          style: TextStyle(color: Theme.of(context).colorScheme.error),
                        ),
                    ],
                  ),
                ),
        ),
      ),
    );
  }
}
