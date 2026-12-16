import 'dart:math' as math;
import 'dart:ui' as ui;
import 'package:flutter/gestures.dart';
import 'package:flutter/material.dart';
import 'package:flutter/rendering.dart';
import 'app_theme.dart';
import 'glass.dart';

// A route can be laid out behind a fully opaque transition. Its boundary has
// a size then, but no OffsetLayer for toImage() until it is actually painted.
class _TrackBoundary extends RepaintBoundary {
  const _TrackBoundary({required super.key, required super.child});

  @override
  RenderRepaintBoundary createRenderObject(BuildContext context) => _TrackLayer();
}

class _TrackLayer extends RenderRepaintBoundary {
  VoidCallback? afterPaint;
  bool get hasLayer => layer != null;

  @override
  void paint(PaintingContext context, Offset offset) {
    super.paint(context, offset);
    final callback = afterPaint;
    afterPaint = null;
    callback?.call();
  }
}

/// Relative drag, continuous paging, then nearest-page snapping.
/// The lens refracts the track while vector icons stay sharp above it.
class GlassNavigation extends StatefulWidget {
  final PageController controller;
  final List<IconData> icons;
  final List<String> labels;
  final int selected;
  final bool enabled;
  final ValueChanged<int> onSelect;
  const GlassNavigation(
      {Key? key,
      required this.controller,
      required this.icons,
      required this.labels,
      required this.selected,
      required this.enabled,
      required this.onSelect})
      : super(key: key);
  @override
  State<GlassNavigation> createState() => _GlassNavigationState();
}

class _GlassNavigationState extends State<GlassNavigation> {
  static const double height = 48;
  static const double radius = 20;

  Drag? drag;
  double lastX = 0;

  /// The bar's own pixels. The boundary deliberately excludes the lens, so the
  /// lens can never refract an image of itself.
  final GlobalKey materialKey = GlobalKey();
  ui.Image? material;

  (Brightness, Size)? materialSignature;
  int materialRetries = 0;
  bool capturing = false;
  bool captureQueued = false;
  bool captureScheduled = false;
  bool _routeVisible = false;

  @override
  void didChangeDependencies() {
    super.didChangeDependencies();
    // A covered route rebuilds for theme changes without painting its layers.
    // In particular, toImage() would still return the previous theme's pixels.
    _routeVisible = (ModalRoute.isCurrentOf(context) ?? true) &&
        TickerMode.valuesOf(context).enabled;
    if (_routeVisible) _scheduleMaterial();
  }

  @override
  void initState() {
    super.initState();
    // Shader loading is asynchronous: re-check the material once it resolves.
    // On failure the bar simply keeps its original painted look.
    GlassRefraction.ensure().then((_) {
      if (mounted) _scheduleMaterial();
    });
  }

  @override
  void dispose() {
    // ScrollPosition owns and disposes its drag activity with PageView. Calling
    // cancel/goIdle here would notify an already detached Material ancestor.
    // Snapshots are left to the engine's handle finalizer: they can still be
    // referenced by the frame being rasterised, and a disposed image is fatal.
    drag = null;
    super.dispose();
  }

  void _scheduleMaterial() {
    if (!_routeVisible) return;
    if (!mounted || !GlassRefraction.enabled) {
      // Refraction can be switched on before the shader was ever attempted
      // (or after a reset); try once, never retry a failed attempt.
      if (mounted &&
          GlassRefraction.preference &&
          GlassRefraction.state == GlassRefractionState.idle) {
        GlassRefraction.ensure().then((_) {
          if (mounted) _scheduleMaterial();
        });
      }
      return;
    }
    if (captureScheduled) return;
    captureScheduled = true;
    final WidgetsBinding binding = WidgetsBinding.instance;
    binding.addPostFrameCallback((_) {
      captureScheduled = false;
      if (mounted) captureMaterial();
    });
    // A post-frame callback does not request a frame by itself. Without this
    // the material would only be captured the next time something else paints,
    // so an idle bar would keep the fallback look after the shader resolves.
    if (!binding.hasScheduledFrame) binding.scheduleFrame();
  }

  Future<void> captureMaterial() async {
    if (!mounted || !_routeVisible || !GlassRefraction.enabled) return;
    final RenderObject? object =
        materialKey.currentContext?.findRenderObject();
    if (object is! _TrackLayer || !object.attached || !object.hasSize) return;
    if (!object.hasLayer) {
      object.afterPaint = _scheduleMaterial;
      return;
    }
    final signature = (Theme.of(context).brightness, object.size);
    if (signature == materialSignature) return;
    if (capturing) {
      captureQueued = true;
      return;
    }
    capturing = true;
    final ui.Image? image = await GlassRefraction.snapshot(object);
    capturing = false;
    // Never publish pixels captured before a theme change or resize.
    if (!mounted || !_routeVisible || !object.attached || !object.hasSize ||
        signature != (Theme.of(context).brightness, object.size)) {
      image?.dispose();
      captureQueued = false;
      if (mounted) _scheduleMaterial();
      return;
    }
    // 折射素材抓取失败会静默回落，设备上无从判断；留一条诊断。
    if (image == null) {
      debugPrint('GlassRefraction: 素材快照失败，回落原有外观'
          '（${GlassRefraction.state}${GlassRefraction.failure == null ? '' : ' / ${GlassRefraction.failure}'}）');
      // Only publish successful captures.
      if (materialRetries < 8) {
        materialRetries++;
        _scheduleMaterial();
      }
    } else {
      materialRetries = 0;
      setState(() {
        materialSignature = signature;
        material = image;
      });
    }
    if (captureQueued) {
      captureQueued = false;
      _scheduleMaterial();
    }
  }

  void finish() {
    if (drag == null || !widget.controller.hasClients) return;
    final nearest =
        widget.controller.page!.round().clamp(0, widget.labels.length - 1);
    final active = drag;
    drag = null;
    // Nav displacement is amplified by the viewport/cell ratio. Do not amplify
    // release velocity too: the native reference also snaps to the nearest page.
    active!.end(DragEndDetails(velocity: Velocity.zero, primaryVelocity: 0));
    widget.controller.animateToPage(nearest,
        duration: const Duration(milliseconds: 220),
        curve: Curves.easeOutCubic);
  }

  double currentPage() => widget.controller.hasClients &&
          widget.controller.position.hasContentDimensions
      ? widget.controller.page ?? widget.selected.toDouble()
      : widget.selected.toDouble();

  /// Each icon has a full-height hit target and an accessible label.
  Widget tabs() => Row(
      children: List.generate(
          widget.labels.length,
          (i) => Expanded(
              child: Semantics(
                  key: ValueKey('workspace-tab-$i'),
                  label: widget.labels[i],
                  button: true,
                  enabled: widget.enabled,
                  onTap: widget.enabled ? () => widget.onSelect(i) : null,
                  selected: widget.selected == i,
                  child: ExcludeSemantics(
                      child: InkWell(
                          borderRadius: BorderRadius.circular(radius),
                          onTap:
                              widget.enabled ? () => widget.onSelect(i) : null,
                          child: const SizedBox(height: height)))))));

  @override
  Widget build(BuildContext context) => LayoutBuilder(builder: (context, box) {
        final theme = Theme.of(context);
        final bool dark = theme.brightness == Brightness.dark;
        final bool rtl = Directionality.of(context) == TextDirection.rtl;
        final current = materialSignature == (theme.brightness, Size(box.maxWidth, height));
        if (_routeVisible && !current) {
          _scheduleMaterial();
        }
        double page() => currentPage().clamp(0.0, widget.labels.length - 1.0);
        final ui.Image? source = GlassRefraction.enabled && current ? material : null;
        final ui.FragmentProgram? shader =
            GlassRefraction.enabled ? GlassRefraction.program : null;
        return MediaQuery(
            data: MediaQuery.of(context).copyWith(
                gestureSettings: const DeviceGestureSettings(touchSlop: 8)),
            child: GestureDetector(
                key: const ValueKey('workspace-navigation'),
                behavior: HitTestBehavior.opaque,
                dragStartBehavior: DragStartBehavior.down,
                onHorizontalDragStart: !widget.enabled
                    ? null
                    : (details) {
                        if (!widget.controller.hasClients) return;
                        FocusScope.of(context).unfocus();
                        lastX = details.localPosition.dx;
                        drag = widget.controller.position
                            .drag(details, () => drag = null);
                      },
                onHorizontalDragUpdate: !widget.enabled
                    ? null
                    : (details) {
                        final scale = widget.controller.hasClients &&
                                widget.controller.position.hasViewportDimension
                            ? widget.controller.position.viewportDimension /
                                (box.maxWidth / widget.labels.length)
                            : 1.0;
                        final delta =
                            -(details.localPosition.dx - lastX) * scale;
                        lastX = details.localPosition.dx;
                        drag?.update(DragUpdateDetails(
                            sourceTimeStamp: details.sourceTimeStamp,
                            delta: Offset(delta, 0),
                            primaryDelta: delta,
                            globalPosition: details.globalPosition,
                            localPosition: details.localPosition));
                      },
                onHorizontalDragEnd: !widget.enabled ? null : (_) => finish(),
                onHorizontalDragCancel: !widget.enabled ? null : finish,
                child: SizedBox(
                  height: height,
                  // Clip the opaque texture backing as well as the painted lens.
                  child: ClipRRect(
                    borderRadius: BorderRadius.circular(radius),
                    child: Stack(fit: StackFit.expand, children: <Widget>[
                      _TrackBoundary(
                        key: materialKey,
                        child: ColoredBox(
                          color: GlassBackground.colourFor(dark),
                          child: const GlassSurface(
                            radius: radius,
                            padding: EdgeInsets.zero,
                            child: SizedBox.expand(),
                          ),
                        ),
                      ),
                      IgnorePointer(
                        child: AnimatedBuilder(
                          animation: widget.controller,
                          builder: (context, _) => CustomPaint(
                            painter: _GlassNavigationPainter(
                              page: page(),
                              dark: dark,
                              rtl: rtl,
                              enabled: widget.enabled,
                              icons: widget.icons,
                              inactive: theme.colorScheme.onSurfaceVariant,
                              material: source,
                              program: shader,
                            ),
                          ),
                        ),
                      ),
                      Material(type: MaterialType.transparency, child: tabs()),
                    ]),
                  ),
                )));
      });
}

void _paintGlyph(Canvas canvas, Size size, IconData icon, double x,
    Color color) {
  final TextPainter text = TextPainter(
      textDirection: TextDirection.ltr,
      text: TextSpan(
          text: String.fromCharCode(icon.codePoint),
          style: TextStyle(
              fontFamily: icon.fontFamily,
              package: icon.fontPackage,
              fontSize: 22,
              color: color)));
  text.layout();
  text.paint(canvas,
      Offset(x - text.width / 2, (size.height - text.height) / 2));
}

class _GlassNavigationPainter extends CustomPainter {
  final double page;
  final bool dark, rtl, enabled;
  final Color inactive;
  final List<IconData> icons;
  final ui.Image? material;
  final ui.FragmentProgram? program;
  _GlassNavigationPainter(
      {required this.page,
      required this.dark,
      required this.rtl,
      required this.enabled,
      required this.icons,
      required this.inactive,
      this.material,
      this.program});

  @override
  void paint(Canvas canvas, Size size) {
    if (icons.isEmpty || size.width <= 0 || size.height <= 0) return;
    final cell = size.width / icons.length;
    final center = Offset(
        (rtl ? icons.length - .5 - page : page + .5) * cell, size.height / 2);
    final stretch = math.sin((page - page.floor()) * math.pi);
    final width = math.min(cell * (.70 + .20 * stretch), size.width - 8);
    final height = math.min(size.height - 8, 32 + 4 * stretch);
    final lens = RRect.fromRectAndRadius(
        Rect.fromCenter(center: center, width: width, height: height),
        const Radius.circular(16));

    final ui.Image? source = material;
    final ui.FragmentProgram? shader = program;
    bool refracted = false;
    if (source != null && shader != null) {
      // Returns false (and paints nothing) whenever refraction cannot be
      // trusted: unsupported device, stale snapshot, shader mismatch.
      refracted = GlassRefractionLens.paint(
          canvas: canvas,
          lens: lens,
          source: source,
          program: shader,
          paintSize: size,
          stretch: stretch,
          dark: dark);
    }
    if (!refracted) {
      // 三处失败点里最后一处：素材和着色器都在，但装配/几何不变量没过。
      if (source != null && shader != null) {
        debugPrint('GlassRefraction: 镜片装配失败，回落原有外观');
      }
    }
    // Keep the selected glyph legible even if the GPU returns a texture
    // from the previous theme on the first frame after a route transition.
    canvas.drawRRect(
        lens,
        Paint()
          ..color = GlassStyle.panelColor(dark)
              .withValues(alpha: refracted ? .86 : 1.0));
    final active = AppTheme.primaryFor(dark);
    canvas.drawRRect(lens, Paint()..color = active.withValues(alpha: .15));
    canvas.drawRRect(
        lens.deflate(.5),
        Paint()
          ..style = PaintingStyle.stroke
          ..strokeWidth = 1
          ..color = active.withValues(alpha: .42));

    for (var i = 0; i < icons.length; i++) {
      final x = (rtl ? icons.length - .5 - i : i + .5) * cell;
      final color = i == page.round() ? active : inactive;
      _paintGlyph(canvas, size, icons[i], x,
          enabled ? color : color.withValues(alpha: .38));
    }
  }

  @override
  bool shouldRepaint(_GlassNavigationPainter old) =>
      page != old.page ||
      dark != old.dark ||
      rtl != old.rtl ||
      enabled != old.enabled ||
      inactive != old.inactive ||
      icons != old.icons ||
      material != old.material ||
      program != old.program;
}
