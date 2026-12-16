import 'package:flutter/material.dart';

/// The browser decides whether an item is a folder, a project or a file.
/// Name hints only choose the decorative stamp for a confirmed project.
class PlatinumFileIcon extends StatelessWidget {
  const PlatinumFileIcon({
    super.key,
    required this.kind,
    required this.name,
    required this.size,
  });

  final String kind;
  final String name;
  final double size;

  @override
  Widget build(BuildContext context) {
    final dark = Theme.of(context).brightness == Brightness.dark;
    if (kind == 'pending') {
      final tint = Color(dark ? 0xffb4a8ff : 0xff5949c3);
      return ExcludeSemantics(
        child: Container(
          width: size,
          height: size,
          decoration: BoxDecoration(
            borderRadius: BorderRadius.circular(size * .29),
            color: tint.withValues(alpha: dark ? .12 : .07),
            border: Border.all(color: tint.withValues(alpha: .18)),
          ),
          child: Icon(
            Icons.cloud_download_outlined,
            size: size * .60,
            color: tint,
          ),
        ),
      );
    }
    final cover = switch (kind) {
      'project' => _Cover.forProject(name),
      'folder' => _Cover.folder,
      _ => null,
    };
    final extension = kind.toLowerCase();
    final paper = cover == null ? _Paper.forExtension(extension) : null;
    return ExcludeSemantics(
      child: SizedBox.square(
        dimension: size,
        child: CustomPaint(
          painter: _FilePainter(dark, cover, paper),
          child: paper == null ? null : _caption(paper, extension, dark),
        ),
      ),
    );
  }

  Widget _caption(_Paper paper, String extension, bool dark) {
    final label = switch (extension) {
      'markdown' => 'MD',
      'json' => '{ }',
      'jpeg' => 'JPG',
      'auto' => 'REC',
      'image' => 'IMG',
      'html' => 'HTM',
      'java' => 'JV',
      'class' => 'CLS',
      'webp' => 'IMG',
      'webm' => 'VID',
      'flac' => '♫',
      'file' || '' => '',
      _ => _short.hasMatch(extension) ? extension.toUpperCase() : '',
    };
    final color = Color(dark ? paper.bright : paper.letter);
    return Padding(
      padding: EdgeInsets.only(top: size * .36),
      child: Center(
        child: label.isEmpty
            ? Icon(Icons.subject_rounded, color: color, size: size * .32)
            : Text(
                label,
                maxLines: 1,
                textDirection: TextDirection.ltr,
                textScaler: TextScaler.noScaling,
                style: TextStyle(
                  inherit: false,
                  fontFamily: 'sans-serif',
                  color: color,
                  fontWeight: FontWeight.w800,
                  fontSize: size * (label.length > 2 ? .218 : .282),
                  height: 1,
                  letterSpacing: -.18,
                ),
              ),
      ),
    );
  }

  static final _short = RegExp(r'^[a-z0-9]{1,3}$');
}

enum _Paper {
  js(0xff895b14, 0xfff9df9d, 0xffc38d2f, 0xfff3c367),
  document(0xff345c9c, 0xffc5dbff, 0xff6395d6, 0xffa9cfff),
  data(0xff147165, 0xffb7efe4, 0xff379e8a, 0xff83e4d2),
  archive(0xff6c578e, 0xffe6d9fb, 0xff9d86ba, 0xffd7b5ff),
  media(0xff943e68, 0xffffcfe9, 0xffbd6991, 0xffffafd5),
  plain(0xff485774, 0xffd8e1f3, 0xff65789b, 0xffbfd6fa);

  const _Paper(this.letter, this.fold, this.edge, this.bright);
  final int letter, fold, edge, bright;

  static _Paper forExtension(String ext) => switch (ext) {
    'js' || 'mjs' || 'cjs' || 'jsx' || 'auto' => js,
    'md' ||
    'markdown' ||
    'ts' ||
    'tsx' ||
    'xml' ||
    'html' ||
    'css' ||
    'c' ||
    'cc' ||
    'cpp' ||
    'h' ||
    'hpp' ||
    'sh' ||
    'py' ||
    'java' ||
    'kt' ||
    'lua' ||
    'vue' => document,
    'json' ||
    'apk' ||
    'image' ||
    'png' ||
    'gif' ||
    'jpg' ||
    'jpeg' ||
    'webp' ||
    'bmp' ||
    'svg' => data,
    'zip' || 'rar' || '7z' || 'gz' || 'tar' || 'jar' => archive,
    'mp3' ||
    'flac' ||
    'wav' ||
    'ogg' ||
    'aac' ||
    'm4a' ||
    'mp4' ||
    'mkv' ||
    'webm' ||
    'avi' ||
    'mov' => media,
    _ => plain,
  };
}

enum _Cover {
  folder(
    [0xffafb4c1, 0xff8a90a1, 0xffbec3cf],
    [0xfffcfdff, 0xffe8ecf2, 0xffc8cfdd],
    [0xff54586a, 0xff434a59, 0xff373b48],
  ),
  project(
    [0xff8475e7, 0xff5443bb, 0xffc5bdff],
    [0xfffdfdff, 0xffe7e4ff, 0xffc4c7dc],
    [0xff555669, 0xff424355, 0xff333342],
  ),
  sound(
    [0xff8b7be5, 0xff574bad, 0xffc5bdff],
    [0xfffdfdff, 0xffe7e4fc, 0xffc3bdee],
    [0xff575278, 0xff413e5d, 0xff343046],
  ),
  chess(
    [0xffce9865, 0xff915727, 0xfff8cb94],
    [0xfffdfdff, 0xfffbefdf, 0xffe6c29a],
    [0xff775b46, 0xff5d483b, 0xff43362f],
  ),
  code(
    [0xff6596d8, 0xff285b9a, 0xffacd4ff],
    [0xfffdfdff, 0xffe1effe, 0xffb1cdf1],
    [0xff496387, 0xff334a69, 0xff293549],
  ),
  image(
    [0xff5ab7a6, 0xff237168, 0xffa2ecdd],
    [0xfffdfdff, 0xffe0f6ed, 0xff9ed6c5],
    [0xff416c69, 0xff355853, 0xff28423f],
  );

  const _Cover(this.ink, this.light, this.dark);
  final List<int> ink, light, dark;

  static final _chess = RegExp('象棋|棋盘|国际棋|chess|xiangqi|pikafish');
  static final _sound = RegExp('听海|音乐|音频|播放器|播客|music|audio|player|sound');
  static final _code = RegExp('编辑器|编程器|代码|编译|终端|editor|code|terminal');
  static final _image = RegExp('图片|图像|图色|截图|找色|取色|相册|image|photo|camera');

  static _Cover forProject(String name) {
    final key = name.toLowerCase();
    if (_chess.hasMatch(key)) return chess;
    if (_sound.hasMatch(key)) return sound;
    if (_code.hasMatch(key)) return code;
    if (_image.hasMatch(key)) return image;
    return project;
  }
}

// All geometry and gradients use a 56-unit canvas. A scroll never creates
// paths or gradient shaders for each row; the cache has a fixed upper bound.
class _FilePainter extends CustomPainter {
  const _FilePainter(this.dark, this.cover, this.paper);
  final bool dark;
  final _Cover? cover;
  final _Paper? paper;
  static final _back = Path()
    ..moveTo(2.9, 42.8)
    ..lineTo(2.9, 13)
    ..quadraticBezierTo(2.9, 7, 8.8, 7)
    ..lineTo(21, 7)
    ..cubicTo(25.3, 7, 26.8, 12.3, 31.6, 12.3)
    ..lineTo(47.3, 12.3)
    ..quadraticBezierTo(53.1, 12.3, 53.1, 18.1)
    ..lineTo(53.1, 42.9)
    ..quadraticBezierTo(53.1, 49.1, 46.9, 49.1)
    ..lineTo(9.1, 49.1)
    ..quadraticBezierTo(2.9, 49.1, 2.9, 42.8)
    ..close();
  static final _lip = Path()
    ..moveTo(4.5, 14)
    ..quadraticBezierTo(4.5, 8.3, 9.2, 8.3)
    ..lineTo(21, 8.3)
    ..cubicTo(25.1, 8.3, 26.3, 13.4, 31, 13.4)
    ..lineTo(47, 13.4);
  static final _leaves = RRect.fromRectAndRadius(
    const Rect.fromLTWH(6.3, 13.4, 43.6, 23),
    const Radius.circular(2.8),
  );
  static final _face = Path()
    ..moveTo(2.4, 23.4)
    ..quadraticBezierTo(2.2, 19.3, 6.7, 19.3)
    ..lineTo(26.5, 19.3)
    ..cubicTo(31.15, 19.3, 32.05, 15.4, 36.9, 15.4)
    ..lineTo(48.8, 15.4)
    ..cubicTo(52.5, 15.4, 53.9, 17.7, 53.6, 20.8)
    ..lineTo(52.3, 42.9)
    ..quadraticBezierTo(52, 49.4, 46, 49.4)
    ..lineTo(10, 49.4)
    ..cubicTo(6, 49.4, 3.9, 47.6, 3.65, 42.9)
    ..close();
  static final _rim = Path()
    ..moveTo(4.1, 24.2)
    ..quadraticBezierTo(4, 20.6, 7.5, 20.6)
    ..lineTo(26.7, 20.6)
    ..cubicTo(31.2, 20.6, 32.2, 16.7, 36.8, 16.7)
    ..lineTo(48.4, 16.7)
    ..quadraticBezierTo(52.1, 16.7, 52.1, 20.2);
  static final _base = Path()
    ..moveTo(6, 44.4)
    ..quadraticBezierTo(6.4, 47.8, 10.2, 47.8)
    ..lineTo(46, 47.8)
    ..quadraticBezierTo(50.1, 47.8, 50.45, 44.5);
  static final _sheet = Path()
    ..moveTo(10.1, 45.7)
    ..lineTo(10.1, 9.9)
    ..quadraticBezierTo(10.1, 3.9, 16.1, 3.9)
    ..lineTo(34, 3.9)
    ..lineTo(46, 15.9)
    ..lineTo(46, 45.7)
    ..quadraticBezierTo(46, 51.9, 39.8, 51.9)
    ..lineTo(16.1, 51.9)
    ..quadraticBezierTo(10.1, 51.9, 10.1, 45.7)
    ..close();
  static final _corner = Path()
    ..moveTo(33.5, 4.5)
    ..lineTo(33.5, 12.6)
    ..quadraticBezierTo(33.5, 16.6, 37.5, 16.6)
    ..lineTo(45.7, 16.6);

  static final _sound = Path()
    ..moveTo(16.6, 30)
    ..lineTo(16.6, 34)
    ..moveTo(22.3, 25.5)
    ..lineTo(22.3, 38.5)
    ..moveTo(28, 21.8)
    ..lineTo(28, 42.2)
    ..moveTo(33.7, 26.7)
    ..lineTo(33.7, 37.4)
    ..moveTo(39.4, 29.1)
    ..lineTo(39.4, 34.9);
  static final _knight = Path()
    ..moveTo(18.5, 41.1)
    ..lineTo(38, 41.1)
    ..moveTo(20.6, 37.4)
    ..cubicTo(21.5, 33.8, 27.3, 32.5, 28.9, 28.3)
    ..lineTo(24.3, 30.3)
    ..lineTo(20.4, 31.8)
    ..lineTo(17.6, 28.4)
    ..lineTo(23.8, 22.3)
    ..lineTo(23.8, 19.3)
    ..lineTo(28, 21.3)
    ..cubicTo(35.6, 22.9, 37.1, 29.5, 36.1, 37.4)
    ..close()
    ..moveTo(26, 25.75)
    ..lineTo(26.1, 25.75);
  static final _code = Path()
    ..moveTo(21.5, 24.9)
    ..lineTo(14.5, 32)
    ..lineTo(21.5, 39)
    ..moveTo(34.5, 25)
    ..lineTo(41.5, 32)
    ..lineTo(34.5, 39)
    ..moveTo(30.8, 22.8)
    ..lineTo(25.2, 41.1);
  static final _picture = Path()
    ..addRRect(
      RRect.fromRectAndRadius(
        const Rect.fromLTWH(16.4, 22.6, 23.2, 18.8),
        const Radius.circular(3.5),
      ),
    )
    ..moveTo(17, 37)
    ..lineTo(22.5, 31.3)
    ..quadraticBezierTo(24.2, 29.6, 25.9, 31.3)
    ..lineTo(30.9, 36.3)
    ..lineTo(33.2, 33.9)
    ..quadraticBezierTo(34.7, 32.2, 36.2, 33.9)
    ..lineTo(39.2, 37.1);
  static final _diamond = Path()
    ..moveTo(28, 20.9)
    ..lineTo(40.2, 27.1)
    ..lineTo(28, 33.5)
    ..lineTo(15.8, 27.1)
    ..close();
  static final _layers = Path()
    ..moveTo(16.9, 32.8)
    ..lineTo(28, 38.4)
    ..lineTo(39.1, 32.8);
  static final _backs = <(_Cover, bool), Shader>{};
  static final _faces = <(_Cover, bool), Shader>{};
  static final _foils = <bool, Shader>{};
  static final _pages = <bool, Shader>{};

  static Shader _gradient(
    Rect rect,
    List<int> palette, {
    Alignment begin = const Alignment(-.16, -1),
    Alignment end = const Alignment(.16, 1),
  }) => LinearGradient(
    begin: begin,
    end: end,
    colors: palette.map(Color.new).toList(),
  ).createShader(rect);

  @override
  void paint(Canvas canvas, Size size) {
    final fill = Paint();
    final line = Paint()
      ..style = PaintingStyle.stroke
      ..strokeCap = StrokeCap.round
      ..strokeJoin = StrokeJoin.round;
    canvas.save();
    canvas.scale(size.width / 56, size.height / 56);
    final style = cover;
    if (style == null) {
      final p = paper!;
      fill.shader = _pages[dark] ??= _gradient(
        _sheet.getBounds(),
        dark
            ? const [0xff575e72, 0xff3c4353, 0xff282e3d]
            : const [0xffffffff, 0xfffbfbfe, 0xffe5e8f1],
      );
      canvas.drawPath(_sheet, fill);
      line.strokeWidth = 1.15;
      canvas.drawPath(
        _sheet,
        line..color = Color(dark ? 0xff9ba1b6 : 0xff898fa7),
      );
      fill.shader = null;
      canvas.drawPath(_corner, fill..color = Color(p.fold));
      canvas.drawPath(_corner, line..color = Color(p.edge));
      canvas.drawLine(
        const Offset(16.8, 13.8),
        const Offset(26.2, 13.8),
        line
          ..color = Color(dark ? p.bright : p.edge)
          ..strokeWidth = 3.4,
      );
      line
        ..color = Color(dark ? 0xff919cb1 : 0xffb9bed0)
        ..strokeWidth = 1.75;
      canvas.drawLine(const Offset(16.8, 20), const Offset(36.8, 20), line);
      canvas.drawLine(
        const Offset(16.8, 25.25),
        const Offset(30.8, 25.25),
        line,
      );
    } else {
      final key = (style, dark);
      final plain = style == _Cover.folder;
      final palette = style.ink;
      fill.shader = _backs[key] ??= _gradient(
        _back.getBounds(),
        plain
            ? (dark ? const [0xff778193, 0xff545b6e, 0xff9ca4b1] : palette)
            : [...palette, palette[1]],
        begin: Alignment.centerLeft,
        end: Alignment.centerRight,
      );
      canvas.drawPath(_back, fill);
      line
        ..color = Color(
          plain ? (dark ? 0xff4b5061 : 0xffadb3c3) : palette[dark ? 0 : 1],
        )
        ..strokeWidth = 1.05;
      canvas.drawPath(_back, line);
      canvas.drawPath(
        _lip,
        line
          ..color = const Color(0x69ffffff)
          ..strokeWidth = 1.35,
      );
      fill.shader = null;
      canvas.drawRRect(
        _leaves,
        fill..color = Color(dark ? 0xffadb4c6 : 0xfffdfdff),
      );
      canvas.drawLine(
        const Offset(6.3, 15.6),
        const Offset(49.8, 15.6),
        line
          ..color = Color(dark ? 0xff6f7687 : 0xffb3b6d7)
          ..strokeWidth = 1.15,
      );
      final rim = Color(dark ? 0x58ffffff : 0xffffffff);
      canvas.drawLine(
        const Offset(6.3, 16.6),
        const Offset(49.8, 16.6),
        line
          ..color = rim
          ..strokeWidth = 1.2,
      );
      fill.shader = _faces[key] ??= _gradient(
        _face.getBounds(),
        dark ? style.dark : style.light,
      );
      canvas.drawPath(_face, fill);
      line
        ..strokeWidth = 1.3
        ..color = Colors.white;
      line.shader = _foils[dark] ??= _gradient(
        _face.getBounds(),
        dark
            ? const [0xff333850, 0xff9296b0, 0xff575e78, 0xff828aa6, 0xff42485a]
            : const [
                0xffa4a7c2,
                0xffdee0ec,
                0xffbabdd3,
                0xffc7c9db,
                0xff949ab0,
              ],
        begin: Alignment.topLeft,
        end: Alignment.bottomRight,
      );
      canvas.drawPath(_face, line);
      line.shader = null;
      canvas.drawPath(
        _rim,
        line
          ..color = rim
          ..strokeWidth = 1.25,
      );
      canvas.drawPath(
        _base,
        line
          ..color = Color(dark ? 0x22ffffff : 0x83ffffff)
          ..strokeWidth = 1.1,
      );
      if (!plain) {
        canvas.translate(0, 1);
        line.color = Color(palette[dark ? 2 : 1]);
        fill
          ..shader = null
          ..color = line.color;
        switch (style) {
          case _Cover.sound:
            canvas.drawPath(_sound, line..strokeWidth = 3.25);
          case _Cover.chess:
            canvas.drawPath(_knight, line..strokeWidth = 2.65);
          case _Cover.code:
            canvas.drawPath(_code, line..strokeWidth = 3);
          case _Cover.image:
            canvas.drawPath(_picture, line..strokeWidth = 2.5);
            canvas.drawCircle(const Offset(32.6, 28), 2.35, fill);
          case _Cover.project:
            canvas.drawPath(_diamond, fill);
            canvas.drawPath(_layers, line..strokeWidth = 2.8);
          case _Cover.folder:
            break;
        }
      }
    }
    canvas.restore();
  }

  @override
  bool shouldRepaint(_FilePainter oldDelegate) =>
      dark != oldDelegate.dark ||
      cover != oldDelegate.cover ||
      paper != oldDelegate.paper;
}
