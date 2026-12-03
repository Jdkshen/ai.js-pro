import 'dart:convert';

import 'package:flutter/material.dart';
import 'package:flutter_test/flutter_test.dart';

import '../lib/bridge.dart';
import '../lib/main.dart';

const registryKey = 'key_npm_registry';
const official = 'https://registry.npmjs.org/';
const mirror = 'https://registry.npmmirror.com/';

class _SettingsBridge {
  _SettingsBridge({this.registry});

  String? registry;
  bool rejectSave = false;
  final writes = <String>[];

  void install() {
    final messenger =
        TestDefaultBinaryMessengerBinding.instance.defaultBinaryMessenger;
    messenger.setMockDecodedMessageHandler<String>(LocalBridge.channel, (
      message,
    ) async {
      final request = jsonDecode(message!) as Map<String, dynamic>;
      final args = request['args'] as Map<String, dynamic>?;
      dynamic data;
      switch (request['method']) {
        case 'runtimePreferences':
          if (args?['key'] == registryKey) {
            final address = args!['value'] as String;
            writes.add(address);
            if (rejectSave) {
              return jsonEncode({'ok': false, 'message': 'write rejected'});
            }
            final url = address.isEmpty || address.contains('://')
                ? address
                : 'https://$address';
            registry = url.isEmpty || url.endsWith('/') ? url : '$url/';
          }
          data = {
            'stableMode': false,
            'consoleMaxLogCount': 1000,
            'logMaxFileSize': 1024,
            'logMaxBackups': 5,
            'consoleInitialReadFileSize': 256,
            registryKey: registry,
          };
        case 'scriptsRoot':
          data = {'path': '/scripts'};
        case 'editorSettings':
          data = {'textSize': 14};
        case 'updateSource':
          data = {'url': ''};
        default:
          throw StateError('Unexpected bridge call ${request['method']}');
      }
      return jsonEncode({'ok': true, 'data': data});
    });
    addTearDown(() {
      messenger.setMockDecodedMessageHandler<String>(LocalBridge.channel, null);
    });
  }
}

Future<void> _mount(WidgetTester tester) async {
  await tester.pumpWidget(
    MaterialApp(
      home: GeneralSettingsPage(root: '/scripts', onTheme: (_) {}),
    ),
  );
  await tester.pumpAndSettle();
}

Future<void> _openRegistry(WidgetTester tester) async {
  final row = find.byKey(const ValueKey('pref-key_npm_registry'));
  await tester.ensureVisible(row);
  await tester.tap(row);
  await tester.pumpAndSettle();
}

Future<void> _save(WidgetTester tester) async {
  final save = find.descendant(
    of: find.byType(AlertDialog),
    matching: find.text('保存'),
  );
  await tester.tap(save);
  await tester.pumpAndSettle();
}

void main() {
  testWidgets('npm 镜像保存内置选择和后端规范化的自定义地址', (tester) async {
    final bridge = _SettingsBridge()..install();
    await _mount(tester);
    expect(find.text('官方默认 · $official'), findsOneWidget);

    await _openRegistry(tester);
    await tester.tap(find.widgetWithText(ActionChip, 'npmmirror'));
    await _save(tester);
    expect(bridge.writes, [mirror]);
    expect(find.text(mirror), findsOneWidget);

    const custom = 'registry.example.invalid';
    await _openRegistry(tester);
    await tester.enterText(find.byType(TextFormField), custom);
    await _save(tester);
    expect(bridge.writes, [mirror, custom]);
    expect(find.text('https://$custom/'), findsOneWidget);
    expect(find.textContaining('未保存'), findsNothing);

    await _openRegistry(tester);
    await tester.tap(find.widgetWithText(ActionChip, '官方默认'));
    await _save(tester);
    expect(bridge.writes, [mirror, custom, '']);
    expect(find.text('官方默认 · $official'), findsOneWidget);
  });

  testWidgets('npm 镜像屏蔽旧认证地址并明确提示保存失败', (tester) async {
    const unsafe = 'https://token@example.invalid/npm';
    final bridge = _SettingsBridge(registry: unsafe)..install();
    await _mount(tester);
    expect(find.text(unsafe), findsNothing);
    expect(find.text('原镜像地址无效，请重新选择'), findsOneWidget);

    await _openRegistry(tester);
    expect(find.text(unsafe), findsNothing);
    await tester.enterText(find.byType(TextFormField), unsafe);
    await _save(tester);
    expect(bridge.writes, isEmpty);
    expect(find.textContaining('请输入镜像域名或 HTTP(S) 地址'), findsOneWidget);

    bridge.rejectSave = true;
    await tester.tap(find.widgetWithText(ActionChip, 'npmmirror'));
    await _save(tester);
    expect(bridge.writes, [mirror]);
    expect(find.text('npm 镜像未保存，请检查地址后重试。'), findsOneWidget);
    expect(find.text(unsafe), findsNothing);
    expect(find.text(mirror), findsNothing);
  });
}
