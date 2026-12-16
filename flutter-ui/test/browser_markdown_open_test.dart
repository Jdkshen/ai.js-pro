import 'dart:convert';

import 'package:flutter/material.dart';
import 'package:flutter_test/flutter_test.dart';

import '../lib/bridge.dart';
import '../lib/main.dart';
import '../lib/workspace_models.dart';

Map<String, dynamic> markdownEntry(String root, String name) => {
  'name': name,
  'path': '$root/$name',
  'directory': false,
  'size': 26,
  'modified': 0,
};

void main() {
  test(
    'Markdown supports both extensions without treating folders as docs',
    () {
      for (final name in ['README.MD', 'guide.markdown']) {
        final file = markdownEntry('/scripts', name);
        expect(previewableMarkdown(file), isTrue);
        expect(editable(file), isTrue);
        expect(runnable(file), isFalse);
      }
      expect(
        previewableMarkdown({
          ...markdownEntry('/scripts', 'folder.md'),
          'directory': true,
        }),
        isFalse,
      );
      expect(
        previewableMarkdown(markdownEntry('/scripts', 'notes.md.txt')),
        isFalse,
      );
    },
  );

  Future<List<Map<String, Object?>>> showFile(
    WidgetTester tester, {
    required String root,
    required String name,
    bool sample = false,
  }) async {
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
        'list' => [markdownEntry(root, name)],
        'sampleLibrary' => [],
        'fileClipboard' => {'paths': []},
        'previewMarkdown' ||
        'aceOpenFile' ||
        'sampleAction' ||
        'openWith' => true,
        _ => {},
      };
      if (method == 'previewMarkdown' ||
          method == 'aceOpenFile' ||
          method == 'sampleAction' ||
          method == 'openWith') {
        opens.add({'method': method, 'args': args});
      }
      return jsonEncode({'ok': true, 'data': data});
    });
    NativeEditorGate.release();
    addTearDown(() {
      NativeEditorGate.release();
      messenger.setMockDecodedMessageHandler<String>(LocalBridge.channel, null);
    });
    await tester.pumpWidget(
      MaterialApp(
        home: Scaffold(
          body: FileBrowser(
            root: root,
            title: sample ? '示例' : '脚本',
            revision: 0,
            readOnly: sample,
          ),
        ),
      ),
    );
    await tester.pumpAndSettle();
    return opens;
  }

  Future<void> chooseAction(
    WidgetTester tester,
    String name,
    String action,
  ) async {
    await tester.tap(find.byTooltip('更多操作：$name'));
    await tester.pumpAndSettle();
    final choice = find.text(action);
    await tester.ensureVisible(choice);
    await tester.tap(choice);
    await tester.pumpAndSettle();
  }

  testWidgets(
    'project Markdown eye opens preview and keeps file and menu actions',
    (tester) async {
      const root = '/scripts/我的项目';
      const name = '交接记录.MD';
      const path = '$root/$name';
      try {
        final opens = await showFile(tester, root: root, name: name);
        await tester.tap(find.text(name));
        await tester.pumpAndSettle();
        final eye = find.byTooltip('预览 Markdown：$name');
        expect(
          find.descendant(
            of: eye,
            matching: find.byIcon(Icons.visibility_outlined),
          ),
          findsOneWidget,
        );
        await tester.tap(eye);
        await tester.pumpAndSettle();
        await chooseAction(tester, name, '预览 Markdown');
        await chooseAction(tester, name, '编辑文件');
        await chooseAction(tester, name, '其他应用打开');
        expect(opens, [
          {
            'method': 'previewMarkdown',
            'args': {'path': path},
          },
          {
            'method': 'previewMarkdown',
            'args': {'path': path},
          },
          {
            'method': 'previewMarkdown',
            'args': {'path': path},
          },
          {
            'method': 'aceOpenFile',
            'args': {'path': path, 'readOnly': false},
          },
          {
            'method': 'openWith',
            'args': {'path': path},
          },
        ]);
        expect(find.text(name), findsOneWidget);
      } finally {
        await tester.pumpWidget(const SizedBox());
      }
    },
  );

  testWidgets('sample Markdown previews and keeps sample-source editing', (
    tester,
  ) async {
    const root = '/samples';
    const name = 'API.MARKDOWN';
    const path = '$root/$name';
    try {
      final opens = await showFile(
        tester,
        root: root,
        name: name,
        sample: true,
      );
      await tester.tap(find.byTooltip('预览 Markdown：$name'));
      await tester.pumpAndSettle();
      await tester.tap(find.byTooltip('查看源码：$name'));
      await tester.pumpAndSettle();
      expect(opens, [
        {
          'method': 'previewMarkdown',
          'args': {'path': path},
        },
        {
          'method': 'sampleAction',
          'args': {'action': 'view', 'path': path},
        },
      ]);
      expect(find.byTooltip('运行：$name'), findsNothing);
    } finally {
      await tester.pumpWidget(const SizedBox());
    }
  });
}
