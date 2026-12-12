import 'dart:convert';

import 'package:flutter/material.dart';
import 'package:flutter_test/flutter_test.dart';

import '../lib/app_theme.dart';
import '../lib/bridge.dart';
import '../lib/glass.dart';
import '../lib/main.dart';

void main() {
  testWidgets('project actions stay grouped and scroll above the safe area', (
    tester,
  ) async {
    tester.view.devicePixelRatio = 1;
    tester.view.physicalSize = const Size(320, 520);
    tester.view.padding = const FakeViewPadding(bottom: 24);
    addTearDown(tester.view.resetDevicePixelRatio);
    addTearDown(tester.view.resetPhysicalSize);
    addTearDown(tester.view.resetPadding);

    final messenger =
        TestDefaultBinaryMessengerBinding.instance.defaultBinaryMessenger;
    messenger.setMockDecodedMessageHandler<String>(LocalBridge.channel, (
      message,
    ) async {
      final request = jsonDecode(message!) as Map;
      final data = switch (request['method']) {
        'list' => [
          {
            'name': 'demo-project',
            'path': '/scripts/demo-project',
            'directory': true,
            'project': true,
            'size': 0,
            'modified': 0,
          },
        ],
        'fileClipboard' => {'paths': []},
        _ => {},
      };
      return jsonEncode({'ok': true, 'data': data});
    });
    addTearDown(
      () => messenger.setMockDecodedMessageHandler<String>(
        LocalBridge.channel,
        null,
      ),
    );

    await tester.pumpWidget(
      MaterialApp(
        theme: AppTheme.create(true),
        home: const Scaffold(
          body: FileBrowser(root: '/scripts', title: '脚本', revision: 0),
        ),
      ),
    );
    await tester.pumpAndSettle();
    await tester.tap(find.byTooltip('更多操作：demo-project'));
    await tester.pumpAndSettle();

    final deleteLabel = find.text('删除');
    final sheet = find.ancestor(
      of: deleteLabel,
      matching: find.byWidgetPredicate(
        (widget) =>
            widget is Material &&
            widget.color == GlassStyle.panelColor(true) &&
            widget.clipBehavior == Clip.antiAlias,
      ),
    );
    expect(sheet, findsOneWidget);
    final entries = find.descendant(
      of: sheet,
      matching: find.byWidgetPredicate(
        (widget) => widget is Divider || widget is ListTile,
      ),
    );
    expect(
      entries.evaluate().map((element) {
        final widget = element.widget;
        return widget is Divider
            ? '|'
            : ((widget as ListTile).title as Text).data;
      }),
      [
        '打开文件夹',
        '运行项目',
        '打开工作区',
        '终端',
        '项目配置与打包',
        '|',
        '复制',
        '剪切',
        '重命名',
        '压缩并发送文件夹',
        '|',
        '复制路径',
        '文件详情',
        '|',
        '删除',
      ],
    );
    expect(
      tester.widget<Text>(deleteLabel).style?.color,
      Theme.of(tester.element(deleteLabel)).colorScheme.error,
    );

    final bounds = tester.getRect(sheet);
    expect(bounds.left, greaterThan(0));
    expect(bounds.right, lessThan(320));
    expect(bounds.bottom, lessThanOrEqualTo(520 - 24));
    expect(bounds.height, lessThan(520 * .8));
    expect(deleteLabel.hitTestable(), findsNothing);
    final scroll = find.descendant(
      of: sheet,
      matching: find.byType(SingleChildScrollView),
    );
    await tester.drag(scroll, const Offset(0, -520));
    await tester.pumpAndSettle();
    expect(deleteLabel.hitTestable(), findsOneWidget);
    expect(tester.getRect(deleteLabel).bottom, lessThanOrEqualTo(bounds.bottom));
    expect(tester.takeException(), isNull);
    await tester.pumpWidget(const SizedBox());
  });
}
