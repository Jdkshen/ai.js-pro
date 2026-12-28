import 'dart:convert';

import 'package:flutter/material.dart';
import 'package:flutter_test/flutter_test.dart';

import '../lib/app_theme.dart';
import '../lib/bridge.dart';
import '../lib/glass.dart';
import '../lib/main.dart';

void main() {
  TestWidgetsFlutterBinding.ensureInitialized();
  final messenger =
      TestDefaultBinaryMessengerBinding.instance.defaultBinaryMessenger;
  const path = '/scripts/demo';
  final job = {
    'id': 'job1',
    'projectPath': path,
    'status': 'success',
    'stage': 'verify',
    'path': '/storage/emulated/0/demo.apk',
    'size': 5120,
    'sha256': 'a' * 64,
    'warnings': [],
  };
  late List<String> calls;
  String? submitted;
  late bool reject, sameRequest, sameApk;

  setUp(() async {
    GlassRefraction.preference = false;
    calls = [];
    submitted = null;
    reject = false;
    sameRequest = sameApk = true;
    messenger.setMockDecodedMessageHandler<String>(LocalBridge.channel, (
      text,
    ) async {
      final request = jsonDecode(text!);
      final method = request['method'] as String;
      final args = request['args'] as Map;
      calls.add(method);
      final frame = {
        if (request['requestId'] != null) ...{
          'requestId': request['requestId'],
          'bridgeProtocol': 2,
        },
      };
      String ok(Object? value) =>
          jsonEncode({...frame, 'ok': true, 'data': value});
      switch (method) {
        case 'appearance':
          return ok({
            'bridgeProtocol': 2,
            'bridgeSession': 'project',
            'bridgeMethods': [
              'projectBuild',
              'projectBuildStatus',
              'projectBuildInstall',
            ],
          });
        case 'projectLoad':
          return ok({
            'path': path,
            'revision': 'r1',
            'projectKind': 'android',
            'name': 'Demo',
            'nativeBuildKind': 'java',
          });
        case 'projectBuild':
          submitted = request['requestId'];
          if (reject) {
            return jsonEncode({
              ...frame,
              'ok': false,
              'errorCode': 'BRIDGE_BUSY',
              'retryable': true,
              'unknownOutcome': false,
              'message': '队列已满',
            });
          }
          return 'malformed reply';
        case 'projectBuildStatus':
          expect(args['path'], path);
          if (submitted == null) return ok(null);
          if (args.containsKey('id')) {
            expect(args['id'], 'job1');
            return ok({
              ...job,
              if (!sameApk) 'sha256': 'b' * 64,
              'installation': {
                'installationId': 'i1',
                'status': 'waiting_confirmation',
                'pending': true,
              },
            });
          }
          return ok({
            ...job,
            'buildRequestId': sameRequest ? submitted : 'previous.1',
          });
        case 'projectBuildInstall':
          expect(args, {'id': 'job1'});
          return 'malformed reply';
        case 'apkBreakdown':
          return ok({'buckets': []});
        default:
          throw StateError(method);
      }
    });
    await LocalBridge.call('appearance');
  });

  tearDown(() async {
    GlassRefraction.reset();
    messenger.setMockDecodedMessageHandler<String>(
      LocalBridge.channel,
      (_) async => '{"ok":true,"data":{}}',
    );
    await LocalBridge.call('appearance');
    messenger.setMockDecodedMessageHandler<String>(LocalBridge.channel, null);
  });

  Future<void> submit(WidgetTester tester) async {
    await tester.binding.setSurfaceSize(const Size(480, 1200));
    addTearDown(() => tester.binding.setSurfaceSize(null));
    await tester.pumpWidget(
      MaterialApp(
        theme: AppTheme.create(false),
        home: const ProjectPage(path: path),
      ),
    );
    await tester.pumpAndSettle();
    calls.clear();
    await tester.tap(find.text('编译 APK'));
    await tester.pumpAndSettle();
  }

  testWidgets(
    'queue rejection reports failure without claiming an unknown submission',
    (tester) async {
      reject = true;
      await submit(tester);
      expect(calls, ['projectBuild']);
      expect(find.textContaining('启动编译失败'), findsOneWidget);
      expect(find.textContaining('提交未确认'), findsNothing);
      await tester.pumpWidget(const SizedBox());
    },
  );

  testWidgets(
    'a prior job from the same project never confirms the lost build response',
    (tester) async {
      sameRequest = false;
      await submit(tester);
      expect(calls, ['projectBuild', 'projectBuildStatus']);
      expect(find.textContaining('编译提交未确认'), findsOneWidget);
      expect(find.textContaining('启动编译失败'), findsNothing);
      expect(find.text('APK 已生成'), findsNothing);
      await tester.pumpWidget(const SizedBox());
    },
  );

  for (final matches in [false, true]) {
    testWidgets(
      'recover the exact build then query only the same APK after installation reply loss, matches=$matches',
      (tester) async {
        sameApk = matches;
        await submit(tester);
        expect(calls.take(2), ['projectBuild', 'projectBuildStatus']);
        expect(calls.where((m) => m == 'projectBuild'), hasLength(1));
        expect(find.text('APK 已生成'), findsOneWidget);
        calls.clear();
        final install = find.text('安装 APK');
        await tester.ensureVisible(install);
        await tester.tap(install);
        await tester.pumpAndSettle();
        expect(calls.where((m) => m.startsWith('projectBuild')), [
          'projectBuildInstall',
          'projectBuildStatus',
        ]);
        expect(find.textContaining('本次安装结果未确认'), findsOneWidget);
        expect(
          find.textContaining('安装 ID i1'),
          matches ? findsOneWidget : findsNothing,
        );
        await tester.pumpWidget(const SizedBox());
      },
    );
  }
}
