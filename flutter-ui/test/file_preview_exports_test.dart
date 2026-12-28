import 'dart:convert';

import 'package:flutter/material.dart';
import 'package:flutter_test/flutter_test.dart';

import '../lib/bridge.dart';
import '../lib/main.dart';

void mockBridge(Object? Function(String, Map) handler) {
  final messenger =
      TestDefaultBinaryMessengerBinding.instance.defaultBinaryMessenger;
  messenger.setMockDecodedMessageHandler<String>(LocalBridge.channel, (
    payload,
  ) async {
    final request = jsonDecode(payload!) as Map;
    return jsonEncode({
      'ok': true,
      'data': handler(request['method'] as String, request['args'] as Map),
    });
  });
  addTearDown(
    () => messenger.setMockDecodedMessageHandler<String>(
      LocalBridge.channel,
      null,
    ),
  );
}

void main() {
  test(
    'UTF-8 and CRLF windows concatenate without dropped or repeated bytes',
    () {
      const step = 16384;
      for (final split in ['🙂', '中', '\r\n', '\ufeff']) {
        for (int tail = 0; tail < utf8.encode(split).length; tail++) {
          final source = 'x' * (step - tail) + split + '最后一行';
          final bytes = utf8.encode(source);
          final first = decodePreviewWindow(bytes.sublist(0, step + 3), 0);
          final last = decodePreviewWindow(bytes.sublist(step - 1), step);
          expect(first + last, source);
          if (tail != 0) expect(first.endsWith(split), isTrue);
        }
      }
    },
  );

  for (final dark in [false, true]) {
    testWidgets('large text opens read-only, jumps and returns (dark=$dark)', (
      tester,
    ) async {
      await tester.binding.setSurfaceSize(const Size(320, 580));
      addTearDown(() => tester.binding.setSurfaceSize(null));
      final offsets = <int>[];
      mockBridge((method, args) {
        if (method == 'list')
          return [
            {
              'path': '/scripts/demo.log',
              'name': 'demo.log',
              'size': 1048576,
              'directory': false,
            },
          ];
        if (method == 'previewFilePage') {
          offsets.add(args['offset'] as int);
          if (offsets.length > 1) expect(args['version'], 'v1');
          return {
            'version': 'v1',
            'size': 1048576,
            'bytes': base64Encode(
              utf8.encode(offsets.length == 1 ? 'x' * 16387 : 'x最后一页'),
            ),
          };
        }
        return method == 'fileClipboard' ? {'paths': []} : {};
      });
      await tester.pumpWidget(
        MaterialApp(
          theme: dark ? ThemeData.dark() : ThemeData.light(),
          home: const Scaffold(
            body: FileBrowser(root: '/scripts', title: '脚本', revision: 0),
          ),
        ),
      );
      await tester.pumpAndSettle();
      await tester.tap(find.text('demo.log'));
      await tester.pumpAndSettle();
      expect(find.text('编辑完整文件'), findsOneWidget);
      expect(find.text('保存'), findsNothing);
      await tester.tap(find.text('第 1 / 64 页'));
      await tester.pumpAndSettle();
      await tester.enterText(find.byType(TextFormField), '64');
      await tester.tap(find.text('跳转'));
      await tester.pumpAndSettle();
      expect(offsets, [0, 63 * 16384]);
      expect(find.text('最后一页'), findsOneWidget);
      await tester.pageBack();
      await tester.pumpAndSettle();
      expect(find.text('demo.log'), findsOneWidget);
      expect(tester.takeException(), isNull);
    });
  }

  testWidgets('failed text switch keeps the current hex page', (tester) async {
    final requests = <int>[];
    mockBridge((method, args) {
      final start = args['offset'] as int;
      requests.add(start);
      final bytes = List<int>.filled(1024, 0)..[512] = 65;
      return {
        'version': 'binary',
        'size': bytes.length,
        'bytes': base64Encode(bytes.sublist(start)),
      };
    });
    await tester.pumpWidget(
      const MaterialApp(home: FilePreviewPage(path: '/scripts/blob')),
    );
    await tester.pumpAndSettle();
    await tester.tap(find.byTooltip('下一页'));
    await tester.pumpAndSettle();
    expect(find.textContaining('00000200  41 00'), findsOneWidget);
    await tester.tap(find.text('切换文本'));
    await tester.pumpAndSettle();
    expect(requests, [0, 512, 0]);
    expect(find.text('第 2 / 2 页'), findsOneWidget);
    expect(find.textContaining('00000200  41 00'), findsOneWidget);
  });

  testWidgets('large type leaves room for the file name and retry', (tester) async {
    await tester.binding.setSurfaceSize(const Size(260, 340));
    addTearDown(() => tester.binding.setSurfaceSize(null));
    var failed = true;
    mockBridge((_, _) => failed
        ? {'bytes': '!'}
        : {'version': 'text', 'size': 2, 'bytes': base64Encode([65, 66])});
    await tester.pumpWidget(MaterialApp(
      theme: ThemeData.dark(),
      home: const MediaQuery(
        data: MediaQueryData(size: Size(260, 340), textScaler: TextScaler.linear(1.5)),
        child: FilePreviewPage(path: '/scripts/文件预览与错误处理测试.log', allowEdit: true),
      ),
    ));
    await tester.pumpAndSettle();
    expect(tester.takeException(), isNull);
    expect(find.byTooltip('编辑完整文件'), findsOneWidget);
    failed = false;
    await tester.ensureVisible(find.text('从头重新读取'));
    await tester.tap(find.text('从头重新读取'));
    await tester.pumpAndSettle();
    expect(find.text('AB'), findsOneWidget);
    expect(tester.takeException(), isNull);
  });

  testWidgets('binary falls back to hex with offset and no editor', (
    tester,
  ) async {
    mockBridge(
      (method, args) => {
        'version': 'b1',
        'size': 4,
        'bytes': base64Encode([0, 1, 65, 255]),
      },
    );
    await tester.pumpWidget(
      const MaterialApp(home: FilePreviewPage(path: '/scripts/blob')),
    );
    await tester.pumpAndSettle();
    expect(find.textContaining('00 01 41 ff'), findsOneWidget);
    expect(find.text('编辑完整文件'), findsNothing);
    expect(tester.takeException(), isNull);
  });

  testWidgets(
    'trial archive and restore bind project, id and hash, final cannot be archived',
    (tester) async {
      var archived = false;
      var stage = 'trial';
      final actions = <String>[];
      mockBridge((method, args) {
        expect(args['path'], '/proj');
        if (method == 'projectBuildUpdate') {
          expect(args['id'], '123');
          expect(args['expectedSha256'], 'hash');
          expect(args['expectedArchived'], archived);
          expect(args['expectedStage'], stage);
          actions.add(args['action'] as String);
          archived = args['action'] == 'archive';
          if (args['action'] == 'final') stage = 'final';
          return {};
        }
        expect(method, 'projectBuildList');
        return [
          {
            'projectPath': '/proj',
            'id': '123',
            'path': '/out.apk',
            'packageName': 'demo.project',
            'releaseStage': stage,
            'sha256': 'hash',
            'archived': archived,
          },
          {
            'projectPath': '/other',
            'id': 'other',
            'packageName': 'other.project',
          },
        ];
      });
      await tester.pumpWidget(
        const MaterialApp(home: ApkExportsPage(path: '/proj')),
      );
      await tester.pumpAndSettle();
      expect(find.text('other.project'), findsNothing);
      Future<void> tap(String name) async {
        await tester.tap(find.text(name).last);
        await tester.pumpAndSettle();
      }

      await tap('demo.project');
      await tap('归档试包');
      expect(find.text('demo.project'), findsNothing);
      await tap('未归档');
      await tap('已归档');
      await tap('demo.project');
      await tap('恢复试包');
      await tap('已归档');
      await tap('未归档');
      await tap('demo.project');
      await tap('标记正式包');
      expect(find.text('归档试包'), findsNothing);
      expect(actions, ['archive', 'restore', 'final']);
      expect(tester.takeException(), isNull);
    },
  );

  testWidgets(
    'installation is pending until confirmed and cancel targets its exact id',
    (tester) async {
      var pending = true;
      mockBridge((method, args) {
        if (method == 'projectBuildCancelInstall') {
          expect(args, {
            'id': 'b1',
            'path': '/demo',
            'installationId': 'install-1',
          });
          pending = false;
          return {'cancelled': true};
        }
        expect(method, 'projectBuildList');
        return [
          {
            'id': 'b1',
            'projectPath': '/demo',
            'packageName': 'app.demo',
            'releaseStage': 'trial',
            'installation': {
              'installationId': 'install-1',
              'pending': pending,
              'status': pending ? 'waiting_confirmation' : 'cancelled',
            },
          },
        ];
      });
      await tester.pumpWidget(
        const MaterialApp(home: ApkExportsPage(path: '/demo')),
      );
      await tester.pumpAndSettle();
      await tester.tap(find.text('app.demo'));
      await tester.pumpAndSettle();
      expect(find.textContaining('等待系统确认'), findsOneWidget);
      expect(find.textContaining('系统已确认安装成功'), findsNothing);
      await tester.tap(find.text('取消安装'));
      await tester.pumpAndSettle();
      expect(find.textContaining('已取消安装'), findsOneWidget);
      expect(find.text('取消安装'), findsNothing);
    },
  );

  for (final online in [false, true]) {
    testWidgets('web build sends exactly one source (online=$online)', (
      tester,
    ) async {
      await tester.binding.setSurfaceSize(const Size(390, 800));
      addTearDown(() => tester.binding.setSurfaceSize(null));
      final builds = <Map>[];
      mockBridge((method, args) {
        if (method == 'projectBuildList') return [];
        expect(method, 'projectBuild');
        builds.add(args);
        return {'id': 'job', 'projectPath': '/proj', 'status': 'success'};
      });
      await tester.pumpWidget(
        const MaterialApp(
          home: ApkExportsPage(path: '/proj', html: 'dashboard.html'),
        ),
      );
      await tester.pumpAndSettle();
      if (online) {
        await tester.tap(find.text('使用 HTTPS 地址'));
        await tester.pumpAndSettle();
        await tester.enterText(
          find.byKey(const ValueKey('web-url')),
          'http://example.com/',
        );
      }
      await tester.enterText(find.byKey(const ValueKey('web-label')), '仪表盘');
      await tester.enterText(
        find.byKey(const ValueKey('web-package')),
        'com.demo.web',
      );
      await tester.tap(find.text('生成 APK'));
      await tester.pumpAndSettle();
      if (online) {
        expect(builds, isEmpty);
        await tester.enterText(
          find.byKey(const ValueKey('web-url')),
          'https://example.com/',
        );
        await tester.tap(find.text('生成 APK'));
        await tester.pumpAndSettle();
      }
      expect(builds.single, {
        'path': '/proj',
        'releaseStage': 'trial',
        'web': {
          'packageName': 'com.demo.web',
          'name': '仪表盘',
          'versionCode': 1,
          if (online)
            'url': 'https://example.com/'
          else
            'file': 'dashboard.html',
        },
      });
      expect(tester.takeException(), isNull);
    });
  }
}
