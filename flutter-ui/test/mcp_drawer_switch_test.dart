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
  final switchFinder = find.byKey(const ValueKey('drawer-mcp'));

  late bool running;
  late int stateReads;
  late List<bool> requestedStates;
  late List<Completer<String>> commandReplies;
  Completer<String>? nextStateReply;

  String stateReply(bool running, {int port = 8765}) => jsonEncode({
    'ok': true,
    'data': {'running': running, 'liveRunning': running, 'port': port},
  });

  setUp(() {
    running = false;
    stateReads = 0;
    requestedStates = <bool>[];
    commandReplies = <Completer<String>>[];
    nextStateReply = null;
    messenger.setMockDecodedMessageHandler<String>(LocalBridge.channel, (
      raw,
    ) async {
      final request = jsonDecode(raw!) as Map<String, dynamic>;
      switch (request['method']) {
        case 'mcpState':
          stateReads++;
          final reply = nextStateReply;
          nextStateReply = null;
          return reply == null ? stateReply(running) : await reply.future;
        case 'mcpSet':
          final args = request['args'] as Map<String, dynamic>;
          requestedStates.add(args['enabled'] as bool);
          final reply = Completer<String>();
          commandReplies.add(reply);
          return reply.future;
        case 'deviceState':
          return jsonEncode({
            'ok': true,
            'data': {
              'accessibilityEnabled': false,
              'overlayGranted': false,
              'storageGranted': false,
              'floatingWindowShowing': false,
            },
          });
        case 'computerPluginState':
          return jsonEncode({
            'ok': true,
            'data': {'debugServerListening': false},
          });
        default:
          return jsonEncode({'ok': true, 'data': <String, dynamic>{}});
      }
    });
  });

  tearDown(() {
    messenger.setMockDecodedMessageHandler<String>(LocalBridge.channel, null);
  });

  Future<void> mount(WidgetTester tester) async {
    addTearDown(() => tester.pumpWidget(const SizedBox.shrink()));
    await tester.pumpWidget(
      MaterialApp(
        home: Scaffold(
          body: ServiceDrawer(
            active: true,
            root: '',
            onTheme: (_) {},
            openWorkspace: () {},
            onTab: (_) {},
            openPage: (_) {},
          ),
        ),
      ),
    );
    await tester.pumpAndSettle();
    await tester.ensureVisible(switchFinder);
    await tester.pump();
  }

  Switch currentSwitch(WidgetTester tester) =>
      tester.widget<Switch>(switchFinder);

  Future<void> tapSwitch(
    WidgetTester tester, {
    bool warnIfMissed = true,
  }) async {
    await tester.tap(switchFinder, warnIfMissed: warnIfMissed);
    await tester.pump();
  }

  testWidgets('idle polling preserves drawer widgets but reports state changes', (
    tester,
  ) async {
    await mount(tester);
    final initial = currentSwitch(tester);
    final reads = stateReads;
    nextStateReply = Completer<String>()..complete(jsonEncode({
      'ok': true,
      'data': {
        'running': false,
        'liveRunning': false,
        'port': 8765,
        'heartbeatAt': 123,
      },
    }));
    await tester.pump(const Duration(seconds: 2));
    await tester.pump();
    expect(stateReads, greaterThan(reads));
    expect(currentSwitch(tester), same(initial));

    running = true;
    await tester.pump(const Duration(seconds: 2));
    await tester.pump();
    expect(currentSwitch(tester).value, isTrue);
  });

  testWidgets('shows the target before confirmation and can then stop', (
    tester,
  ) async {
    await mount(tester);
    expect(currentSwitch(tester).value, isFalse);

    await tapSwitch(tester);
    expect(requestedStates, [true]);
    expect(currentSwitch(tester).value, isTrue);
    expect(currentSwitch(tester).onChanged, isNull);
    expect(find.text('正在启动…'), findsOneWidget);

    await tapSwitch(tester, warnIfMissed: false);
    expect(requestedStates, [true]);
    running = true;
    commandReplies[0].complete(stateReply(true, port: 8766));
    await tester.pump();
    expect(currentSwitch(tester).value, isTrue);
    expect(currentSwitch(tester).onChanged, isNotNull);
    expect(find.textContaining('运行中 · 端口 8766'), findsOneWidget);

    await tapSwitch(tester);
    expect(requestedStates, [true, false]);
    expect(currentSwitch(tester).value, isFalse);
    expect(currentSwitch(tester).onChanged, isNull);
    expect(find.text('正在停止…'), findsOneWidget);

    running = false;
    commandReplies[1].complete(stateReply(false));
    await tester.pump();
    expect(currentSwitch(tester).value, isFalse);
    expect(currentSwitch(tester).onChanged, isNotNull);
    expect(find.textContaining('已停止'), findsOneWidget);
  });

  testWidgets(
    'failed start restores the confirmed state and exposes the error',
    (tester) async {
      await mount(tester);
      final readsBefore = stateReads;
      await tapSwitch(tester);
      expect(currentSwitch(tester).value, isTrue);

      const error = 'MCP 服务启动失败：端口已占用';
      commandReplies[0].complete(jsonEncode({'ok': false, 'error': error}));
      await tester.pump();
      expect(currentSwitch(tester).value, isFalse);
      expect(currentSwitch(tester).onChanged, isNotNull);
      expect(find.textContaining(error), findsOneWidget);
      expect(stateReads, readsBefore + 1);
    },
  );

  testWidgets('an older status reply cannot undo a confirmed transition', (
    tester,
  ) async {
    await mount(tester);
    final olderReply = Completer<String>();
    nextStateReply = olderReply;
    await tester.pump(const Duration(seconds: 2));
    expect(nextStateReply, isNull);

    await tapSwitch(tester);
    running = true;
    commandReplies[0].complete(stateReply(true));
    await tester.pump();
    expect(currentSwitch(tester).value, isTrue);
    expect(currentSwitch(tester).onChanged, isNotNull);

    olderReply.complete(stateReply(false));
    await tester.pump();
    expect(currentSwitch(tester).value, isTrue);
    expect(find.textContaining('运行中'), findsOneWidget);
  });
}
