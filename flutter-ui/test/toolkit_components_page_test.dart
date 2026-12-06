import 'dart:async';
import 'dart:convert';
import 'dart:io';
import 'package:flutter/material.dart';
import 'package:flutter/services.dart';
import 'package:flutter_test/flutter_test.dart';
import '../lib/bridge.dart';
import '../lib/components_logic.dart';
import '../lib/main.dart';

void main() {
  TestWidgetsFlutterBinding.ensureInitialized();
  late List<Map<String, dynamic>> items;
  late List<Map<String, dynamic>> calls;
  late Map<String, dynamic> job;
  late PageStorageBucket pageStorage;
  late List<Map<String, dynamic>> scriptStates;
  Completer<void>? submitGate;
  bool failJobRead = false;

  Map<String, dynamic> entry(String id, {bool installed = false, bool builtin = false}) => {
    'id': id, 'installed': installed || builtin, 'available': installed || builtin, 'builtin': builtin,
    'version': installed ? '1.0' : '', 'installedBytes': installed ? 1024 : 0,
    'description': '$id component', 'sourceLabel': 'GitHub',
    'manifestUrl': 'https://github.com/example/components/$id.json',
    'sources': ['https://custom.test/components.json', 'https://github.com/example/components.json'],
    if (builtin) 'reason': '内建能力，无需单独下载',
  };

  Future<void> mount(WidgetTester tester, {String query = '', bool narrow = false, bool active = true, bool dark = true, bool storedScroll = false, bool packaging = false}) async {
    final page = ComponentsPage(embedded: true, showPackaging: packaging, unified: true, query: query, active: active);
    final storageKey = storedScroll ? const PageStorageKey('unified-local-components') : null;
    await tester.pumpWidget(MaterialApp(theme: dark ? ThemeData.dark(useMaterial3: true) : ThemeData.light(useMaterial3: true),
      builder: narrow ? (_, child) => MediaQuery(data: const MediaQueryData(
        size: Size(320, 900), textScaler: TextScaler.linear(1.3)), child: child!) : null,
      home: Scaffold(body: PageStorage(bucket: pageStorage, child: packaging
          ? KeyedSubtree(key: storageKey, child: page)
          : SingleChildScrollView(key: storageKey, child: page))),
    ));
    await tester.pump(); await tester.pump();
  }

  setUp(() {
    items = [entry('jadx'), entry('radare2', installed: true), entry('java', builtin: true)];
    pageStorage = PageStorageBucket();
    scriptStates = [];
    calls = []; submitGate = null; failJobRead = false;
    job = {'jobId': 'download-job', 'state': 'RUNNING', 'progress': {'phase': 'download', 'percent': 42}};
    TestDefaultBinaryMessengerBinding.instance.defaultBinaryMessenger
        .setMockDecodedMessageHandler<String>(LocalBridge.channel, (message) async {
      final request = Map<String, dynamic>.from(jsonDecode(message!));
      final method = request['method'];
      if (method == 'componentsFileList') return jsonEncode({'ok': true, 'data': {
        'items': [{'id': 'ocr', 'name': 'OCR', 'installed': true, 'version': '1.0'}],
      }});
      if (method == 'componentsAutoStatus') return jsonEncode({'ok': true, 'data': {'items': scriptStates}});
      if (method == 'componentsList') return jsonEncode({'ok': true, 'data': {
        'hostApk': '/data/app/test/base.apk', 'hostApkBytes': 1000000, 'sizeNote': '真实条目统计口径',
        'items': [{'id': 'opencv', 'name': 'OpenCV', 'installed': true, 'pathPattern': 'lib/**/libopencv*.so',
          'toggleKey': 'optimization.removeOpenCv', 'sizeBytes': 1000000, 'presentOnDevice': true}],
      }});
      if (method != 'toolkitCall') return jsonEncode({'ok': false, 'message': 'Unexpected bridge: $method'});
      final args = Map<String, dynamic>.from(request['args']); calls.add(args);
      final name = args['name'];
      final values = Map<String, dynamic>.from(args['arguments']);
      dynamic data;
      if (name == 'apk_component_status' && values['refresh'] != true) {
        data = {'components': items};
      } else if (name == 'apk_component_install' || name == 'apk_component_status') {
        await submitGate?.future;
        data = {'jobId': 'download-job', 'state': 'QUEUED', 'progress': {'percent': 0}};
      } else if (name == 'apk_job_status') {
        if (failJobRead) return jsonEncode({'ok': false, 'message': 'tools process disconnected'});
        data = job;
      } else if (name == 'apk_job_cancel') {
        data = {'jobId': 'download-job', 'state': 'CANCELLING', 'progress': {'percent': 42}};
      } else { throw StateError('unexpected toolkit action $name'); }
      return jsonEncode({'ok': true, 'data': {'ok': true, 'data': data}});
    });
  });

  tearDown(() {
    TestDefaultBinaryMessengerBinding.instance.defaultBinaryMessenger
        .setMockDecodedMessageHandler<String>(LocalBridge.channel, null);
  });

  test('toolkit models keep unknown sizes/progress and installed readiness distinct', () {
    final parsed = ToolkitComponentEntry({'id': 'vendor-new-tool', 'installed': true, 'available': false});
    expect(parsed.name, 'vendor-new-tool'); expect(parsed.installed, isTrue); expect(parsed.available, isFalse);
    expect(parsed.version, isEmpty); expect(parsed.downloadBytes, 0);
    expect(ToolkitComponentEntry({'id': 'd8', 'builtin': true, 'installed': false}).installed, isFalse);
    expect(ToolkitComponentEntry({'id': 'jadx', 'installed': true, 'version': '2.0', 'availableVersion': '1.0'}).updateAvailable, isFalse);
    final job = ToolkitComponentJob({'jobId': 'one', 'state': 'RUNNING', 'progress': {'percent': null}});
    expect(job.percent, isNull); expect(job.progressText, isNot(contains('0%')));
    final status = AutoProvisionStatus.fromJson({'id': 'ocr', 'state': 'ready', 'installed': true,
      'code': 'DOWNLOAD_SHA_MISMATCH', 'catalogUrls': ['custom', 'public'], 'selectedSource': 'public'});
    expect(fileComponentHasDownloadError(status), isTrue);
    expect(status.catalogUrls, ['custom', 'public']); expect(status.selectedSource, 'public');
  });

  testWidgets('same-page filters show all dynamic MCP rows and builtin tools without installing', (tester) async {
    items.add(entry('vendor-future-tool'));
    await tester.binding.setSurfaceSize(const Size(320, 900));
    addTearDown(() => tester.binding.setSurfaceSize(null));
    await mount(tester, narrow: true);
    expect(find.byKey(const ValueKey('components-file-card-ocr')), findsOneWidget);
    expect(find.byKey(const ValueKey('components-toolkit-card-vendor-future-tool')), findsOneWidget);
    expect(find.byKey(const ValueKey('components-toolkit-action-java')), findsNothing);
    expect(find.text('操作未完成，展开详情查看原因'), findsNothing);
    expect(calls.length, 1); expect(calls.single['name'], 'apk_component_status');
    expect(calls.single['arguments'], isEmpty);
    await tester.tap(find.byKey(const ValueKey('components-category-toolkit'))); await tester.pump();
    expect(find.byKey(const ValueKey('components-file-card-ocr')), findsNothing);
    expect(find.byKey(const ValueKey('components-file-install')), findsNothing);
    await tester.tap(find.byKey(const ValueKey('components-category-scripts'))); await tester.pump();
    expect(find.byKey(const ValueKey('components-toolkit-card-jadx')), findsNothing);
    expect(find.byKey(const ValueKey('components-file-card-ocr')), findsOneWidget);
    await tester.tap(find.byKey(const ValueKey('components-category-all'))); await tester.pump();
    await mount(tester, query: 'JADX', narrow: true);
    expect(find.byKey(const ValueKey('components-toolkit-card-jadx')), findsOneWidget);
    expect(find.byKey(const ValueKey('components-file-card-ocr')), findsNothing);
    expect(tester.takeException(), isNull);
  });

  testWidgets('download uses the isolated background job and prevents duplicate submissions', (tester) async {
    items = [entry('jadx')]; submitGate = Completer<void>();
    await mount(tester);
    final button = find.byKey(const ValueKey('components-toolkit-action-jadx'));
    await tester.ensureVisible(button); await tester.tap(button); await tester.pump();
    expect(tester.widget<FilledButton>(button).onPressed, isNull);
    expect(calls.where((call) => call['name'] == 'apk_component_install').length, 1);
    expect(calls.last['arguments'], {'component': 'jadx'});
    submitGate!.complete(); await tester.pump(); await tester.pump();
    await tester.pump(const Duration(milliseconds: 810)); await tester.pump();
    final progress = tester.widget<LinearProgressIndicator>(find.byKey(const ValueKey('components-toolkit-progress-jadx')));
    expect(progress.value, .42);
    expect(find.text('下载中 · 42%'), findsOneWidget);
    expect(tester.widget<FilledButton>(button).onPressed, isNull);
    job = {'jobId': 'download-job', 'state': 'SUCCEEDED', 'progress': {'percent': 100}};
    await tester.pump(const Duration(milliseconds: 810)); await tester.pump(); await tester.pump();
    // A successful job alone is not installation evidence. The inventory still says not installed.
    final state = find.byKey(const ValueKey('components-toolkit-state-jadx'));
    expect(find.descendant(of: state, matching: find.text('未安装')), findsOneWidget);
    expect(tester.widget<FilledButton>(button).onPressed, isNotNull);
    await tester.pumpWidget(const SizedBox());
  });

  testWidgets('installed check is separate from installation and exposes the actual available version', (tester) async {
    items = [entry('jadx', installed: true)];
    await mount(tester);
    final button = find.byKey(const ValueKey('components-toolkit-action-jadx'));
    await tester.ensureVisible(button); await tester.tap(button); await tester.pump(); await tester.pump();
    expect(calls.last['name'], 'apk_component_status');
    expect(calls.last['arguments'], {'component': 'jadx', 'refresh': true});
    expect(calls.where((call) => call['name'] == 'apk_component_install'), isEmpty);
    items.single['availableVersion'] = '1.1'; items.single['downloadBytes'] = 2048; items.single['updateAvailable'] = true;
    job = {'jobId': 'download-job', 'state': 'SUCCEEDED'};
    await tester.pump(const Duration(milliseconds: 810)); await tester.pump(); await tester.pump();
    expect(find.descendant(of: button, matching: find.text('更新')), findsOneWidget);
    await tester.tap(button); await tester.pump(); await tester.pump();
    expect(calls.last['name'], 'apk_component_install');
    await tester.pumpWidget(const SizedBox());
  });

  testWidgets('lost progress can be retried without launching another install job', (tester) async {
    items = [entry('jadx')..['latestJob'] = job]; failJobRead = true;
    await mount(tester);
    final button = find.byKey(const ValueKey('components-toolkit-action-jadx'));
    await tester.pump(const Duration(milliseconds: 810)); await tester.pump();
    expect(find.descendant(of: button, matching: find.text('重读进度')), findsOneWidget);
    failJobRead = false; job = {'jobId': 'download-job', 'state': 'FAILED',
      'errorCode': 'DOWNLOAD_SHA_MISMATCH', 'reason': '完整失败原因-keep-tail'};
    await tester.ensureVisible(button); await tester.tap(button); await tester.pump(); await tester.pump();
    expect(calls.where((call) => call['name'] == 'apk_component_install'), isEmpty);
    await tester.ensureVisible(find.byKey(const ValueKey('components-toolkit-details-jadx')));
    await tester.tap(find.byKey(const ValueKey('components-toolkit-details-jadx'))); await tester.pumpAndSettle();
    expect(find.textContaining('完整失败原因-keep-tail'), findsOneWidget);
    String? copied;
    TestDefaultBinaryMessengerBinding.instance.defaultBinaryMessenger.setMockMethodCallHandler(SystemChannels.platform, (call) async {
      if (call.method == 'Clipboard.setData') copied = (call.arguments as Map)['text'] as String;
      return null;
    });
    addTearDown(() => TestDefaultBinaryMessengerBinding.instance.defaultBinaryMessenger.setMockMethodCallHandler(SystemChannels.platform, null));
    final copy = find.byKey(const ValueKey('components-toolkit-copy-jadx'));
    await tester.ensureVisible(copy); await tester.tap(copy); await tester.pump();
    expect(copied, contains('DOWNLOAD_SHA_MISMATCH')); expect(copied, contains('keep-tail'));
    await tester.pumpWidget(const SizedBox());
    final count = calls.length;
    await tester.pump(const Duration(seconds: 2)); expect(calls.length, count);
  });

  testWidgets('returning to the page retains a real previous failure and does not retry automatically', (tester) async {
    items = [entry('jadx', installed: true)..['latestJob'] = {
      'jobId': 'previous-job', 'state': 'FAILED', 'errorCode': 'CATALOG_FETCH_FAILED', 'reason': 'source offline',
    }];
    await mount(tester);
    expect(find.text('操作未完成，展开详情查看原因'), findsOneWidget);
    final state = find.byKey(const ValueKey('components-toolkit-state-jadx'));
    expect(find.descendant(of: state, matching: find.text('已安装')), findsOneWidget);
    expect(calls.length, 1); expect(calls.single['arguments'], isEmpty);
    await tester.pumpWidget(const SizedBox());
  });

  testWidgets('cancel uses the existing job and keeps actions disabled until the worker stops', (tester) async {
    items = [entry('jadx')..['latestJob'] = job];
    await tester.binding.setSurfaceSize(const Size(320, 900));
    addTearDown(() => tester.binding.setSurfaceSize(null));
    await mount(tester, narrow: true);
    final cancel = find.byKey(const ValueKey('components-toolkit-cancel-jadx'));
    await tester.ensureVisible(cancel); await tester.tap(cancel); await tester.pump(); await tester.pump();
    expect(calls.last['name'], 'apk_job_cancel');
    expect(calls.last['arguments'], {'jobId': 'download-job'});
    expect(tester.widget<TextButton>(cancel).onPressed, isNull);
    expect(tester.widget<FilledButton>(find.byKey(const ValueKey('components-toolkit-action-jadx'))).onPressed, isNull);
    expect(tester.takeException(), isNull);
    await tester.pumpWidget(const SizedBox());
  });

  testWidgets('hidden tabs suspend observation and resume with reads only, leaving jobs running', (tester) async {
    items = [entry('jadx')..['latestJob'] = job];
    await mount(tester, active: false);
    expect(calls, isEmpty);
    await mount(tester);
    await mount(tester, active: false);
    final count = calls.length;
    await tester.pump(const Duration(seconds: 2));
    expect(calls.length, count);
    job = {'jobId': 'download-job', 'state': 'SUCCEEDED'};
    await mount(tester);
    await tester.pump(); await tester.pump();
    expect(calls.length, greaterThan(count));
    expect(calls.where((call) => call['name'] == 'apk_component_install' || call['name'] == 'apk_job_cancel'), isEmpty);
    expect(calls.where((call) => (call['arguments'] as Map)['refresh'] == true), isEmpty);
    await tester.pumpWidget(const SizedBox());
  });

  for (final dark in [false, true]) {
    for (final kind in ['installed', 'missing', 'builtin', 'running']) {
      testWidgets('details expand/collapse/copy at 320px with long sources: $kind dark=$dark', (tester) async {
        final url = 'https://example.test/components/${List.filled(80, 'long-unbroken-asset-path').join()}/manifest.json';
        final error = '${List.filled(30, '来源下载失败与完整诊断。').join()}diagnostic-tail';
        items = [entry('jadx', installed: kind == 'installed', builtin: kind == 'builtin')
          ..addAll({'name': 'MCP 工具详情', 'manifestUrl': url, 'sourceLabel': null, 'description': null,
            'sources': [{'id': 'custom', 'label': '自定义源', 'url': url}, {'id': 'github', 'label': null, 'url': null}, null],
            'sourceErrors': [{'source': url, 'error': error}, {'source': null, 'message': null}, null],
            if (kind == 'running') 'latestJob': {'jobId': 'download-job', 'state': 'RUNNING',
              'progress': {'phase': 'download', 'percent': 42}},
          })];
        await tester.binding.setSurfaceSize(const Size(320, 900));
        addTearDown(() => tester.binding.setSurfaceSize(null));
        await mount(tester, narrow: true, dark: dark, storedScroll: true);
        final details = find.byKey(const ValueKey('components-toolkit-details-jadx'));
        await tester.ensureVisible(details);
        if (kind != 'builtin') {
          final action = find.byKey(const ValueKey('components-toolkit-action-jadx'));
          expect(tester.getRect(action).bottom, lessThanOrEqualTo(tester.getRect(details).top));
        }
        await tester.tap(find.descendant(of: details, matching: find.text('详情')));
        await tester.pumpAndSettle();
        expect(tester.takeException(), isNull);
        final copy = find.byKey(const ValueKey('components-toolkit-copy-jadx'));
        expect(copy, findsOneWidget);
        await mount(tester, narrow: true, dark: dark, storedScroll: true);
        await tester.pumpAndSettle();
        expect(copy, findsOneWidget); // Local storage survives ordinary parent rebuilds.
        String? copied;
        TestDefaultBinaryMessengerBinding.instance.defaultBinaryMessenger.setMockMethodCallHandler(SystemChannels.platform, (call) async {
          if (call.method == 'Clipboard.setData') copied = (call.arguments as Map)['text'] as String;
          return null;
        });
        addTearDown(() => TestDefaultBinaryMessengerBinding.instance.defaultBinaryMessenger.setMockMethodCallHandler(SystemChannels.platform, null));
        await tester.ensureVisible(copy); await tester.tap(copy); await tester.pump();
        expect(copied, contains(url)); expect(copied, contains('diagnostic-tail'));
        expect(pageStorage.readState(tester.element(find.byKey(const PageStorageKey('unified-local-components')))), isA<double>());
        await tester.ensureVisible(details);
        await tester.tap(find.descendant(of: details, matching: find.text('详情')));
        await tester.pumpAndSettle();
        expect(copy, findsNothing); expect(tester.takeException(), isNull);
        await tester.pumpWidget(const SizedBox());
      });
    }
  }

  for (final dark in [false, true]) {
    testWidgets('all 13 captured dev1621 tool rows have working independent details dark=$dark', (tester) async {
      // Display fields captured from the actual failing K40 build, without jobs/private runtime paths.
      final captured = jsonDecode(File('test/fixtures/toolkit_component_status_1621.json').readAsStringSync()) as Map;
      items = (captured['components'] as List).map((row) => Map<String, dynamic>.from(row)).toList();
      expect(items.length, 13);
      await mount(tester, dark: dark, storedScroll: true);
      for (final item in items) {
        final id = item['id'];
        final tile = find.byKey(ValueKey('components-toolkit-details-$id'));
        await tester.ensureVisible(tile);
        await tester.tap(find.descendant(of: tile, matching: find.text('详情')));
        await tester.pumpAndSettle();
        expect(find.byKey(ValueKey('components-toolkit-copy-$id')), findsOneWidget);
        expect(tester.takeException(), isNull);
        // Closing this row must not change the other components' local expansion state.
        await tester.ensureVisible(tile);
        await tester.tap(find.descendant(of: tile, matching: find.text('详情')));
        await tester.pumpAndSettle();
        expect(find.byKey(ValueKey('components-toolkit-copy-$id')), findsNothing);
      }
      final scrollContext = tester.element(find.byKey(const PageStorageKey('unified-local-components')));
      expect(pageStorage.readState(scrollContext), isA<double>());
      expect(calls.every((call) => call['name'] == 'apk_component_status' && (call['arguments'] as Map).isEmpty), isTrue);
      await tester.pumpWidget(const SizedBox());
    });
  }

  testWidgets('script technical, packaging statistics and component details isolate PageStorage too', (tester) async {
    items = [];
    scriptStates = [{'id': 'ocr', 'state': 'ready', 'installed': true, 'version': '1.0',
      'selectedSource': 'https://example.test/ocr/manifest.json'}];
    await tester.binding.setSurfaceSize(const Size(500, 2400));
    addTearDown(() => tester.binding.setSurfaceSize(null));
    await mount(tester, storedScroll: true, packaging: true);
    final scrollContext = tester.element(find.byKey(const PageStorageKey('unified-local-components')));
    pageStorage.writeState(scrollContext, 0.0);
    pageStorage.writeState(scrollContext, 'preserve unrelated state', identifier: 'other-page-state');
    for (final entry in const {
      'components-statistics-details': '统计详情',
      'component-details-opencv': '组件详情',
      'components-file-details-ocr': '技术详情',
    }.entries) {
      final tile = find.byKey(ValueKey(entry.key));
      await tester.ensureVisible(tile);
      await tester.tap(find.descendant(of: tile, matching: find.text(entry.value)));
      await tester.pumpAndSettle();
      expect(find.descendant(of: tile, matching: find.byType(SelectableText)), findsWidgets);
      expect(tester.takeException(), isNull);
      await tester.tap(find.descendant(of: tile, matching: find.text(entry.value)));
      await tester.pumpAndSettle();
    }
    expect(pageStorage.readState(tester.element(find.byKey(const PageStorageKey('unified-local-components')))), isA<double>());
    expect(pageStorage.readState(scrollContext, identifier: 'other-page-state'), 'preserve unrelated state');
    await tester.pumpWidget(const SizedBox());
  });
}
