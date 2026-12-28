import 'dart:async';
import 'dart:convert';

import 'package:flutter/material.dart';
import 'package:flutter_test/flutter_test.dart';

import '../lib/bridge.dart';
import '../lib/main.dart';

void main() {
  TestWidgetsFlutterBinding.ensureInitialized();
  final messenger =
      TestDefaultBinaryMessengerBinding.instance.defaultBinaryMessenger;
  const drawerKey = 'service-accessibilityEnabled';
  const pageKey = 'device-accessibility-switch';
  const enable = 'shizukuEnableAccessibility';
  const disable = 'disableAccessibility';
  const settings = 'accessibilitySettings';
  final requests = <String>[];
  final state = <String, Object>{};
  final backend = <String, Object>{};
  Completer<String>? pendingEnable, pendingState, pendingDisable;
  String json(Object value) => jsonEncode({'ok': true, 'data': value});
  Finder locate(String key) => find.byKey(ValueKey(key));

  setUp(() {
    requests.clear();
    pendingEnable = pendingState = pendingDisable = null;
    state
      ..clear()
      ..addAll({
        'overlayGranted': false,
        'storageGranted': true,
        'accessibilityEnabled': false,
        'accessibilityConnected': false,
        'accessibilitySettingsReadable': true,
        'hasSecureSettingsPermission': true,
        'shizukuAuthorized': false,
      });
    backend
      ..clear()
      ..addAll({
        'running': false,
        'supported': true,
        'authorized': false,
        'busy': false,
        'phase': 'idle',
      });
    messenger.setMockDecodedMessageHandler<String>(LocalBridge.channel, (
      raw,
    ) async {
      final request = jsonDecode(raw!) as Map;
      final method = request['method'] as String;
      requests.add(method);
      switch (method) {
        case 'mcpState':
          return json({'running': false, 'port': 8765});
        case 'computerPluginState':
          return json({'debugServerListening': false});
        case 'deviceState':
          final pending = pendingState;
          pendingState = null;
          return pending == null ? json(state) : await pending.future;
        case 'shizukuState':
          return json(backend);
        case disable:
          expectSync(request['args'], isEmpty);
          if (pendingDisable != null) return pendingDisable!.future;
          state['accessibilityEnabled'] = state['accessibilityConnected'] =
              false;
          return json({'phase': 'success', 'busy': false, 'hint': '已关闭'});
        case enable:
          expectSync(request['args']['authorizedOnly'], isTrue);
          final pending = pendingEnable;
          if (pending != null) return pending.future;
          state['accessibilityEnabled'] = state['accessibilityConnected'] =
              true;
          return json({...backend, 'phase': 'success'});
        default:
          return json({});
      }
    });
  });
  tearDown(
    () => messenger.setMockDecodedMessageHandler<String>(
      LocalBridge.channel,
      null,
    ),
  );

  Future<void> mount(WidgetTester tester, String key) async {
    LocalBridge.listenForNativePackaging();
    addTearDown(() => tester.pumpWidget(const SizedBox()));
    await tester.pumpWidget(
      MaterialApp(
        home: Scaffold(
          body: key == drawerKey
              ? ServiceDrawer(
                  active: true,
                  root: '',
                  onTheme: (_) {},
                  openWorkspace: () {},
                  onTab: (_) {},
                  openPage: (_) {},
                )
              : const DevicePage(),
        ),
      ),
    );
    await tester.pumpAndSettle();
    await tester.ensureVisible(locate(key));
    await tester.pumpAndSettle();
  }

  Future<void> notify(WidgetTester tester, {bool foreground = true}) async {
    final before = requests.where((method) => method == 'deviceState').length;
    await messenger.handlePlatformMessage(
      LocalBridge.channel.name,
      LocalBridge.channel.codec.encodeMessage(
        jsonEncode({'event': 'accessibilityState', 'connected': true}),
      ),
      null,
    );
    // Deliver the stream event, then paint the asynchronous deviceState
    // result without advancing the two-second polling timer.
    await tester.pump();
    await tester.pump();
    expect(
      requests.where((method) => method == 'deviceState').length,
      before + (foreground ? 1 : 0),
    );
  }

  for (final key in [drawerKey, pageKey]) {
    final connected = key == drawerKey ? '已连接' : '已连接 · 拨动开关关闭';
    testWidgets('$key 关闭未绑定设置失败后保持开，不跳设置，点击整行手动处理', (tester) async {
      state['accessibilityEnabled'] = true;
      state['hasSecureSettingsPermission'] = false;
      await mount(tester, key);
      expect(find.text('系统已开启 · 服务未连接'), findsOneWidget);
      final toggle = locate(key);
      expect(tester.widget<Switch>(toggle).value, isTrue);
      pendingDisable = Completer<String>();
      final change = tester.widget<Switch>(toggle).onChanged!;
      change(false);
      change(false);
      await tester.pump();
      expect(tester.widget<Switch>(toggle).onChanged, isNull);
      expect(requests.where((x) => x == disable), hasLength(1));
      pendingDisable!.complete(
        json({'phase': 'failed', 'busy': false, 'hint': '服务未绑定'}),
      );
      await tester.pumpAndSettle();
      expect(tester.widget<Switch>(toggle).value, isTrue);
      expect(find.textContaining('在系统设置中关闭'), findsWidgets);
      expect(requests, isNot(contains(settings)));
      expect(requests, isNot(contains(enable)));
      await tester.tap(find.text('无障碍服务'));
      await tester.pumpAndSettle();
      expect(requests.where((x) => x == settings), hasLength(1));
    });
    testWidgets('$key 关闭回执显示成功但实际服务未断开，复查后才允许显示关闭', (tester) async {
      state['accessibilityEnabled'] = state['accessibilityConnected'] = true;
      await mount(tester, key);
      final toggle = locate(key);
      pendingDisable = Completer<String>();
      await tester.tap(toggle);
      await tester.pump();
      state['accessibilityEnabled'] = false;
      pendingDisable!.complete(
        json({'phase': 'success', 'busy': false, 'hint': '已关闭'}),
      );
      await tester.pumpAndSettle();
      expect(tester.widget<Switch>(toggle).value, isTrue);
      expect(find.textContaining('尚未确认服务断开'), findsOneWidget);
      expect(requests, isNot(contains(settings)));
      expect(requests, isNot(contains(enable)));
      state['accessibilityConnected'] = false;
      await notify(tester);
      expect(tester.widget<Switch>(toggle).value, isFalse);
      expect(find.textContaining('尚未确认服务断开'), findsNothing);
      expect(requests.where((x) => x == disable), hasLength(1));
    });
    testWidgets('$key 已配对内置 ADB 待命时仅主动拨开连接，关闭按需后恢复系统设置', (tester) async {
      state.addAll({
        'hasSecureSettingsPermission': false,
        'shizukuAuthorized': false,
        'accessibilityAdbOnDemand': true,
      });
      backend.addAll({'provider': 'internal-adb', 'backendOnDemand': true});
      await mount(tester, key);
      final toggle = locate(key);
      expect(find.text(key == drawerKey ? '内置 ADB 待命' : '内置 ADB 待命 · 拨动开关连接并开启'), findsOneWidget);
      await notify(tester);
      await tester.pump(const Duration(seconds: 3));
      await tester.pumpAndSettle();
      expect(requests, isNot(contains(enable)));
      expect(requests, isNot(contains('privilegeControl')));
      await tester.tap(toggle);
      await tester.pumpAndSettle();
      expect(requests.where((method) => method == enable), hasLength(1));
      expect(requests, isNot(contains(settings)));
      expect(tester.widget<Switch>(toggle).value, isTrue);
      expect(find.text(connected), findsOneWidget);
      state.addAll({
        'accessibilityEnabled': false,
        'accessibilityConnected': false,
        'accessibilityAdbOnDemand': false,
      });
      await notify(tester);
      expect(tester.widget<Switch>(toggle).value, isFalse);
      await tester.tap(toggle);
      await tester.pumpAndSettle();
      expect(requests.where((method) => method == settings), hasLength(1));
      expect(requests.where((method) => method == enable), hasLength(1));
    });

    testWidgets('$key 切到后台后事件和过期回调不写权限，前台回读手动关闭', (tester) async {
      state['accessibilityEnabled'] = state['accessibilityConnected'] = true;
      await mount(tester, key);
      final toggle = locate(key);
      final change = tester.widget<Switch>(toggle).onChanged!;
      tester.binding.handleAppLifecycleStateChanged(AppLifecycleState.inactive);
      state['accessibilityEnabled'] = state['accessibilityConnected'] = false;
      change(true);
      await notify(tester, foreground: false);
      await tester.pump(const Duration(seconds: 3));
      tester.binding.handleAppLifecycleStateChanged(AppLifecycleState.resumed);
      await tester.pumpAndSettle();
      expect(tester.widget<Switch>(toggle).value, isFalse);
      expect(requests, isNot(contains(enable)));
      expect(requests, isNot(contains(settings)));
      expect(requests, isNot(contains('repairAccessibility')));
    });

    testWidgets('$key 授权被系统撤销时不重试，下次仅打开系统设置', (tester) async {
      await mount(tester, key);
      pendingEnable = Completer<String>();
      final toggle = locate(key);
      await tester.tap(toggle);
      await tester.pump();
      state['hasSecureSettingsPermission'] = false;
      pendingEnable!.complete(
        json({...backend, 'phase': 'failed', 'hint': '权限已撤销'}),
      );
      await tester.pumpAndSettle();
      expect(find.text('权限已撤销'), findsWidgets);
      expect(tester.widget<Switch>(toggle).value, isFalse);
      await tester.tap(toggle);
      await tester.pumpAndSettle();
      expect(requests.where((x) => x == enable), hasLength(1));
      expect(requests.where((x) => x == settings), hasLength(1));
      expect(requests, isNot(contains('repairAccessibility')));
    });

    testWidgets('$key 只在拨开时执行已授权请求，手动关闭不反开，点击整行去系统设置', (tester) async {
      await mount(tester, key);
      final toggle = locate(key);
      expect(find.textContaining('ADB 已授权'), findsOneWidget);
      expect(requests, isNot(contains(enable)));
      await tester.tap(find.text('无障碍服务'));
      await tester.pumpAndSettle();
      expect(requests, isNot(contains(enable)));
      expect(requests.where((x) => x == settings), hasLength(1));
      await tester.tap(toggle);
      await tester.pumpAndSettle();
      expect(tester.widget<Switch>(toggle).value, isTrue);
      expect(find.text(connected), findsOneWidget);
      await tester.tap(toggle);
      await tester.pumpAndSettle();
      expect(requests.where((x) => x == settings), hasLength(1));
      expect(requests.where((x) => x == disable), hasLength(1));
      expect(tester.widget<Switch>(toggle).value, isFalse);
      backend.addAll({'phase': 'success', 'hint': '无障碍服务已启用'});
      await notify(tester);
      expect(tester.widget<Switch>(toggle).value, isFalse);
      await tester.pump(const Duration(seconds: 3));
      await tester.pumpAndSettle();
      expect(requests.where((x) => x == enable), hasLength(1));
      expect(find.text('无障碍服务已启用'), findsNothing);
      expect(requests, isNot(contains('repairAccessibility')));
    });

    testWidgets('$key 外部已授权可开启，阻止连点和旧轮询覆盖新状态', (tester) async {
      state.addAll({
        'hasSecureSettingsPermission': false,
        'shizukuAuthorized': true,
      });
      await mount(tester, key);
      final toggle = locate(key);
      final old = pendingState = Completer<String>();
      final stale = json(state);
      await tester.pump(const Duration(seconds: 2));
      expect(pendingState, isNull);
      pendingEnable = Completer<String>();
      final change = tester.widget<Switch>(toggle).onChanged!;
      change(true);
      change(true);
      await tester.pump();
      expect(tester.widget<Switch>(toggle).onChanged, isNull);
      expect(requests.where((x) => x == enable), hasLength(1));
      state['accessibilityEnabled'] = state['accessibilityConnected'] = true;
      pendingEnable!.complete(json({...backend, 'phase': 'success'}));
      await tester.pumpAndSettle();
      expect(tester.widget<Switch>(toggle).value, isTrue);
      old.complete(stale);
      await tester.pumpAndSettle();
      expect(tester.widget<Switch>(toggle).value, isTrue);
      expect(find.text(connected), findsOneWidget);
      expect(requests, isNot(contains(settings)));
    });

    testWidgets('$key 旧版未授权、设置不可读都只进设置，不隐式申请其他授权', (tester) async {
      state
        ..remove('hasSecureSettingsPermission')
        ..remove('accessibilityConnected')
        ..remove('accessibilitySettingsReadable');
      await mount(tester, key);
      await tester.tap(locate(key));
      await tester.pumpAndSettle();
      state.addAll({
        'accessibilitySettingsReadable': false,
        'hasSecureSettingsPermission': true,
      });
      await notify(tester);
      expect(find.textContaining('权限状态未确认'), findsOneWidget);
      await tester.tap(locate(key));
      await tester.pumpAndSettle();
      expect(requests.where((x) => x == settings), hasLength(2));
      expect(requests, isNot(contains(enable)));
    });

    testWidgets('$key 仅写入设置但服务未连接不能报已连接，实际连接后才消除提示', (tester) async {
      await mount(tester, key);
      pendingEnable = Completer<String>();
      await tester.tap(locate(key));
      await tester.pump();
      state['accessibilityEnabled'] = true;
      pendingEnable!.complete(
        json({...backend, 'phase': 'success', 'hint': '无障碍服务已启用'}),
      );
      await tester.pumpAndSettle();
      expect(find.textContaining('系统已开启 · 服务未连接'), findsOneWidget);
      expect(find.text('无障碍服务已启用'), findsNothing);
      expect(find.text(connected), findsNothing);
      state['accessibilityConnected'] = true;
      await notify(tester);
      expect(find.text(connected), findsOneWidget);
    });
  }
}
