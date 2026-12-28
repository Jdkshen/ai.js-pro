import 'dart:async';
import 'dart:convert';

import 'package:flutter/material.dart';
import 'package:flutter/services.dart';
import 'package:flutter_test/flutter_test.dart';
import '../lib/app_theme.dart';
import '../lib/bridge.dart';
import '../lib/glass.dart';
import '../lib/main.dart';

const browserKey = ValueKey('browser');

void main() {
  TestWidgetsFlutterBinding.ensureInitialized();
  late List<String> calls;
  Completer<Map<String, dynamic>>? preferences;

  setUp(() {
    calls = [];
    preferences = null;
    GlassRefraction.preference = false;
    TestDefaultBinaryMessengerBinding.instance.defaultBinaryMessenger
        .setMockDecodedMessageHandler<String>(LocalBridge.channel, (message) async {
      final request = jsonDecode(message!) as Map;
      final method = request['method'] as String;
      calls.add(method);
      final dynamic data;
      switch (method) {
        case 'browserPreferences':
          data = preferences == null ? <String, dynamic>{} : await preferences!.future;
          break;
        case 'sampleLibrary':
        case 'list':
        case 'importRecords':
          data = <dynamic>[];
          break;
        case 'bootstrap':
          data = {'scripts': '/scripts', 'samples': '/samples', 'dark': false};
          break;
        case 'deviceState':
          data = {'storageGranted': true, 'overlayGranted': true, 'accessibilityEnabled': true};
          break;
        case 'mcpState':
          data = {'running': false, 'liveRunning': false, 'port': 8872};
          break;
        case 'mcpWorkspaceReview':
          data = {'items': <dynamic>[]};
          break;
        case 'localCatalog':
          data = {'items': <dynamic>[]};
          break;
        case 'tasks':
          data = {'running': <dynamic>[], 'scheduled': <dynamic>[]};
          break;
        case 'nativePackagingRequest':
        case 'pendingAction':
        case 'drawerPreferences':
        case 'settings':
          data = <String, dynamic>{};
          break;
        case 'fileClipboard':
          data = {'paths': <String>[]};
          break;
        default:
          throw StateError('Unexpected bridge request: $method');
      }
      return jsonEncode({'ok': true, 'data': data});
    });
  });

  tearDown(() {
    GlassRefraction.reset();
    TestDefaultBinaryMessengerBinding.instance.defaultBinaryMessenger
        .setMockDecodedMessageHandler<String>(LocalBridge.channel, null);
  });

  Future<void> show(WidgetTester tester, {bool active = true, int revision = 0}) =>
      tester.pumpWidget(MaterialApp(home: Scaffold(body: FileBrowser(
          key: browserKey, root: '/samples', title: '示例', readOnly: true,
          active: active, revision: revision))));

  Future<void> close(WidgetTester tester) => tester.pumpWidget(const SizedBox());

  testWidgets('first list waits for preferences and runs exactly once', (tester) async {
    preferences = Completer<Map<String, dynamic>>();
    await show(tester);
    await tester.pump(const Duration(milliseconds: 100));
    expect(calls.where((x) => x == 'list'), isEmpty);
    preferences!.complete({'descending': true});
    await tester.pumpAndSettle();
    expect(calls.where((x) => x == 'list').length, 1);
    expect(calls.where((x) => x == 'sampleLibrary').length, 1);
    await close(tester);
  });

  testWidgets('hidden pages defer scans and multiple revisions until activation', (tester) async {
    await show(tester, active: false);
    await tester.pump(const Duration(seconds: 3));
    await show(tester, active: false, revision: 1);
    await show(tester, active: false, revision: 2);
    expect(calls.where((x) => x == 'list'), isEmpty);
    expect(calls.where((x) => x == 'sampleLibrary'), isEmpty);
    await show(tester, revision: 2);
    await tester.pumpAndSettle();
    expect(calls.where((x) => x == 'list').length, 1);
    await close(tester);
  });

  testWidgets('an empty sample library is cached across automatic polls', (tester) async {
    await show(tester);
    await tester.pumpAndSettle();
    for (var i = 0; i < 3; i++) {
      await tester.pump(const Duration(seconds: 2));
      await tester.pumpAndSettle();
    }
    expect(calls.where((x) => x == 'list').length, 4);
    expect(calls.where((x) => x == 'sampleLibrary').length, 1);
    await tester.tap(find.byTooltip('刷新文件'));
    await tester.pumpAndSettle();
    expect(calls.where((x) => x == 'sampleLibrary').length, 2,
        reason: 'explicit refresh must still discover new downloadable samples');
    await close(tester);
  });

  testWidgets('activation before preferences finish still makes only one scan', (tester) async {
    preferences = Completer<Map<String, dynamic>>();
    await show(tester, active: false);
    await show(tester);
    expect(calls.where((x) => x == 'list'), isEmpty);
    preferences!.complete({});
    await tester.pumpAndSettle();
    expect(calls.where((x) => x == 'list').length, 1);
    await close(tester);
  });

  testWidgets('native splash reveals the workspace without a second overlay', (tester) async {
    await tester.pumpWidget(const GlassApp());
    expect(find.byType(Home), findsOneWidget);
    expect(find.byKey(const ValueKey('brand-splash')), findsNothing);
    await tester.pumpAndSettle();
    expect(calls.where((method) => method == 'list').length, 1);
    await tester.tap(find.byTooltip('打开菜单'));
    await tester.pumpAndSettle();
    expect(find.byKey(const ValueKey('drawer-header')), findsOneWidget);
    await close(tester);
  });

  testWidgets('host back delegates to the child route guard', (tester) async {
    await tester.pumpWidget(MaterialApp(home: Home(onTheme: (_) {})));
    await tester.pumpAndSettle();
    final dynamic state = tester.state(find.byType(Home));
    var blocked = 0;
    unawaited(Navigator.of(tester.element(find.byType(Home))).push(
      MaterialPageRoute<void>(
        builder: (_) => PopScope<void>(
          canPop: false,
          onPopInvokedWithResult: (didPop, result) {
            if (!didPop) blocked++;
          },
          child: const Scaffold(body: Text('未保存的配置')),
        ),
      ),
    ));
    await tester.pumpAndSettle();
    expect(state.handleBackPressed(), isTrue);
    await tester.pumpAndSettle();
    expect(blocked, 1);
    expect(find.text('未保存的配置'), findsOneWidget);
    await close(tester);
  });

  testWidgets('back closes the drawer before leaving the workspace', (tester) async {
    final messenger = tester.binding.defaultBinaryMessenger;
    var exits = 0;
    messenger.setMockMethodCallHandler(SystemChannels.platform, (call) async {
      if (call.method == 'SystemNavigator.pop') exits++;
      return null;
    });
    addTearDown(() => messenger.setMockMethodCallHandler(SystemChannels.platform, null));
    await tester.pumpWidget(const GlassApp());
    await tester.pumpAndSettle();
    await tester.tap(find.byTooltip('打开菜单'));
    await tester.pumpAndSettle();
    await tester.binding.handlePopRoute();
    await tester.pumpAndSettle();
    expect(find.byKey(const ValueKey('drawer-header')), findsNothing);
    expect(exits, 0);
    await tester.binding.handlePopRoute();
    await tester.pumpAndSettle();
    expect(exits, 1);
    await close(tester);
  });

  testWidgets('tab data loads after the animation and skips intermediate pages', (tester) async {
    await tester.pumpWidget(MaterialApp(home: Home(onTheme: (_) {})));
    await tester.pumpAndSettle();
    calls.clear();
    Finder tab(String label) => find.byWidgetPredicate((widget) =>
        widget is Semantics && widget.properties.label == label);
    await tester.tap(tab('资源'));
    await tester.pump();
    await tester.pump(const Duration(milliseconds: 100));
    expect(calls.where((x) => x == 'list' || x == 'localCatalog'), isEmpty,
        reason: 'intermediate example page and animation midpoint must not scan');
    await tester.pumpAndSettle();
    expect(calls.where((x) => x == 'localCatalog').length, 1);
    expect(calls.where((x) => x == 'list'), isEmpty);
    await close(tester);
  });

  testWidgets('long jumps never mount intervening tabs, including rapid retargets',
      (tester) async {
    await tester.pumpWidget(MaterialApp(home: Home(onTheme: (_) {})));
    await tester.pumpAndSettle();
    final browser = tester.state(find.byType(FileBrowser));
    calls.clear();
    await tester.tap(find.byKey(const ValueKey('workspace-tab-4')));
    await tester.pump();
    await tester.pump(const Duration(milliseconds: 64));
    expect(find.byType(TaskPage), findsOneWidget);
    expect(find.byType(CatalogPage, skipOffstage: false), findsNothing);
    expect(find.byType(FileBrowser, skipOffstage: false), findsOneWidget);
    await tester.tap(find.byKey(const ValueKey('workspace-tab-0')));
    await tester.pumpAndSettle();
    expect(tester.state(find.byType(FileBrowser)), same(browser));
    expect(tester.widget<FileBrowser>(find.byType(FileBrowser)).active, isTrue);
    expect(calls, isNot(contains('tasks')));
    expect(calls, isNot(contains('localCatalog')));
    await tester.tap(find.byKey(const ValueKey('workspace-tab-4')));
    await tester.pumpAndSettle();
    expect(tester.widget<TaskPage>(find.byType(TaskPage)).active, isTrue);
    expect(calls.where((x) => x == 'tasks'), hasLength(1));
    await close(tester);
  });

  testWidgets('dragging the navigation track settles and activates one page',
      (tester) async {
    await tester.pumpWidget(MaterialApp(home: Home(onTheme: (_) {})));
    await tester.pumpAndSettle();
    final track = find.byKey(const ValueKey('workspace-navigation'));
    await tester.drag(track, Offset(tester.getSize(track).width / 5, 0));
    await tester.pumpAndSettle();
    final sample = tester.widget<FileBrowser>(find.byType(FileBrowser));
    expect(sample.readOnly && sample.active, isTrue);
    expect(calls.where((x) => x == 'sampleLibrary'), hasLength(1));
    await close(tester);
  });

  testWidgets('resource MCP tester reads state only when opened and back returns to scripts',
      (tester) async {
    await tester.pumpWidget(MaterialApp(home: Home(onTheme: (_) {})));
    await tester.pumpAndSettle();
    await tester.tap(find.byWidgetPredicate((widget) =>
        widget is Semantics && widget.properties.label == '资源'));
    await tester.pumpAndSettle();

    expect(find.byType(McpTestPage, skipOffstage: false), findsNothing);
    expect(calls, isNot(contains('mcpState')));

    await tester.tap(find.text('MCP 测试'));
    await tester.pumpAndSettle();
    final testerPage = find.byType(McpTestPage, skipOffstage: false);
    expect(tester.widget<McpTestPage>(testerPage).active, isTrue);
    expect(calls.where((call) => call == 'mcpState'), hasLength(1));
    expect(calls, isNot(contains('mcpSet')));

    await tester.binding.handlePopRoute();
    await tester.pumpAndSettle();
    expect(tester.widget<McpTestPage>(testerPage).active, isFalse);
    expect(find.text('MCP 测试').hitTestable(), findsOneWidget);
    expect(find.text('内置示例目录').hitTestable(), findsOneWidget);
    await close(tester);
  });

  testWidgets('MCP service controls fit a narrow page in both themes with larger text',
      (tester) async {
    tester.view.devicePixelRatio = 1;
    tester.view.physicalSize = const Size(320, 640);
    addTearDown(tester.view.resetPhysicalSize);
    addTearDown(tester.view.resetDevicePixelRatio);

    for (final dark in [false, true]) {
      await tester.pumpWidget(MaterialApp(
        theme: AppTheme.create(dark),
        builder: (context, child) => MediaQuery(
          data: MediaQuery.of(context).copyWith(textScaler: const TextScaler.linear(1.4)),
          child: child!,
        ),
        home: const Scaffold(body: McpTestPage(active: true)),
      ));
      await tester.pumpAndSettle();
      expect(find.text('本机 MCP').hitTestable(), findsOneWidget);
      expect(find.text('MCP 服务已停止').hitTestable(), findsOneWidget);
      expect(find.text('开启 MCP 服务').hitTestable(), findsOneWidget);
      expect(tester.takeException(), isNull);
      await close(tester);
    }
  });
}
