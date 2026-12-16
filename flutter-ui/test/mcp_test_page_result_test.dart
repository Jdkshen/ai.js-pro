import 'dart:convert';
import 'dart:io';

import 'package:flutter/material.dart';
import 'package:flutter_test/flutter_test.dart';

import '../lib/bridge.dart';
import '../lib/main.dart';

// Flutter widget tests otherwise intercept HttpClient and return HTTP 400.
class _LocalHttpOverrides extends HttpOverrides {}

Future<void> _waitFor(WidgetTester tester, Finder finder) async {
  final deadline = DateTime.now().add(const Duration(seconds: 5));
  while (finder.evaluate().isEmpty && DateTime.now().isBefore(deadline)) {
    await Future<void>.delayed(const Duration(milliseconds: 10));
    await tester.pump(const Duration(milliseconds: 16));
  }
  expect(finder, findsOneWidget);
}

void main() {
  testWidgets('long MCP JSON expands and collapses on the result page', (
    tester,
  ) async {
    tester.view.physicalSize = const Size(360, 720);
    tester.view.devicePixelRatio = 1;
    addTearDown(tester.view.resetPhysicalSize);
    addTearDown(tester.view.resetDevicePixelRatio);

    await tester.runAsync(
      () => HttpOverrides.runWithHttpOverrides(() async {
        final sample = <String, Object>{
          'ok': true,
          'records': List.generate(
            12,
            (i) => {
              'id': 'mcp-example-$i',
              'value': List.filled(12, 'example').join(' '),
            },
          ),
        };
        final server = await HttpServer.bind(InternetAddress.loopbackIPv4, 0);
        final requests = <String>[];
        server.listen((request) async {
          final rpc = jsonDecode(
            await utf8.decoder.bind(request).join(),
          ) as Map<String, dynamic>;
          final method = rpc['method'] as String;
          requests.add(method);
          final result = method == 'tools/list'
              ? {
                  'tools': [
                    {
                      'name': 'get_status',
                      'description': '读取状态',
                      'inputSchema': {'type': 'object', 'properties': {}},
                    },
                  ],
                }
              : {'structuredContent': sample};
          request.response.headers.contentType = ContentType.json;
          request.response.write(
            jsonEncode({'jsonrpc': '2.0', 'id': rpc['id'], 'result': result}),
          );
          await request.response.close();
        });
        final messenger =
            TestDefaultBinaryMessengerBinding.instance.defaultBinaryMessenger;
        messenger.setMockDecodedMessageHandler<String>(LocalBridge.channel, (
          request,
        ) async {
          final method = (jsonDecode(request!) as Map)['method'];
          if (method == 'mcpWorkspaceReview') {
            return jsonEncode({'ok': true, 'data': {'items': []}});
          }
          expect(method, 'mcpState');
          return jsonEncode({
            'ok': true,
            'data': {'running': true, 'port': server.port},
          });
        });

        try {
          await tester.pumpWidget(
            MaterialApp(
              home: Builder(
                builder: (context) => Scaffold(
                  body: TextButton(
                    onPressed: () => Navigator.of(context).push<void>(
                      MaterialPageRoute<void>(
                        builder: (_) =>
                            const Scaffold(body: McpTestPage(active: true)),
                      ),
                    ),
                    child: const Text('打开测试页'),
                  ),
                ),
              ),
            ),
          );
          await tester.tap(find.text('打开测试页'));
          await _waitFor(tester, find.text('执行'));
          await tester.pumpAndSettle();
          await tester.tap(find.text('执行'));

          final toggle = find.text('返回 JSON');
          await _waitFor(tester, toggle);
          await tester.pumpAndSettle();
          final jsonText = find.byWidgetPredicate(
            (widget) =>
                widget is SelectableText &&
                widget.data?.contains('"mcp-example-11"') == true,
          );
          expect(jsonText, findsNothing);

          await tester.ensureVisible(toggle);
          await tester.tap(toggle);
          await tester.pumpAndSettle();
          expect(tester.takeException(), isNull);
          expect(jsonText, findsOneWidget);
          expect(
            jsonDecode(tester.widget<SelectableText>(jsonText).data!),
            sample,
          );

          await tester.ensureVisible(toggle);
          await tester.tap(toggle);
          await tester.pumpAndSettle();
          expect(jsonText, findsNothing);
          await tester.binding.handlePopRoute();
          await tester.pumpAndSettle();
          expect(find.text('打开测试页'), findsOneWidget);
          expect(requests, ['tools/list', 'tools/call']);
        } finally {
          await tester.pumpWidget(const SizedBox.shrink());
          messenger.setMockDecodedMessageHandler<String>(
            LocalBridge.channel,
            null,
          );
          await server.close(force: true);
        }
      }, _LocalHttpOverrides()),
    );
  });
}
