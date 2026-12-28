import 'dart:convert';

import 'package:flutter/material.dart';
import 'package:flutter/services.dart';
import 'package:flutter_test/flutter_test.dart';

import '../lib/bridge.dart';
import '../lib/glass.dart';
import '../lib/main.dart';

void main() {
  TestWidgetsFlutterBinding.ensureInitialized();

  final messenger =
      TestDefaultBinaryMessengerBinding.instance.defaultBinaryMessenger;
  late Map<String, dynamic> state;
  late List<String> copied;

  setUp(() {
    state = {
      'running': true,
      'port': 8768,
      'localUrl': 'http://127.0.0.1:8768/mcp',
      'lanUrl': 'http://192.168.10.5:8768/mcp',
    };
    copied = [];
    GlassRefraction.preference = false;
    messenger.setMockDecodedMessageHandler<String>(LocalBridge.channel, (
      raw,
    ) async {
      final request = jsonDecode(raw!) as Map<String, dynamic>;
      return jsonEncode({
        'ok': true,
        'data': request['method'] == 'mcpState' ? state : <String, dynamic>{},
      });
    });
    messenger.setMockMethodCallHandler(SystemChannels.platform, (call) async {
      if (call.method == 'Clipboard.setData') {
        copied.add((call.arguments as Map)['text'] as String);
      }
      return null;
    });
  });

  tearDown(() {
    messenger.setMockDecodedMessageHandler<String>(LocalBridge.channel, null);
    messenger.setMockMethodCallHandler(SystemChannels.platform, null);
    GlassRefraction.reset();
  });

  Future<void> mount(WidgetTester tester) async {
    addTearDown(() => tester.pumpWidget(const SizedBox()));
    await tester.pumpWidget(
      const MaterialApp(home: Scaffold(body: DevicePage())),
    );
    await tester.pumpAndSettle();
  }

  Future<void> tap(WidgetTester tester, String key) async {
    final button = find.byKey(ValueKey(key));
    await tester.ensureVisible(button);
    await tester.pumpAndSettle();
    await tester.tap(button);
    await tester.pump();
  }

  String address(WidgetTester tester, String key) =>
      tester.widget<SelectableText>(find.byKey(ValueKey(key))).data!;

  String configurationUrl() =>
      jsonDecode(copied.last)['mcpServers']['ai-js-pro']['url'] as String;

  testWidgets('heartbeat updates its label without rebuilding device controls', (
    tester,
  ) async {
    state['heartbeatAgeMs'] = 1000;
    state['engineDiagnostics'] = {
      'capturedAt': 10,
      'engines': [],
    };
    state['recentEvents'] = ['probe'];
    await mount(tester);
    final refresh = find.byKey(const ValueKey('device-mcp-refresh'));
    final before = tester.widget(refresh);
    expect(find.textContaining('最近心跳 1 秒前'), findsOneWidget);

    state['heartbeatAgeMs'] = 3000;
    state['engineDiagnostics']['capturedAt'] = 20;
    await tester.pump(const Duration(seconds: 2));
    await tester.pumpAndSettle();
    expect(tester.widget(refresh), same(before));
    expect(find.textContaining('最近心跳 3 秒前'), findsOneWidget);

    state['lanUrl'] = 'http://192.168.10.8:8768/mcp';
    await tester.pump(const Duration(seconds: 2));
    await tester.pumpAndSettle();
    expect(address(tester, 'mcp-client-url'), 'http://192.168.10.8:8768/mcp/core');
  });

  testWidgets('computer polling preserves edits and notices a changed connection', (
    tester,
  ) async {
    final computer = {
      'serverState': 'stopped',
      'clientStateKnown': true,
      'clientState': 0,
      'lastHost': '192.168.10.1',
      'addresses': ['192.168.10.8'],
    };
    messenger.setMockDecodedMessageHandler<String>(LocalBridge.channel,
        (_) async => jsonEncode({'ok': true, 'data': computer}));
    addTearDown(() => tester.pumpWidget(const SizedBox()));
    await tester.pumpWidget(
      const MaterialApp(home: Scaffold(
        body: ComputerPluginSheet(activeConnectOnly: true),
      )),
    );
    await tester.pumpAndSettle();
    final host = find.byKey(const ValueKey('computer-plugin-host'));
    await tester.enterText(host, '192.168.10.2');
    await tester.pumpAndSettle();
    final before = tester.widget<TextField>(host);
    await tester.pump(const Duration(seconds: 2));
    await tester.pumpAndSettle();
    expect(tester.widget<TextField>(host), same(before));

    computer['clientState'] = 2;
    computer['lastHost'] = '192.168.10.3';
    await tester.pump(const Duration(seconds: 2));
    await tester.pumpAndSettle();
    expect(tester.widget<TextField>(host).controller!.text, '192.168.10.2');
    expect(find.byKey(const ValueKey('computer-plugin-connect')), findsNothing);
  });

  testWidgets('设备卡显示型号与短码，仅点击后复制完整标识', (tester) async {
    state.addAll({'deviceModel': 'MI 8', 'deviceShortCode': '32ABCD', 'deviceId': 'device-32ABCD-full'});
    await mount(tester);
    expect(find.text('MI 8 · 32ABCD'), findsOneWidget);
    expect(find.textContaining('device-32ABCD-full'), findsNothing);
    expect(copied, isEmpty);
    await tap(tester, 'mcp-copy-device-id');
    expect(copied, ['device-32ABCD-full']);
  });

  testWidgets('profile switches displayed endpoints and clipboard together', (
    tester,
  ) async {
    await mount(tester);
    expect(
      address(tester, 'mcp-address-本机地址'),
      'http://127.0.0.1:8768/mcp/core',
    );
    expect(
      address(tester, 'mcp-client-url'),
      'http://192.168.10.5:8768/mcp/core',
    );
    await tap(tester, 'mcp-copy-client-url');
    expect(copied.last, 'http://192.168.10.5:8768/mcp/core');
    await tap(tester, 'mcp-copy-client-config');
    expect(configurationUrl(), 'http://192.168.10.5:8768/mcp/core');

    await tap(tester, 'mcp-profile-full');
    expect(address(tester, 'mcp-address-本机地址'), 'http://127.0.0.1:8768/mcp');
    expect(address(tester, 'mcp-client-url'), 'http://192.168.10.5:8768/mcp');
    await tap(tester, 'mcp-copy-local-config');
    expect(configurationUrl(), 'http://127.0.0.1:8768/mcp');
    await tap(tester, 'mcp-copy-client-config');
    expect(configurationUrl(), 'http://192.168.10.5:8768/mcp');
  });

  testWidgets('unavailable LAN address falls back to the running local port', (
    tester,
  ) async {
    state['lanUrl'] = 'http://<本机局域网IP>:8768/mcp';
    state.remove('localUrl');
    await mount(tester);
    expect(find.byKey(const ValueKey('mcp-address-局域网地址')), findsNothing);
    expect(address(tester, 'mcp-client-url'), 'http://127.0.0.1:8768/mcp/core');
    await tap(tester, 'mcp-copy-client-config');
    expect(configurationUrl(), 'http://127.0.0.1:8768/mcp/core');
  });
}
