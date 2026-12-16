import 'dart:convert';
import 'dart:io';

import 'package:flutter_test/flutter_test.dart';

import '../lib/mcp_test_client.dart';

const _statusTool = {
  'name': 'get_status',
  'description': '读取状态',
  'inputSchema': {
    'type': 'object',
    'properties': {
      'detail': {'type': 'boolean'},
    },
  },
};

typedef _Handler = Map<String, dynamic> Function(
  HttpRequest request,
  Map<String, dynamic> rpc,
);

Future<McpTestClient> _serve(_Handler handler, {bool core = true}) async {
  final server = await HttpServer.bind(InternetAddress.loopbackIPv4, 0);
  server.listen((request) async {
    final text = await utf8.decoder.bind(request).join();
    final rpc = jsonDecode(text) as Map<String, dynamic>;
    final payload = handler(request, rpc);
    request.response.headers.contentType = ContentType.json;
    request.response.write(jsonEncode(payload));
    await request.response.close();
  });
  final client = McpTestClient(port: server.port, core: core);
  addTearDown(() async {
    client.close();
    await server.close(force: true);
  });
  return client;
}

Map<String, dynamic> _result(
  Map<String, dynamic> request,
  Map<String, dynamic> result,
) => {'jsonrpc': '2.0', 'id': request['id'], 'result': result};

Matcher _error(String detail) => isA<McpTestException>().having(
  (error) => error.message,
  'message',
  contains(detail),
);

void main() {
  test(
    'reads tools and forwards Unicode arguments over the core route',
    () async {
      final paths = <String>[];
      final methods = <String>[];
      final ids = <int>[];
      final parameters = <Object?>[];
      final client = await _serve((request, rpc) {
        paths.add(request.uri.path);
        methods.add(rpc['method'] as String);
        ids.add(rpc['id'] as int);
        parameters.add(rpc['params']);
        return _result(
          rpc,
          rpc['method'] == 'tools/list'
              ? {
                  'tools': [_statusTool],
                }
              : {
                  'structuredContent': {'ok': true},
                },
        );
      });

      final tools = await client.listTools();
      expect(tools.single.name, 'get_status');
      Map<String, dynamic>? copied;
      final reply = await client.invoke(
        'get_status',
        {'label': '手机 ✓'},
        onRequest: (request) => copied = request,
      );
      expect(paths, everyElement('/mcp/core'));
      expect(methods, ['tools/list', 'tools/call']);
      expect(ids, [1, 2]);
      expect(copied, {
        'jsonrpc': '2.0',
        'id': ids.last,
        'method': methods.last,
        'params': parameters.last,
      });
      expect(parameters, [
        {},
        {
          'name': 'get_status',
          'arguments': {'label': '手机 ✓'},
        },
      ]);
      expect(reply.payload['structuredContent'], {'ok': true});
      expect(reply.isError, isFalse);
    },
  );

  test(
    'follows directory pages and keeps full-profile tool failures',
    () async {
      final paths = <String>[];
      final client = await _serve((request, rpc) {
        paths.add(request.uri.path);
        if (rpc['method'] == 'tools/call') {
          return _result(rpc, {
            'isError': true,
            'structuredContent': {
              'ok': false,
              'error': {'code': 'NO_FRAME'},
            },
          });
        }
        final params = rpc['params'] as Map<String, dynamic>;
        if (params['cursor'] == null) {
          return _result(rpc, {
            'tools': [_statusTool],
            'nextCursor': 'rest',
          });
        }
        return _result(rpc, {
          'tools': [
            {..._statusTool, 'name': 'capture'},
          ],
        });
      }, core: false);

      final tools = await client.listTools();
      expect(tools.map((tool) => tool.name), ['get_status', 'capture']);
      expect(tools.first.description, '读取状态');
      expect(tools.first.inputSchema['properties'], {
        'detail': {'type': 'boolean'},
      });
      final reply = await client.invoke('capture', {});
      expect(reply.isError, isTrue);
      expect(reply.payload['structuredContent']['error']['code'], 'NO_FRAME');
      expect(paths, ['/mcp', '/mcp', '/mcp']);
    },
  );

  test('reports protocol errors and rejects mismatched response IDs', () async {
    var calls = 0;
    final client = await _serve((request, rpc) {
      calls++;
      if (calls == 1) {
        return {
          'jsonrpc': '2.0',
          'id': rpc['id'],
          'error': {'code': -32602, 'message': '参数无效'},
        };
      }
      return {'jsonrpc': '2.0', 'id': -1, 'result': {}};
    });
    await expectLater(client.invoke('get_status', {}), throwsA(_error('参数无效')));
    await expectLater(client.invoke('get_status', {}), throwsA(_error('不匹配')));
  });

  test('keeps HTTP error details and does not follow redirects', () async {
    final client = await _serve((request, _) {
      request.response.statusCode = HttpStatus.serviceUnavailable;
      return {
        'error': {'code': 'wait_busy', 'message': '等待队列已满'},
      };
    });
    await expectLater(
      client.invoke('wait_execution', {}),
      throwsA(_error('MCP HTTP 503 · wait_busy')),
    );

    final paths = <String>[];
    final redirected = await _serve((request, _) {
      paths.add(request.uri.path);
      request.response.statusCode = HttpStatus.temporaryRedirect;
      request.response.headers.set(HttpHeaders.locationHeader, '/elsewhere');
      return {};
    });
    await expectLater(redirected.listTools(), throwsA(_error('HTTP 307')));
    expect(paths, ['/mcp/core']);
  });

  test('a closed client does not start more requests', () async {
    final client = McpTestClient(port: 1)..close();
    await expectLater(client.listTools(), throwsA(_error('连接已关闭')));
  });
}
