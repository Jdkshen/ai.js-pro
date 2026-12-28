part of 'main.dart';

/// The phone side always uses the system picker. Only the guest's Download
/// subtree is navigable here.
class _GuestFiles extends StatefulWidget {
  const _GuestFiles({required this.vmos, required this.target});

  final bool vmos;
  final Map<String, String> target;

  @override
  State<_GuestFiles> createState() => _GuestFilesState();
}

class _GuestFilesState extends State<_GuestFiles> {
  String _path = '';
  List<Map<String, dynamic>> _entries = [];
  bool _truncated = false;
  static const int _pageSize = 80;
  int _offset = 0;
  int _total = 0;
  String? _busy;
  String? _error;
  String? _notice;

  @override
  void initState() {
    super.initState();
    unawaited(_read(''));
  }

  Future<void> _read(String target, {int offset = 0}) async {
    if (_busy != null) return;
    setState(() {
      _busy = '正在读取虚拟机目录';
      _error = null;
    });
    try {
      final value = await LocalBridge.call(
        widget.vmos ? 'androidVmosControl' : 'androidGuestVmControl',
        {
          'action': 'files',
          ...widget.target,
          if (widget.vmos)
            'directory': target
          else ...{
            'offset': offset,
            'limit': _pageSize,
          },
        },
      );
      final items = (value['entries'] as List)
          .map((e) => Map<String, dynamic>.from(e as Map))
          .toList();
      if (!mounted) return;
      setState(() {
        if (_path != target) _notice = null;
        _path = target;
        _entries = items;
        _truncated = value['truncated'] == true;
        _total = value['total'] as int? ?? items.length;
        _offset = offset;
      });
    } catch (e) {
      if (mounted) setState(() => _error = BridgeCall.readable(e));
    } finally {
      if (mounted) setState(() => _busy = null);
    }
  }

  Future<void> _transfer([String? leaf]) async {
    if (_busy != null) return;
    final upload = leaf == null;
    setState(() {
      _notice = null;
      _busy = upload ? '选择手机文件并传入' : '选择手机保存位置';
      _error = null;
    });
    var reload = false;
    try {
      final result = await LocalBridge.call('androidVmDocument', {
        'backend': widget.vmos ? 'vmos' : 'internal',
        ...widget.target,
        'action': upload ? 'push' : 'pull',
        if (widget.vmos) 'directory': _path,
        if (leaf != null) 'name': leaf,
      });
      if (!mounted || result == null) return;
      final bytes = result['bytes'];
      if (bytes is! num) throw const FormatException('未收到传输结果');
      _notice = '${upload ? "已传入虚拟机" : "已保存到手机"} · ${formatSize(bytes)}';
      reload = upload;
    } catch (e) {
      if (mounted) setState(() => _error = BridgeCall.readable(e));
    } finally {
      if (mounted) setState(() => _busy = null);
    }
    if (reload && mounted) await _read(_path);
  }

  Future<void> _share(String name) async {
    if (_busy != null || widget.vmos) return;
    setState(() {
      _busy = '准备手机分享';
      _error = _notice = null;
    });
    try {
      final result = await LocalBridge.call('androidGuestVmControl', {
        'action': 'phone_share',
        ...widget.target,
        'fileName': name,
      });
      if (result is! Map || result['opened'] != true)
        throw StateError('未打开手机分享面板');
      _notice = '已打开手机分享面板，传输结果请在接收端确认';
    } catch (e) {
      _error = BridgeCall.readable(e);
    } finally {
      if (mounted) setState(() => _busy = null);
    }
  }

  @override
  Widget build(BuildContext context) {
    final cs = Theme.of(context).colorScheme;
    final enabled = _busy == null;
    final parent = _path.contains('/')
        ? _path.substring(0, _path.lastIndexOf('/'))
        : '';
    return Scaffold(
      appBar: AppBar(
        title: const Text('文件互传'),
        actions: [
          if (_entries.length > 6)
            IconButton(
              tooltip: '从手机传入当前目录',
              onPressed: enabled ? () => _transfer() : null,
              icon: const Icon(Icons.file_upload_outlined),
            ),
          IconButton(
            tooltip: '刷新目录',
            onPressed: enabled ? () => _read(_path, offset: _offset) : null,
            icon: const Icon(Icons.refresh_rounded),
          ),
        ],
      ),
      body: SafeArea(
        child: CustomScrollView(
          // Keep long transfer notices and the pager reachable in landscape
          // and with larger fonts. Page changes start at the first new file.
          key: ValueKey((_path, _offset)),
          slivers: [
            SliverList.list(
              children: [
                ListTile(
                  contentPadding: const EdgeInsets.symmetric(horizontal: 16),
                  leading: _path.isEmpty
                      ? Icon(Icons.folder_open_rounded, color: cs.primary)
                      : IconButton(
                          tooltip: '上级目录',
                          onPressed: enabled ? () => _read(parent) : null,
                          icon: const Icon(Icons.arrow_upward_rounded),
                        ),
                  title: Text(
                    !widget.vmos
                        ? 'Download/AIjsPro'
                        : _path.isEmpty
                        ? 'Download'
                        : 'Download/$_path',
                    maxLines: 2,
                    overflow: TextOverflow.ellipsis,
                  ),
                  subtitle: Text(
                    _notice ??
                        (widget.vmos ? 'VMOS+ · 客体目录' : '内置 Android · 共享文件'),
                  ),
                ),
                if (_busy != null)
                  const LinearProgressIndicator(minHeight: 2)
                else
                  const Divider(height: 1),
                if (_busy != null)
                  Padding(
                    padding: const EdgeInsets.all(12),
                    child: Text(_busy!),
                  ),
                if (_error != null)
                  Padding(
                    padding: const EdgeInsets.all(14),
                    child: Text(
                      _error!,
                      maxLines: 5,
                      overflow: TextOverflow.ellipsis,
                      style: TextStyle(color: cs.error),
                    ),
                  ),
                if (_truncated)
                  const Padding(
                    padding: EdgeInsets.all(8),
                    child: Text('仅显示前 500 项，请在虚拟机中整理目录。'),
                  ),
              ],
            ),
            if (_entries.isEmpty)
              SliverToBoxAdapter(
                child: Padding(
                  padding: const EdgeInsets.all(20),
                  child: Center(
                    child: Text(
                      enabled && _error == null ? '这里还没有文件' : '',
                      style: TextStyle(color: cs.onSurfaceVariant),
                    ),
                  ),
                ),
              )
            else
              SliverList.builder(
                itemCount: _entries.length,
                itemBuilder: (context, index) {
                  final row = _entries[index], name = row['name'].toString();
                  final folder = row['directory'] == true;
                  final size = row['size'];
                  void open() {
                    if (folder) {
                      _read(_path.isEmpty ? name : '$_path/$name');
                    } else {
                      _transfer(name);
                    }
                  }

                  return ListTile(
                    enabled: enabled,
                    onTap: open,
                    leading: Icon(
                      folder
                          ? Icons.folder_rounded
                          : Icons.insert_drive_file_outlined,
                      color: folder ? cs.primary : cs.onSurfaceVariant,
                    ),
                    title: Text(
                      name,
                      maxLines: 2,
                      overflow: TextOverflow.ellipsis,
                    ),
                    subtitle: folder || size is! num
                        ? null
                        : Text(formatSize(size)),
                    trailing: folder
                        ? const Icon(Icons.chevron_right)
                        : Row(
                            mainAxisSize: MainAxisSize.min,
                            children: [
                              if (!widget.vmos)
                                IconButton(
                                  tooltip: '分享或蓝牙发送',
                                  onPressed: enabled
                                      ? () => _share(name)
                                      : null,
                                  icon: const Icon(Icons.share_outlined),
                                ),
                              IconButton(
                                tooltip: '保存到手机',
                                onPressed: enabled ? open : null,
                                icon: const Icon(Icons.file_download_outlined),
                              ),
                            ],
                          ),
                  );
                },
              ),
            SliverFillRemaining(
              hasScrollBody: false,
              child: Column(
                mainAxisAlignment: MainAxisAlignment.end,
                children: [
                  if (!widget.vmos && (_offset > 0 || _total > _pageSize))
                    Row(
                      mainAxisAlignment: MainAxisAlignment.center,
                      children: [
                        IconButton(
                          tooltip: '上一页',
                          icon: const Icon(Icons.chevron_left),
                          onPressed: enabled && _offset > 0
                              ? () => _read('', offset: _offset - _pageSize)
                              : null,
                        ),
                        Flexible(
                          child: Text(
                            '第 ${_offset ~/ _pageSize + 1} 页 · 共 $_total 项',
                            textAlign: TextAlign.center,
                          ),
                        ),
                        IconButton(
                          tooltip: '下一页',
                          icon: const Icon(Icons.chevron_right),
                          onPressed: enabled && _offset + _pageSize < _total
                              ? () => _read('', offset: _offset + _pageSize)
                              : null,
                        ),
                      ],
                    ),
                  Padding(
                    padding: const EdgeInsets.fromLTRB(16, 8, 16, 14),
                    child: Column(
                      children: [
                        Text(
                          widget.vmos
                              ? '点文件保存到手机 · 单文件不超过 2 GiB · 同名不覆盖'
                              : '点文件保存到手机 · 单文件不超过 512 MiB · 同名不覆盖',
                          textAlign: TextAlign.center,
                          style: Theme.of(context).textTheme.bodySmall,
                        ),
                        const SizedBox(height: 10),
                        SizedBox(
                          width: double.infinity,
                          child: FilledButton.icon(
                            onPressed: enabled ? () => _transfer() : null,
                            icon: const Icon(Icons.file_upload_outlined),
                            label: const Text('从手机传入当前目录'),
                          ),
                        ),
                      ],
                    ),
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
