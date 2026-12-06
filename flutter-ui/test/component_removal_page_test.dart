import 'dart:async';
import 'dart:convert';

import 'package:flutter/material.dart';
import 'package:flutter_test/flutter_test.dart';

import '../lib/bridge.dart';
import '../lib/components_logic.dart';
import '../lib/main.dart';

void main() {
  TestWidgetsFlutterBinding.ensureInitialized();
  late List<Map<String, dynamic>> tools;
  late List<Map<String, dynamic>> files;
  late List<Map<String, dynamic>> states;
  late List<Map<String, dynamic>> calls;
  String? removeError;
  Completer<void>? removeGate;
  bool omitRemovalConfirmation = false;

  Map<String, dynamic> tool(String id, {bool builtin = false}) => {
    'id': id,
    'installed': true,
    'available': true,
    'version': '1.0',
    'installedBytes': 1024,
    'builtin': builtin,
  };
  List<Map<String, dynamic>> removals() => calls
      .where(
        (call) => const {
          'apk_component_remove',
          'file_component_remove',
        }.contains(call['name']),
      )
      .toList();

  Future<void> mount(WidgetTester tester, {bool narrow = false}) async {
    await tester.binding.setSurfaceSize(
      narrow ? const Size(320, 900) : const Size(500, 1200),
    );
    addTearDown(() => tester.binding.setSurfaceSize(null));
    await tester.pumpWidget(
      MaterialApp(
        theme: ThemeData.dark(useMaterial3: true),
        builder: narrow
            ? (_, child) => MediaQuery(
                data: const MediaQueryData(
                  size: Size(320, 900),
                  textScaler: TextScaler.linear(1.3),
                ),
                child: child!,
              )
            : null,
        home: const Scaffold(
          body: SingleChildScrollView(
            child: ComponentsPage(
              embedded: true,
              showPackaging: false,
              unified: true,
            ),
          ),
        ),
      ),
    );
    await tester.pump();
    await tester.pump();
    await tester.pump();
  }

  Future<void> openRemoval(WidgetTester tester, String key) async {
    final button = find.byKey(ValueKey(key));
    await tester.ensureVisible(button);
    await tester.tap(button);
    await tester.pumpAndSettle();
    expect(
      find.byKey(const ValueKey('components-remove-confirm')),
      findsOneWidget,
    );
    expect(removals(), isEmpty);
  }

  Future<void> confirm(WidgetTester tester, {bool settle = true}) async {
    await tester.tap(
      find.byKey(const ValueKey('components-remove-confirm-ok')),
    );
    if (settle) {
      await tester.pumpAndSettle();
    } else {
      await tester.pump();
      await tester.pump(const Duration(milliseconds: 300));
    }
  }

  setUp(() {
    tools = [
      tool('jadx'),
      tool('d8', builtin: true),
      tool('smali', builtin: true),
      tool('apksig', builtin: true),
    ];
    files = [
      {
        'id': 'ocr',
        'name': 'OCR 组件',
        'installed': true,
        'version': '1.0',
        'versions': 2,
        'totalBytes': 4096,
      },
    ];
    states = [];
    calls = [];
    removeError = null;
    removeGate = null;
    omitRemovalConfirmation = false;
    TestDefaultBinaryMessengerBinding.instance.defaultBinaryMessenger
        .setMockDecodedMessageHandler<String>(LocalBridge.channel, (
          message,
        ) async {
          final request = Map<String, dynamic>.from(jsonDecode(message!));
          if (request['method'] == 'componentsFileList') {
            return jsonEncode({
              'ok': true,
              'data': {'items': files},
            });
          }
          if (request['method'] == 'componentsAutoStatus') {
            return jsonEncode({
              'ok': true,
              'data': {'items': states},
            });
          }
          if (request['method'] != 'toolkitCall')
            throw StateError('Unexpected bridge ${request['method']}');
          final call = Map<String, dynamic>.from(request['args']);
          calls.add(call);
          final arguments = Map<String, dynamic>.from(call['arguments']);
          dynamic data;
          if (call['name'] == 'apk_component_status') {
            data = {'components': tools};
          } else if (call['name'] == 'apk_job_status') {
            data = {'jobId': 'busy', 'state': 'RUNNING'};
          } else if (call['name'] == 'apk_component_remove' ||
              call['name'] == 'file_component_remove') {
            await removeGate?.future;
            if (omitRemovalConfirmation)
              return jsonEncode({
                'ok': true,
                'data': {'ok': true, 'data': {}},
              });
            if (removeError != null)
              return jsonEncode({
                'ok': true,
                'data': {
                  'ok': false,
                  'error': {'code': removeError, 'message': 'busy fixture'},
                },
              });
            final id = arguments['component'] ?? arguments['id'];
            if (call['name'] == 'apk_component_remove') {
              tools = tools
                  .map(
                    (item) => item['id'] != id
                        ? item
                        : {
                            'id': id,
                            'installed': false,
                            'available': false,
                            'installedBytes': 32,
                            'hasLocalFiles': false,
                          },
                  )
                  .toList();
            } else {
              files = files
                  .map(
                    (item) => item['id'] != id
                        ? item
                        : {
                            'id': id,
                            'installed': false,
                            'versions': 0,
                            'totalBytes': 32,
                            'removable': false,
                          },
                  )
                  .toList();
              states = [
                {'id': id, 'installed': false, 'state': 'idle'},
              ];
            }
            data = {'installed': false, 'removedCount': 2};
          } else {
            throw StateError('Unexpected action ${call['name']}');
          }
          return jsonEncode({
            'ok': true,
            'data': {'ok': true, 'data': data},
          });
        });
  });

  tearDown(() {
    TestDefaultBinaryMessengerBinding.instance.defaultBinaryMessenger
        .setMockDecodedMessageHandler<String>(LocalBridge.channel, null);
  });

  test(
    'local files include inactive versions while builtins remain undeletable',
    () {
      expect(
        FileComponentEntry.fromJson({'id': 'ocr', 'versions': 1}).hasLocalFiles,
        isTrue,
      );
      expect(
        FileComponentEntry.fromJson({'id': 'ocr', 'totalBytes': 20})
            .hasLocalFiles,
        isTrue,
      );
      expect(FileComponentEntry.fromJson({'id': 'ocr'}).hasLocalFiles, isFalse);
      expect(
        FileComponentEntry.fromJson({
          'id': 'ocr',
          'removable': false,
          'totalBytes': 4096,
        }).hasLocalFiles,
        isFalse,
      );
      expect(
        FileComponentEntry.fromJson({'id': 'ocr', 'hasLocalFiles': true})
            .hasLocalFiles,
        isTrue,
      );
      expect(
        ToolkitComponentEntry({'id': 'jadx', 'hasLocalFiles': true})
            .hasLocalFiles,
        isTrue,
      );
      expect(
        ToolkitComponentEntry({
          'id': 'jadx',
          'versions': ['1.0'],
        }).hasLocalFiles,
        isTrue,
      );
      expect(
        ToolkitComponentEntry({
          'id': 'd8',
          'builtin': true,
          'installed': true,
          'hasLocalFiles': true,
        }).hasLocalFiles,
        isFalse,
      );
    },
  );

  testWidgets(
    'builtins have no delete action and cancellation never changes storage',
    (tester) async {
      await mount(tester, narrow: true);
      for (final id in ['d8', 'smali', 'apksig']) {
        expect(
          find.byKey(ValueKey('components-toolkit-remove-$id')),
          findsNothing,
        );
      }
      await openRemoval(tester, 'components-toolkit-remove-jadx');
      expect(find.textContaining('脚本、源工程和其他组件会保留'), findsOneWidget);
      await tester.tap(
        find.byKey(const ValueKey('components-remove-confirm-cancel')),
      );
      await tester.pumpAndSettle();
      expect(removals(), isEmpty);
      expect(
        find.byKey(const ValueKey('components-toolkit-remove-jadx')),
        findsOneWidget,
      );
      expect(tester.takeException(), isNull);
    },
  );

  testWidgets(
    'confirmed tool deletion reads the new inventory and allows downloading again',
    (tester) async {
      await mount(tester);
      await openRemoval(tester, 'components-toolkit-remove-jadx');
      await confirm(tester);
      expect(removals().single['arguments'], {'component': 'jadx'});
      expect(
        find.byKey(const ValueKey('components-toolkit-remove-jadx')),
        findsNothing,
      );
      final button = find.byKey(
        const ValueKey('components-toolkit-action-jadx'),
      );
      expect(tester.widget<FilledButton>(button).onPressed, isNotNull);
      expect(
        find.descendant(of: button, matching: find.text('下载')),
        findsOneWidget,
      );
      expect(calls.last['name'], 'apk_component_status');
    },
  );

  testWidgets(
    'confirmed file deletion removes all local versions and refreshes download state',
    (tester) async {
      tools = [];
      await mount(tester, narrow: true);
      await openRemoval(tester, 'components-file-remove-ocr');
      expect(find.textContaining('可能需要重启 App'), findsOneWidget);
      await confirm(tester);
      expect(removals().single['name'], 'file_component_remove');
      expect(removals().single['arguments'], {'id': 'ocr'});
      expect(
        find.byKey(const ValueKey('components-file-remove-ocr')),
        findsNothing,
      );
      expect(
        find.byKey(const ValueKey('components-file-deactivate-ocr')),
        findsNothing,
      );
      final download = find.byKey(
        const ValueKey('components-file-auto-retry-ocr'),
      );
      expect(tester.widget<ButtonStyleButton>(download).onPressed, isNotNull);
      expect(tester.takeException(), isNull);
    },
  );

  testWidgets(
    'inactive file versions and tool leftovers can still be deleted',
    (tester) async {
      files.single['installed'] = false;
      tools = [
        {'id': 'jadx', 'installed': false, 'hasLocalFiles': true},
      ];
      await mount(tester);
      expect(
        find.byKey(const ValueKey('components-file-remove-ocr')),
        findsOneWidget,
      );
      expect(
        find.byKey(const ValueKey('components-file-deactivate-ocr')),
        findsNothing,
      );
      expect(
        find.byKey(const ValueKey('components-toolkit-remove-jadx')),
        findsOneWidget,
      );
    },
  );

  for (final file in [false, true]) {
    testWidgets('busy ${file ? 'file' : 'tool'} cannot be removed', (
      tester,
    ) async {
      if (file) {
        tools = [];
        states = [
          {'id': 'ocr', 'installed': true, 'state': 'downloading'},
        ];
      } else {
        tools = [
          tool('jadx')..['latestJob'] = {'jobId': 'busy', 'state': 'RUNNING'},
        ];
      }
      await mount(tester);
      final button = find.byKey(
        ValueKey(
          file
              ? 'components-file-remove-ocr'
              : 'components-toolkit-remove-jadx',
        ),
      );
      expect(tester.widget<TextButton>(button).onPressed, isNull);
      expect(removals(), isEmpty);
      await tester.pumpWidget(const SizedBox());
    });
  }

  for (final error in ['COMPONENT_BUSY', 'COMPONENT_IN_USE']) {
    testWidgets(
      'failed deletion preserves the installed file and explains $error',
      (tester) async {
        tools = [];
        removeError = error;
        await mount(tester);
        await openRemoval(tester, 'components-file-remove-ocr');
        await confirm(tester);
        expect(
          find.byKey(const ValueKey('components-file-remove-ocr')),
          findsOneWidget,
        );
        expect(
          find.byKey(const ValueKey('components-file-deactivate-ocr')),
          findsOneWidget,
        );
        expect(find.textContaining(error), findsWidgets);
        expect(find.textContaining('已删除，可随时重新下载'), findsNothing);
      },
    );
  }

  testWidgets(
    'tool delete failure remains visible and does not clear installed state',
    (tester) async {
      removeError = 'COMPONENT_BUSY';
      await mount(tester);
      await openRemoval(tester, 'components-toolkit-remove-jadx');
      await confirm(tester);
      expect(
        find.byKey(const ValueKey('components-toolkit-remove-jadx')),
        findsOneWidget,
      );
      expect(find.textContaining('删除失败：'), findsOneWidget);
      final details = find.byKey(
        const ValueKey('components-toolkit-details-jadx'),
      );
      await tester.ensureVisible(details);
      await tester.tap(find.descendant(of: details, matching: find.text('详情')));
      await tester.pumpAndSettle();
      expect(find.textContaining('COMPONENT_BUSY'), findsWidgets);
      expect(tester.takeException(), isNull);
    },
  );

  testWidgets(
    'one in-flight delete disables repeated submissions and other tool actions',
    (tester) async {
      removeGate = Completer<void>();
      await mount(tester);
      await openRemoval(tester, 'components-toolkit-remove-jadx');
      await confirm(tester, settle: false);
      expect(removals().length, 1);
      expect(
        tester
            .widget<TextButton>(
              find.byKey(const ValueKey('components-toolkit-remove-jadx')),
            )
            .onPressed,
        isNull,
      );
      expect(
        tester
            .widget<FilledButton>(
              find.byKey(const ValueKey('components-toolkit-action-jadx')),
            )
            .onPressed,
        isNull,
      );
      removeGate!.complete();
      await tester.pumpAndSettle();
      expect(removals().length, 1);
      expect(
        find.byKey(const ValueKey('components-toolkit-remove-jadx')),
        findsNothing,
      );
    },
  );

  testWidgets(
    'missing backend acknowledgement never reports a successful deletion',
    (tester) async {
      omitRemovalConfirmation = true;
      await mount(tester);
      await openRemoval(tester, 'components-toolkit-remove-jadx');
      await confirm(tester);
      expect(
        find.byKey(const ValueKey('components-toolkit-remove-jadx')),
        findsOneWidget,
      );
      expect(find.textContaining('后台未确认组件已删除'), findsOneWidget);
      expect(find.textContaining('已删除，可随时重新下载'), findsNothing);
    },
  );
}
