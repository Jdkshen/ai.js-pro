import 'dart:async';
import 'dart:convert';

import 'package:flutter/material.dart';
import 'package:flutter_test/flutter_test.dart';

import '../lib/app_theme.dart';
import '../lib/bridge.dart';
import '../lib/main.dart';

void main() {
  TestWidgetsFlutterBinding.ensureInitialized();
  final messenger =
      TestDefaultBinaryMessengerBinding.instance.defaultBinaryMessenger;
  final requests = <String>[];
  final opens = <String>[];
  final backend = <String, Object>{};
  final states = <String, String>{};
  Completer<String>? delayedRead, delayedOpen;
  String result(Object data) => jsonEncode({'ok': true, 'data': data});
  Finder row(String key) => find.byKey(ValueKey('permission-$key'));

  setUp(() {
    requests.clear();
    opens.clear();
    delayedRead = delayedOpen = null;
    states
      ..clear()
      ..addAll({
        'storage': 'denied',
        'overlay': 'granted',
        'location': 'partial',
        'listener': 'unknown',
        'install': 'granted',
        'write': 'denied',
        'notifications': 'granted',
        'battery': 'denied',
        'usage': 'granted',
        'microphone': 'denied',
        'phone': 'denied',
      });
    backend
      ..clear()
      ..addAll({
        'provider': 'external-shizuku',
        'running': true,
        'authorized': false,
        'externalInstalled': true,
      });
    LocalBridge.listenForNativePackaging();
    messenger.setMockDecodedMessageHandler<String>(LocalBridge.channel, (
      raw,
    ) async {
      final request = jsonDecode(raw!) as Map;
      final method = request['method'] as String;
      requests.add(method);
      switch (method) {
        case 'mcpState':
          return result({'running': false, 'port': 8765});
        case 'deviceState':
          return result({
            'accessibilityEnabled': true,
            'accessibilityConnected': true,
            'overlayGranted': true,
            'floatingWindowShowing': false,
            'storageGranted': false,
            'packageName': 'com.example.variant',
          });
        case 'shizukuState':
          return result(backend);
        case 'virtualDisplayControl':
          expectSync(request['args'], {'op': 'authorize'});
          backend['authorized'] = true;
          return result({
            'backend': 'shizuku',
            'backendRunning': true,
            'backendAuthorized': true,
          });
        case 'drawerPermissions':
          final wait = delayedRead;
          delayedRead = null;
          return wait == null ? result(states) : await wait.future;
        case 'drawerPermissionOpen':
          final key = request['args']['key'] as String;
          expectSync(request['args'], {'key': key});
          opens.add(key);
          final wait = delayedOpen;
          delayedOpen = null;
          return wait == null
              ? result({'opened': true, 'route': 'settings'})
              : await wait.future;
        default:
          return result({});
      }
    });
  });
  tearDown(
    () => messenger.setMockDecodedMessageHandler<String>(
      LocalBridge.channel,
      null,
    ),
  );

  Future<void> mount(
    WidgetTester tester, {
    bool dark = false,
    double scale = 1.0,
  }) async {
    addTearDown(() => tester.pumpWidget(const SizedBox()));
    await tester.pumpWidget(
      MaterialApp(
        theme: AppTheme.create(dark),
        home: Scaffold(
          body: MediaQuery(
            data: MediaQueryData(
              size: const Size(320, 600),
              textScaler: TextScaler.linear(scale),
            ),
            child: ServiceDrawer(
              active: true,
              root: '',
              onTheme: (_) {},
              openWorkspace: () {},
              onTab: (_) {},
              openPage: (_) {},
            ),
          ),
        ),
      ),
    );
    await tester.pumpAndSettle();
    expect(requests, isNot(contains('drawerPermissions')));
    await tester.tap(find.text('权限管理'));
    await tester.pumpAndSettle();
    expect(tester.takeException(), isNull);
  }

  Future<void> reveal(WidgetTester tester, String key) async {
    await tester.ensureVisible(row(key));
    await tester.pumpAndSettle();
  }

  Future<void> resume(WidgetTester tester) async {
    await messenger.handlePlatformMessage(
      LocalBridge.channel.name,
      LocalBridge.channel.codec.encodeMessage(
        jsonEncode({'event': 'processResumed'}),
      ),
      null,
    );
    await tester.pump();
    await tester.pump();
  }

  testWidgets('展开只读，隐藏缺失入口，区分显示、授权和大致位置', (tester) async {
    await mount(tester);
    expect(find.text('已隐藏'), findsOneWidget);
    expect(
      find.descendant(of: row('overlay'), matching: find.text('已允许')),
      findsOneWidget,
    );
    expect(find.text('大致位置'), findsOneWidget);
    expect(
      find.descendant(of: row('listener'), matching: find.text('待确认')),
      findsOneWidget,
    );
    for (final key in ['secure', 'apps', 'promoted', 'pip']) {
      expect(row(key), findsNothing);
    }
    await tester.pump(const Duration(seconds: 5));
    expect(requests.where((m) => m == 'drawerPermissions'), hasLength(1));
    expect(requests, isNot(contains('virtualDisplayControl')));
    expect(requests, isNot(contains('privilegeControl')));
    expect(opens, isEmpty);
    await tester.tap(find.text('权限管理'));
    await tester.pumpAndSettle();
    await resume(tester);
    expect(requests.where((m) => m == 'drawerPermissions'), hasLength(1));
  });

  testWidgets('打开设置不当作已授权，连点只申请一次，收到结果与前台恢复后同步', (tester) async {
    await mount(tester);
    final wait = delayedOpen = Completer<String>();
    await tester.tap(row('storage'));
    await tester.pump();
    await tester.tap(row('storage'));
    await tester.pump();
    expect(opens, ['storage']);
    wait.complete(result({'opened': true, 'route': 'request'}));
    await tester.pumpAndSettle();
    expect(
      find.descendant(of: row('storage'), matching: find.text('未允许')),
      findsOneWidget,
    );
    states['storage'] = 'granted';
    await resume(tester);
    expect(
      find.descendant(of: row('storage'), matching: find.text('已允许')),
      findsOneWidget,
    );
    tester.binding.handleAppLifecycleStateChanged(AppLifecycleState.paused);
    await tester.pump();
    states['storage'] = 'denied';
    tester.binding.handleAppLifecycleStateChanged(AppLifecycleState.resumed);
    await tester.pumpAndSettle();
    expect(
      find.descendant(of: row('storage'), matching: find.text('未允许')),
      findsOneWidget,
    );
    expect(opens, ['storage']);
  });

  testWidgets('退回应用权限列表时引导对应项，刷新不锁住下一个入口', (tester) async {
    await mount(tester, dark: true, scale: 1.4);
    await reveal(tester, 'storage');
    final first = delayedOpen = Completer<String>();
    final pending = delayedRead = Completer<String>();
    await tester.tap(row('storage'));
    await tester.pump();
    first.complete(
      result({
        'opened': true,
        'route': 'permissions',
        'hint': '请在 AI.js Pro 权限中选择「文件和媒体」',
      }),
    );
    await tester.pump();
    await tester.pump();
    expect(find.textContaining('文件和媒体'), findsOneWidget);
    await tester.ensureVisible(row('overlay'));
    await tester.pump();
    await tester.tap(row('overlay'));
    await tester.pump();
    expect(opens, ['storage', 'overlay']);
    pending.complete(result(states));
    await tester.pumpAndSettle();
    expect(find.textContaining('文件和媒体'), findsNothing);
    expect(tester.takeException(), isNull);
  });

  testWidgets('系统无法打开时保留行内错误，下一次点击仍可打开', (tester) async {
    await mount(tester);
    final first = delayedOpen = Completer<String>();
    await tester.tap(row('overlay'));
    first.complete(result({'opened': false}));
    await tester.pumpAndSettle();
    expect(find.textContaining('无法打开'), findsOneWidget);
    await tester.tap(row('overlay'));
    await tester.pumpAndSettle();
    expect(find.textContaining('无法打开'), findsNothing);
    expect(opens, ['overlay', 'overlay']);
  });

  testWidgets('迟到的查询不能覆盖新结果，单次失败可刷新恢复', (tester) async {
    await mount(tester);
    final pending = delayedRead = Completer<String>();
    await tester.tap(find.byTooltip('刷新权限状态'));
    await tester.pump();
    states['storage'] = 'granted';
    await resume(tester);
    pending.complete(result({'storage': 'denied'}));
    await tester.pumpAndSettle();
    expect(
      find.descendant(of: row('storage'), matching: find.text('已允许')),
      findsOneWidget,
    );
    states.remove('storage');
    await resume(tester);
    expect(find.textContaining('权限状态读取失败'), findsOneWidget);
    expect(row('storage'), findsNothing);
    states['storage'] = 'denied';
    await tester.tap(find.byTooltip('刷新权限状态'));
    await tester.pumpAndSettle();
    expect(row('storage'), findsOneWidget);
    expect(find.textContaining('权限状态读取失败'), findsNothing);
  });

  testWidgets('逐项打开，系统仅收到选中的权限名称，大字号深色可滚到末尾', (tester) async {
    states.addAll({'apps': 'granted', 'pip': 'denied', 'promoted': 'denied'});
    await mount(tester, dark: true, scale: 1.45);
    for (final key in [...states.keys, 'details']) {
      await reveal(tester, key);
      await tester.tap(row(key));
      await tester.pumpAndSettle();
      expect(opens.last, key);
      expect(tester.takeException(), isNull);
    }
    expect(opens, [...states.keys, 'details']);
  });

  testWidgets('录屏只说明按次确认，安全设置按真实包名给出命令，外部授权仅点击时调用', (tester) async {
    states['secure'] = 'denied';
    await mount(tester);
    await reveal(tester, 'capture');
    await tester.tap(row('capture'));
    await tester.pumpAndSettle();
    expect(find.textContaining('确认窗口'), findsOneWidget);
    await tester.tap(find.text('关闭'));
    await tester.pumpAndSettle();
    for (final action in ['grant', 'revoke']) {
      await reveal(tester, 'secure');
      await tester.tap(row('secure'));
      await tester.pumpAndSettle();
      expect(
        find.byWidgetPredicate(
          (w) =>
              w is SelectableText &&
              w.data ==
                  'adb shell pm $action com.example.variant android.permission.WRITE_SECURE_SETTINGS',
        ),
        findsOneWidget,
      );
      await tester.tap(find.text('关闭'));
      await tester.pumpAndSettle();
      states['secure'] = 'granted';
      await resume(tester);
    }
    expect(opens, isEmpty);
    expect(requests, isNot(contains('virtualDisplayControl')));
    await reveal(tester, 'shizuku');
    await tester.tap(row('shizuku'));
    await tester.pumpAndSettle();
    expect(requests.where((m) => m == 'virtualDisplayControl'), hasLength(1));
    expect(find.text('已授权'), findsOneWidget);
  });
}
