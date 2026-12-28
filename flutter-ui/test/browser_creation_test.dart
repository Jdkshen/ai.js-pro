import 'dart:convert';

import 'package:flutter/material.dart';
import 'package:flutter_test/flutter_test.dart';

import '../lib/bridge.dart';
import '../lib/main.dart';

const _scripts = '/storage/emulated/0/脚本';

void main() {
  Future<List<Map<String, Object?>>> showBrowser(
    WidgetTester tester, {
    String root = _scripts,
    bool nodeProject = false,
    List<String> existing = const [],
  }) async {
    final calls = <Map<String, Object?>>[];
    final messenger =
        TestDefaultBinaryMessengerBinding.instance.defaultBinaryMessenger;
    messenger.setMockDecodedMessageHandler<String>(LocalBridge.channel, (
      message,
    ) async {
      final request = jsonDecode(message!) as Map<String, dynamic>;
      final method = request['method'] as String;
      final args = request['args'] as Map<String, dynamic>? ?? {};
      calls.add({'method': method, 'args': args});

      final Object? data;
      switch (method) {
        case 'list':
          data = [
            for (final name in existing)
              {
                'name': name,
                'path': '$root/$name',
                'directory': false,
                'size': 12,
                'modified': 0,
              },
          ];
        case 'workspaceContext':
          data = {
            'engine': nodeProject ? 'node' : 'rhino',
            'locked': nodeProject,
            if (nodeProject) 'projectPath': root,
          };
        case 'createFile':
          data = {'path': '$root/${args['name']}'};
        case 'createProject':
          final directory = '$root/${args['name']}';
          final entry = args['engine'] == 'node' ? 'main.node.js' : 'main.js';
          final path = '$directory/$entry';
          data = {'path': path, 'dir': directory, 'mainPath': path};
        case 'aceOpenFile':
          data = {'exists': true};
        case 'fileClipboard':
          data = {'paths': []};
        default:
          data = {};
      }
      return jsonEncode({'ok': true, 'data': data});
    });
    NativeEditorGate.release();
    await tester.binding.setSurfaceSize(const Size(390, 740));
    addTearDown(() async {
      NativeEditorGate.release();
      messenger.setMockDecodedMessageHandler<String>(LocalBridge.channel, null);
      await tester.binding.setSurfaceSize(null);
    });
    await tester.pumpWidget(
      MaterialApp(
        home: Scaffold(
          body: FileBrowser(root: root, title: '脚本', revision: 0),
        ),
      ),
    );
    await tester.pumpAndSettle();
    return calls;
  }

  Future<void> openCreate(WidgetTester tester, String choice) async {
    await tester.tap(find.byTooltip('新建菜单'));
    await tester.pumpAndSettle();
    await tester.tap(find.text(choice));
    await tester.pumpAndSettle();
    expect(find.text('新建$choice'), findsOneWidget);
  }

  testWidgets('横屏高度不足时新建菜单可滚动，首末项可点', (tester) async {
    await showBrowser(tester);
    await tester.binding.setSurfaceSize(const Size(640, 210));
    await tester.pumpAndSettle();
    await tester.tap(find.byTooltip('新建菜单'));
    await tester.pumpAndSettle();
    expect(find.text('文件').hitTestable(), findsOneWidget);
    await tester.ensureVisible(find.text('导入'));
    await tester.pumpAndSettle();
    expect(find.text('导入').hitTestable(), findsOneWidget);
    await tester.pumpWidget(const SizedBox());
  });

  Future<void> selectNode(WidgetTester tester) async {
    final node = find.text('Node.js');
    await tester.ensureVisible(node);
    await tester.tap(node);
    await tester.pumpAndSettle();
  }

  Future<void> submit(WidgetTester tester, String kind) async {
    final button = find.text('创建$kind');
    await tester.ensureVisible(button);
    await tester.tap(button);
    await tester.pumpAndSettle();
  }

  Iterable<Map<String, Object?>> requestsFor(
    List<Map<String, Object?>> calls,
    Set<String> methods,
  ) => calls.where((entry) => methods.contains(entry['method']));

  testWidgets('file template previews its suffix and opens the new file', (
    tester,
  ) async {
    final calls = await showBrowser(tester);
    await openCreate(tester, '文件');
    expect(find.text('文件名'), findsOneWidget);
    expect(find.text('Rhino'), findsOneWidget);
    await tester.enterText(find.byType(TextField), '日常工具');
    await tester.pumpAndSettle();
    expect(find.text('$_scripts/日常工具.js'), findsOneWidget);

    await selectNode(tester);
    expect(find.text('$_scripts/日常工具.node.js'), findsOneWidget);
    await submit(tester, '文件');

    expect(requestsFor(calls, {'createFile', 'aceOpenFile'}), [
      {
        'method': 'createFile',
        'args': {'path': _scripts, 'name': '日常工具.node.js', 'engine': 'node'},
      },
      {
        'method': 'aceOpenFile',
        'args': {'path': '$_scripts/日常工具.node.js', 'readOnly': false},
      },
    ]);
    await tester.pumpWidget(const SizedBox());
  });

  testWidgets('project previews the Node entry and opens the native result', (
    tester,
  ) async {
    const root = '$_scripts/我的项目';
    const path = '$root/图色演示/main.node.js';
    final calls = await showBrowser(tester, root: root);
    await openCreate(tester, '项目');
    expect(find.text('项目名'), findsOneWidget);
    await tester.enterText(find.byType(TextField), '图色演示');
    await tester.pumpAndSettle();
    expect(find.text('$root/图色演示/main.js'), findsOneWidget);
    await selectNode(tester);
    expect(find.text(path), findsOneWidget);
    expect(find.text('同时生成 project.json'), findsOneWidget);
    await submit(tester, '项目');

    expect(requestsFor(calls, {'createProject', 'aceOpenFile'}), [
      {
        'method': 'createProject',
        'args': {'path': root, 'name': '图色演示', 'engine': 'node'},
      },
      {
        'method': 'aceOpenFile',
        'args': {'path': path, 'readOnly': false},
      },
    ]);
    await tester.pumpWidget(const SizedBox());
  });

  testWidgets('Node project keeps its engine and validates the resolved name', (
    tester,
  ) async {
    const root = '$_scripts/Node项目';
    final calls = await showBrowser(
      tester,
      root: root,
      nodeProject: true,
      existing: const ['已有.node.js'],
    );
    await openCreate(tester, '文件');
    expect(find.text('Rhino'), findsNothing);
    expect(find.textContaining('Node.js'), findsWidgets);
    expect(find.text('跟随项目'), findsOneWidget);
    await tester.enterText(find.byType(TextField), '已有');
    await tester.pumpAndSettle();
    await submit(tester, '文件');
    expect(find.text('同名文件或文件夹已存在'), findsOneWidget);
    expect(requestsFor(calls, {'createFile'}), isEmpty);

    await tester.enterText(find.byType(TextField), '新的模块.mjs');
    await tester.pumpAndSettle();
    expect(find.text('$root/新的模块.mjs'), findsOneWidget);
    await submit(tester, '文件');
    expect(requestsFor(calls, {'workspaceContext', 'createFile'}), [
      {
        'method': 'workspaceContext',
        'args': {'path': root},
      },
      {
        'method': 'createFile',
        'args': {'path': root, 'name': '新的模块.mjs', 'engine': 'node'},
      },
    ]);
    await tester.pumpWidget(const SizedBox());
  });
}
