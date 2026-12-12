import 'dart:convert';

import 'package:flutter/material.dart';
import 'package:flutter/services.dart';
import 'package:flutter_test/flutter_test.dart';

import '../lib/bridge.dart';
import '../lib/main.dart';

const _root = '/scripts';
const _location = ValueKey('browser-location-menu');

Map<String, Object> _entry(
  String folder,
  String name, {
  bool directory = false,
  bool project = false,
}) => {
  'name': name,
  'path': '$folder/$name',
  'directory': directory,
  'project': project,
  'size': 12,
  'modified': 0,
};

Future<void> _mount(WidgetTester tester) async {
  await tester.binding.setSurfaceSize(const Size(320, 640));
  addTearDown(() => tester.binding.setSurfaceSize(null));
  await tester.pumpWidget(
    const MaterialApp(
      home: Scaffold(
        body: FileBrowser(root: _root, title: '脚本', revision: 0),
      ),
    ),
  );
  await tester.pumpAndSettle();
}

void _mockBridge(Object? Function(String, Map<String, dynamic>) call) {
  final messenger =
      TestDefaultBinaryMessengerBinding.instance.defaultBinaryMessenger;
  messenger.setMockDecodedMessageHandler<String>(LocalBridge.channel, (
    message,
  ) async {
    final request = jsonDecode(message!) as Map<String, dynamic>;
    final method = request['method'] as String;
    final args = request['args'] as Map<String, dynamic>? ?? {};
    return jsonEncode({'ok': true, 'data': call(method, args)});
  });
  addTearDown(() {
    messenger.setMockDecodedMessageHandler<String>(LocalBridge.channel, null);
  });
}

void main() {
  testWidgets(
    'narrow file browser shows the current folder and jumps to ancestors',
    (tester) async {
      const longName = '用于验证窄屏长目录名称的很长很长的文件夹名称';
      const projects = '项目备份';
      const assets = '资源资料';
      const projectsPath = '$_root/$projects';
      const assetsPath = '$projectsPath/$assets';
      const currentPath = '$assetsPath/$longName';
      final tree = {
        _root: [_entry(_root, projects, directory: true)],
        projectsPath: [_entry(projectsPath, assets, directory: true)],
        assetsPath: [_entry(assetsPath, longName, directory: true)],
        currentPath: [_entry(currentPath, 'main.js')],
      };
      final listedPaths = <String>[];
      _mockBridge((method, args) {
        if (method == 'list') {
          final path = args['path'] as String;
          listedPaths.add(path);
          return tree[path] ?? [];
        }
        return method == 'fileClipboard' ? {'paths': []} : {};
      });
      final clipboard = <String>[];
      final messenger =
          TestDefaultBinaryMessengerBinding.instance.defaultBinaryMessenger;
      messenger.setMockMethodCallHandler(SystemChannels.platform, (call) async {
        if (call.method == 'Clipboard.setData') {
          clipboard.add((call.arguments as Map)['text'] as String);
        }
        return null;
      });
      addTearDown(() {
        messenger.setMockMethodCallHandler(SystemChannels.platform, null);
      });

      await _mount(tester);
      for (final folder in [projects, assets, longName]) {
        await tester.tap(find.text(folder));
        await tester.pumpAndSettle();
        if (folder == projects) {
          expect(
            find.descendant(
              of: find.byKey(_location),
              matching: find.text('脚本 ›'),
            ),
            findsOneWidget,
          );
        }
      }
      final location = find.byKey(_location);
      expect(listedPaths.last, currentPath);
      expect(
        find.descendant(of: location, matching: find.text(longName)),
        findsOneWidget,
      );
      expect(find.byTooltip('返回上级目录'), findsOneWidget);
      expect(find.byTooltip('返回根目录：脚本'), findsOneWidget);
      expect(tester.takeException(), isNull);

      Finder menuLabel(String label) => find.descendant(
        of: find.byType(PopupMenuItem<String>),
        matching: find.text(label),
      );
      await tester.tap(location);
      await tester.pumpAndSettle();
      expect(menuLabel('脚本'), findsOneWidget);
      expect(menuLabel(assets), findsOneWidget);
      await tester.tap(menuLabel('复制当前路径'));
      await tester.pumpAndSettle();
      expect(clipboard, [currentPath]);

      await tester.tap(location);
      await tester.pumpAndSettle();
      await tester.tap(menuLabel(projects));
      await tester.pumpAndSettle();
      expect(listedPaths.last, projectsPath);
      expect(find.text(assets), findsOneWidget);

      expect(find.byTooltip('返回根目录：脚本'), findsNothing);
      expect(find.byTooltip('返回上级目录'), findsOneWidget);
      await tester.tap(find.byTooltip('返回上级目录'));
      await tester.pumpAndSettle();
      expect(listedPaths.last, _root);
      expect(
        find.descendant(of: location, matching: find.text('脚本')),
        findsOneWidget,
      );
      expect(find.byTooltip('返回上级目录'), findsNothing);
      await tester.pumpWidget(const SizedBox());
    },
  );

  testWidgets('select all copies only files in the active category', (
    tester,
  ) async {
    final copied = <String>[];
    _mockBridge((method, args) {
      switch (method) {
        case 'browserPreferences':
          return {
            'categories': ['code'],
          };
        case 'list':
          return [
            _entry(_root, 'main.js'),
            _entry(_root, 'second.js'),
            _entry(_root, 'lib.so'),
            _entry(_root, '素材', directory: true),
          ];
        case 'fileClipboard':
          if (args['mode'] == 'copy') {
            copied.addAll((args['paths'] as List).cast<String>());
          }
          return {'paths': [], 'count': copied.length};
        default:
          return {};
      }
    });

    await _mount(tester);
    expect(find.text('main.js'), findsOneWidget);
    expect(find.text('second.js'), findsOneWidget);
    expect(find.text('lib.so'), findsNothing);
    expect(find.text('素材'), findsNothing);
    await tester.longPress(find.text('main.js'));
    await tester.pumpAndSettle();
    await tester.tap(find.byTooltip('全选'));
    await tester.pumpAndSettle();
    expect(find.text('已选 2 项'), findsOneWidget);
    await tester.tap(find.byTooltip('复制'));
    await tester.pumpAndSettle();
    expect(copied, ['$_root/main.js', '$_root/second.js']);
    expect(tester.takeException(), isNull);
    await tester.pumpWidget(const SizedBox());
  });

  testWidgets('narrow file browser aligns available row actions', (
    tester,
  ) async {
    const script = 'main.js';
    const note = 'README.md';
    const project = '示例项目';
    const folder = '素材';
    const image = 'cover.png';
    _mockBridge(
      (method, args) => switch (method) {
        'list' => [
          _entry(_root, script),
          _entry(_root, note),
          _entry(_root, project, directory: true, project: true),
          _entry(_root, folder, directory: true),
          _entry(_root, image),
        ],
        'fileClipboard' => {'paths': []},
        _ => {},
      },
    );

    await _mount(tester);

    const edit = '编辑';
    const run = '运行';
    const runProject = '运行项目';
    const more = '更多操作';
    const expectedActions = {
      script: [edit, run, more],
      note: [edit, more],
      project: [runProject, more],
      folder: [more],
      image: [more],
    };
    const separator = '：';
    double centerX(String label, String file) {
      final finder = find.byTooltip('$label$separator$file').hitTestable();
      expect(finder, findsOneWidget);
      return tester.getCenter(finder).dx;
    }

    final editColumn = centerX(edit, script);
    final runColumn = centerX(run, script);
    final moreColumn = centerX(more, script);
    expect(editColumn, lessThan(runColumn));
    expect(runColumn, lessThan(moreColumn));
    expect(centerX(edit, note), closeTo(editColumn, .01));
    expect(centerX(runProject, project), closeTo(runColumn, .01));

    final actionLabels = tester
        .widgetList<ActionIcon>(find.byType(ActionIcon))
        .map((action) => action.tooltip)
        .toList();
    for (final row in expectedActions.entries) {
      expect(centerX(more, row.key), closeTo(moreColumn, .01));
      expect(
        actionLabels.where((label) => label.endsWith('$separator${row.key}')),
        unorderedEquals(row.value.map((label) => '$label$separator${row.key}')),
      );
    }
    expect(tester.takeException(), isNull);
    await tester.pumpWidget(const SizedBox());
  });
}
