import 'dart:io';
import 'dart:math' as math;

import 'package:flutter/material.dart';
import 'package:flutter_test/flutter_test.dart';

import '../lib/app_theme.dart';
import '../lib/bridge.dart';
import '../lib/glass.dart';
import '../lib/main.dart';
import '../lib/workspace_visuals.dart';

void main() {
  for (final dark in [false, true]) {
    test('导航、宿主控件、对话框和文件列表采用同一配色，dark=$dark', () {
      final palette = WorkspacePalette(dark);
      final theme = AppTheme.create(dark);
      final colors = theme.colorScheme;
      expect(theme.primaryColor, palette.accent);
      expect(colors.primary, palette.accent);
      expect(colors.onPrimary, palette.onAccent);
      expect(colors.onSurface, palette.ink);
      expect(colors.onSurfaceVariant, palette.muted);
      expect(colors.surface, palette.sheet);
      expect(colors.outlineVariant, palette.outline);
      expect(GlassBackground.colourFor(dark), palette.canvas);
      expect(GlassBackground.systemBarsFor(dark).systemNavigationBarColor,
          palette.canvas);
      expect(theme.dialogTheme.backgroundColor, palette.panel);
      expect(theme.popupMenuTheme.color, palette.panel);
      expect(theme.inputDecorationTheme.fillColor, palette.field);
      expect(theme.dividerTheme.color, palette.hairline);
      expect(theme.switchTheme.thumbColor!.resolve({WidgetState.selected}),
          palette.accent);
      expect(theme.tabBarTheme.labelColor, palette.accent);
      expect(theme.chipTheme.secondarySelectedColor, colors.primaryContainer);
      expect(theme.chipTheme.selectedColor, colors.primaryContainer);
      expect(theme.chipTheme.labelStyle?.fontFamily, 'sans-serif');
      expect(theme.chipTheme.secondaryLabelStyle?.fontFamily, 'sans-serif');
      final segments = theme.segmentedButtonTheme.style!;
      expect(segments.backgroundColor!.resolve({WidgetState.selected}),
          colors.primaryContainer);
      expect(segments.foregroundColor!.resolve({WidgetState.selected}),
          colors.onPrimaryContainer);
      expect(theme.textSelectionTheme.cursorColor, palette.accent);
    });

    test('提示与操作在各层背景上可读，dark=$dark', () {
      final scheme = AppTheme.create(dark).colorScheme;
      void check(Color foreground, Color background) {
        final fg = foreground.computeLuminance();
        final bg = background.computeLuminance();
        expect((math.max(fg, bg) + .05) / (math.min(fg, bg) + .05),
            greaterThanOrEqualTo(4.5), reason: '$foreground on $background');
      }

      for (final surface in [
        scheme.surfaceContainerLowest, scheme.surface, scheme.surfaceContainer,
        scheme.surfaceContainerLow, scheme.surfaceContainerHigh,
        scheme.surfaceContainerHighest,
      ]) {
        for (final text in [
          scheme.primary, scheme.onSurfaceVariant, scheme.tertiary,
          AppTheme.successFor(dark), AppTheme.warningFor(dark), scheme.error,
        ]) {
          check(text, surface);
        }
      }
      check(scheme.onError, scheme.error);
      check(scheme.onInverseSurface, scheme.inverseSurface);
      check(scheme.inversePrimary, scheme.inverseSurface);
    });

    test('文件页按钮、状态和日期的文字对比度 ≥ 4.5:1，dark=$dark', () {
      final palette = WorkspacePalette(dark);
      void check(Color foreground, Color background) {
        final fg = foreground.computeLuminance();
        final bg = background.computeLuminance();
        expect((math.max(fg, bg) + .05) / (math.min(fg, bg) + .05),
            greaterThanOrEqualTo(4.5), reason: '$foreground on $background');
      }

      for (final color in palette.actionGradient.colors) {
        check(palette.onAccent, color);
      }
      for (final background in [palette.sheet, palette.active]) {
        check(palette.ink, background);
        check(palette.muted, background);
        check(palette.date, background);
        check(palette.accent, background);
      }
    });

    testWidgets('任务页分辨三种引擎，文字对比度 ≥ 4.5:1，dark=$dark', (tester) async {
      const engines = {'Rhino': 'R', 'QuickJS': 'Q', 'Node': 'N'};
      await tester.pumpWidget(MaterialApp(
        theme: AppTheme.create(dark),
        home: Scaffold(
          body: Row(children: [
            for (final name in engines.keys) TaskEngineBadge(engine: name),
          ]),
        ),
      ));
      for (final entry in engines.entries) {
        final badge = find.bySemanticsLabel(entry.key);
        final avatar = tester.widget<CircleAvatar>(
            find.descendant(of: badge, matching: find.byType(CircleAvatar)));
        expect(find.descendant(of: badge, matching: find.text(entry.value)),
            findsOneWidget);
        final fg = avatar.foregroundColor!.computeLuminance();
        final bg = avatar.backgroundColor!.computeLuminance();
        expect((math.max(fg, bg) + .05) / (math.min(fg, bg) + .05),
            greaterThanOrEqualTo(4.5), reason: entry.key);
      }
    });

    testWidgets('抽屉标题和副标题在渐变两端的对比度 ≥ 4.5:1，dark=$dark', (tester) async {
      final messenger = tester.binding.defaultBinaryMessenger;
      messenger.setMockDecodedMessageHandler<String>(
        LocalBridge.channel, (_) async => '{"ok":true,"data":{}}',
      );
      addTearDown(() {
        messenger.setMockDecodedMessageHandler<String>(LocalBridge.channel, null);
      });
      final theme = AppTheme.create(dark);
      await tester.pumpWidget(MaterialApp(
        theme: theme,
        home: Scaffold(
          body: ServiceDrawer(
            active: false,
            root: '',
            onTheme: (_) {},
            openWorkspace: () {},
            onTab: (_) {},
            openPage: (_) {},
          ),
        ),
      ));
      // An inactive drawer keeps placeholder spinners until device data arrives.
      await tester.pump();
      final header = find.byKey(const ValueKey('drawer-header'));
      final drawer = Theme.of(tester.element(header));
      expect(drawer.colorScheme.primary, theme.colorScheme.primary);
      expect(drawer.switchTheme, theme.switchTheme);
      final box = tester.widget<Container>(header).decoration! as BoxDecoration;
      final gradient = box.gradient!;
      for (final label in ['AI.js Pro', '脚本工作区']) {
        final text = tester.widget<Text>(
          find.descendant(of: header, matching: find.text(label)),
        );
        final foreground = text.style!.color!;
        for (final background in gradient.colors) {
          final fg = Color.alphaBlend(foreground, background).computeLuminance();
          final bg = background.computeLuminance();
          final contrast = (math.max(fg, bg) + .05) / (math.min(fg, bg) + .05);
          expect(contrast, greaterThanOrEqualTo(4.5), reason: label);
        }
      }
    });
  }

  test('文件管理的遮罩跟随明暗主题', () {
    final browser = File('lib/browser.dart').readAsStringSync();
    expect(browser.contains('brightness == Brightness.dark'), isTrue,
        reason: 'C2 遮罩必须按主题取色');
    expect(browser.contains('Colors.white.withValues(alpha: .08)'), isTrue);
  });
}
