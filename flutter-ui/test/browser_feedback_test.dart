import 'dart:async';
import 'dart:convert';

import 'package:flutter/material.dart';
import 'package:flutter_test/flutter_test.dart';

import '../lib/bridge.dart';
import '../lib/main.dart';

typedef _Bridge = FutureOr<Object?> Function(
  String method,
  Map<String, dynamic> args,
);

void _bridge(_Bridge handler) {
  final messenger =
      TestDefaultBinaryMessengerBinding.instance.defaultBinaryMessenger;
  messenger.setMockDecodedMessageHandler<String>(LocalBridge.channel, (
    message,
  ) async {
    final request = jsonDecode(message!) as Map<String, dynamic>;
    return jsonEncode({
      'ok': true,
      'data': await handler(
        request['method'] as String,
        request['args'] as Map<String, dynamic>? ?? {},
      ),
    });
  });
  addTearDown(
    () => messenger.setMockDecodedMessageHandler<String>(
      LocalBridge.channel,
      null,
    ),
  );
}

const _file = {
  'path': '/scripts/readme.md',
  'name': 'readme.md',
  'directory': false,
  'size': 12,
};

Future<void> _mount(WidgetTester tester, {double textScale = 1}) async {
  await tester.binding.setSurfaceSize(const Size(280, 640));
  addTearDown(() => tester.binding.setSurfaceSize(null));
  await tester.pumpWidget(
    MaterialApp(
      builder: (context, child) => MediaQuery(
        data: MediaQuery.of(context)
            .copyWith(textScaler: TextScaler.linear(textScale)),
        child: child!,
      ),
      home: const Scaffold(
        body: FileBrowser(root: '/scripts', title: '脚本', revision: 0),
      ),
    ),
  );
  await tester.pump();
}

void main() {
  testWidgets('paused initial listing ignores old response and polling', (
    tester,
  ) async {
    final first = Completer<Object?>();
    var calls = 0;
    _bridge((method, args) {
      if (method == 'list') {
        return ++calls == 1 ? first.future : [_file];
      }
      return method == 'fileClipboard' ? {'paths': []} : {};
    });
    await _mount(tester);
    await tester.tap(find.byTooltip('停止等待'));
    await tester.pump();
    expect(find.text('已停止读取'), findsOneWidget);
    first.complete([_file]);
    await tester.pump(const Duration(seconds: 4));
    expect(calls, 1);
    expect(find.text('readme.md'), findsNothing);
    await tester.tap(find.text('重新读取'));
    await tester.pumpAndSettle();
    expect(calls, 2);
    expect(find.text('readme.md'), findsOneWidget);
  });

  testWidgets('search controls wrap at large text and can clear a query', (
    tester,
  ) async {
    final queries = <String>[];
    _bridge((method, args) {
      if (method == 'list') {
        final query = args['query'] as String;
        queries.add(query);
        return query.isEmpty ? [_file] : [];
      }
      return method == 'fileClipboard' ? {'paths': []} : {};
    });
    await _mount(tester, textScale: 1.8);
    await tester.pumpAndSettle();
    final dynamic state = tester.state(find.byType(FileBrowser));
    state.toggleSearch();
    await tester.pumpAndSettle();
    expect(tester.takeException(), isNull);
    await tester.enterText(find.byType(TextField), 'missing');
    await tester.pump(const Duration(milliseconds: 300));
    await tester.pumpAndSettle();
    expect(queries.last, 'missing');
    expect(find.text('没有匹配的文件'), findsOneWidget);
    await tester.tap(find.byTooltip('清除搜索'));
    await tester.pump(const Duration(milliseconds: 300));
    await tester.pumpAndSettle();
    expect(queries.last, '');
    expect(find.text('readme.md'), findsOneWidget);
    expect(tester.takeException(), isNull);
  });
}
