import 'dart:async';
import 'dart:convert';

import 'package:flutter/material.dart';
import 'package:flutter/services.dart';
import 'package:flutter_test/flutter_test.dart';

import '../lib/bridge.dart';
import '../lib/main.dart';

void main() {
  TestWidgetsFlutterBinding.ensureInitialized();
  final messenger =
      TestDefaultBinaryMessengerBinding.instance.defaultBinaryMessenger;
  final List<Map> calls = [];
  int modeRequests = 0;
  int id = -1;
  final slots = <int, int>{};
  final shown = <int>{};
  bool multi = false;
  int? busySlot;
  bool staleTriple = false;
  bool staleFrame = false;
  int? unavailableFrame;
  bool preview = false;
  bool floatingAvailable = false;
  bool authorized = true;
  bool running = true;
  const clearCheck = <String, dynamic>{'verified': true, 'residuals': []};
  const oldCheck = <String, dynamic>{
    'verified': true,
    'residuals': [
      {'displayId': 35, 'name': 'vd2', 'width': 720, 'height': 1591},
      {'displayId': 19, 'name': 'vd2', 'width': 720, 'height': 1591},
    ],
  };
  Map<String, dynamic>? systemCheck;
  List<Map<String, Object>> services = [];
  String? cleanupError;
  bool cleanupStuck = false;
  bool ignoreStop = false;
  Map<String, Object>? backend;
  Map<String, Object> internalBackend({required bool connected}) => {
    'backend': 'internal-adb',
    'backendRunning': connected,
    'backendAuthorized': connected,
    'backendOnDemand': true,
  };
  String? tripleError;
  bool stale = false;
  String? scriptStatus;
  List<Map<String, dynamic>> scripts = [];
  bool? trusted;
  List<String> pending = [];
  bool failList = false;
  String? iconRevision;
  Map<String, Object>? gameStatus;
  String? delayOp;
  String clockOrientation = 'unspecified';
  int? delaySlot;
  late Completer<void> gate;
  List<Object?> getOps() => calls.map((c) => c['op']).toList();

  setUp(() {
    id = -1;
    modeRequests = 0;
    slots.clear();
    shown.clear();
    multi = false;
    busySlot = null;
    staleTriple = false;
    staleFrame = false;
    unavailableFrame = null;
    preview = false;
    floatingAvailable = false;
    authorized = true;
    running = true;
    systemCheck = clearCheck;
    services = [];
    cleanupError = null;
    cleanupStuck = false;
    ignoreStop = false;
    backend = null;
    tripleError = null;
    stale = false;
    scriptStatus = 'ATTACHED';
    scripts = [];
    trusted = null;
    pending = [];
    failList = false;
    iconRevision = null;
    gameStatus = null;
    delayOp = null;
    delaySlot = null;
    clockOrientation = 'unspecified';
    calls.clear();
    messenger.setMockDecodedMessageHandler<String>(LocalBridge.channel, (
      message,
    ) async {
      final req = jsonDecode(message!);
      if (req['method'] == 'ownDisplayControl') {
        // An upgrade may leave a previous selection in the host preferences.
        modeRequests++;
        return jsonEncode({
          'ok': true,
          'data': {'ok': true, 'mode': 'own', 'active': false},
        });
      }
      if (req['method'] == 'privilegeControl') {
        expectSync(req['args']['action'], anyOf('discover', 'state'));
        return jsonEncode({
          'ok': true,
          'data': {'selected': true, 'paired': false},
        });
      }
      if (req['method'] == 'logAppearance') {
        return jsonEncode({'ok': true, 'data': {}});
      }
      if (req['method'] == 'liveLogs') {
        return jsonEncode({
          'ok': true,
          'data': {
            'version': 1,
            'generation': 0,
            'content': '12:30:00.000/I: demo.js: 日志已接收',
          },
        });
      }
      if (req['method'] == 'scriptsRoot') {
        return jsonEncode({
          'ok': true,
          'data': {'path': '/scripts', 'samples': '/samples'},
        });
      }
      if (req['method'] == 'list') {
        final path = req['args']['path'];
        return jsonEncode({
          'ok': true,
          'data': [
            {'name': 'demo.js', 'path': '$path/demo.js'},
            {'name': 'module.mjs', 'path': '$path/module.mjs'},
            {'name': 'hide.txt', 'path': '$path/hide.txt'},
            {
              'name': '项目',
              'directory': true,
              'project': true,
              'path': '$path/project',
            },
          ],
        });
      }
      expectSync(req['method'], 'virtualDisplayControl');
      final args = req['args'] as Map;
      calls.add(args);
      String ok(Map reply) => jsonEncode({
        'ok': true,
        'data': {'ok': true, ...reply},
      });
      final op = args['op'];
      if (op == delayOp && (delaySlot == null || args['slot'] == delaySlot))
        await gate.future;
      if (op == 'comparePage') return ok({});
      if (op == 'appSettings') return ok({'opened': true});
      if (op == 'sampleFps') {
        return ok({
          'slot': 1, 'displayId': id, 'package': 'test.app',
          'appLayerFps': 55.23, 'previewFps': 29.97, 'spanMs': 840, 'frameCount': 47,
        });
      }
      if (op == 'gameFps') {
        if (args['action'] != 'status') {
          gameStatus = {'supported': true, 'enabled': args['action'] == 'enable'};
        }
        return ok(gameStatus!);
      }
      if (op == 'appIcon') {
        expectSync(args.keys, unorderedEquals(['op', 'packageName']));
        if (args['packageName'] != 'org.example.clock') return ok({'ok': false});
        return ok({
          'png': 'iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAYAAAAfFcSJAAAADUlEQVQIW2P4//8/AwAI/AL+KDvTAAAAAElFTkSuQmCC',
        });
      }
      if (op == 'apps') {
        if (failList) return jsonEncode({'ok': false, 'error': '读取失败'});
        return ok({
          'apps': [
            {
              'label': '时钟',
              'packageName': 'org.example.clock',
              'pendingPermissions': pending,
              'orientation': clockOrientation,
              if (gameStatus != null) 'game': true,
              if (iconRevision != null) 'iconKey': iconRevision,
            },
            {'label': '设置', 'packageName': 'com.android.settings'},
            if (iconRevision != null)
              for (var i = 0; i < 100; i++)
                {'label': '示例 $i', 'packageName': 'org.demo.$i', 'iconKey': '1'},
          ],
        });
      }
      if (op == 'authorize') authorized = true;
      if ((op == 'start' || op == 'triple') &&
          backend?['backend'] == 'internal-adb' &&
          backend?['backendOnDemand'] == true) {
        backend = internalBackend(connected: true);
      }
      if (op == 'triple') {
        if (tripleError != null) {
          return ok({
            'ok': false,
            'screens': [
              for (int i = 1; i <= 3; i++)
                {'slot': i, 'ok': false, 'error': tripleError},
            ],
            'error': '已完成 0/3 屏，请查看每屏结果',
          });
        }
        for (int i = 1; i <= 3; i++) {
          slots.putIfAbsent(i, () => 100 + i);
          shown.add(slots[i]!);
        }
        return ok({
          'ok': busySlot == null,
          'screens': [
            for (int i = 1; i <= 3; i++)
              {
                'slot': i,
                'displayId': staleTriple && i == 1 ? 999 : slots[i],
                'ok': i != busySlot,
                if (i == busySlot) 'code': 'VD_SCRIPT_BUSY',
                if (args['mode'] == 'run') 'status': 'ATTACHED',
              },
          ],
        });
      }
      final slot = args['slot'] as int;
      if (multi) {
        id = slots[slot] ?? -1;
        preview = shown.contains(id);
      }
      if (op == 'thumbnail') {
        expectSync(id, greaterThan(0));
        expectSync(args['displayId'], id);
        if (unavailableFrame == slot)
          return ok({'ok': false, 'error': 'NO_FRAME'});
        return ok({
          'displayId': staleFrame && slot == 2 ? 9999 : id,
          // One transparent pixel. The preview uses the platform image decoder.
          'jpeg': 'iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAYAAAAfFcSJAAAADUlEQVQIW2P4//8/AwAI/AL+KDvTAAAAAElFTkSuQmCC',
        });
      }
      if (op == 'start') id = multi ? (slots[slot] = 80 + slot) : 27;
      if (['launch', 'preview', 'stop', 'script'].contains(op)) {
        expectSync(args['displayId'], id);
        expectSync(id, greaterThan(0));
      }
      if (op == 'stopScript') {
        expectSync(args['displayId'], id);
        scripts = scripts.where((s) => s['runId'] != args['runId']).toList();
      }
      if (op == 'script' && stale) id = 92;
      if (op == 'launch' && stale) {
        id = 55;
        return ok({'ok': false, 'error': '虚拟屏已切换'});
      }
      if (op == 'preview') {
        preview = args['on'] as bool;
        if (multi && preview) shown.add(id);
        if (multi && !preview) shown.remove(id);
      }
      if (op == 'stop' && !ignoreStop) {
        shown.remove(id);
        if (multi) slots.remove(slot);
        preview = false;
        id = -1;
      }
      if (op == 'cleanup') {
        if (cleanupError != null)
          return ok({'ok': false, 'error': cleanupError});
        if (!cleanupStuck) {
          services = [];
          systemCheck = clearCheck;
        }
      }
      return ok({
        'shizukuRunning': running,
        if (systemCheck != null) 'systemCheck': systemCheck,
        if (op == 'inspectLegacy' || op == 'cleanup')
          'legacyServices': services,
        ...?backend,
        if (multi) ...{
          'screens': [
            for (int n = 1; n <= 3; n++)
              {
                'slot': n,
                'displayId': slots[n] ?? -1,
                'active': slots.containsKey(n),
                'width': 720 * n,
                'height': 1600,
                'dpi': 320,
              },
          ],
        },
        'shizukuAuthorized': authorized,
        'phone': {'width': 1080, 'height': 2400, 'dpi': 440},
        'active': id > 0,
        if (trusted != null) 'trustedDisplay': trusted,
        'displayId': id,
        'previewActive': preview,
        'floatingAvailable': floatingAvailable,
        'floating': floatingAvailable && preview,
        if (op == 'script') 'status': scriptStatus,
        if (op == 'stopScript') 'stopRequested': true,
        'scripts': scripts,
        'width': 720,
        'height': 1591,
        'dpi': 320,
      });
    });
  });
  tearDown(
    () => messenger.setMockDecodedMessageHandler<String>(
      LocalBridge.channel,
      null,
    ),
  );

  Future<void> open(WidgetTester tester, {bool dark = false}) async {
    tester.view.physicalSize = const Size(320, 780);
    tester.view.devicePixelRatio = 1;
    addTearDown(tester.view.reset);
    await tester.pumpWidget(
      MaterialApp(
        theme: dark ? ThemeData.dark() : ThemeData.light(),
        home: const VirtualDisplayPage(),
      ),
    );
    await tester.pumpAndSettle();
  }

  Future<void> tap(WidgetTester tester, String label) async {
    await tester.tap(find.text(label));
    await tester.pumpAndSettle();
  }

  testWidgets('游戏限帧只按包读取，明确确认后才写入或恢复，不启动应用', (tester) async {
    gameStatus = {'supported': true, 'enabled': false};
    await open(tester, dark: true);
    expect(find.byTooltip('游戏限帧'), findsOneWidget);
    expect(getOps(), ['status', 'apps']);
    calls.clear();
    Future<void> showSetting() async {
      await tester.tap(find.byTooltip('游戏限帧'));
      await tester.pumpAndSettle();
      expect(find.textContaining('会同时影响主屏'), findsOneWidget);
      expect(find.textContaining('手动恢复'), findsOneWidget);
    }

    await showSetting();
    await tap(tester, '取消');
    expect(calls.single['action'], 'status');
    await showSetting();
    await tap(tester, '开启 30 帧限制');
    expect(find.text('已请求系统限制为 30 帧'), findsOneWidget);
    await tap(tester, '关闭');
    await showSetting();
    await tap(tester, '恢复原设置');
    expect(find.text('已恢复原设置'), findsOneWidget);
    await tap(tester, '关闭');
    expect(calls, [
      for (final action in ['status', 'status', 'enable', 'status', 'restore'])
        {'op': 'gameFps', 'package': 'org.example.clock', 'action': action},
    ]);
    expect(tester.takeException(), isNull);
  });

  testWidgets('不支持或状态读取失败的游戏不提供限帧操作', (tester) async {
    gameStatus = {'supported': false, 'message': '系统未将应用识别为游戏'};
    await open(tester);
    for (final reason in ['系统未将应用识别为游戏', '当前服务不可用']) {
      await tester.tap(find.byTooltip('游戏限帧'));
      await tester.pumpAndSettle();
      expect(find.text(reason), findsOneWidget);
      expect(find.text('开启 30 帧限制'), findsNothing);
      expect(find.text('恢复原设置'), findsNothing);
      await tap(tester, '关闭');
      gameStatus = {'ok': false, 'error': '当前服务不可用'};
    }
    expect(calls.skip(2).map((c) => c['action']), ['status', 'status']);
  });

  testWidgets('按需读取可启动入口图标，搜索复用并在切换别名后更新', (tester) async {
    iconRevision = 'Clock:1';
    await open(tester);
    final icons = calls.where((c) => c['op'] == 'appIcon');
    int clockCalls() =>
        icons.where((c) => c['packageName'] == 'org.example.clock').length;
    expect(clockCalls(), 1);
    expect(icons.length, lessThan(20));
    expect(find.byIcon(Icons.apps_rounded), findsWidgets);
    await tester.enterText(find.byType(TextField), '示例 99');
    await tester.pumpAndSettle();
    expect(icons.last['packageName'], 'org.demo.99');
    expect(find.byIcon(Icons.apps_rounded), findsOneWidget);
    await tester.enterText(find.byType(TextField), '时钟');
    await tester.pumpAndSettle();
    expect(clockCalls(), 1);
    expect(find.byType(Image), findsOneWidget);
    iconRevision = 'ClockHoliday:1';
    await tester.tap(find.byTooltip('刷新虚拟屏和应用'));
    await tester.pumpAndSettle();
    expect(clockCalls(), 2);
    expect(tester.takeException(), isNull);
  });

  testWidgets('旧版选过自有界面也直接显示多屏控件，不查询模式或显示切换栏', (tester) async {
    multi = true;
    backend = internalBackend(connected: false);
    await open(tester);
    expect(modeRequests, 0);
    expect(getOps(), ['status', 'apps']);
    expect(find.byKey(const ValueKey('vd-connection-settings')), findsOneWidget);
    expect(find.text('选择应用'), findsOneWidget);
    expect(find.text('Shell'), findsNothing);
    expect(find.textContaining('自有界面'), findsNothing);
    expect(find.textContaining('UID'), findsNothing);
    await tester.tap(find.byTooltip('刷新虚拟屏和应用'));
    await tester.pumpAndSettle();
    expect(modeRequests, 0);
    expect(find.text('启动验证'), findsNothing);
  });

  testWidgets('系统残留与内置待命分开显示，取消不清理，确认仅传核验过的屏号和旧进程', (tester) async {
    multi = true;
    backend = internalBackend(connected: false);
    systemCheck = oldCheck;
    services = [
      {'pid': 491, 'startTicks': '763345'},
    ];
    await open(tester, dark: true);
    expect(find.text('尚未启动'), findsNothing);
    expect(find.textContaining('ID 19、35'), findsOneWidget);
    expect(getOps(), ['status', 'apps']);
    await tap(tester, '检查旧服务');
    expect(find.textContaining('未保存的内容可能丢失'), findsOneWidget);
    expect(find.textContaining('不会处理其他应用'), findsOneWidget);
    await tap(tester, '取消');
    expect(getOps(), ['status', 'apps', 'inspectLegacy']);
    await tap(tester, '检查旧服务');
    await tap(tester, '确认清理');
    expect(calls.last, {
      'op': 'cleanup',
      'slot': 1,
      'confirm': true,
      'displayIds': [19, 35],
      'legacyServices': [
        {'pid': 491, 'startTicks': '763345'},
      ],
    });
    expect(find.text('尚未启动'), findsOneWidget);
    expect(find.textContaining('已核验'), findsOneWidget);
  });

  testWidgets('旧进程无屏也需单独确认，复核仍在时不报成功', (tester) async {
    multi = true;
    services = [
      {'pid': 512, 'startTicks': '126807'},
    ];
    cleanupStuck = true;
    await open(tester);
    await tap(tester, '检查旧服务');
    expect(find.textContaining('发现 1 个旧服务'), findsOneWidget);
    await tap(tester, '确认清理');
    expect(calls[calls.length - 2]['displayIds'], isEmpty);
    expect(getOps().last, 'status');
    expect(find.textContaining('未确认清理完成'), findsOneWidget);
    expect(find.textContaining('已核验'), findsNothing);
    expect(find.text('尚未启动'), findsNothing);
    await tester.tap(find.byTooltip('刷新虚拟屏和应用'));
    await tester.pumpAndSettle();
    expect(find.textContaining('上次检查发现 1 个旧虚拟屏服务'), findsOneWidget);
    expect(getOps().where((op) => op == 'inspectLegacy'), hasLength(1));
    services = [];
    await tap(tester, '检查旧服务');
    expect(find.text('尚未启动'), findsOneWidget);
    expect(find.textContaining('上次检查发现'), findsNothing);
  });

  testWidgets('只有残屏也允许确认后检查归属，失败重读且不自动重试', (tester) async {
    multi = true;
    systemCheck = oldCheck;
    cleanupError = '未能确认旧屏归属';
    await open(tester);
    await tap(tester, '检查旧服务');
    await tap(tester, '确认清理');
    expect(getOps(), ['status', 'apps', 'inspectLegacy', 'cleanup', 'status']);
    expect(calls[3]['legacyServices'], isEmpty);
    expect(find.text(cleanupError!), findsOneWidget);
    expect(find.textContaining('重启手机'), findsOneWidget);
    expect(find.text('尚未启动'), findsNothing);
  });

  testWidgets('其他槽仍运行时不检查旧服务，保留正常操作', (tester) async {
    multi = true;
    slots[2] = 65;
    systemCheck = oldCheck;
    await open(tester);
    await tap(tester, '检查旧服务');
    expect(getOps(), ['status', 'apps']);
    await tap(tester, '屏 2');
    expect(find.text('检查旧服务'), findsNothing);
    expect(find.text('停止虚拟屏'), findsOneWidget);
  });

  testWidgets('多屏对比有残留时空槽待核验，正常屏仍可预览', (tester) async {
    multi = true;
    slots[2] = 65;
    systemCheck = oldCheck;
    await open(tester);
    await tester.tap(find.byTooltip('多屏对比'));
    await tester.pumpAndSettle();
    expect(find.text('未启动'), findsNothing);
    expect(find.text('待核验'), findsNWidgets(2));
    expect(find.textContaining('管理页核验'), findsOneWidget);
    expect(calls.where((c) => c['op'] == 'thumbnail').single['displayId'], 65);
    expect(getOps(), isNot(contains('inspectLegacy')));
    await tester.pageBack();
    await tester.pumpAndSettle();
  });

  testWidgets('系统检查无法完成或屏号异常不授权清理，不阻止建屏', (tester) async {
    multi = true;
    systemCheck = null;
    await open(tester);
    expect(find.text('尚未启动'), findsNothing);
    expect(find.textContaining('未能核验系统虚拟屏列表'), findsOneWidget);
    for (final result in [
      {'verified': false, 'residuals': [], 'error': '系统清单不可读'},
      {
        'verified': true,
        'residuals': [
          {'displayId': 0},
        ],
      },
      {
        'verified': true,
        'residuals': [
          {'displayId': 4},
          {'displayId': 4},
        ],
      },
    ]) {
      systemCheck = result;
      await tap(tester, '检查旧服务');
      expect(find.byType(AlertDialog), findsNothing);
      expect(find.text('尚未启动'), findsNothing);
    }
    expect(getOps(), isNot(contains('cleanup')));
    await tap(tester, '启动虚拟屏');
    expect(find.text('后台运行中'), findsOneWidget);
  });

  testWidgets('缺少完整三屏清单或进程身份时不进入清理', (tester) async {
    systemCheck = oldCheck;
    await open(tester);
    await tap(tester, '检查旧服务');
    expect(find.textContaining('无法确认三块虚拟屏'), findsOneWidget);
    multi = true;
    services = [
      {'pid': 321},
    ];
    await tap(tester, '检查旧服务');
    expect(find.textContaining('未能核验旧服务列表'), findsOneWidget);
    expect(getOps(), isNot(contains('cleanup')));
  });

  testWidgets('清理确认期间系统清单变化，不对替换后的屏幕操作', (tester) async {
    multi = true;
    systemCheck = oldCheck;
    await open(tester);
    await tap(tester, '检查旧服务');
    slots[3] = 172;
    tester.binding.handleAppLifecycleStateChanged(AppLifecycleState.inactive);
    tester.binding.handleAppLifecycleStateChanged(AppLifecycleState.resumed);
    await tester.pumpAndSettle();
    await tap(tester, '确认清理');
    expect(getOps(), isNot(contains('cleanup')));
  });

  testWidgets('停止回执仍在运行或仍有同号残留时明确提示', (tester) async {
    id = 35;
    ignoreStop = true;
    await open(tester);
    await tap(tester, '停止虚拟屏');
    await tap(tester, '确认停止');
    expect(find.textContaining('ID 35 仍在运行'), findsOneWidget);
    ignoreStop = false;
    systemCheck = oldCheck;
    await tap(tester, '停止虚拟屏');
    await tap(tester, '确认停止');
    expect(find.textContaining('未能确认系统已释放虚拟屏 ID 35'), findsOneWidget);
    expect(find.text('尚未启动'), findsNothing);
    expect(find.textContaining('ID 19、35'), findsOneWidget);
  });

  testWidgets('同名脚本按屏号和 runId 单独停止，任务与小窗互不影响', (tester) async {
    id = 71;
    preview = true;
    scripts = [
      {'runId': 'q', 'name': '示例', 'engine': 'QuickJS', 'startedAt': 50},
      {'runId': 'n', 'name': '示例', 'engine': 'Node', 'startedAt': 55},
    ];
    await open(tester);
    expect(find.text('运行中脚本'), findsOneWidget);
    expect(
      tester.getBottomLeft(find.text('运行脚本')).dy,
      lessThan(tester.getTopLeft(find.byKey(const ValueKey('q'))).dy),
    );
    await tester.tap(
      find.descendant(
        of: find.byKey(const ValueKey('n')),
        matching: find.text('停止'),
      ),
    );
    await tester.pumpAndSettle();
    expect(calls.last, {
      'op': 'stopScript',
      'slot': 1,
      'displayId': 71,
      'runId': 'n',
    });
    expect(find.byKey(const ValueKey('q')), findsOneWidget);
    expect(find.byKey(const ValueKey('n')), findsNothing);
    expect(find.text('隐藏小窗'), findsOneWidget);
  });

  testWidgets('直接选应用按名称或包名筛选，先启动再打开指定应用和小窗', (tester) async {
    await open(tester);
    expect(find.text('尚未启动'), findsOneWidget);
    await tester.enterText(find.byType(TextField), 'ANDROID.SETTINGS');
    await tester.pumpAndSettle();
    expect(find.text('时钟'), findsNothing);
    await tap(tester, '设置');
    expect(getOps(), ['status', 'apps', 'start', 'launch', 'preview']);
    expect(calls[3]['packageName'], 'com.android.settings');
    expect(calls[4]['on'], true);
    expect(find.text('小窗显示中'), findsOneWidget);
    await tap(tester, '隐藏小窗');
    expect(calls.last['on'], false);
    expect(find.text('后台运行中'), findsOneWidget);
    await tap(tester, '显示小窗');
    expect(calls.last['on'], true);
    await tap(tester, '停止虚拟屏');
    await tap(tester, '取消');
    expect(getOps(), isNot(contains('stop')));
    await tap(tester, '停止虚拟屏');
    await tap(tester, '确认停止');
    expect(getOps().last, 'stop');
    expect(id, -1);
  });
  testWidgets('启动中保留按钮及应用列表位置，重复点按不触发操作', (tester) async {
    await open(tester);
    final before = tester.getTopLeft(find.text('时钟'));
    gate = Completer<void>();
    delayOp = 'start';
    await tester.tap(find.text('启动虚拟屏'));
    await tester.pump();
    expect(find.byType(LinearProgressIndicator), findsOneWidget);
    expect(tester.getTopLeft(find.text('时钟')), before);
    await tester.tap(find.text('启动虚拟屏'), warnIfMissed: false);
    await tester.tap(find.text('时钟'), warnIfMissed: false);
    gate.complete();
    await tester.pumpAndSettle();
    expect(getOps(), ['status', 'apps', 'start']);
    expect(tester.getTopLeft(find.text('时钟')), before);
  });
  testWidgets('前台重读权限时原地更新，放大小窗提示不改变搜索栏位置', (tester) async {
    id = 45;
    trusted = true;
    await open(tester);
    final before = tester.getTopLeft(find.byType(TextField));
    await tap(tester, '显示小窗');
    expect(tester.getTopLeft(find.byType(TextField)), before);
    gate = Completer<void>();
    delayOp = 'apps';
    tester.binding.handleAppLifecycleStateChanged(AppLifecycleState.inactive);
    tester.binding.handleAppLifecycleStateChanged(AppLifecycleState.resumed);
    await tester.pump();
    await tester.pump();
    expect(getOps().last, 'apps');
    expect(find.byType(CircularProgressIndicator), findsNothing);
    expect(find.text('时钟'), findsOneWidget);
    expect(tester.getTopLeft(find.byType(TextField)), before);
    gate.complete();
    await tester.pumpAndSettle();
    expect(find.text('时钟'), findsOneWidget);
    expect(tester.getTopLeft(find.byType(TextField)), before);
  });
  testWidgets('窄屏大字号下显示或隐藏小窗不裁掉权限提示、不移动搜索栏', (tester) async {
    tester.platformDispatcher.textScaleFactorTestValue = 1.7;
    addTearDown(tester.platformDispatcher.clearTextScaleFactorTestValue);
    id = 54;
    trusted = true;
    await open(tester, dark: true);
    final before = tester.getTopLeft(find.byType(TextField));
    await tap(tester, '显示小窗');
    expect(find.textContaining('在虚拟屏内手动选择'), findsOneWidget);
    expect(tester.getTopLeft(find.byType(TextField)), before);
    await tap(tester, '隐藏小窗');
    expect(tester.getTopLeft(find.byType(TextField)), before);
  });
  testWidgets('暗色主题，复用已有屏，前台恢复时重读状态', (tester) async {
    id = 43;
    preview = true;
    await open(tester, dark: true);
    await tap(tester, '时钟');
    expect(getOps(), ['status', 'apps', 'launch']);
    expect(calls.last['displayId'], 43);
    preview = false;
    tester.binding.handleAppLifecycleStateChanged(AppLifecycleState.inactive);
    tester.binding.handleAppLifecycleStateChanged(AppLifecycleState.resumed);
    await tester.pump();
    await tester.pumpAndSettle();
    expect(getOps(), ['status', 'apps', 'launch', 'status', 'apps']);
    expect(find.text('显示小窗'), findsOneWidget);
  });
  testWidgets('显式启动，启动应用时屏已变化就拒绝，不补发小窗操作', (tester) async {
    stale = true;
    await open(tester);
    await tap(tester, '启动虚拟屏');
    await tap(tester, '设置');
    expect(getOps(), ['status', 'apps', 'start', 'launch', 'status']);
    expect(find.text('虚拟屏已切换'), findsOneWidget);
    expect(find.textContaining('屏 1 · ID 55'), findsOneWidget);
  });
  testWidgets('内置 ADB 未连接不借用 Shizuku 权限，返回后重读服务并启动屏幕', (tester) async {
    backend = {
      'backend': 'internal-adb',
      'backendRunning': false,
      'backendAuthorized': false,
      'backendError': '请先配对内置 ADB',
    };
    await open(tester);
    expect(find.text('内置 ADB'), findsOneWidget);
    expect(find.text('请先配对内置 ADB'), findsOneWidget);
    expect(find.text('打开 Shizuku'), findsNothing);
    expect(find.text('启动虚拟屏'), findsNothing);
    await tap(tester, '连接设置');
    expect(find.byType(PrivilegePage), findsOneWidget);
    expect(find.text('先下载配对组件'), findsOneWidget);
    backend = {
      'backend': 'internal-adb',
      'backendRunning': true,
      'backendAuthorized': true,
    };
    running = false;
    authorized = false;
    await tester.pageBack();
    await tester.pumpAndSettle();
    expect(getOps(), [
      'status',
      'apps',
      'comparePage',
      'comparePage',
      'status',
    ]);
    await tap(tester, '启动虚拟屏');
    expect(getOps().last, 'start');
    expect(find.text('后台运行中'), findsOneWidget);
  });

  testWidgets('内置 ADB 待命时读状态不唤醒，点应用后直接启动并预览', (tester) async {
    backend = internalBackend(connected: false);
    running = authorized = false;
    await open(tester);
    expect(getOps(), ['status', 'apps']);
    expect(find.text('内置 ADB · 按需连接'), findsOneWidget);
    expect(find.text('启动虚拟屏'), findsOneWidget);
    expect(find.text('打开 Shizuku'), findsNothing);
    expect(find.text('请求授权'), findsNothing);
    await tap(tester, '时钟');
    expect(getOps(), ['status', 'apps', 'start', 'launch', 'preview']);
    expect(find.text('小窗显示中'), findsOneWidget);
    expect(find.text('内置 ADB · 已连接'), findsOneWidget);
    expect(find.text('内置 ADB · 按需连接'), findsNothing);
  });

  testWidgets('内置 ADB 待命可一键三窗，外部未授权仍可读取内置预览', (tester) async {
    backend = internalBackend(connected: false);
    running = authorized = false;
    multi = floatingAvailable = true;
    await open(tester);
    await tap(tester, '一键三窗');
    expect(getOps(), ['status', 'apps', 'triple', 'status']);
    expect(calls[2]['expected'], [-1, -1, -1]);
    await tester.tap(find.byTooltip('多屏对比'));
    await tester.pumpAndSettle();
    expect(getOps().where((op) => op == 'thumbnail'), hasLength(3));
    await tester.pageBack();
    await tester.pumpAndSettle();
  });

  testWidgets('外部授权缺失时不能借内置待命标志启动', (tester) async {
    backend = {
      'backend': 'shizuku',
      'backendRunning': true,
      'backendAuthorized': false,
      'backendOnDemand': true,
    };
    await open(tester);
    expect(find.text('请求授权'), findsOneWidget);
    expect(find.text('启动虚拟屏'), findsNothing);
    expect(getOps(), ['status', 'apps']);
  });

  testWidgets('三屏相同的包名 UID 错误只显示一份摘要，保留原错误详情', (tester) async {
    multi = true;
    floatingAvailable = true;
    await open(tester);
    for (final err in [
      'ERR java.lang.SecurityException: packageName must match the calling uid',
      'ERR java.lang.SecurityException: packageName must match the owner uid',
      'ERR VD_PACKAGE_UID_MISMATCH',
    ]) {
      tripleError = err;
      await tap(tester, '一键三窗');
      expect(find.text('三块屏均未完成'), findsOneWidget);
      expect(find.textContaining('包名与运行身份不匹配'), findsOneWidget);
      expect(find.byType(SelectableText), findsNothing);
      await tap(tester, '查看错误详情');
      expect(
        tester.widget<SelectableText>(find.byType(SelectableText)).data,
        err,
      );
      await tap(tester, '知道了');
    }
  });

  testWidgets('没有权限时不自动授权或打开应用', (tester) async {
    authorized = false;
    await open(tester);
    await tap(tester, '设置');
    expect(getOps(), ['status', 'apps']);
    await tap(tester, '请求授权');
    expect(getOps().last, 'authorize');
    expect(find.text('启动虚拟屏'), findsOneWidget);
  });
  testWidgets('外部 Shizuku 未启动展示手动打开入口', (tester) async {
    running = false;
    await open(tester);
    expect(find.text('打开 Shizuku'), findsOneWidget);
    expect(find.text('启动虚拟屏'), findsNothing);
  });

  testWidgets('首次建屏确认支持权限弹窗，直接开应用和小窗，重按不重复启动', (tester) async {
    pending = ['相机', '麦克风'];
    await open(tester);
    trusted = true;
    final tile = tester.widget<ListTile>(find.widgetWithText(ListTile, '时钟'));
    tile.onTap!();
    tile.onTap!();
    await tester.pumpAndSettle();
    expect(getOps(), ['status', 'apps', 'start', 'launch', 'preview']);
    expect(calls[3]['packageName'], 'org.example.clock');
    expect(calls[3]['displayId'], 27);
    expect(find.byType(AlertDialog), findsNothing);
    expect(find.textContaining('在虚拟屏内手动选择'), findsOneWidget);
  });
  testWidgets('已有受信任屏无需预弹提示，返回后更新权限和虚拟屏能力', (tester) async {
    id = 29;
    trusted = true;
    pending = ['麦克风'];
    await open(tester, dark: true);
    await tap(tester, '时钟');
    expect(getOps(), ['status', 'apps', 'launch', 'preview']);
    expect(find.textContaining('在虚拟屏内手动选择'), findsOneWidget);
    trusted = false;
    pending = ['相机'];
    tester.binding.handleAppLifecycleStateChanged(AppLifecycleState.inactive);
    tester.binding.handleAppLifecycleStateChanged(AppLifecycleState.resumed);
    await tester.pumpAndSettle();
    await tap(tester, '时钟');
    expect(find.textContaining('在虚拟屏内手动选择'), findsNothing);
    expect(find.textContaining('相机'), findsOneWidget);
    expect(find.textContaining('麦克风'), findsNothing);
    await tap(tester, '取消');
    expect(getOps(), ['status', 'apps', 'launch', 'preview', 'status', 'apps']);
  });
  testWidgets('旧服务未返回能力时允许取消，已建屏保留，明确继续才打开应用', (tester) async {
    pending = ['相机', '麦克风'];
    await open(tester);
    await tap(tester, '时钟');
    expect(find.textContaining('相机、麦克风'), findsOneWidget);
    expect(find.textContaining('可能切回主屏'), findsOneWidget);
    await tap(tester, '取消');
    expect(getOps(), ['status', 'apps', 'start']);
    expect(find.text('后台运行中'), findsOneWidget);
    await tap(tester, '时钟');
    await tap(tester, '继续启动');
    expect(getOps(), ['status', 'apps', 'start', 'launch', 'preview']);
    expect(find.textContaining('放大按钮'), findsOneWidget);
  });
  testWidgets('应用设置返回重读应用列表，不自动启动', (tester) async {
    pending = ['麦克风'];
    trusted = true; // A stale flag on an inactive display must never suffice.
    await open(tester, dark: true);
    trusted = false;
    await tap(tester, '时钟');
    await tap(tester, '应用设置');
    expect(getOps(), ['status', 'apps', 'start', 'appSettings']);
    expect(calls.last['packageName'], 'org.example.clock');
    pending = [];
    tester.binding.handleAppLifecycleStateChanged(AppLifecycleState.inactive);
    tester.binding.handleAppLifecycleStateChanged(AppLifecycleState.resumed);
    await tester.pump();
    await tester.pumpAndSettle();
    expect(getOps(), [
      'status',
      'apps',
      'start',
      'appSettings',
      'status',
      'apps',
    ]);
    await tap(tester, '时钟');
    expect(getOps().last, 'preview');
  });
  testWidgets('确认弹窗期间虚拟屏被替换，不得在新屏补发启动', (tester) async {
    id = 31;
    trusted = false;
    pending = ['相机'];
    await open(tester);
    await tap(tester, '时钟');
    id = 32;
    trusted = true;
    tester.binding.handleAppLifecycleStateChanged(AppLifecycleState.inactive);
    tester.binding.handleAppLifecycleStateChanged(AppLifecycleState.resumed);
    await tester.pumpAndSettle();
    await tap(tester, '继续启动');
    expect(getOps(), ['status', 'apps', 'status', 'apps']);
    expect(find.textContaining('屏 1 · ID 32'), findsOneWidget);
  });
  testWidgets('应用列表读取失败时展示简洁错误并支持重试', (tester) async {
    failList = true;
    await open(tester);
    expect(find.text('读取失败，点击重试'), findsOneWidget);
    failList = false;
    await tap(tester, '读取失败，点击重试');
    expect(find.text('时钟'), findsOneWidget);
  });

  testWidgets('交互小窗隐藏再显示仍提示最小档限制和手动确认权限', (tester) async {
    id = 55;
    trusted = true;
    floatingAvailable = true;
    await open(tester, dark: true);
    final before = tester.getTopLeft(find.byType(TextField));
    for (final action in ['显示小窗', '隐藏小窗', '显示小窗']) {
      await tap(tester, action);
      expect(find.textContaining('最小档仅预览'), findsOneWidget);
      expect(find.textContaining('拖动画面，松手贴边'), findsOneWidget);
      expect(find.textContaining('放大后可手动确认'), findsOneWidget);
      expect(find.textContaining('手动确认权限'), findsOneWidget);
      expect(find.textContaining('直接点按'), findsNothing);
      expect(tester.getTopLeft(find.byType(TextField)), before);
    }
    expect(getOps(), ['status', 'apps', 'preview', 'preview', 'preview']);
  });

  testWidgets('后台首个脚本出现和末个移除时，应用搜索保留焦点、键盘连接和输入内容', (tester) async {
    id = 71;
    LocalBridge.listenForNativePackaging();
    await open(tester);
    final field = find.byType(TextField);
    await tester.enterText(field, 'com.and');
    await tester.pumpAndSettle();
    final focus = tester
        .widget<EditableText>(find.byType(EditableText))
        .focusNode;

    void expectEditing(String text) {
      final editor = tester.widget<EditableText>(find.byType(EditableText));
      expect(editor.focusNode, same(focus));
      expect(editor.focusNode.hasPrimaryFocus, isTrue);
      expect(tester.testTextInput.hasAnyClients, isTrue);
      expect(tester.testTextInput.isVisible, isTrue);
      expect(editor.controller.text, text);
    }

    Future<void> notifyTask(String reason) async {
      await tester.binding.defaultBinaryMessenger.handlePlatformMessage(
        LocalBridge.channel.name,
        LocalBridge.channel.codec.encodeMessage(
          jsonEncode({'event': 'taskChanged', 'reason': reason}),
        ),
        null,
      );
      await tester.pump();
      await tester.pump(const Duration(milliseconds: 200));
      await tester.pumpAndSettle();
    }

    expectEditing('com.and');
    expect(find.text('运行中脚本'), findsNothing);
    scripts = [
      {'runId': 'first', 'name': '示例', 'engine': 'Node', 'startedAt': 50},
    ];
    await notifyTask('script_started');
    expect(find.byKey(const ValueKey('first')), findsOneWidget);
    expectEditing('com.and');

    // Send input through the existing connection. tester.enterText would refocus the field.
    tester.testTextInput.enterText('com.android');
    await tester.pump();
    expectEditing('com.android');
    scripts = [];
    await notifyTask('script_finished');
    expect(find.byKey(const ValueKey('first')), findsNothing);
    expect(find.text('运行中脚本'), findsNothing);
    expectEditing('com.android');
    tester.testTextInput.enterText('com.android.settings');
    await tester.pump();
    expectEditing('com.android.settings');
  });

  testWidgets('MCP 后台创建和关闭虚拟屏时同步页面且不自动显示小窗', (tester) async {
    LocalBridge.listenForNativePackaging();
    await open(tester);
    for (final value in [51, -1]) {
      id = value;
      await tester.binding.defaultBinaryMessenger.handlePlatformMessage(
        LocalBridge.channel.name,
        LocalBridge.channel.codec.encodeMessage(
          jsonEncode({'event': 'taskChanged', 'reason': 'vd_changed'}),
        ),
        null,
      );
      await tester.pumpAndSettle();
      expect(find.text(value > 0 ? '后台运行中' : '尚未启动'), findsOneWidget);
    }
    expect(getOps().where((op) => op == 'preview'), isEmpty);
  });

  testWidgets('MCP 从后台打开同一小窗后手机可直接隐藏', (tester) async {
    id = 55;
    floatingAvailable = true;
    LocalBridge.listenForNativePackaging();
    await open(tester);
    expect(find.text('显示小窗'), findsOneWidget);
    preview = true;
    await tester.binding.defaultBinaryMessenger.handlePlatformMessage(
      LocalBridge.channel.name,
      LocalBridge.channel.codec.encodeMessage(
        jsonEncode({
          'event': 'vdPreviewHidden',
          'shown': true,
          'displayId': 55,
        }),
      ),
      null,
    );
    await tester.pumpAndSettle();
    expect(find.text('小窗显示中'), findsOneWidget);
    await tap(tester, '隐藏小窗');
    expect(find.text('后台运行中'), findsOneWidget);
    expect(getOps().where((op) => op == 'preview'), hasLength(1));
  });

  testWidgets('悬浮图标收起、还原和隐藏不改变虚拟屏或重启应用', (tester) async {
    id = 55;
    preview = true;
    floatingAvailable = true;
    LocalBridge.listenForNativePackaging();
    await open(tester);
    final before = tester.getTopLeft(find.byType(TextField));
    Future<void> compact(int screen, bool value) async {
      await tester.binding.defaultBinaryMessenger.handlePlatformMessage(
        LocalBridge.channel.name,
        LocalBridge.channel.codec.encodeMessage(
          jsonEncode({
            'event': 'vdPreviewHidden',
            'displayId': screen,
            'collapsed': value,
          }),
        ),
        null,
      );
      await tester.pumpAndSettle();
    }

    await compact(56, true);
    expect(find.text('小窗显示中'), findsOneWidget);
    await compact(55, true);
    expect(find.text('小窗已收起'), findsOneWidget);
    expect(find.textContaining('轻点悬浮图标可展开'), findsOneWidget);
    expect(find.textContaining('恢复原大小'), findsOneWidget);
    expect(find.textContaining('松手即贴边'), findsOneWidget);
    expect(tester.getTopLeft(find.byType(TextField)), before);
    await compact(55, false);
    expect(find.text('小窗显示中'), findsOneWidget);
    await compact(55, true);
    await tap(tester, '隐藏小窗');
    expect(find.text('后台运行中'), findsOneWidget);
    await tap(tester, '显示小窗');
    expect(find.text('小窗显示中'), findsOneWidget);
    expect(getOps(), ['status', 'apps', 'preview', 'preview']);
    expect(id, 55);
  });

  Future<void> runFile(WidgetTester tester, String name) async {
    await tap(tester, '运行脚本');
    expect(find.text('选择脚本'), findsOneWidget);
    await tap(tester, name);
    expect(find.textContaining('插件原生代码和直接执行的系统命令仍可能影响主屏'), findsOneWidget);
    expect(find.textContaining('输出请看运行日志'), findsOneWidget);
    await tap(tester, '在虚拟屏运行');
  }

  testWidgets('普通脚本启动后不自动打开小窗，顶栏直接查看运行日志', (tester) async {
    const logs = MethodChannel('autojs.local.logs');
    messenger.setMockMethodCallHandler(logs, (_) async => null);
    addTearDown(() => messenger.setMockMethodCallHandler(logs, null));
    floatingAvailable = true;
    scriptStatus = 'STARTED';
    await open(tester);
    final before = tester.getTopLeft(find.byType(TextField));
    await runFile(tester, 'module.mjs');
    expect(getOps(), ['status', 'apps', 'start', 'script']);
    expect(calls.last['path'], '/scripts/module.mjs');
    expect(find.textContaining('脚本已启动'), findsOneWidget);
    expect(find.textContaining('脚本已完成'), findsNothing);
    expect(find.text('后台运行中'), findsOneWidget);
    expect(tester.getTopLeft(find.byType(TextField)), before);
    await tester.tap(find.byTooltip('查看运行日志'));
    await tester.pumpAndSettle();
    expect(find.byType(LogPage), findsOneWidget);
    expect(find.textContaining('日志已接收', findRichText: true), findsOneWidget);
    await tester.pageBack();
    await tester.pumpAndSettle();
    expect(getOps(), ['status', 'apps', 'start', 'script']);
  });

  testWidgets('普通脚本执行完成不切换已显示的小窗', (tester) async {
    id = 45;
    preview = true;
    floatingAvailable = true;
    scriptStatus = 'COMPLETED';
    await open(tester, dark: true);
    await runFile(tester, 'demo.js');
    expect(getOps(), ['status', 'apps', 'script']);
    expect(find.text('小窗显示中'), findsOneWidget);
    expect(find.textContaining('脚本已完成'), findsOneWidget);
    expect(find.textContaining('脚本已启动'), findsNothing);
  });

  testWidgets('脚本状态缺失或虚拟屏被换掉时不显示成功，不补发运行或预览', (tester) async {
    id = 45;
    scriptStatus = null;
    await open(tester);
    await runFile(tester, 'demo.js');
    expect(find.textContaining('未确认脚本运行状态'), findsOneWidget);
    scriptStatus = 'STARTED';
    stale = true;
    await runFile(tester, 'demo.js');
    expect(find.textContaining('虚拟屏已变化'), findsOneWidget);
    expect(find.textContaining('脚本已启动'), findsNothing);
    expect(getOps(), [
      'status',
      'apps',
      'script',
      'status',
      'script',
      'status',
    ]);
    expect(find.textContaining('屏 1 · ID 92'), findsOneWidget);
  });

  testWidgets('脚本先确认再建屏，示例和项目共用当前交互小窗', (tester) async {
    floatingAvailable = true;
    await open(tester);
    expect(find.textContaining('最小档仅预览'), findsOneWidget);
    expect(find.textContaining('拖动画面，松手贴边'), findsOneWidget);
    expect(find.textContaining('轻点放大后，拖顶部移动，拖底角缩放'), findsOneWidget);
    expect(find.textContaining('从顶部三点菜单收为图标'), findsOneWidget);
    await tap(tester, '运行脚本');
    expect(find.text('hide.txt'), findsNothing);
    await tap(tester, '内置示例');
    await tap(tester, 'demo.js');
    await tap(tester, '取消');
    expect(getOps(), ['status', 'apps']);
    await tap(tester, 'demo.js');
    await tap(tester, '在虚拟屏运行');
    expect(getOps(), ['status', 'apps', 'start', 'script', 'preview']);
    expect(calls[3]['path'], '/samples/demo.js');
    await tap(tester, '运行脚本');
    await tester.tap(find.byTooltip('运行项目入口'));
    await tester.pumpAndSettle();
    await tap(tester, '在虚拟屏运行');
    expect(calls.last['path'], '/scripts/project');
    await tap(tester, '时钟');
    expect(getOps().skip(5), ['script', 'launch']);
    expect(tester.takeException(), isNull);
  });

  testWidgets('三屏独立建屏，默认自动，第二屏可自定义并校验，停止只影响该屏', (tester) async {
    multi = true;
    await open(tester);
    expect(find.text('自动 · 1080×2400 · 440 DPI'), findsOneWidget);
    await tap(tester, '启动虚拟屏');
    expect(calls.last, {'slot': 1, 'op': 'start'});
    await tap(tester, '屏 2');
    await tester.tap(find.byTooltip('设置分辨率和 DPI'));
    await tester.pumpAndSettle();
    expect(find.text('自动匹配手机'), findsOneWidget);
    await tap(tester, '自定义');
    final fields = find.byType(TextFormField);
    expect(fields, findsNWidgets(3));
    await tester.enterText(fields.first, '8192');
    await tester.enterText(fields.at(1), '8192');
    await tester.enterText(fields.last, '9999');
    await tap(tester, '确定');
    expect(find.textContaining('总像素超限'), findsOneWidget);
    expect(find.textContaining('范围 1–1600'), findsOneWidget);
    await tester.enterText(fields.first, '720');
    await tester.enterText(fields.at(1), '1600');
    await tester.enterText(fields.last, '320');
    await tap(tester, '确定');
    expect(find.text('自定义 · 720×1600 · 320 DPI'), findsOneWidget);
    await tap(tester, '启动虚拟屏');
    expect(calls.last, {
      'slot': 2,
      'op': 'start',
      'w': 720,
      'h': 1600,
      'dpi': 320,
    });
    await tap(tester, '屏 3');
    await tap(tester, '启动虚拟屏');
    expect(calls.last, {'slot': 3, 'op': 'start'});
    expect(slots, {1: 81, 2: 82, 3: 83});
    for (final slot in [3, 1, 2]) {
      await tap(tester, '屏 $slot');
      await runFile(tester, 'demo.js');
      final launch = calls.lastWhere((args) => args['op'] == 'script');
      expect(launch['slot'], slot);
      expect(launch['displayId'], 80 + slot);
    }
    await tap(tester, '停止虚拟屏');
    await tap(tester, '确认停止');
    expect(calls.last, {'slot': 2, 'op': 'stop', 'displayId': 82});
    expect(slots, {1: 81, 3: 83});
    await tester.tap(find.byTooltip('设置分辨率和 DPI'));
    await tester.pumpAndSettle();
    await tap(tester, '自动匹配手机');
    await tap(tester, '确定');
    await tap(tester, '启动虚拟屏');
    expect(calls.last, {'slot': 2, 'op': 'start'});
  });

  testWidgets('三个浮窗独立显示、收起与关闭，旧屏事件不改变所选屏', (tester) async {
    multi = true;
    floatingAvailable = true;
    slots.addAll({1: 90, 2: 103, 3: 129});
    LocalBridge.listenForNativePackaging();
    await open(tester);
    expect(find.text('一键三窗'), findsOneWidget);
    expect(find.text('三屏同跑'), findsOneWidget);
    for (final slot in [1, 2, 3]) {
      await tap(tester, '屏 $slot');
      await tap(tester, '显示小窗');
      expect(calls.last, {
        'op': 'preview',
        'slot': slot,
        'displayId': slots[slot],
        'on': true,
      });
    }
    expect(shown, {90, 103, 129});
    await tap(tester, '屏 2');
    expect(find.textContaining('屏 2 · ID 103'), findsOneWidget);

    Future<void> emit(int id, {bool? collapsed, bool? show}) async {
      await tester.binding.defaultBinaryMessenger.handlePlatformMessage(
        LocalBridge.channel.name,
        LocalBridge.channel.codec.encodeMessage(
          jsonEncode({
            'event': 'vdPreviewHidden',
            'displayId': id,
            if (collapsed != null) 'collapsed': collapsed,
            if (show != null) 'shown': show,
          }),
        ),
        null,
      );
      await tester.pumpAndSettle();
    }

    calls.clear();
    await emit(129, collapsed: true);
    await emit(90);
    await emit(199, show: true);
    await emit(103, collapsed: true);
    expect(calls, isEmpty);
    expect(find.text('小窗已收起'), findsOneWidget);
    await emit(90, collapsed: false);
    expect(find.text('小窗已收起'), findsOneWidget);
    shown.remove(103);
    await emit(103);
    expect(calls.single, {'op': 'status', 'slot': 2});
    expect(find.text('后台运行中'), findsOneWidget);
    shown.add(103);
    await emit(103, show: true);
    expect(find.text('小窗显示中'), findsOneWidget);
    await tap(tester, '隐藏小窗');
    expect(shown, {90, 129});
    await tap(tester, '屏 3');
    expect(find.text('隐藏小窗'), findsOneWidget);
    expect(calls.where((r) => r['op'] == 'preview').single, {
      'op': 'preview',
      'slot': 2,
      'displayId': 103,
      'on': false,
    });
  });

  testWidgets('三屏对比只读取三份真实屏号的缩略图，不点击、不换小窗，可暂停和单独管理', (tester) async {
    multi = true;
    slots.addAll({1: 43, 2: 100, 3: 331});
    await open(tester, dark: true);
    await tester.tap(find.byTooltip('多屏对比'));
    await tester.pumpAndSettle();
    expect(calls.where((p) => p['op'] == 'thumbnail'), [
      for (final e in slots.entries)
        {'slot': e.key, 'op': 'thumbnail', 'displayId': e.value},
    ]);
    expect(find.byType(Image), findsNWidgets(4));
    final before = tester.widgetList<Image>(find.byType(Image)).toList();
    await tester.pump(const Duration(milliseconds: 2500));
    await tester.pumpAndSettle();
    expect(calls.where((p) => p['op'] == 'thumbnail'), hasLength(6));
    final after = tester.widgetList<Image>(find.byType(Image)).toList();
    for (var i = 0; i < before.length; i++) {
      expect(after[i].image, same(before[i].image));
    }
    await tester.tap(find.byTooltip('暂停刷新'));
    await tester.pumpAndSettle();
    final count = calls.length;
    await tester.pump(const Duration(seconds: 5));
    expect(calls, hasLength(count));
    await tap(tester, '屏 2');
    expect(find.text('1440×1600 · 320 DPI'), findsOneWidget);
    staleFrame = true;
    unavailableFrame = 3;
    await tester.tap(find.byTooltip('刷新对比图'));
    await tester.pumpAndSettle();
    expect(find.text('屏幕已更换'), findsOneWidget);
    expect(find.byType(Image), findsOneWidget);
    await tap(tester, '屏 3');
    expect(find.text('NO_FRAME'), findsOneWidget);
    await tap(tester, '管理屏 3');
    expect(calls.last, {'op': 'status', 'slot': 3});
    expect(find.textContaining('屏 3 · ID 331'), findsOneWidget);
    expect(getOps().toSet(), {'status', 'apps', 'thumbnail', 'comparePage'});
    expect(calls.where((p) => p['op'] == 'comparePage'), [
      {'op': 'comparePage', 'active': true},
      {'op': 'comparePage', 'active': false},
    ]);
  });

  testWidgets('三屏对比进入后台立即暂停，返回后只拉取最新的存活屏', (tester) async {
    multi = true;
    slots.addAll({1: 98, 3: 434});
    await open(tester);
    await tester.tap(find.byTooltip('多屏对比'));
    await tester.pumpAndSettle();
    expect(find.byType(Image), findsNWidgets(3));
    tester.binding.handleAppLifecycleStateChanged(AppLifecycleState.inactive);
    slots.remove(1);
    calls.clear();
    await tester.pump(const Duration(seconds: 6));
    expect(calls, isEmpty);
    tester.binding.handleAppLifecycleStateChanged(AppLifecycleState.resumed);
    await tester.pumpAndSettle();
    expect(calls.where((p) => p['op'] == 'thumbnail').single, {
      'slot': 3,
      'op': 'thumbnail',
      'displayId': 434,
    });
    expect(find.byType(Image), findsOneWidget);
    await tester.pageBack();
    await tester.pumpAndSettle();
    calls.clear();
    await tester.pump(const Duration(seconds: 6));
    expect(calls, isEmpty);
  });

  testWidgets('一键三窗直接提交，保留现屏并刷新所选屏状态', (tester) async {
    multi = true;
    floatingAvailable = true;
    slots[2] = 73;
    await open(tester);
    await tap(tester, '屏 3');
    calls.clear();
    await tap(tester, '一键三窗');
    expect(calls, [
      {
        'op': 'triple',
        'mode': 'show',
        'sizes': [],
        'expected': [-1, 73, -1],
      },
      {'op': 'status', 'slot': 3},
    ]);
    expect(find.textContaining('屏 3 · ID 103'), findsOneWidget);
    expect(find.text('小窗显示中'), findsOneWidget);
  });

  testWidgets('三屏同跑只选一次，自动主屏配合两组对比尺寸，同时提交，忙碌屏报告跳过', (tester) async {
    multi = true;
    floatingAvailable = true;
    busySlot = 3;
    await open(tester, dark: true);
    calls.clear();
    await tap(tester, '三屏同跑');
    await tap(tester, 'demo.js');
    expect(find.textContaining('最多执行 3 次'), findsOneWidget);
    expect(find.text('在虚拟屏运行'), findsNothing);
    await tap(tester, '套用三档对比尺寸');
    expect(find.text('900×1700 · 360 DPI'), findsOneWidget);
    await tap(tester, '开始运行');
    expect(calls.where((p) => p['op'] == 'triple').single, {
      'op': 'triple',
      'mode': 'run',
      'path': '/scripts/demo.js',
      'expected': [-1, -1, -1],
      'sizes': [
        {'slot': 2, 'w': 720, 'h': 1600, 'dpi': 320},
        {'slot': 3, 'w': 900, 'h': 1700, 'dpi': 360},
      ],
    });
    expect(find.textContaining('屏 3 · 已有脚本，已跳过'), findsOneWidget);
    expect(find.textContaining('屏 2 · 脚本已启动'), findsOneWidget);
    await tap(tester, '知道了');
    expect(getOps(), ['comparePage', 'triple', 'status', 'comparePage']);
    expect(calls.first['active'], true);
    expect(calls.last['active'], false);
  });

  testWidgets('未开始退出释放避让，已开启屏保留尺寸，异常屏号不冒充成功', (tester) async {
    multi = true;
    floatingAvailable = true;
    slots[1] = 52;
    slots[2] = 78;
    await open(tester);
    calls.clear();
    await tap(tester, '三屏同跑');
    await tap(tester, 'demo.js');
    await tap(tester, '取消');
    expect(getOps(), ['comparePage', 'comparePage']);
    expect(calls.last['active'], false);
    await tap(tester, '三屏同跑');
    await tap(tester, '内置示例');
    await tap(tester, 'demo.js');
    await tap(tester, '套用三档对比尺寸');
    expect(find.text('屏 2 · 已开 · ID 78'), findsOneWidget);
    expect(find.text('1440×1600 · 320 DPI'), findsOneWidget);
    await tap(tester, '屏 3 · 自定义');
    final fields = find.byType(TextFormField);
    await tester.enterText(fields.first, '840');
    await tap(tester, '确定');
    staleTriple = true;
    await tap(tester, '开始运行');
    expect(calls.where((p) => p['op'] == 'triple').single, {
      'op': 'triple',
      'mode': 'run',
      'path': '/samples/demo.js',
      'expected': [52, 78, -1],
      'sizes': [
        {'slot': 3, 'w': 840, 'h': 1700, 'dpi': 360},
      ],
    });
    expect(find.textContaining('屏 1 · 屏幕已变化'), findsOneWidget);
    await tap(tester, '知道了');
    expect(calls.last['active'], false);
  });

  testWidgets('三屏同跑选定的尺寸写回会话，停屏后单屏启动仍带该尺寸', (tester) async {
    multi = true;
    floatingAvailable = true;
    await open(tester);
    calls.clear();
    await tap(tester, '三屏同跑');
    await tap(tester, 'demo.js');
    await tap(tester, '套用三档对比尺寸');
    await tap(tester, '开始运行');
    expect(calls.where((p) => p['op'] == 'triple').single, {
      'op': 'triple',
      'mode': 'run',
      'path': '/scripts/demo.js',
      'expected': [-1, -1, -1],
      'sizes': [
        {'slot': 2, 'w': 720, 'h': 1600, 'dpi': 320},
        {'slot': 3, 'w': 900, 'h': 1700, 'dpi': 360},
      ],
    });
    for (final saved in [
      (slot: 3, w: 900, h: 1700, dpi: 360),
      (slot: 2, w: 720, h: 1600, dpi: 320),
    ]) {
      await tap(tester, '屏 ${saved.slot}');
      await tap(tester, '停止虚拟屏');
      await tap(tester, '确认停止');
      expect(
        find.text('自定义 · ${saved.w}×${saved.h} · ${saved.dpi} DPI'),
        findsOneWidget,
      );
      await tap(tester, '启动虚拟屏');
      expect(calls.last, {
        'slot': saved.slot,
        'op': 'start',
        'w': saved.w,
        'h': saved.h,
        'dpi': saved.dpi,
      });
    }
    // The preset cleared slot 1's remembered choice: it starts auto again.
    await tap(tester, '屏 1');
    await tap(tester, '停止虚拟屏');
    await tap(tester, '确认停止');
    expect(find.textContaining('自动 · '), findsOneWidget);
    await tap(tester, '启动虚拟屏');
    expect(calls.last, {'slot': 1, 'op': 'start'});
  });

  testWidgets('对比页返回时父页忙碌不丢管理屏选择，空闲后切到所选屏', (tester) async {
    multi = true;
    slots.addAll({1: 43, 2: 100, 3: 331});
    LocalBridge.listenForNativePackaging();
    await open(tester, dark: true);
    await tester.tap(find.byTooltip('多屏对比'));
    await tester.pumpAndSettle();
    await tap(tester, '屏 3');
    expect(find.text('管理屏 3'), findsOneWidget);

    calls.clear();
    gate = Completer<void>();
    delayOp = 'status';
    delaySlot = 1;
    await tester.binding.defaultBinaryMessenger.handlePlatformMessage(
      LocalBridge.channel.name,
      LocalBridge.channel.codec.encodeMessage(
        jsonEncode({'event': 'taskChanged', 'reason': 'vd_changed'}),
      ),
      null,
    );
    await tester.pump();
    await tester.pump();
    expect(calls.where((c) => c['op'] == 'status' && c['slot'] == 1), hasLength(1));

    final slot3StatusCalls = calls
        .where((c) => c['op'] == 'status' && c['slot'] == 3)
        .length;
    await tester.tap(find.text('管理屏 3'));
    await tester.pump();
    await tester.pump(const Duration(milliseconds: 400));
    await tester.pump();
    // The parent's background refresh is still busy: the choice must be remembered
    // instead of silently dropped, and no slot-3 status is requested yet.
    expect(
      calls.where((c) => c['op'] == 'status' && c['slot'] == 3).length,
      slot3StatusCalls,
    );
    expect(calls.where((c) => c['op'] == 'comparePage').last, {
      'op': 'comparePage',
      'active': false,
    });

    gate.complete();
    delayOp = null;
    delaySlot = null;
    await tester.pumpAndSettle();
    expect(calls.last, {'op': 'status', 'slot': 3});
    expect(
      calls.where((c) => c['op'] == 'status' && c['slot'] == 3).length,
      slot3StatusCalls + 1,
    );
    expect(find.textContaining('屏 3 · ID 331'), findsOneWidget);
  });
  testWidgets('竖屏时选横屏游戏以宽高互换的尺寸建屏并按新屏打开', (tester) async {
    clockOrientation = 'landscape';
    await open(tester);
    await tap(tester, '时钟');
    final start = calls.firstWhere((c) => c['op'] == 'start');
    expect(start['w'], 2400);
    expect(start['h'], 1080);
    expect(start['dpi'], 440);
    final launch = calls.firstWhere((c) => c['op'] == 'launch');
    expect(launch['displayId'], 27);
    expect(launch['packageName'], 'org.example.clock');
    expect(getOps(), ['status', 'apps', 'start', 'launch', 'preview']);
  });

  testWidgets('已有竖屏时选横屏游戏保留所有任务和当前预览', (tester) async {
    multi = true;
    backend = internalBackend(connected: true);
    slots[1] = 27;
    shown.add(27);
    preview = true;
    clockOrientation = 'landscape';
    await open(tester);
    await tap(tester, '时钟');
    expect(getOps(), ['status', 'apps', 'launch']);
    expect(calls.last['displayId'], 27);
    expect(calls.last['packageName'], 'org.example.clock');
    expect(shown, contains(27));
  });

  testWidgets('后台竖屏选择横屏应用只启动并显示原屏，不看预览状态推测空屏', (tester) async {
    id = 51;
    clockOrientation = 'landscape';
    await open(tester);
    await tap(tester, '时钟');
    expect(getOps(), ['status', 'apps', 'launch', 'preview']);
    expect(calls[2]['displayId'], 51);
    expect(calls[3]['displayId'], 51);
  });

  testWidgets('首次启动横屏应用沿用所选屏的自定义分辨率和 DPI', (tester) async {
    multi = true;
    clockOrientation = 'landscape';
    await open(tester);
    await tester.tap(find.byTooltip('设置分辨率和 DPI'));
    await tester.pumpAndSettle();
    await tap(tester, '自定义');
    final fields = find.byType(TextFormField);
    await tester.enterText(fields.first, '720');
    await tester.enterText(fields.at(1), '1600');
    await tester.enterText(fields.last, '320');
    await tap(tester, '确定');
    await tap(tester, '时钟');
    final start = calls.singleWhere((c) => c['op'] == 'start');
    expect(start['w'], 1600);
    expect(start['h'], 720);
    expect(start['dpi'], 320);
    expect(calls.singleWhere((c) => c['op'] == 'launch')['displayId'], 81);
    await tap(tester, '停止虚拟屏');
    await tap(tester, '确认停止');
    expect(find.text('自定义 · 720×1600 · 320 DPI'), findsOneWidget);
    await tester.tap(find.byTooltip('设置分辨率和 DPI'));
    await tester.pumpAndSettle();
    await tap(tester, '自动匹配手机');
    await tap(tester, '确定');
  });
  testWidgets('节能按屏记忆，单屏和三窗只请求新屏，关闭恢复默认', (tester) async {
    multi = floatingAvailable = true;
    backend = {'refreshRateSupported': true};
    slots.addAll({2: 92, 3: 93});
    await open(tester);
    Future<void> toggle() async {
      await tester.tap(find.byTooltip('设置分辨率和 DPI'));
      await tester.pumpAndSettle();
      await tap(tester, '游戏节能');
      await tap(tester, '确定');
    }

    await toggle();
    expect(find.text('游戏节能 · 小窗目标 30 帧'), findsOneWidget);
    await tap(tester, '启动虚拟屏');
    expect(calls.last, {'op': 'start', 'slot': 1, 'refreshRate': 30});
    await tap(tester, '停止虚拟屏');
    await tap(tester, '确认停止');
    await tap(tester, '一键三窗');
    expect(calls.lastWhere((c) => c['op'] == 'triple')['sizes'], [
      {'slot': 1, 'refreshRate': 30},
    ]);
    await tap(tester, '停止虚拟屏');
    await tap(tester, '确认停止');
    await toggle();
    await tap(tester, '启动虚拟屏');
    expect(calls.last, {'op': 'start', 'slot': 1});
  });

  testWidgets('测量活动屏应用图层，预览单列，不修改游戏配置', (tester) async {
    id = 71;
    await open(tester);
    await tester.tap(find.byTooltip('检测应用帧率'));
    await tester.pumpAndSettle();
    expect(calls.last, {'op': 'sampleFps', 'slot': 1, 'displayId': 71});
    expect(find.textContaining('55.2 帧/秒'), findsOneWidget);
    expect(find.textContaining('30.0 帧/秒'), findsOneWidget);
    expect(getOps(), isNot(contains('gameFps')));
    await tap(tester, '关闭');
  });

  testWidgets('游戏节能可手动按手机比例降低渲染尺寸和 DPI', (tester) async {
    multi = floatingAvailable = true;
    backend = {'refreshRateSupported': true};
    await open(tester);
    await tester.tap(find.byTooltip('设置分辨率和 DPI'));
    await tester.pumpAndSettle();
    await tap(tester, '游戏节能');
    await tap(tester, '降低渲染负载 · 720×1600');
    await tap(tester, '确定');
    await tap(tester, '启动虚拟屏');
    expect(calls.last, {
      'op': 'start', 'slot': 1, 'w': 720, 'h': 1600, 'dpi': 293, 'refreshRate': 30,
    });
    await tap(tester, '停止虚拟屏');
    await tap(tester, '确认停止');
    await tester.tap(find.byTooltip('设置分辨率和 DPI'));
    await tester.pumpAndSettle();
    await tap(tester, '自动匹配手机');
    await tap(tester, '游戏节能');
    await tap(tester, '确定');
  });

  testWidgets('游戏节能可手动按手机比例选择小窗低负载', (tester) async {
    multi = floatingAvailable = true;
    backend = {'refreshRateSupported': true};
    await open(tester);
    await tester.tap(find.byTooltip('设置分辨率和 DPI'));
    await tester.pumpAndSettle();
    await tap(tester, '游戏节能');
    await tap(tester, '小窗低负载 · 540×1200');
    await tap(tester, '确定');
    await tap(tester, '启动虚拟屏');
    expect(calls.last, {
      'op': 'start', 'slot': 1, 'w': 540, 'h': 1200, 'dpi': 220, 'refreshRate': 30,
    });
    await tap(tester, '停止虚拟屏');
    await tap(tester, '确认停止');
    await tester.tap(find.byTooltip('设置分辨率和 DPI'));
    await tester.pumpAndSettle();
    await tap(tester, '自动匹配手机');
    await tap(tester, '游戏节能');
    await tap(tester, '确定');
  });

  testWidgets('不支持按屏请求刷新率时不显示节能开关', (tester) async {
    multi = true;
    await open(tester);
    await tester.tap(find.byTooltip('设置分辨率和 DPI'));
    await tester.pumpAndSettle();
    expect(find.text('游戏节能'), findsNothing);
    await tap(tester, '取消');
  });
}
