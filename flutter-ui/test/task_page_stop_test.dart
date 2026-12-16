import 'dart:async';
import 'dart:convert';

import 'package:flutter/material.dart';
import 'package:flutter_test/flutter_test.dart';

import '../lib/bridge.dart';
import '../lib/main.dart';

class _Host {
  List<String> tokens = ['script:1', 'script:2'];
  final stops = <Map<String, dynamic>>[];
  int polls = 0;
  String? stopError, readError;
  Completer<List<String>>? heldPoll;

  Future<String> handle(String? message) async {
    final call = jsonDecode(message!) as Map<String, dynamic>;
    if (call['method'] == 'tasks') {
      polls++;
      if (readError != null) {
        return jsonEncode({'ok': false, 'message': readError});
      }
      final snapshot = heldPoll;
      heldPoll = null;
      final visible = snapshot == null ? tokens : await snapshot.future;
      return jsonEncode({
        'ok': true,
        'data': {
          'running': [
            for (final token in visible)
              {
                'token': token,
                'name': 'studio-preview.js',
                'kind': 'script',
                'engine': 'QuickJS',
                'detail': '正在停止',
              },
          ],
          'scheduled': [],
        },
      });
    }
    stops.add(call);
    if (stopError != null)
      return jsonEncode({'ok': false, 'message': stopError});
    return jsonEncode({'ok': true, 'data': true});
  }
}

Future<_Host> _show(WidgetTester tester) async {
  final host = _Host();
  final messenger =
      TestDefaultBinaryMessengerBinding.instance.defaultBinaryMessenger;
  messenger.setMockDecodedMessageHandler<String>(
    LocalBridge.channel,
    host.handle,
  );
  addTearDown(
    () => messenger.setMockDecodedMessageHandler<String>(
      LocalBridge.channel,
      null,
    ),
  );
  await tester.pumpWidget(
    MaterialApp(home: TaskPage(active: true, openDevice: () {})),
  );
  await tester.pump();
  expect(host.polls, 1);
  return host;
}

Finder _stop(int i) => find.byKey(ValueKey('task-action-script:$i'));

Future<void> _fastPoll(WidgetTester tester) async {
  await tester.pump();
  for (var i = 0; i < 8; i++) {
    await tester.pump(const Duration(milliseconds: 250));
  }
  await tester.pump();
}

void main() {
  testWidgets(
    'Slow stop tracks just that instance and drops its notice after a later poll',
    (tester) async {
      final host = await _show(tester);
      await tester.tap(_stop(1));
      await _fastPoll(tester);
      expect(host.stops.single, {
        'method': 'stopTasks',
        'args': {
          'tokens': ['script:1'],
        },
      });
      expect(find.textContaining('等待 1 个脚本退出'), findsOneWidget);
      expect(find.text('studio-preview.js'), findsNWidgets(2));
      expect(find.textContaining('Bad state'), findsNothing);
      expect(find.text('所选脚本已结束'), findsNothing);
      expect(
        tester
            .widget<FloatingActionButton>(find.byType(FloatingActionButton))
            .onPressed,
        isNotNull,
      );
      host.tokens = ['script:2', 'script:3'];
      await tester.pump(const Duration(seconds: 2));
      await tester.pump();
      expect(find.textContaining('等待 1 个脚本退出'), findsNothing);
      expect(_stop(1), findsNothing);
      expect(_stop(3), findsOneWidget);
      expect(host.stops, hasLength(1));
      await tester.pumpWidget(const SizedBox());
    },
  );

  testWidgets(
    'Stop-all waits for the original tokens only and never stops a replacement',
    (tester) async {
      final host = await _show(tester);
      await tester.tap(find.byType(FloatingActionButton));
      await _fastPoll(tester);
      expect(host.stops.single, {'method': 'stopAllScripts', 'args': {}});
      expect(find.textContaining('等待 2 个脚本退出'), findsOneWidget);
      host.tokens = ['script:1', 'script:3'];
      await tester.tap(find.byTooltip('刷新任务'));
      await tester.pump();
      expect(find.textContaining('等待 1 个脚本退出'), findsOneWidget);
      host.tokens = ['script:3'];
      await tester.pump(const Duration(seconds: 2));
      await tester.pump();
      expect(find.textContaining('个脚本退出'), findsNothing);
      expect(find.text('已停止全部脚本'), findsNothing);
      expect(_stop(3), findsOneWidget);
      expect(host.stops, hasLength(1));
      await tester.pumpWidget(const SizedBox());
    },
  );

  testWidgets(
    'Stop-all cannot claim an empty host when a new script appeared',
    (tester) async {
      final host = await _show(tester);
      host.tokens = ['script:3'];
      await tester.tap(find.byType(FloatingActionButton));
      await tester.pump();
      await tester.pump(const Duration(milliseconds: 300));
      expect(find.text('已停止全部脚本'), findsNothing);
      expect(find.text('仍有其他脚本在运行'), findsOneWidget);
      expect(_stop(3), findsOneWidget);
      await tester.pumpWidget(const SizedBox());
    },
  );

  testWidgets(
    'Rejected stop remains a readable error and can be submitted again',
    (tester) async {
      final host = await _show(tester);
      host.stopError = '脚本进程连接断开';
      await tester.tap(_stop(1));
      await tester.pump();
      expect(find.text('脚本进程连接断开'), findsOneWidget);
      expect(find.textContaining('Bad state'), findsNothing);
      expect(find.textContaining('个脚本退出'), findsNothing);
      host.stopError = null;
      host.tokens = ['script:2'];
      await tester.tap(_stop(1));
      await tester.pump();
      await tester.pump(const Duration(milliseconds: 300));
      expect(host.stops, hasLength(2));
      expect(find.text('脚本进程连接断开'), findsNothing);
      expect(find.text('所选脚本已结束'), findsOneWidget);
      await tester.pumpWidget(const SizedBox());
    },
  );

  testWidgets(
    'A failed confirmation read can be retried without a second stop',
    (tester) async {
      final host = await _show(tester);
      host.readError = '读取任务失败';
      await tester.tap(_stop(1));
      await tester.pump();
      expect(find.text('读取任务失败'), findsOneWidget);
      expect(find.text('所选脚本已结束'), findsNothing);
      host.readError = null;
      await tester.tap(find.text('重试'));
      await tester.pump();
      expect(find.textContaining('等待 1 个脚本退出'), findsOneWidget);
      expect(host.stops, hasLength(1));
      host.tokens.clear();
      await tester.pump(const Duration(seconds: 2));
      await tester.pump();
      expect(find.textContaining('个脚本退出'), findsNothing);
      await tester.pumpWidget(const SizedBox());
    },
  );

  testWidgets(
    'A pre-stop poll returning empty is never counted as confirmation',
    (tester) async {
      final host = await _show(tester);
      final held = host.heldPoll = Completer<List<String>>();
      await tester.tap(find.byTooltip('刷新任务'));
      await tester.pump();
      expect(host.polls, 2);
      await tester.tap(_stop(1));
      await tester.pump();
      held.complete([]);
      await _fastPoll(tester);
      expect(find.text('所选脚本已结束'), findsNothing);
      expect(find.textContaining('等待 1 个脚本退出'), findsOneWidget);
      expect(host.stops, hasLength(1));
      await tester.pumpWidget(const SizedBox());
    },
  );
}
