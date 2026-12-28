import 'dart:async';
import 'dart:convert';
import 'package:flutter/material.dart';
import 'package:flutter_test/flutter_test.dart';
import '../lib/bridge.dart';
import '../lib/glass.dart';
import '../lib/main.dart';
import '../lib/workspace_models.dart';

Map<String, dynamic> entry(String name, {bool directory = false, bool project = false}) =>
    {'name': name, 'path': '/samples/$name', 'directory': directory, 'project': project, 'size': 12, 'modified': 0};

void main() {
  TestWidgetsFlutterBinding.ensureInitialized();
  test('capabilities keep resources out of execution and APK packaging', () {
    expect(scriptDirectoryTitle('/storage/emulated/0/custom'), '内部存储 · custom');
    expect(scriptDirectoryTitle('/storage/emulated/0'), '内部存储');
    for (final name in ['main.js', 'entry.MJS', 'capture.auto', 'layout.xml']) {
      expect(runnable(entry(name)), isTrue, reason: name);
    }
    for (final name in ['cover.jpg', 'plugin.apk', 'lib.so', 'code.dex', 'README.md', 'project.json']) {
      expect(runnable(entry(name)), isFalse, reason: name);
      expect(packable(entry(name)), isFalse, reason: name);
    }
    expect(editable(entry('capture.auto')), isFalse);
    expect(editable(entry('.gitignore')), isTrue);
    expect(editable(entry('header.hpp')), isTrue);
    expect(floatable(entry('main.js')), isTrue);
    expect(floatable(entry('entry.MJS')), isTrue);
    expect(floatable(entry('capture.auto')), isFalse);
    expect(floatable(entry('layout.xml')), isFalse);
    expect(floatable(entry('folder.js', directory: true)), isFalse);
    for (final name in ['main.js', 'demo.node.js', 'entry.MJS']) {
      expect(hostable(entry(name)), isTrue);
    }
    for (final name in ['capture.auto', 'layout.xml', 'project.json']) {
      expect(hostable(entry(name)), isFalse);
    }
    expect(hostable(entry('demo', directory: true, project: true)), isTrue);
    expect(hostable(entry('folder.js', directory: true)), isFalse);
    expect(hostable({...entry('main.js'), 'pendingSample': true}), isFalse);
    expect(runnable(entry('folder.js', directory: true)), isFalse);
    expect(browserFileSymbol(entry('main.js')), 'J');
    expect(browserFileSymbol(entry('capture.auto')), 'R');
    expect(browserFileSymbol(entry('README')), '?');
  });

  test('hidden entries and categories remain independent from open capability', () {
    final entries = [entry('README.md'), entry('lib.so'), entry('.gitignore'),
      entry('folder', directory: true), entry('project', directory: true, project: true)];
    expect(browserFiles(entries, const BrowserOptions(), '').length, 4);
    expect(browserFiles(entries, const BrowserOptions(showHidden: true), '').length, 5);
    expect(browserFiles(entries, const BrowserOptions(categories: ['projects']), '').single['name'], 'project');
    expect(browserFiles(entries, const BrowserOptions(categories: ['files']), '').single['name'], 'lib.so');
    expect(browserFiles(entries, const BrowserOptions(categories: []), ''), isEmpty);
  });

  late List<String> calls;
  late List<Map> scriptRequests;
  late List<Map> displayOps;
  late int displayId;
  late bool displayAuthorized, staleDisplay, displayVisible, failPreview;
  bool internalDisplay = false, onDemand = false;
  late String displayResult;
  late List<String> hostedPaths;
  Completer<bool>? hostedReply;
  late List<Map<String, dynamic>> entries;
  late bool needsFloatingPermission;
  setUp(() {
    calls = [];
    scriptRequests = [];
    displayOps = [];
    displayId = -1;
    displayAuthorized = true;
    internalDisplay = onDemand = false;
    staleDisplay = displayVisible = failPreview = false;
    displayResult = 'ATTACHED';
    hostedPaths = [];
    hostedReply = null;
    entries = [entry('demo.js'), entry('README.md'), entry('layout.xml'), entry('lib.so')];
    needsFloatingPermission = false;
    NativeEditorGate.release();
    GlassRefraction.preference = false;
    TestDefaultBinaryMessengerBinding.instance.defaultBinaryMessenger.setMockDecodedMessageHandler<String>(
      LocalBridge.channel, (message) async {
        final request = jsonDecode(message!) as Map;
        final method = request['method'] as String;
        calls.add(method);
        if (const {'aceOpenFile', 'sampleAction', 'run', 'runProject', 'hostedRun', 'floatRun', 'openWith'}.contains(method)) {
          scriptRequests.add({'method': method, ...request['args'] as Map});
        }
        if (method == 'virtualDisplayControl') {
          final args = request['args'] as Map;
          final op = args['op'];
          displayOps.add(args);
          if (op == 'start') displayId = 33;
          if (op == 'script' && staleDisplay) displayId++;
          if (op == 'preview' && failPreview) {
            return jsonEncode({'ok': true, 'data': {'ok': false, 'error': '需要悬浮窗权限'}});
          }
          if (op == 'preview') displayVisible = args['on'] as bool;
          return jsonEncode({'ok': true, 'data': {
            'ok': true, 'shizukuRunning': true, 'shizukuAuthorized': displayAuthorized,
            if (internalDisplay) ...{
              'backend': 'internal-adb',
              'backendRunning': displayId > 0,
              'backendAuthorized': displayId > 0,
              'backendOnDemand': onDemand,
            },
            'active': displayId > 0, 'displayId': displayId, 'previewActive': displayVisible,
            if (op == 'script') 'status': displayResult,
          }});
        }
        if (method == 'hostedRun') {
          hostedPaths.add(request['args']['path'] as String);
          return jsonEncode({'ok': true, 'data': await hostedReply?.future ?? true});
        }
        final dynamic data = method == 'list' ? entries : method == 'sampleLibrary' ? []
          : method == 'previewFilePage' ? {
            'size': 1048576, 'version': 'v1', 'bytes': base64Encode(utf8.encode('const x = 1;')),
          }
          : method == 'fileClipboard' ? {'paths': []} : method == 'browserPreferences' ? {}
          : method == 'floatRun' ? {'needsPermission': needsFloatingPermission} : true;
        return jsonEncode({'ok': true, 'data': data});
      });
  });
  tearDown(() {
    NativeEditorGate.release();
    GlassRefraction.reset();
    TestDefaultBinaryMessengerBinding.instance.defaultBinaryMessenger.setMockDecodedMessageHandler<String>(LocalBridge.channel, null);
  });

  Future<void> show(WidgetTester tester, {bool sample = true, String root = '/samples'}) async {
    await tester.pumpWidget(MaterialApp(home: Scaffold(body: FileBrowser(
      key: const ValueKey('files'), root: root, title: sample ? '示例' : '脚本', readOnly: sample, revision: 0))));
    await tester.pumpAndSettle();
  }

  for (final sample in [false, true]) {
    testWidgets('1 MiB JS opens paged source without execution (sample=$sample)', (tester) async {
      final root = sample ? '/samples' : '/scripts';
      entries = [{...entry('large.js'), 'path': '$root/large.js', 'size': 1024 * 1024}];
      await show(tester, sample: sample, root: root);
      await tester.tap(find.text('large.js'));
      await tester.pumpAndSettle();
      expect(scriptRequests, isEmpty);
      expect(calls.where((name) => name == 'previewFilePage'), hasLength(1));
      final preview = tester.widget<FilePreviewPage>(find.byType(FilePreviewPage));
      expect(preview.path, '$root/large.js');
      expect(preview.allowEdit, !sample);
      await tester.pumpWidget(const SizedBox());
    });

    testWidgets('${sample ? "sample" : "workspace"} script taps open source, only play runs',
        (tester) async {
      await tester.binding.setSurfaceSize(const Size(360, 760));
      addTearDown(() => tester.binding.setSurfaceSize(null));
      final root = sample ? '/samples' : '/scripts/项目';
      const names = ['main.js', '示例.node.js', '测试.MJS', '脚本.JS'];
      entries = [
        for (final name in names) {...entry(name), 'path': '$root/$name'},
        if (!sample) {...entry('project.json'), 'path': '$root/project.json'},
      ];
      await show(tester, sample: sample, root: root);
      for (final name in names) {
        final path = '$root/$name';
        final expected = sample
            ? {'method': 'sampleAction', 'action': 'view', 'path': path}
            : {'method': 'aceOpenFile', 'path': path, 'readOnly': false};
        final title = find.text(name);
        final pencil = find.byTooltip('${sample ? "查看源码" : "编辑"}：$name');
        for (final target in [title, pencil]) {
          scriptRequests.clear();
          await tester.ensureVisible(target);
          await tester.pumpAndSettle();
          await tester.tap(target);
          await tester.pumpAndSettle();
          expect(scriptRequests, [expected], reason: '$name $target');
          NativeEditorGate.release();
        }
        scriptRequests.clear();
        await tester.tap(find.byTooltip('运行：$name'));
        await tester.pumpAndSettle();
        expect(scriptRequests, [{'method': 'run', 'path': path}]);
      }
      await tester.pumpWidget(const SizedBox());
    });
  }

  testWidgets('sample XML previews and Markdown has no run action', (tester) async {
    await show(tester);
    await tester.tap(find.text('layout.xml'));
    await tester.pumpAndSettle();
    expect(scriptRequests, [{'method': 'run', 'path': '/samples/layout.xml'}]);
    expect(find.byTooltip('运行：README.md'), findsNothing);
    expect(find.byTooltip('预览布局：layout.xml'), findsOneWidget);
    await tester.pumpWidget(const SizedBox());
  });

  testWidgets('local long press hosts without running twice or entering selection', (tester) async {
    await show(tester, sample: false);
    hostedReply = Completer<bool>();
    final run = find.byTooltip('运行：demo.js');
    await tester.longPress(run);
    await tester.pumpAndSettle();
    await tester.tap(run);
    await tester.pumpAndSettle();
    expect(hostedPaths, ['/samples/demo.js']);
    expect(calls, isNot(contains('run')));
    hostedReply!.complete(false);
    await tester.pumpAndSettle();
    expect(find.text('未能提交托管运行'), findsOneWidget);
    await tester.tap(run);
    await tester.pumpAndSettle();
    expect(calls.where((method) => method == 'run'), hasLength(1));
    await tester.pumpWidget(const SizedBox());
  });

  testWidgets('hosted sample and project menus pass their original paths', (tester) async {
    entries = [entry('demo.node.js'), entry('听海', directory: true, project: true)];
    await show(tester);
    for (final name in ['demo.node.js', '听海']) {
      await tester.tap(find.byTooltip('更多操作：$name'));
      await tester.pumpAndSettle();
      await tester.tap(find.text('托管运行'));
      await tester.pumpAndSettle();
    }
    await tester.longPress(find.byTooltip('运行项目：听海'));
    await tester.pumpAndSettle();
    expect(hostedPaths, ['/samples/demo.node.js', '/samples/听海', '/samples/听海']);
    expect(calls, isNot(contains('run')));
    expect(calls, isNot(contains('runProject')));
    expect(calls, isNot(contains('floatRun')));
    await tester.pumpWidget(const SizedBox());
  });

  Future<void> displayAction(WidgetTester tester, String name, {bool accept = true}) async {
    await tester.tap(find.byTooltip('更多操作：$name'));
    await tester.pumpAndSettle();
    await tester.tap(find.text('在虚拟屏运行'));
    await tester.pumpAndSettle();
    expect(find.textContaining('虚拟屏 → 运行中脚本'), findsOneWidget);
    expect(find.text('运行「$name」？'), findsOneWidget);
    await tester.tap(find.text(accept ? '在虚拟屏运行' : '取消'));
    await tester.pumpAndSettle();
  }

  testWidgets('sample files and project use one display, keeping real source paths',
      (tester) async {
    await tester.binding.setSurfaceSize(const Size(360, 720));
    addTearDown(() => tester.binding.setSurfaceSize(null));
    entries = [
      entry('demo.js'), entry('quick.MJS'), entry('node.ui.js'),
      entry('脚本工程', directory: true, project: true),
    ];
    await show(tester);
    await displayAction(tester, 'demo.js', accept: false);
    expect(displayOps, isEmpty);
    for (final name in ['demo.js', 'quick.MJS', 'node.ui.js', '脚本工程']) {
      await displayAction(tester, name);
    }
    expect(displayOps.map((op) => op['op']), [
      'status', 'start', 'script', 'preview',
      'status', 'script', 'status', 'script', 'status', 'script',
    ]);
    expect(displayOps.where((op) => op['op'] == 'script'), [
      for (final row in entries)
        {'op': 'script', 'slot': 1, 'path': row['path'], 'displayId': 33},
    ]);
    expect(displayOps[3], {'op': 'preview', 'slot': 1, 'on': true, 'displayId': 33});
    expect(scriptRequests, isEmpty);
    await tester.pumpWidget(const SizedBox());
  });

  testWidgets('file manager sends the chosen virtual slot from status to preview', (tester) async {
    await show(tester, sample: false);
    await tester.tap(find.byTooltip('更多操作：demo.js'));
    await tester.pumpAndSettle();
    await tester.tap(find.text('在虚拟屏运行'));
    await tester.pumpAndSettle();
    await tester.tap(find.text('屏 3'));
    await tester.pumpAndSettle();
    expect(displayOps, isEmpty);
    await tester.tap(find.text('在虚拟屏运行'));
    await tester.pumpAndSettle();
    expect(displayOps.map((op) => op['op']), ['status', 'start', 'script', 'preview']);
    expect(displayOps.map((op) => op['slot']), everyElement(3));
    expect(displayOps.last['displayId'], 33);
    expect(scriptRequests, isEmpty);
    await tester.pumpWidget(const SizedBox());
  });

  testWidgets('文件管理只认所选后端，内置待命可启动，外部授权不替代内置', (tester) async {
    internalDisplay = true;
    await show(tester, sample: false);
    await displayAction(tester, 'demo.js');
    expect(find.textContaining('通过终端或无线调试启动内置 ADB'), findsOneWidget);
    expect(displayOps.map((op) => op['op']), ['status']);
    displayOps.clear();
    displayAuthorized = false;
    onDemand = true;
    await displayAction(tester, 'demo.js');
    expect(displayOps.map((op) => op['op']), ['status', 'start', 'script', 'preview']);
    expect(scriptRequests, isEmpty);
    await tester.pumpWidget(const SizedBox());
  });

  testWidgets('workspace virtual run refuses missing grants and replaced displays, never falls back',
      (tester) async {
    await show(tester, sample: false);
    displayAuthorized = false;
    await displayAction(tester, 'demo.js');
    expect(find.textContaining('启动 Shizuku'), findsOneWidget);
    expect(displayOps.map((op) => op['op']), ['status']);
    displayAuthorized = true;
    staleDisplay = true;
    displayId = 61;
    await displayAction(tester, 'demo.js');
    expect(find.textContaining('虚拟屏已变化'), findsOneWidget);
    expect(displayOps.map((op) => op['op']), ['status', 'status', 'script']);
    expect(displayOps.last['displayId'], 61);
    expect(scriptRequests, isEmpty);
    await tester.pumpWidget(const SizedBox());
  });

  testWidgets('preview failure after attaching reports launch success without re-submission',
      (tester) async {
    displayId = 52;
    failPreview = true;
    await show(tester);
    await displayAction(tester, 'demo.js');
    expect(find.textContaining('脚本已启动，显示小窗失败：需要悬浮窗权限'), findsOneWidget);
    expect(displayOps.map((op) => op['op']), ['status', 'script', 'preview']);
    expect(scriptRequests, isEmpty);
    await tester.pumpWidget(const SizedBox());
  });

  for (final compact in [true, false]) {
    testWidgets('sample directory header uses project entry and hides writable actions (compact=$compact)',
        (tester) async {
      await tester.binding.setSurfaceSize(Size(compact ? 330 : 800, 740));
      addTearDown(() => tester.binding.setSurfaceSize(null));
      entries = [entry('project.json'), entry('main.js')];
      displayId = 71;
      displayResult = 'STARTED';
      await show(tester, root: '/samples/工程');
      if (compact) {
        await tester.tap(find.byTooltip('目录操作'));
        await tester.pumpAndSettle();
        expect(find.text('项目配置与编译'), findsNothing);
        await tester.tap(find.text('在虚拟屏运行'));
      } else {
        expect(find.byTooltip('项目配置与编译'), findsNothing);
        await tester.tap(find.byTooltip('在虚拟屏运行'));
      }
      await tester.pumpAndSettle();
      expect(find.text('运行「工程」？'), findsOneWidget);
      await tester.tap(find.text('在虚拟屏运行'));
      await tester.pumpAndSettle();
      expect(displayOps, [
        {'op': 'status', 'slot': 1},
        {'op': 'script', 'slot': 1, 'path': '/samples/工程', 'displayId': 71},
      ]);
      expect(find.textContaining('脚本已启动'), findsOneWidget);
      expect(scriptRequests, isEmpty);
      await tester.pumpWidget(const SizedBox());
    });
  }

  testWidgets('wide project toolbar hosts from project directory, not main.js', (tester) async {
    entries = [entry('project.json'), entry('main.js')];
    await show(tester, sample: false);
    await tester.tap(find.byTooltip('托管运行'));
    await tester.pumpAndSettle();
    expect(hostedPaths, ['/samples']);
    expect(calls, isNot(contains('runProject')));
    await tester.pumpWidget(const SizedBox());
  });

  testWidgets('resource menu omits build and script actions; text still edits', (tester) async {
    await show(tester);
    await tester.tap(find.byTooltip('更多操作：README.md'));
    await tester.pumpAndSettle();
    expect(find.text('编译 APK'), findsNothing);
    expect(find.text('运行示例'), findsNothing);
    expect(find.text('托管运行'), findsNothing);
    expect(find.text('在虚拟屏运行'), findsNothing);
    await tester.tap(find.text('查看示例'));
    await tester.pumpAndSettle();
    expect(calls, contains('sampleAction'));
    expect(calls, isNot(contains('run')));
    await tester.pumpWidget(const SizedBox());
  });

  testWidgets('floating run opens controls and shows permission instructions only if needed', (tester) async {
    await show(tester, sample: false);

    Future<void> openControls() async {
      await tester.tap(find.byTooltip('更多操作：demo.js'));
      await tester.pumpAndSettle();
      expect(find.text('打开控制条，再点击运行'), findsOneWidget);
      await tester.tap(find.text('悬浮运行'));
      await tester.pumpAndSettle();
    }

    await openControls();
    expect(calls.where((method) => method == 'floatRun'), hasLength(1));
    expect(calls, isNot(contains('run')));
    expect(find.byType(SnackBar), findsNothing);

    needsFloatingPermission = true;
    await openControls();
    expect(calls.where((method) => method == 'floatRun'), hasLength(2));
    expect(calls, isNot(contains('run')));
    expect(find.text('允许悬浮窗权限后返回，控制条会自动打开'), findsOneWidget);
    await tester.pumpWidget(const SizedBox());
  });

  testWidgets('auto files can run directly but have no floating controls entry', (tester) async {
    entries = [entry('capture.auto')];
    await show(tester, sample: false);
    await tester.tap(find.text('capture.auto'));
    await tester.pumpAndSettle();
    expect(scriptRequests, [{'method': 'run', 'path': '/samples/capture.auto'}]);
    calls.clear();
    await tester.tap(find.byTooltip('更多操作：capture.auto'));
    await tester.pumpAndSettle();
    expect(find.text('悬浮运行'), findsNothing);
    expect(find.text('托管运行'), findsNothing);
    expect(find.text('在虚拟屏运行'), findsNothing);
    await tester.tap(find.text('运行脚本'));
    await tester.pumpAndSettle();
    expect(calls, contains('run'));
    expect(calls, isNot(contains('floatRun')));
    await tester.pumpWidget(const SizedBox());
  });

  testWidgets('script file row edits; binary resources use an external app', (tester) async {
    await show(tester, sample: false);
    await tester.tap(find.text('demo.js'));
    await tester.pumpAndSettle();
    expect(calls, contains('aceOpenFile'));
    expect(calls, isNot(contains('run')));
    await tester.tap(find.text('lib.so'));
    await tester.pumpAndSettle();
    expect(calls, contains('openWith'));
    await tester.pumpWidget(const SizedBox());
  });

  testWidgets('changing the root rejects an old in-flight directory response', (tester) async {
    final oldReply = Completer<List<dynamic>>();
    TestDefaultBinaryMessengerBinding.instance.defaultBinaryMessenger.setMockDecodedMessageHandler<String>(
      LocalBridge.channel, (message) async {
        final request = jsonDecode(message!) as Map;
        final method = request['method'];
        dynamic data = {};
        if (method == 'fileClipboard') data = {'paths': []};
        if (method == 'list') data = request['args']['path'] == '/old' ? await oldReply.future
          : [{'name': 'new.txt', 'path': '/new/new.txt', 'directory': false}];
        return jsonEncode({'ok': true, 'data': data});
      });
    await tester.pumpWidget(MaterialApp(home: Scaffold(body: FileBrowser(
      key: const ValueKey('files'), root: '/old', title: '脚本', revision: 0))));
    await tester.pump();
    await show(tester, sample: false, root: '/new');
    expect(find.text('new.txt'), findsOneWidget);
    oldReply.complete([{'name': 'old.txt', 'path': '/old/old.txt', 'directory': false}]);
    await tester.pumpAndSettle();
    expect(find.text('old.txt'), findsNothing);
    expect(find.text('new.txt'), findsOneWidget);
    await tester.pumpWidget(const SizedBox());
  });

  testWidgets('settings confirms a saved directory instead of accepting a stale getter', (tester) async {
    var root = '/old';
    var saved = false;
    TestDefaultBinaryMessengerBinding.instance.defaultBinaryMessenger.setMockDecodedMessageHandler<String>(
      LocalBridge.channel, (message) async {
        final request = jsonDecode(message!) as Map;
        dynamic data = {};
        switch (request['method']) {
          case 'runtimePreferences': data = {'stableMode': false, 'consoleMaxLogCount': 1000,
            'logMaxFileSize': 1024, 'logMaxBackups': 5, 'consoleInitialReadFileSize': 256}; break;
          case 'scriptsRoot':
            if (request['args']['path'] != null) { root = request['args']['path']; saved = true; }
            data = {'path': root, 'saved': saved}; break;
          case 'editorSettings': data = {'textSize': 14}; break;
          case 'updateSource': data = {'url': ''}; break;
        }
        return jsonEncode({'ok': true, 'data': data});
      });
    await tester.pumpWidget(MaterialApp(home: GeneralSettingsPage(root: root, onTheme: (_) {})));
    await tester.pumpAndSettle();
    await tester.ensureVisible(find.text('更改目录'));
    await tester.tap(find.text('更改目录'));
    await tester.pumpAndSettle();
    await tester.enterText(find.byType(TextField), '/new');
    await tester.tap(find.text('保存'));
    await tester.pumpAndSettle();
    expect(saved, isTrue);
    expect(root, '/new');
    expect(find.text('/new'), findsOneWidget);
    await tester.pumpWidget(const SizedBox());
  });
}
