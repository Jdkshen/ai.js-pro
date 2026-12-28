part of 'main.dart';

/// The slot is a stable UI choice. The Android display ID is short-lived and
/// must always come from a fresh reply for that slot.
class _VdScreen {
  final int display;
  final _VdSize? size;
  const _VdScreen(this.display, this.size);

  static Map<int, _VdScreen> parse(Object? raw) {
    final result = <int, _VdScreen>{};
    if (raw is List) {
      for (final item in raw.whereType<Map>()) {
        final slot = item['slot'];
        final display = item['displayId'];
        if (slot is int &&
            slot >= 1 &&
            slot <= 3 &&
            item['active'] == true &&
            display is int &&
            display > 0) {
          result[slot] = _VdScreen(display, _VdSize.parse(item));
        }
      }
    }
    return result;
  }
}

typedef _VdChoice = ({_VdSize? size, bool game});
typedef _VdPlan = ({Map<int, _VdSize> sizes, Set<int> game});

class _VdSize {
  final int width, height, dpi;
  const _VdSize(this.width, this.height, this.dpi);

  static _VdSize? parse(Object? raw) {
    if (raw is! Map) return null;
    final w = raw['width'], h = raw['height'], dpi = raw['dpi'];
    if (w is! int || h is! int || dpi is! int || w <= 0 || h <= 0 || dpi <= 0) {
      return null;
    }
    return _VdSize(w, h, dpi);
  }

  // Keep the logical size and orientation of the phone while reducing the
  // number of pixels rendered in the guest. Never increase either dimension.
  _VdSize? reduced(int target) {
    final short = width < height ? width : height;
    if (short <= target) return null;
    final factor = target / short;
    final w = (width * factor / 2).round() * 2;
    final h = (height * factor / 2).round() * 2;
    final d = (dpi * factor).round();
    if (w > 8192 || h > 8192 || d < 1 || d > 1600) return null;
    return _VdSize(w, h, d);
  }

  String get dimensions => '$width×$height';
  String get label => '$dimensions · $dpi DPI';

  // Only remember an explicit custom choice for the current app session.
  // Auto sends no dimensions so a rotation or display setting change between
  // viewing the panel and creating the display cannot leave stale metrics.
  static final _custom = <int, _VdSize>{};

  static final _game = <int>{};

  static void setChoice(int slot, _VdSize? size, bool game) {
    if (game) {
      _game.add(slot);
    } else {
      _game.remove(slot);
    }
    if (size == null) {
      _custom.remove(slot);
    } else {
      _custom[slot] = size;
    }
  }

  static Map<String, int> startArgs(int slot) {
    final size = _custom[slot];
    return {
      if (size != null) ...{'w': size.width, 'h': size.height, 'dpi': size.dpi},
      if (_game.contains(slot)) 'refreshRate': 30,
    };
  }

  static String describe(int slot, {_VdSize? phone}) {
    final size = _custom[slot];
    if (size != null) return '自定义 · ${size.label}';
    return phone == null ? '自动匹配手机' : '自动 · ${phone.label}';
  }
}

class _VdSlots extends StatelessWidget {
  const _VdSlots({
    required this.current,
    required this.onChanged,
    this.screens = const {},
  });
  final int current;
  final ValueChanged<int> onChanged;
  final Map<int, _VdScreen> screens;

  @override
  Widget build(BuildContext context) {
    final theme = Theme.of(context);
    final colors = theme.colorScheme;
    return Row(
      children: [
        for (int slot = 1; slot <= 3; slot++) ...[
          if (slot > 1) const SizedBox(width: 6),
          Expanded(
            child: Semantics(
              label: '虚拟屏 $slot${screens.containsKey(slot) ? '，运行中' : ''}',
              selected: current == slot,
              button: true,
              onTap: () => onChanged(slot),
              excludeSemantics: true,
              child: Material(
                color: current == slot
                    ? colors.primaryContainer
                    : colors.surfaceContainerHigh,
                borderRadius: BorderRadius.circular(14),
                child: InkWell(
                  borderRadius: BorderRadius.circular(14),
                  onTap: () => onChanged(slot),
                  child: SizedBox(
                    height: kMinInteractiveDimension,
                    child: Row(
                      mainAxisAlignment: MainAxisAlignment.center,
                      children: [
                        if (screens.containsKey(slot)) ...[
                          Icon(Icons.circle, size: 7, color: colors.primary),
                          const SizedBox(width: 5),
                        ],
                        Flexible(
                          child: FittedBox(
                            fit: BoxFit.scaleDown,
                            child: Text(
                              '屏 $slot',
                              style: theme.textTheme.labelLarge?.copyWith(
                                color: current == slot
                                    ? colors.onPrimaryContainer
                                    : colors.onSurfaceVariant,
                                fontWeight: current == slot
                                    ? FontWeight.w700
                                    : FontWeight.w500,
                              ),
                            ),
                          ),
                        ),
                      ],
                    ),
                  ),
                ),
              ),
            ),
          ),
        ],
      ],
    );
  }
}

class _VdSizeDialog extends StatefulWidget {
  const _VdSizeDialog({
    required this.slot,
    required this.phone,
    required this.custom,
    required this.game,
    required this.rateSupported,
  });
  final bool game, rateSupported;
  final _VdSize? custom;
  final int slot;
  final _VdSize? phone;

  @override
  State<_VdSizeDialog> createState() => _VdSizeDialogState();
}

class _VdSizeDialogState extends State<_VdSizeDialog> {
  final _form = GlobalKey<FormState>();
  late final _VdSize? _initial = widget.custom ?? widget.phone;
  late bool _auto = widget.custom == null;
  late bool _game = widget.game && widget.rateSupported;
  late final _width = TextEditingController(text: _initial?.width.toString());
  late final _height = TextEditingController(text: _initial?.height.toString());
  late final _dpi = TextEditingController(text: _initial?.dpi.toString());

  @override
  void dispose() {
    _width.dispose();
    _height.dispose();
    _dpi.dispose();
    super.dispose();
  }

  void _save() {
    _VdSize? size;
    if (!_auto) {
      if (!_form.currentState!.validate()) return;
      size = _VdSize(
        int.parse(_width.text),
        int.parse(_height.text),
        int.parse(_dpi.text),
      );
    }
    Navigator.pop(context, (size: size, game: _game));
  }

  Widget _field(String label, TextEditingController controller, int max) {
    return TextFormField(
      controller: controller,
      decoration: InputDecoration(
        labelText: label,
        errorMaxLines: 2,
        border: const OutlineInputBorder(),
      ),
      keyboardType: TextInputType.number,
      textInputAction: controller == _dpi
          ? TextInputAction.done
          : TextInputAction.next,
      inputFormatters: [
        FilteringTextInputFormatter.digitsOnly,
        LengthLimitingTextInputFormatter(6),
      ],
      onFieldSubmitted: controller == _dpi ? (_) => _save() : null,
      validator: (text) {
        final value = int.tryParse(text ?? '') ?? 0;
        if (value < 1 || value > max) return '范围 1–$max';
        if (controller == _height &&
            (int.tryParse(_width.text) ?? 0) * value > 16777216) {
          return '总像素超限，请调小尺寸';
        }
        return null;
      },
    );
  }

  @override
  Widget build(BuildContext context) {
    final lighter = widget.phone?.reduced(720);
    final low = widget.phone?.reduced(540);
    void choose(_VdSize size) => setState(() {
      _auto = false;
      _width.text = size.width.toString();
      _height.text = size.height.toString();
      _dpi.text = size.dpi.toString();
    });
    return AlertDialog(
      scrollable: true,
      title: Text('屏 ${widget.slot} · 分辨率与 DPI'),
      content: Form(
        key: _form,
        child: RadioGroup<bool>(
          groupValue: _auto,
          onChanged: (value) => setState(() => _auto = value!),
          child: Column(
            mainAxisSize: MainAxisSize.min,
            crossAxisAlignment: CrossAxisAlignment.stretch,
            children: [
              RadioListTile<bool>(
                contentPadding: EdgeInsets.zero,
                value: true,
                title: const Text('自动匹配手机'),
                subtitle: Text(widget.phone?.label ?? '启动时读取当前尺寸和 DPI'),
              ),
              const RadioListTile<bool>(
                contentPadding: EdgeInsets.zero,
                value: false,
                title: Text('自定义'),
              ),
              if (!_auto) ...[
                const SizedBox(height: 8),
                _field('宽度 (px)', _width, 8192),
                const SizedBox(height: 12),
                _field('高度 (px)', _height, 8192),
                const SizedBox(height: 12),
                _field('显示密度 (DPI)', _dpi, 1600),
              ],
              if (widget.rateSupported)
                SwitchListTile(
                  key: const ValueKey('vd-game-power'),
                  contentPadding: EdgeInsets.zero,
                  title: const Text('游戏节能'),
                  subtitle: const Text('小窗目标 30 帧。游戏本身的帧率请在游戏内设置。'),
                  value: _game,
                  onChanged: (value) => setState(() => _game = value),
                ),
              if (_game && lighter != null)
                OutlinedButton.icon(
                  icon: const Icon(Icons.aspect_ratio, size: 18),
                  label: Text('降低渲染负载 · ${lighter.dimensions}'),
                  onPressed: () => choose(lighter),
                ),
              if (_game && low != null)
                OutlinedButton.icon(
                  icon: const Icon(Icons.battery_saver_outlined),
                  label: Text('小窗低负载 · ${low.dimensions}'),
                  onPressed: () => choose(low),
                ),
              if (_game && low != null)
                Text(
                  '低分辨率减少渲染像素，放大后清晰度会下降。',
                  style: Theme.of(context).textTheme.bodySmall,
                ),
              const SizedBox(height: 10),
              Text(
                '仅本次使用期间记住设置。要修改，请先停止这块屏。',
                style: Theme.of(context).textTheme.bodySmall,
              ),
            ],
          ),
        ),
      ),
      actions: [
        TextButton(
          onPressed: () => Navigator.pop(context),
          child: const Text('取消'),
        ),
        FilledButton(onPressed: _save, child: const Text('确定')),
      ],
    );
  }
}

class _VdTripleDialog extends StatefulWidget {
  const _VdTripleDialog({
    required this.screens,
    required this.phone,
    required this.path,
    required this.choices,
    required this.rateSupported,
  });
  final bool rateSupported;
  final Map<int, _VdScreen> screens;
  final _VdSize? phone;
  final String path;
  final Map<int, _VdSize> choices;

  @override
  State<_VdTripleDialog> createState() => _VdTripleDialogState();
}

class _VdTripleDialogState extends State<_VdTripleDialog> {
  late final _choices = Map<int, _VdSize>.of(widget.choices);
  final _game = Set<int>.of(_VdSize._game);

  Future<void> _edit(int slot) async {
    final choice = await showDialog<_VdChoice>(
      context: context,
      builder: (_) => _VdSizeDialog(
        slot: slot,
        phone: widget.phone,
        custom: _choices[slot],
        game: _game.contains(slot),
        rateSupported: widget.rateSupported,
      ),
    );
    if (!mounted || choice == null) return;
    setState(() {
      if (choice.game) {
        _game.add(slot);
      } else {
        _game.remove(slot);
      }
      if (choice.size == null) {
        _choices.remove(slot);
      } else {
        _choices[slot] = choice.size!;
      }
    });
  }

  void _preset() {
    setState(() {
      if (!widget.screens.containsKey(1)) _choices.remove(1);
      if (!widget.screens.containsKey(2))
        _choices[2] = const _VdSize(720, 1600, 320);
      if (!widget.screens.containsKey(3))
        _choices[3] = const _VdSize(900, 1700, 360);
    });
  }

  Widget _row(int slot) {
    final screen = widget.screens[slot];
    final size = screen?.size ?? _choices[slot] ?? widget.phone;
    final mode = screen != null
        ? '已开 · ID ${screen.display}'
        : _choices[slot] != null
        ? '自定义'
        : '自动匹配手机';
    return ListTile(
      contentPadding: EdgeInsets.zero,
      dense: true,
      title: Text('屏 $slot · $mode'),
      subtitle: Text([
        size?.label ?? '启动时读取',
        if (screen == null && _game.contains(slot)) '小窗 30 帧',
      ].join(' · ')),
      trailing: Icon(
        screen == null ? Icons.tune_rounded : Icons.lock_outline_rounded,
        size: 20,
      ),
      onTap: screen == null ? () => _edit(slot) : null,
    );
  }

  @override
  Widget build(BuildContext context) {
    return AlertDialog(
      scrollable: true,
      title: const Text('三屏同跑'),
      content: Column(
        mainAxisSize: MainAxisSize.min,
        crossAxisAlignment: CrossAxisAlignment.stretch,
        children: [
          Text(
            widget.path,
            maxLines: 3,
            overflow: TextOverflow.ellipsis,
            style: Theme.of(context).textTheme.bodySmall,
          ),
          for (int i = 1; i <= 3; i++) _row(i),
          if (widget.screens.length < 3)
            TextButton.icon(
              onPressed: _preset,
              icon: const Icon(Icons.aspect_ratio_rounded),
              label: const Text('套用三档对比尺寸'),
            ),
          const Text('已开的屏幕保留尺寸，已有脚本的屏幕会跳过。三个窗口共享文件和应用数据，脚本最多执行 3 次。请只运行可信脚本。'),
        ],
      ),
      actions: [
        TextButton(
          onPressed: () => Navigator.pop(context),
          child: const Text('取消'),
        ),
        FilledButton(
          onPressed: () => Navigator.pop(context, (sizes: _choices, game: _game)),
          child: const Text('开始运行'),
        ),
      ],
    );
  }
}

/// A top-level success cannot replace an acknowledgement from each screen.
String? _tripleIssue(Object? reply, List<int> expected, bool run) {
  if (reply is! Map) return '未收到有效回执，请刷新后查看各屏状态。';
  final rows = reply['screens'];
  final reason = reply['error']?.toString().trim();
  if (rows is! List || rows.isEmpty) {
    return reason != null && reason.isNotEmpty ? reason : '未收到各屏回执，请刷新后确认。';
  }
  final notes = <String>[];
  final ids = <int>{};
  var confirmed = 0;
  for (int i = 1; i <= 3; i++) {
    final matches = rows.whereType<Map>().where((item) => item['slot'] == i);
    final row = matches.length == 1 ? matches.first : null;
    final id = row?['displayId'];
    final status = row?['status'];
    final error = row?['error']?.toString();
    final busy = row?['code'] == 'VD_SCRIPT_BUSY' || error == 'VD_SCRIPT_BUSY';
    String note;
    if (busy) {
      note = '已有脚本，已跳过';
    } else if (row?['ok'] != true) {
      note = error?.isNotEmpty == true ? error! : '未确认，请查看日志';
    } else if (id is! int ||
        id <= 0 ||
        !ids.add(id) ||
        (expected[i - 1] > 0 && expected[i - 1] != id)) {
      note = '屏幕已变化，请刷新确认';
    } else if (run &&
        !const {'ATTACHED', 'STARTED', 'COMPLETED'}.contains(status)) {
      note = '未确认脚本启动';
    } else {
      confirmed++;
      note = !run
          ? '小窗已打开'
          : status == 'COMPLETED'
          ? '脚本已完成'
          : '脚本已启动';
    }
    notes.add('屏 $i · $note');
  }
  if (confirmed == 3 && reply['ok'] == true && rows.length == 3) return null;
  if (reason != null && reason.isNotEmpty) notes.add(reason);
  return notes.join('\n');
}
