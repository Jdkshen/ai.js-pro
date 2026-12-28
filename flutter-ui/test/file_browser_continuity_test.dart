import 'dart:async';
import 'dart:convert';

import 'package:flutter/material.dart';
import 'package:flutter_test/flutter_test.dart';

import '../lib/bridge.dart';
import '../lib/main.dart';

void _mockBridge(Future<Object?> Function(String, Map) handle) {
  final messenger =
      TestDefaultBinaryMessengerBinding.instance.defaultBinaryMessenger;
  messenger.setMockDecodedMessageHandler<String>(LocalBridge.channel, (
    payload,
  ) async {
    final request = jsonDecode(payload!) as Map;
    return jsonEncode({
      'ok': true,
      'data': await handle(request['method'] as String, request['args'] as Map),
    });
  });
  addTearDown(
    () => messenger.setMockDecodedMessageHandler<String>(
      LocalBridge.channel,
      null,
    ),
  );
}

void main() {
  testWidgets('page transitions keep the old page until the next arrives', (
    tester,
  ) async {
    final pending = Completer<void>();
    _mockBridge((method, args) async {
      expect(method, 'previewFilePage');
      final first = args['offset'] == 0;
      if (!first) {
        expect(args['version'], 'v1');
        await pending.future;
      }
      return {
        'version': 'v1',
        'size': 17000,
        'bytes': base64Encode(utf8.encode(first ? '第一页' : 'x第二页')),
      };
    });
    await tester.pumpWidget(
      const MaterialApp(home: FilePreviewPage(path: '/scripts/demo.log')),
    );
    await tester.pumpAndSettle();
    final firstPage = find.text('第一页');
    final position = tester.getTopLeft(firstPage);
    await tester.tap(find.byTooltip('下一页'));
    await tester.pump();
    expect(find.byType(LinearProgressIndicator), findsOneWidget);
    expect(find.byType(CircularProgressIndicator), findsNothing);
    expect(tester.getTopLeft(firstPage), position);
    pending.complete();
    await tester.pumpAndSettle();
    expect(firstPage, findsNothing);
    expect(find.text('第二页'), findsOneWidget);
    expect(find.byType(LinearProgressIndicator), findsNothing);
  });

  testWidgets('returning to a folder restores the list before painting', (
    tester,
  ) async {
    _mockBridge((method, args) async {
      if (method != 'list') {
        return method == 'fileClipboard' ? {'paths': []} : {};
      }
      if (args['path'] != '/scripts') return [];
      return List.generate(80, (index) {
        final name = 'folder${index.toString().padLeft(2, '0')}';
        return {
          'name': name,
          'path': '/scripts/$name',
          'directory': true,
          'project': false,
          'modified': 0,
          'size': 0,
        };
      });
    });
    await tester.pumpWidget(
      const MaterialApp(
        home: Scaffold(
          body: FileBrowser(root: '/scripts', title: '脚本', revision: 0),
        ),
      ),
    );
    await tester.pumpAndSettle();
    final list = find.byKey(const ValueKey('directory-/scripts'));
    final controller = tester.widget<ListView>(list).controller!;
    controller.jumpTo(1200);
    await tester.pumpAndSettle();
    final folder = find.textContaining('folder').hitTestable().first;
    await tester.tap(folder);
    await tester.pumpAndSettle();
    expect(list, findsNothing);
    expect(controller.offset, 0);
    await tester.tap(find.byTooltip('返回上级目录'));
    // Check the first frame containing the list, before a second layout.
    for (var frame = 0; frame < 6 && list.evaluate().isEmpty; frame++) {
      await tester.pump();
    }
    expect(list, findsOneWidget);
    expect(controller.position.pixels, 1200);
    expect(find.text('folder00'), findsNothing);
    await tester.pumpAndSettle();
  });
}
