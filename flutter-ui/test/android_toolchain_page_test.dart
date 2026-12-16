import 'dart:convert';

import 'package:flutter/material.dart';
import 'package:flutter_test/flutter_test.dart';

import '../lib/bridge.dart';
import '../lib/main.dart';

void main() {
  TestWidgetsFlutterBinding.ensureInitialized();
  final messenger =
      TestDefaultBinaryMessengerBinding.instance.defaultBinaryMessenger;
  late List<Map<String, dynamic>> calls;
  late Map<String, dynamic> readiness;
  late Map<String, dynamic> gradleStatus;
  late List<Map<String, dynamic>> components;

  setUp(() {
    calls = [];
    readiness = {
      'android-jdk': {
        'ready': true,
        'installed': true,
        'version': '17.0.1',
        'home': '/app/jdk17',
      },
      'android-sdk': {'ready': false, 'installed': true, 'version': '35'},
      'android-gradle': {'ready': false, 'installed': false},
    };
    gradleStatus = {
      'ready': false,
      'jdkHome': '/app/jdk17',
      'missing': ['sdkBuildTools', 'gradleDistribution'],
    };
    components = [
      {'id': 'apk-resources', 'version': 'v2', 'installed': true},
      {'id': 'jadx', 'version': 'v1', 'installed': true},
      {
        'id': 'android-jdk',
        'name': 'JDK',
        'version': '17.0.1',
        'installed': true,
      },
      {
        'id': 'android-sdk',
        'name': 'Android SDK',
        'version': '35',
        'installed': true,
      },
      {'id': 'android-gradle', 'name': 'Gradle', 'installed': false},
      {'id': 'cpp', 'name': 'C / C++ 工具链', 'installed': false},
    ];
    messenger.setMockDecodedMessageHandler<String>(LocalBridge.channel, (
      message,
    ) async {
      final request = Map<String, dynamic>.from(jsonDecode(message!));
      calls.add(request);
      if (request['method'] == 'androidVmosControl') {
        return jsonEncode({
          'ok': true,
          'data': {
            'state': 'DISCONNECTED',
            'active': false,
            'screenAvailable': false,
          },
        });
      }
      if (request['method'] == 'toolkitCall') {
        final args = request['args'] as Map;
        final name = args['name'];
        final arguments = args['arguments'] as Map;
        Map<String, dynamic> data;
        if (name == 'apk_component_install') {
          final component = arguments['component'];
          final inventory = components.singleWhere(
            (item) => item['id'] == component,
          );
          inventory.addAll({'installed': true, 'version': '8.10'});
          readiness[component as String] = {
            'ready': true,
            'installed': true,
            'version': '8.10',
            'home': '/app/gradle',
          };
          gradleStatus['gradleHome'] = '/app/gradle';
          (gradleStatus['missing'] as List).remove('gradleDistribution');
          data = {'jobId': 'install-gradle', 'state': 'SUCCEEDED'};
        } else if (name == 'apk_component_status' &&
            arguments['refresh'] == true) {
          data = {'jobId': 'check-update', 'state': 'SUCCEEDED'};
        } else if (name == 'apk_component_status') {
          data = {'components': components};
        } else {
          throw StateError('Unexpected toolkit call: $name');
        }
        return jsonEncode({
          'ok': true,
          'data': {'ok': true, 'data': data},
        });
      }
      return jsonEncode({
        'ok': true,
        'data': {
          'root': '/app/compiler-toolchains/android',
          'configuration': {'jdkHome': '/app/jdk17'},
          'java': {'ready': true},
          'gradle': gradleStatus,
          'components': readiness,
          'apkResources': {'installed': true, 'version': 'v2'},
        },
      });
    });
  });

  tearDown(
    () => messenger.setMockDecodedMessageHandler<String>(
      LocalBridge.channel,
      null,
    ),
  );

  Future<void> show(WidgetTester tester) async {
    await tester.binding.setSurfaceSize(const Size(420, 900));
    addTearDown(() => tester.binding.setSurfaceSize(null));
    await tester.pumpWidget(const MaterialApp(home: AndroidToolchainPage()));
    await tester.pumpAndSettle();
  }

  Finder componentRow(String id) =>
      find.byKey(ValueKey('android-toolchain-component-$id'));

  testWidgets(
    'shows separate readiness and saves shared paths only on request',
    (tester) async {
      await show(tester);

      expect(calls.map((request) => request['method']), [
        'androidToolchainStatus',
      ]);
      expect(find.text('Android Java'), findsOneWidget);
      expect(
        find.descendant(
          of: componentRow('android-jdk'),
          matching: find.text('已检测到 · 17.0.1'),
        ),
        findsOneWidget,
      );
      expect(
        find.descendant(
          of: componentRow('android-sdk'),
          matching: find.text('已安装 · 未就绪'),
        ),
        findsOneWidget,
      );
      expect(
        find.descendant(
          of: componentRow('android-gradle'),
          matching: find.text('未就绪'),
        ),
        findsOneWidget,
      );
      expect(find.byType(TextFormField), findsNothing);
      expect(find.text('配置工具链目录'), findsNothing);
      await tester.tap(find.text('运行与设置'));
      await tester.pumpAndSettle();
      expect(find.text('Gradle 工程'), findsNothing);
      expect(calls.map((request) => request['method']), [
        'androidToolchainStatus',
      ]);
      await tester.ensureVisible(find.text('配置工具链目录'));
      await tester.tap(find.text('配置工具链目录'));
      await tester.pumpAndSettle();
      final sdk = find.byKey(const ValueKey('android-toolchain-sdkHome'));
      await tester.enterText(sdk, '/app/sdk');
      await tester.tap(find.text('保存'));
      await tester.pumpAndSettle();

      expect(calls.last['method'], 'androidToolchainConfigure');
      expect(calls.last['args'], {
        'jdkHome': '/app/jdk17',
        'sdkHome': '/app/sdk',
        'gradleHome': '',
        'gradleUserHome': '',
      });
    },
  );

  testWidgets(
    'Java resource action opens the existing focused component controls',
    (tester) async {
      await show(tester);
      await tester.tap(find.text('APK 资源组件'));
      await tester.pumpAndSettle();

      expect(
        find.byKey(const ValueKey('components-toolkit-card-apk-resources')),
        findsOneWidget,
      );
      expect(
        find.byKey(const ValueKey('components-toolkit-card-jadx')),
        findsNothing,
      );
      expect(calls.map((request) => request['method']), [
        'androidToolchainStatus',
        'toolkitCall',
      ]);
      expect(calls.last['args']['name'], 'apk_component_status');
    },
  );

  testWidgets('a Gradle prerequisite opens its own component', (tester) async {
    await show(tester);
    await tester.tap(componentRow('android-sdk'));
    await tester.pumpAndSettle();

    expect(
      find.byKey(const ValueKey('components-toolkit-card-android-sdk')),
      findsOneWidget,
    );
    expect(
      find.byKey(const ValueKey('components-toolkit-card-android-jdk')),
      findsNothing,
    );
  });

  testWidgets('opens VMOS+ from the toolchain runtime section', (tester) async {
    await show(tester);
    await tester.tap(find.text('运行与设置'));
    await tester.pumpAndSettle();
    expect(
      find.byKey(const ValueKey('android-guest-vm-entry')),
      findsOneWidget,
    );
    await tester.tap(find.byKey(const ValueKey('android-vmos-entry')));
    await tester.pumpAndSettle();
    expect(find.text('VMOS+'), findsOneWidget);
    expect(find.text('未连接'), findsOneWidget);
    expect(calls.last['method'], 'androidVmosControl');
    expect(calls.last['args'], {'action': 'status'});
  });

  testWidgets(
    'native compilation and terminal are reachable on a narrow screen',
    (tester) async {
      await tester.binding.setSurfaceSize(const Size(320, 640));
      addTearDown(() => tester.binding.setSurfaceSize(null));
      await tester.pumpWidget(
        MaterialApp(
          builder: (context, child) => MediaQuery(
            data: MediaQuery.of(context)
                .copyWith(textScaler: const TextScaler.linear(1.3)),
            child: child!,
          ),
          home: const AndroidToolchainPage(),
        ),
      );
      await tester.pumpAndSettle();

      expect(find.text('Gradle 工程'), findsOneWidget);
      expect(find.text('C / C++ 工具链'), findsNothing);
      await tester.tap(find.text('C / C++'));
      await tester.pumpAndSettle();
      expect(find.text('编译器与链接器'), findsOneWidget);
      expect(find.text('APK 资源组件'), findsNothing);
      await tester.tap(find.text('C / C++ 工具链'));
      await tester.pumpAndSettle();
      expect(
        find.byKey(const ValueKey('components-toolkit-card-cpp')),
        findsOneWidget,
      );
      expect(
        find.byKey(const ValueKey('components-toolkit-card-apk-resources')),
        findsNothing,
      );

      await tester.tap(find.byType(BackButton));
      await tester.pumpAndSettle();
      expect(find.text('编译器与链接器'), findsOneWidget);
      await tester.tap(find.text('打开编译终端'));
      await tester.pumpAndSettle();
      expect(calls.last['method'], 'openTerminal');
      await tester.tap(find.text('运行与设置'));
      await tester.pumpAndSettle();
      expect(find.text('运行环境'), findsOneWidget);
      expect(find.text('配置工具链目录'), findsOneWidget);
      await tester.tap(find.text('打开终端'));
      await tester.pumpAndSettle();
      expect(calls.last['method'], 'openTerminal');
      expect(calls.last['args'], {'backend': 'app'});
      expect(tester.takeException(), isNull);
    },
  );

  testWidgets(
    'recognizes manual toolchains and wrapper caches without managed components',
    (tester) async {
      readiness['android-jdk'] = {'installed': false, 'ready': false};
      gradleStatus['wrapperCachePresent'] = true;
      (gradleStatus['missing'] as List).remove('gradleDistribution');
      await show(tester);

      expect(
        find.descendant(
          of: componentRow('android-jdk'),
          matching: find.text('已检测到'),
        ),
        findsOneWidget,
      );
      expect(
        find.descendant(
          of: componentRow('android-gradle'),
          matching: find.text('已检测到 Gradle 缓存'),
        ),
        findsOneWidget,
      );
    },
  );

  testWidgets(
    'toolchain manager filters actual cards and rechecks readiness after install',
    (tester) async {
      await show(tester);
      await tester.tap(find.text('下载与更新工具链'));
      await tester.pumpAndSettle();

      expect(find.text('Android 工具链组件'), findsOneWidget);
      for (final id in ['android-jdk', 'android-sdk', 'android-gradle']) {
        expect(
          find.byKey(ValueKey('components-toolkit-card-$id')),
          findsOneWidget,
        );
      }
      for (final id in ['jadx', 'apk-resources', 'cpp']) {
        expect(
          find.byKey(ValueKey('components-toolkit-card-$id')),
          findsNothing,
        );
      }

      await tester.tap(
        find.byKey(const ValueKey('components-toolkit-action-android-jdk')),
      );
      await tester.pumpAndSettle();
      final check = calls
          .where((request) => request['method'] == 'toolkitCall')
          .map((request) => request['args'] as Map)
          .singleWhere((args) => args['arguments']['refresh'] == true);
      expect(check['name'], 'apk_component_status');
      expect(check['arguments'], {'component': 'android-jdk', 'refresh': true});

      await tester.tap(
        find.byKey(const ValueKey('components-toolkit-action-android-gradle')),
      );
      await tester.pumpAndSettle();
      final install = calls
          .where((request) => request['method'] == 'toolkitCall')
          .map((request) => request['args'] as Map)
          .singleWhere((args) => args['name'] == 'apk_component_install');
      expect(install['arguments'], {'component': 'android-gradle'});
      await tester.tap(find.byType(BackButton));
      await tester.pumpAndSettle();

      expect(calls.last['method'], 'androidToolchainStatus');
      expect(
        find.descendant(
          of: componentRow('android-gradle'),
          matching: find.text('已检测到 · 8.10'),
        ),
        findsOneWidget,
      );
      expect(find.byType(TextFormField), findsNothing);
    },
  );
}
