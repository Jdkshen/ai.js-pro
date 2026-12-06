import 'dart:convert';

import 'package:flutter/material.dart';
import 'package:flutter/services.dart';
import 'package:flutter_test/flutter_test.dart';

import '../lib/bridge.dart';
import '../lib/main.dart';

const _logEvents = MethodChannel('autojs.local.logs');

void _mockLogBridge(Object? Function(String, Map<String, dynamic>) call) {
  final messenger =
      TestDefaultBinaryMessengerBinding.instance.defaultBinaryMessenger;
  messenger.setMockDecodedMessageHandler<String>(LocalBridge.channel, (
    message,
  ) async {
    final request = jsonDecode(message!) as Map<String, dynamic>;
    final data = call(
      request['method'] as String,
      request['args'] as Map<String, dynamic>,
    );
    return jsonEncode({'ok': true, 'data': data});
  });
  messenger.setMockMethodCallHandler(_logEvents, (_) async => null);
  addTearDown(() {
    messenger.setMockDecodedMessageHandler<String>(LocalBridge.channel, null);
    messenger.setMockMethodCallHandler(_logEvents, null);
  });
}

Future<void> _showLogs(WidgetTester tester, LogPage page) async {
  await tester.binding.setSurfaceSize(const Size(320, 640));
  addTearDown(() => tester.binding.setSurfaceSize(null));
  await tester.pumpWidget(MaterialApp(home: page));
  await tester.pumpAndSettle();
}

Finder _logLine(String text) => find.text(text, findRichText: true);

void main() {
  testWidgets('narrow log search can copy and share only matching lines', (
    tester,
  ) async {
    const matching = '12:00:00.001/I: probe.js: matching-needle';
    const original =
        '12:00:00.001/I: /storage/emulated/0/脚本/日志复测/probe.js: matching-needle';
    const unrelated = '12:00:00.002/W: different message';
    final shared = <Object?>[];
    final copied = <Object?>[];
    _mockLogBridge((method, arguments) {
      switch (method) {
        case 'logAppearance':
          return {};
        case 'liveLogs':
          return {
            'version': 2,
            'generation': 0,
            'content': arguments.containsKey('since')
                ? ''
                : '$original\n$unrelated',
          };
        case 'shareLogText':
          shared.add(arguments['text']);
          return true;
        default:
          throw StateError('Unexpected log bridge call: $method');
      }
    });
    final messenger =
        TestDefaultBinaryMessengerBinding.instance.defaultBinaryMessenger;
    messenger.setMockMethodCallHandler(SystemChannels.platform, (call) async {
      if (call.method == 'Clipboard.setData') {
        copied.add((call.arguments as Map)['text']);
      }
      return null;
    });
    addTearDown(() {
      messenger.setMockMethodCallHandler(SystemChannels.platform, null);
    });

    try {
      await _showLogs(tester, const LogPage());
      expect(_logLine(matching), findsOneWidget);
      expect(_logLine(unrelated), findsOneWidget);
      expect(
        tester.getTopLeft(_logLine(matching)).dy -
            tester.getTopLeft(find.byKey(const ValueKey('log-scroll'))).dy,
        lessThan(28),
      );

      await tester.tap(find.byTooltip('搜索日志'));
      await tester.pumpAndSettle();
      await tester.enterText(find.byType(TextField), 'matching-needle');
      await tester.pumpAndSettle();
      expect(_logLine(matching), findsOneWidget);
      expect(_logLine(unrelated), findsNothing);

      await tester.tap(find.byTooltip('复制显示日志'));
      await tester.pumpAndSettle();
      expect(copied, [original]);
      await tester.tap(find.byTooltip('分享显示日志'));
      await tester.pumpAndSettle();
      expect(shared, [original]);
      expect(find.byType(TextField), findsOneWidget);
      expect(_logLine(unrelated), findsNothing);

      await tester.enterText(find.byType(TextField), '日志复测');
      await tester.pumpAndSettle();
      expect(_logLine(original), findsOneWidget);
      await tester.tap(find.byTooltip('清除搜索内容'));
      await tester.pumpAndSettle();
      expect(_logLine(matching), findsOneWidget);
      expect(_logLine(unrelated), findsOneWidget);
      await tester.tap(find.byType(BackButton));
      await tester.pumpAndSettle();
      expect(find.byType(TextField), findsNothing);
      expect(find.text('运行日志'), findsOneWidget);
    } finally {
      await tester.pumpWidget(const SizedBox.shrink());
    }
  });

  testWidgets('clearing a task log keeps the host log and accepts new lines', (
    tester,
  ) async {
    const token = 'script:1';
    const oldLine = '12:00:00.001/I: old task log';
    const newLine = '12:00:01.001/E: new task log';
    final liveRequests = <Map<String, dynamic>>[];
    var clearCalls = 0;
    var hasNewLine = false;
    _mockLogBridge((method, arguments) {
      switch (method) {
        case 'logAppearance':
          return {};
        case 'liveLogs':
          liveRequests.add(arguments);
          final since = arguments['since'] as int? ?? 0;
          final content = switch (since) {
            0 => hasNewLine ? '$oldLine\n$newLine' : oldLine,
            1 => hasNewLine ? newLine : '',
            _ => '',
          };
          return {
            'version': hasNewLine ? 2 : 1,
            'generation': 0,
            'content': content,
          };
        case 'logs':
          return {'content': oldLine, 'name': 'test.js.log'};
        case 'clearLiveLogs':
          clearCalls++;
          return {'cleared': true, 'version': 1, 'generation': 1};
        default:
          throw StateError('Unexpected log bridge call: $method');
      }
    });

    try {
      await _showLogs(tester, const LogPage(token: token, name: 'test.js'));
      expect(_logLine(oldLine), findsOneWidget);

      await tester.tap(find.byTooltip('清空日志显示'));
      await tester.pumpAndSettle();
      expect(clearCalls, 0);
      expect(_logLine(oldLine), findsNothing);

      hasNewLine = true;
      await tester.pump(const Duration(seconds: 1));
      await tester.pumpAndSettle();
      expect(
        liveRequests.map((request) => request['token']),
        everyElement(token),
      );
      expect(liveRequests.map((request) => request['since']), contains(1));
      expect(_logLine(oldLine), findsNothing);
      expect(_logLine(newLine), findsOneWidget);
    } finally {
      await tester.pumpWidget(const SizedBox.shrink());
    }
  });
}
