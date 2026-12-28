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

Future<void> _showLogs(
  WidgetTester tester,
  LogPage page, {
  Size size = const Size(320, 640),
  Brightness brightness = Brightness.light,
}) async {
  tester.view.devicePixelRatio = 1;
  tester.view.physicalSize = size;
  addTearDown(tester.view.resetPhysicalSize);
  addTearDown(tester.view.resetDevicePixelRatio);
  await tester.pumpWidget(
    MaterialApp(
      theme: ThemeData(brightness: brightness),
      home: page,
    ),
  );
  await tester.pumpAndSettle();
}

Finder _logLine(String text) => find.text(text, findRichText: true);

Future<void> _chooseLogAction(WidgetTester tester, String label) async {
  await tester.tap(find.byTooltip('更多日志操作'));
  await tester.pumpAndSettle();
  await tester.tap(find.text(label));
  await tester.pumpAndSettle();
}

List<Object?> _captureClipboard({bool fail = false}) {
  final copied = <Object?>[];
  final messenger =
      TestDefaultBinaryMessengerBinding.instance.defaultBinaryMessenger;
  messenger.setMockMethodCallHandler(SystemChannels.platform, (call) async {
    if (call.method == 'Clipboard.setData') {
      if (fail) throw PlatformException(code: 'clipboard-error');
      copied.add((call.arguments as Map)['text']);
    }
    return null;
  });
  addTearDown(() {
    messenger.setMockMethodCallHandler(SystemChannels.platform, null);
  });
  return copied;
}

void main() {
  testWidgets('appended stack joins the last line and reset drops old entries', (
    tester,
  ) async {
    const first = '12:00:00.001/E: error';
    const second = '12:00:00.002/I: done';
    var phase = 0;
    _mockLogBridge((method, args) {
      if (method == 'logAppearance') return {};
      if (method != 'liveLogs') throw StateError(method);
      const chunks = [first, 'line 1\nline 2\n$second', second];
      return {
        'version': phase + 1,
        'generation': phase == 2 ? 1 : 0,
        'content': args['since'] == phase + 1 ? '' : chunks[phase],
      };
    });
    try {
      await _showLogs(tester, const LogPage());
      expect(_logLine(first), findsOneWidget);
      phase = 1;
      await tester.pump(const Duration(seconds: 1));
      await tester.pumpAndSettle();
      expect(_logLine('$first\nline 1\nline 2'), findsOneWidget);
      expect(_logLine(second), findsOneWidget);
      phase = 2;
      await tester.pump(const Duration(seconds: 1));
      await tester.pumpAndSettle();
      expect(_logLine('$first\nline 1\nline 2'), findsNothing);
      expect(_logLine(second), findsOneWidget);
    } finally {
      await tester.pumpWidget(const SizedBox.shrink());
    }
  });

  testWidgets('narrow log search can copy and share only matching lines', (
    tester,
  ) async {
    const matching = '12:00:00.001/I: probe.js: matching-needle';
    const original =
        '12:00:00.001/I: /storage/emulated/0/脚本/日志复测/probe.js: matching-needle';
    const unrelated = '12:00:00.002/W: different message';
    final shared = <Object?>[];
    final copied = _captureClipboard();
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
    try {
      await _showLogs(tester, const LogPage());
      expect(find.text('日志'), findsOneWidget);
      expect(find.text('实时'), findsNothing);
      expect(find.text('历史'), findsNothing);
      expect(find.text('Verbose'), findsOneWidget);
      expect(find.byType(SegmentedButton<bool>), findsNothing);
      expect(
        tester.getTopLeft(find.byKey(const ValueKey('log-scroll'))).dy,
        tester.getBottomLeft(find.byType(AppBar)).dy,
      );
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

      await _chooseLogAction(tester, '复制显示日志');
      expect(copied, [original]);
      await _chooseLogAction(tester, '分享显示日志');
      expect(shared, [original]);
      await tester.tap(find.byTooltip('复制全部日志'));
      await tester.pumpAndSettle();
      expect(copied, [original, '$original\n$unrelated']);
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
      expect(find.text('日志'), findsOneWidget);
    } finally {
      await tester.pumpWidget(const SizedBox.shrink());
    }
  });

  testWidgets('one tap copies all rows including offscreen multiline logs', (
    tester,
  ) async {
    final copied = _captureClipboard();
    final lines = [
      '12:00:00.001/I: /storage/emulated/0/脚本/原路径/test.js: started',
      for (var i = 1; i <= 100; i++) '12:00:01.001/D: debug $i',
      '12:00:02.001/E: error\n    at test.js:42\n\n    next line  ',
    ];
    final text = lines.join('\n');
    _mockLogBridge((method, arguments) {
      if (method == 'logAppearance') return {};
      if (method == 'liveLogs') {
        expect(arguments['token'], 't42');
        return {
          'generation': 0,
          'version': lines.length,
          'content': arguments.containsKey('since') ? '' : text,
        };
      }
      throw StateError('Unexpected log bridge call: $method');
    });
    try {
      await _showLogs(
        tester,
        const LogPage(token: 't42', name: 'test.js'),
        size: const Size(393, 720),
        brightness: Brightness.dark,
      );
      expect(find.byType(SelectableText).evaluate().length, lessThan(100));
      await tester.tap(find.byTooltip('复制全部日志'));
      await tester.pumpAndSettle();
      expect(copied, [text]);
      expect(find.text('已复制全部 102 条日志'), findsOneWidget);
    } finally {
      await tester.pumpWidget(const SizedBox.shrink());
    }
  });

  testWidgets('copy all reports clipboard failure without a false success', (
    tester,
  ) async {
    final copied = _captureClipboard(fail: true);
    _mockLogBridge((method, arguments) {
      if (method == 'logAppearance') return {};
      if (method == 'liveLogs') {
        return {
          'version': 1,
          'content': arguments.containsKey('since') ? '' : 'warning',
        };
      }
      throw StateError('Unexpected log bridge call: $method');
    });
    try {
      await _showLogs(tester, const LogPage());
      await tester.tap(find.byTooltip('复制全部日志'));
      await tester.pumpAndSettle();
      expect(copied, isEmpty);
      expect(find.textContaining('复制日志失败'), findsOneWidget);
      expect(find.textContaining('已复制'), findsNothing);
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
      await _showLogs(
        tester,
        const LogPage(token: token, name: 'test.js'),
        size: const Size(393, 720),
      );
      expect(find.text('test'), findsOneWidget);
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

  testWidgets('compact window keeps copy all reachable from the log menu', (
    tester,
  ) async {
    const line = '12:00:00.001/I: narrow';
    final copied = _captureClipboard();
    _mockLogBridge((method, arguments) {
      if (method == 'logAppearance') return {};
      return {
        'version': 1,
        'generation': 0,
        'content': arguments.containsKey('since') ? '' : line,
      };
    });
    try {
      await _showLogs(tester, const LogPage(), size: const Size(248, 540));
      expect(tester.takeException(), isNull);
      await _chooseLogAction(tester, '复制全部日志');
      expect(copied, [line]);
      expect(tester.takeException(), isNull);
    } finally {
      await tester.pumpWidget(const SizedBox.shrink());
    }
  });

  testWidgets('filtered-out lines do not trigger a new-log badge', (tester) async {
    var version = 1;
    final initial = List.generate(60, (i) => '12:00:00.001/W: row $i').join('\n');
    _mockLogBridge((method, args) {
      if (method == 'logAppearance') return {};
      return {
        'version': version,
        'generation': 0,
        'content': args['since'] == version
            ? ''
            : switch (version) {
                1 => initial,
                2 => '12:00:00.002/D: hidden',
                _ => '12:00:00.003/E: visible',
              },
      };
    });
    try {
      await _showLogs(tester, const LogPage());
      await tester.tap(find.text('Verbose'));
      await tester.pumpAndSettle();
      await tester.tap(find.widgetWithText(CheckedPopupMenuItem<String>, 'Warn'));
      await tester.pumpAndSettle();
      final list = tester.widget<CustomScrollView>(
        find.byKey(const ValueKey('log-scroll')),
      );
      list.controller!.jumpTo(150);
      await tester.pumpAndSettle();
      expect(find.text('回到最新'), findsOneWidget);
      version++;
      await tester.pump(const Duration(seconds: 1));
      await tester.pumpAndSettle();
      expect(find.text('有新日志'), findsNothing);
      version++;
      await tester.pump(const Duration(seconds: 1));
      await tester.pumpAndSettle();
      expect(find.text('有新日志'), findsOneWidget);
    } finally {
      await tester.pumpWidget(const SizedBox.shrink());
    }
  });

  testWidgets('single toolbar filters on a narrow dark screen', (tester) async {
    final copied = _captureClipboard();
    const debug = '12:00:00.001/D: hello';
    const warning = '12:00:00.002/W: warning';
    const error = '12:00:00.003/E: error';
    _mockLogBridge((method, arguments) {
      if (method == 'logAppearance') return {};
      if (method == 'liveLogs') {
        return {
          'generation': 0,
          'version': 3,
          'content': arguments.containsKey('since')
              ? ''
              : '$debug\n$warning\n$error',
        };
      }
      throw StateError('Unexpected log bridge call: $method');
    });
    try {
      await _showLogs(
        tester,
        const LogPage(),
        size: const Size(288, 520),
        brightness: Brightness.dark,
      );
      await tester.tap(find.text('Verbose'));
      await tester.pumpAndSettle();
      await tester.tap(
        find.widgetWithText(CheckedPopupMenuItem<String>, 'Warn'),
      );
      await tester.pumpAndSettle();
      expect(_logLine(debug), findsNothing);
      expect(_logLine(warning), findsOneWidget);
      expect(_logLine(error), findsOneWidget);
      expect(find.text('Warn'), findsOneWidget);
      await tester.longPress(_logLine(warning));
      await tester.pumpAndSettle();
      await tester.tap(find.text('复制全部日志'));
      await tester.pumpAndSettle();
      expect(copied, ['$debug\n$warning\n$error']);
      expect(_logLine(debug), findsNothing);
      await tester.tap(find.byTooltip('更多日志操作'));
      await tester.pumpAndSettle();
      expect(find.text('清空日志显示'), findsOneWidget);
    } finally {
      await tester.pumpWidget(const SizedBox.shrink());
    }
  });

  testWidgets('file fallback yields to new output and stays cleared', (
    tester,
  ) async {
    const oldLine = '12:00:00.001/I: last run';
    const newLine = '12:00:00.002/I: new run';
    var version = 0;
    var generation = 0;
    var fileReads = 0;
    _mockLogBridge((method, arguments) {
      switch (method) {
        case 'logAppearance':
          return {};
        case 'liveLogs':
          return {
            'generation': generation,
            'version': version,
            'content': version > (arguments['since'] as int? ?? 0)
                ? newLine
                : '',
          };
        case 'logs':
          fileReads++;
          return {'content': oldLine, 'name': 'test.js.log'};
        case 'clearLiveLogs':
          return {
            'cleared': true,
            'version': version,
            'generation': ++generation,
          };
        default:
          throw StateError('Unexpected log bridge call: $method');
      }
    });
    try {
      await _showLogs(tester, const LogPage());
      expect(_logLine(oldLine), findsOneWidget);
      final reads = fileReads;
      version++;
      await tester.pump(const Duration(seconds: 1));
      await tester.pumpAndSettle();
      expect(_logLine(oldLine), findsNothing);
      expect(_logLine(newLine), findsOneWidget);
      await _chooseLogAction(tester, '清空日志显示');
      await tester.pump(const Duration(seconds: 1));
      await tester.pumpAndSettle();
      expect(generation, 1);
      expect(fileReads, reads);
      expect(find.text('暂无日志'), findsOneWidget);
      expect(_logLine(newLine), findsNothing);
      final copy = tester.widget<ActionIcon>(
        find.ancestor(
          of: find.byTooltip('复制全部日志'),
          matching: find.byType(ActionIcon),
        ),
      );
      expect(copy.onPressed, isNull);
    } finally {
      await tester.pumpWidget(const SizedBox.shrink());
    }
  });

  testWidgets(
    'silent polling preserves rows and a failed refresh keeps output',
    (tester) async {
      const line = '12:00:00.001/I: keep this';
      var badResponse = false;
      var requests = 0;
      _mockLogBridge((method, arguments) {
        if (method == 'logAppearance') return {};
        if (method == 'liveLogs') {
          requests++;
          if (badResponse) return {};
          return {
            'generation': 0,
            'version': 1,
            'content': arguments.containsKey('since') ? '' : line,
          };
        }
        throw StateError('Unexpected log bridge call: $method');
      });
      try {
        await _showLogs(tester, const LogPage());
        final initial = tester.widget<SelectableText>(
          find.byType(SelectableText),
        );
        final before = requests;
        await tester.pump(const Duration(seconds: 1));
        await tester.pumpAndSettle();
        expect(requests, greaterThan(before));
        expect(
          tester.widget<SelectableText>(find.byType(SelectableText)),
          same(initial),
        );
        badResponse = true;
        await _chooseLogAction(tester, '刷新日志');
        expect(_logLine(line), findsOneWidget);
        expect(find.text('重试'), findsOneWidget);
        badResponse = false;
        await tester.tap(find.text('重试'));
        await tester.pumpAndSettle();
        expect(_logLine(line), findsOneWidget);
        expect(find.text('重试'), findsNothing);
      } finally {
        await tester.pumpWidget(const SizedBox.shrink());
      }
    },
  );

  testWidgets('task fallback rejects the file for a different task', (
    tester,
  ) async {
    const line = '12:00:00.001/I: another task';
    const token = 'script:42';
    _mockLogBridge((method, arguments) {
      if (method == 'logAppearance') return {};
      expect(arguments['token'], token);
      if (method == 'liveLogs') {
        return {'version': 0, 'generation': 0, 'content': ''};
      }
      if (method == 'logs')
        return {'content': line, 'name': 'unrelated.js.log'};
      throw StateError('Unexpected log bridge call: $method');
    });
    try {
      await _showLogs(tester, const LogPage(token: token, name: 'my-task.js'));
      expect(_logLine(line), findsNothing);
      expect(find.text('该任务暂无日志'), findsOneWidget);
    } finally {
      await tester.pumpWidget(const SizedBox.shrink());
    }
  });
}
