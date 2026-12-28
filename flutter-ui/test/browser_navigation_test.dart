import 'dart:convert';

import 'package:flutter/material.dart';
import 'package:flutter/services.dart';
import 'package:flutter_test/flutter_test.dart';

import '../lib/app_theme.dart';
import '../lib/bridge.dart';
import '../lib/main.dart';
import '../lib/platinum_file_icon.dart';

const _root = '/scripts';
const _location = ValueKey('browser-location-menu');

Map<String, Object> _entry(
  String folder,
  String name, {
  bool directory = false,
  bool project = false,
  int modified = 0,
}) => {
  'name': name,
  'path': '$folder/$name',
  'directory': directory,
  'project': project,
  'size': 12,
  'modified': modified,
};

Future<void> _mount(WidgetTester tester, {ThemeData? theme}) async {
  await tester.binding.setSurfaceSize(const Size(320, 640));
  addTearDown(() => tester.binding.setSurfaceSize(null));
  await tester.pumpWidget(
    MaterialApp(
      theme: theme,
      home: const Scaffold(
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
  for (final dark in [false, true]) {
    testWidgets('directory picker navigates, cancels and commits roots (dark=$dark)', (tester) async {
      const storage = '/storage/emulated/0';
      const scripts = '$storage/脚本';
      const sibling = '$storage/脚本备份';
      const child = '$scripts/项目';
      var root = scripts;
      final saved = <String>[];
      final listed = <String>[];
      _mockBridge((method, args) {
        if (method == 'list') {
          listed.add(args['path'] as String);
          return [];
        }
        if (method == 'scriptsRoot') {
          if (args.containsKey('path')) {
            expect(args['expectedRoot'], scripts);
            saved.add(args['path'] as String);
            return {'path': saved.last, 'saved': true};
          }
          final target = args['browse'] == '' ? storage : args['browse'];
          return {
            'base': storage, 'storage': storage, 'writable': true,
            'path': args['newFolder'] == null ? target : '$target/${args['newFolder']}',
            'folders': [
              if (target == storage) ...['脚本', '脚本备份'],
              if (target == scripts) '项目',
              if (args['showHidden'] == true) '.hidden',
            ],
          };
        }
        return method == 'fileClipboard' ? {'paths': []} : {};
      });
      await tester.binding.setSurfaceSize(const Size(320, 570));
      addTearDown(() => tester.binding.setSurfaceSize(null));
      await tester.pumpWidget(MaterialApp(
        theme: dark ? ThemeData.dark() : ThemeData.light(),
        home: Scaffold(body: StatefulBuilder(
          builder: (_, setState) => FileBrowser(root: root, title: '脚本',
              onRootChanged: (value) => setState(() => root = value), revision: 0),
        )),
      ));
      await tester.pumpAndSettle();
      Future<void> tap(Finder finder) async {
        await tester.tap(finder);
        await tester.pumpAndSettle();
      }
      Future<void> open() async {
        await tap(find.byKey(_location));
        await tap(find.text('选择目录'));
      }
      await open();
      await tap(find.byTooltip('显示隐藏文件夹'));
      expect(find.text('.hidden'), findsOneWidget);
      await tap(find.text('项目'));
      await tap(find.text('打开此目录'));
      expect(listed.last, child);
      expect(saved, isEmpty);
      await open();
      await tap(find.byTooltip('上一级'));
      await tap(find.byTooltip('新建文件夹'));
      await tester.enterText(find.widgetWithText(TextField, '名称'), '备份');
      await tap(find.widgetWithText(TextButton, '新建'));
      await tap(find.text('打开此目录'));
      expect(listed.last, '$scripts/备份');
      expect(saved, isEmpty);
      await open();
      await tap(find.byTooltip('前往内部存储'));
      await tap(find.text('脚本备份'));
      expect(find.text('设为脚本目录'), findsOneWidget);
      await tester.pageBack();
      await tester.pumpAndSettle();
      expect(root, scripts);
      expect(saved, isEmpty);
      await open();
      await tester.enterText(find.byType(TextField), sibling);
      await tap(find.byTooltip('前往'));
      await tap(find.text('设为脚本目录'));
      expect(saved, [sibling]);
      expect(root, sibling);
      expect(listed.last, sibling);
      expect(tester.takeException(), isNull);
    });
  }

  testWidgets('sample roots never offer to replace the scripts directory', (tester) async {
    _mockBridge((method, args) => []);
    await tester.pumpWidget(const MaterialApp(home: Scaffold(
      body: FileBrowser(root: '/samples', title: '示例文件', revision: 0, readOnly: true),
    )));
    await tester.pumpAndSettle();
    await tester.tap(find.byKey(_location));
    await tester.pumpAndSettle();
    expect(find.text('选择目录'), findsNothing);
    expect(find.text('复制当前路径'), findsOneWidget);
  });

  testWidgets('a missing file releases the editor for the next tap', (tester) async {
    final opened = <String>[];
    addTearDown(NativeEditorGate.release);
    _mockBridge((method, args) {
      if (method == 'list') {
        return [
          if (opened.isEmpty) _entry(_root, 'gone.js'),
          _entry(_root, 'valid.js'),
        ];
      }
      if (method == 'aceOpenFile') {
        opened.add(args['path'] as String);
        return {'exists': opened.last == '$_root/valid.js'};
      }
      return method == 'fileClipboard' ? {'paths': []} : {};
    });
    await _mount(tester);
    await tester.tap(find.text('gone.js'));
    await tester.pumpAndSettle();
    expect(find.text('gone.js'), findsNothing);
    await tester.tap(find.text('valid.js'));
    await tester.pumpAndSettle();
    expect(opened, ['$_root/gone.js', '$_root/valid.js']);
  });

  for (final isProject in [false, true]) {
    testWidgets('search preserves directory actions (project=$isProject)', (tester) async {
      _mockBridge((method, args) {
        if (method == 'list') {
          if (args['query'] == 'match') {
            return [
              _entry('$_root/match', isProject ? 'main.js' : 'project.json'),
            ];
          }
          return [
            _entry(_root, 'match', directory: true),
            if (isProject) _entry(_root, 'project.json'),
          ];
        }
        return method == 'fileClipboard' ? {'paths': []} : {};
      });
      await _mount(tester);
      final dynamic state = tester.state(find.byType(FileBrowser));
      state.toggleSearch();
      await tester.pumpAndSettle();
      final recursive = find.widgetWithText(FilterChip, '包含子目录');
      if (!tester.widget<FilterChip>(recursive).selected) await tester.tap(recursive);
      await tester.pumpAndSettle();
      await tester.enterText(find.byType(TextField), 'match');
      await tester.pump(const Duration(milliseconds: 350));
      await tester.pumpAndSettle();
      expect(find.byTooltip('运行项目'), isProject ? findsOneWidget : findsNothing);
    });
  }

  testWidgets(
    'file, folder and project show their full modified time below metadata',
    (tester) async {
      final folderTime = DateTime(2026, 12, 3, 9, 5, 4).millisecondsSinceEpoch;
      final projectTime = DateTime(
        2026,
        12,
        4,
        10,
        6,
        7,
      ).millisecondsSinceEpoch;
      final scriptTime = DateTime(2026, 12, 5, 22, 8, 9).millisecondsSinceEpoch;
      _mockBridge(
        (method, args) => switch (method) {
          'list' => [
            _entry(_root, '资源', directory: true, modified: folderTime),
            _entry(
              _root,
              '工程',
              directory: true,
              project: true,
              modified: projectTime,
            ),
            _entry(_root, '一个名称较长的测试脚本.node.js', modified: scriptTime),
            {..._entry(_root, '未知日期.txt'), 'size': 24},
          ],
          'fileClipboard' => {'paths': []},
          _ => {},
        },
      );

      await _mount(tester);

      void expectAligned(String name, String info, String modified) {
        final title = tester.getTopLeft(find.text(name));
        final metadata = tester.getTopLeft(find.text(info));
        final timestamp = tester.getTopLeft(find.text('修改于 $modified'));
        expect(timestamp.dx, title.dx);
        expect(metadata.dx, title.dx);
        expect(metadata.dy, greaterThan(title.dy));
        expect(timestamp.dy, greaterThan(metadata.dy));
      }

      expectAligned('资源', '文件夹', '2026-12-03 09:05:04');
      expectAligned('工程', '项目', '2026-12-04 10:06:07');
      expectAligned('一个名称较长的测试脚本.node.js', '12 B', '2026-12-05 22:08:09');
      expect(find.text('未知日期.txt'), findsOneWidget);
      expect(find.textContaining('修改于 '), findsNWidgets(3));
      expect(tester.takeException(), isNull);
    },
  );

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

  testWidgets(
    'compact project toolbar keeps navigation and its directory actions reachable',
    (tester) async {
      const name = '工程目录';
      const directory = '$_root/$name';
      final calls = <(String, Map<String, dynamic>)>[];
      _mockBridge((method, args) {
        calls.add((method, args));
        return switch (method) {
          'list' when args['path'] == _root => [
            _entry(_root, name, directory: true, project: true),
          ],
          'list' => [
            _entry(directory, 'main.js'),
            _entry(directory, 'project.json'),
          ],
          'fileClipboard' => {'paths': []},
          'projectLoad' => {
            'path': directory,
            'revision': 'r0',
            'config': {'name': name},
            'engine': 'rhino',
          },
          'projectBuildStatus' => null,
          'hostedRun' => true,
          _ => {},
        };
      });
      await _mount(tester);
      await tester.tap(find.text(name));
      await tester.pumpAndSettle();

      final filter = find.byTooltip('筛选文件');
      final menu = find.byTooltip('目录操作');
      expect(
        tester.getCenter(filter).dy,
        closeTo(tester.getCenter(find.byKey(_location)).dy, .01),
      );
      expect(find.byTooltip('返回上级目录'), findsOneWidget);
      expect(find.byTooltip('运行项目'), findsOneWidget);
      expect(find.byTooltip('刷新文件'), findsNothing);

      await tester.tap(find.byTooltip('运行项目'));
      await tester.pumpAndSettle();
      expect(calls.singleWhere((call) => call.$1 == 'runProject').$2, {
        'path': directory,
      });

      await tester.longPress(find.byTooltip('运行项目'));
      await tester.pumpAndSettle();
      await tester.tap(menu);
      await tester.pumpAndSettle();
      await tester.tap(find.text('托管运行'));
      await tester.pumpAndSettle();
      expect(calls.where((call) => call.$1 == 'hostedRun').map((c) => c.$2), [
        {'path': directory},
        {'path': directory},
      ]);
      expect(calls.where((call) => call.$1 == 'runProject'), hasLength(1));

      final previousReads = calls.where((call) => call.$1 == 'list').length;
      await tester.tap(menu);
      await tester.pumpAndSettle();
      await tester.tap(find.text('刷新文件'));
      await tester.pumpAndSettle();
      expect(
        calls.where((call) => call.$1 == 'list').length,
        previousReads + 1,
      );

      await tester.tap(menu);
      await tester.pumpAndSettle();
      await tester.tap(find.text('修改时间'));
      await tester.pumpAndSettle();
      await tester.tap(menu);
      await tester.pumpAndSettle();
      expect(find.text('改为升序 ↑'), findsOneWidget);
      await tester.tap(find.text('项目配置与编译'));
      await tester.pumpAndSettle();
      expect(find.text('项目编译'), findsOneWidget);
      expect(calls.singleWhere((call) => call.$1 == 'projectLoad').$2, {
        'path': directory,
      });
      expect(tester.takeException(), isNull);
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

  for (final dark in [false, true]) {
    testWidgets(
      'file dates fit below the action columns and folder icons follow the theme (dark: $dark)',
      (tester) async {
        final modified = DateTime(2026, 12, 5, 22, 8, 9).millisecondsSinceEpoch;
        _mockBridge(
          (method, args) => switch (method) {
            'list' => [
              _entry(_root, 'main.js', modified: modified),
              _entry(_root, '素材', directory: true),
              _entry(_root, '工程', directory: true, project: true),
            ],
            'fileClipboard' => {'paths': []},
            _ => {},
          },
        );
        final theme = AppTheme.create(dark);
        await _mount(tester, theme: theme);
        final title = tester.getRect(find.text('main.js'));
        final date = tester.getRect(find.text('修改于 2026-12-05 22:08:09'));
        final run = tester.getRect(find.byTooltip('运行：main.js'));
        expect(date.left, title.left);
        expect(date.right, greaterThan(run.right));
        expect(date.top, greaterThanOrEqualTo(run.bottom));
        CustomPainter artwork(String kind) {
          final icon = find.byWidgetPredicate(
            (w) => w is PlatinumFileIcon && w.kind == kind,
          );
          final canvas = find.descendant(
            of: icon,
            matching: find.byType(CustomPaint),
          );
          return tester.widget<CustomPaint>(canvas).painter!;
        }

        final folder = artwork('folder');
        final project = artwork('project');
        expect(folder.shouldRepaint(project), isTrue);
        await tester.pumpWidget(MaterialApp(
          themeAnimationDuration: Duration.zero,
          theme: AppTheme.create(!dark),
          home: const Scaffold(
            body: FileBrowser(root: _root, title: '脚本', revision: 0),
          ),
        ));
        await tester.pumpAndSettle();
        expect(artwork('folder').shouldRepaint(folder), isTrue);
        expect(artwork('project').shouldRepaint(project), isTrue);
        expect(tester.takeException(), isNull);
      },
    );

    testWidgets(
      'narrow file browser aligns available row actions (dark: $dark)',
      (tester) async {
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

        await _mount(tester, theme: AppTheme.create(dark));
        final list = tester.widget<ListView>(
          find.byKey(const ValueKey('directory-$_root')),
        );
        expect(
          list.padding?.resolve(TextDirection.ltr).bottom,
          greaterThanOrEqualTo(104),
        );

        const edit = '编辑';
        const run = '运行';
        const runProject = '运行项目';
        const preview = '预览 Markdown';
        const more = '更多操作';
        const expectedActions = {
          script: [edit, run, more],
          note: [edit, preview, more],
          project: [runProject, more],
          folder: [more],
          image: [more],
        };
        const separator = '：';
        Offset actionCenter(String label, String file) {
          final finder = find.byTooltip('$label$separator$file').hitTestable();
          expect(finder, findsOneWidget);
          return tester.getCenter(finder);
        }

        double centerX(String label, String file) =>
            actionCenter(label, file).dx;

        final editColumn = centerX(edit, script);
        final runColumn = centerX(run, script);
        final moreColumn = centerX(more, script);
        expect(editColumn, lessThan(runColumn));
        expect(runColumn, lessThan(moreColumn));
        expect(centerX(edit, note), closeTo(editColumn, .01));
        expect(centerX(preview, note), closeTo(runColumn, .01));
        for (final entry in expectedActions.entries) {
          final moreCenter = actionCenter(more, entry.key);
          for (final label in entry.value.where((label) => label != more)) {
            expect(
              actionCenter(label, entry.key).dy,
              closeTo(moreCenter.dy - 4, .01),
            );
          }
        }
        expect(
          centerX(runProject, project),
          closeTo(runColumn, .01),
          reason: 'The project outline must not inset the run action',
        );

        final actionLabels = tester
            .widgetList<ActionIcon>(find.byType(ActionIcon))
            .map((action) => action.tooltip)
            .toList();
        for (final row in expectedActions.entries) {
          expect(centerX(more, row.key), closeTo(moreColumn, .01));
          expect(
            actionLabels.where(
              (label) => label.endsWith('$separator${row.key}'),
            ),
            unorderedEquals(
              row.value.map((label) => '$label$separator${row.key}'),
            ),
          );
        }
        expect(tester.takeException(), isNull);
        await tester.pumpWidget(const SizedBox());
      },
    );
  }
}
