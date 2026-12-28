import 'dart:convert';
import 'dart:io';
import 'dart:ui' as ui;

import 'package:flutter/material.dart';
import 'package:flutter/rendering.dart';
import 'package:flutter/services.dart';
import 'package:flutter_test/flutter_test.dart';

import '../lib/app_theme.dart';
import '../lib/bridge.dart';
import '../lib/glass.dart';
import '../lib/main.dart';

const _root = '/storage/emulated/0/脚本';
const _project = '界面控件与示例';
const _names = [
  '听海',
  '界面控件与示例',
  '日常工具',
  'main.js',
  '配置文件.json',
  '说明文档.md',
  '运行记录.log',
  '自适应多分辨率布局示例.js',
  '批量处理.node.js',
];
Object? _reply(String method, Map args) {
  switch (method) {
    case 'runtimePreferences':
      return {
        'stableMode': false,
        'consoleMaxLogCount': 5000,
        'logMaxFileSize': 1024,
        'logMaxBackups': 5,
        'consoleInitialReadFileSize': 256,
      };
    case 'scriptsRoot':
      return {'path': _root};
    case 'projectBuildStatus':
      return null;
    case 'aboutInfo':
      return {'versionName': '预览版', 'author': 'Jdkshen'};
    case 'computerPluginState':
      return {
        'serverState': 'disconnected',
        'debugServerListening': false,
        'clientStateKnown': true,
        'clientState': 0,
        'addresses': ['192.168.1.8'],
      };
    case 'androidToolchainStatus':
      return {'gradle': {}, 'java': {}};
    case 'toolkitCall':
      return {
        'ok': true,
        'data': {'items': [], 'homePath': _root},
      };
    case 'trashList':
      return [];
    case 'privilegeControl':
      return {
        'provider': 'internal-adb',
        'selected': true,
        'available': true,
        'active': true,
        'activationSource': 'terminal',
        'backendUid': 2000,
        'componentInstalled': true,
        'wirelessSupported': true,
        'paired': true,
        'keepAliveMode': 'continuous',
        'effectiveKeepAliveMode': 'continuous',
        'pcActivation': {'enabled': true},
        'busy': false,
        'stopping': false,
      };
    case 'virtualDisplayControl':
      return {
        'ok': true,
        'shizukuRunning': false,
        'backend': 'internal-adb',
        'backendRunning': true,
        'backendAuthorized': true,
        'backendOnDemand': true,
        'systemCheck': {'verified': true, 'residuals': []},
        'phone': {'width': 1080, 'height': 2400, 'dpi': 440},
        'active': false,
        'displayId': -1,
        'floatingAvailable': true,
        'scripts': [],
        'apps': [
          {'label': '时钟', 'packageName': 'org.example.clock'},
          {'label': '设置', 'packageName': 'com.android.settings'},
        ],
      };
    case 'bootstrap':
      return {'scripts': _root, 'samples': '/samples', 'dark': false};
    case 'list':
      return [
        for (var i = 0; i < _names.length; i++)
          {
            'name': _names[i],
            'path': '$_root/${_names[i]}',
            'directory': i < 3,
            'project': i == 0 || i == 1,
            'size': 42010,
            'modified': 1798340990000 - i * 582010,
          },
      ];
    case 'fileClipboard':
      return {'paths': []};
    case 'sampleLibrary':
    case 'importRecords':
      return [];
    case 'tasks':
      return {
        'running': [
          for (final engine in ['Rhino', 'QuickJS', 'Node.js'])
            {
              'token': 'script:$engine',
              'name': '$engine 自适应布局演示.js',
              'kind': 'script',
              'engine': engine,
              'detail': '正在运行',
              'path': '$_root/$_project/main.js',
            },
        ],
        'scheduled': [],
      };
    case 'deviceState':
      return {
        'floatingWindowShowing': false,
        'accessibilityEnabled': true,
        'accessibilityConnected': true,
        'accessibilitySettingsReadable': true,
        'overlayGranted': true,
        'storageGranted': true,
      };
    case 'mcpState':
      return {'running': false, 'liveRunning': false, 'port': 8765};
    case 'localCatalog':
      return {'items': []};
    case 'mcpWorkspaceReview':
      return {'items': []};
    case 'previewFilePage':
      return {
        'bytes': base64Encode(utf8.encode('console.log("测试文本");')),
        'version': '1',
        'size': 26,
      };
    case 'projectLoad':
      return {
        'path': '$_root/$_project',
        'revision': 'v1',
        'engine': 'node',
        'config': {
          'name': _project,
          'main': 'main.js',
          'versionName': '1.0',
          'versionCode': 1,
          'abis': ['arm64-v8a'],
          'packageName': 'com.example.test',
        },
      };
    case 'liveLogs':
      return {
        'version': 1,
        'generation': 1,
        'content': args['since'] == 1 ? '' : '12:00:01.526/I: 已加载示例脚本\n12:00:02.500/D: 读取配置完成\n12:00:03.500/E: 路径不存在',
      };
    default:
      return {};
  }
}

Future<void> _font(String family, String? path) async {
  if (path == null || path.isEmpty) return;
  final loader = FontLoader(family);
  loader.addFont(File(path).readAsBytes().then((b) => ByteData.sublistView(b)));
  await loader.load();
}

void main() {
  TestWidgetsFlutterBinding.ensureInitialized();
  final output = Platform.environment['AIJS_UI_PREVIEWS'];
  final messenger =
      TestDefaultBinaryMessengerBinding.instance.defaultBinaryMessenger;
  setUpAll(() async {
    await _font('sans-serif', Platform.environment['AIJS_DRAWER_FONT']);
    await _font('monospace', Platform.environment['AIJS_DRAWER_FONT']);
    await _font('MaterialIcons', Platform.environment['AIJS_DRAWER_ICONS']);
    GlassRefraction.preference = false;
    messenger.setMockDecodedMessageHandler<String>(LocalBridge.channel, (
      raw,
    ) async {
      final request = jsonDecode(raw!) as Map;
      return jsonEncode({
        'ok': true,
        'data': _reply(request['method'], request['args'] ?? {}),
      });
    });
    messenger.setMockMethodCallHandler(
      const MethodChannel('autojs.local.logs'),
      (_) async => null,
    );
  });
  tearDownAll(() {
    GlassRefraction.reset();
    messenger.setMockDecodedMessageHandler<String>(LocalBridge.channel, null);
    messenger.setMockMethodCallHandler(
      const MethodChannel('autojs.local.logs'),
      null,
    );
  });
  final screens = <String, Widget>{
    'home': Home(onTheme: (_) {}),
    'sample': const FileBrowser(
      root: '/samples',
      title: '示例文件',
      readOnly: true,
      revision: 0,
    ),
    'resources': const CatalogPage(plugin: false, revision: 0),
    'plugins': const CatalogPage(
      plugin: true,
      revision: 0,
      unifiedComponents: true,
    ),
    'task': TaskPage(active: true, openDevice: () {}),
    'settings': GeneralSettingsPage(root: _root, onTheme: (_) {}),
    'tools': const ToolkitPage(),
    'drawer': ServiceDrawer(
      active: true,
      root: _root,
      onTheme: (_) {},
      openWorkspace: () {},
      onTab: (_) {},
      openPage: (_) {},
    ),
    'guide': const GuidePage(),
    'about': const GlassAboutPage(),
    'recycle': const TrashPage(),
    'device': const DevicePage(),
    'device-settings': const DeviceSettingsPage(),
    'privilege': const PrivilegePage(),
    'virtual': const VirtualDisplayPage(),
    'guest': const AndroidGuestVmPage(),
    'vmos': const AndroidGuestVmPage.vmos(),
    'toolchain': const AndroidToolchainPage(),
    'component': const ComponentsPage(),
    'mcp': const McpTestPage(active: true),
    'skills': const McpSkillLibraryPage(),
    'review': const McpWorkspaceReviewPage(),
    'code': const FilePreviewPage(path: '$_root/main.js'),
    'package': const ProjectPage(path: '$_root/$_project'),
    'log': const LogPage(),
    'connect': const ComputerPluginSheet(),
    'outbound': const ComputerPluginSheet(activeConnectOnly: true),
  };
  for (final entry in screens.entries) {
    for (final dark in [false, true]) {
      final mode = dark ? 'dark' : 'light';
      testWidgets('${entry.key} $mode', (tester) async {
        tester.view.devicePixelRatio = 2;
        tester.view.physicalSize = dark
            ? const Size(640, 1280)
            : const Size(720, 1600);
        addTearDown(tester.view.resetDevicePixelRatio);
        addTearDown(tester.view.resetPhysicalSize);
        addTearDown(() => tester.pumpWidget(const SizedBox()));
        final theme = AppTheme.create(dark);
        final boundaryKey = GlobalKey();
        await tester.pumpWidget(
          MaterialApp(
            theme: theme.copyWith(
              textTheme: theme.textTheme.apply(fontFamily: 'sans-serif'),
              primaryTextTheme: theme.primaryTextTheme.apply(
                fontFamily: 'sans-serif',
              ),
            ),
            builder: (ctx, child) => MediaQuery(
              data: MediaQuery.of(ctx)
                  .copyWith(textScaler: TextScaler.linear(dark ? 1.35 : 1)),
              child: child!,
            ),
            home: RepaintBoundary(
              key: boundaryKey,
              child: GlassBackground(child: Scaffold(body: entry.value)),
            ),
          ),
        );
        await tester.pump();
        await tester.pump(const Duration(milliseconds: 500));
        await tester.pump();
        expect(tester.takeException(), isNull);
        if (entry.key == 'tools') {
          expect(find.textContaining('操作目录：null'), findsNothing);
        }
        if (entry.key == 'outbound' || entry.key == 'connect') {
          expect(find.textContaining('连接教程'), findsOneWidget);
        }
        if (entry.key == 'component') {
          expect(find.text('随包合计 '), findsNothing);
        }
        if (output != null) {
          final boundary = tester.renderObject<RenderRepaintBoundary>(
            find.byKey(boundaryKey),
          );
          await tester.runAsync(() async {
            final image = await boundary.toImage(pixelRatio: 1.25);
            try {
              final data = (await image.toByteData(
                format: ui.ImageByteFormat.png,
              ))!;
              await File('$output/${entry.key}-$mode.png').writeAsBytes(
                data.buffer.asUint8List(data.offsetInBytes, data.lengthInBytes),
              );
            } finally {
              image.dispose();
            }
          });
        }
        expect(tester.takeException(), isNull);
        tester.view.physicalSize = const Size(1280, 640);
        await tester.pump();
        await tester.pump(const Duration(milliseconds: 350));
        expect(tester.takeException(), isNull);
        const searchPages = ['home', 'sample', 'resources', 'plugins', 'task'];
        if (entry.key == 'home') {
          await tester.tap(find.byTooltip('搜索文件'));
        } else if ([
          'sample',
          'resources',
          'plugins',
          'task',
        ].contains(entry.key)) {
          final dynamic state = tester.state(
            find.byType(entry.value.runtimeType),
          );
          state.toggleSearch();
        }
        await tester.pump();
        await tester.pump(const Duration(milliseconds: 300));
        final input = find.byType(EditableText);
        if (searchPages.contains(entry.key)) {
          expect(input, findsOneWidget);
          await tester.enterText(input, 'main.js');
        }
        if (entry.key == 'connect' || input.evaluate().isNotEmpty) {
          tester.view.viewInsets = const FakeViewPadding(bottom: 380);
          addTearDown(tester.view.resetViewInsets);
          await tester.pump();
          await tester.pump(const Duration(milliseconds: 350));
          expect(tester.takeException(), isNull);
          if (searchPages.contains(entry.key)) {
            expect(
              tester.widget<EditableText>(input).focusNode.hasFocus,
              isTrue,
            );
            expect(
              tester.widget<EditableText>(input).controller.text,
              'main.js',
            );
          }
          tester.view.resetViewInsets();
          await tester.pump();
          await tester.pump(const Duration(milliseconds: 350));
          expect(tester.takeException(), isNull);
        }
      });
    }
  }
}
