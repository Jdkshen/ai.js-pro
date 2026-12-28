import 'dart:async';
import 'dart:convert';

import 'package:flutter/material.dart';
import 'package:flutter/services.dart';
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
  String? failedControl;
  bool rejectContinuous = false;
  Completer<void>? delayedState;
  const command = "Write-Output 'AI.js Pro'";
  const phoneCommand = "echo 'AI.js Pro'";
  const terminal = {
    'enabled': false, 'command': command, 'phoneCommand': phoneCommand,
  };
  bool rejectDirect = false;

  void enableServiceOptions() {
    state.addAll({
      'keepAliveMode': 'eco',
      'keepAliveStatus': '',
      'idleTimeoutMs': 30000,
      'effectiveKeepAliveMode': 'eco',
      'pcActivation': terminal,
    });
  }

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
    failedControl = null;
    rejectContinuous = false;
    rejectDirect = false;
    delayedState = null;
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
            if (action == failedControl) {
              return jsonEncode({'ok': false, 'message': '无法创建常驻通知'});
            }
            if (action == 'state' || action == 'discover') {
              data = state;
              final delayed = delayedState;
              delayedState = null;
              if (delayed != null) await delayed.future;
            } else if (action == 'keepAliveMode') {
              final mode = args['mode'];
              expectSync(args.keys, unorderedEquals(['action', 'mode']));
              if (rejectContinuous && mode == 'continuous') {
                data = {...state, 'keepAliveStatus': '请检查通知权限'};
              } else {
                state = {
                  ...state,
                  'keepAliveMode': mode,
                  'effectiveKeepAliveMode': mode,
                  'idleTimeoutMs': switch (mode) {
                    'eco' => 30000,
                    'smart' => 900000,
                    'continuous' => 0,
                    _ => throw StateError('Unknown mode $mode'),
                  },
                  'keepAliveStatus': mode == 'continuous' ? '常驻通知已开启' : '',
                };
                data = state;
              }
            } else if (action == 'pcDirect') {
              expectSync(args.keys, unorderedEquals(['action', 'enabled']));
              expectSync(args['enabled'], isA<bool>());
              if (!rejectDirect) {
                state = {
                  ...state,
                  'pcActivation': {...terminal, 'enabled': args['enabled']},
                };
              }
              data = state;
            } else if (action == 'stop') {
              state = {
                ...state, 'active': false, 'available': false,
                'autoReconnect': false, 'effectiveKeepAliveMode': 'eco',
                'keepAliveStatus': '', 'idleTimeoutMs': 30000,
              };
              data = state;
            } else if (action == 'select') {
              state = {
                ...state,
                'selected': args['provider'] == 'internal-adb',
              };
              data = state;
            } else if (action == 'autoReconnect') {
              state = {
                ...state,
                'autoReconnect': args['enabled'] as bool,
                'reconnectStatus': args['enabled'] == true ? '等待无线调试开启' : '',
              };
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

  Finder control(String id) => find.byKey(ValueKey('privilege-$id'));

  Future<void> press(WidgetTester tester, String id) async {
    final button = control(id);
    if (button.evaluate().isEmpty) {
      await tester.scrollUntilVisible(button, 150,
          scrollable: find.byType(Scrollable).first);
    }
    await tester.ensureVisible(button);
    await tester.pump();
    expect(button.hitTestable(), findsOneWidget);
    await tester.tap(button);
    await pumpUi(tester);
  }

  const tall = Size(420, 1850);

  testWidgets('旧宿主继续显示原有超时和重连，不发新版操作', (tester) async {
    state['idleTimeoutMs'] = 45000;
    await mount(tester, size: tall);
    expect(control('pc-direct'), findsNothing);
    expect(control('keep-alive-eco'), findsNothing);
    expect(control('auto-reconnect'), findsOneWidget);
    expect(find.textContaining('空闲 45 秒后自动释放'), findsOneWidget);
    expect(requests('privilegeControl', 'keepAliveMode'), isEmpty);
    expect(requests('privilegeControl', 'pcDirect'), isEmpty);
  });

  testWidgets('三档保活由宿主确认，与配对及自动重连独立', (tester) async {
    enableServiceOptions();
    state['componentInstalled'] = false;
    await mount(tester, size: tall);
    ChoiceChip chip(String mode) =>
        tester.widget<ChoiceChip>(control('keep-alive-$mode'));
    expect(chip('eco').selected, isTrue);
    expect(find.textContaining('空闲 30 秒'), findsOneWidget);
    expect(find.textContaining('空闲 15 分钟'), findsOneWidget);
    await press(tester, 'keep-alive-smart');
    expect(chip('smart').selected, isTrue);
    await press(tester, 'keep-alive-continuous');
    expect(chip('continuous').selected, isTrue);
    expect(find.text('常驻通知已开启'), findsOneWidget);
    expect(find.textContaining('系统仍可能回收'), findsOneWidget);
    expect(find.textContaining('结束保活'), findsOneWidget);
    expect(find.textContaining('空闲后自动释放'), findsNothing);
    await press(tester, 'keep-alive-eco');
    expect(chip('eco').selected, isTrue);
    expect(requests('privilegeControl', 'keepAliveMode')
        .map((e) => e['args']['mode']), ['smart', 'continuous', 'eco']);
    expect(requests('privilegeControl', 'autoReconnect'), isEmpty);
    expect(requests('privilegeControl', 'install'), isEmpty);
    expect(requests('privilegeControl', 'activate'), isEmpty);
  });

  testWidgets('持续保活失败或未被确认时保留原选项并显示原因', (tester) async {
    enableServiceOptions();
    await mount(tester, size: tall);
    failedControl = 'keepAliveMode';
    await press(tester, 'keep-alive-continuous');
    expect(find.textContaining('无法创建常驻通知'), findsOneWidget);
    failedControl = null;
    rejectContinuous = true;
    await press(tester, 'keep-alive-continuous');
    await poll(tester);
    expect(find.textContaining('保活模式未切换。请检查通知权限'), findsOneWidget);
    expect(tester.widget<ChoiceChip>(control('keep-alive-eco')).selected, isTrue);
    expect(tester.widget<ChoiceChip>(control('keep-alive-continuous')).selected, isFalse);
    expect(requests('privilegeControl', 'keepAliveMode'), hasLength(2));
  });

  testWidgets('持续保活显示更新后重连条件，已配对不再要求输入配对码', (tester) async {
    enableServiceOptions();
    state.addAll({
      'paired': true,
      'backendOnDemand': true,
      'autoReconnect': true,
      'keepAliveMode': 'continuous',
      'effectiveKeepAliveMode': 'continuous',
      'keepAliveStatus': '持续保活已开启，等待连接',
      'discovery': {'message': '配对端口仅在系统配对码窗口打开时出现'},
    });
    await mount(tester, size: tall);
    expect(find.text('内置 ADB 待连接'), findsOneWidget);
    expect(find.text('已选 持续保活 · 当前生效 持续保活'), findsOneWidget);
    expect(find.textContaining('已配对并开启自动重连'), findsOneWidget);
    expect(find.textContaining('无线调试和保活通知可用'), findsOneWidget);
    expect(find.textContaining('覆盖安装后会尝试恢复连接'), findsOneWidget);
    expect(find.textContaining('无需重新配对'), findsOneWidget);
    expect(find.textContaining('配对码窗口'), findsNothing);
    expect(find.textContaining('尚未发现配对端口'), findsNothing);
    expect(find.text('重新配对（可选）'), findsOneWidget);
    expect(control('manual-connect'), findsOneWidget);
    state.addAll({
      'keepAliveStatus': '请先开启通知',
      'effectiveKeepAliveMode': 'eco',
    });
    await poll(tester);
    expect(find.text('已选 持续保活 · 当前生效 省电'), findsOneWidget);
    expect(find.text('请先开启通知'), findsOneWidget);
    expect(control('keep-alive-retry'), findsOneWidget);
    expect(requests('privilegeControl', 'activate'), isEmpty);
    expect(requests('privilegeControl', 'autoReconnect'), isEmpty);
    expect(requests('privilegeControl', 'keepAliveMode'), isEmpty);
    expect(requests('privilegePairingControl', 'start'), isEmpty);
  });

  testWidgets('省电和智能即使开启自动重连也只在使用时连接', (tester) async {
    enableServiceOptions();
    state.addAll({'paired': true, 'autoReconnect': true, 'backendOnDemand': true});
    await mount(tester, size: tall);
    for (final mode in ['eco', 'smart']) {
      state.addAll({'keepAliveMode': mode, 'effectiveKeepAliveMode': mode});
      await poll(tester);
      expect(tester.widget<ChoiceChip>(control('keep-alive-$mode')).selected, isTrue);
      expect(find.text('内置 ADB 待命 · 按需连接'), findsOneWidget);
      expect(find.textContaining('覆盖安装后打开应用不会主动启动服务'), findsOneWidget);
      expect(find.textContaining('首次打开应用会尝试自动重连'), findsNothing);
    }
    expect(requests('privilegeControl', 'activate'), isEmpty);
    expect(requests('privilegeControl', 'keepAliveMode'), isEmpty);
    expect(requests('privilegeControl', 'autoReconnect'), isEmpty);
  });

  testWidgets('停止服务关闭重连，保留所选档位并允许恢复', (tester) async {
    enableServiceOptions();
    state.addAll({
      'active': true, 'available': true, 'paired': true,
      'autoReconnect': true, 'keepAliveMode': 'continuous', 'idleTimeoutMs': 0,
      'effectiveKeepAliveMode': 'continuous',
    });
    await mount(tester, size: tall);
    expect(control('pc-direct'), findsOneWidget);
    expect(control('keep-alive-retry'), findsNothing);
    await tester.tap(find.text('状态与高级选项'));
    await pumpUi(tester);
    await tester.tap(find.text('停止服务'));
    await pumpUi(tester);
    expect(requests('privilegeControl', 'stop'), hasLength(1));
    expect(tester.widget<SwitchListTile>(control('auto-reconnect')).value, isFalse);
    expect(tester.widget<ChoiceChip>(control('keep-alive-continuous')).selected, isTrue);
    expect(requests('privilegeControl', 'autoReconnect'), isEmpty);
    expect(requests('privilegeControl', 'keepAliveMode'), isEmpty);
    await press(tester, 'keep-alive-retry');
    expect(requests('privilegeControl', 'keepAliveMode').single['args']['mode'], 'continuous');
    expect(control('keep-alive-retry'), findsNothing);
  });

  testWidgets('重进页面读取持久保活选择，未恢复时允许重试，结束通知后显示省电', (tester) async {
    enableServiceOptions();
    await mount(tester, size: tall);
    await press(tester, 'keep-alive-continuous');
    await tester.pumpWidget(const SizedBox());
    state.addAll({
      'effectiveKeepAliveMode': 'eco',
      'keepAliveStatus': '请先开启通知',
      'idleTimeoutMs': 30000,
    });
    await mount(tester, size: tall);
    expect(requests('privilegeControl', 'keepAliveMode'), hasLength(1));
    expect(tester.widget<ChoiceChip>(control('keep-alive-continuous')).selected, isTrue);
    expect(find.textContaining('已记住选择'), findsOneWidget);
    expect(find.textContaining('仅本次保持'), findsNothing);
    expect(find.text('请先开启通知'), findsOneWidget);
    await press(tester, 'keep-alive-continuous');
    expect(requests('privilegeControl', 'keepAliveMode'), hasLength(2));
    expect(control('keep-alive-retry'), findsNothing);
    state.addAll({'keepAliveMode': 'eco', 'effectiveKeepAliveMode': 'eco', 'keepAliveStatus': ''});
    await poll(tester);
    expect(tester.widget<ChoiceChip>(control('keep-alive-eco')).selected, isTrue);
  });

  testWidgets('内置后端开启直接启动后可重复复制两端命令，不额外配对或下载', (tester) async {
    enableServiceOptions();
    state.addAll({'selected': false, 'componentInstalled': false});
    final messenger = tester.binding.defaultBinaryMessenger;
    String? copied;
    messenger.setMockMethodCallHandler(SystemChannels.platform, (call) async {
      if (call.method == 'Clipboard.setData') copied = call.arguments['text'];
      return null;
    });
    addTearDown(() => messenger.setMockMethodCallHandler(SystemChannels.platform, null));
    await mount(tester, size: tall);
    expect(control('pc-direct'), findsNothing);
    await tester.tap(find.text('使用内置 ADB'));
    await pumpUi(tester);
    expect(control('pc-command'), findsNothing);
    expect(tester.widget<SwitchListTile>(control('pc-direct')).value, isFalse);
    expect(requests('privilegeControl', 'pcDirect'), isEmpty);
    await press(tester, 'pc-direct');
    expect(find.byType(AlertDialog), findsNothing);
    expect(find.textContaining('PowerShell'), findsOneWidget);
    expect(find.textContaining('重装应用后请重新复制'), findsOneWidget);
    expect(tester.widget<SelectableText>(control('pc-command')).data, command);
    await press(tester, 'pc-copy');
    expect(copied, command);
    await press(tester, 'pc-phone');
    expect(find.textContaining('已获 ADB Shell 权限的手机终端'), findsOneWidget);
    expect(tester.widget<SelectableText>(control('pc-command')).data, phoneCommand);
    await press(tester, 'pc-copy');
    expect(copied, phoneCommand);
    await press(tester, 'pc-desktop');
    await press(tester, 'pc-copy');
    expect(copied, command);
    await press(tester, 'pc-direct');
    expect(control('pc-command'), findsNothing);
    expect(requests('privilegeControl', 'pcDirect').map((r) => r['args']['enabled']), [true, false]);
    expect(jsonEncode(calls), isNot(contains('AI.js Pro')));
    for (final op in ['pair', 'activate', 'install', 'autoReconnect']) {
      expect(requests('privilegeControl', op), isEmpty);
    }
  });

  testWidgets('终端启动可独立于无线配对提示更新接续，关闭开关不停止当前服务', (tester) async {
    enableServiceOptions();
    state.addAll({
      'pcActivation': {...terminal, 'enabled': true},
      'activationSource': 'terminal',
      'resumedAfterUpdate': false,
      'available': true,
      'active': true,
      'keepAliveMode': 'continuous',
      'effectiveKeepAliveMode': 'continuous',
      'autoReconnect': false,
      'paired': false,
    });
    await mount(tester, size: tall);
    expect(find.text('当前连接 · 终端启动'), findsOneWidget);
    expect(find.textContaining('当前终端服务在覆盖安装时可尝试接续'), findsOneWidget);
    expect(find.textContaining('更新接续无需无线配对'), findsOneWidget);
    expect(find.textContaining('无线调试和保活通知可用'), findsNothing);
    expect(find.textContaining('无线自动重连可单独设置'), findsOneWidget);
    expect(find.text('无线配对（可选）'), findsOneWidget);
    expect(find.textContaining('配对码窗口'), findsNothing);
    expect(find.textContaining('手动停止、手机重启、系统中止服务或接续超时'), findsOneWidget);
    expect(find.textContaining('更新后已接续'), findsNothing);
    state['resumedAfterUpdate'] = true;
    await poll(tester);
    expect(find.text('当前连接 · 终端启动 · 更新后已接续'), findsOneWidget);
    await press(tester, 'pc-direct');
    expect(control('pc-update'), findsNothing);
    expect(find.textContaining('不会接续终端连接'), findsOneWidget);
    expect(find.textContaining('关闭开关不会停止当前服务'), findsOneWidget);
    expect(find.text('内置 ADB 运行中 · UID 2000'), findsOneWidget);
    for (final op in ['stop', 'activate', 'pair', 'autoReconnect', 'keepAliveMode']) {
      expect(requests('privilegeControl', op), isEmpty);
    }
  });

  testWidgets('已选持续但未生效、当前无线连接或已断开均不宣称终端可接续', (tester) async {
    enableServiceOptions();
    state.addAll({
      'pcActivation': {...terminal, 'enabled': true},
      'activationSource': 'terminal',
      'available': true,
      'active': true,
      'keepAliveMode': 'continuous',
      'effectiveKeepAliveMode': 'eco',
      'paired': true,
    });
    await mount(tester, size: tall);
    expect(find.textContaining('当前终端服务在覆盖安装时可尝试接续'), findsNothing);
    expect(find.textContaining('保持持续保活通知有效'), findsOneWidget);
    state.addAll({
      'activationSource': 'wireless',
      'effectiveKeepAliveMode': 'continuous',
      'resumedAfterUpdate': true,
    });
    await poll(tester);
    expect(find.text('当前连接 · 无线调试'), findsOneWidget);
    expect(find.textContaining('更新后已接续'), findsNothing);
    expect(find.textContaining('当前终端服务在覆盖安装时可尝试接续'), findsNothing);
    state.addAll({'activationSource': 'none', 'available': false, 'active': false});
    await poll(tester);
    expect(control('activation-source'), findsNothing);
    expect(find.textContaining('当前终端服务在覆盖安装时可尝试接续'), findsNothing);
    expect(requests('privilegeControl', 'activate'), isEmpty);
  });

  testWidgets('直接启动开关在刷新及重新进入后保持，关闭不停止现有服务', (tester) async {
    enableServiceOptions();
    await mount(tester, size: tall);
    final gate = Completer<void>();
    delayedState = gate;
    await tester.pump(const Duration(seconds: 2));
    expect(delayedState, isNull);
    await press(tester, 'pc-direct');
    gate.complete();
    await pumpUi(tester);
    expect(control('pc-command'), findsOneWidget);
    await advanceSeconds(tester, 40);
    expect(control('pc-command'), findsOneWidget);
    await tester.pumpWidget(const SizedBox());
    state['active'] = state['available'] = true;
    await mount(tester, size: tall);
    expect(tester.widget<SwitchListTile>(control('pc-direct')).value, isTrue);
    expect(requests('privilegeControl', 'pcDirect'), hasLength(1));
    await press(tester, 'pc-direct');
    expect(tester.widget<SwitchListTile>(control('pc-direct')).value, isFalse);
    expect(control('pc-command'), findsNothing);
    expect(find.text('内置 ADB 运行中 · UID 2000'), findsOneWidget);
    expect(requests('privilegeControl', 'stop'), isEmpty);
  });

  testWidgets('直接启动开关拒绝未保存的变更，保留原值并提示重试', (tester) async {
    enableServiceOptions();
    rejectDirect = true;
    await mount(tester, size: tall);
    await press(tester, 'pc-direct');
    expect(find.textContaining('直接启动设置未保存'), findsOneWidget);
    expect(tester.widget<SwitchListTile>(control('pc-direct')).value, isFalse);
    expect(control('pc-command'), findsNothing);
    rejectDirect = false;
    await press(tester, 'pc-direct');
    expect(find.textContaining('直接启动设置未保存'), findsNothing);
    expect(tester.widget<SwitchListTile>(control('pc-direct')).value, isTrue);
    expect(control('pc-command'), findsOneWidget);
  });

  testWidgets('窄屏大字号可开启直接启动并切换手机命令，无布局溢出', (tester) async {
    enableServiceOptions();
    await mount(tester, size: const Size(320, 610), textScale: 1.35);
    await press(tester, 'pc-direct');
    await press(tester, 'pc-phone');
    await press(tester, 'pc-copy');
    expect(tester.takeException(), isNull);
  });

  testWidgets('配对并选用内置 ADB 后才允许主动开启自动重连，组件失效后仍可关闭', (tester) async {
    state['selected'] = false;
    await mount(tester, size: const Size(400, 1000));
    final key = find.byKey(const ValueKey('privilege-auto-reconnect'));
    SwitchListTile toggle() => tester.widget<SwitchListTile>(key);
    expect(toggle().value, isFalse);
    expect(toggle().onChanged, isNull);
    await tester.tap(find.text('使用内置 ADB'));
    await pumpUi(tester);
    expect(toggle().onChanged, isNull);
    expect(find.text('请先完成本机配对'), findsOneWidget);
    state['paired'] = true;
    await poll(tester);
    expect(toggle().onChanged, isNotNull);
    expect(requests('privilegeControl', 'autoReconnect'), isEmpty);
    await tester.tap(key);
    await pumpUi(tester);
    expect(toggle().value, isTrue);
    expect(find.text('等待无线调试开启'), findsOneWidget);
    state = {
      ...state,
      'selected': false,
      'busy': true,
      'componentInstalled': false,
    };
    await poll(tester);
    expect(toggle().onChanged, isNotNull);
    await tester.tap(key);
    await pumpUi(tester);
    expect(toggle().value, isFalse);
    expect(toggle().onChanged, isNull);
    expect(
      requests(
        'privilegeControl',
        'autoReconnect',
      ).map((e) => e['args']['enabled']),
      [true, false],
    );
    expect(requests('privilegeControl', 'activate'), isEmpty);
  });

  testWidgets('空闲释放后仍保留配对，页面只读状态且不宣称正在运行', (tester) async {
    state.addAll({
      'paired': true,
      'autoReconnect': true,
      'backendOnDemand': true,
      'idleTimeoutMs': 45000,
      'available': true,
      'backendUid': 2000,
      'operationResult': '内置 ADB 服务已启动',
    });
    await mount(tester, size: const Size(400, 1000));
    expect(find.text('内置 ADB 运行中 · UID 2000'), findsOneWidget);
    state['available'] = false;
    state['backendUid'] = null;
    await poll(tester);
    expect(find.text('内置 ADB 待命 · 按需连接'), findsOneWidget);
    expect(find.textContaining('空闲 45 秒后自动释放'), findsOneWidget);
    expect(find.text('内置 ADB 运行中 · UID 2000'), findsNothing);
    expect(find.text('内置 ADB 服务已启动'), findsNothing);
    expect(requests('privilegeControl', 'activate'), isEmpty);
    expect(requests('privilegeControl', 'autoReconnect'), isEmpty);
  });

  testWidgets('设备页的内置服务只在点击后尝试唤醒，UID 不符时禁止操作', (tester) async {
    final idle = {
      'provider': 'internal-adb',
      'supported': true,
      'running': false,
      'authorized': false,
      'backendOnDemand': true,
    };
    var attempts = 0;
    TestDefaultBinaryMessengerBinding.instance.defaultBinaryMessenger
        .setMockDecodedMessageHandler<String>(LocalBridge.channel, (raw) async {
          final request = jsonDecode(raw!) as Map;
          final method = request['method'];
          if (method == 'shizukuEnableAccessibility') attempts++;
          return jsonEncode({
            'ok': true,
            'data': switch (method) {
              'shizukuState' => idle,
              'shizukuEnableAccessibility' => {
                ...idle,
                'running': true,
                'authorized': true,
                'backendUid': 10001,
              },
              'deviceState' => {
                'accessibilityEnabled': false,
                'storageGranted': true,
                'overlayGranted': true,
              },
              'mcpState' => {'running': false},
              _ => {},
            },
          });
        });
    addTearDown(() => tester.pumpWidget(const SizedBox()));
    await tester.pumpWidget(
      const MaterialApp(home: Scaffold(body: DevicePage())),
    );
    await poll(tester);
    final button = find.byKey(const ValueKey('shizuku-accessibility'));
    await tester.ensureVisible(button);
    await pumpUi(tester);
    expect(find.text('内置 ADB 待命 · 按需连接'), findsOneWidget);
    expect(attempts, 0);
    await tester.tap(button);
    await pumpUi(tester);
    expect(attempts, 1);
    expect(tester.widget<TextButton>(button).onPressed, isNull);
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
