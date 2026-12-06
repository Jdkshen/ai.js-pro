import 'dart:convert';

import 'package:flutter/material.dart';
import 'package:flutter_test/flutter_test.dart';

import '../lib/bridge.dart';
import '../lib/main.dart';

void main() {
  testWidgets('image row previews in the app and retains external opening', (
    tester,
  ) async {
    const root = '/scripts';
    const folder = '$root/资源';
    const name = '示例图.PNG';
    const image = '$folder/$name';
    final opens = <Map<String, Object?>>[];
    final messenger =
        TestDefaultBinaryMessengerBinding.instance.defaultBinaryMessenger;
    messenger.setMockDecodedMessageHandler<String>(LocalBridge.channel, (
      message,
    ) async {
      final request = jsonDecode(message!) as Map<String, dynamic>;
      final method = request['method'] as String;
      final args = request['args'] as Map<String, dynamic>? ?? {};
      final data = switch (method) {
        'list' =>
          args['path'] == folder
              ? [
                  {
                    'name': name,
                    'path': image,
                    'directory': false,
                    'size': 12,
                    'modified': 0,
                  },
                ]
              : [
                  {'name': '资源', 'path': folder, 'directory': true},
                ],
        'fileClipboard' => {'paths': []},
        'previewImage' || 'openWith' => true,
        _ => {},
      };
      if (method == 'previewImage' || method == 'openWith') {
        opens.add({'method': method, 'args': args});
      }
      return jsonEncode({'ok': true, 'data': data});
    });
    addTearDown(
      () => messenger.setMockDecodedMessageHandler<String>(
        LocalBridge.channel,
        null,
      ),
    );

    await tester.pumpWidget(
      const MaterialApp(
        home: Scaffold(
          body: FileBrowser(root: root, title: '脚本', revision: 0),
        ),
      ),
    );
    try {
      await tester.pumpAndSettle();
      await tester.tap(find.text('资源'));
      await tester.pumpAndSettle();
      await tester.tap(find.text(name));
      await tester.pumpAndSettle();
      expect(opens, [
        {
          'method': 'previewImage',
          'args': {'path': image},
        },
      ]);
      expect(find.text(name), findsOneWidget);

      await tester.tap(find.byTooltip('更多操作：$name'));
      await tester.pumpAndSettle();
      final external = find.text('其他应用打开');
      await tester.ensureVisible(external);
      await tester.pumpAndSettle();
      await tester.tap(external);
      await tester.pumpAndSettle();
      expect(opens, [
        {
          'method': 'previewImage',
          'args': {'path': image},
        },
        {
          'method': 'openWith',
          'args': {'path': image},
        },
      ]);
      expect(find.text(name), findsOneWidget);
    } finally {
      await tester.pumpWidget(const SizedBox());
    }
  });
}
