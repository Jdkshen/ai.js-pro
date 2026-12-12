import 'dart:convert';
import 'package:flutter/material.dart';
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
              : {'path': '/scripts/demo', 'revision': 'r${writes.length}', 'config': config, 'engine': engine};
        } else if (request['method'] == 'projectBuild') {
          builds.add(args);
          data = {'id': 'job1', 'projectPath': '/scripts/demo', 'status': 'success',
                  'stage': 'verify', 'path': '/storage/emulated/0/demo.apk',
                  'size': 5120, 'sha256': List.filled(64, 'a').join(), 'warnings': []};
        } else if (request['method'] == 'apkBreakdown') {
          data = {'buckets': []};
        } else if (request['method'] == 'projectBuildInstall') {
          installs.add(args);
        } else if (request['method'] != 'projectBuildStatus') {
          throw StateError('Unexpected request: ${request['method']}');
        }
        return jsonEncode({'ok': true, 'data': data});
      });
  });
  tearDown(() {
    GlassRefraction.reset();
    TestDefaultBinaryMessengerBinding.instance.defaultBinaryMessenger.setMockDecodedMessageHandler<String>(LocalBridge.channel, null);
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
    expect(tester.takeException(), isNull);
    await tester.pumpWidget(const SizedBox());
  });
}
