part of 'main.dart';

class McpTestPage extends StatefulWidget {
  final bool active;
  const McpTestPage({super.key, required this.active});

  @override
  State<McpTestPage> createState() => _McpTestPageState();
}

class _McpTestPageState extends State<McpTestPage> {
  final _json = TextEditingController(text: '{}');
  final _jsonDetailsStorage = PageStorageBucket();
  final _scroll = ScrollController();
  final _values = <String, String>{};
  static const _pretty = JsonEncoder.withIndent('  ');

  McpTestClient? _client;
  List<McpTestTool> _tools = const [];
  McpTestTool? _tool;
  McpTestResult? _result;
  Map<String, dynamic>? _request;
  String? _preview;
  Uint8List? _image;
  String? _connectionError;
  String? _message;
  bool? _serviceRunning;
  bool _core = true;
  bool _jsonMode = false;
  bool _jsonEdited = false;
  bool _loading = false;
  bool _running = false;
  bool _picking = false;
  bool _canceled = false;
  int? _port;
  int _attempt = 0;
  int _reviewRevision = 0;

  bool get _busy => _loading || _running;

  @override
  void initState() {
    super.initState();
    if (widget.active) unawaited(_refresh());
  }

  @override
  void didUpdateWidget(covariant McpTestPage oldWidget) {
    super.didUpdateWidget(oldWidget);
    if (widget.active && !oldWidget.active) unawaited(_refresh());
  }

  @override
  void dispose() {
    _client?.close();
    _json.dispose();
    _scroll.dispose();
    super.dispose();
  }

  Future<void> _refresh({bool start = false}) async {
    if (_busy || !widget.active) return;
    setState(() {
      _loading = true;
      _connectionError = null;
      _reviewRevision++;
    });
    _client?.close();
    _client = null;
    try {
      final state = _mcpStateOf(
        await (start
                ? LocalBridge.call('mcpSet', {'enabled': true})
                : LocalBridge.call('mcpState'))
            .timeout(const Duration(seconds: 15)),
      );
      if (!mounted) return;
      final live = _mcpSwitchOnOf(state);
      setState(() {
        _serviceRunning = live;
        _port = _mcpPortOf(state);
      });
      if (start) _checkMcpTarget(state, true);
      if (!live) {
        setState(() => _tools = const []);
        return;
      }
      final client = McpTestClient(port: _port!, core: _core);
      _client = client;
      final tools = await client.listTools();
      if (!mounted) return;
      setState(() {
        _tools = tools;
        final previous = tools.where((t) => t.name == _tool?.name).firstOrNull;
        if (previous != null &&
            jsonEncode(previous.inputSchema) ==
                jsonEncode(_tool?.inputSchema)) {
          _tool = previous;
        } else {
          _select(
            previous ??
                tools.where((t) => t.name == 'get_status').firstOrNull ??
                tools.firstOrNull,
          );
        }
      });
    } catch (error) {
      if (!mounted) return;
      setState(() {
        _connectionError = _errorText(error);
        _tools = const [];
      });
    } finally {
      if (mounted) setState(() => _loading = false);
    }
  }

  void _select(McpTestTool? tool) {
    _tool = tool;
    _values.clear();
    if (tool?.name == 'capture_screen') {
      for (final field in _properties(tool!)) {
        final choices = _choices(_map(field.value));
        final value = const {'mode': 'fast', 'output': 'image'}[field.key];
        final index = choices.indexOf(value);
        if (value != null && index >= 0) _values[field.key] = '$index';
        if (value != null &&
            choices.isEmpty &&
            _map(field.value)['type'] == 'string') {
          _values[field.key] = value;
        }
      }
    }
    _json.text = '{}';
    _jsonMode = false;
    _jsonEdited = false;
    _resetResult();
  }

  void _resetResult() {
    _result = null;
    _preview = null;
    _image = null;
    _request = null;
    _message = null;
    _canceled = false;
  }

  Future<void> showToolPicker() async {
    if (!widget.active || _tools.isEmpty || _busy || _picking) return;
    _picking = true;
    final tools = _tools;
    var query = '';
    final chosen = await showModalBottomSheet<McpTestTool>(
      context: context,
      isScrollControlled: true,
      useSafeArea: true,
      showDragHandle: true,
      builder: (sheet) => StatefulBuilder(
        builder: (context, update) {
          final matches = tools
              .where(
                (tool) =>
                    tool.name.toLowerCase().contains(query) ||
                    tool.description.toLowerCase().contains(query),
              )
              .toList(growable: false);
          return Padding(
            padding: EdgeInsets.only(
              bottom: MediaQuery.viewInsetsOf(context).bottom,
            ),
            child: FractionallySizedBox(
              heightFactor: .84,
              child: Padding(
                padding: const EdgeInsets.fromLTRB(16, 0, 16, 12),
                child: Column(
                  children: [
                    TextField(
                      decoration: const InputDecoration(
                        labelText: '搜索工具',
                        prefixIcon: Icon(Icons.search),
                      ),
                      onChanged: (value) =>
                          update(() => query = value.trim().toLowerCase()),
                    ),
                    const SizedBox(height: 8),
                    Expanded(
                      child: matches.isEmpty
                          ? const Center(child: Text('没有匹配的工具'))
                          : ListView.builder(
                              itemCount: matches.length,
                              itemBuilder: (context, index) {
                                final tool = matches[index];
                                return ListTile(
                                  title: Text(tool.name),
                                  subtitle: Text(
                                    tool.description,
                                    maxLines: 2,
                                    overflow: TextOverflow.ellipsis,
                                  ),
                                  trailing: tool.name == _tool?.name
                                      ? const Icon(Icons.check)
                                      : null,
                                  onTap: () => Navigator.pop(sheet, tool),
                                );
                              },
                            ),
                    ),
                  ],
                ),
              ),
            ),
          );
        },
      ),
    );
    _picking = false;
    if (mounted && chosen != null && chosen.name != _tool?.name) {
      setState(() => _select(chosen));
    }
  }

  static Map<String, dynamic> _map(Object? value) => value is Map
      ? value.map((key, value) => MapEntry(key.toString(), value))
      : const {};

  static Iterable<MapEntry<String, dynamic>> _properties(McpTestTool tool) =>
      _map(tool.inputSchema['properties']).entries;

  static Set<String> _required(McpTestTool tool) {
    final fields = tool.inputSchema['required'];
    return fields is List ? fields.whereType<String>().toSet() : const {};
  }

  static List<dynamic> _choices(Map<String, dynamic> schema) {
    final values = schema['enum'];
    if (values is List) return values;
    return schema['type'] == 'boolean' ? const [true, false] : const [];
  }

  static String _errorText(Object error) => switch (error) {
    FormatException(:final message) => message.toString(),
    StateError(:final message) => message.toString(),
    _ => error.toString(),
  };

  Map<String, dynamic> _arguments(McpTestTool tool) {
    if (_jsonMode) {
      final value = jsonDecode(_json.text);
      if (value is! Map<String, dynamic>) {
        throw const FormatException('JSON 参数需要是对象，例如 {}');
      }
      return value;
    }
    final args = <String, dynamic>{};
    final required = _required(tool);
    for (final field in _properties(tool)) {
      final raw = _values[field.key];
      if (raw == null || raw.trim().isEmpty) {
        if (required.contains(field.key)) {
          throw FormatException('请填写 ${field.key}');
        }
        continue;
      }
      final schema = _map(field.value);
      final choices = _choices(schema);
      final kind = schema['type'];
      if (choices.isNotEmpty) {
        args[field.key] = choices[int.parse(raw)];
      } else if (kind == 'string') {
        args[field.key] = raw;
      } else if (kind == 'integer' || kind == 'number') {
        final value = kind == 'integer'
            ? int.tryParse(raw.trim())
            : double.tryParse(raw.trim());
        if (value == null || !value.isFinite) {
          throw FormatException(
            '${field.key} 需要是${kind == 'integer' ? '整数' : '数字'}',
          );
        }
        final min = schema['minimum'];
        final max = schema['maximum'];
        if (min is num && value < min) {
          throw FormatException('${field.key} 不能小于 $min');
        }
        if (max is num && value > max) {
          throw FormatException('${field.key} 不能大于 $max');
        }
        args[field.key] = value;
      } else {
        Object? value;
        try {
          value = jsonDecode(raw);
        } on FormatException {
          throw FormatException('${field.key} 需要是 JSON 值');
        }
        if ((kind == 'object' && value is! Map) ||
            (kind == 'array' && value is! List)) {
          throw FormatException(
            '${field.key} 需要是 JSON ${kind == 'object' ? '对象' : '数组'}',
          );
        }
        args[field.key] = value;
      }
    }
    return args;
  }

  void _setJsonMode(bool enabled) {
    if (_jsonMode == enabled || _tool == null || _busy) return;
    if (enabled && !_jsonEdited) {
      try {
        _json.text = _pretty.convert(_arguments(_tool!));
      } on FormatException {
        _json.text = '{}';
      }
    }
    setState(() {
      _jsonMode = enabled;
      _message = null;
    });
  }

  Future<void> _invoke() async {
    final tool = _tool;
    final port = _port;
    if (_busy || tool == null || port == null || _tools.isEmpty) return;
    final Map<String, dynamic> args;
    try {
      args = _arguments(tool);
    } on FormatException catch (error) {
      setState(() {
        _resetResult();
        _message = _errorText(error);
      });
      _showResult();
      return;
    }
    FocusManager.instance.primaryFocus?.unfocus();
    final attempt = ++_attempt;
    final client = _client ??= McpTestClient(port: port, core: _core);
    setState(() {
      _running = true;
      _resetResult();
    });
    try {
      final result = await client.invoke(
        tool.name,
        args,
        onRequest: (request) => _request = request,
      );
      if (!mounted || attempt != _attempt) return;
      final payload = result.payload;
      final formatted = _pretty.convert(
        _compact(
          result.isError
              ? payload
              : payload['structuredContent'] ?? payload['content'] ?? payload,
        ),
      );
      setState(() {
        _result = result;
        if (tool.name.startsWith('workspace_')) {
          _reviewRevision++;
        }
        _preview = formatted.length > 14000
            ? '${formatted.substring(0, 14000)}\n…'
            : formatted;
        _image = _previewImage(payload);
      });
    } catch (error) {
      if (mounted && attempt == _attempt) {
        setState(() => _message = _errorText(error));
      }
    } finally {
      if (mounted && attempt == _attempt) {
        setState(() => _running = false);
        _showResult();
      }
    }
  }

  void _showResult() {
    WidgetsBinding.instance.addPostFrameCallback((_) {
      if (mounted && widget.active && _scroll.hasClients) {
        unawaited(
          _scroll.animateTo(
            0,
            duration: const Duration(milliseconds: 200),
            curve: Curves.easeOut,
          ),
        );
      }
    });
  }

  void _cancelWait() {
    ++_attempt;
    _client?.close();
    _client = null;
    setState(() {
      _running = false;
      _canceled = true;
      _message = '已取消等待。可通过任务工具查看执行状态。';
    });
    _showResult();
  }

  static dynamic _compact(dynamic value, [int depth = 0]) {
    if (value is String) {
      if (value.startsWith('data:image/')) return '图片数据 · ${value.length} 字符';
      return value.length > 1800 ? '${value.substring(0, 1800)}…' : value;
    }
    if (depth >= 6 && (value is Map || value is List)) return '…';
    if (value is List) {
      return [
        for (final item in value.take(18)) _compact(item, depth + 1),
        if (value.length > 18) '另有 ${value.length - 18} 项',
      ];
    }
    if (value is Map) {
      return {
        for (final entry in value.entries.take(60))
          entry.key.toString(): value['type'] == 'image' && entry.key == 'data'
              ? '图片数据'
              : _compact(entry.value, depth + 1),
      };
    }
    return value;
  }

  static Uint8List? _previewImage(Map<String, dynamic> payload) {
    final blocks = payload['content'];
    String? data;
    for (final block in blocks is List ? blocks : const []) {
      if (block is Map &&
          block['type'] == 'image' &&
          block['data'] is String &&
          block['mimeType']?.toString().startsWith('image/') == true) {
        data = block['data'] as String;
        break;
      }
    }
    if (data == null) {
      final structured = _map(payload['structuredContent']);
      final uri = structured['dataUri'] ?? _map(structured['data'])['dataUri'];
      if (uri is String && uri.startsWith('data:image/')) {
        final separator = uri.indexOf(',');
        if (separator > 0 && uri.substring(0, separator).endsWith(';base64')) {
          data = uri.substring(separator + 1);
        }
      }
    }
    if (data == null || data.length > 8 * 1024 * 1024) return null;
    try {
      return base64Decode(data);
    } on FormatException {
      return null;
    }
  }

  Future<void> _copy(Object value, String feedback) async {
    try {
      await Clipboard.setData(ClipboardData(text: jsonEncode(value)));
      if (mounted) message(context, feedback);
    } catch (error) {
      if (mounted) message(context, '复制失败 · ${_errorText(error)}');
    }
  }

  static dynamic _withoutImages(dynamic value) {
    if (value is List) return value.map(_withoutImages).toList(growable: false);
    if (value is Map) {
      return {
        for (final entry in value.entries)
          entry.key.toString(): value['type'] == 'image' && entry.key == 'data'
              ? '图片数据已省略'
              : _withoutImages(entry.value),
      };
    }
    if (value is String && value.startsWith('data:image/')) return '图片数据已省略';
    return value;
  }

  void _copyResult(McpTestResult result) {
    final payload = result.payload;
    final original = jsonEncode(payload);
    if (original.length <= 200000) {
      unawaited(_copy(payload, '结果已复制'));
      return;
    }
    final filtered = _withoutImages(payload);
    if (jsonEncode(filtered).length <= 200000) {
      unawaited(_copy(filtered, '结果已复制，图片数据已省略'));
      return;
    }
    final summary = _compact(payload['structuredContent'] ?? payload);
    if (jsonEncode(summary).length <= 200000) {
      unawaited(_copy(summary, '结果较长，已复制摘要'));
      return;
    }
    message(context, '结果超过剪贴板容量，请缩小返回范围后重新执行');
  }

  Widget _field(MapEntry<String, dynamic> field, bool required) {
    final name = field.key;
    final schema = _map(field.value);
    final choices = _choices(schema);
    final kind = schema['type'];
    final hint =
        schema['default']?.toString() ??
        (kind == 'array' ? '[]' : (kind == 'object' ? '{}' : null));
    final decoration = InputDecoration(
      labelText: required ? '$name（必填）' : name,
      helperText: schema['description']?.toString(),
      helperMaxLines: 3,
      hintText: hint,
    );
    final key = ValueKey('mcp-arg-${_tool?.name}-$name');
    if (choices.isNotEmpty) {
      return DropdownButtonFormField<String>(
        key: key,
        initialValue: _values[name] ?? '',
        decoration: decoration,
        isExpanded: true,
        borderRadius: const BorderRadius.all(
          Radius.circular(GlassStyle.panelRadius),
        ),
        dropdownColor: GlassStyle.panelColor(
          Theme.of(context).brightness == Brightness.dark,
        ),
        items: [
          DropdownMenuItem(
            value: '',
            child: Text(hint == null ? '未设置' : '默认 · $hint',
                maxLines: 1, overflow: TextOverflow.ellipsis),
          ),
          for (var index = 0; index < choices.length; index++)
            DropdownMenuItem(
              value: '$index',
              child: Text(choices[index].toString(),
                  maxLines: 1, overflow: TextOverflow.ellipsis),
            ),
        ],
        onChanged: _busy ? null : (value) => _values[name] = value ?? '',
      );
    }
    final numeric = kind == 'integer' || kind == 'number';
    final multiline = name == 'source' || kind == 'array' || kind == 'object';
    return TextFormField(
      key: key,
      initialValue: _values[name],
      decoration: decoration,
      readOnly: _busy,
      onChanged: (value) => _values[name] = value,
      keyboardType: numeric
          ? TextInputType.numberWithOptions(
              signed: true,
              decimal: kind == 'number',
            )
          : multiline
          ? TextInputType.multiline
          : TextInputType.text,
      minLines: multiline ? 2 : 1,
      maxLines: multiline ? 5 : 1,
    );
  }

  Widget _panel(BuildContext context, Widget child) {
    final colors = Theme.of(context).colorScheme;
    return Material(
      color: colors.surfaceContainer,
      shape: RoundedRectangleBorder(
        borderRadius: BorderRadius.circular(14),
        side: BorderSide(color: colors.outlineVariant),
      ),
      clipBehavior: Clip.antiAlias,
      child: Padding(padding: const EdgeInsets.all(12), child: child),
    );
  }

  Widget _connection(BuildContext context) {
    final theme = Theme.of(context);
    final colors = theme.colorScheme;
    final label = _loading
        ? '正在连接本机服务…'
        : _serviceRunning == false
        ? 'MCP 服务已停止'
        : _connectionError != null
        ? '连接失败'
        : '${_tools.length} 个工具 · 本机端口 ${_port ?? '待确认'}';
    return _panel(
      context,
      Column(
        crossAxisAlignment: CrossAxisAlignment.start,
        children: [
          Row(
            children: [
              Icon(
                _serviceRunning == true ? Icons.link : Icons.link_off,
                size: 22,
                color: _connectionError != null
                    ? colors.error
                    : _serviceRunning == true
                    ? AppTheme.successFor(theme.brightness == Brightness.dark)
                    : colors.onSurfaceVariant,
              ),
              const SizedBox(width: 10),
              Expanded(
                child: Column(
                  crossAxisAlignment: CrossAxisAlignment.start,
                  children: [
                    Text('本机 MCP', style: theme.textTheme.titleSmall),
                    Text(
                      label,
                      style: theme.textTheme.bodySmall?.copyWith(
                        color: colors.onSurfaceVariant,
                      ),
                    ),
                  ],
                ),
              ),
              IconButton(
                tooltip: '刷新工具',
                icon: const Icon(Icons.refresh),
                onPressed: _busy ? null : _refresh,
              ),
            ],
          ),
          SizedBox(
            height: 2,
            child: _loading ? const LinearProgressIndicator(minHeight: 2) : null,
          ),
          if (_connectionError != null)
            SelectableText(
              _connectionError!,
              style: TextStyle(color: colors.error),
            ),
          Divider(height: 10, color: colors.outlineVariant),
          if (widget.active)
            Row(children: [
              Expanded(child: _WorkspaceReviewLink(key: ValueKey(_reviewRevision))),
              const SizedBox(height: 28, child: VerticalDivider(width: 12)),
              TextButton.icon(
                icon: const Icon(Icons.menu_book_outlined, size: 20),
                label: const Text('技能书'),
                onPressed: () => Navigator.push<void>(context, MaterialPageRoute(
                  builder: (_) => const McpSkillLibraryPage(),
                )),
              ),
            ]),
          Divider(height: 10, color: colors.outlineVariant),
          if (_serviceRunning == false)
            FilledButton.tonal(
              onPressed: _busy ? null : () => _refresh(start: true),
              child: const Text('开启 MCP 服务'),
            )
          else
            Wrap(
              spacing: 8,
              runSpacing: 4,
              children: [
                for (final core in [true, false])
                  ChoiceChip(
                    label: Text(core ? '常用工具' : '完整工具'),
                    selected: _core == core,
                    onSelected: _busy
                        ? null
                        : (selected) {
                            if (!selected || _core == core) return;
                            setState(() {
                              _core = core;
                              _select(null);
                            });
                            unawaited(_refresh());
                          },
                  ),
              ],
            ),
        ],
      ),
    );
  }

  Widget _toolPicker(BuildContext context, McpTestTool tool) {
    final theme = Theme.of(context);
    return OutlinedButton(
      onPressed: _busy ? null : showToolPicker,
      style: OutlinedButton.styleFrom(
        backgroundColor: GlassStyle.panelColor(
          theme.brightness == Brightness.dark,
        ),
        side: BorderSide(color: theme.colorScheme.outlineVariant),
        padding: const EdgeInsets.symmetric(horizontal: 12, vertical: 12),
      ),
      child: Row(
        children: [
          Expanded(
            child: Text(
              tool.name,
              maxLines: 2,
              overflow: TextOverflow.ellipsis,
              style: theme.textTheme.titleSmall?.copyWith(
                fontFamily: 'monospace',
                fontFamilyFallback: monoFontFallback,
                color: theme.colorScheme.onSurface,
              ),
            ),
          ),
          const SizedBox(width: 8),
          const Text('选择工具'),
          const Icon(Icons.expand_more, size: 18),
        ],
      ),
    );
  }

  Widget _parameters(McpTestTool tool) {
    final required = _required(tool);
    final properties = _properties(tool);
    return Column(
      crossAxisAlignment: CrossAxisAlignment.stretch,
      children: [
        Wrap(
          spacing: 8,
          children: [
            ChoiceChip(
              label: const Text('参数表单'),
              selected: !_jsonMode,
              onSelected: _busy ? null : (_) => _setJsonMode(false),
            ),
            ChoiceChip(
              label: const Text('JSON 参数'),
              selected: _jsonMode,
              onSelected: _busy ? null : (_) => _setJsonMode(true),
            ),
          ],
        ),
        if (_jsonEdited)
          Text(
            _jsonMode ? '执行当前 JSON，已保留表单草稿。' : '执行当前表单，已保留独立的 JSON 草稿。',
            style: Theme.of(context).textTheme.bodySmall,
          ),
        if (_jsonMode)
          TextField(
            controller: _json,
            readOnly: _busy,
            keyboardType: TextInputType.multiline,
            style: Theme.of(context).textTheme.bodyMedium?.copyWith(
              fontFamily: 'monospace',
              fontFamilyFallback: monoFontFallback,
            ),
            decoration: const InputDecoration(labelText: '请求参数（JSON 对象）'),
            onChanged: (_) {
              if (!_jsonEdited) setState(() => _jsonEdited = true);
            },
            minLines: 3,
            maxLines: 9,
          )
        else
          for (final field in properties)
            Padding(
              padding: const EdgeInsets.only(top: 8),
              child: _field(field, required.contains(field.key)),
            ),
      ],
    );
  }

  Widget _toolPanel(BuildContext context, McpTestTool tool) {
    final theme = Theme.of(context);
    return _panel(
      context,
      Column(
        crossAxisAlignment: CrossAxisAlignment.stretch,
        children: [
          Text('请求参数', style: theme.textTheme.titleSmall),
          if (tool.description.isNotEmpty)
            Padding(
              padding: const EdgeInsets.only(top: 4),
              child: Text(
                tool.description,
                style: theme.textTheme.bodySmall?.copyWith(
                  color: theme.colorScheme.onSurfaceVariant,
                ),
              ),
            ),
          Divider(height: 14, color: theme.colorScheme.outlineVariant),
          _parameters(tool),
        ],
      ),
    );
  }

  Widget _responseBody(BuildContext context, Widget child) {
    final colors = Theme.of(context).colorScheme;
    return Container(
      width: double.infinity,
      padding: const EdgeInsets.all(10),
      decoration: BoxDecoration(
        color: colors.surfaceContainerLow,
        borderRadius: BorderRadius.circular(10),
        border: Border.all(color: colors.outlineVariant),
      ),
      child: child,
    );
  }

  Widget _response(BuildContext context) {
    final result = _result;
    final request = _request;
    final image = _image;
    final preview = _preview;
    final theme = Theme.of(context);
    final colors = theme.colorScheme;
    final failed = !_canceled && (_message != null || result?.isError == true);
    final title = result == null
        ? (_canceled ? '等待已取消' : '请求失败')
        : '${failed ? '执行失败' : '执行成功'} · ${result.elapsed.inMilliseconds} ms';
    final statusColor = failed
        ? colors.error
        : _canceled
        ? colors.onSurfaceVariant
        : AppTheme.successFor(theme.brightness == Brightness.dark);
    final responseText = preview == null
        ? null
        : _responseBody(
            context,
            SelectableText(
              preview,
              style: theme.textTheme.bodySmall?.copyWith(
                color: colors.onSurface,
                fontFamily: 'monospace',
                fontFamilyFallback: monoFontFallback,
                height: 1.35,
              ),
            ),
          );
    return _panel(
      context,
      Column(
        crossAxisAlignment: CrossAxisAlignment.stretch,
        children: [
          Text('返回结果', style: theme.textTheme.titleSmall),
          const SizedBox(height: 6),
          Row(
            children: [
              Icon(
                failed
                    ? Icons.error_outline
                    : _canceled
                    ? Icons.remove_circle_outline
                    : Icons.check_circle_outline,
                size: 18,
                color: statusColor,
              ),
              const SizedBox(width: 6),
              Expanded(
                child: Text(title, style: TextStyle(color: statusColor)),
              ),
            ],
          ),
          if (_message != null)
            Padding(
              padding: const EdgeInsets.only(top: 8),
              child: SelectableText(
                _message!,
                style: theme.textTheme.bodyMedium,
              ),
            ),
          if (request != null || result != null)
            Wrap(
              spacing: 8,
              children: [
                if (request != null)
                  TextButton.icon(
                    onPressed: () => _copy(request, '请求已复制'),
                    icon: const Icon(Icons.copy, size: 18),
                    label: const Text('复制请求'),
                  ),
                if (result != null)
                  TextButton.icon(
                    onPressed: () => _copyResult(result),
                    icon: const Icon(Icons.copy, size: 18),
                    label: const Text('复制结果'),
                  ),
              ],
            ),
          if (image != null)
            _responseBody(
              context,
              ConstrainedBox(
                constraints: const BoxConstraints(maxHeight: 300),
                child: Center(
                  heightFactor: 1,
                  child: Image.memory(
                    image,
                    cacheWidth: 900,
                    fit: BoxFit.contain,
                    semanticLabel: 'MCP 图片结果',
                    errorBuilder: (context, error, stack) =>
                        const Text('图片预览不可用'),
                  ),
                ),
              ),
            ),
          if (responseText != null)
            if (image != null || preview!.length > 900)
              // Keep ExpansionTile's bool away from the enclosing scroll offset.
              PageStorage(
                bucket: _jsonDetailsStorage,
                child: ExpansionTile(
                  key: ObjectKey(result),
                  tilePadding: EdgeInsets.zero,
                  shape: const Border(),
                  collapsedShape: const Border(),
                  title: const Text('返回 JSON'),
                  children: [responseText],
                ),
              )
            else
              responseText,
        ],
      ),
    );
  }

  @override
  Widget build(BuildContext context) {
    final tool = _tools.isEmpty ? null : _tool;
    return Column(
      crossAxisAlignment: CrossAxisAlignment.stretch,
      children: [
        Expanded(
          child: ListView(
            controller: _scroll,
            key: const PageStorageKey('mcp-test-panel'),
            padding: const EdgeInsets.fromLTRB(12, 8, 12, 10),
            keyboardDismissBehavior: ScrollViewKeyboardDismissBehavior.onDrag,
            children: [
              _connection(context),
              if (tool != null) ...[
                const SizedBox(height: 8),
                _toolPicker(context, tool),
              ],
              if (_result != null || _message != null) ...[
                const SizedBox(height: 10),
                _response(context),
              ],
              if (tool != null) ...[
                const SizedBox(height: 10),
                _toolPanel(context, tool),
              ],
            ],
          ),
        ),
        if (tool != null)
          DecoratedBox(
            decoration: BoxDecoration(
              color: GlassStyle.panelColor(
                Theme.of(context).brightness == Brightness.dark,
              ),
              border: Border(
                top: BorderSide(color: Theme.of(context).colorScheme.outlineVariant),
              ),
            ),
            child: SafeArea(
              top: false,
              minimum: const EdgeInsets.fromLTRB(12, 8, 12, 8),
              child: Column(
                crossAxisAlignment: CrossAxisAlignment.stretch,
                children: [
                  SizedBox(
                    height: 2,
                    child: _running ? const LinearProgressIndicator(minHeight: 2) : null,
                  ),
                  Row(
                    children: [
                      Expanded(
                        child: FilledButton.icon(
                          style: FilledButton.styleFrom(
                            minimumSize: const Size(0, 48),
                          ),
                          onPressed: _busy ? null : _invoke,
                          icon: const Icon(Icons.play_arrow),
                          label: Text(_running ? '执行中…' : '执行'),
                        ),
                      ),
                      if (_running) ...[
                        const SizedBox(width: 8),
                        TextButton(
                          onPressed: _cancelWait,
                          child: const Text('取消等待'),
                        ),
                      ],
                    ],
                  ),
                ],
              ),
            ),
          ),
      ],
    );
  }
}
