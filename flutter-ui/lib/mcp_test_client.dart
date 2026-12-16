import 'dart:async';
import 'dart:convert';
import 'dart:io';
import 'dart:typed_data';

class McpTestTool {
  const McpTestTool({
    required this.name,
    required this.description,
    required this.inputSchema,
  });

  final String name;
  final String description;
  final Map<String, dynamic> inputSchema;

  factory McpTestTool._fromJson(Object? value) {
    if (value is! Map<String, dynamic>) {
      throw const McpTestException('工具目录含有无效条目');
    }
    final name = value['name'];
    final inputSchema = value['inputSchema'];
    if (name is! String ||
        name.isEmpty ||
        inputSchema is! Map<String, dynamic>) {
      throw const McpTestException('工具目录缺少工具名称或参数定义');
    }
    return McpTestTool(
      name: name,
      description: value['description']?.toString() ?? '',
      inputSchema: inputSchema,
    );
  }
}

class McpTestResult {
  const McpTestResult({
    required this.payload,
    required this.isError,
    required this.elapsed,
  });

  final Map<String, dynamic> payload;
  final bool isError;
  final Duration elapsed;
}

class McpTestException implements Exception {
  const McpTestException(this.message);

  final String message;

  @override
  String toString() => message;
}

/// Uses the same loopback HTTP routes as other AI.js Pro MCP clients.
class McpTestClient {
  McpTestClient({required int port, bool core = true})
    : _endpoint = Uri(
        scheme: 'http',
        host: '127.0.0.1',
        port: RangeError.checkValueInInterval(port, 1, 65535, 'port'),
        path: core ? '/mcp/core' : '/mcp',
      );

  static const _connectTimeout = Duration(seconds: 5);
  static const _listTimeout = Duration(seconds: 12);
  static const _responseLimit = 16 * 1024 * 1024;
  final Uri _endpoint;
  final _activeClients = <HttpClient>{};
  int _nextId = 1;
  bool _closed = false;

  Future<List<McpTestTool>> listTools() async {
    final tools = <McpTestTool>[];
    final seenCursors = <String>{};
    String? cursor;
    do {
      final page = await _rpc('tools/list', {
        if (cursor != null) 'cursor': cursor,
      }, _listTimeout);
      final entries = page['tools'];
      if (entries is! List) {
        throw const McpTestException('MCP 返回的工具目录格式无效');
      }
      tools.addAll(entries.map(McpTestTool._fromJson));
      final next = page['nextCursor'];
      cursor = next is String && next.isNotEmpty ? next : null;
      if (cursor != null &&
          (!seenCursors.add(cursor) || seenCursors.length >= 32)) {
        throw const McpTestException('MCP 工具目录分页未结束，请刷新后重试');
      }
    } while (cursor != null);
    return tools;
  }

  Future<McpTestResult> invoke(
    String tool,
    Map<String, dynamic> arguments, {
    void Function(Map<String, dynamic>)? onRequest,
  }) async {
    final elapsed = Stopwatch()..start();
    final requested = arguments['timeoutSeconds'];
    // The script and task tools accept an explicit wait of up to 600 seconds.
    final timeout = requested is num && requested.isFinite
        ? Duration(seconds: requested.ceil().clamp(1, 600) + 5)
        : const Duration(seconds: 65);
    final reply = await _rpc('tools/call', {
      'name': tool,
      'arguments': arguments,
    }, timeout, onRequest: onRequest);
    final structured = reply['structuredContent'];
    return McpTestResult(
      payload: reply,
      isError:
          reply['isError'] == true ||
          (structured is Map &&
              (structured['ok'] == false || structured['success'] == false)),
      elapsed: elapsed.elapsed,
    );
  }

  void close() {
    _closed = true;
    for (final client in _activeClients) {
      client.close(force: true);
    }
    _activeClients.clear();
  }

  Future<Map<String, dynamic>> _rpc(
    String method,
    Map<String, dynamic> params,
    Duration timeout, {
    void Function(Map<String, dynamic>)? onRequest,
  }) async {
    if (_closed) throw const McpTestException('MCP 连接已关闭');
    final payload = <String, dynamic>{
      'jsonrpc': '2.0',
      'id': _nextId++,
      'method': method,
      'params': params,
    };
    onRequest?.call(payload);
    final client = HttpClient()
      ..connectionTimeout = _connectTimeout
      ..findProxy = (_) => 'DIRECT';
    _activeClients.add(client);

    try {
      return await _request(client, payload).timeout(timeout);
    } on TimeoutException {
      throw const McpTestException('等待 MCP 响应超时');
    } on SocketException {
      throw const McpTestException('无法连接本机 MCP 服务，请检查服务状态');
    } on HttpException {
      throw const McpTestException('本机 MCP 连接中断，请检查服务状态');
    } finally {
      _activeClients.remove(client);
      client.close(force: true);
    }
  }

  Future<Map<String, dynamic>> _request(
    HttpClient client,
    Map<String, dynamic> payload,
  ) async {
    final body = utf8.encode(jsonEncode(payload));
    final request = await client.postUrl(_endpoint)
      ..followRedirects = false
      ..persistentConnection = false
      ..contentLength = body.length;
    request.headers.contentType = ContentType.json;
    request.headers.set(HttpHeaders.acceptHeader, 'application/json');
    request.headers.set('MCP-Protocol-Version', '2025-06-18');
    request.add(body);

    final response = await request.close();
    if (response.contentLength > _responseLimit) {
      throw const McpTestException('MCP 返回超过 16 MiB，请缩小查询范围');
    }
    final bytes = BytesBuilder(copy: false);
    await for (final chunk in response) {
      if (bytes.length + chunk.length > _responseLimit) {
        throw const McpTestException('MCP 返回超过 16 MiB，请缩小查询范围');
      }
      bytes.add(chunk);
    }
    final status = response.statusCode;
    final Object? decoded;
    try {
      decoded = jsonDecode(utf8.decode(bytes.takeBytes()));
    } on FormatException {
      if (status != HttpStatus.ok) {
        throw McpTestException('MCP HTTP $status · ${response.reasonPhrase}');
      }
      throw const McpTestException('MCP 返回的响应格式无效');
    }
    if (status != HttpStatus.ok) {
      final detail = decoded is Map ? _errorMessage(decoded['error']) : null;
      throw McpTestException(
        'MCP HTTP $status · ${detail ?? response.reasonPhrase}',
      );
    }
    if (decoded is! Map<String, dynamic> ||
        decoded['jsonrpc'] != '2.0' ||
        decoded['id'] != payload['id']) {
      throw const McpTestException('MCP 响应与当前请求不匹配');
    }
    final error = _errorMessage(decoded['error']);
    if (error != null) throw McpTestException(error);
    final result = decoded['result'];
    if (result is! Map<String, dynamic>) {
      throw const McpTestException('MCP 返回缺少结果');
    }
    return result;
  }

  static String? _errorMessage(Object? error) {
    if (error is! Map) return null;
    final code = error['code'];
    final message = error['message'];
    if (code != null && message != null) return '$code · $message';
    return message?.toString() ?? code?.toString();
  }
}
