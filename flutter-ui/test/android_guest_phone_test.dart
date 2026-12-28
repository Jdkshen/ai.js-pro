import 'dart:convert';

import 'package:flutter/material.dart';
import 'package:flutter_test/flutter_test.dart';

import '../lib/bridge.dart';
import '../lib/main.dart';

void main() {
  for (final changed in [false, true]) {
    testWidgets('phone settings use the opened session (changed=$changed)', (
      tester,
    ) async {
      tester.view.physicalSize = const Size(340, 780);
      tester.view.devicePixelRatio = 1;
      addTearDown(tester.view.reset);
      final messenger =
          TestDefaultBinaryMessengerBinding.instance.defaultBinaryMessenger;
      addTearDown(
        () => messenger.setMockDecodedMessageHandler<String>(
          LocalBridge.channel,
          null,
        ),
      );
      String ok(dynamic data) => jsonEncode({'ok': true, 'data': data});
      final ops = <String>[];
      bool switched = false;
      messenger.setMockDecodedMessageHandler<String>(LocalBridge.channel, (
        message,
      ) async {
        final req = jsonDecode(message!);
        if (req['method'] == 'mcpState') return ok({'running': false});
        final args = req['args'];
        if (args['action'] == 'guest_phone') {
          expect(args['instanceId'], 'test-phone');
          expect(args['sessionId'], 'one');
          final op = args['op'] as String;
          ops.add(op);
          const style = {'night': 'no', 'clock': '24', 'font': '1.0'};
          return ok({
            'phone': style,
            'guest': {...style, 'font': null},
            'canRestore': op == 'sync',
          });
        }
        return ok({
          'state': 'RUNNING',
          'active': true,
          'bootCompleted': true,
          'runtimeInstalled': true,
          'imageInstalled': true,
          'sessionId': switched ? 'two' : 'one',
          'instanceId': 'test-phone',
          'phoneIntegration': true,
          'network': {'hostTransport': 'cellular', 'metered': true},
        });
      });
      await tester.pumpWidget(const MaterialApp(home: AndroidGuestVmPage()));
      await tester.pumpAndSettle();
      Future<void> tap(String text) async {
        final target = find.text(text);
        await tester.ensureVisible(target);
        await tester.pumpAndSettle();
        await tester.tap(target);
        await tester.pumpAndSettle();
      }

      await tap('参数');
      switched = changed;
      await tap('手机与系统');
      if (changed) {
        expect(find.textContaining('会话已变化'), findsOneWidget);
        expect(ops, isEmpty);
      } else {
        expect(find.text('网络与移动数据'), findsOneWidget);
        expect(find.text('移动数据'), findsOneWidget);
        expect(find.textContaining('默认字号'), findsOneWidget);
        expect(find.textContaining('null×'), findsNothing);
        await tap('同步手机显示');
        expect(ops, ['inspect', 'sync']);
        expect(find.text('恢复显示原值'), findsOneWidget);
        await tap('恢复显示原值');
        expect(ops, ['inspect', 'sync', 'restore']);
      }
      await tester.pumpWidget(const SizedBox());
    });
  }
}
