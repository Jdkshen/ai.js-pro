import 'dart:convert';
import 'package:flutter/material.dart';
import 'package:flutter/services.dart';
import 'package:flutter_test/flutter_test.dart';
import '../lib/app_theme.dart';
import '../lib/bridge.dart';
import '../lib/glass.dart';
import '../lib/main.dart';

void main() {
  TestWidgetsFlutterBinding.ensureInitialized();
  late Map<String, dynamic> config;
  late List<Map> writes;
  late List<Map> builds;
  late List<Map> installs;
  late bool nativeProject;
  late String engine;
  Map<String, dynamic>? snapshot;
  var breakdownReads = 0;
  Map<String, dynamic> dependencies = {};
  setUp(() {
    GlassRefraction.preference = false;
    config = {
      'name': '项目演示', 'packageName': 'com.example.preview', 'main': 'main.js',
      'versionName': '1.0', 'versionCode': 1, 'encryptLevel': 0,
      'abis': ['arm64-v8a'], 'assets': ['assets'],
      'features': {'nodejs': 'enabled'},
      'permissionConfig': {'manifestPermissions': ['android.permission.INTERNET'], 'requestListOnStartup': []}
    };
    writes = [];
    builds = [];
    installs = [];
    nativeProject = false;
    engine = 'node';
    snapshot = null;
    breakdownReads = 0;
    dependencies = {};
    TestDefaultBinaryMessengerBinding.instance.defaultBinaryMessenger.setMockDecodedMessageHandler<String>(
      LocalBridge.channel, (message) async {
        final request = jsonDecode(message!) as Map;
        final args = request['args'] as Map;
        dynamic data;
        if (request['method'] == 'projectLoad' || request['method'] == 'projectSave') {
          if (request['method'] == 'projectSave') {
            writes.add(args);
            config.addAll(Map<String, dynamic>.from(args['value']));
          }
          data = nativeProject
              ? {'path': '/scripts/demo', 'revision': 'native-r1',
                 'projectKind': 'android', 'name': 'Java 演示',
                 'nativeBuildKind': 'java', 'buildToolsNote': '请安装 JDK 17。'}
              : {'path': '/scripts/demo', 'revision': 'r${writes.length}', 'config': config, 'engine': engine, ...dependencies};
        } else if (request['method'] == 'projectBuild') {
          builds.add(args);
          data = {'id': 'job1', 'projectPath': '/scripts/demo', 'status': 'success',
                  'stage': 'verify', 'path': '/storage/emulated/0/demo.apk',
                  'size': 5120, 'sha256': List.filled(64, 'a').join(), 'warnings': []};
        } else if (request['method'] == 'apkBreakdown') {
          breakdownReads++;
          data = {'buckets': []};
        } else if (request['method'] == 'projectBuildInstall') {
          installs.add(args);
        } else if (request['method'] == 'projectBuildStatus') {
          data = snapshot;
        } else {
          throw StateError('Unexpected request: ${request['method']}');
        }
        return jsonEncode({'ok': true, 'data': data});
      });
  });
  tearDown(() {
    GlassRefraction.reset();
    TestDefaultBinaryMessengerBinding.instance.defaultBinaryMessenger.setMockDecodedMessageHandler<String>(LocalBridge.channel, null);
  });

  testWidgets('build log keeps its reading position and follows from the bottom', (tester) async {
    final rows = List.generate(70, (i) => 'Gradle task $i');
    snapshot = {'id': 'job', 'projectPath': '/scripts/demo',
      'status': 'running', 'events': rows, 'stage': 'compile'};
    await tester.pumpWidget(MaterialApp(theme: AppTheme.create(true),
        home: const ProjectPage(path: '/scripts/demo')));
    Future<void> advance() async {
      await tester.pump();
      await tester.pump(const Duration(milliseconds: 300));
      for (var i = 0; i < 5; i++) {
        await tester.pump(const Duration(milliseconds: 20));
      }
    }
    await advance();
    final title = find.text('编译日志（70）');
    await tester.ensureVisible(title);
    await advance();
    await tester.tap(title);
    await advance();
    final list = find.byKey(const ValueKey('project-log-list'));
    await tester.ensureVisible(list);
    await advance();
    final controller = tester.widget<ListView>(list).controller!;
    expect(controller.position.extentAfter, lessThan(1));
    rows.add('签名 APK');
    await tester.pump(const Duration(seconds: 2));
    await advance();
    expect(find.text('签名 APK'), findsOneWidget);
    expect(controller.position.extentAfter, lessThan(1));
    controller.jumpTo(120);
    await advance();
    rows.add('校验 APK');
    await tester.pump(const Duration(seconds: 2));
    await advance();
    expect(controller.offset, 120);
    await tester.ensureVisible(find.byTooltip('跳到最新日志'));
    await advance();
    await tester.tap(find.byTooltip('跳到最新日志'));
    await advance();
    expect(controller.position.extentAfter, lessThan(1));
    final oldList = tester.widget<ListView>(list);
    await tester.pump(const Duration(seconds: 2));
    await advance();
    expect(tester.widget<ListView>(list), same(oldList));
    await tester.pumpWidget(const SizedBox());
  });

  testWidgets('old truncated log includes the failure when copied on narrow screens', (tester) async {
    String? copied;
    final messenger = tester.binding.defaultBinaryMessenger;
    messenger.setMockMethodCallHandler(SystemChannels.platform, (call) async {
      if (call.method == 'Clipboard.setData') copied = call.arguments['text'] as String;
      return null;
    });
    addTearDown(() => messenger.setMockMethodCallHandler(SystemChannels.platform, null));
    await tester.binding.setSurfaceSize(const Size(320, 600));
    addTearDown(() => tester.binding.setSurfaceSize(null));
    snapshot = {'id': 'job', 'projectPath': '/scripts/demo', 'status': 'failed',
      'events': ['开始编译', '… 中间省略 8 条构建日志 …', '检查签名'], 'error': '证书不可用'};
    await tester.pumpWidget(const MaterialApp(home: ProjectPage(path: '/scripts/demo')));
    await tester.pumpAndSettle();
    final title = find.text('编译日志（4）');
    await tester.ensureVisible(title);
    await tester.pumpAndSettle();
    await tester.tap(title);
    await tester.pumpAndSettle();
    final copy = find.byTooltip('复制编译日志');
    await tester.ensureVisible(copy);
    await tester.pumpAndSettle();
    await tester.tap(copy);
    await tester.pumpAndSettle();
    expect(copied, '开始编译\n… 中间省略 8 条构建日志 …\n检查签名\n构建失败：证书不可用');
    expect(tester.takeException(), isNull);
    await tester.pumpWidget(const SizedBox());
  });

  Future<void> show(WidgetTester tester, {bool dark = false, bool openConfiguration = false}) async {
    await tester.binding.setSurfaceSize(const Size(393, 852));
    addTearDown(() => tester.binding.setSurfaceSize(null));
    await tester.pumpWidget(MaterialApp(theme: AppTheme.create(dark), home: const ProjectPage(path: '/scripts/demo')));
    await tester.pumpAndSettle();
    if (openConfiguration) {
      await tester.tap(find.text('项目配置'));
      await tester.pumpAndSettle();
    }
  }

  testWidgets('manual component selection is seeded from code and can return to inference', (tester) async {
    dependencies = {
      'dependencies': {'scriptCount': 3, 'resourceCount': 1, 'components': ['ocr']},
      'installedPlugins': [
        {'id': 'ocr', 'packageName': 'org.autojs.autojspro.plugin.ocr', 'installed': true},
        {'id': 'ffmpeg', 'packageName': 'org.autojs.plugin.ffmpeg', 'installed': false},
      ],
    };
    await show(tester);
    expect(find.text('入口依赖 · 3 个脚本 · 1 个资源'), findsOneWidget);
    expect(find.text('自动识别 · ocr'), findsOneWidget);
    await tester.tap(find.text('项目配置'));
    await tester.pumpAndSettle();
    final section = find.byKey(const ValueKey('project-section-运行库与资源'));
    await tester.ensureVisible(section);
    await tester.pumpAndSettle();
    await tester.tap(section);
    await tester.pumpAndSettle();
    final mode = find.byKey(const ValueKey('project-auto-components'));
    await tester.ensureVisible(mode);
    await tester.pumpAndSettle();
    await tester.tap(mode);
    await tester.pumpAndSettle();
    await tester.ensureVisible(find.text('添加'));
    await tester.pumpAndSettle();
    await tester.tap(find.text('添加'));
    await tester.pumpAndSettle();
    expect(find.text('编译时下载'), findsOneWidget);
    await tester.tap(find.text('ffmpeg'));
    await tester.pumpAndSettle();
    await tester.tap(find.text('保存配置'));
    await tester.pumpAndSettle();
    expect(writes.single['value'], {'components': ['ocr', 'ffmpeg']});
    await tester.tap(find.byType(BackButton));
    await tester.pumpAndSettle();
    expect(find.text('手动指定 · ocr、ffmpeg'), findsOneWidget);
    await tester.tap(find.text('项目配置'));
    await tester.pumpAndSettle();
    await tester.ensureVisible(mode);
    await tester.pumpAndSettle();
    await tester.tap(mode);
    await tester.pumpAndSettle();
    await tester.tap(find.text('保存配置'));
    await tester.pumpAndSettle();
    expect(writes.last['value'], {'components': null});
    expect(tester.takeException(), isNull);
    await tester.pumpWidget(const SizedBox());
  });

  testWidgets('saving basic information preserves collapsed permissions and runtime options', (tester) async {
    await show(tester, openConfiguration: true);
    expect(find.byKey(const ValueKey('project-permission-android.permission.INTERNET')), findsNothing);
    expect(find.byKey(const ValueKey('project-permission-android.permission.INTERNET'), skipOffstage: false), findsOneWidget);
    await tester.ensureVisible(find.byKey(const ValueKey('project-name')));
    await tester.enterText(find.byKey(const ValueKey('project-name')), '新项目名称');
    await tester.tap(find.text('保存配置'));
    await tester.pumpAndSettle();
    expect(writes.single['value'], {'name': '新项目名称'});
    expect(config['permissionConfig']['manifestPermissions'], ['android.permission.INTERNET']);
    expect(config['features'], {'nodejs': 'enabled'});
    expect(tester.takeException(), isNull);
    await tester.pumpWidget(const SizedBox());
  });

  testWidgets('an invalid field in a collapsed group is still validated and revealed', (tester) async {
    await show(tester, dark: true, openConfiguration: true);
    await tester.ensureVisible(find.byKey(const ValueKey('project-main')));
    await tester.enterText(find.byKey(const ValueKey('project-main')), '');
    await tester.ensureVisible(find.byKey(const ValueKey('project-section-脚本和加密')));
    await tester.pumpAndSettle();
    // task-81：加密等级下方新增了 SJBC 说明行，页面变高 ⇒ ensureVisible 后 header 可能贴在
    // AppBar 下沿/视口边缘而收不到点击（tap 报 "widget is actually off-screen or obscured"）。
    // 这里先把内容往下拖一点让 header 落在视口中部再点——**产品行为未改**，只让这次交互可靠。
    await tester.drag(find.byType(ListView).first, const Offset(0, 120));
    await tester.pumpAndSettle();
    await tester.tap(find.byKey(const ValueKey('project-section-脚本和加密')));
    await tester.pumpAndSettle();
    expect(find.byKey(const ValueKey('project-main')), findsNothing);
    await tester.tap(find.text('保存配置'));
    await tester.pumpAndSettle();
    expect(writes, isEmpty);
    expect(find.byKey(const ValueKey('project-main')), findsOneWidget);
    expect(find.text('请输入相对路径'), findsOneWidget);
    expect(tester.getRect(find.byType(ListView).first)
        .contains(tester.getCenter(find.text('请输入相对路径'))), isTrue);
    expect(find.byKey(const ValueKey('project-abi')), findsNothing);
    expect(tester.takeException(), isNull);
    await tester.pumpWidget(const SizedBox());
  });

  testWidgets('log bridge switch is saved as launchConfig.logBridge', (tester) async {
    await show(tester, openConfiguration: true);
    final section = find.byKey(const ValueKey('project-section-启动界面'), skipOffstage: false);
    for (var i = 0; i < 12 && section.evaluate().isEmpty; i++) {
      await tester.drag(find.byType(ListView).first, const Offset(0, -400));
      await tester.pumpAndSettle();
    }
    expect(section, findsOneWidget);
    await tester.ensureVisible(section);
    await tester.pumpAndSettle();
    await tester.tap(section);
    await tester.pumpAndSettle();
    final bridge = find.byKey(const ValueKey('project-logBridge'), skipOffstage: false);
    expect(bridge, findsOneWidget);
    expect(find.text('VSCode 日志', skipOffstage: false), findsOneWidget);
    expect(tester.widget<SwitchListTile>(bridge).value, isFalse);
    await tester.ensureVisible(bridge);
    await tester.pumpAndSettle();
    await tester.tap(bridge);
    await tester.pumpAndSettle();
    expect(tester.widget<SwitchListTile>(bridge).value, isTrue);
    await tester.tap(find.text('保存配置'));
    await tester.pumpAndSettle();
    expect(writes.single['value'], {'launchConfig': {'logBridge': true}});
    expect(config['launchConfig']['logBridge'], true);
    expect(tester.takeException(), isNull);
    await tester.pumpWidget(const SizedBox());
  });

  testWidgets('leaving project settings can save the revision used by compile', (tester) async {
    await show(tester, openConfiguration: true);
    final name = find.byKey(const ValueKey('project-name'));
    await tester.ensureVisible(name);
    await tester.enterText(name, '新版项目');
    await tester.tap(find.byType(BackButton));
    await tester.pumpAndSettle();
    await tester.tap(find.text('保存'));
    await tester.pumpAndSettle();
    expect(find.text('新版项目'), findsOneWidget);
    expect(find.byKey(const ValueKey('project-name'), skipOffstage: false), findsNothing);
    await tester.tap(find.text('编译 APK'));
    await tester.pumpAndSettle();
    expect(writes.single['value'], {'name': '新版项目'});
    expect(builds.single, {'path': '/scripts/demo', 'revision': 'r1', 'compileSource': true});
    expect(tester.takeException(), isNull);
    await tester.pumpWidget(const SizedBox());
  });

  testWidgets('system back honors cancel, discard and save in configuration', (tester) async {
    await show(tester, openConfiguration: true);
    final name = find.byKey(const ValueKey('project-name'));
    Future<void> choose(String label) async {
      await tester.binding.handlePopRoute();
      await tester.pumpAndSettle();
      expect(find.text('保存项目配置？'), findsOneWidget);
      await tester.tap(find.text(label));
      await tester.pumpAndSettle();
    }

    await tester.enterText(name, '继续修改');
    await choose('继续编辑');
    expect(find.text('继续修改'), findsOneWidget);
    await choose('放弃修改');
    expect(find.text('项目演示'), findsOneWidget);
    expect(writes, isEmpty);
    await tester.tap(find.text('项目配置'));
    await tester.pumpAndSettle();
    await tester.enterText(name, '返回保存');
    await choose('保存');
    expect(find.text('返回保存'), findsOneWidget);
    expect(writes.single['value'], {'name': '返回保存'});
    expect(find.text('编译 APK'), findsOneWidget);
    await tester.pumpWidget(const SizedBox());
  });

  testWidgets('discarding project settings restores the compile overview', (tester) async {
    await show(tester, openConfiguration: true);
    await tester.enterText(find.byKey(const ValueKey('project-name')), '未保存的名称');
    await tester.tap(find.byType(BackButton));
    await tester.pumpAndSettle();
    await tester.tap(find.text('放弃修改'));
    await tester.pumpAndSettle();
    expect(find.text('项目演示'), findsOneWidget);
    expect(find.text('未保存的名称'), findsNothing);
    expect(find.text('编译 APK'), findsOneWidget);
    expect(writes, isEmpty);
    await tester.pumpWidget(const SizedBox());
  });

  for (final entry in const {'rhino': 'Rhino', 'quickjs': 'QuickJS', 'node': 'Node.js'}.entries) {
    testWidgets('${entry.value} is detected and compiles directly from the default page', (tester) async {
      engine = entry.key;
      await show(tester);
      expect(find.text(entry.value), findsOneWidget);
      expect(find.text('项目配置'), findsOneWidget);
      expect(find.byKey(const ValueKey('project-name'), skipOffstage: false), findsNothing);
      expect(find.text('保存配置'), findsNothing);
      await tester.tap(find.text('编译 APK'));
      await tester.pumpAndSettle();
      expect(writes, isEmpty);
      expect(builds.single, {'path': '/scripts/demo', 'revision': 'r0', 'compileSource': true});
      expect(find.text('APK 已生成'), findsOneWidget);
      await tester.pumpWidget(const SizedBox());
    });
  }

  testWidgets('native compile needs no script configuration and exposes its verified APK', (tester) async {
    nativeProject = true;
    await show(tester);
    expect(find.text('Java 演示'), findsOneWidget);
    expect(find.text('Android Java 工程'), findsOneWidget);
    expect(find.text('请安装 JDK 17。'), findsOneWidget);
    expect(find.text('管理工具链'), findsOneWidget);
    expect(find.text('项目配置'), findsNothing);
    expect(find.text('保存配置'), findsNothing);
    expect(find.byKey(const ValueKey('project-name')), findsNothing);
    await tester.tap(find.text('编译 APK'));
    await tester.pumpAndSettle();
    expect(writes, isEmpty);
    expect(builds.single, {'path': '/scripts/demo', 'revision': 'native-r1', 'compileSource': true});
    expect(find.text('APK 已生成'), findsOneWidget);
    expect(find.text('校验 APK'), findsOneWidget);
    final install = find.text('安装 APK');
    await tester.ensureVisible(install);
    await tester.tap(install);
    await tester.pumpAndSettle();
    expect(installs.single, {'id': 'job1'});
    expect(breakdownReads, 1, reason: 'Installing the same package should not read its ZIP again');
    expect(tester.takeException(), isNull);
    await tester.pumpWidget(const SizedBox());
  });
}
