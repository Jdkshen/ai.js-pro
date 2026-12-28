import 'dart:convert';

import 'package:flutter/material.dart';
import 'package:flutter_test/flutter_test.dart';

import '../lib/bridge.dart';
import '../lib/main.dart';

const _package = 'com.jdkshen.guesttest1795';
const _instance = 'i01234abc';
const _session = 'a61ba591';
const _stale = '实例或会话已变化';

void main() {
  TestWidgetsFlutterBinding.ensureInitialized();
  final messenger =
      TestDefaultBinaryMessengerBinding.instance.defaultBinaryMessenger;
  late List<Map> actions;
  late List<Map> frames;
  String ok(Object data) => jsonEncode({'ok': true, 'data': data});

  Future<void> start(
    WidgetTester tester, {
    String? reject,
    bool available = true,
    bool wrongSession = false,
  }) async {
    tester.view.physicalSize = const Size(390, 860);
    tester.view.devicePixelRatio = 1;
    addTearDown(tester.view.reset);
    actions = [];
    frames = [];
    messenger.setMockDecodedMessageHandler<String>(LocalBridge.channel, (
      message,
    ) async {
      final request = jsonDecode(message!);
      final args = request['args'] as Map;
      if (request['method'] == 'mcpState') return ok({'running': false});
      if (request['method'] == 'androidVmDocument') {
        expect(args['action'], 'install');
        expect(args['instanceId'], _instance);
        expect(args['sessionId'], _session);
        return ok({'installed': true, 'packageName': _package});
      }
      expect(request['method'], 'androidGuestVmControl');
      const identity = {'instanceId': _instance, 'sessionId': _session};
      switch (args['action']) {
        case 'status':
          return ok({
            ...identity,
            'state': 'RUNNING',
            'active': true,
            'bootCompleted': true,
            'imageInstalled': true,
            'runtimeInstalled': true,
            'screenAvailable': true,
            'preview': true,
            'surfacePreview': true,
            'width': 720,
            'height': 1280,
            if (available) 'guestAppsAvailable': true,
            if (available) 'phoneIntegration': true,
          });
        case 'screen':
          frames.add(args);
          return ok({
            'textureId': 1,
            'frameSeq': 23,
            'unchanged': args['sinceSeq'] == 23,
            'width': 720,
            'height': 1280,
          });
        case 'texture_release':
          return ok(true);
        case 'files':
          expect(args['instanceId'], _instance);
          expect(args['sessionId'], _session);
          return ok({
            'total': 12345,
            'entries': [
              {'name': 'report-${args['offset']}.txt', 'size': 234},
            ],
          });
        case 'guest_apps':
          actions.add(args);
          if (reject == args['op']) {
            return jsonEncode({'ok': false, 'error': _stale});
          }
          switch (args['op']) {
            case 'list':
              return ok({
                ...identity,
                'count': 1,
                'apps': [
                  {'packageName': _package, 'versionCode': 1},
                ],
              });
            case 'inspect':
              return ok({
                ...identity,
                'packageName': _package,
                'requested': [
                  'android.permission.CAMERA',
                  'android.permission.POST_NOTIFICATIONS',
                ],
                'runtime': [
                  {'name': 'android.permission.CAMERA', 'granted': false},
                  {
                    'name': 'android.permission.POST_NOTIFICATIONS',
                    'granted': true,
                  },
                ],
                'runtimeReported': true,
                'requestedCount': 2,
                'runtimeCount': 2,
                'grantedCount': 1,
              });
            case 'permissions':
            case 'details':
            case 'open':
              return ok({
                ...identity,
                'packageName': _package,
                'opened': true,
                if (wrongSession) 'sessionId': 'another-session',
                'page': args['op'] == 'open' ? 'app' : args['op'],
              });
          }
      }
      throw StateError('Unexpected control $args');
    });
    await tester.pumpWidget(const MaterialApp(home: AndroidGuestVmPage()));
    await tester.pumpAndSettle();
  }

  Future<void> press(WidgetTester tester, String label) async {
    final item = find.text(label);
    await tester.ensureVisible(item);
    await tester.pumpAndSettle();
    await tester.tap(item);
    await tester.pumpAndSettle();
  }

  Future<void> finish(WidgetTester tester) async {
    await tester.pumpWidget(const SizedBox());
    await tester.idle();
    for (final call in [...actions, ...frames]) {
      expect(call['instanceId'], _instance);
      expect(call['sessionId'], _session);
    }
    for (final call in actions.skip(1)) {
      if (call['op'] != 'list') expect(call['packageName'], _package);
    }
  }

  tearDown(
    () => messenger.setMockDecodedMessageHandler<String>(
      LocalBridge.channel,
      null,
    ),
  );

  testWidgets('文件互传窄屏大字号仍可翻页并看到新页的文件', (tester) async {
    await start(tester);
    await press(tester, '文件互传');
    tester.view.physicalSize = const Size(320, 360);
    tester.platformDispatcher.textScaleFactorTestValue = 1.8;
    addTearDown(tester.platformDispatcher.clearTextScaleFactorTestValue);
    await tester.pumpAndSettle();
    expect(find.text('report-0.txt'), findsOneWidget);
    final next = find.byTooltip('下一页');
    await tester.scrollUntilVisible(next, 100);
    await tester.pumpAndSettle();
    await tester.tap(next);
    await tester.pumpAndSettle();
    expect(find.text('report-80.txt'), findsOneWidget);
    expect(tester.takeException(), isNull);
    await finish(tester);
  });

  testWidgets(
    'guest permission page keeps the instance and opens the guest preview',
    (tester) async {
      await start(tester);
      for (final label in ['安装应用', '应用权限', '文件互传', '全屏', '小窗']) {
        expect(find.text(label), findsOneWidget);
      }
      await press(tester, '应用权限');
      expect(actions.map((a) => a['op']), ['list']);
      await press(tester, _package);
      expect(actions.map((a) => a['op']), ['list', 'inspect']);
      expect(find.text('已允许 1 / 2 项运行时权限'), findsOneWidget);
      expect(find.text('CAMERA'), findsOneWidget);
      expect(find.text('POST_NOTIFICATIONS'), findsOneWidget);
      expect(find.text('未允许'), findsOneWidget);
      expect(find.text('已允许'), findsOneWidget);
      expect(find.text('声明的权限（2）'), findsOneWidget);
      expect(find.text('打开应用'), findsOneWidget);
      expect(find.text('应用详情'), findsOneWidget);
      final before = frames.length;
      await press(tester, '管理权限');
      expect(actions.map((a) => a['op']), ['list', 'inspect', 'permissions']);
      expect(find.byTooltip('退出投屏'), findsOneWidget);
      expect(frames.length, greaterThan(before));
      expect(find.byType(Texture), findsOneWidget);
      await finish(tester);
    },
  );

  testWidgets(
    'guest app permission rejects stale session without opening a different guest',
    (tester) async {
      await start(tester, reject: 'permissions');
      await press(tester, '应用权限');
      await press(tester, _package);
      await press(tester, '管理权限');
      expect(actions.map((a) => a['op']), ['list', 'inspect', 'permissions']);
      expect(find.textContaining(_stale), findsWidgets);
      expect(find.byTooltip('退出投屏'), findsNothing);
      await finish(tester);
    },
  );

  testWidgets(
    'guest app list refuses a stale session before querying permissions',
    (tester) async {
      await start(tester, reject: 'list');
      await press(tester, '应用权限');
      expect(actions.map((a) => a['op']), ['list']);
      expect(find.textContaining(_stale), findsWidgets);
      expect(find.text(_package), findsNothing);
      expect(find.byTooltip('退出投屏'), findsNothing);
      await finish(tester);
    },
  );

  testWidgets(
    'installing a guest app opens the new package without granting any permissions',
    (tester) async {
      await start(tester);
      await press(tester, '安装应用');
      await press(tester, '选择 APK');
      expect(actions.map((a) => a['op']), ['list', 'inspect']);
      expect(find.text(_package), findsOneWidget);
      expect(find.text('管理权限'), findsOneWidget);
      expect(find.byTooltip('退出投屏'), findsNothing);
      await finish(tester);
    },
  );

  testWidgets(
    'rejects an otherwise successful reply for a different guest session',
    (tester) async {
      await start(tester, wrongSession: true);
      await press(tester, '应用权限');
      await press(tester, _package);
      await press(tester, '打开应用');
      expect(actions.map((a) => a['op']), ['list', 'inspect', 'open']);
      expect(find.textContaining('应用或会话已变化'), findsWidgets);
      expect(find.byTooltip('退出投屏'), findsNothing);
      await finish(tester);
    },
  );

  testWidgets('older guest status leaves the original app tools intact', (
    tester,
  ) async {
    await start(tester, available: false);
    expect(find.text('应用权限'), findsNothing);
    expect(find.text('安装应用'), findsOneWidget);
    expect(find.text('文件互传'), findsOneWidget);
    expect(actions, isEmpty);
    await finish(tester);
  });
}
