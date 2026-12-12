import 'dart:convert';

import 'package:flutter/material.dart';
import 'package:flutter_test/flutter_test.dart';

import '../lib/app_theme.dart';
import '../lib/bridge.dart';
import '../lib/main.dart';

Finder _preview(ThemeMode mode) =>
    find.byKey(ValueKey('settings-theme-${mode.name}'));

bool _isSelected(WidgetTester tester, ThemeMode mode) =>
    tester.widget<Semantics>(_preview(mode)).properties.selected == true;

void main() {
  test('已保存的外观模式优先于当前亮暗状态', () {
    expect(appearanceMode({'themeMode': 0, 'dark': true}), ThemeMode.system);
    expect(appearanceMode({'themeMode': 1, 'dark': true}), ThemeMode.light);
    expect(appearanceMode({'themeMode': 2, 'dark': false}), ThemeMode.dark);
    expect(appearanceMode({'dark': true}), ThemeMode.dark);
    expect(appearanceMode({'dark': false}), ThemeMode.light);
    expect(appearanceMode({}), ThemeMode.system);
  });

  setUp(() {
    final messenger =
        TestDefaultBinaryMessengerBinding.instance.defaultBinaryMessenger;
    messenger.setMockDecodedMessageHandler<String>(LocalBridge.channel, (
      message,
    ) async {
      final request = jsonDecode(message!) as Map<String, dynamic>;
      final data = switch (request['method']) {
        'runtimePreferences' => {
          'stableMode': false,
          'consoleMaxLogCount': 1000,
          'logMaxFileSize': 1024,
          'logMaxBackups': 5,
          'consoleInitialReadFileSize': 256,
        },
        'scriptsRoot' => {'path': '/scripts'},
        'editorSettings' => {'textSize': 14},
        'updateSource' => {'url': ''},
        _ => throw StateError('Unexpected bridge call ${request['method']}'),
      };
      return jsonEncode({'ok': true, 'data': data});
    });
    addTearDown(() {
      messenger.setMockDecodedMessageHandler<String>(LocalBridge.channel, null);
    });
  });

  testWidgets('320dp 上可以选择浅色、深色和跟随系统', (tester) async {
    await tester.binding.setSurfaceSize(const Size(320, 800));
    addTearDown(() => tester.binding.setSurfaceSize(null));
    final writes = <ThemeMode>[];
    var selected = ThemeMode.system;
    await tester.pumpWidget(
      MaterialApp(
        theme: AppTheme.create(false),
        home: StatefulBuilder(
          builder: (context, setState) => ThemePreferenceScope(
            saving: false,
            mode: selected,
            onSelected: (mode) => setState(() {
              writes.add(mode);
              selected = mode;
            }),
            child: GeneralSettingsPage(
              root: '/scripts',
              onTheme: (_) => fail('Unexpected legacy theme change'),
            ),
          ),
        ),
      ),
    );
    await tester.pumpAndSettle();
    expect(_isSelected(tester, ThemeMode.system), isTrue);

    for (final mode in [ThemeMode.dark, ThemeMode.light, ThemeMode.system]) {
      await tester.tap(_preview(mode));
      await tester.pumpAndSettle();
      expect(_isSelected(tester, mode), isTrue);
      expect(tester.takeException(), isNull);
    }
    expect(writes, [ThemeMode.dark, ThemeMode.light, ThemeMode.system]);
  });

  testWidgets('无主题控制器时继续使用现有深色回调', (tester) async {
    final writes = <bool>[];
    await tester.pumpWidget(
      MaterialApp(
        theme: AppTheme.create(false),
        home: GeneralSettingsPage(root: '/scripts', onTheme: writes.add),
      ),
    );
    await tester.pumpAndSettle();
    expect(_isSelected(tester, ThemeMode.light), isTrue);
    expect(_preview(ThemeMode.system), findsNothing);
    await tester.tap(_preview(ThemeMode.dark));
    expect(writes, [true]);
  });
}
