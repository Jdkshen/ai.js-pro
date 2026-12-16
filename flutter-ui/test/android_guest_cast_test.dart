import 'dart:async';
import 'dart:convert';

import 'package:flutter/material.dart';
import 'package:flutter_test/flutter_test.dart';

import '../lib/bridge.dart';
import '../lib/main.dart';
import 'android_guest_vm_page_test.dart' show frame;

// 80 x 48 JPEG with APP0, COM and variable-length table segments.
const jpeg =
    '/9j/4AAQSkZJRgABAgAAAQABAAD//gAQTGF2YzYyLjExLjEwMAD/2wBDAAgEBAQEBAUFBQUFBQYGBgYGBgYGBgYGBgYHBwcICAgHBwcGBgcHCAgICAkJCQgICAgJCQoKCgwMCwsODg4RERT/xABNAAEBAAAAAAAAAAAAAAAAAAAABwEBAQEAAAAAAAAAAAAAAAAAAAQGEAEAAAAAAAAAAAAAAAAAAAAAEQEAAAAAAAAAAAAAAAAAAAAA/8AAEQgAMABQAwEiAAIRAAMRAP/aAAwDAQACEQMRAD8AhwDfpAAAAAAAAAAAAAAAAAAAAAAAAAAAAH//2Q==';

void main() {
  TestWidgetsFlutterBinding.ensureInitialized();
  final messenger =
      TestDefaultBinaryMessengerBinding.instance.defaultBinaryMessenger;
  tearDown(
    () => messenger.setMockDecodedMessageHandler<String>(
      LocalBridge.channel,
      null,
    ),
  );

  testWidgets('guest management refreshes scoped state and drops stale proof', (
    tester,
  ) async {
    tester.view.physicalSize = const Size(480, 1280);
    tester.view.devicePixelRatio = 1;
    addTearDown(tester.view.reset);
    var enabled = false;
    var session = 'sessionA';
    final requests = <Map>[];
    messenger.setMockDecodedMessageHandler<String>(LocalBridge.channel, (
      message,
    ) async {
      final request = jsonDecode(message!);
      final args = request['args'];
      String ok(Object value) => jsonEncode({'ok': true, 'data': value});
      if (request['method'] == 'mcpState') return ok({'running': false});
      switch (args['action']) {
        case 'status':
          return ok({
            'state': 'RUNNING',
            'active': true,
            'bootCompleted': true,
            'instanceId': 'instance1',
            'sessionId': session,
            'screenAvailable': false,
            'runtimeInstalled': true,
            'guestAdminEnabled': enabled,
          });
        case 'guest_admin':
          requests.add(args);
          enabled = args['op'] != 'disable';
          return ok({'enabled': enabled, 'proof': 'proof-' + args['op']});
      }
      throw StateError('unexpected control');
    });
    await tester.pumpWidget(const MaterialApp(home: AndroidGuestVmPage()));
    await tester.pumpAndSettle();
    await tester.tap(find.text('参数'));
    await tester.pumpAndSettle();
    const label = '客体 Root 管理';
    bool selected() => tester
        .widget<SwitchListTile>(find.widgetWithText(SwitchListTile, label))
        .value;
    Future<void> press(String text) async {
      await tester.ensureVisible(find.text(text));
      await tester.pumpAndSettle();
      await tester.tap(find.text(text));
      await tester.pumpAndSettle();
    }

    expect(selected(), isFalse);
    await press(label);
    expect(selected(), isTrue);
    expect(find.text('proof-enable'), findsOneWidget);
    await press('验证权限');
    expect(find.text('proof-check'), findsOneWidget);
    await press('动画 0.5×');
    expect(find.text('proof-fast'), findsOneWidget);
    session = 'sessionB';
    await press('恢复原值');
    expect(find.text('proof-restore'), findsNothing);
    expect(find.text('proof-fast'), findsNothing);
    await press(label);
    expect(selected(), isFalse);
    expect(find.text('验证权限'), findsNothing);
    expect(requests.map((r) => r['op']), [
      'enable',
      'check',
      'fast',
      'restore',
      'disable',
    ]);
    expect(requests.map((r) => r['instanceId']).toSet(), {'instance1'});
    expect(requests.map((r) => r['sessionId']), [
      'sessionA',
      'sessionA',
      'sessionA',
      'sessionA',
      'sessionB',
    ]);
    await tester.pumpWidget(const SizedBox());
  });

  testWidgets(
    'running guest identifies software renderer separately from host texture',
    (tester) async {
      final screens = <String>[];
      final releases = <String>[];
      messenger.setMockDecodedMessageHandler<String>(LocalBridge.channel, (
        message,
      ) async {
        final request = jsonDecode(message!);
        final args = request['args'];
        String ok(Object value) => jsonEncode({'ok': true, 'data': value});
        if (request['method'] == 'mcpState') return ok({'running': false});
        switch (args['action']) {
          case 'status':
            return ok({
              'state': 'RUNNING',
              'active': true,
              'bootCompleted': true,
              'instanceId': 'guest',
              'sessionId': 's',
              'preview': true,
              'surfacePreview': true,
              'screenAvailable': true,
              'runtimeInstalled': true,
              'width': 80,
              'height': 48,
              'guestGraphics': 'software',
            });
          case 'texture_release':
            releases.add(args['textureKey']);
            return ok(true);
          case 'screen':
            screens.add(args['textureKey']);
            return ok({
              'textureId': 3,
              'frameSeq': 0,
              'unchanged': args['sinceSeq'] == 0,
              'width': 80,
              'height': 48,
            });
        }
        throw StateError('unexpected control');
      });
      await tester.pumpWidget(const MaterialApp(home: AndroidGuestVmPage()));
      await tester.pumpAndSettle();
      expect(find.byType(Texture), findsOneWidget);
      await tester.tap(find.text('参数'));
      await tester.pumpAndSettle();
      expect(find.text('软件渲染'), findsOneWidget);
      expect(find.text('Flutter 纹理合成'), findsOneWidget);
      expect(find.text('应用启动参数'), findsNothing);
      expect(releases, contains(screens.first));
      final previous = screens.length;
      await tester.pump(const Duration(seconds: 2));
      expect(screens.length, previous);
      await tester.pageBack();
      await tester.pumpAndSettle();
      expect(screens.last, isNot(screens.first));
      await tester.pumpWidget(const SizedBox());
      await tester.idle();
    },
  );

  for (final cast in [false, true]) {
    testWidgets(
      'texture lease keeps coordinates and drops stale callbacks, cast=$cast',
      (tester) async {
        tester.view.physicalSize = const Size(390, 860);
        tester.view.devicePixelRatio = 1;
        addTearDown(tester.view.reset);
        var seq = 0;
        var session = 's';
        var floating = false;
        final requests = <Map>[];
        final releases = <Map>[];
        final taps = <Map>[];
        final keys = <String>[];
        Completer<void>? pending;
        messenger.setMockDecodedMessageHandler<String>(LocalBridge.channel, (
          message,
        ) async {
          final args = jsonDecode(message!)['args'] as Map;
          String ok(Object value) => jsonEncode({'ok': true, 'data': value});
          if (args['action'] == 'texture_release') {
            releases.add(args);
            return ok(true);
          }
          if (args['action'] == 'float') floating = args['show'];
          if (args['action'] == 'float' || args['action'] == 'status')
            return ok({
              'instanceId': 'one',
              'sessionId': session,
              'runtimeInstalled': true,
              'state': 'RUNNING',
              'active': true,
              'surfacePreview': true,
              'preview': true,
              'width': 80,
              'height': 48,
              'screenAvailable': true,
              'floating': floating,
            });
          if (args['action'] == 'tap') {
            taps.add(args);
            return ok(true);
          }
          requests.add(args);
          final key = args['textureKey'] as String;
          if (!keys.contains(key)) keys.add(key);
          final id = keys.indexOf(key);
          if (pending != null) await pending.future;
          return ok({
            'textureId': id,
            'frameSeq': seq,
            'unchanged': args['sinceSeq'] == seq,
            'width': 80,
            'height': 48,
          });
        });
        await tester.pumpWidget(const MaterialApp(home: AndroidGuestVmPage()));
        await tester.pumpAndSettle();
        expect(find.byType(Texture), findsOneWidget);
        expect(tester.widget<Texture>(find.byType(Texture)).textureId, 0);
        if (cast) {
          await tester.tap(find.text('全屏'));
          await tester.pumpAndSettle();
          expect(releases.first, {
            'action': 'texture_release',
            'textureKey': keys.first,
          });
          expect(keys.length, 2);
        }
        final texture = find.byType(Texture);
        final first = tester.widget<Texture>(texture);
        expect(find.byType(Image), findsNothing);
        seq++;
        await tester.pump(const Duration(milliseconds: 510));
        expect(tester.widget<Texture>(texture), same(first));
        await tester.tap(texture);
        await tester.pump();
        expect(taps.single['x'], inInclusiveRange(39, 40));
        expect(taps.single['y'], inInclusiveRange(23, 24));
        final oldKey = keys.last;
        pending = Completer<void>();
        await tester.pump(const Duration(milliseconds: 510));
        tester.binding.handleAppLifecycleStateChanged(
          AppLifecycleState.inactive,
        );
        await tester.pump(const Duration(milliseconds: 600));
        expect(releases.last, {
          'action': 'texture_release',
          'textureKey': oldKey,
        });
        pending.complete();
        pending = null;
        await tester.pump();
        expect(keys.last, oldKey);
        tester.binding.handleAppLifecycleStateChanged(
          AppLifecycleState.resumed,
        );
        await tester.pumpAndSettle();
        expect(keys.last, isNot(oldKey));
        expect(tester.widget<Texture>(texture).textureId, keys.length - 1);
        final afterResume = keys.last;
        if (cast) {
          await tester.tap(find.byTooltip('暂停投屏'));
          await tester.pumpAndSettle();
          expect(texture, findsNothing);
          await tester.tap(find.byTooltip('继续投屏'));
          await tester.pumpAndSettle();
          expect(keys.last, isNot(afterResume));
          await tester.tap(find.byTooltip('退出投屏'));
          await tester.pumpAndSettle();
        } else {
          await tester.tap(find.text('小窗'));
          await tester.pumpAndSettle();
          expect(texture, findsNothing);
          await tester.tap(find.text('收起小窗'));
          await tester.pumpAndSettle();
          session = 's2';
          await tester.tap(find.byTooltip('刷新虚拟机状态'));
          await tester.pumpAndSettle();
          expect(requests.last['sessionId'], 's2');
        }
        expect(keys.last, isNot(afterResume));
        expect(texture, findsOneWidget);
        await tester.pumpWidget(const SizedBox());
        await tester.idle();
        for (final key in keys) {
          expect(key, matches(RegExp(r'^[a-zA-Z0-9]+$')));
          expect(
            releases,
            contains(equals({'action': 'texture_release', 'textureKey': key})),
          );
          expect(
            requests.firstWhere(
              (args) => args['textureKey'] == key,
            )['sinceSeq'],
            -1,
          );
        }
        for (final args in requests) {
          expect(args['instanceId'], 'one');
          expect(args['preview'], true);
          expect(args['fast'], true);
          expect(args['texture'], true);
          expect(args['width'], 80);
          expect(args['height'], 48);
        }
      },
    );

    testWidgets(
      'texture protocol failure falls back to JPEG once, cast=$cast',
      (tester) async {
        int failures = 0;
        final cursors = <int>[];
        final releases = <Map>[];
        bool fail = !cast;
        messenger.setMockDecodedMessageHandler<String>(LocalBridge.channel, (
          message,
        ) async {
          final args = jsonDecode(message!)['args'] as Map;
          String ok(Object value) => jsonEncode({'ok': true, 'data': value});
          if (args['action'] == 'texture_release') {
            releases.add(args);
            return ok(true);
          }
          if (args['action'] == 'status')
            return ok({
              'instanceId': 'one',
              'sessionId': 's',
              'runtimeInstalled': true,
              'state': 'RUNNING',
              'active': true,
              'surfacePreview': true,
              'preview': true,
              'width': 80,
              'height': 48,
              'screenAvailable': true,
            });
          if (args['texture'] == true) {
            if (fail) failures++;
            if (fail && cast)
              return jsonEncode({'ok': false, 'error': 'surface unavailable'});
            return ok({
              'textureId': 1,
              'frameSeq': 42,
              'unchanged': args['sinceSeq'] == 42,
              'width': fail ? 800 : 80,
              'height': 48,
            });
          }
          cursors.add(args['sinceSeq']);
          return ok({
            'frameSeq': 12,
            'unchanged': cursors.last == 12,
            if (cursors.last != 12) 'jpeg': jpeg,
          });
        });
        await tester.pumpWidget(const MaterialApp(home: AndroidGuestVmPage()));
        await tester.pumpAndSettle();
        if (cast) {
          fail = true;
          await tester.tap(find.text('全屏'));
          await tester.pumpAndSettle();
        }
        await tester.pump(const Duration(milliseconds: 510));
        expect(failures, 1);
        expect(releases, isNotEmpty);
        expect(find.byType(Texture), findsNothing);
        expect(find.byType(Image), findsOneWidget);
        expect(cursors.first, -1);
        expect(cursors.last, 12);
        await tester.pumpWidget(const SizedBox());
      },
    );

    testWidgets(
      'fast JPEG, pinned input during a blocked frame, idle and resume, cast=$cast',
      (tester) async {
        tester.view.physicalSize = const Size(390, 860);
        tester.view.devicePixelRatio = 1;
        addTearDown(tester.view.reset);
        final since = <int>[];
        final taps = <Map>[];
        final screens = <Map>[];
        bool floating = false;
        final slowSwipe = Completer<void>();
        var noFrame = false;
        int swipes = 0;
        Completer<void>? slowFrame, slowInput;
        int seq = 12;
        messenger.setMockDecodedMessageHandler<String>(LocalBridge.channel, (
          message,
        ) async {
          final args = jsonDecode(message!)['args'] as Map;
          String ok(Object value) => jsonEncode({'ok': true, 'data': value});
          if (args['action'] == 'float') floating = args['show'];
          if (args['action'] == 'status' || args['action'] == 'float')
            return ok({
              'instanceId': 'guest',
              'sessionId': 's',
              'runtimeInstalled': true,
              'state': 'RUNNING',
              'active': true,
              'bootFinished': true,
              'screenAvailable': true,
              'preview': true,
              'overlayAllowed': true,
              'floating': floating,
            });
          if (args['action'] == 'swipe') {
            swipes++;
            await slowSwipe.future;
            return ok(true);
          }
          if (args['action'] == 'tap') {
            taps.add(args);
            if (slowInput != null) await slowInput.future;
            return ok(true);
          }
          screens.add(args);
          since.add(args['sinceSeq']);
          if (noFrame) return jsonEncode({'ok': false, 'error': 'NO_FRAME'});
          if (slowFrame != null) {
            await slowFrame.future;
            return ok({
              'unchanged': false,
              'frameSeq': 41,
              'jpeg': 'stale invalid data',
            });
          }
          final changed = since.last != seq;
          return ok({
            'frameSeq': seq,
            'unchanged': !changed,
            if (changed)
              (seq.isEven ? 'jpeg' : 'png'): seq.isEven ? jpeg : frame,
          });
        });
        await tester.pumpWidget(const MaterialApp(home: AndroidGuestVmPage()));
        await tester.pumpAndSettle();
        if (cast) {
          await tester.tap(find.text('全屏'));
          await tester.pumpAndSettle();
          expect(find.text('20 FPS'), findsOneWidget);
        }
        final image = cast
            ? find.descendant(
                of: find.byKey(const ValueKey('guest-cast-frame')),
                matching: find.byType(Image),
              )
            : find.byType(Image);
        expect(tester.widget<Image>(image).width, 80);
        expect(tester.widget<Image>(image).height, 48);
        final old = tester.widget<Image>(image).image;
        slowFrame = Completer<void>();
        await tester.pump(const Duration(milliseconds: 501));
        final blocked = since.length;
        await tester.pump(const Duration(seconds: 1));
        expect(since.length, blocked);
        slowInput = Completer<void>();
        await tester.tap(image);
        await tester.pump();
        await tester.tap(image);
        await tester.pump();
        expect(taps.length, 2);
        expect(taps.first['x'], inInclusiveRange(39, 40));
        expect(taps.first['y'], inInclusiveRange(23, 24));
        seq++;
        slowInput.complete();
        slowInput = null;
        await tester.pump();
        expect(since.length, blocked);
        slowFrame.complete();
        slowFrame = null;
        await tester.pump();
        await tester.pump();
        expect(since.length, blocked + 1);
        expect(since.last, 12);
        expect(tester.widget<Image>(image).image, isNot(same(old)));
        for (int i = 0; i < 9; i++) {
          await tester.pump(const Duration(milliseconds: 501));
        }
        final idle = since.length;
        await tester.pump(const Duration(milliseconds: 90));
        expect(since.length, idle);
        await tester.tap(image);
        await tester.pump();
        expect(since.length, idle + 1);
        await tester.pump(const Duration(milliseconds: 90));
        expect(since.length, greaterThan(idle + 1));
        tester.binding.handleAppLifecycleStateChanged(
          AppLifecycleState.inactive,
        );
        final paused = since.length;
        await tester.pump(const Duration(seconds: 1));
        expect(since.length, paused);
        tester.binding.handleAppLifecycleStateChanged(
          AppLifecycleState.resumed,
        );
        await tester.idle();
        await tester.pumpAndSettle();
        expect(since[paused], -1);
        noFrame = true;
        final beforeSwipe = since.length;
        final originalImage = tester.widget<Image>(image).image;
        await tester.dragFrom(
          tester.getCenter(image) - const Offset(60, 0),
          const Offset(120, 0),
        );
        await tester.pump();
        expect(swipes, 1);
        expect(since.length, greaterThan(beforeSwipe));
        expect(tester.widget<Image>(image).image, same(originalImage));
        noFrame = false;
        seq++;
        await tester.pump(const Duration(milliseconds: 95));
        await tester.pump();
        expect(since.last, -1);
        expect(tester.widget<Image>(image).image, isNot(same(originalImage)));
        final beforeRelease = since.length;
        slowSwipe.complete();
        await tester.pump();
        expect(since.length, greaterThan(beforeRelease));
        if (!cast) {
          await tester.tap(find.text('小窗'));
          await tester.pumpAndSettle();
          final atFloat = since.length;
          await tester.pump(const Duration(seconds: 1));
          expect(since.length, atFloat);
          await tester.tap(find.text('收起小窗'));
          await tester.idle();
          await tester.pumpAndSettle();
          expect(since[atFloat], -1);
        }
        for (final args in [...taps, ...screens]) {
          expect(args['instanceId'], 'guest');
          expect(args['sessionId'], 's');
        }
        for (final args in screens) {
          expect(args['action'], 'screen');
          expect(args['preview'], true);
          expect(args['fast'], true);
        }
        await tester.pumpWidget(const SizedBox());
      },
    );
  }

  testWidgets('rejects malformed/oversized frames and ambiguous encodings', (
    tester,
  ) async {
    final badSize = base64Decode(frame)
      ..[18] = 0x10
      ..[19] = 1;
    final tooManyPixels = base64Decode(frame)
      ..[18] = 12
      ..[22] = 12;
    final invalidJpeg = base64Decode(jpeg)..[4] = 0xff;
    final cases = <Map>[
      {'jpeg': jpeg, 'png': frame},
      {'jpeg': frame},
      {'png': jpeg},
      {'jpeg': base64Encode(invalidJpeg)},
      {'jpeg': base64Encode(base64Decode(jpeg).sublist(0, 75))},
      {'png': base64Encode(badSize)},
      {'png': base64Encode(tooManyPixels)},
      {'jpeg': jpeg, 'frameSeq': -1},
      {'jpeg': jpeg, 'unchanged': true},
    ];
    messenger.setMockDecodedMessageHandler<String>(LocalBridge.channel, (
      message,
    ) async {
      final args = jsonDecode(message!)['args'];
      String ok(Object value) => jsonEncode({'ok': true, 'data': value});
      if (args['action'] == 'status')
        return ok({
          'instanceId': 'guest',
          'sessionId': 's',
          'runtimeInstalled': true,
          'preview': true,
          'screenAvailable': true,
          'active': true,
          'state': 'RUNNING',
        });
      expect(args['sinceSeq'], -1);
      return ok({'frameSeq': 2, 'unchanged': false, ...cases.removeAt(0)});
    });
    await tester.pumpWidget(const MaterialApp(home: AndroidGuestVmPage()));
    await tester.pump();
    for (int left = cases.length; left > 0; left--) {
      expect(find.byType(Image), findsNothing);
      await tester.tap(find.byTooltip('刷新虚拟机状态'));
      await tester.pump();
      expect(cases.length, left - 1);
    }
    expect(find.byType(Image), findsNothing);
    await tester.pumpWidget(const SizedBox());
  });

  testWidgets(
    'v4 full-screen preview uses a private cursor and resets it on resume',
    (tester) async {
      final since = <int>[];
      messenger.setMockDecodedMessageHandler<String>(LocalBridge.channel, (
        message,
      ) async {
        final args = jsonDecode(message!)['args'];
        String ok(Object value) => jsonEncode({'ok': true, 'data': value});
        if (args['action'] == 'status')
          return ok({
            'instanceId': 'i',
            'sessionId': 's',
            'state': 'RUNNING',
            'preview': true,
            'screenAvailable': true,
            'active': true,
          });
        expect(args['action'], 'screen');
        expect(args['preview'], true);
        expect(args['sessionId'], 's');
        since.add(args['sinceSeq']);
        return ok({
          'frameSeq': 0,
          'unchanged': since.last == 0,
          if (since.last != 0) 'png': frame,
        });
      });
      await tester.pumpWidget(const MaterialApp(home: AndroidGuestVmPage()));
      await tester.pumpAndSettle();
      await tester.tap(find.text('全屏'));
      await tester.pumpAndSettle();
      expect(since.where((v) => v == -1).length, 2);
      await tester.pump(const Duration(milliseconds: 260));
      await tester.pump();
      expect(since.last, 0);
      expect(find.byKey(const ValueKey('guest-cast-frame')), findsOneWidget);
      await tester.tap(find.byTooltip('暂停投屏'));
      await tester.pumpAndSettle();
      await tester.tap(find.byTooltip('继续投屏'));
      await tester.pumpAndSettle();
      expect(since.where((v) => v == -1).length, 3);
      await tester.pumpWidget(const SizedBox());
    },
  );

  for (final vmos in [false, true]) {
    testWidgets(
      'cast ${vmos ? "VMOS+" : "internal"} keeps input in the fitted guest and pauses',
      (tester) async {
        tester.view.physicalSize = const Size(320, 710);
        tester.view.devicePixelRatio = 1;
        addTearDown(tester.view.reset);
        final actions = <Map>[];
        var captures = 0;
        var fail = false;
        var missing = false;
        Completer<void>? pending;
        messenger.setMockDecodedMessageHandler<String>(LocalBridge.channel, (
          message,
        ) async {
          final req = jsonDecode(message!);
          expect(
            req['method'],
            vmos ? 'androidVmosControl' : 'androidGuestVmControl',
          );
          final args = req['args'] as Map;
          if (!vmos && args['action'] != 'status') {
            expect(args.remove('instanceId'), 'guest-a');
            expect(args.remove('sessionId'), 'session-1');
          } else {
            expect(args.containsKey('instanceId'), isFalse);
            expect(args.containsKey('sessionId'), isFalse);
          }
          String ok(dynamic data) => jsonEncode({'ok': true, 'data': data});
          switch (args['action']) {
            case 'status':
              return ok({
                if (!vmos) ...{
                  'instanceId': 'guest-a',
                  'sessionId': 'session-1',
                },
                'active': true,
                'screenAvailable': true,
                'state': 'RUNNING',
              });
            case 'screen':
              captures++;
              if (pending != null) await pending.future;
              if (missing) {
                return jsonEncode({
                  'ok': false,
                  'error': 'java.io.IOException: NO_FRAME',
                });
              }
              if (fail) return jsonEncode({'ok': false, 'error': '客体断开'});
              return ok(frame);
            default:
              actions.add(args);
              return ok(true);
          }
        });
        await tester.pumpWidget(
          MaterialApp(
            home: vmos
                ? const AndroidGuestVmPage.vmos()
                : const AndroidGuestVmPage(),
          ),
        );
        await tester.pumpAndSettle();
        await tester.tap(find.text(vmos ? '投屏' : '全屏'));
        await tester.pumpAndSettle();
        final image = find.byKey(const ValueKey('guest-cast-frame'));
        expect(image, findsOneWidget);
        if (!vmos) {
          missing = true;
          await tester.pump(const Duration(milliseconds: 510));
          await tester.pump();
          expect(image, findsNothing);
          expect(find.text('重新获取画面'), findsNothing);
          missing = false;
          await tester.pump(const Duration(milliseconds: 510));
          await tester.pump();
          expect(image, findsOneWidget);
        }
        final center = tester.getCenter(image);
        await tester.tapAt(center - const Offset(0, 135));
        await tester.pump();
        expect(actions, isEmpty);
        await tester.tapAt(center);
        await tester.pump();
        expect(actions.last, {'action': 'tap', 'x': 40, 'y': 24});
        await tester.dragFrom(
          center - const Offset(80, 0),
          const Offset(160, 0),
        );
        await tester.pump();
        expect(actions.last, {
          'action': 'swipe',
          'x': 20,
          'y': 24,
          'endX': 60,
          'endY': 24,
        });
        await tester.tap(find.byTooltip('客体主页'));
        await tester.pump();
        expect(actions.last, {'action': 'key', 'key': 'home'});
        await tester.tap(find.byTooltip('暂停投屏'));
        await tester.pump();
        final before = captures;
        await tester.tapAt(center);
        await tester.pump(const Duration(seconds: 3));
        expect(actions.length, 3);
        expect(captures, before);
        pending = Completer<void>();
        await tester.tap(find.byTooltip('继续投屏'));
        await tester.pump();
        await tester.pump(const Duration(seconds: 3));
        expect(captures, before + 1);
        fail = true;
        pending.complete();
        await tester.pumpAndSettle();
        expect(find.text('客体断开'), findsOneWidget);
        expect(image, findsNothing);
        fail = false;
        await tester.tap(find.text('重新获取画面'));
        await tester.pumpAndSettle();
        expect(image, findsOneWidget);
        await tester.tap(find.byTooltip('旋转画面'));
        await tester.pumpAndSettle();
        await tester.tapAt(tester.getCenter(image) + const Offset(0, 100));
        await tester.pump();
        expect(actions.last['x'], greaterThan(40));
        expect(actions.last['y'], inInclusiveRange(23, 24));
        await tester.tap(find.byTooltip('隐藏工具栏'));
        await tester.pump();
        expect(find.byTooltip('客体主页'), findsNothing);
        await tester.tap(find.byTooltip('显示工具栏'));
        await tester.pump();
        tester.view.physicalSize = const Size(710, 320);
        await tester.pumpAndSettle();
        await tester.tap(find.byTooltip('刷新上限'));
        await tester.pumpAndSettle();
        await tester.tap(find.text('每秒最多 4 帧'));
        await tester.pumpAndSettle();
        expect(find.text('4 FPS'), findsOneWidget);
        tester.binding.handleAppLifecycleStateChanged(
          AppLifecycleState.inactive,
        );
        final inactive = captures;
        await tester.pump(const Duration(seconds: 2));
        expect(captures, inactive);
        tester.binding.handleAppLifecycleStateChanged(
          AppLifecycleState.resumed,
        );
        await tester.pumpAndSettle();
        expect(captures, greaterThan(inactive));
        await tester.tap(find.byTooltip('退出投屏'));
        await tester.pumpAndSettle();
        expect(image, findsNothing);
        await tester.pumpWidget(const SizedBox());
      },
    );
  }
}
