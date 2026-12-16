import 'dart:async';
import 'dart:ui' as ui;

import 'package:flutter/material.dart';
import 'package:flutter/rendering.dart';
import 'package:flutter_test/flutter_test.dart';

import '../lib/app_theme.dart';
import '../lib/glass.dart';
import '../lib/glass_navigation.dart';

Future<List<Color>> _samplePixels(
  WidgetTester tester,
  Finder finder,
  List<Offset> positions,
) async {
  final boundary = tester.renderObject<RenderRepaintBoundary>(finder);
  return (await tester.runAsync(() async {
    final image = await boundary.toImage();
    try {
      final pixels = (await image.toByteData(
        format: ui.ImageByteFormat.rawRgba,
      ))!;
      return positions.map((position) {
        final offset =
            (position.dy.toInt() * image.width + position.dx.toInt()) * 4;
        return Color.fromARGB(
          pixels.getUint8(offset + 3),
          pixels.getUint8(offset),
          pixels.getUint8(offset + 1),
          pixels.getUint8(offset + 2),
        );
      }).toList();
    } finally {
      image.dispose();
    }
  }))!;
}

void main() {
  TestWidgetsFlutterBinding.ensureInitialized();

  test('modern shader loads and preserves the source quadrants', () async {
    GlassRefraction.reset();
    await GlassRefraction.ensure();
    expect(GlassRefraction.failure, isNull);
    expect(GlassRefraction.state, GlassRefractionState.ready);
    final recorder = ui.PictureRecorder();
    final sourceCanvas = Canvas(recorder);
    for (final entry in <Rect, Color>{
      const Rect.fromLTWH(0, 0, 64, 16): Colors.red,
      const Rect.fromLTWH(64, 0, 64, 16): Colors.green,
      const Rect.fromLTWH(0, 16, 64, 16): Colors.blue,
      const Rect.fromLTWH(64, 16, 64, 16): Colors.yellow,
    }.entries) {
      sourceCanvas.drawRect(entry.key, Paint()..color = entry.value);
    }
    final sourcePicture = recorder.endRecording();
    final source = await sourcePicture.toImage(128, 32);
    final outputRecorder = ui.PictureRecorder();
    expect(GlassRefractionLens.paint(
      canvas: Canvas(outputRecorder),
      lens: RRect.fromRectAndRadius(
          const Rect.fromLTWH(16, 0, 96, 32), const Radius.circular(4)),
      source: source,
      program: GlassRefraction.program!,
      paintSize: const Size(128, 32), stretch: 0, dark: true,
    ), isTrue);
    final picture = outputRecorder.endRecording();
    final image = await picture.toImage(128, 32);
    final pixels = (await image.toByteData())!;
    List<int> rgb(int x, int y) => List.generate(
        3, (i) => pixels.getUint8((y * 128 + x) * 4 + i));
    final topLeft = rgb(32, 8), topRight = rgb(96, 8);
    final bottomLeft = rgb(32, 24), bottomRight = rgb(96, 24);
    expect(topLeft[0], greaterThan(topLeft[1] + 80));
    expect(topLeft[0], greaterThan(topLeft[2] + 80));
    expect(topRight[1], greaterThan(topRight[0] + 50));
    expect(bottomLeft[2], greaterThan(bottomLeft[0] + 80));
    expect(bottomRight[0], greaterThan(bottomRight[2] + 80));
    expect(bottomRight[1], greaterThan(bottomRight[2] + 80));
    image.dispose(); source.dispose(); picture.dispose(); sourcePicture.dispose();
    GlassRefraction.reset();
  });

  test('shader failure and disabled preference retain the fallback', () async {
    GlassRefraction.reset();
    GlassRefraction.programLoader = () async => throw StateError('unavailable');
    await GlassRefraction.ensure();
    expect(GlassRefraction.enabled, isFalse);
    expect(GlassRefraction.state, GlassRefractionState.unsupported);
    GlassRefraction.preference = false;
    await GlassRefraction.ensure(force: true);
    expect(GlassRefraction.state, GlassRefractionState.disabled);
    GlassRefraction.reset();
  });

  testWidgets('navigation waits for paint even after it has a layout size',
      (tester) async {
    GlassRefraction.reset();
    addTearDown(GlassRefraction.reset);
    await tester.runAsync(() => GlassRefraction.ensure());
    expect(GlassRefraction.enabled, isTrue);
    final controller = PageController();
    addTearDown(controller.dispose);
    final visible = ValueNotifier(false);
    addTearDown(visible.dispose);
    int reads = 0;
    GlassRefraction.snapshotLoader = () async {
      reads++;
      final recorder = ui.PictureRecorder();
      Canvas(recorder).drawColor(Colors.white, BlendMode.src);
      final picture = recorder.endRecording();
      final image = picture.toImageSync(320, 48);
      picture.dispose();
      return image;
    };
    await tester.pumpWidget(MaterialApp(
      home: Scaffold(body: Center(child: ValueListenableBuilder<bool>(
        valueListenable: visible,
        builder: (_, show, child) => Opacity(opacity: show ? 1 : 0, child: child),
        child: SizedBox(width: 320, child: GlassNavigation(
          controller: controller,
          icons: const [Icons.folder, Icons.settings],
          labels: const ['文件', '设置'],
          selected: 0,
          enabled: true,
          onSelect: (_) {},
        )),
      ))),
    ));
    await tester.pumpAndSettle();
    expect(tester.getSize(find.byType(GlassNavigation)), const Size(320, 48));
    expect(reads, 0);
    visible.value = true;
    await tester.pumpAndSettle();
    expect(reads, 1);
  });

  testWidgets('settings cannot capture the hidden workspace in its old theme',
      (tester) async {
    GlassRefraction.reset();
    addTearDown(GlassRefraction.reset);
    await tester.runAsync(() => GlassRefraction.ensure());
    expect(GlassRefraction.enabled, isTrue);
    final controller = PageController();
    addTearDown(controller.dispose);
    final dark = ValueNotifier(true);
    addTearDown(dark.dispose);
    final nav = GlobalKey<NavigatorState>();
    final captured = <bool>[];
    GlassRefraction.snapshotLoader = () async {
      captured.add(dark.value);
      final recorder = ui.PictureRecorder();
      Canvas(recorder).drawColor(dark.value ? Colors.black : Colors.white, BlendMode.src);
      final picture = recorder.endRecording();
      final image = picture.toImageSync(320, 48);
      picture.dispose();
      return image;
    };
    await tester.pumpWidget(ValueListenableBuilder<bool>(
      valueListenable: dark,
      builder: (_, value, child) => MaterialApp(
        navigatorKey: nav,
        theme: AppTheme.create(value),
        themeAnimationDuration: Duration.zero,
        home: child!,
      ),
      child: Scaffold(body: Center(child: SizedBox(width: 320,
        child: GlassNavigation(
          controller: controller,
          icons: const [Icons.folder, Icons.settings],
          labels: const ['文件', '示例'],
          selected: 0,
          enabled: true,
          onSelect: (_) {},
        ),
      ))),
    ));
    await tester.pumpAndSettle();
    expect(captured, [true]);
    nav.currentState!.push(MaterialPageRoute<void>(
        builder: (_) => const Scaffold(body: Text('设置'))));
    await tester.pumpAndSettle();
    dark.value = false;
    await tester.pumpAndSettle();
    expect(captured, [true], reason: 'hidden navigation has no fresh layer');
    nav.currentState!.pop();
    await tester.pumpAndSettle();
    expect(captured, [true, false], reason: 'first visible frame supplies the light pixels');
  });

  testWidgets('navigation rejects late dark pixels after switching to light',
      (tester) async {
    GlassRefraction.reset();
    addTearDown(GlassRefraction.reset);
    await tester.runAsync(() => GlassRefraction.ensure());
    expect(GlassRefraction.enabled, isTrue);
    final controller = PageController();
    addTearDown(controller.dispose);
    final reads = <Completer<ui.Image?>>[];
    GlassRefraction.snapshotLoader = () {
      final next = Completer<ui.Image?>();
      reads.add(next);
      return next.future;
    };
    const key = ValueKey('navigation-switch');
    Widget bar(bool dark) => MaterialApp(
      theme: AppTheme.create(dark),
      themeAnimationDuration: Duration.zero,
      home: Scaffold(body: Center(child: RepaintBoundary(
        key: key,
        child: SizedBox(width: 320, child: GlassNavigation(
          controller: controller,
          icons: const [Icons.folder, Icons.settings],
          labels: const ['文件', '设置'],
          selected: 0,
          enabled: true,
          onSelect: (_) {},
        )),
      ))),
    );
    await tester.pumpWidget(bar(true));
    await tester.pump();
    expect(reads.length, 1);
    await tester.pumpWidget(bar(false));
    final recorder = ui.PictureRecorder();
    Canvas(recorder).drawColor(Colors.black, BlendMode.src);
    final picture = recorder.endRecording();
    final lateFrame = picture.toImageSync(320, 48);
    picture.dispose();
    reads.first.complete(lateFrame);
    await tester.pump();
    await tester.pump();
    expect(lateFrame.debugDisposed, isTrue);
    expect(reads.length, 2);
    final pixels = await _samplePixels(tester, find.byKey(key),
        const [Offset(55, 24)]);
    expect(pixels.single.computeLuminance(), greaterThan(.55),
        reason: 'the light tab must stay readable while the new capture is pending');
    await tester.pumpWidget(const SizedBox.shrink());
    reads.last.complete(null);
    await tester.pump();
  });

  for (final dark in [true, false]) {
    testWidgets('selected tab has contrast over a wrong-theme texture (dark=$dark)',
        (tester) async {
      GlassRefraction.reset();
      addTearDown(GlassRefraction.reset);
      await tester.runAsync(() => GlassRefraction.ensure());
      expect(GlassRefraction.enabled, isTrue);
      final controller = PageController();
      addTearDown(controller.dispose);
      int reads = 0;
      GlassRefraction.snapshotLoader = () async {
        reads++;
        final recorder = ui.PictureRecorder();
        Canvas(recorder).drawColor(dark ? Colors.white : Colors.black, BlendMode.src);
        final picture = recorder.endRecording();
        final image = picture.toImageSync(320, 48);
        picture.dispose();
        return image;
      };
      const key = ValueKey('navigation-texture');
      await tester.pumpWidget(MaterialApp(
        theme: AppTheme.create(dark),
        home: Scaffold(body: Center(child: RepaintBoundary(
          key: key,
          child: SizedBox(width: 320, child: GlassNavigation(
            controller: controller,
            icons: const [Icons.folder, Icons.settings],
            labels: const ['文件', '设置'],
            selected: 0,
            enabled: true,
            onSelect: (_) {},
          )),
        ))),
      ));
      await tester.pumpAndSettle();
      expect(reads, 1);
      final pixels = await _samplePixels(tester, find.byKey(key),
          const [Offset(55, 24)]);
      final lens = pixels.single.computeLuminance();
      final glyph = AppTheme.primaryFor(dark).computeLuminance();
      final ratio = (glyph + .05) / (lens + .05);
      expect(dark ? ratio : 1 / ratio, greaterThanOrEqualTo(3.0));
    });

    testWidgets(
      'navigation corners reveal the ${dark ? 'dark' : 'light'} gradient',
      (tester) async {
        GlassRefraction.reset();
        GlassRefraction.preference = false;
        addTearDown(GlassRefraction.reset);
        final controller = PageController();
        addTearDown(controller.dispose);
        final showNavigation = ValueNotifier(false);
        addTearDown(showNavigation.dispose);
        const backgroundKey = ValueKey('navigation-corner-background');

        await tester.pumpWidget(
          MaterialApp(
            theme: ThemeData(
              brightness: dark ? Brightness.dark : Brightness.light,
            ),
            home: Scaffold(
              body: Center(
                child: RepaintBoundary(
                  key: backgroundKey,
                  child: SizedBox(
                    width: 320,
                    height: 80,
                    child: DecoratedBox(
                      decoration: BoxDecoration(
                        gradient: LinearGradient(
                          begin: Alignment.topCenter,
                          end: Alignment.bottomCenter,
                          colors: dark
                              ? const [Color(0xff254860), Color(0xff101d34)]
                              : const [Color(0xffc8dbfe), Color(0xffeee1e4)],
                        ),
                      ),
                      child: Center(
                        child: ValueListenableBuilder<bool>(
                          valueListenable: showNavigation,
                          builder: (_, visible, child) =>
                              Opacity(opacity: visible ? 1 : 0, child: child),
                          child: SizedBox(
                            width: 280,
                            child: GlassNavigation(
                              controller: controller,
                              icons: const [
                                Icons.folder,
                                Icons.description,
                                Icons.settings,
                              ],
                              labels: const ['文件', '示例', '设置'],
                              selected: 0,
                              enabled: true,
                              onSelect: (_) {},
                            ),
                          ),
                        ),
                      ),
                    ),
                  ),
                ),
              ),
            ),
          ),
        );
        await tester.pumpAndSettle();

        final background = find.byKey(backgroundKey);
        final navigation = find.byType(GlassNavigation);
        final rect = tester
            .getRect(navigation)
            .shift(-tester.getTopLeft(background));
        final top = rect.top + 1;
        final bottom = rect.bottom - 2;
        final positions = [
          Offset(rect.left + 1, top),
          Offset(rect.right - 2, top),
          Offset(rect.left + 1, bottom),
          Offset(rect.right - 2, bottom),
          rect.center,
        ];
        final underlay = await _samplePixels(tester, background, positions);
        showNavigation.value = true;
        await tester.pumpAndSettle();
        final pixels = await _samplePixels(tester, background, positions);
        expect(pixels.take(4), underlay.take(4));
        expect(
          pixels.last,
          isNot(underlay.last),
          reason: 'The center must still paint the glass surface',
        );

        final texture = find.descendant(
          of: navigation,
          matching: find.bySubtype<RepaintBoundary>(),
        );
        final textureCorner = await _samplePixels(tester, texture, const [
          Offset(1, 1),
        ]);
        expect(
          textureCorner.single,
          GlassBackground.colourFor(dark),
          reason: 'The offscreen refraction texture keeps its opaque backing',
        );
      },
    );
  }
}
