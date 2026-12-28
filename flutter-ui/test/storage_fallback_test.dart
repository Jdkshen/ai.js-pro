import 'dart:convert';

import 'package:flutter/material.dart';
import 'package:flutter_test/flutter_test.dart';

import '../lib/bridge.dart';
import '../lib/glass.dart';
import '../lib/main.dart';

const _external = '/sdcard/脚本';
const _private = '/data/user/10/com.jdkshen.aijspro/files/scripts';
const _unreadable = '无法读取目录：脚本';

void main() {
  TestWidgetsFlutterBinding.ensureInitialized();
  final messenger =
      TestDefaultBinaryMessengerBinding.instance.defaultBinaryMessenger;
  late String root, listError;
  late bool saveConfirmed;
  late int permissions;
  late List<Map<String, dynamic>> writes;
  late List<String> changes;

  setUp(() {
    GlassRefraction.preference = false;
    root = _external;
    listError = _unreadable;
    saveConfirmed = true;
    permissions = 0;
    writes = [];
    changes = [];
    messenger.setMockDecodedMessageHandler<String>(LocalBridge.channel, (
      message,
    ) async {
      final request = jsonDecode(message!) as Map<String, dynamic>;
      final args = request['args'] as Map<String, dynamic>? ?? {};
      final Object? data;
      switch (request['method']) {
        case 'list':
          return jsonEncode({'ok': false, 'message': listError});
        case 'storagePermission':
          permissions++;
          data = true;
        case 'scriptsRoot':
          final write =
              args.containsKey('workspace') || args.containsKey('path');
          if (write) {
            writes.add(args);
            if (saveConfirmed) {
              root = args['workspace'] == 'previous' ? _external : _private;
            }
          }
          data = {
            'path': root,
            'privateWorkspace': root == _private,
            if (root == _private) 'previousRoot': _external,
            'saved': write && saveConfirmed,
          };
        case 'fileClipboard':
          data = {'paths': []};
        case 'sampleLibrary':
          data = [];
        case 'runtimePreferences':
          data = {
            'stableMode': false,
            'consoleMaxLogCount': 1000,
            'logMaxFileSize': 1024,
            'logMaxBackups': 5,
            'consoleInitialReadFileSize': 256,
          };
        case 'editorSettings':
          data = {'textSize': 14};
        case 'updateSource':
          data = {'url': ''};
        default:
          data = {};
      }
      return jsonEncode({'ok': true, 'data': data});
    });
  });

  tearDown(() {
    messenger.setMockDecodedMessageHandler<String>(LocalBridge.channel, null);
    GlassRefraction.reset();
  });

  Future<void> mount(WidgetTester tester, Widget page) async {
    await tester.binding.setSurfaceSize(const Size(360, 740));
    addTearDown(() => tester.binding.setSurfaceSize(null));
    addTearDown(() => tester.pumpWidget(const SizedBox()));
    await tester.pumpWidget(MaterialApp(home: Scaffold(body: page)));
    await tester.pumpAndSettle();
  }

  Future<void> browser(WidgetTester tester, {bool sample = false}) async {
    await mount(
      tester,
      FileBrowser(
        root: sample ? '/samples' : _external,
        title: sample ? '示例文件' : '脚本',
        readOnly: sample,
        revision: 0,
        onRootChanged: changes.add,
      ),
    );
    expect(find.textContaining(listError), findsOneWidget);
  }

  Future<void> tap(WidgetTester tester, String label) async {
    final action = find.text(label);
    await tester.ensureVisible(action);
    await tester.pumpAndSettle();
    await tester.tap(action);
    await tester.pumpAndSettle();
  }

  testWidgets('共享目录不可读时可申请权限，切换到专属目录需单独确认', (tester) async {
    await browser(tester);
    expect(find.text('应用专属目录'), findsOneWidget);
    expect(permissions, 0);
    await tap(tester, '申请存储权限');
    expect(permissions, 1);
    expect(writes, isEmpty);
    expect(changes, isEmpty);

    await tap(tester, '应用专属目录');
    await tap(tester, '取消');
    expect(writes, isEmpty);
    expect(changes, isEmpty);

    await tap(tester, '应用专属目录');
    expect(writes, isEmpty);
    await tap(tester, '切换目录');
    expect(writes, [
      {'workspace': 'private', 'expectedRoot': _external},
    ]);
    expect(changes, [_private]);
    expect(permissions, 1);
  });

  testWidgets('宿主没有确认保存时不通知父页切换目录', (tester) async {
    saveConfirmed = false;
    await browser(tester);
    await tap(tester, '应用专属目录');
    await tap(tester, '切换目录');
    expect(writes, hasLength(1));
    expect(changes, isEmpty);
    expect(permissions, 0);
  });

  testWidgets('专属目录读取失败时不再要求共享存储权限', (tester) async {
    await mount(
      tester,
      FileBrowser(
        root: _private,
        title: '脚本',
        privateWorkspace: true,
        revision: 0,
        onRootChanged: changes.add,
      ),
    );
    expect(find.textContaining(listError), findsOneWidget);
    expect(find.text('申请存储权限'), findsNothing);
    expect(find.text('应用专属目录'), findsNothing);
    expect(writes, isEmpty);
  });

  for (final sample in [true, false]) {
    testWidgets(sample ? '内置示例不可读不引导切换脚本目录' : '正则表达式错误不引导申请权限', (tester) async {
      if (!sample) listError = '正则表达式无效，请修改搜索内容';
      await browser(tester, sample: sample);
      expect(find.text('申请存储权限'), findsNothing);
      expect(find.text('应用专属目录'), findsNothing);
      expect(permissions, 0);
      expect(writes, isEmpty);
    });
  }

  testWidgets('设置页确认恢复上一脚本目录时校验当前专属路径', (tester) async {
    root = _private;
    await mount(tester, GeneralSettingsPage(root: root, onTheme: (_) {}));
    await tap(tester, '恢复原目录');
    expect(writes, isEmpty);
    await tap(tester, '切换目录');
    expect(writes, [
      {'workspace': 'previous', 'expectedRoot': _private},
    ]);
    expect(find.text(_external), findsOneWidget);
    expect(permissions, 0);
  });
}
