part of 'main.dart';

// Both selectors bind a launch to a specific display. Never retry a failed
// launch via the normal runner, which would target the primary display.
Future<Map> _browserDisplayRequest(String op, Map<String, dynamic> args) async {
  final reply = await LocalBridge.call('virtualDisplayControl', {
    'op': op,
    ...args,
  });
  if (reply is! Map) throw '虚拟屏返回格式异常，请刷新状态';
  if (reply['ok'] != true) throw reply['error']?.toString() ?? '虚拟屏操作未完成';
  final backend = _VdBackend(reply);
  if (op == 'status' ? !backend.canStart : !backend.connected)
    throw backend.error;
  return reply;
}

int? _scriptDisplayId(Map state) {
  if (state['active'] == false) return null;
  final id = state['displayId'];
  if (state['active'] != true ||
      id is! int ||
      id <= 0 ||
      state['previewActive'] is! bool) {
    throw '未能确认虚拟屏状态，请刷新';
  }
  return id;
}

Future<int?> _confirmDisplayScript(
  BuildContext context,
  String name, {
  int? slot,
}) {
  int selected = slot ?? 1;
  return showDialog<int>(
    context: context,
    builder: (ctx) => StatefulBuilder(
      builder: (ctx, update) => AlertDialog(
        scrollable: true,
        alignment: Alignment.topCenter,
        title: Text('运行「$name」？'),
        content: Column(
          crossAxisAlignment: CrossAxisAlignment.stretch,
          mainAxisSize: MainAxisSize.min,
          children: [
            if (slot == null) ...[
              _VdSlots(
                current: selected,
                onChanged: (value) => update(() => selected = value),
              ),
              const SizedBox(height: 8),
              Text(
                '未启动时使用${_VdSize.describe(selected)}',
                style: Theme.of(ctx).textTheme.bodySmall,
              ),
            ] else
              Text('虚拟屏 $slot', style: Theme.of(ctx).textTheme.titleSmall),
            const SizedBox(height: 12),
            const Text(
              '界面脚本在虚拟屏显示。普通脚本在后台运行，输出请看运行日志。\n'
              '可从小窗顶部三点菜单或「虚拟屏 → 运行中脚本」停止脚本。\n\n'
              '请只运行可信脚本。插件原生代码和直接执行的系统命令仍可能影响主屏。',
            ),
          ],
        ),
        actions: [
          TextButton(
            onPressed: () => Navigator.pop(ctx),
            child: const Text('取消'),
          ),
          FilledButton(
            onPressed: () => Navigator.pop(ctx, selected),
            child: const Text('在虚拟屏运行'),
          ),
        ],
      ),
    ),
  );
}

Future<void> _runDisplayScript(
  BuildContext context,
  String path,
  int? selectedDisplay, {
  required Future<Map> Function(String, Map<String, dynamic>) request,
}) async {
  final display =
      selectedDisplay ?? _scriptDisplayId(await request('start', const {}));
  if (!context.mounted) return;
  if (display == null) throw '虚拟屏未启动';
  final reply = await request('script', {'displayId': display, 'path': path});
  if (!context.mounted) return;
  if (_scriptDisplayId(reply) != display) throw '虚拟屏已变化，请查看运行日志';
  final status = reply['status'];
  if (status == 'ATTACHED') {
    if (reply['previewActive'] == true) return;
    try {
      final shown = await request('preview', {
        'displayId': display,
        'on': true,
      });
      if (_scriptDisplayId(shown) != display ||
          shown['previewActive'] != true) {
        throw '未确认小窗状态，请刷新';
      }
    } catch (error) {
      throw '脚本已启动，显示小窗失败：${BridgeCall.readable(error)}';
    }
    return;
  }
  if (status != 'STARTED' && status != 'COMPLETED') {
    throw '未确认脚本运行状态，请查看运行日志';
  }
  // A background script has no attached page. Do not open or resize a preview.
  message(context, status == 'STARTED' ? '脚本已启动，输出见运行日志' : '脚本已完成，输出见运行日志');
}
