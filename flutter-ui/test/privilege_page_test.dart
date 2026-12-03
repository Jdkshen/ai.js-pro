import 'dart:convert';

import 'package:flutter/material.dart';
import 'package:flutter_test/flutter_test.dart';

import '../lib/bridge.dart';
import '../lib/main.dart';

/// Exercise the real pairing page against the native bridge's asynchronous contract.
/// No Settings window, notification, pairing secret store, or phone is accessed.
void main() {
  TestWidgetsFlutterBinding.ensureInitialized();

  late Map<String, dynamic> state;
  late List<Map<String, dynamic>> calls;
  late List<String> unexpectedCalls;
  late int operationSequence;
  late bool assistantReadyOnStart;
  String? assistantStartError;

  Map<String, dynamic> assistant({
    bool notifications = true,
    bool channel = true,
    bool active = false,
  }) => {
    'notificationsAllowed': notifications,
    'channelAllowed': channel,
    'supported': true,
    'active': active,
    'notificationReady': active,
    'phase': active ? 'searching' : 'idle',
    'message': '',
    'error': '',
    'connectPort': 0,
  };

  List<Map<String, dynamic>> requests(String method, [String? action]) => calls
      .where(
        (call) =>
            call['method'] == method &&
            (action == null || (call['args'] as Map?)?['action'] == action),
      )
      .toList();

  Future<void> pumpUi(WidgetTester tester) async {
    await tester.pump();
    await tester.pump(const Duration(milliseconds: 350));
    await tester.pump();
  }

  Future<void> mount(
    WidgetTester tester, {
    Size size = const Size(360, 640),
    double bottomInset = 0,
    double textScale = 1,
  }) async {
    await tester.binding.setSurfaceSize(size);
    addTearDown(() async {
      await tester.pumpWidget(const SizedBox());
      await tester.pump();
      await tester.binding.setSurfaceSize(null);
    });
    await tester.pumpWidget(
      MaterialApp(
        theme: ThemeData.dark(useMaterial3: true),
        builder: (context, child) => MediaQuery(
          data: MediaQuery.of(context).copyWith(
            size: size,
            viewInsets: EdgeInsets.only(bottom: bottomInset),
            textScaler: TextScaler.linear(textScale),
          ),
          child: child!,
        ),
        home: const PrivilegePage(),
      ),
    );
    await pumpUi(tester);
  }

  Future<void> openManual(WidgetTester tester, {bool connect = false}) async {
    final button = find.byKey(
      ValueKey(connect ? 'privilege-manual-connect' : 'privilege-manual-pair'),
    );
    if (button.evaluate().isEmpty) {
      await tester.scrollUntilVisible(
        button,
        120,
        scrollable: find
            .descendant(
              of: find.byType(ListView),
              matching: find.byType(Scrollable),
            )
            .first,
      );
    }
    await tester.ensureVisible(button);
    await tester.tap(button);
    await pumpUi(tester);
    expect(find.byType(AlertDialog), findsOneWidget);
  }

  Finder field(String key) => find.descendant(
    of: find.byType(AlertDialog),
    matching: find.byKey(ValueKey(key)),
  );

  Future<void> fillPair(
    WidgetTester tester, {
    String port = '37123',
    String code = '123456',
  }) async {
    await tester.enterText(field('privilege-pair-port'), port);
    await tester.enterText(field('privilege-pair-code'), code);
    await tester.pump();
  }

  Future<void> submit(WidgetTester tester, {bool connect = false}) async {
    final button = find.byKey(
      ValueKey(connect ? 'privilege-connect-submit' : 'privilege-pair-submit'),
    );
    await tester.ensureVisible(button);
    await tester.tap(button);
    await pumpUi(tester);
  }

  Future<void> poll(WidgetTester tester) async {
    await tester.pump(const Duration(seconds: 2));
    await pumpUi(tester);
  }

  Future<void> advanceSeconds(WidgetTester tester, int seconds) async {
    for (var elapsed = 0; elapsed < seconds; elapsed += 2) {
      await tester.pump(const Duration(seconds: 2));
      await tester.pump();
    }
  }

  void backgroundApp(WidgetTester tester) {
    final binding = tester.binding;
    if (binding.lifecycleState != AppLifecycleState.paused &&
        binding.lifecycleState != AppLifecycleState.hidden &&
        binding.lifecycleState != AppLifecycleState.inactive)
      binding.handleAppLifecycleStateChanged(AppLifecycleState.inactive);
    if (binding.lifecycleState == AppLifecycleState.inactive)
      binding.handleAppLifecycleStateChanged(AppLifecycleState.hidden);
    if (binding.lifecycleState == AppLifecycleState.hidden)
      binding.handleAppLifecycleStateChanged(AppLifecycleState.paused);
  }

  void foregroundApp(WidgetTester tester) {
    final binding = tester.binding;
    if (binding.lifecycleState == AppLifecycleState.paused)
      binding.handleAppLifecycleStateChanged(AppLifecycleState.hidden);
    if (binding.lifecycleState == AppLifecycleState.hidden)
      binding.handleAppLifecycleStateChanged(AppLifecycleState.inactive);
    if (binding.lifecycleState != AppLifecycleState.resumed)
      binding.handleAppLifecycleStateChanged(AppLifecycleState.resumed);
  }

  setUp(() {
    state = {
      'provider': 'internal-adb',
      'selected': true,
      'available': false,
      'active': false,
      'backendUid': null,
      'componentInstalled': true,
      'componentVersion': '1.0.1',
      'wirelessSupported': true,
      'paired': false,
      'busy': false,
      'stopping': false,
      'operation': 'idle',
      'operationId': '',
      'operationOutcome': 'idle',
      'operationError': '',
      'operationResult': '',
      'lastError': '',
      'host': '127.0.0.1',
      'port': 0,
      'deviceIp': '',
      'executionHost': '127.0.0.1',
      'localAddresses': <String>[],
      'pairPort': 0,
      'connectPort': 0,
      'discovery': {
        'active': false,
        'status': 'idle',
        'message': '',
        'error': '',
      },
      'services': <dynamic>[],
      'pairingAssistant': assistant(),
    };
    calls = [];
    unexpectedCalls = [];
    operationSequence = 0;
    assistantReadyOnStart = true;
    assistantStartError = null;
    TestDefaultBinaryMessengerBinding.instance.defaultBinaryMessenger
        .setMockDecodedMessageHandler<String>(LocalBridge.channel, (
          message,
        ) async {
          final request = Map<String, dynamic>.from(jsonDecode(message!));
          calls.add(request);
          final method = request['method'];
          final args = Map<String, dynamic>.from(
            request['args'] as Map? ?? const {},
          );
          dynamic data;
          if (method == 'privilegeControl') {
            final action = args['action']?.toString() ?? 'state';
            if (action == 'state' || action == 'discover') {
              data = state;
            } else if (action == 'pair' || action == 'activate') {
              final id =
                  '00000000-0000-4000-8000-${(++operationSequence).toString().padLeft(12, '0')}';
              state = {
                ...state,
                'busy': true,
                'operation': action,
                'operationId': id,
                'operationOutcome': 'running',
                'operationError': '',
                'operationResult': '',
              };
              data = {...state, 'acceptedOperationId': id};
            } else {
              unexpectedCalls.add('$method/$action');
            }
          } else if (method == 'privilegePairingControl') {
            if (args['action'] == 'start') {
              if (assistantStartError != null) {
                return jsonEncode({
                  'ok': false,
                  'message': assistantStartError,
                });
              }
              final value =
                  Map<String, dynamic>.from(state['pairingAssistant'] as Map)
                    ..['active'] = true
                    ..['notificationReady'] = assistantReadyOnStart
                    ..['phase'] = assistantReadyOnStart
                        ? 'waiting_input'
                        : 'starting';
              state = {...state, 'pairingAssistant': value};
              // This bridge returns the assistant itself, not the outer privilege state.
              data = value;
            } else if (args['action'] == 'state') {
              data = state['pairingAssistant'];
            } else {
              unexpectedCalls.add('$method/${args['action']}');
            }
          } else if (method == 'wirelessDebugSettings' ||
              method == 'privilegeNotificationSettings') {
            data = true;
          } else {
            unexpectedCalls.add(method.toString());
          }
          return jsonEncode({'ok': true, 'data': data});
        });
  });

  tearDown(() {
    TestDefaultBinaryMessengerBinding.instance.defaultBinaryMessenger
        .setMockDecodedMessageHandler<String>(LocalBridge.channel, null);
    expect(
      unexpectedCalls,
      isEmpty,
      reason: 'The page must use the actual native bridge contract',
    );
  });

  testWidgets(
    'notification pairing is a clickable first-screen action and starts before Settings',
    (tester) async {
      await mount(tester);
      final button = find.byKey(const ValueKey('privilege-notification-start'));
      expect(
        button.hitTestable(),
        findsOneWidget,
        reason: 'A new user must not need to scroll past status/download cards',
      );
      expect(tester.widget<FilledButton>(button).onPressed, isNotNull);
      expect(find.text('通知栏配对并启动'), findsOneWidget);
      await tester.tap(button);
      await pumpUi(tester);
      expect(requests('privilegePairingControl', 'start'), hasLength(1));
      expect(requests('wirelessDebugSettings'), hasLength(1));
      final started = calls.indexWhere(
        (call) => call['method'] == 'privilegePairingControl',
      );
      final opened = calls.indexWhere(
        (call) => call['method'] == 'wirelessDebugSettings',
      );
      expect(opened, greaterThan(started));
      expect(
        requests('privilegeControl', 'pair'),
        isEmpty,
        reason: 'The app must not fabricate or forward a pairing code',
      );
    },
  );

  testWidgets(
    'visible page renews discovery past cache expiry but pauses in background and under another route',
    (tester) async {
      await mount(tester);
      addTearDown(() => foregroundApp(tester));
      await advanceSeconds(tester, 34);
      final afterVisible = requests('privilegeControl', 'discover').length;
      expect(
        afterVisible,
        inInclusiveRange(4, 5),
        reason: 'Keep a 20-second lease alive about every 10 seconds, not every status poll',
      );
      backgroundApp(tester);
      await advanceSeconds(tester, 30);
      expect(requests('privilegeControl', 'discover'), hasLength(afterVisible));
      foregroundApp(tester);
      await pumpUi(tester);
      expect(
        requests('privilegeControl', 'discover').length,
        greaterThan(afterVisible),
      );
      final navigator = Navigator.of(
        tester.element(find.byType(PrivilegePage)),
      );
      navigator.push<void>(
        MaterialPageRoute<void>(
          builder: (_) => const Scaffold(body: Text('Covered page')),
        ),
      );
      await pumpUi(tester);
      final covered = requests('privilegeControl', 'discover').length;
      await advanceSeconds(tester, 30);
      expect(requests('privilegeControl', 'discover'), hasLength(covered));
      navigator.pop();
      await pumpUi(tester);
    },
  );

  testWidgets(
    'visible manual dialog renews gently without replacing typed input and stops renewing while busy or complete',
    (tester) async {
      state = {
        ...state,
        'deviceIp': '192.168.10.5',
        'pairPort': 46521,
        'connectPort': 41537,
      };
      await mount(tester);
      addTearDown(() => foregroundApp(tester));
      await openManual(tester);
      await fillPair(tester, port: '50001');
      final initial = requests('privilegeControl', 'discover').length;
      await advanceSeconds(tester, 34);
      final visible = requests('privilegeControl', 'discover').length;
      expect(visible - initial, inInclusiveRange(3, 4));
      expect(
        tester
            .widget<TextFormField>(field('privilege-pair-port'))
            .controller!
            .text,
        '50001',
      );
      backgroundApp(tester);
      await advanceSeconds(tester, 26);
      expect(requests('privilegeControl', 'discover'), hasLength(visible));
      foregroundApp(tester);
      await pumpUi(tester);
      expect(
        requests('privilegeControl', 'discover').length,
        greaterThan(visible),
      );
      await submit(tester);
      final busyCount = requests('privilegeControl', 'discover').length;
      await advanceSeconds(tester, 26);
      expect(requests('privilegeControl', 'discover'), hasLength(busyCount));
      expect(requests('privilegeControl', 'pair'), hasLength(1));
      state = {
        ...state,
        'busy': false,
        'operation': 'idle',
        'operationOutcome': 'succeeded',
        'paired': true,
        'available': true,
        'backendUid': 2000,
        'operationResult': '配对成功，服务已运行',
      };
      await poll(tester);
      expect(find.byType(AlertDialog), findsNothing);
      final completeCount = requests('privilegeControl', 'discover').length;
      await advanceSeconds(tester, 26);
      expect(
        requests('privilegeControl', 'discover'),
        hasLength(completeCount),
      );
    },
  );

  testWidgets(
    'current discovery displays the real IP and fills the correct port for each dialog',
    (tester) async {
      state = {
        ...state,
        'deviceIp': '192.168.10.4',
        'localAddresses': ['192.168.10.4'],
        'pairPort': 37123,
        'connectPort': 37234,
        'host': '127.0.0.1',
        'port': 39999,
      };
      await mount(tester, size: const Size(500, 1000));
      expect(requests('privilegeControl', 'discover'), hasLength(1));
      expect(find.text('本机网络 IP：192.168.10.4'), findsOneWidget);
      expect(find.text('已自动发现配对端口 37123'), findsOneWidget);
      expect(find.text('已自动发现连接端口 37234'), findsOneWidget);
      await openManual(tester);
      expect(
        tester
            .widget<TextFormField>(field('privilege-pair-port'))
            .controller!
            .text,
        '37123',
      );
      expect(find.text('本机地址：192.168.10.4'), findsOneWidget);
      await tester.tap(find.byKey(const ValueKey('privilege-dialog-cancel')));
      await pumpUi(tester);
      await openManual(tester, connect: true);
      expect(
        tester
            .widget<TextFormField>(field('privilege-connect-port'))
            .controller!
            .text,
        '37234',
      );
      expect(
        requests('privilegeControl', 'discover').length,
        greaterThanOrEqualTo(3),
      );
    },
  );

  testWidgets(
    'later discovery updates untouched pair IP and port without filling the pairing code',
    (tester) async {
      await mount(tester);
      await openManual(tester);
      expect(
        tester
            .widget<TextFormField>(field('privilege-pair-port'))
            .controller!
            .text,
        isEmpty,
      );
      state = {
        ...state,
        'deviceIp': '192.168.10.4',
        'pairPort': 37123,
        'connectPort': 37234,
      };
      await poll(tester);
      expect(
        tester
            .widget<TextFormField>(field('privilege-pair-port'))
            .controller!
            .text,
        '37123',
      );
      expect(find.text('本机地址：192.168.10.4'), findsOneWidget);
      expect(
        tester
            .widget<TextFormField>(field('privilege-pair-code'))
            .controller!
            .text,
        isEmpty,
      );
      state = {...state, 'deviceIp': '192.168.10.5', 'pairPort': 37333};
      await poll(tester);
      expect(
        tester
            .widget<TextFormField>(field('privilege-pair-port'))
            .controller!
            .text,
        '37333',
      );
      expect(find.text('本机地址：192.168.10.5'), findsOneWidget);
    },
  );

  testWidgets(
    'refresh preserves manual host and port until the user chooses the automatic result',
    (tester) async {
      state = {...state, 'deviceIp': '192.168.10.4', 'pairPort': 37123};
      await mount(tester);
      await openManual(tester);
      await tester.enterText(field('privilege-pair-port'), '40001');
      await tester.ensureVisible(
        find.byKey(const ValueKey('privilege-toggle-host')),
      );
      await tester.tap(find.byKey(const ValueKey('privilege-toggle-host')));
      await pumpUi(tester);
      await tester.enterText(field('privilege-host'), '127.0.0.1');
      await tester.enterText(field('privilege-pair-code'), '845321');
      state = {...state, 'deviceIp': '192.168.10.5', 'pairPort': 37333};
      final refresh = find.byKey(
        const ValueKey('privilege-dialog-refresh-discovery'),
      );
      await tester.ensureVisible(refresh);
      await tester.tap(refresh);
      await pumpUi(tester);
      await poll(tester);
      expect(
        tester
            .widget<TextFormField>(field('privilege-pair-port'))
            .controller!
            .text,
        '40001',
      );
      expect(
        tester.widget<TextFormField>(field('privilege-host')).controller!.text,
        '127.0.0.1',
      );
      final use = find.byKey(const ValueKey('privilege-use-discovered'));
      await tester.ensureVisible(use);
      await tester.tap(use);
      await pumpUi(tester);
      expect(
        tester
            .widget<TextFormField>(field('privilege-pair-port'))
            .controller!
            .text,
        '37333',
      );
      expect(
        tester.widget<TextFormField>(field('privilege-host')).controller!.text,
        '192.168.10.5',
      );
      expect(
        tester
            .widget<TextFormField>(field('privilege-pair-code'))
            .controller!
            .text,
        '845321',
      );
      expect(requests('privilegeControl', 'pair'), isEmpty);
    },
  );

  testWidgets(
    'ambiguous pair services are offered for explicit choice and never auto-selected',
    (tester) async {
      state = {
        ...state,
        'deviceIp': '192.168.10.4',
        'pairPort': 0,
        'connectPort': 37234,
        'services': [
          {'kind': 'pair', 'host': '192.168.10.4', 'port': 37123},
          {'kind': 'pair', 'host': '192.168.10.4', 'port': 37124},
          {'kind': 'connect', 'host': '192.168.10.4', 'port': 37234},
        ],
      };
      await mount(tester);
      await openManual(tester);
      expect(
        tester
            .widget<TextFormField>(field('privilege-pair-port'))
            .controller!
            .text,
        isEmpty,
      );
      expect(
        find.descendant(
          of: find.byType(AlertDialog),
          matching: find.textContaining('发现多个配对地址'),
        ),
        findsOneWidget,
      );
      final candidate = find.text('使用 192.168.10.4:37124');
      await tester.ensureVisible(candidate);
      await tester.tap(candidate);
      await pumpUi(tester);
      expect(
        tester
            .widget<TextFormField>(field('privilege-pair-port'))
            .controller!
            .text,
        '37124',
      );
      expect(find.text('本机地址：192.168.10.4'), findsOneWidget);
      expect(requests('privilegeControl', 'pair'), isEmpty);
    },
  );

  testWidgets(
    'missing discovery reports missing data instead of reusing a saved connection port',
    (tester) async {
      state = {
        ...state,
        'host': '192.168.10.99',
        'port': 39999,
        'discovery': {
          'active': false,
          'status': 'not_found',
          'message': '请打开无线调试',
          'error': '',
        },
      };
      await mount(tester, size: const Size(500, 1000));
      expect(find.text('尚未获取本机网络 IP · 回环备用 127.0.0.1'), findsOneWidget);
      final refresh = find.byKey(const ValueKey('privilege-refresh-discovery'));
      await tester.ensureVisible(refresh);
      await tester.tap(refresh);
      await pumpUi(tester);
      expect(requests('privilegeControl', 'discover'), hasLength(2));
      await openManual(tester, connect: true);
      expect(
        tester
            .widget<TextFormField>(field('privilege-connect-port'))
            .controller!
            .text,
        isEmpty,
      );
      expect(find.text('本机地址：127.0.0.1'), findsOneWidget);
      expect(
        find.descendant(
          of: find.byType(AlertDialog),
          matching: find.textContaining('尚未发现连接端口'),
        ),
        findsOneWidget,
      );
    },
  );

  testWidgets(
    'a vanished automatic endpoint clears untouched input instead of retaining a stale port',
    (tester) async {
      state = {...state, 'deviceIp': '192.168.10.4', 'pairPort': 37123};
      await mount(tester);
      await openManual(tester);
      expect(
        tester
            .widget<TextFormField>(field('privilege-pair-port'))
            .controller!
            .text,
        '37123',
      );
      state = {...state, 'pairPort': 0};
      await poll(tester);
      expect(
        tester
            .widget<TextFormField>(field('privilege-pair-port'))
            .controller!
            .text,
        isEmpty,
      );
      expect(
        find.descendant(
          of: find.byType(AlertDialog),
          matching: find.textContaining('尚未发现配对端口'),
        ),
        findsOneWidget,
      );
    },
  );

  testWidgets(
    'an assistant connection port cannot be mistaken for a pair port or fresh discovery',
    (tester) async {
      (state['pairingAssistant'] as Map)['connectPort'] = 44444;
      state['port'] = 45555;
      await mount(tester);
      await openManual(tester);
      expect(
        tester
            .widget<TextFormField>(field('privilege-pair-port'))
            .controller!
            .text,
        isEmpty,
      );
      await tester.tap(find.byKey(const ValueKey('privilege-dialog-cancel')));
      await pumpUi(tester);
      await openManual(tester, connect: true);
      expect(
        tester
            .widget<TextFormField>(field('privilege-connect-port'))
            .controller!
            .text,
        isEmpty,
      );
    },
  );

  testWidgets(
    'a starting admission waits for a real notification before opening Settings',
    (tester) async {
      assistantReadyOnStart = false;
      await mount(tester);
      await tester.tap(
        find.byKey(const ValueKey('privilege-notification-start')),
      );
      await pumpUi(tester);
      expect(requests('privilegePairingControl', 'start'), hasLength(1));
      expect(
        requests('wirelessDebugSettings'),
        isEmpty,
        reason: 'active=true admission is not proof that an input notification exists',
      );
      expect(requests('privilegePairingControl', 'state'), isNotEmpty);
      final helper = Map<String, dynamic>.from(state['pairingAssistant'] as Map)
        ..['notificationReady'] = true
        ..['phase'] = 'waiting_input';
      state = {...state, 'pairingAssistant': helper};
      await tester.pump(const Duration(milliseconds: 500));
      await pumpUi(tester);
      expect(requests('wirelessDebugSettings'), hasLength(1));
      expect(
        requests('privilegePairingControl', 'start'),
        hasLength(1),
        reason: 'Readiness polling must not create a second pairing session',
      );
    },
  );

  testWidgets(
    'a notification failure during preparation stays in the app with an error',
    (tester) async {
      assistantReadyOnStart = false;
      await mount(tester);
      await tester.tap(
        find.byKey(const ValueKey('privilege-notification-start')),
      );
      await pumpUi(tester);
      expect(requests('wirelessDebugSettings'), isEmpty);
      final helper = Map<String, dynamic>.from(state['pairingAssistant'] as Map)
        ..['active'] = false
        ..['notificationReady'] = false
        ..['phase'] = 'error'
        ..['error'] = '无法显示配对通知，请检查系统设置';
      state = {...state, 'pairingAssistant': helper};
      await tester.pump(const Duration(milliseconds: 500));
      await pumpUi(tester);
      expect(requests('wirelessDebugSettings'), isEmpty);
      expect(find.textContaining('无法显示配对通知'), findsOneWidget);
    },
  );

  testWidgets(
    'a helper startup failure is shown without opening wireless Settings',
    (tester) async {
      assistantStartError = '配对助手启动失败，请重试';
      await mount(tester);
      await tester.tap(
        find.byKey(const ValueKey('privilege-notification-start')),
      );
      await pumpUi(tester);
      expect(requests('privilegePairingControl', 'start'), hasLength(1));
      expect(requests('wirelessDebugSettings'), isEmpty);
      expect(find.textContaining('配对助手启动失败'), findsOneWidget);
    },
  );

  for (final permission in ['notificationsAllowed', 'channelAllowed']) {
    testWidgets(
      '$permission=false offers notification settings without opening wireless Settings',
      (tester) async {
        (state['pairingAssistant'] as Map)[permission] = false;
        await mount(tester);
        final start = find.byKey(
          const ValueKey('privilege-notification-start'),
        );
        await tester.tap(start);
        await pumpUi(tester);
        expect(requests('privilegePairingControl', 'start'), isEmpty);
        expect(requests('wirelessDebugSettings'), isEmpty);
        final settings = find.byKey(
          const ValueKey('privilege-notification-settings'),
        );
        expect(find.text('打开通知设置'), findsOneWidget);
        await tester.ensureVisible(settings);
        await tester.tap(settings);
        await pumpUi(tester);
        expect(requests('privilegeNotificationSettings'), hasLength(1));
        expect(requests('wirelessDebugSettings'), isEmpty);
      },
    );
  }

  testWidgets(
    'a missing component disables notification start but leaves the manual input discoverable',
    (tester) async {
      state['componentInstalled'] = false;
      await mount(tester);
      expect(
        tester
            .widget<FilledButton>(
              find.byKey(const ValueKey('privilege-notification-start')),
            )
            .onPressed,
        isNull,
      );
      await openManual(tester);
      expect(field('privilege-pair-port'), findsOneWidget);
      expect(field('privilege-pair-code'), findsOneWidget);
      final button = tester.widget<FilledButton>(
        find.byKey(const ValueKey('privilege-pair-submit')),
      );
      expect(button.onPressed, isNull);
      expect(requests('privilegeControl', 'pair'), isEmpty);
    },
  );

  testWidgets(
    'manual pairing validates the port and six-digit code locally before sending',
    (tester) async {
      await mount(tester);
      await openManual(tester);
      for (final port in ['', '0', '65536']) {
        await fillPair(tester, port: port, code: '12345');
        await submit(tester);
        expect(requests('privilegeControl', 'pair'), isEmpty);
        expect(
          tester
              .state<FormFieldState<String>>(field('privilege-pair-port'))
              .hasError,
          isTrue,
        );
        expect(
          tester
              .state<FormFieldState<String>>(field('privilege-pair-code'))
              .hasError,
          isTrue,
        );
        expect(find.byType(AlertDialog), findsOneWidget);
      }
    },
  );

  testWidgets(
    'manual input stays usable on a small display with the keyboard open',
    (tester) async {
      const size = Size(320, 568);
      const keyboard = 240.0;
      await mount(tester, size: size, bottomInset: keyboard, textScale: 1.2);
      await openManual(tester);
      final code = field('privilege-pair-code');
      await tester.ensureVisible(code);
      await tester.showKeyboard(code);
      await tester.enterText(code, '123456');
      await pumpUi(tester);
      await Scrollable.ensureVisible(tester.element(code), alignment: .5);
      await tester.pump();
      expect(
        tester.takeException(),
        isNull,
        reason:
            'The dialog must scroll rather than overflow under the keyboard',
      );
      expect(code.hitTestable(), findsOneWidget);
      expect(
        tester.getRect(code).bottom,
        lessThanOrEqualTo(size.height - keyboard + 1),
      );
      expect(tester.widget<TextFormField>(code).controller!.text, '123456');
    },
  );

  testWidgets(
    'queued pairing is not success and the dialog closes only after completion',
    (tester) async {
      // A historical identity is not evidence that this new attempt succeeded.
      state['paired'] = true;
      await mount(tester);
      await openManual(tester);
      await fillPair(tester);
      await submit(tester);
      expect(requests('privilegeControl', 'pair'), hasLength(1));
      expect(find.byType(AlertDialog), findsOneWidget);
      expect(state['busy'], isTrue);
      await poll(tester);
      expect(find.byType(AlertDialog), findsOneWidget);
      state = {
        ...state,
        'busy': false,
        'operation': 'idle',
        'operationOutcome': 'succeeded',
        'paired': true,
        'operationResult': '配对成功，请填写连接端口并启动',
      };
      await poll(tester);
      expect(find.byType(AlertDialog), findsNothing);
    },
  );

  testWidgets(
    'another operation completing cannot dismiss the accepted pairing attempt',
    (tester) async {
      await mount(tester);
      await openManual(tester);
      await fillPair(tester);
      await submit(tester);
      final accepted = state['operationId'];
      expect(accepted, isNotEmpty);
      state = {
        ...state,
        'operationId': 'aaaaaaaa-bbbb-4ccc-8ddd-eeeeeeeeeeee',
        'operationOutcome': 'succeeded',
        'busy': false,
        'paired': true,
        'operationResult': '配对成功',
      };
      await poll(tester);
      expect(find.byType(AlertDialog), findsOneWidget);
      expect(
        find.descendant(
          of: find.byType(AlertDialog),
          matching: find.textContaining('操作状态已更新'),
        ),
        findsOneWidget,
      );
      expect(requests('privilegeControl', 'pair'), hasLength(1));
    },
  );

  testWidgets(
    'a completed native failure keeps the dialog open and reports the failure beside input',
    (tester) async {
      await mount(tester);
      await openManual(tester);
      await fillPair(tester);
      await submit(tester);
      state = {
        ...state,
        'busy': false,
        'operation': 'idle',
        'operationOutcome': 'failed',
        'operationError': '配对失败，请保持系统配对窗口可见',
      };
      await poll(tester);
      expect(find.byType(AlertDialog), findsOneWidget);
      expect(
        find.descendant(
          of: find.byType(AlertDialog),
          matching: find.textContaining('配对失败'),
        ),
        findsOneWidget,
      );
    },
  );

  testWidgets(
    'manual activation uses its own connection port and waits for the running service',
    (tester) async {
      await mount(tester);
      await openManual(tester, connect: true);
      final port = field('privilege-connect-port');
      await tester.enterText(port, '65536');
      await submit(tester, connect: true);
      expect(requests('privilegeControl', 'activate'), isEmpty);
      expect(tester.state<FormFieldState<String>>(port).hasError, isTrue);
      await tester.enterText(port, '37234');
      await submit(tester, connect: true);
      final activation =
          requests('privilegeControl', 'activate').single['args'] as Map;
      expect(activation['port'], 37234);
      expect(activation['host'], '127.0.0.1');
      expect(activation.containsKey('code'), isFalse);
      expect(find.byType(AlertDialog), findsOneWidget);
      state = {
        ...state,
        'busy': false,
        'operation': 'idle',
        'operationOutcome': 'succeeded',
        'available': true,
        'active': true,
        'backendUid': 2000,
        'operationResult': '内置 ADB 服务已启动',
      };
      await poll(tester);
      expect(find.byType(AlertDialog), findsNothing);
    },
  );

  testWidgets(
    'a successful outcome with a non-shell UID does not dismiss activation',
    (tester) async {
      await mount(tester);
      await openManual(tester, connect: true);
      await tester.enterText(field('privilege-connect-port'), '37234');
      await submit(tester, connect: true);
      state = {
        ...state,
        'busy': false,
        'operation': 'idle',
        'operationOutcome': 'succeeded',
        'available': true,
        'backendUid': 10001,
        'operationResult': '内置 ADB 服务已启动',
      };
      await poll(tester);
      expect(find.byType(AlertDialog), findsOneWidget);
      expect(
        find.descendant(
          of: find.byType(AlertDialog),
          matching: find.textContaining('未确认操作成功'),
        ),
        findsOneWidget,
      );
    },
  );

  testWidgets(
    'cancelling manual pairing clears the code and never persists or sends it',
    (tester) async {
      await mount(tester);
      await openManual(tester);
      await fillPair(tester, code: '845321');
      final cancel = find.byKey(const ValueKey('privilege-dialog-cancel'));
      await tester.ensureVisible(cancel);
      await tester.tap(cancel);
      await pumpUi(tester);
      expect(find.byType(AlertDialog), findsNothing);
      await openManual(tester);
      expect(
        tester
            .widget<TextFormField>(field('privilege-pair-code'))
            .controller!
            .text,
        isEmpty,
      );
      expect(requests('privilegeControl', 'pair'), isEmpty);
      expect(
        jsonEncode(calls),
        isNot(contains('845321')),
        reason: 'Cancelled codes must stay local and must not be written through any bridge',
      );
    },
  );
}
