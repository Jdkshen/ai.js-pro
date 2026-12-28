import 'dart:convert';
import 'dart:io';
import 'dart:ui' as ui;

import 'package:flutter/material.dart';
import 'package:flutter/rendering.dart';
import 'package:flutter/services.dart';
import 'package:flutter_test/flutter_test.dart';

import '../lib/app_theme.dart';
import '../lib/bridge.dart';
import '../lib/main.dart';

const _responses = {
  'drawerPermissions': {
    'storage': 'granted',
    'overlay': 'granted',
    'notifications': 'granted',
    'listener': 'denied',
    'usage': 'denied',
    'battery': 'granted',
    'install': 'granted',
    'write': 'denied',
    'location': 'partial',
    'microphone': 'denied',
    'phone': 'denied',
    'apps': 'granted',
    'promoted': 'denied',
    'pip': 'granted',
    'secure': 'denied',
  },
  'deviceState': {
    'accessibilityEnabled': true,
    'accessibilityConnected': true,
    'accessibilitySettingsReadable': true,
    'hasSecureSettingsPermission': false,
    'shizukuAuthorized': false,
    'storageGranted': true,
    'overlayGranted': true,
    'floatingWindowShowing': false,
  },
  'shizukuState': {
    'running': false,
    'supported': true,
    'authorized': false,
    'busy': false,
    'phase': 'idle',
  },
  'mcpState': {'running': true, 'port': 8765},
  'computerPluginState': {'debugServerListening': true},
};

Future<void> _loadFont(String family, String variable) async {
  final path = Platform.environment[variable];
  if (path == null || path.isEmpty) {
    throw StateError('Set $variable to the $family font file.');
  }
  final bytes = await File(path).readAsBytes();
  final loader = FontLoader(family);
  loader.addFont(Future.value(ByteData.sublistView(bytes)));
  await loader.load();
}

void main() {
  TestWidgetsFlutterBinding.ensureInitialized();
  final output = Platform.environment['AIJS_DRAWER_PREVIEW_DIR'];
  if (output == null || output.isEmpty) {
    test(
      'Drawer previews',
      () {},
      skip: 'Set AIJS_DRAWER_PREVIEW_DIR to render PNGs.',
    );
    return;
  }

  setUpAll(() async {
    await _loadFont('sans-serif', 'AIJS_DRAWER_FONT');
    await _loadFont('MaterialIcons', 'AIJS_DRAWER_ICONS');
    await Directory(output).create(recursive: true);
  });

  for (final dark in [false, true]) {
    final mode = dark ? 'dark' : 'light';
    testWidgets('Drawer permissions preview ($mode)', (tester) async {
      tester.view.devicePixelRatio = 2;
      tester.view.physicalSize = const Size(720, 1680);
      addTearDown(tester.view.resetPhysicalSize);
      addTearDown(tester.view.resetDevicePixelRatio);

      final messenger =
          TestDefaultBinaryMessengerBinding.instance.defaultBinaryMessenger;
      var requested = false;
      messenger.setMockDecodedMessageHandler<String>(LocalBridge.channel, (
        raw,
      ) async {
        final method = (jsonDecode(raw!) as Map)['method'];
        if (method == 'drawerPermissions') requested = true;
        return jsonEncode({'ok': true, 'data': _responses[method] ?? {}});
      });
      addTearDown(
        () => messenger.setMockDecodedMessageHandler<String>(
          LocalBridge.channel,
          null,
        ),
      );
      LocalBridge.listenForNativePackaging();
      addTearDown(() => tester.pumpWidget(const SizedBox()));

      const boundaryKey = ValueKey('drawer-preview');
      final theme = AppTheme.create(dark);
      await tester.pumpWidget(
        MaterialApp(
          theme: theme.copyWith(
            textTheme: theme.textTheme.apply(fontFamily: 'sans-serif'),
            primaryTextTheme: theme.primaryTextTheme.apply(
              fontFamily: 'sans-serif',
            ),
          ),
          home: Scaffold(
            body: Align(
              alignment: Alignment.centerLeft,
              child: RepaintBoundary(
                key: boundaryKey,
                child: ServiceDrawer(
                  active: true,
                  root: '',
                  onTheme: (_) {},
                  openWorkspace: () {},
                  onTab: (_) {},
                  openPage: (_) {},
                ),
              ),
            ),
          ),
        ),
      );

      Future<void> capture(String state) async {
        await tester.pumpAndSettle();
        expect(tester.takeException(), isNull);
        final boundary = tester.renderObject<RenderRepaintBoundary>(
          find.byKey(boundaryKey),
        );
        await tester.runAsync(() async {
          final image = await boundary.toImage(pixelRatio: 2);
          try {
            final png = (await image.toByteData(
              format: ui.ImageByteFormat.png,
            ))!;
            await File('$output/drawer-$mode-$state.png').writeAsBytes(
              png.buffer.asUint8List(png.offsetInBytes, png.lengthInBytes),
              flush: true,
            );
          } finally {
            image.dispose();
          }
        });
        expect(tester.takeException(), isNull);
      }

      await capture('collapsed');
      final group = find.widgetWithText(ListTile, '权限管理');
      await tester.tap(group);
      await tester.pumpAndSettle();
      expect(requested, isTrue);
      await Scrollable.ensureVisible(tester.element(group), alignment: 0);
      final scroll = Scrollable.of(tester.element(group)).position;
      final groupOffset = scroll.pixels;
      await capture('permissions');
      await Scrollable.ensureVisible(
        tester.element(find.text('应用详情')),
        alignment: 1,
      );
      await capture('other');
      // Full expanded list, rendered in one pass without stitching or scaling.
      tester.view.physicalSize = const Size(720, 2256);
      await tester.pumpAndSettle();
      scroll.jumpTo(groupOffset);
      await tester.pumpAndSettle();
      expect(tester.getTopLeft(group).dy, closeTo(0, 0.5));
      expect(tester.getBottomLeft(find.text('应用详情')).dy, lessThan(1128));
      await capture('list');
    });
  }
}
