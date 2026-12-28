import 'dart:convert';

import 'package:flutter/material.dart';
import 'package:flutter_test/flutter_test.dart';

import '../lib/bridge.dart';
import '../lib/main.dart';
import '../lib/app_theme.dart';

void main() {
  final messenger = TestWidgetsFlutterBinding.ensureInitialized().defaultBinaryMessenger;
  late List<Map<String, dynamic>> calls;
  late Map<String, dynamic> item;
  late bool conflict;

  setUp(() {
    conflict = false;
    calls = [];
    item = <String, dynamic>{
      'workspaceId': 'w1',
      'targetPath': '/scripts/听海',
      'updatedAt': 1700000000000,
      'state': 'OPEN',
      'changedFiles': 1,
      'stagedRevision': 'rev1',
      'hasBackup': false,
      'changedPaths': ['main.js'],
    };
    messenger.setMockDecodedMessageHandler<String>(LocalBridge.channel, (msg) async {
      final input = jsonDecode(msg!) as Map<String, dynamic>;
      final args = input['args'] as Map<String, dynamic>;
      calls.add(args);
      String ok(Map result) => jsonEncode({'ok': true, 'data': result});
      if (input['method'] == 'mcpState') return ok({'running': false});
      if (input['method'] == 'mcpSkillLibrary') {
        switch (args['action']) {
          case 'list':
            return ok({
              'items': [
                {'source': 'builtin', 'name': '内置例子', 'description': '脚本操作', 'engines': 'Rhino', 'version': 'dev-1849'},
                {'source': 'personal', 'name': '个人笔记', 'engines': 'QuickJS'},
              ],
            });
          case 'read':
            return ok({'name': args['name'], 'text': '# 操作说明', 'sha256': 'abc'});
          default:
            return ok({'ok': true});
        }
      }
      expect(input['method'], 'mcpWorkspaceReview');
      switch (args['action']) {
        case 'list':
          return ok({
            'items': [
              item,
              {...item, 'workspaceId': 'gone', 'state': 'ROLLED_BACK', 'discarded': true},
            ],
          });
        case 'diff':
          final next = args['cursor'] != null;
          return ok({
            'workspaceId': 'w1',
            'stagedRevision': item['stagedRevision'],
            'truncated': !next,
            if (!next) 'nextCursor': 'rev1:0:3:5',
            'files': [
              {
                'path': 'main.js',
                'kind': 'modified',
                'additions': 1,
                'deletions': 1,
                'precise': true,
                'lines': next
                    ? [
                        {
                          'kind': 'add',
                          'newLine': 1500,
                          'text': '内容${"文" * 400}结尾',
                          'eol': '\r\n',
                        },
                      ]
                    : [
                        {'kind': 'hunk', 'text': '@@ -1500,1 +1500,1 @@'},
                        {'kind': 'remove', 'text': '旧内容', 'oldLine': 1500, 'eol': ''},
                        {'kind': 'add', 'newLine': 1500, 'text': '新的', 'continued': true},
                      ],
              },
            ],
          });
        case 'apply':
          if (conflict) {
            item['stagedRevision'] = 'rev2';
            return jsonEncode({'ok': false, 'error': 'STAGED_REVISION_CONFLICT'});
          }
          item['state'] = 'APPLIED';
          item['hasBackup'] = true;
        case 'rollback':
          item['state'] = 'ROLLED_BACK';
        case 'discard':
          item['state'] = 'ROLLED_BACK';
          item['discarded'] = true;
        case 'cancel':
          item['state'] = 'OPEN';
        default:
          fail('unexpected request $args');
      }
      return ok(item);
    });
  });
  tearDown(() => messenger.setMockDecodedMessageHandler<String>(LocalBridge.channel, null));

  Future<void> tap(WidgetTester tester, Finder target) async {
    await tester.ensureVisible(target.last);
    await tester.pumpAndSettle();
    await tester.tap(target.last);
    await tester.pumpAndSettle();
  }

  Future<void> open(WidgetTester tester, {bool dark = false}) async {
    tester.view.physicalSize = const Size(320, 720);
    tester.view.devicePixelRatio = 1;
    addTearDown(tester.view.resetPhysicalSize);
    addTearDown(tester.view.resetDevicePixelRatio);
    await tester.pumpWidget(
      MaterialApp(
        theme: AppTheme.create(dark),
        home: const Scaffold(body: McpTestPage(active: true)),
      ),
    );
    await tester.pumpAndSettle();
    expect(find.text('待审 1 个文件'), findsOneWidget);
    await tap(tester, find.text('代码改动'));
    await tap(tester, find.text('听海'));
  }

  testWidgets('离线查看暂存，长行合并、横滑、折叠和翻页，写入与历史回退均使用审阅版本', (tester) async {
    await open(tester);
    expect(find.text('第 1500 行'), findsOneWidget);
    expect(find.textContaining('省略 1499 行'), findsOneWidget);
    expect(find.text('文件末尾无换行'), findsOneWidget);
    expect(
      tester.widget<FilledButton>(find.byKey(const ValueKey('review-apply'))).onPressed,
      isNull,
    );
    await tap(tester, find.text('main.js'));
    expect(find.text('旧内容'), findsNothing);
    await tap(tester, find.byTooltip('全部展开'));
    await tap(tester, find.text('继续读取改动'));
    expect(calls.last['expectedStagedRevision'], 'rev1');
    expect(calls.last['cursor'], 'rev1:0:3:5');
    await tap(tester, find.textContaining('展开长行'));
    expect(find.textContaining('新的内容'), findsOneWidget);
    expect(find.textContaining('结尾'), findsOneWidget);
    expect(find.text('CRLF'), findsOneWidget);
    await tap(tester, find.byTooltip('自动换行'));
    await tap(tester, find.byTooltip('全屏差异'));
    expect(find.byKey(const ValueKey('review-apply')), findsNothing);
    await tap(tester, find.byTooltip('退出全屏'));
    await tap(tester, find.byKey(const ValueKey('review-apply')));
    await tap(tester, find.text('应用改动'));
    expect(calls.singleWhere((a) => a['action'] == 'apply')['expectedStagedRevision'], 'rev1');
    await tap(tester, find.text('应用历史'));
    expect(find.text('备份可用'), findsOneWidget);
    await tap(tester, find.text('听海'));
    await tap(tester, find.text('继续读取改动'));
    await tap(tester, find.byKey(const ValueKey('review-rollback')));
    await tap(tester, find.text('回退改动'));
    expect(calls.singleWhere((a) => a['action'] == 'rollback')['expectedStagedRevision'], 'rev1');
    expect(tester.takeException(), isNull);
  });

  testWidgets('冲突不能重发旧版本，重新审阅后方能提交', (tester) async {
    conflict = true;
    await open(tester, dark: true);
    await tap(tester, find.text('继续读取改动'));
    await tap(tester, find.byKey(const ValueKey('review-apply')));
    await tap(tester, find.text('应用改动'));
    expect(find.byKey(const ValueKey('review-apply')), findsNothing);
    await tap(tester, find.text('重新查看改动'));
    expect(calls.last['expectedStagedRevision'], 'rev2');
    expect(calls.where((a) => a['action'] == 'apply'), hasLength(1));
    await tester.pageBack();
    await tester.pumpAndSettle();
    expect(calls.where((a) => a['action'] == 'discard'), isEmpty);
  });

  testWidgets('取消确认与放弃暂存互相独立', (tester) async {
    item['state'] = 'PENDING_APPROVAL';
    await open(tester);
    await tap(tester, find.text('继续读取改动'));
    await tap(tester, find.byTooltip('更多操作'));
    await tap(tester, find.text('取消申请并保留暂存'));
    await tap(tester, find.text('取消申请'));
    expect(calls.singleWhere((a) => a['action'] == 'cancel')['expectedStagedRevision'], 'rev1');
    await tap(tester, find.text('听海'));
    await tap(tester, find.text('继续读取改动'));
    await tap(tester, find.text('放弃暂存'));
    await tap(tester, find.text('放弃暂存'));
    expect(calls.singleWhere((a) => a['action'] == 'discard')['expectedStagedRevision'], 'rev1');
    expect(find.text('暂无待审阅的改动'), findsOneWidget);
    await tap(tester, find.text('应用历史'));
    expect(find.text('暂无应用历史'), findsOneWidget);
  });

  testWidgets('内置技能展示版本且可按版本查询', (tester) async {
    await tester.pumpWidget(const MaterialApp(home: McpSkillLibraryPage()));
    await tester.pumpAndSettle();
    expect(find.textContaining('内置 dev-1849'), findsOneWidget);
    await tester.enterText(find.byType(TextField), 'dev-1849');
    await tester.pumpAndSettle();
    expect(find.text('内置例子'), findsOneWidget);
    expect(find.text('个人笔记'), findsNothing);
  });

  testWidgets('内置技能只读，另存副本不覆盖内置，个人技能编辑和删除均绑定摘要', (tester) async {
    await tester.pumpWidget(
      MaterialApp(theme: AppTheme.create(true), home: const McpSkillLibraryPage()),
    );
    await tester.pumpAndSettle();
    await tap(tester, find.text('内置例子'));
    expect(tester.widget<TextField>(find.byType(TextField)).readOnly, isTrue);
    expect(find.text('保存'), findsNothing);
    await tap(tester, find.text('另存为个人技能'));
    await tester.enterText(find.byType(TextField).first, '有 空格');
    await tap(tester, find.text('保存'));
    expect(calls.where((a) => a['action'] == 'save'), isEmpty);
    await tester.enterText(find.byType(TextField).first, '测试副本');
    await tap(tester, find.text('保存'));
    expect(calls.singleWhere((a) => a['action'] == 'save'), {
      'action': 'save',
      'name': '测试副本',
      'text': '# 操作说明',
    });
    await tap(tester, find.text('个人'));
    await tap(tester, find.text('个人笔记'));
    await tester.enterText(find.byType(TextField), '修改过的说明');
    await tap(tester, find.text('保存'));
    expect(calls.lastWhere((a) => a['action'] == 'save')['expectedSha256'], 'abc');
    await tap(tester, find.text('个人笔记'));
    await tap(tester, find.byTooltip('删除个人技能'));
    await tap(tester, find.text('删除'));
    expect(calls.singleWhere((a) => a['action'] == 'delete')['expectedSha256'], 'abc');
  });
}
