import 'dart:async';
import 'dart:convert';

import 'package:flutter/material.dart';
import 'package:flutter/services.dart';
import 'package:flutter_test/flutter_test.dart';

import '../lib/bridge.dart';
import '../lib/main.dart';

const frame =
    'iVBORw0KGgoAAAANSUhEUgAAAFAAAAAwCAYAAACG5f33AAAAb0lEQVR4nO3QMQ3AMBDAwEdXEMEUzi2HZogs3eDdunnWfvW/uT1QDyBAgOkAAgSYDiBAgOkAAgSYDiBAgOkAAgSYDiBAgOkAAgSYDiBAgOkAAgSYDiBAgOkAAgSYDiBAgOkAAgSYDiBAgOkArjPAD1SGhuEmIPVLAAAAAElFTkSuQmCC';

void main() {
  TestWidgetsFlutterBinding.ensureInitialized();
  final messenger =
      TestDefaultBinaryMessengerBinding.instance.defaultBinaryMessenger;

  tearDown(() {
    messenger.setMockDecodedMessageHandler<String>(LocalBridge.channel, null);
    messenger.setMockMethodCallHandler(SystemChannels.platform, null);
  });

  for (final vmos in [false, true]) {
    testWidgets('guest status gates controls and frame reads, vmos=$vmos', (
      tester,
    ) async {
      final calls = <String>[];
      messenger.setMockDecodedMessageHandler<String>(LocalBridge.channel, (
        message,
      ) async {
        final request = jsonDecode(message!);
        expect(
          request['method'],
          vmos ? 'androidVmosControl' : 'androidGuestVmControl',
        );
        final action = request['args']['action'] as String;
        calls.add(action);
        return jsonEncode({
          'ok': true,
          'data': action == 'screen'
              ? frame
              : {
                  'backend': vmos ? 'vmos' : 'internal',
                  'state': 'RUNNING',
                  'active': true,
                  'screenAvailable': true,
                  'preview': true,
                  'instanceId': 'vm1',
                  'sessionId': 's1',
                  'canPause': true,
                  'guestAppsAvailable': true,
                  'capabilities': {
                    'supportedActions': ['status', if (!vmos) 'stop'],
                    'manualConnection': vmos,
                    'sessionPinned': !vmos,
                    'incrementalPreview': false,
                    'guestAppManagement': false,
                  },
                },
        });
      });
      await tester.pumpWidget(
        MaterialApp(
          home: vmos
              ? const AndroidGuestVmPage.vmos()
              : const AndroidGuestVmPage(),
        ),
      );
      await tester.pumpAndSettle();
      expect(calls, ['status']);
      expect(find.text('暂停虚拟机'), findsNothing);
      expect(find.text('安装应用'), findsNothing);
      expect(find.text('应用权限'), findsNothing);
      expect(find.text('文件互传'), findsNothing);
      expect(find.text('小窗'), findsNothing);
      expect(find.text('等待 Android 画面'), findsNothing);
      expect(find.text(vmos ? '断开连接' : '停止虚拟机'), findsOneWidget);
      await tester.pumpWidget(const SizedBox());
    });
  }

  testWidgets('guest rejects a status that would drop session pinning', (
    tester,
  ) async {
    final calls = <String>[];
    messenger.setMockDecodedMessageHandler<String>(LocalBridge.channel, (
      message,
    ) async {
      final request = jsonDecode(message!);
      final action = request['args']['action'] as String;
      calls.add(action);
      return jsonEncode({
        'ok': true,
        'data': {
          'backend': 'internal',
          'state': 'RUNNING',
          'active': true,
          'screenAvailable': true,
          'instanceId': 'vm1',
          'sessionId': 's1',
          'capabilities': {
            'supportedActions': ['status', 'screenshot', 'key', 'stop'],
            'sessionPinned': false,
          },
        },
      });
    });
    await tester.pumpWidget(const MaterialApp(home: AndroidGuestVmPage()));
    await tester.pumpAndSettle();
    expect(calls, ['status']);
    expect(find.textContaining('无法确认虚拟机控制能力'), findsOneWidget);
    expect(find.text('停止虚拟机'), findsNothing);
    await tester.pumpWidget(const SizedBox());
  });

  testWidgets(
    'unavailable built-in runtime blocks VM actions without launching an installer',
    (tester) async {
      tester.view.physicalSize = const Size(320, 780);
      tester.view.devicePixelRatio = 1;
      addTearDown(tester.view.reset);
      var installed = false;
      final calls = <Map>[];
      messenger.setMockDecodedMessageHandler<String>(LocalBridge.channel, (
        message,
      ) async {
        final request = jsonDecode(message!);
        expect(request['method'], 'androidGuestVmControl');
        final args = request['args'] as Map;
        calls.add(args);
        return jsonEncode({
          'ok': true,
          'data': {
            'state': installed ? 'STOPPED' : 'NO_RUNTIME',
            'runtimeInstalled': installed,
            'imageInstalled': false,
            'legacyCount': 2,
            'imageDownloadUrl': 'https://example.org/legacy.zip',
            'imageRepairAvailable': true,
          },
        });
      });
      await tester.pumpWidget(
        MaterialApp(theme: ThemeData.dark(), home: const AndroidGuestVmPage()),
      );
      await tester.pumpAndSettle();
      expect(find.textContaining('2 份旧版磁盘'), findsOneWidget);
      expect(find.textContaining('共享系统内核'), findsOneWidget);
      expect(find.textContaining('只运行可信'), findsOneWidget);
      expect(find.textContaining('若需保留，请勿卸载'), findsOneWidget);
      expect(find.text('下载运行组件'), findsNothing);
      expect(find.text('启动虚拟机'), findsNothing);
      expect(find.textContaining('legacy.zip'), findsNothing);
      expect(
        tester
            .widget<FilledButton>(find.widgetWithText(FilledButton, '下载系统包'))
            .onPressed,
        isNull,
      );
      expect(
        tester
            .widget<OutlinedButton>(
              find.widgetWithText(OutlinedButton, '导入 .vrom'),
            )
            .onPressed,
        isNull,
      );
      expect(find.text('修复系统界面'), findsNothing);
      expect(calls, [
        {'action': 'status'},
      ]);
      expect(find.text('内置运行环境不可用'), findsOneWidget);
      tester.binding.handleAppLifecycleStateChanged(AppLifecycleState.inactive);
      installed = true;
      tester.binding.handleAppLifecycleStateChanged(AppLifecycleState.resumed);
      await tester.pumpAndSettle();
      expect(find.text('安装轻量运行组件'), findsNothing);
      expect(find.text('待创建实例'), findsOneWidget);
      expect(find.text('新建实例'), findsNothing);
      expect(find.text('导入 .vrom'), findsOneWidget);
      expect(find.text('下载系统包'), findsOneWidget);
      expect(find.text('启动虚拟机'), findsNothing);
      expect(tester.takeException(), isNull);
    },
  );

  testWidgets(
    'system package download verifies the instance and prevents duplicate downloads',
    (tester) async {
      final ops = <Map>[];
      String? id;
      var state = 'NO_IMAGE';
      messenger.setMockDecodedMessageHandler<String>(LocalBridge.channel, (
        message,
      ) async {
        final request = jsonDecode(message!);
        final args = request['args'] as Map;
        expect(request['method'], 'androidGuestVmControl');
        if (args['action'] != 'status') ops.add(args);
        if (args['action'] == 'download_rom') state = 'IMPORTING';
        return jsonEncode({
          'ok': true,
          'data': {
            'state': state,
            'runtimeInstalled': true,
            'imageInstalled': state == 'STOPPED',
            'instanceId': id,
            if (state == 'IMPORTING') 'archiveNote': '正在下载系统包',
          },
        });
      });
      await tester.pumpWidget(const MaterialApp(home: AndroidGuestVmPage()));
      await tester.pumpAndSettle();
      await tester.tap(find.text('下载系统包'));
      await tester.pump();
      expect(find.text('正在下载系统包'), findsOneWidget);
      expect(find.byType(LinearProgressIndicator), findsOneWidget);
      expect(find.text('启动虚拟机'), findsNothing);
      state = 'STOPPED';
      await tester.pump(const Duration(seconds: 1));
      await tester.pumpAndSettle();
      expect(find.text('启动虚拟机'), findsNothing);
      id = 'demo1';
      await tester.tap(find.byTooltip('刷新虚拟机状态'));
      await tester.pumpAndSettle();
      await tester.tap(find.text('启动虚拟机'));
      await tester.pumpAndSettle();
      expect(ops, [
        {'action': 'download_rom'},
        {
          'action': 'start',
          'instanceId': 'demo1',
          'resolution': '720x1280',
          'memoryMiB': 4096,
        },
      ]);
      expect(find.text('下载系统包'), findsNothing);
      expect(find.text('导入 .vrom'), findsNothing);
      expect(find.text('新建实例'), findsOneWidget);
      expect(find.text('启动虚拟机'), findsOneWidget);
    },
  );

  testWidgets(
    'a failed download stays retryable without claiming an installation',
    (tester) async {
      messenger.setMockDecodedMessageHandler<String>(LocalBridge.channel, (
        message,
      ) async {
        final request = jsonDecode(message!);
        final args = request['args'] as Map;
        if (args['action'] == 'download_rom') {
          return jsonEncode({'ok': false, 'error': '更新源没有系统包'});
        }
        return jsonEncode({
          'ok': true,
          'data': {
            'state': 'NO_IMAGE',
            'runtimeInstalled': true,
            'imageInstalled': false,
          },
        });
      });
      await tester.pumpWidget(const MaterialApp(home: AndroidGuestVmPage()));
      await tester.pumpAndSettle();
      await tester.tap(find.text('下载系统包'));
      await tester.pumpAndSettle();
      expect(find.textContaining('更新源没有系统包'), findsOneWidget);
      expect(find.text('启动虚拟机'), findsNothing);
      expect(find.text('导入 .vrom').hitTestable(), findsOneWidget);
    },
  );

  testWidgets(
    'pause blocks guest controls, resume refreshes, and stop stays available',
    (tester) async {
      tester.view.physicalSize = const Size(260, 680);
      tester.view.devicePixelRatio = 1;
      addTearDown(tester.view.reset);
      final calls = <Map>[];
      var state = 'RUNNING';
      var frames = 0;
      var uncertain = false;
      int session = 0;
      messenger.setMockDecodedMessageHandler<String>(LocalBridge.channel, (
        message,
      ) async {
        String ok(dynamic value) => jsonEncode({'ok': true, 'data': value});
        final request = jsonDecode(message!) as Map;
        if (request['method'] == 'mcpState') return ok({'running': false});
        expect(request['method'], 'androidGuestVmControl');
        final args = request['args'] as Map;
        if (args['action'] == 'screen') {
          frames++;
          return ok(frame);
        }
        if (args['action'] != 'status') {
          calls.add(args);
          session++;
        }
        switch (args['action']) {
          case 'pause':
            state = 'PAUSED';
          case 'resume':
            uncertain = false;
            state = 'RUNNING';
          case 'stop':
            state = 'STOPPED';
        }
        return ok({
          'state': state,
          'active': state != 'STOPPED',
          'instanceId': 'image123',
          'sessionId': 's$session',
          'pauseUnconfirmed': uncertain,
          'screenAvailable': state == 'RUNNING',
          'imageInstalled': true,
          'runtimeInstalled': true,
        });
      });
      await tester.pumpWidget(const MaterialApp(home: AndroidGuestVmPage()));
      await tester.pumpAndSettle();
      Future<void> tap(String label) async {
        await tester.ensureVisible(find.text(label));
        await tester.pumpAndSettle();
        await tester.tap(find.text(label));
        await tester.pumpAndSettle();
      }

      expect(frames, 1);
      await tap('暂停虚拟机');
      expect(find.text('已暂停'), findsOneWidget);
      expect(find.textContaining('仍占用内存'), findsOneWidget);
      expect(find.text('安装应用'), findsNothing);
      expect(find.text('等待 Android 画面'), findsNothing);
      expect(find.byType(Image), findsNothing);
      expect(find.byTooltip('主屏幕'), findsNothing);
      expect(find.text('停止虚拟机'), findsOneWidget);
      await tester.pump(const Duration(seconds: 3));
      expect(frames, 1);
      await tap('参数');
      expect(find.text('ADB 与 Root'), findsNothing);
      expect(find.text('暂停显示'), findsOneWidget);
      await tester.pageBack();
      await tester.pumpAndSettle();
      await tap('继续运行');
      expect(frames, 2);
      expect(find.byTooltip('主屏幕'), findsOneWidget);
      uncertain = true;
      await tester.tap(find.byTooltip('刷新虚拟机状态'));
      await tester.pumpAndSettle();
      expect(find.text('暂停状态待确认'), findsOneWidget);
      expect(find.byType(Image), findsNothing);
      expect(frames, 2);
      await tap('继续运行');
      expect(frames, 3);
      await tap('暂停虚拟机');
      await tap('停止虚拟机');
      expect(find.text('已停止'), findsOneWidget);
      expect(calls, [
        {'action': 'pause', 'instanceId': 'image123', 'sessionId': 's0'},
        {'action': 'resume', 'instanceId': 'image123', 'sessionId': 's1'},
        {'action': 'resume', 'instanceId': 'image123', 'sessionId': 's2'},
        {'action': 'pause', 'instanceId': 'image123', 'sessionId': 's3'},
        {'action': 'stop', 'instanceId': 'image123', 'sessionId': 's4'},
      ]);
      expect(tester.takeException(), isNull);
    },
  );

  testWidgets('boot preview slows only automatic PNGs and coalesces input', (
    tester,
  ) async {
    var frames = 0;
    var statuses = 0;
    var finished = false;
    final slow = Completer<void>();
    messenger.setMockDecodedMessageHandler<String>(LocalBridge.channel, (
      message,
    ) async {
      final req = jsonDecode(message!);
      String ok(dynamic value) => jsonEncode({'ok': true, 'data': value});
      if (req['method'] == 'mcpState') return ok({'running': false});
      final args = req['args'] as Map;
      switch (args['action']) {
        case 'screen':
          frames++;
          if (frames == 3) {
            await slow.future;
            return ok('invalid stale frame');
          }
          return ok(frame);
        case 'tap':
        case 'key':
          return ok(true);
        case 'status':
          statuses++;
          return ok({
            'state': 'RUNNING',
            'active': true,
            'bootFinished': finished,
            'screenAvailable': true,
            'adbStageMessage': '等待客体调试服务',
          });
      }
      throw StateError('Unexpected call ${req['args']}');
    });
    await tester.pumpWidget(const MaterialApp(home: AndroidGuestVmPage()));
    await tester.pumpAndSettle();
    expect(frames, 1);
    for (int i = 0; i < 3; i++) {
      await tester.pump(const Duration(seconds: 1));
    }
    expect(statuses, 4);
    expect(frames, 1);
    await tester.pump(const Duration(seconds: 1));
    expect(frames, 2);
    await tester.tap(find.byTooltip('刷新虚拟机状态'));
    await tester.pump();
    expect(frames, 3);
    await tester.tap(find.byTooltip('主屏幕'));
    await tester.pump();
    expect(frames, 3);
    slow.complete();
    await tester.pumpAndSettle();
    expect(frames, 4);
    expect(find.byType(Image), findsOneWidget);
    await tester.tap(find.byType(Image));
    await tester.pumpAndSettle();
    expect(frames, 5);
    finished = true;
    await tester.pump(const Duration(seconds: 1));
    expect(frames, 6);
    await tester.tap(find.text('参数'));
    await tester.pumpAndSettle();
    expect(find.text('ADB 与 Root'), findsNothing);
    expect(find.text('等待客体调试服务'), findsNothing);
    expect(find.text('客体显示设置'), findsNothing);
    await tester.pumpWidget(const SizedBox());
  });

  testWidgets(
    'existing profiles stay selectable during setup and a verified runtime enables boot',
    (tester) async {
      final actions = <Map>[];
      var current = 'one';
      var state = 'STOPPED';
      var installed = false;
      messenger.setMockDecodedMessageHandler<String>(LocalBridge.channel, (
        message,
      ) async {
        final request = jsonDecode(message!);
        expect(request['method'], 'androidGuestVmControl');
        final args = request['args'] as Map;
        if (args['action'] != 'status') actions.add(args);
        if (args['action'] == 'select') current = args['id'];
        if (args['action'] == 'install_runtime') state = 'IMPORTING';
        return jsonEncode({
          'ok': true,
          'data': {
            'state': state,
            'runtimeVersion': 5,
            'runtimeInstalled': installed,
            'runtimeAvailable': true,
            'runtimeIncluded': false,
            'imageInstalled': true,
            'instanceId': current,
            if (state == 'IMPORTING') 'archiveKind': 'runtime',
            'instances': [
              {'id': 'one', 'name': '原实例', 'selected': current == 'one'},
              {'id': 'two', 'name': '工作', 'selected': current == 'two'},
            ],
          },
        });
      });
      await tester.pumpWidget(const MaterialApp(home: AndroidGuestVmPage()));
      await tester.pumpAndSettle();
      expect(find.text('启动虚拟机'), findsNothing);
      expect(find.text('下载系统包'), findsNothing);
      expect(find.text('下载运行组件'), findsOneWidget);
      await tester.tap(find.byKey(const ValueKey('guest-two')));
      await tester.pumpAndSettle();
      expect(find.byKey(const ValueKey('guest-one')), findsOneWidget);
      await tester.ensureVisible(find.text('下载运行组件'));
      await tester.tap(find.text('下载运行组件'));
      await tester.pump();
      expect(find.text('正在准备运行组件'), findsOneWidget);
      expect(find.text('启动虚拟机'), findsNothing);
      expect(
        tester
            .widget<FilledButton>(find.widgetWithText(FilledButton, '下载运行组件'))
            .onPressed,
        isNull,
      );
      state = 'STOPPED';
      installed = true;
      await tester.pump(const Duration(seconds: 1));
      await tester.pumpAndSettle();
      expect(actions, [
        {'action': 'select', 'id': 'two'},
        {'action': 'install_runtime'},
      ]);
      expect(find.text('下载运行组件'), findsNothing);
      expect(
        tester
            .widget<FilledButton>(find.widgetWithText(FilledButton, '启动虚拟机'))
            .onPressed,
        isNotNull,
      );
      await tester.pumpWidget(const SizedBox());
    },
  );

  testWidgets(
    'v4 skips unchanged PNGs and resets the sequence after switching sessions or losing a frame',
    (tester) async {
      var session = 's1';
      var statuses = 0;
      var corrupt = false;
      final since = <int>[];
      var seq = 4294967298;
      messenger.setMockDecodedMessageHandler<String>(LocalBridge.channel, (
        message,
      ) async {
        final args = jsonDecode(message!)['args'];
        String ok(Object value) => jsonEncode({'ok': true, 'data': value});
        if (args['action'] == 'status') {
          statuses++;
          return ok({
            'instanceId': 'id1',
            'sessionId': session,
            'preview': true,
            'state': 'RUNNING',
            'bootFinished': true,
            'screenAvailable': true,
            'active': true,
          });
        }
        expect(args['action'], 'screen');
        expect(args['preview'], true);
        expect(args['instanceId'], 'id1');
        expect(args['sessionId'], session);
        since.add(args['sinceSeq']);
        if (corrupt) return ok({'unchanged': true, 'frameSeq': seq - 1});
        if (since.last != seq)
          return ok({'unchanged': false, 'frameSeq': seq, 'png': frame});
        return ok({'unchanged': true, 'frameSeq': seq});
      });
      await tester.pumpWidget(const MaterialApp(home: AndroidGuestVmPage()));
      await tester.pumpAndSettle();
      final first = tester.widget<Image>(find.byType(Image)).image;
      await tester.pump(const Duration(milliseconds: 210));
      await tester.pump();
      expect(statuses, 1);
      expect(since.first, -1);
      expect(since.length, greaterThan(1));
      expect(since.skip(1), everyElement(seq));
      expect(tester.widget<Image>(find.byType(Image)).image, same(first));
      final toolbar = tester.widget<AppBar>(find.byType(AppBar));
      seq++;
      // After three identical frames the guest backs off to 500ms. Wait
      // for the next request even if pumpAndSettle reached that idle state.
      final polls = since.length;
      for (var i = 0; i < 6 && since.length == polls; i++) {
        await tester.pump(const Duration(milliseconds: 100));
      }
      await tester.pump();
      expect(since.length, greaterThan(polls));
      expect(statuses, 1);
      expect(tester.widget<AppBar>(find.byType(AppBar)), same(toolbar));
      final updated = tester.widget<Image>(find.byType(Image)).image;
      expect(updated, isNot(same(first)));
      session = 's2';
      since.clear();
      await tester.tap(find.byTooltip('刷新虚拟机状态'));
      await tester.pumpAndSettle();
      expect(since.first, -1);
      expect(
        tester.widget<Image>(find.byType(Image)).image,
        isNot(same(updated)),
      );
      corrupt = true;
      await tester.pump(const Duration(milliseconds: 510));
      await tester.pump();
      expect(find.byType(Image), findsNothing);
      corrupt = false;
      since.clear();
      await tester.tap(find.byTooltip('刷新虚拟机状态'));
      await tester.pumpAndSettle();
      expect(since.first, -1);
      expect(find.byType(Image), findsOneWidget);
      await tester.pumpWidget(const SizedBox());
    },
  );

  testWidgets('uses the guest for start, screen coordinates, keys and stop', (
    tester,
  ) async {
    var state = 'NO_IMAGE';
    final inputs = <Map<String, dynamic>>[];
    var screenRequests = 0;
    Map<String, dynamic> snapshot() => {
      'state': state,
      'active': state == 'STARTING' || state == 'RUNNING',
      'runtimeInstalled': true,
      'imageInstalled': state != 'NO_IMAGE',
      'instanceId': 'current',
      'sessionId': state == 'RUNNING' ? 's42' : '',
      'screenAvailable': state == 'RUNNING',
      if (state == 'RUNNING') ...{
        'bootMessage': '正在加载系统界面',
        'memoryMiB': 4096,
        'displayWidth': 80,
        'displayHeight': 48,
      },
    };
    messenger.setMockDecodedMessageHandler<String>(LocalBridge.channel, (
      message,
    ) async {
      final request = jsonDecode(message!) as Map<String, dynamic>;
      switch (request['method']) {
        case 'importAndroidGuestImage':
          state = 'IMPORTING';
          return jsonEncode({'ok': true, 'data': snapshot()});
        case 'androidGuestVmControl':
          break;
        default:
          throw StateError('Unexpected method: ${request['method']}');
      }
      final args = request['args'] as Map<String, dynamic>;
      if (const {
        'screen',
        'stop',
        'key',
        'tap',
        'swipe',
      }.contains(args['action'])) {
        expect(args.remove('instanceId'), 'current');
        expect(args.remove('sessionId'), 's42');
      } else {
        expect(args.containsKey('sessionId'), isFalse);
      }
      switch (args['action']) {
        case 'start':
          state = 'STARTING';
        case 'stop':
          state = 'STOPPED';
        case 'screen':
          screenRequests++;
          return jsonEncode({'ok': true, 'data': frame});
        case 'tap':
        case 'swipe':
        case 'key':
          inputs.add(args);
          return jsonEncode({'ok': true});
      }
      return jsonEncode({'ok': true, 'data': snapshot()});
    });

    await tester.pumpWidget(const MaterialApp(home: AndroidGuestVmPage()));
    await tester.pumpAndSettle();
    final start = find.widgetWithText(FilledButton, '启动虚拟机');
    expect(start, findsNothing);
    await tester.tap(find.text('导入 .vrom'));
    await tester.pump();
    expect(find.text('正在准备系统包'), findsOneWidget);
    expect(start, findsNothing);
    state = 'STOPPED';
    await tester.pump(const Duration(seconds: 1));
    await tester.pumpAndSettle();
    expect(tester.widget<FilledButton>(start).onPressed, isNotNull);
    await tester.tap(start);
    await tester.pumpAndSettle();
    expect(find.text('正在启动 Android'), findsOneWidget);
    expect(screenRequests, 0);
    final enter = find.widgetWithIcon(IconButton, Icons.keyboard_return);
    expect(tester.widget<IconButton>(enter).onPressed, isNull);

    state = 'RUNNING';
    await tester.pump(const Duration(seconds: 1));
    await tester.pumpAndSettle();
    expect(screenRequests, greaterThan(0));
    expect(find.text('正在加载系统界面'), findsOneWidget);
    expect(find.text('4 GiB · 80 × 48 · 渲染待确认'), findsOneWidget);
    final image = tester.getRect(find.byType(Image));
    await tester.tapAt(image.center);
    await tester.pumpAndSettle();
    await tester.dragFrom(image.center, Offset(0, -image.height));
    await tester.pumpAndSettle();
    await tester.dragFrom(image.center, Offset(image.width, 0));
    await tester.pumpAndSettle();
    await tester.tap(find.byTooltip('主屏幕'));
    await tester.pumpAndSettle();
    tester.view.physicalSize = const Size(240, 660);
    tester.view.devicePixelRatio = 1;
    addTearDown(tester.view.reset);
    await tester.pumpAndSettle();
    for (final title in ['返回', '主屏幕', '回车', '电源', '降低音量', '提高音量']) {
      expect(find.byTooltip(title).hitTestable(), findsOneWidget);
    }
    expect(tester.takeException(), isNull);
    await tester.tap(enter);
    await tester.pumpAndSettle();
    expect(inputs, [
      {'action': 'tap', 'x': 40, 'y': 24},
      {'action': 'swipe', 'x': 40, 'y': 24, 'endX': 40, 'endY': 0},
      {'action': 'swipe', 'x': 40, 'y': 24, 'endX': 79, 'endY': 24},
      {'action': 'key', 'key': 'home'},
      {'action': 'key', 'key': 'enter'},
    ]);

    await tester.tap(find.text('停止虚拟机'));
    await tester.pumpAndSettle();
    final requestsAtStop = screenRequests;
    await tester.pump(const Duration(seconds: 2));
    expect(screenRequests, requestsAtStop);
    expect(find.byType(Image), findsNothing);
    expect(find.text('已停止'), findsOneWidget);
    expect(enter, findsNothing);
  });

  testWidgets('connects to the explicit VMOS+ port and uses its own bridge', (
    tester,
  ) async {
    int? port;
    final controls = <Map<String, dynamic>>[];
    messenger.setMockDecodedMessageHandler<String>(LocalBridge.channel, (
      message,
    ) async {
      final request = jsonDecode(message!) as Map<String, dynamic>;
      expect(request['method'], 'androidVmosControl');
      final args = request['args'] as Map<String, dynamic>;
      switch (args['action']) {
        case 'connect':
          controls.add(args);
          port = args['port'] as int;
        case 'disconnect':
          controls.add(args);
          port = null;
        case 'screen':
          return jsonEncode({'ok': true, 'data': frame});
        case 'swipe':
        case 'tap':
        case 'key':
          controls.add(args);
          return jsonEncode({'ok': true});
      }
      return jsonEncode({
        'ok': true,
        'data': {
          'state': port == null ? 'DISCONNECTED' : 'RUNNING',
          if (port != null) 'connectionId': 'connection-1',
          'active': port != null,
          'screenAvailable': port != null,
          'port': port,
          'model': 'Guest',
          'release': '15',
        },
      });
    });

    await tester.pumpWidget(const MaterialApp(home: AndroidGuestVmPage.vmos()));
    await tester.pumpAndSettle();
    final input = find.byKey(const ValueKey('android-vmos-port'));
    final connect = find.widgetWithText(FilledButton, '连接虚拟机');
    expect(find.textContaining('启动 VMOS+ 的 Android 15 实例'), findsOneWidget);
    expect(find.text('虚拟 CPU'), findsNothing);
    expect(find.text('导入系统镜像'), findsNothing);
    expect(find.text('下载镜像'), findsNothing);
    expect(find.text('系统镜像'), findsNothing);
    expect(find.text('修复系统界面'), findsNothing);
    expect(tester.widget<FilledButton>(connect).onPressed, isNull);
    for (final invalid in ['127.0.0.1:5555', '0', '65536']) {
      await tester.enterText(input, invalid);
      await tester.pumpAndSettle();
      expect(tester.widget<FilledButton>(connect).onPressed, isNull);
    }
    expect(controls, isEmpty);

    expect(find.text('请输入 1 到 65535 之间的十进制端口'), findsOneWidget);
    for (final valid in ['1', '65535']) {
      await tester.enterText(input, valid);
      await tester.pumpAndSettle();
      expect(tester.widget<FilledButton>(connect).onPressed, isNotNull);
    }
    await tester.enterText(input, '15555');
    await tester.pumpAndSettle();
    await tester.tap(connect);
    await tester.pumpAndSettle();
    expect(find.text('已连接'), findsOneWidget);
    expect(find.text('虚拟 CPU'), findsNothing);
    expect(find.byTooltip('回车'), findsOneWidget);
    expect(find.byIcon(Icons.keyboard_return), findsOneWidget);
    expect(find.text('ADB 端口 15555 · Guest · Android 15'), findsOneWidget);
    await tester.pump(const Duration(seconds: 1));
    await tester.pumpAndSettle();
    await tester.tapAt(tester.getCenter(find.byType(Image)));
    await tester.pumpAndSettle();
    final guestFrame = tester.getRect(find.byType(Image));
    await tester.dragFrom(guestFrame.center, Offset(guestFrame.width, 0));
    await tester.pumpAndSettle();
    await tester.tap(find.byTooltip('回车'));
    await tester.pumpAndSettle();
    await tester.tap(find.byTooltip('主屏幕'));
    await tester.tap(find.text('断开连接'));
    await tester.pumpAndSettle();

    expect(controls, [
      {'action': 'connect', 'port': 15555},
      {'action': 'tap', 'x': 40, 'y': 24, 'connectionId': 'connection-1'},
      {
        'action': 'swipe',
        'x': 40,
        'y': 24,
        'endX': 79,
        'endY': 24,
        'connectionId': 'connection-1',
      },
      {'action': 'key', 'key': 'enter', 'connectionId': 'connection-1'},
      {'action': 'key', 'key': 'home', 'connectionId': 'connection-1'},
      {'action': 'disconnect', 'connectionId': 'connection-1'},
    ]);
    expect(find.byType(Image), findsNothing);
    expect(find.text('未连接'), findsOneWidget);
  });

  testWidgets(
    'creates an independent guest from an installed ROM and starts the returned instance only',
    (tester) async {
      tester.view.physicalSize = const Size(320, 760);
      tester.view.devicePixelRatio = 1;
      addTearDown(tester.view.reset);
      var selected = 'one';
      final ops = <Map>[];
      messenger.setMockDecodedMessageHandler<String>(LocalBridge.channel, (
        message,
      ) async {
        final req = jsonDecode(message!);
        expect(req['method'], 'androidGuestVmControl');
        final args = req['args'] as Map;
        if (args['action'] != 'status') ops.add(args);
        if (args['action'] == 'create') selected = 'two';
        return jsonEncode({
          'ok': true,
          'data': {
            'state': 'STOPPED',
            'instanceId': selected,
            'runtimeInstalled': true,
            'imageInstalled': true,
            'instances': [
              {'id': 'one', 'name': '原实例', 'selected': selected == 'one'},
              if (selected == 'two')
                {'id': 'two', 'name': '工作', 'selected': true},
            ],
          },
        });
      });
      await tester.pumpWidget(const MaterialApp(home: AndroidGuestVmPage()));
      await tester.pumpAndSettle();
      for (final name in [null, '  ', '  工作  ']) {
        await tester.tap(find.text('新建实例'));
        await tester.pumpAndSettle();
        expect(find.text('新建独立实例'), findsOneWidget);
        if (name != null)
          await tester.enterText(find.byType(TextFormField), name);
        await tester.tap(find.text(name == null ? '取消' : '创建'));
        await tester.pumpAndSettle();
        if (name == null || name.trim().isEmpty) {
          expect(ops, isEmpty);
          await tester.pump(const Duration(seconds: 5));
          await tester.pumpAndSettle();
        }
      }
      expect(find.text('工作'), findsOneWidget);
      expect(find.byKey(const ValueKey('guest-one')), findsOneWidget);
      await tester.tap(find.text('启动虚拟机'));
      await tester.pumpAndSettle();
      expect(ops, [
        {'action': 'create', 'name': '工作', 'localeMode': 'phone'},
        {
          'action': 'start',
          'instanceId': 'two',
          'memoryMiB': 4096,
          'resolution': '720x1280',
        },
      ]);
    },
  );

  testWidgets(
    'first language applies only to the new instance and resets on re-open',
    (tester) async {
      tester.view.physicalSize = const Size(320, 730);
      tester.view.devicePixelRatio = 1;
      addTearDown(tester.view.reset);
      final ops = <Map>[];
      messenger.setMockDecodedMessageHandler<String>(LocalBridge.channel, (
        message,
      ) async {
        final request = jsonDecode(message!);
        expect(request['method'], 'androidGuestVmControl');
        final args = request['args'] as Map;
        if (args['action'] != 'status') ops.add(args);
        return jsonEncode({
          'ok': true,
          'data': {
            'state': 'STOPPED',
            'instanceId': 'existing',
            'runtimeInstalled': true,
            'imageInstalled': true,
          },
        });
      });
      await tester.pumpWidget(
        MaterialApp(theme: ThemeData.dark(), home: const AndroidGuestVmPage()),
      );
      await tester.pumpAndSettle();
      for (final label in ['简体中文', '镜像默认']) {
        await tester.tap(find.text('新建实例'));
        await tester.pumpAndSettle();
        expect(find.text('首次语言'), findsOneWidget);
        await tester.enterText(find.byType(TextFormField), label);
        await tester.tap(find.text('跟随手机').last);
        await tester.pumpAndSettle();
        await tester.tap(find.text(label).last);
        await tester.pumpAndSettle();
        expect(
          find.textContaining(label == '简体中文' ? '原语言作为备选' : '镜像自带'),
          findsOneWidget,
        );
        await tester.tap(find.text('创建'));
        await tester.pumpAndSettle();
      }
      expect(ops, [
        {'action': 'create', 'name': '简体中文', 'localeMode': 'zh-CN'},
        {'action': 'create', 'name': '镜像默认', 'localeMode': 'image'},
      ]);
    },
  );

  testWidgets(
    'service checks are separate from frame availability for internal guests',
    (tester) async {
      var health = 'RUNNING';
      bool? services;
      var screen = true;
      messenger.setMockDecodedMessageHandler<String>(LocalBridge.channel, (
        message,
      ) async {
        final request = jsonDecode(message!);
        final action = request['args']['action'];
        return jsonEncode({
          'ok': true,
          'data': action == 'screen'
              ? frame
              : {
                  'state': 'RUNNING',
                  'active': true,
                  'health': health,
                  if (services != null) 'servicesReady': services,
                  'screenAvailable': screen,
                  'imageInstalled': true,
                  'runtimeInstalled': true,
                },
        });
      });
      Future<void> refresh() async {
        await tester.tap(find.byTooltip('刷新虚拟机状态'));
        await tester.pumpAndSettle();
      }

      await tester.pumpWidget(const MaterialApp(home: AndroidGuestVmPage()));
      await tester.pumpAndSettle();
      expect(find.text('系统服务待确认 · 画面可用'), findsOneWidget);
      health = 'DEGRADED';
      services = false;
      await refresh();
      expect(find.text('正在运行 · 部分功能受限'), findsOneWidget);
      expect(find.text('系统服务未就绪 · 画面可用'), findsOneWidget);
      screen = false;
      services = true;
      await refresh();
      expect(find.text('系统服务已响应 · 等待画面'), findsOneWidget);
      screen = true;
      health = 'READY';
      await refresh();
      expect(find.text('系统服务已响应 · 画面可用'), findsOneWidget);
      expect(find.textContaining('部分功能受限'), findsNothing);
      await tester.pumpWidget(const SizedBox());
      await tester.pumpWidget(
        const MaterialApp(home: AndroidGuestVmPage.vmos()),
      );
      await tester.pumpAndSettle();
      expect(find.textContaining('系统服务已响应'), findsNothing);
      expect(find.text('已连接'), findsOneWidget);
      await tester.pumpWidget(const SizedBox());
    },
  );

  testWidgets(
    'stopped profiles switch and rename while only inactive profiles can be removed',
    (tester) async {
      String id = 'imageabc';
      final ops = <Map>[];
      messenger.setMockDecodedMessageHandler<String>(LocalBridge.channel, (
        message,
      ) async {
        final req = jsonDecode(message!);
        final a = req['args'] as Map;
        if (a['action'] == 'select') id = a['id'];
        if (a['action'] != 'status') ops.add(a);
        expect(req['method'], 'androidGuestVmControl');
        return jsonEncode({
          'ok': true,
          'data': {
            'state': 'STOPPED',
            'instanceId': id,
            'imageInstalled': true,
            'runtimeInstalled': true,
            'instances': [
              for (final i in ['imageabc', 'imagefed'])
                {'id': i, 'selected': id == i, 'name': '测试 $i', 'bytes': 123},
            ],
          },
        });
      });
      await tester.pumpWidget(const MaterialApp(home: AndroidGuestVmPage()));
      await tester.pumpAndSettle();
      expect(find.text('安装应用'), findsNothing);
      await tester.tap(find.byKey(const ValueKey('guest-imagefed')));
      await tester.pumpAndSettle();
      expect(find.text('整机备份'), findsNothing);
      expect(find.text('恢复备份'), findsNothing);
      await tester.tap(find.byTooltip('重命名实例'));
      await tester.pumpAndSettle();
      expect(find.text('首次语言'), findsNothing);
      await tester.enterText(find.byType(TextFormField), '第二台');
      await tester.tap(find.text('保存'));
      await tester.pumpAndSettle();
      await tester.tap(find.byType(PopupMenuButton<String>));
      await tester.pumpAndSettle();
      await tester.tap(find.text('删除实例'));
      await tester.pumpAndSettle();
      expect(find.textContaining('测试 imageabc'), findsNWidgets(2));
      await tester.tap(find.text('永久删除'));
      await tester.pumpAndSettle();
      expect(ops, [
        {'action': 'select', 'id': 'imagefed'},
        {'action': 'rename', 'id': 'imagefed', 'name': '第二台'},
        {'action': 'remove', 'id': 'imageabc'},
      ]);
      expect(find.text('测试 imagefed'), findsOneWidget);
    },
  );

  testWidgets(
    'guest options are applied only on start, not on probe or refresh',
    (tester) async {
      tester.view.physicalSize = const Size(340, 820);
      tester.view.devicePixelRatio = 1;
      addTearDown(tester.view.reset);
      final started = <Map>[];
      messenger.setMockDecodedMessageHandler<String>(LocalBridge.channel, (
        message,
      ) async {
        final req = jsonDecode(message!);
        String ok(dynamic value) => jsonEncode({'ok': true, 'data': value});
        if (req['method'] == 'mcpState')
          return ok({
            'running': true,
            'port': 8765,
            'lanEnabled': false,
            'localUrl': 'http://127.0.0.1:8765/mcp',
          });
        final args = req['args'] as Map;
        if (args['action'] == 'start')
          started.add(args);
        else
          expect(args['action'], 'status');
        return ok({
          'state': 'STOPPED',
          'active': false,
          'imageInstalled': true,
          'instanceId': 'image123',
          'runtimeInstalled': true,
        });
      });
      await tester.pumpWidget(const MaterialApp(home: AndroidGuestVmPage()));
      await tester.pumpAndSettle();
      for (final text in ['参数', 'MCP 控制']) {
        await tester.tap(find.text(text));
        await tester.pumpAndSettle();
      }
      expect(find.textContaining('127.0.0.1:8765'), findsOneWidget);
      expect(find.textContaining('"action":"status"'), findsOneWidget);
      expect(find.textContaining('"action":"diagnose"'), findsNothing);
      expect(find.textContaining('"action":"files"'), findsNothing);
      expect(find.text('ADB 与 Root'), findsNothing);
      await tester.tap(find.text('运行参数'));
      await tester.pumpAndSettle();
      expect(
        tester
            .widget<ChoiceChip>(find.widgetWithText(ChoiceChip, '跟随手机 · 暂不可用'))
            .onSelected,
        isNull,
      );
      for (final text in ['3 GiB', '720 × 1280', '软件渲染', '应用启动参数', '启动虚拟机']) {
        await tester.ensureVisible(find.text(text));
        await tester.pumpAndSettle();
        await tester.tap(find.text(text));
        await tester.pumpAndSettle();
      }
      expect(started, [
        {
          'action': 'start',
          'memoryMiB': 3072,
          'graphics': 'software',
          'resolution': '720x1280',
          'instanceId': 'image123',
        },
      ]);
    },
  );

  testWidgets(
    'phone resolution uses full display pixels and sends the mode only on start',
    (tester) async {
      tester.view.physicalSize = const Size(320, 710);
      tester.view.devicePixelRatio = 1;
      addTearDown(tester.view.reset);
      final starts = <Map>[];
      String? phone = '1080x2248';
      messenger.setMockDecodedMessageHandler<String>(LocalBridge.channel, (
        message,
      ) async {
        final req = jsonDecode(message!);
        String ok(dynamic value) => jsonEncode({'ok': true, 'data': value});
        if (req['method'] == 'mcpState') return ok({'running': false});
        expect(req['method'], 'androidGuestVmControl');
        final args = req['args'] as Map;
        if (args['action'] == 'screen') return ok(frame);
        if (args['action'] == 'start') {
          starts.add(args);
        } else {
          expect(args['action'], 'status');
        }
        return ok({
          'state': starts.isEmpty ? 'STOPPED' : 'RUNNING',
          'active': starts.isNotEmpty,
          'imageInstalled': true,
          'instanceId': 'image123',
          'runtimeInstalled': true,
          'phoneResolution': phone,
          if (starts.isNotEmpty) ...{
            'resolutionMode': 'phone',
            'requestedResolution': '2248x1080',
            'screenAvailable': true,
            'displayWidth': 1024,
            'displayHeight': 768,
          },
        });
      });
      await tester.pumpWidget(
        MaterialApp(theme: ThemeData.dark(), home: const AndroidGuestVmPage()),
      );
      await tester.pumpAndSettle();
      Future<void> tap(String label) async {
        await tester.ensureVisible(find.text(label));
        await tester.pumpAndSettle();
        await tester.tap(find.text(label));
        await tester.pumpAndSettle();
      }

      await tap('参数');
      await tap('跟随手机 · 1080 × 2248');
      expect(find.textContaining('重启虚拟机'), findsOneWidget);
      await tap('MCP 控制');
      expect(find.textContaining('"resolution":"phone"'), findsOneWidget);
      await tap('运行参数');
      phone = '2248x1080';
      await tap('应用启动参数');
      expect(starts, isEmpty);
      expect(find.textContaining('跟随手机 · 2248 × 1080'), findsOneWidget);

      // If the display disappears, do not boot in an unrelated fallback mode.
      phone = null;
      await tester.tap(find.byTooltip('刷新虚拟机状态'));
      await tester.pumpAndSettle();
      expect(find.textContaining('无法获取手机分辨率'), findsOneWidget);
      expect(
        tester
            .widget<FilledButton>(find.widgetWithText(FilledButton, '启动虚拟机'))
            .onPressed,
        isNull,
      );
      phone = '2248x1080';
      await tester.tap(find.byTooltip('刷新虚拟机状态'));
      await tester.pumpAndSettle();
      await tap('启动虚拟机');
      expect(starts, [
        {
          'action': 'start',
          'resolution': 'phone',
          'instanceId': 'image123',
          'memoryMiB': 4096,
        },
      ]);
      phone = '1080x2248';
      await tap('参数');
      expect(find.text('跟随手机'), findsOneWidget);
      expect(find.text('2248 × 1080'), findsOneWidget);
      expect(find.text('1024 × 768'), findsOneWidget);
      await tester.pumpWidget(const SizedBox());
    },
  );

  for (final reconnectBeforeCheck in [true, false]) {
    testWidgets(
      'VMOS parameters pin commands across same-port reconnect, beforeCheck=$reconnectBeforeCheck',
      (tester) async {
        String current = 'A';
        final requests = <Map>[];
        final executed = <String>[];
        messenger.setMockDecodedMessageHandler<String>(LocalBridge.channel, (
          message,
        ) async {
          final req = jsonDecode(message!);
          String ok(dynamic data) => jsonEncode({'ok': true, 'data': data});
          if (req['method'] == 'mcpState') return ok({'running': false});
          final args = req['args'] as Map;
          if (args['action'] == 'status') {
            return ok({
              'state': 'RUNNING',
              'active': true,
              'screenAvailable': false,
              'connectionId': current,
              'port': 5555,
            });
          }
          requests.add(args);
          // Simulate the native target switching after the status check.
          if (args['connectionId'] != null && args['connectionId'] != 'B') {
            return jsonEncode({'ok': false, 'error': 'VMOS+ 连接已变化'});
          }
          executed.add(args['action']);
          return ok({'opened': true, 'adbReady': true});
        });
        await tester.pumpWidget(
          const MaterialApp(home: AndroidGuestVmPage.vmos()),
        );
        await tester.pumpAndSettle();
        for (final label in [
          '参数',
          '客体显示设置',
          '客体无线投屏设置',
          'ADB 与 Root',
          '检测客体',
        ]) {
          await tester.ensureVisible(find.text(label));
          await tester.tap(find.text(label));
          await tester.pumpAndSettle();
          if (label == '参数' && reconnectBeforeCheck) current = 'B';
        }
        expect(executed, isEmpty);
        expect(requests, [
          if (!reconnectBeforeCheck)
            for (final action in [
              'display_settings',
              'cast_settings',
              'diagnose',
            ])
              {'action': action, 'connectionId': 'A'},
        ]);
        expect(
          find.textContaining(reconnectBeforeCheck ? '实例已切换' : '连接已变化'),
          findsWidgets,
        );
        await tester.pumpWidget(const SizedBox());
      },
    );
  }

  testWidgets(
    'diagnose shows guest UID separately from su and clears previous result on failure',
    (tester) async {
      var probes = 0;
      messenger.setMockDecodedMessageHandler<String>(LocalBridge.channel, (
        message,
      ) async {
        final req = jsonDecode(message!);
        String ok(dynamic value) => jsonEncode({'ok': true, 'data': value});
        if (req['method'] == 'mcpState') return ok({'running': false});
        final args = req['args'] as Map;
        if (args['action'] == 'diagnose') {
          expect(args['connectionId'], 'A');
          if (++probes > 1)
            return jsonEncode({'ok': false, 'error': '客体 ADB 未响应'});
          return ok({
            'adbReady': true,
            'shellUid': 2000,
            'adbRoot': false,
            'suPresent': true,
            'bootCompleted': true,
          });
        }
        expect(args['action'], 'status');
        return ok({
          'state': 'RUNNING',
          'active': true,
          'screenAvailable': false,
          'connectionId': 'A',
          'adbStageMessage': '内置 ADB 提示',
        });
      });
      await tester.pumpWidget(
        const MaterialApp(home: AndroidGuestVmPage.vmos()),
      );
      await tester.pumpAndSettle();
      await tester.tap(find.text('参数'));
      await tester.pumpAndSettle();
      expect(find.textContaining('跟随手机'), findsNothing);
      for (final label in ['ADB 与 Root', '检测客体']) {
        await tester.tap(find.text(label));
        await tester.pumpAndSettle();
      }
      expect(probes, 1);
      expect(find.text('内置 ADB 提示'), findsNothing);
      expect(find.text('2000'), findsOneWidget);
      expect(find.text('否'), findsOneWidget);
      expect(find.text('是'), findsWidgets);
      await tester.tap(find.text('检测客体'));
      await tester.pumpAndSettle();
      expect(find.textContaining('客体 ADB 未响应'), findsOneWidget);
      expect(find.text('2000'), findsNothing);
      await tester.pumpWidget(const SizedBox());
    },
  );
  for (final dark in [false, true]) {
    testWidgets('import locks the selected guest until verified, dark=$dark', (
      tester,
    ) async {
      tester.view.physicalSize = const Size(320, 700);
      tester.view.devicePixelRatio = 1;
      addTearDown(tester.view.reset);
      var importing = true;
      messenger.setMockDecodedMessageHandler<String>(LocalBridge.channel, (
        message,
      ) async {
        final req = jsonDecode(message!);
        expect(req['method'], 'androidGuestVmControl');
        expect(req['args']['action'], 'status');
        return jsonEncode({
          'ok': true,
          'data': {
            'state': importing ? 'IMPORTING' : 'STOPPED',
            'runtimeInstalled': true,
            'imageInstalled': true,
            'instanceId': 'image1',
            'instances': [
              {
                'id': 'image1',
                'name': '测试实例',
                'selected': true,
                'bytes': 1 << 30,
              },
              {
                'id': 'image2',
                'name': '备用测试实例',
                'selected': false,
                'bytes': 2 << 30,
              },
            ],
            'archiveDone': 1 << 30,
            'archiveTotal': 2 << 30,
            if (!importing) 'archiveNote': '已校验并创建新实例，原实例保留。',
          },
        });
      });
      await tester.pumpWidget(
        MaterialApp(
          theme: dark ? ThemeData.dark() : ThemeData.light(),
          home: const AndroidGuestVmPage(),
        ),
      );
      await tester.pump();
      expect(find.text('正在准备系统包'), findsOneWidget);
      expect(find.text('1.00 GiB / 2.00 GiB'), findsOneWidget);
      expect(
        tester
            .widget<FilledButton>(find.widgetWithText(FilledButton, '新建实例'))
            .onPressed,
        isNull,
      );
      expect(find.text('恢复备份'), findsNothing);
      expect(find.text('启动虚拟机'), findsNothing);
      expect(find.text('导入 .vrom'), findsNothing);
      expect(
        tester
            .widget<ListTile>(find.byKey(const ValueKey('guest-image2')))
            .enabled,
        isFalse,
      );
      importing = false;
      await tester.pump(const Duration(seconds: 2));
      await tester.pumpAndSettle();
      expect(find.textContaining('原实例保留'), findsOneWidget);
      expect(find.text('正在准备系统包'), findsNothing);
      expect(find.text('1.00 GiB / 2.00 GiB'), findsNothing);
    });
  }

  for (final backend in ['internal', 'vmos']) {
    testWidgets(
      '$backend pins the current guest for installs and file transfers',
      (tester) async {
        final docs = <Map>[];
        var floating = false;
        messenger.setMockDecodedMessageHandler<String>(LocalBridge.channel, (
          message,
        ) async {
          final req = jsonDecode(message!);
          final a = req['args'] as Map;
          String ok(dynamic value) => jsonEncode({'ok': true, 'data': value});
          if (req['method'] == 'androidVmDocument') {
            docs.add(a);
            return ok(
              a['action'] == 'install'
                  ? {'installed': true, 'packageName': 'example.guest'}
                  : {'bytes': 48},
            );
          }
          expect(
            req['method'],
            backend == 'internal'
                ? 'androidGuestVmControl'
                : 'androidVmosControl',
          );
          if (a['action'] == 'files') {
            if (backend == 'internal') {
              expect(a['instanceId'], 'i1');
              expect(a['sessionId'], 's1');
              expect(a['limit'], 80);
              expect(a.containsKey('directory'), false);
              return ok({
                'total': 81,
                'entries': [
                  {
                    'name': a['offset'] == 0 ? '首页.txt' : '测试.txt',
                    'size': 48,
                    'directory': false,
                  },
                ],
              });
            }
            return ok({
              'entries': a['directory'] == ''
                  ? [
                      {'name': '资料', 'directory': true},
                    ]
                  : [
                      {'name': '测试.txt', 'size': 48, 'directory': false},
                    ],
            });
          }
          if (a['action'] == 'screen') return ok(frame);
          if (a['action'] == 'float') {
            if (backend == 'internal') {
              expect(a['instanceId'], 'i1');
              expect(a['sessionId'], 's1');
            } else {
              expect(a.containsKey('sessionId'), isFalse);
            }
            floating = a['show'];
          }
          return ok({
            if (backend == 'internal') ...{
              'instanceId': 'i1',
              'sessionId': 's1',
              'bootCompleted': true,
              'guestGraphics': 'software',
              'storageReady': true,
            },
            'state': 'RUNNING',
            'active': true,
            'screenAvailable': true,
            'floating': floating,
            'overlayAllowed': true,
          });
        });
        await tester.pumpWidget(
          MaterialApp(
            home: backend == 'internal'
                ? const AndroidGuestVmPage()
                : const AndroidGuestVmPage.vmos(),
          ),
        );
        await tester.pumpAndSettle();
        for (final label in [
          '小窗',
          '收起小窗',
          '安装应用',
          '选择 APK',
          '文件互传',
          if (backend == 'vmos') '资料',
          '测试.txt',
          '从手机传入当前目录',
        ]) {
          if (backend == 'internal' && label == '小窗') {
            expect(find.textContaining('软件渲染'), findsOneWidget);
            expect(find.textContaining('网络待确认'), findsOneWidget);
          }
          if (backend == 'internal' && label == '测试.txt') {
            expect(find.text('Download/AIjsPro'), findsOneWidget);
            await tester.tap(find.byTooltip('下一页'));
            await tester.pumpAndSettle();
          }
          await tester.tap(find.text(label));
          await tester.pumpAndSettle();
          if (label == '小窗') {
            expect(floating, isTrue);
            expect(find.byType(Image), findsNothing);
          }
        }
        expect(floating, isFalse);
        if (backend == 'internal') {
          const identity = {
            'backend': 'internal',
            'instanceId': 'i1',
            'sessionId': 's1',
          };
          expect(docs, [
            {...identity, 'action': 'install'},
            {...identity, 'action': 'pull', 'name': '测试.txt'},
            {...identity, 'action': 'push'},
          ]);
          await tester.pumpWidget(const SizedBox());
          return;
        }
        expect(docs, [
          {'action': 'install', 'backend': backend},
          {
            'action': 'pull',
            'backend': backend,
            'directory': '资料',
            'name': '测试.txt',
          },
          {'action': 'push', 'backend': backend, 'directory': '资料'},
        ]);
        await tester.pumpWidget(const SizedBox());
      },
    );
  }
}
