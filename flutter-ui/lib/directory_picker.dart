part of 'main.dart';

Future<String> _saveScriptRoot(String path, String previous) async {
  final result = await LocalBridge.call('scriptsRoot', {
    'path': path,
    'expectedRoot': previous,
  });
  if (result is! Map || result['path'] is! String || result['saved'] != true) {
    throw StateError('目录保存结果未确认');
  }
  return result['path'] as String;
}

/// Never copy, move or overwrite the user's scripts as part of this switch.
Future<bool> _confirmScriptWorkspace(BuildContext context, {String? restore}) async {
  return await showDialog<bool>(
    context: context,
    builder: (context) => AlertDialog(
      scrollable: true,
      title: Text(restore == null ? '改用应用专属目录？' : '恢复原目录？'),
      content: Text(restore == null
          ? '这里可以直接读写脚本，不需要共享存储权限。原文件不会移动，可从「新建 → 导入」选择文件。'
            '\n\n卸载应用或清除数据会删除专属目录，请提前分享备份。'
            '\n\n如已开启 MCP，切换后请重启 MCP 服务。'
          : '将切回 $restore。专属目录里的文件会保留，不会自动合并。'
            '\n\n如已开启 MCP，切换后请重启 MCP 服务。'),
      actions: [
        TextButton(onPressed: () => Navigator.pop(context, false), child: const Text('取消')),
        FilledButton(onPressed: () => Navigator.pop(context, true), child: const Text('切换目录')),
      ],
    ),
  ) == true;
}

Future<String> _selectScriptWorkspace(String current, {bool restore = false}) async {
  final reply = await LocalBridge.call('scriptsRoot', {
    'workspace': restore ? 'previous' : 'private',
    'expectedRoot': current,
  });
  if (reply is! Map || reply['saved'] != true || reply['path'] is! String ||
      (reply['path'] as String).isEmpty || reply['privateWorkspace'] != !restore) {
    throw StateError('目录保存结果未确认，请刷新后重试');
  }
  return reply['path'] as String;
}

/// The picker has its own cursor. Only the caller can commit a workspace change.
class _DirectoryPicker extends StatefulWidget {
  final String initial, root;
  final bool settings, showHidden;
  const _DirectoryPicker({
    required this.initial,
    required this.root,
    required this.settings,
    required this.showHidden,
  });

  static bool within(String path, String root) =>
      path == root || path.startsWith(root.endsWith('/') ? root : '$root/');

  static Future<String?> open(
    BuildContext context, {
    required String initial,
    required String root,
    bool settings = false,
    bool showHidden = false,
  }) => Navigator.push<String>(
    context,
    MaterialPageRoute(
      builder: (_) => _DirectoryPicker(
        initial: initial,
        root: root,
        settings: settings,
        showHidden: showHidden,
      ),
    ),
  );

  @override
  State<_DirectoryPicker> createState() => _DirectoryPickerState();
}

class _DirectoryPickerState extends State<_DirectoryPicker> {
  late final input = TextEditingController(text: widget.initial);
  late bool hidden = widget.showHidden;
  String? path, error;
  String base = '', storage = '';
  bool writable = false, truncated = false, loading = false;
  List<String> folders = const [];

  @override
  void initState() {
    super.initState();
    browse(widget.initial);
  }

  @override
  void dispose() {
    input.dispose();
    super.dispose();
  }

  Future<void> browse(String target, {String? create}) async {
    if (loading) return;
    FocusManager.instance.primaryFocus?.unfocus();
    setState(() {
      loading = true;
      error = null;
    });
    try {
      final reply = await LocalBridge.call('scriptsRoot', {
        'browse': target,
        'showHidden': hidden,
        if (create != null) 'newFolder': create,
      });
      if (!mounted) return;
      if (reply is! Map ||
          reply['folders'] is! List ||
          reply['base'] is! String ||
          reply['storage'] is! String ||
          reply['path'] is! String) {
        throw StateError('未收到文件夹列表');
      }
      final directory = reply['path'] as String;
      if (!_DirectoryPicker.within(directory, reply['base'] as String)) {
        throw StateError('返回的文件夹不在所选位置');
      }
      final names = List<String>.from(reply['folders'] as List);
      setState(() {
        path = directory;
        base = reply['base'] as String;
        storage = reply['storage'] as String;
        folders = names;
        writable = reply['writable'] == true;
        truncated = reply['truncated'] == true;
        input.value = TextEditingValue(
          text: directory,
          selection: TextSelection.collapsed(offset: directory.length),
        );
      });
    } catch (e) {
      if (mounted) {
        setState(() => error = e is StateError ? e.message : e.toString());
      }
    } finally {
      if (mounted) setState(() => loading = false);
    }
  }

  Future<void> newFolder() async {
    final name = await showDialog<String>(
      context: context,
      builder: (_) => _WorkspaceNameDialog(
        title: '新建文件夹',
        initialName: '',
        existing: folders,
        confirm: '新建',
      ),
    );
    if (mounted && name != null) await browse(path!, create: name);
  }

  Widget trail() {
    final directory = path!;
    final parts = <(String, String)>[(base, base == storage ? '内部存储' : '脚本目录')];
    var target = base;
    for (final name in directory.substring(base.length).split('/')) {
      if (name.isEmpty) continue;
      target = target.endsWith('/') ? '$target$name' : '$target/$name';
      parts.add((target, name));
    }
    return SingleChildScrollView(
      key: ValueKey('trail-$directory'),
      scrollDirection: Axis.horizontal,
      reverse: true,
      child: Row(
        children: [
          for (final (destination, label) in parts) ...[
            if (destination != base) const Icon(Icons.chevron_right, size: 16),
            TextButton(
              onPressed: loading || destination == directory
                  ? null
                  : () => browse(destination),
              style: TextButton.styleFrom(
                disabledForegroundColor: Theme.of(context)
                    .colorScheme
                    .onSurface,
              ),
              child: Text(label),
            ),
          ],
        ],
      ),
    );
  }

  @override
  Widget build(BuildContext context) {
    final colors = Theme.of(context).colorScheme;
    final typed = input.text.trim();
    final editing = typed != path;
    final outside =
        path != null && !_DirectoryPicker.within(path!, widget.root);
    final canChoose =
        !loading &&
        typed.isNotEmpty &&
        (widget.settings
            ? editing || writable
            : !editing && (!outside || writable));
    final label = widget.settings
        ? '保存'
        : outside
        ? '设为脚本目录'
        : '打开此目录';
    final note = widget.settings
        ? '新目录会自动创建，原文件不会移动。'
        : editing
        ? '请先前往目标目录。'
        : outside
        ? '此位置在脚本目录外，切换后原文件不会移动。'
        : null;

    return Scaffold(
      appBar: AppBar(
        title: Text(widget.settings ? '脚本目录' : '选择目录'),
        actions: [
          IconButton(
            tooltip: '新建文件夹',
            onPressed: loading || !writable || editing ? null : newFolder,
            icon: const Icon(Icons.create_new_folder_outlined),
          ),
          IconButton(
            tooltip: hidden ? '隐藏点开头的文件夹' : '显示隐藏文件夹',
            icon: Icon(
              hidden
                  ? Icons.visibility_outlined
                  : Icons.visibility_off_outlined,
            ),
            onPressed: loading || editing
                ? null
                : () {
                    hidden = !hidden;
                    browse(path!);
                  },
          ),
        ],
      ),
      body: SafeArea(
        child: Column(
          children: [
            Padding(
              padding: const EdgeInsets.fromLTRB(16, 8, 16, 0),
              child: TextField(
                controller: input,
                enabled: !loading,
                autocorrect: false,
                textInputAction: TextInputAction.go,
                onChanged: (_) => setState(() => error = null),
                onSubmitted: (value) => browse(value.trim()),
                decoration: InputDecoration(
                  labelText: '目录路径',
                  border: const OutlineInputBorder(),
                  prefixIcon: IconButton(
                    tooltip: '前往内部存储',
                    onPressed: loading ? null : () => browse(''),
                    icon: const Icon(Icons.phone_android_outlined),
                  ),
                  suffixIcon: IconButton(
                    tooltip: '前往',
                    onPressed: loading ? null : () => browse(input.text.trim()),
                    icon: const Icon(Icons.arrow_forward_rounded),
                  ),
                ),
              ),
            ),
            if (path != null)
              Row(
                children: [
                  IconButton(
                    tooltip: '上一级',
                    onPressed: loading || path == base
                        ? null
                        : () => browse(Directory(path!).parent.path),
                    icon: const Icon(Icons.arrow_upward_rounded),
                  ),
                  Expanded(
                    child: Align(
                      alignment: Alignment.centerLeft,
                      child: trail(),
                    ),
                  ),
                  IconButton(
                    tooltip: '返回脚本目录',
                    onPressed: loading ? null : () => browse(widget.root),
                    icon: const Icon(Icons.home_outlined),
                  ),
                ],
              ),
            if (loading)
              const LinearProgressIndicator(minHeight: 1)
            else
              const Divider(height: 1),
            Expanded(
              child: ListView.builder(
                key: ValueKey('folders-$path-${error != null}'),
                itemCount: folders.length + 1,
                itemBuilder: (context, i) {
                  if (i == 0) {
                    if (error != null) {
                      return ListTile(
                        title: Text(
                          error!,
                          style: TextStyle(color: colors.error),
                        ),
                        trailing: TextButton(
                          onPressed: () => browse(''),
                          child: const Text('内部存储'),
                        ),
                      );
                    }
                    if (!loading && folders.isEmpty) {
                      return const ListTile(title: Text('没有子文件夹'));
                    }
                    if (truncated) {
                      return const ListTile(title: Text('文件夹过多，请直接输入目标路径'));
                    }
                    return const SizedBox.shrink();
                  }
                  final name = folders[i - 1];
                  return ListTile(
                    leading: Icon(Icons.folder_outlined, color: colors.primary),
                    title: Text(
                      name,
                      maxLines: 2,
                      overflow: TextOverflow.ellipsis,
                    ),
                    trailing: const Icon(Icons.chevron_right),
                    onTap: loading ? null : () => browse('$path/$name'),
                  );
                },
              ),
            ),
            Padding(
              padding: const EdgeInsets.fromLTRB(16, 8, 16, 12),
              child: Row(
                children: [
                  Expanded(
                    child: note == null
                        ? const SizedBox.shrink()
                        : Text(
                            note,
                            style: Theme.of(context).textTheme.bodySmall,
                          ),
                  ),
                  const SizedBox(width: 12),
                  FilledButton(
                    onPressed: canChoose
                        ? () => Navigator.pop(
                            context,
                            widget.settings ? input.text.trim() : path!,
                          )
                        : null,
                    child: Text(label),
                  ),
                ],
              ),
            ),
          ],
        ),
      ),
    );
  }
}
