part of 'main.dart';

class _GuestRootPanel extends StatefulWidget {
  const _GuestRootPanel({required this.state, required this.onRefresh});
  final Map<String, dynamic> state;
  final Future<void> Function() onRefresh;

  @override
  State<_GuestRootPanel> createState() => _GuestRootPanelState();
}

class _GuestRootPanelState extends State<_GuestRootPanel> {
  bool busy = false;
  String? proof, scale, error;
  bool get enabled => widget.state['guestAdminEnabled'] == true;
  bool get ready =>
      widget.state['state'] == 'RUNNING' &&
      !_guestPaused(widget.state) &&
      widget.state['bootCompleted'] == true &&
      (widget.state['instanceId'] as String?)?.isNotEmpty == true &&
      (widget.state['sessionId'] as String?)?.isNotEmpty == true;

  @override
  void didUpdateWidget(_GuestRootPanel oldWidget) {
    super.didUpdateWidget(oldWidget);
    if (oldWidget.state['sessionId'] != widget.state['sessionId'] ||
        oldWidget.state['instanceId'] != widget.state['instanceId'] ||
        !enabled) {
      proof = scale = null;
    }
  }

  Future<void> change(String op) async {
    if (busy) return;
    final state = widget.state;
    setState(() {
      busy = true;
      error = null;
    });
    try {
      final result = await LocalBridge.call('androidGuestVmControl', {
        'action': 'guest_admin',
        'op': op,
        'instanceId': state['instanceId'],
        'sessionId': state['sessionId'],
      });
      if (result is! Map || result['enabled'] != (op != 'disable')) {
        throw StateError('虚拟机未确认本次操作');
      }
      if (!mounted || widget.state['sessionId'] != state['sessionId']) return;
      proof = result['proof'] as String?;
      scale = result['scale'] as String?;
    } catch (e) {
      if (mounted) error = BridgeCall.readable(e);
    } finally {
      try {
        if (mounted) await widget.onRefresh();
      } catch (e) {
        error ??= BridgeCall.readable(e);
      }
      if (mounted) setState(() => busy = false);
    }
  }

  @override
  Widget build(BuildContext context) {
    if (!widget.state.containsKey('guestAdminEnabled')) {
      return const SizedBox.shrink();
    }
    final theme = Theme.of(context);
    final caption = theme.textTheme.bodySmall?.copyWith(
      color: theme.colorScheme.onSurfaceVariant,
    );
    return Padding(
      padding: const EdgeInsets.only(bottom: 16),
      child: Material(
        color: theme.colorScheme.surfaceContainerLow,
        borderRadius: BorderRadius.circular(19),
        child: Padding(
          padding: const EdgeInsets.fromLTRB(16, 6, 16, 14),
          child: Column(
            crossAxisAlignment: CrossAxisAlignment.stretch,
            children: [
              SwitchListTile.adaptive(
                contentPadding: EdgeInsets.zero,
                title: Text(
                  '客体 Root 管理',
                  style: theme.textTheme.titleMedium?.copyWith(
                    fontWeight: FontWeight.w700,
                  ),
                ),
                subtitle: Text(ready ? '仅本次运行 · 暂停或重启后关闭' : '请先启动虚拟机，等待桌面就绪'),
                value: enabled,
                onChanged: busy || (!ready && !enabled)
                    ? null
                    : (v) => change(v ? 'enable' : 'disable'),
              ),
              if (busy) const LinearProgressIndicator(),
              Text('仅用于内置管理操作。手机无需 Root，客体应用无法通过此开关获取 su。', style: caption),
              if (enabled) ...[
                if (proof != null)
                  Padding(
                    padding: const EdgeInsets.only(top: 8),
                    child: Text(proof!, style: caption),
                  ),
                const Divider(height: 24),
                Text(scale ?? '客体动画倍率'),
                Wrap(
                  spacing: 8,
                  children: [
                    TextButton(
                      onPressed: busy || !ready ? null : () => change('check'),
                      child: const Text('验证权限'),
                    ),
                    FilledButton.tonal(
                      onPressed: busy || !ready ? null : () => change('fast'),
                      child: const Text('动画 0.5×'),
                    ),
                    TextButton(
                      onPressed: busy || !ready
                          ? null
                          : () => change('restore'),
                      child: const Text('恢复原值'),
                    ),
                  ],
                ),
                Text('缩短窗口和过渡动画。关闭管理后保留倍率，可再次开启管理恢复原值。', style: caption),
              ],
              if (error != null)
                Text(error!, style: TextStyle(color: theme.colorScheme.error)),
            ],
          ),
        ),
      ),
    );
  }
}
