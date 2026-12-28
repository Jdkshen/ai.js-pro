part of 'main.dart';

class _GuestAppsPage extends StatefulWidget {
  const _GuestAppsPage({required this.target, this.initialPackage});
  final Map<String, String> target;
  final String? initialPackage;

  @override
  State<_GuestAppsPage> createState() => _GuestAppsState();
}

class _GuestAppsState extends State<_GuestAppsPage> {
  List<Map<String, dynamic>> apps = [];
  String? expanded, error;
  String filter = '';
  Map<String, dynamic>? inspection;
  bool busy = false;

  @override
  void initState() {
    super.initState();
    unawaited(_action('list', widget.initialPackage));
  }

  Future<Map<String, dynamic>> _request(String op, [String? pkg]) async {
    final response = await LocalBridge.call('androidGuestVmControl', {
      'action': 'guest_apps',
      ...widget.target,
      'op': op,
      if (pkg != null) 'packageName': pkg,
    });
    if (response is! Map ||
        widget.target.entries.any((e) => response[e.key] != e.value) ||
        (pkg != null && response['packageName'] != pkg)) {
      throw StateError('应用或会话已变化，请返回虚拟机重新进入');
    }
    return Map<String, dynamic>.from(response);
  }

  Future<void> _action(String op, [String? pkg]) async {
    if (busy) return;
    setState(() {
      busy = true;
      error = null;
      if (op == 'inspect' || op == 'list') {
        expanded = pkg;
        inspection = null;
      }
    });
    try {
      if (op == 'list') {
        final response = await _request(op);
        if (!mounted) return;
        apps = (response['apps'] as List)
            .map((e) => Map<String, dynamic>.from(e as Map))
            .toList();
        if (pkg != null) {
          final index = apps.indexWhere((app) => app['packageName'] == pkg);
          if (index < 0) throw StateError('应用列表未找到该包，请刷新');
          apps.insert(0, apps.removeAt(index));
          inspection = await _request('inspect', pkg);
        }
      } else if (op == 'inspect') {
        inspection = await _request(op, pkg);
      } else {
        final result = await _request(op, pkg);
        if (!mounted) return;
        if (result['opened'] != true) throw StateError('客体没有确认打开页面');
        Navigator.of(context).pop(result['page'] as String);
      }
    } catch (e) {
      if (mounted) error = BridgeCall.readable(e);
    } finally {
      if (mounted) setState(() => busy = false);
    }
  }

  Widget _detail(String pkg, ColorScheme colors) {
    final item = inspection;
    final runtime = (item?['runtime'] as List?) ?? const [];
    final requested = (item?['requested'] as List?) ?? const [];
    return Padding(
      padding: const EdgeInsets.fromLTRB(16, 0, 16, 12),
      child: Column(
        crossAxisAlignment: CrossAxisAlignment.start,
        children: [
          if (item != null) ...[
            Text(
              item['runtimeReported'] != true
                  ? '系统未提供运行时授权明细'
                  : runtime.isEmpty
                  ? '没有已记录的运行时权限'
                  : '已允许 ${item['grantedCount']} / ${runtime.length} 项运行时权限',
            ),
            for (final permission in runtime)
              Padding(
                padding: const EdgeInsets.only(top: 6),
                child: Row(
                  children: [
                    Expanded(
                      child: Text(
                        (permission['name'] as String).replaceFirst(
                          'android.permission.',
                          '',
                        ),
                      ),
                    ),
                    Text(
                      permission['granted'] == true ? '已允许' : '未允许',
                      style: TextStyle(
                        color: permission['granted'] == true
                            ? colors.primary
                            : colors.onSurfaceVariant,
                      ),
                    ),
                  ],
                ),
              ),
            if (requested.isNotEmpty)
              ExpansionTile(
                title: Text('声明的权限（${requested.length}）'),
                tilePadding: EdgeInsets.zero,
                children: [
                  Align(
                    alignment: Alignment.centerLeft,
                    child: SelectableText(requested.join('\n')),
                  ),
                ],
              ),
          ],
          const SizedBox(height: 8),
          Wrap(
            spacing: 8,
            children: [
              FilledButton.tonal(
                onPressed: busy ? null : () => _action('permissions', pkg),
                child: const Text('管理权限'),
              ),
              TextButton(
                onPressed: busy ? null : () => _action('open', pkg),
                child: const Text('打开应用'),
              ),
              TextButton(
                onPressed: busy ? null : () => _action('details', pkg),
                child: const Text('应用详情'),
              ),
            ],
          ),
        ],
      ),
    );
  }

  @override
  Widget build(BuildContext context) {
    final colors = Theme.of(context).colorScheme;
    final rows = apps
        .where(
          (a) => a['packageName'].toString().toLowerCase().contains(filter),
        )
        .toList();
    return Scaffold(
      appBar: AppBar(
        title: const Text('应用权限'),
        actions: [
          IconButton(
            tooltip: '刷新应用',
            onPressed: busy ? null : () => _action('list', expanded),
            icon: const Icon(Icons.refresh),
          ),
        ],
      ),
      body: SafeArea(
        child: CustomScrollView(
          keyboardDismissBehavior: ScrollViewKeyboardDismissBehavior.onDrag,
          slivers: [
            SliverList.list(
              children: [
                Padding(
                  padding: const EdgeInsets.fromLTRB(16, 8, 16, 12),
                  child: Text(
                    '当前虚拟机内安装的应用。点开包名查看明细，在客体系统中确认授权。相机、蓝牙等还需要对应硬件支持。',
                    style: TextStyle(color: colors.onSurfaceVariant),
                  ),
                ),
                if (apps.length > 6 || filter.isNotEmpty)
                  Padding(
                    padding: const EdgeInsets.fromLTRB(16, 0, 16, 12),
                    child: TextField(
                      onChanged: (v) =>
                          setState(() => filter = v.trim().toLowerCase()),
                      decoration: const InputDecoration(
                        hintText: '搜索包名',
                        prefixIcon: Icon(Icons.search),
                      ),
                    ),
                  ),
                if (busy) const LinearProgressIndicator(minHeight: 2),
                if (error != null)
                  Padding(
                    padding: const EdgeInsets.all(12),
                    child: Text(error!, style: TextStyle(color: colors.error)),
                  ),
              ],
            ),
            if (!busy && rows.isEmpty && error == null)
              SliverFillRemaining(
                hasScrollBody: false,
                child: Center(
                  child: Text(filter.isEmpty ? '尚未安装第三方应用' : '未找到匹配的应用'),
                ),
              )
            else
              SliverPadding(
                padding: const EdgeInsets.symmetric(horizontal: 12),
                sliver: SliverList.builder(
                  itemCount: rows.length,
                  itemBuilder: (context, i) {
                    final pkg = rows[i]['packageName'] as String;
                    final open = expanded == pkg;
                    return Card(
                      elevation: 0,
                      clipBehavior: Clip.antiAlias,
                      child: Column(
                        crossAxisAlignment: CrossAxisAlignment.stretch,
                        children: [
                          ListTile(
                            title: Text(pkg),
                            subtitle: Text('版本号 ${rows[i]['versionCode']}'),
                            leading: Icon(
                              Icons.apps_rounded,
                              color: colors.primary,
                            ),
                            trailing: Icon(
                              open ? Icons.expand_less : Icons.expand_more,
                            ),
                            onTap: busy
                                ? null
                                : () {
                                    if (open) {
                                      setState(() {
                                        expanded = null;
                                        inspection = null;
                                      });
                                    } else {
                                      unawaited(_action('inspect', pkg));
                                    }
                                  },
                          ),
                          if (open) _detail(pkg, colors),
                        ],
                      ),
                    );
                  },
                ),
              ),
          ],
        ),
      ),
    );
  }
}
