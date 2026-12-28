part of 'main.dart';

const _textWindow = 16 * 1024;
const _hexWindow = 512;

// Page boundaries are fixed byte multiples so jumping is constant-time.
// A split Unicode character or CRLF belongs to the page where it starts.
String decodePreviewWindow(List<int> bytes, int offset) {
  final prefix = offset == 0 ? 0 : 1;
  var start = prefix;
  var end = (prefix + _textWindow).clamp(0, bytes.length);
  bool continuation(int i) => (bytes[i] & 0xc0) == 0x80;
  if (prefix != 0) {
    while (start < end && continuation(start)) {
      start++;
    }
    if (start == 1 && start < end && bytes[0] == 13 && bytes[start] == 10) {
      start++;
    }
  }
  if (end < bytes.length && bytes[end - 1] == 13 && bytes[end] == 10) {
    end++;
  } else {
    while (end < bytes.length && continuation(end)) {
      end++;
    }
  }
  // A noninitial U+FEFF is real content, not a BOM.
  final text = utf8.decode([32, ...bytes.sublist(start, end)]).substring(1);
  if (text.contains('\x00')) throw const FormatException('二进制数据');
  return text;
}

String _previewHex(List<int> bytes, int offset) {
  final result = StringBuffer();
  for (var i = 0; i < bytes.length; i += 16) {
    final row = bytes.skip(i).take(16);
    result.writeln(
      (offset + i).toRadixString(16).padLeft(8, '0') +
          '  ' +
          row
              .map((b) => b.toRadixString(16).padLeft(2, '0'))
              .join(' ')
              .padRight(47) +
          '  ' +
          String.fromCharCodes(row.map((b) => b >= 32 && b < 127 ? b : 46)),
    );
  }
  return result.toString();
}

class FilePreviewPage extends StatefulWidget {
  const FilePreviewPage({
    super.key,
    required this.path,
    this.allowEdit = false,
  });
  final String path;
  final bool allowEdit;

  @override
  State<FilePreviewPage> createState() => _FilePreviewPageState();
}

class _FilePreviewPageState extends State<FilePreviewPage> {
  String version = '', content = '';
  String? error;
  int size = 0, offset = 0;
  bool hex = false, loading = false;
  int get step => hex ? _hexWindow : _textWindow;
  int get count => size == 0 ? 1 : (size + step - 1) ~/ step;

  @override
  void initState() {
    super.initState();
    load(0);
  }

  Future<void> load(int target, {bool? binary, bool reset = false}) async {
    if (loading) return;
    setState(() {
      loading = true;
      if (reset) version = '';
      error = null;
    });
    try {
      var mode = binary ?? hex;
      final page = await LocalBridge.call('previewFilePage', {
        'path': widget.path,
        'offset': target,
        'hex': mode,
        if (!reset && version.isNotEmpty) 'version': version,
      }) as Map;
      if (!mounted) return;
      final bytes = base64Decode(page['bytes'] as String);
      var nextOffset = target;
      if (!mode) {
        try {
          content = decodePreviewWindow(bytes, target);
        } on FormatException {
          mode = true;
          if (binary == false) {
            // A text window covers 32 hex pages. A failed switch must not
            // silently return to the first hex page of the window.
            if (hex && !reset) nextOffset = offset;
            message(context, '本页含二进制或非 UTF-8 数据，使用十六进制显示');
          }
        }
      }
      if (mode) {
        final prefix = (binary ?? hex) || target == 0 ? 0 : 1;
        content = _previewHex(
          bytes.skip(prefix + nextOffset - target).take(_hexWindow).toList(),
          nextOffset,
        );
      }
      size = page['size'] as int;
      version = page['version'] as String;
      offset = nextOffset;
      hex = mode;
    } catch (failure) {
      error = BridgeCall.readable(failure);
    } finally {
      if (mounted) setState(() => loading = false);
    }
  }

  Future<void> jump() async {
    int? value;
    final form = GlobalKey<FormState>();
    final target = await showDialog<int>(
      context: context,
      builder: (dialog) => AlertDialog(
        scrollable: true,
        title: const Text('跳到指定页'),
        content: Form(
          key: form,
          child: TextFormField(
            autofocus: true,
            keyboardType: TextInputType.number,
            decoration: InputDecoration(labelText: '页码（1–$count）'),
            validator: (s) {
              value = int.tryParse(s ?? '');
              return value == null || value! < 1 || value! > count
                  ? '页码超出范围'
                  : null;
            },
          ),
        ),
        actions: [
          TextButton(
            onPressed: () => Navigator.pop(dialog),
            child: const Text('取消'),
          ),
          FilledButton(
            onPressed: () {
              if (form.currentState!.validate()) Navigator.pop(dialog, value);
            },
            child: const Text('跳转'),
          ),
        ],
      ),
    );
    if (mounted && target != null) await load((target - 1) * step);
  }

  @override
  Widget build(BuildContext context) {
    final media = MediaQuery.of(context);
    final compact = media.size.width - media.padding.horizontal < 300 ||
        media.textScaler.scale(14) > 18;
    final name = widget.path.split('/').last;
    final style = TextStyle(
      fontFamily: 'monospace',
      fontSize: hex ? 12 : 14,
      height: 1.5,
    );
    final text = SelectableText(
      content.isEmpty ? '（本页无文本）' : content,
      style: style,
    );
    final enabled = !loading && error == null;
    return Scaffold(
      backgroundColor: GlassBackground.colourFor(
        Theme.of(context).brightness == Brightness.dark,
      ),
      appBar: AppBar(
        title: Tooltip(
          message: name,
          child: Text(name, maxLines: 1, overflow: TextOverflow.ellipsis),
        ),
        actions: [
          if (widget.allowEdit && !hex && compact)
            IconButton(
              tooltip: '编辑完整文件',
              icon: const Icon(Icons.edit_outlined),
              onPressed: enabled ? () => Navigator.pop(context, true) : null,
            )
          else if (widget.allowEdit && !hex)
            TextButton(
              onPressed: enabled ? () => Navigator.pop(context, true) : null,
              child: const Text('编辑完整文件'),
            ),
        ],
      ),
      body: SafeArea(
        child: LayoutBuilder(builder: (context, viewport) => Column(
          children: [
            if (viewport.maxHeight >= 130)
            Padding(
              padding: const EdgeInsets.symmetric(horizontal: 16),
              child: Row(
                children: [
                  Expanded(
                    child: Text(
                      compact ? '只读 · ${formatSize(size)}' : '只读 · $size 字节',
                      maxLines: 2,
                      overflow: TextOverflow.ellipsis,
                    ),
                  ),
                  Flexible(
                    child: TextButton(
                      onPressed: enabled
                          ? () => load(
                              hex ? offset ~/ _textWindow * _textWindow : offset,
                              binary: !hex,
                            )
                          : null,
                      child: Text(
                        hex ? '切换文本' : compact ? '十六进制' : '切换十六进制',
                        maxLines: 2,
                        overflow: TextOverflow.ellipsis,
                      ),
                    ),
                  ),
                ],
              ),
            ),
            if (loading && version.isNotEmpty)
              const SizedBox(height: 1, child: LinearProgressIndicator())
            else
              const Divider(height: 1),
            Expanded(
              child: loading && version.isEmpty
                  ? const Center(child: CircularProgressIndicator())
                  : error != null
                  ? SingleChildScrollView(
                      padding: const EdgeInsets.all(16),
                      child: Column(
                        mainAxisSize: MainAxisSize.min,
                        children: [
                          Text(error!, textAlign: TextAlign.center),
                          TextButton(
                            onPressed: () =>
                                load(0, reset: true, binary: false),
                            child: const Text('从头重新读取'),
                          ),
                        ],
                      ),
                    )
                  : SingleChildScrollView(
                      key: ValueKey((offset, hex, version)),
                      padding: const EdgeInsets.all(16),
                      child: hex
                          ? SingleChildScrollView(
                              scrollDirection: Axis.horizontal,
                              child: text,
                            )
                          : text,
                    ),
            ),
            const Divider(height: 1),
            Row(
              mainAxisAlignment: MainAxisAlignment.spaceEvenly,
              children: [
                IconButton(
                  tooltip: '上一页',
                  onPressed: enabled && offset > 0
                      ? () => load(offset - step)
                      : null,
                  icon: const Icon(Icons.chevron_left),
                ),
                Flexible(
                  child: TextButton(
                    onPressed: enabled && count > 1 ? jump : null,
                    child: Text(
                      '第 ${offset ~/ step + 1} / $count 页',
                      maxLines: 1,
                      overflow: TextOverflow.ellipsis,
                    ),
                  ),
                ),
                IconButton(
                  tooltip: '下一页',
                  onPressed: enabled && offset + step < size
                      ? () => load(offset + step)
                      : null,
                  icon: const Icon(Icons.chevron_right),
                ),
              ],
            ),
          ],
        )),
      ),
    );
  }
}
