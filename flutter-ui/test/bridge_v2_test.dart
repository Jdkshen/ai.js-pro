import 'dart:async';
import 'dart:convert';
import 'dart:io';

import 'package:flutter_test/flutter_test.dart';

import '../lib/bridge.dart';

void main() {
  TestWidgetsFlutterBinding.ensureInitialized();
  final messenger =
      TestDefaultBinaryMessengerBinding.instance.defaultBinaryMessenger;
  late List<Map<String, dynamic>> requests;
  late FutureOr<String?> Function(Map<String, dynamic>) respond;

  String success(Map<String, dynamic> request, Object? data) => jsonEncode({
    'bridgeProtocol': 2,
    'requestId': request['requestId'],
    'ok': true,
    'data': data,
  });

  Future<void> connect({
    String session = 'page',
    String probe = 'appearance',
  }) async {
    respond = (q) {
      expect(q['bridgeMaxProtocol'], 2);
      expect(q.containsKey('requestId'), isFalse);
      return jsonEncode({
        'ok': true,
        'data': {
          'bridgeProtocol': 2,
          'bridgeSession': session,
          'bridgeMethods': [
            'tasks',
            'logs',
            'liveLogs',
            'run',
            'hostedRun',
            'stopTasks',
            'projectBuild',
            'projectBuildInstall',
          ],
        },
      });
    };
    await LocalBridge.call(probe);
  }

  setUp(() {
    requests = [];
    messenger.setMockMessageHandler(LocalBridge.channel.name, (message) async {
      final text = LocalBridge.channel.codec.decodeMessage(message)!;
      final q = jsonDecode(text) as Map<String, dynamic>;
      requests.add(q);
      final response = await respond(q);
      return response == null
          ? null
          : LocalBridge.channel.codec.encodeMessage(response);
    });
  });

  tearDown(() async {
    respond = (_) => '{"ok":true,"data":{}}';
    await LocalBridge.call('appearance');
    messenger.setMockMessageHandler(LocalBridge.channel.name, null);
  });

  test(
    'shared v2 samples serialize arguments and unwrap the same response data',
    () async {
      await connect();
      final samples = jsonDecode(
        File('test/fixtures/bridge_v2.json').readAsStringSync(),
      ) as List;
      for (final sample in samples) {
        respond = (q) {
          expect(q['method'], sample['method']);
          expect(q['args'], sample['args']);
          expect(q['bridgeProtocol'], 2);
          return success(q, sample['data']);
        };
        expect(
          await LocalBridge.call(sample['method'], sample['args']),
          sample['data'],
        );
      }
    },
  );

  test('a malformed hosted run reply never retries or falls back to run', () async {
    await connect();
    respond = (q) => success(q, {});
    await expectLater(
      LocalBridge.call('hostedRun', {'path': '/scripts/demo'}),
      throwsA(
        isA<BridgeRequestError>()
            .having((e) => e.errorCode, 'errorCode', 'BRIDGE_BAD_REPLY')
            .having((e) => e.unknownOutcome, 'unknownOutcome', true),
      ),
    );
    expect(requests.map((q) => q['method']), ['appearance', 'hostedRun']);
  });

  test('call preserves operation identity and unknown outcome on lost install reply', () async {
    await connect();
    respond = (_) => null;
    await expectLater(
      LocalBridge.call('projectBuildInstall', {'id': 'job'}),
      throwsA(
        isA<BridgeRequestError>()
            .having((e) => e.errorCode, 'errorCode', 'BRIDGE_DISCONNECTED')
            .having((e) => e.unknownOutcome, 'unknownOutcome', true)
            .having((e) => e.requestId, 'requestId', 'page.1'),
      ),
    );
    expect(
      requests.where((q) => q['method'] == 'projectBuildInstall'),
      hasLength(1),
    );
  });

  test('v1 host stays on legacy framing, new host negotiates each advertised method', () async {
    respond = (_) => '{"ok":true,"data":{}}';
    await LocalBridge.bootstrap();
    await LocalBridge.call('run', {'path': 'example.js'});
    expect(requests.last, {
      'method': 'run',
      'args': {'path': 'example.js'},
    });
    await connect(probe: 'bootstrap');
    respond = (q) => success(q, true);
    expect(await LocalBridge.call('run', {'path': 'example.js'}), true);
    expect(requests.last['requestId'], startsWith('page.'));
    expect(requests.last['bridgeProtocol'], 2);
    final first = requests.last['requestId'];
    await LocalBridge.call('run', {'path': 'example.js'});
    expect(requests.last['requestId'], isNot(first));
    respond = (_) => '{"ok":true,"data":null}';
    await LocalBridge.call('unadvertised');
    expect(requests.last.keys, unorderedEquals(['method', 'args']));
  });

  test(
    'retained isolate negotiates again without repeating the previous command',
    () async {
      await connect();
      respond = (q) {
        if (q['method'] == 'appearance') {
          return jsonEncode({
            'ok': true,
            'data': {
              'bridgeProtocol': 2,
              'bridgeSession': 'replacement',
              'bridgeMethods': ['tasks'],
            },
          });
        }
        return jsonEncode({
          'ok': false,
          'bridgeProtocol': 2,
          'requestId': q['requestId'],
          'errorCode': 'BRIDGE_SESSION',
          'message': 'changed',
          'retryable': false,
          'unknownOutcome': false,
        });
      };
      final result = await LocalBridge.callEnvelope('run', {'path': 'demo.js'});
      expect(result['errorCode'], 'BRIDGE_SESSION');
      await Future<void>.delayed(Duration.zero);
      respond = (q) => success(q, true);
      await LocalBridge.call('tasks');
      expect(requests.last['requestId'], startsWith('replacement.'));
      expect(requests.map((q) => q['method']), [
        'appearance',
        'run',
        'appearance',
        'tasks',
      ]);
    },
  );

  test(
    'wrong correlation, missing fields or a lost reply never replay the write',
    () async {
      await connect();
      for (final bad in ['{"ok":true,"data":false}', 'invalid', null]) {
        final before = requests.length;
        respond = (_) => bad;
        final result = await LocalBridge.callEnvelope('projectBuild', {
          'path': '/project',
        });
        expect(result['ok'], isFalse);
        expect(result['unknownOutcome'], isTrue);
        expect(result['retryable'], isFalse);
        expect(requests.length, before + 1);
      }
      respond = (q) => jsonEncode({
        'ok': true,
        'bridgeProtocol': 2,
        'requestId': q['requestId'],
      });
      expect(
        (await LocalBridge.callEnvelope('tasks'))['errorCode'],
        'BRIDGE_BAD_REPLY',
      );
      respond = (q) => jsonEncode({
        'ok': false,
        'bridgeProtocol': 2,
        'requestId': q['requestId'],
        'errorCode': 'BRIDGE_FAILED',
        'message': 'partial',
        'retryable': true,
        'unknownOutcome': true,
      });
      expect(
        (await LocalBridge.callEnvelope('tasks'))['errorCode'],
        'BRIDGE_BAD_REPLY',
      );
    },
  );

  test(
    'queue rejection is retryable but never automatically retried',
    () async {
      await connect();
      respond = (q) => jsonEncode({
        'ok': false,
        'requestId': q['requestId'],
        'bridgeProtocol': 2,
        'errorCode': 'BRIDGE_BUSY',
        'retryable': true,
        'unknownOutcome': false,
        'retryAfterMs': 1000,
        'message': '稍后重试',
      });
      await expectLater(
        LocalBridge.call('stopTasks', {
          'tokens': ['script:1'],
        }),
        throwsA(isA<BridgeBusyError>()),
      );
      expect(requests.where((q) => q['method'] == 'stopTasks'), hasLength(1));
    },
  );

  test(
    'cancelling a page only releases its own wait, late reply ignored',
    () async {
      await connect();
      final a = BridgeReadScope();
      final b = BridgeReadScope();
      final first = Completer<String?>();
      final second = Completer<String?>();
      respond = (q) {
        if (q['method'] == 'cancelBridgeWait') return success(q, true);
        return q['method'] == 'tasks' ? first.future : second.future;
      };
      final cancelled = expectLater(
        a.read('tasks'),
        throwsA(isA<StateError>()),
      );
      final other = b.read('liveLogs');
      final id = requests[1]['requestId'];
      a.dispose();
      await cancelled;
      expect(requests.last['method'], 'cancelBridgeWait');
      expect(requests.last['args'], {'requestId': id});
      first.complete(success(requests[1], 'late'));
      second.complete(success(requests[2], 'kept'));
      expect(await other, 'kept');
      b.dispose();
      expect(requests.map((q) => q['method']), [
        'appearance',
        'tasks',
        'liveLogs',
        'cancelBridgeWait',
      ]);
    },
  );

  for (final method in ['run', 'hostedRun']) {
    testWidgets(
      '$method timeout marks outcome unknown and releases exactly one wait',
      (tester) async {
        await connect();
        final lost = Completer<String?>();
        respond = (q) => q['method'] == method ? lost.future : success(q, true);
        final result = LocalBridge.callEnvelope(method, {'path': 'example.js'});
        await tester.pump(const Duration(seconds: 21));
        final failure = await result;
        expect(failure['errorCode'], 'BRIDGE_TIMEOUT');
        expect(failure['unknownOutcome'], true);
        expect(requests.map((q) => q['method']), [
          'appearance',
          method,
          'cancelBridgeWait',
        ]);
        expect(requests.last['args']['requestId'], requests[1]['requestId']);
        lost.complete(success(requests[1], true));
        await tester.pump();
      },
    );
  }
}
