part of 'main.dart';

// Build logs arrive as snapshots. Keep the list (including text selection)
// intact while the user reads older entries or the rest of the form rebuilds.
class _ProjectBuildLog extends StatefulWidget {
  final List events;
  final String? failure;
  const _ProjectBuildLog({
    required super.key,
    required this.events,
    this.failure,
  });

  @override
  State<_ProjectBuildLog> createState() => _ProjectBuildLogState();
}

class _ProjectBuildLogState extends State<_ProjectBuildLog> {
  final _scroll = ScrollController(keepScrollOffset: false);
  late List<String> _rows = _readRows();
  bool _follow = true;
  bool _expanded = false;

  List<String> _readRows() {
    final rows = widget.events.map((entry) => entry.toString()).toList();
    final failure = widget.failure?.trim() ?? '';
    // Older records may have a full event buffer but no final error.
    if (failure.isNotEmpty &&
        (rows.isEmpty ||
            (!rows.last.startsWith('构建失败：') && !rows.last.contains(failure)))) {
      rows.add('构建失败：$failure');
    }
    return rows;
  }

  @override
  void didUpdateWidget(_ProjectBuildLog oldWidget) {
    super.didUpdateWidget(oldWidget);
    if (oldWidget.failure == widget.failure &&
        _sameBridgeSnapshot(oldWidget.events, widget.events)) {
      return;
    }
    _rows = _readRows();
    if (_expanded && _follow) _showLatest();
  }

  @override
  void dispose() {
    _scroll.dispose();
    super.dispose();
  }

  void _showLatest([int remaining = 3]) {
    WidgetsBinding.instance.addPostFrameCallback((_) {
      if (!mounted || !_follow || !_scroll.hasClients) return;
      final position = _scroll.position;
      if (position.isScrollingNotifier.value || position.extentAfter < 1) {
        return;
      }
      position.jumpTo(position.maxScrollExtent);
      // Lazy rows containing multi-line compiler output can change the estimate.
      if (remaining > 0) _showLatest(remaining - 1);
    });
  }

  Future<void> _copy() async {
    try {
      await Clipboard.setData(ClipboardData(text: _rows.join('\n')));
      if (mounted) message(context, '已复制当前保留的编译日志');
    } catch (_) {
      if (mounted) message(context, '复制失败，长按日志可选中内容');
    }
  }

  @override
  Widget build(BuildContext context) {
    final theme = Theme.of(context);
    final colors = theme.colorScheme;
    return ExpansionTile(
      tilePadding: EdgeInsets.zero,
      childrenPadding: const EdgeInsets.only(bottom: 8),
      title: Text('编译日志（${_rows.length}）', style: theme.textTheme.titleSmall),
      onExpansionChanged: (expanded) {
        _expanded = expanded;
        _follow = true;
        if (expanded) _showLatest();
      },
      children: [
        if (_rows.isEmpty)
          const Text('当前没有阶段日志')
        else ...[
          Row(
            children: [
              Expanded(child: Text('按时间排序', style: theme.textTheme.bodySmall)),
              IconButton(
                tooltip: '跳到最新日志',
                icon: const Icon(Icons.vertical_align_bottom_rounded, size: 20),
                onPressed: () {
                  _follow = true;
                  _showLatest();
                  WidgetsBinding.instance.scheduleFrame();
                },
              ),
              IconButton(
                tooltip: '复制编译日志',
                icon: const Icon(Icons.copy_rounded, size: 18),
                onPressed: _copy,
              ),
            ],
          ),
          Container(
            constraints: BoxConstraints(
              maxHeight: (MediaQuery.sizeOf(context).height * .36).clamp(
                144.0,
                340.0,
              ),
            ),
            decoration: BoxDecoration(
              color: colors.surfaceContainerLow,
              borderRadius: BorderRadius.circular(12),
              border: Border.all(color: colors.outlineVariant),
            ),
            child: NotificationListener<ScrollNotification>(
              onNotification: (notification) {
                if (notification.depth == 0 &&
                    (notification is ScrollUpdateNotification ||
                        notification is ScrollEndNotification)) {
                  _follow = notification.metrics.extentAfter < 16;
                }
                return false;
              },
              child: Scrollbar(
                controller: _scroll,
                child: SelectionArea(
                  child: ListView.builder(
                    key: const ValueKey('project-log-list'),
                    controller: _scroll,
                    primary: false,
                    shrinkWrap: _rows.length < 8,
                    padding: const EdgeInsets.symmetric(
                      vertical: 8,
                      horizontal: 12,
                    ),
                    itemCount: _rows.length,
                    itemBuilder: (context, index) {
                      final line = _rows[index];
                      final failed =
                          line.startsWith('构建失败') ||
                          line.contains('FAILURE:') ||
                          line.contains('error:');
                      final color = failed
                          ? colors.error
                          : line.startsWith('构建完成')
                          ? AppTheme.successFor(
                              theme.brightness == Brightness.dark,
                            )
                          : colors.onSurface;
                      return Padding(
                        padding: const EdgeInsets.symmetric(vertical: 3),
                        child: Text(
                          line,
                          style: TextStyle(
                            color: color,
                            fontSize: 13,
                            height: 1.5,
                            fontFamily: 'monospace',
                            fontFamilyFallback: monoFontFallback,
                          ),
                        ),
                      );
                    },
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
