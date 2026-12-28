part of 'main.dart';

// A lost reply does not authorize a second build. The latest job can be an
// older APK from the same project, so only adopt an exact request match.
Future<Map> _submitApkBuild(Map<String, dynamic> args) async {
  try {
    return await LocalBridge.call('projectBuild', args) as Map;
  } on BridgeRequestError catch (error) {
    if (!error.unknownOutcome) rethrow;
    final path = args['path'] as String;
    final status = await BridgeCall.run('projectBuildStatus', {'path': path});
    final job = status.data;
    if (error.requestId != null &&
        job['buildRequestId'] == error.requestId &&
        job['projectPath'] == path.replaceFirst(RegExp(r'/+$'), '') &&
        job['id'] is String &&
        const {'running', 'success', 'failed'}.contains(job['status'])) {
      return job;
    }
    throw BridgeRequestError(
      '编译提交未确认，请先核对构建记录，避免重复提交。\n${error.message}',
      errorCode: error.errorCode,
      requestId: error.requestId,
      unknownOutcome: true,
    );
  }
}

// The installation history belongs to an APK and can include older attempts.
// Show its latest record separately from the outcome of this particular call.
Future<({Map? row, String? warning})> _submitApkInstall(Map job) async {
  final id = job['id'];
  try {
    final result = await LocalBridge.call('projectBuildInstall', {'id': id});
    return (row: result is Map ? result : null, warning: null);
  } on BridgeRequestError catch (error) {
    if (!error.unknownOutcome) rethrow;
    final status = await BridgeCall.run('projectBuildStatus', {
      'path': job['projectPath'],
      'id': id,
    });
    final current = status.data;
    final row = current['installation'];
    final matches =
        current['id'] == id &&
        current['projectPath'] == job['projectPath'] &&
        current['sha256'] == job['sha256'] &&
        job['sha256'] is String;
    return (
      row: matches && row is Map ? row : null,
      warning: '本次安装结果未确认，请先核对安装记录和系统状态，避免重复提交。\n${error.message}',
    );
  }
}

String _installStatus(Map row) => switch (row['status']) {
  'waiting_foreground' => '等待回到前台',
  'waiting_permission' => '等待安装来源授权',
  'staging' => '正在准备安装文件',
  'waiting_confirmation' => '等待系统确认',
  'installing' => '正在安装',
  'installed' => '系统已确认安装成功',
  'cancelled' => '已取消安装',
  'failed' => '安装失败',
  'expired' => '安装请求已过期',
  _ => '安装结果待核实',
};

class _InstallStatus extends StatelessWidget {
  const _InstallStatus(this.row, {this.cancel});
  final Map row;
  final VoidCallback? cancel;
  @override
  Widget build(BuildContext context) => Column(
    crossAxisAlignment: CrossAxisAlignment.start,
    children: [
      SelectableText(
        [
          _installStatus(row),
          '安装 ID ' + row['installationId'].toString(),
          if (row['hint']?.toString().isNotEmpty == true) row['hint'],
        ].join('\n'),
      ),
      if (cancel != null && row['pending'] == true)
        TextButton(onPressed: cancel, child: const Text('取消安装')),
    ],
  );
}

class ApkExportsPage extends StatefulWidget {
  const ApkExportsPage({super.key, required this.path, this.html});
  final String path;
  final String? html;

  @override
  State<ApkExportsPage> createState() => _ApkExportsPageState();
}

class _ApkExportsPageState extends State<ApkExportsPage>
    with WidgetsBindingObserver {
  List<Map> items = [];
  String filter = 'current';
  String? failure, progress;
  bool busy = false;

  @override
  void initState() {
    super.initState();
    WidgetsBinding.instance.addObserver(this);
    run(() async {
      await refresh();
      if (mounted && widget.html != null) {
        WidgetsBinding.instance.addPostFrameCallback((_) {
          if (mounted) buildWeb();
        });
      }
    });
  }

  @override
  void dispose() {
    WidgetsBinding.instance.removeObserver(this);
    super.dispose();
  }

  @override
  void didChangeAppLifecycleState(AppLifecycleState state) {
    if (state == AppLifecycleState.resumed && !busy) run(refresh);
  }

  Future<void> run(Future<void> Function() action) async {
    if (busy) return;
    setState(() {
      busy = true;
      failure = null;
    });
    try {
      await action();
    } catch (e) {
      failure = BridgeCall.readable(e);
    } finally {
      if (mounted)
        setState(() {
          busy = false;
          progress = null;
        });
    }
  }

  Future<void> refresh() async {
    final result = await LocalBridge.call('projectBuildList', {
      'path': widget.path,
    }) as List;
    items = result
        .whereType<Map>()
        .where((item) => item['projectPath'] == widget.path)
        .toList();
  }

  Future<void> buildWeb() async {
    final options = await showDialog<Map<String, dynamic>>(
      context: context,
      builder: (_) => _WebBuildDialog(file: widget.html ?? 'index.html'),
    );
    if (options == null || !mounted) return;
    await run(() async {
      var job = await _submitApkBuild({'path': widget.path, ...options});
      final id = job['id'] as String;
      while (mounted && job['status'] == 'running') {
        final events = job['events'];
        setState(
          () => progress = events is List && events.isNotEmpty
              ? events.last.toString()
              : '正在编译网页应用，离开页面后仍会继续。',
        );
        await Future<void>.delayed(const Duration(seconds: 2));
        if (!mounted) return;
        job = await LocalBridge.call('projectBuildStatus', {
          'path': widget.path,
          'id': id,
        }) as Map;
        if (job['id'] != id || job['projectPath'] != widget.path)
          throw StateError('构建任务不匹配');
      }
      if (!mounted) return;
      if (job['status'] != 'success')
        throw StateError(job['error']?.toString() ?? '网页编译未完成');
      filter = 'current';
      await refresh();
      if (mounted) message(context, '网页 APK 已生成');
    });
  }

  Future<void> change(Map item, String action) => run(() async {
    await LocalBridge.call('projectBuildUpdate', {
      'path': widget.path,
      'id': item['id'],
      'action': action,
      'expectedSha256': item['sha256'],
      'expectedStage': item['releaseStage'],
      'expectedArchived': item['archived'],
    });
    await refresh();
  });

  Future<void> open(Map item, bool install) => run(() async {
    final id = item['id'];
    final job = await LocalBridge.call('projectBuildStatus', {
      'path': widget.path,
      'id': id,
    }) as Map;
    if (job['id'] != id ||
        job['projectPath'] != widget.path ||
        job['sha256'] != item['sha256']) {
      throw StateError('构建记录已变化，请重新读取');
    }
    if (!mounted) return;
    if (install) {
      final response = await _submitApkInstall(job);
      if (!mounted) return;
      if (response.warning != null) {
        if (response.row != null) item['installation'] = response.row;
        failure = response.warning;
        return;
      }
      if (response.row != null) message(context, _installStatus(response.row!));
      await refresh();
    } else {
      await LocalBridge.call('projectBuildShare', {'id': id});
    }
  });

  Future<void> cancelInstall(Map item) => run(() async {
    await LocalBridge.call('projectBuildCancelInstall', {
      'path': widget.path,
      'id': item['id'],
      'installationId': item['installation']['installationId'],
    });
    await refresh();
  });

  Widget entry(Map item) {
    final archived = item['archived'] == true;
    final trial = item['releaseStage'] == 'trial';
    final label = archived
        ? '已归档'
        : trial
        ? '试包'
        : item['releaseStage'] == 'final'
        ? '正式包'
        : '未标记';
    final kind = item['projectKind'] == 'web' ? '网页 · ' : '';
    return Card(
      child: ExpansionTile(
        key: ValueKey(item['id']),
        title: Text(
          item['packageName'] as String,
          overflow: TextOverflow.ellipsis,
        ),
        subtitle: Text(
          '$kind$label · v' +
              (item['versionName'] ?? '').toString() +
              ' · ' +
              item['id'].toString(),
        ),
        expandedCrossAxisAlignment: CrossAxisAlignment.start,
        childrenPadding: const EdgeInsets.fromLTRB(16, 0, 16, 12),
        children: [
          SelectableText(
            [
              item['path'],
              '版本号 ' + item['versionCode'].toString(),
              '文件 SHA-256 ' + item['sha256'].toString(),
              if (item['certificateSha256']?.toString().isNotEmpty == true)
                '签名证书 SHA-256 ' + item['certificateSha256'].toString(),
            ].join('\n'),
          ),
          if (item['installation'] is Map)
            _InstallStatus(
              item['installation'] as Map,
              cancel: busy ? null : () => cancelInstall(item),
            ),
          Wrap(
            spacing: 8,
            children: [
              if (archived)
                TextButton(
                  onPressed: busy ? null : () => change(item, 'restore'),
                  child: const Text('恢复试包'),
                )
              else ...[
                TextButton(
                  onPressed: busy || item['installation']?['pending'] == true
                      ? null
                      : () => open(item, true),
                  child: const Text('安装'),
                ),
                TextButton(
                  onPressed: busy ? null : () => open(item, false),
                  child: const Text('分享'),
                ),
                TextButton(
                  onPressed: busy
                      ? null
                      : () => change(item, trial ? 'final' : 'trial'),
                  child: Text(trial ? '标记正式包' : '标记试包'),
                ),
                if (trial)
                  TextButton(
                    onPressed: busy ? null : () => change(item, 'archive'),
                    child: const Text('归档试包'),
                  ),
              ],
            ],
          ),
        ],
      ),
    );
  }

  @override
  Widget build(BuildContext context) {
    final shown = items
        .where(
          (e) => filter == 'archived'
              ? e['archived'] == true
              : e['archived'] != true &&
                    (filter == 'current' || e['releaseStage'] == filter),
        )
        .toList();
    return Scaffold(
      appBar: AppBar(
        title: const Text('构建记录'),
        actions: [
          IconButton(
            tooltip: '刷新',
            onPressed: busy ? null : () => run(refresh),
            icon: const Icon(Icons.refresh),
          ),
        ],
      ),
      body: SafeArea(
        child: Column(
          children: [
            ListTile(
              title: Text(
                widget.path,
                maxLines: 2,
                overflow: TextOverflow.ellipsis,
              ),
              subtitle: const Text('归档只收起试包记录，保留原文件。'),
            ),
            Padding(
              padding: const EdgeInsets.symmetric(horizontal: 16),
              child: Row(
                children: [
                  Expanded(
                    child: DropdownButton<String>(
                      isExpanded: true,
                      value: filter,
                      items: const [
                        DropdownMenuItem(value: 'current', child: Text('未归档')),
                        DropdownMenuItem(value: 'trial', child: Text('试包')),
                        DropdownMenuItem(value: 'final', child: Text('正式包')),
                        DropdownMenuItem(value: 'archived', child: Text('已归档')),
                      ],
                      onChanged: (value) => setState(() => filter = value!),
                    ),
                  ),
                  const SizedBox(width: 12),
                  FilledButton.icon(
                    onPressed: busy ? null : buildWeb,
                    icon: const Icon(Icons.language),
                    label: const Text('网页打包'),
                  ),
                ],
              ),
            ),
            if (busy) const LinearProgressIndicator(),
            Expanded(
              child: ListView(
                padding: const EdgeInsets.all(12),
                children: [
                  if (progress != null) Text(progress!),
                  if (failure != null)
                    SelectableText(
                      failure!,
                      style: TextStyle(
                        color: Theme.of(context).colorScheme.error,
                      ),
                    ),
                  if (!busy && failure == null && shown.isEmpty)
                    const Padding(
                      padding: EdgeInsets.all(24),
                      child: Center(child: Text('此项目没有匹配的 APK')),
                    ),
                  for (final item in shown) entry(item),
                ],
              ),
            ),
          ],
        ),
      ),
    );
  }
}

class _WebBuildDialog extends StatefulWidget {
  const _WebBuildDialog({required this.file});
  final String file;
  @override
  State<_WebBuildDialog> createState() => _WebBuildDialogState();
}

class _WebBuildDialogState extends State<_WebBuildDialog> {
  final form = GlobalKey<FormState>();
  bool online = false, release = false;
  String packageName = '', label = '', url = '';
  int version = 1;
  late String file = widget.file;

  @override
  Widget build(BuildContext context) => AlertDialog(
    title: const Text('网页打包'),
    scrollable: true,
    content: Form(
      key: form,
      child: Column(
        mainAxisSize: MainAxisSize.min,
        children: [
          const Text('使用本机 Android Java 工具链、签名和系统 WebView。'),
          SwitchListTile(
            contentPadding: EdgeInsets.zero,
            title: const Text('使用 HTTPS 地址'),
            value: online,
            onChanged: (value) => setState(() => online = value),
          ),
          if (online)
            TextFormField(
              key: const ValueKey('web-url'),
              initialValue: url,
              decoration: const InputDecoration(
                labelText: 'HTTPS 地址',
                helperText: '只允许同源导航，不要填写密钥。',
                helperMaxLines: 2,
              ),
              keyboardType: TextInputType.url,
              onChanged: (s) => url = s.trim(),
              validator: (s) {
                final uri = Uri.tryParse(url);
                return uri == null ||
                        uri.scheme != 'https' ||
                        uri.host.isEmpty ||
                        uri.userInfo.isNotEmpty
                    ? '请输入有效的 HTTPS 地址'
                    : null;
              },
            )
          else
            TextFormField(
              key: const ValueKey('web-file'),
              initialValue: file,
              decoration: const InputDecoration(
                labelText: '当前目录中的 HTML',
                helperText: '单文件 UTF-8，最多 4 MiB。请内嵌样式、脚本和图片。',
                helperMaxLines: 3,
              ),
              onChanged: (s) => file = s.trim(),
              validator: (_) =>
                  RegExp(
                    r'^[^/\\]+\.html?$',
                    caseSensitive: false,
                  ).hasMatch(file)
                  ? null
                  : '请填写 HTML 文件名',
            ),
          TextFormField(
            key: const ValueKey('web-label'),
            decoration: const InputDecoration(labelText: '应用名称'),
            onChanged: (s) => label = s.trim(),
            validator: (_) => label.isEmpty ? '请填写应用名称' : null,
          ),
          TextFormField(
            key: const ValueKey('web-package'),
            decoration: const InputDecoration(
              labelText: '包名',
              hintText: 'com.example.dashboard',
            ),
            onChanged: (s) => packageName = s.trim(),
            validator: (_) =>
                RegExp(r'^[a-zA-Z][a-zA-Z0-9_]*(\.[a-zA-Z][a-zA-Z0-9_]*)+$')
                    .hasMatch(packageName)
                ? null
                : '请填写合法的包名',
          ),
          TextFormField(
            initialValue: '1',
            decoration: const InputDecoration(labelText: '版本号'),
            keyboardType: TextInputType.number,
            onChanged: (s) => version = int.tryParse(s) ?? 0,
            validator: (_) =>
                version > 0 && version <= 2100000000 ? null : '请输入有效版本号',
          ),
          SwitchListTile(
            contentPadding: EdgeInsets.zero,
            title: const Text('标记为正式包'),
            value: release,
            onChanged: (v) => setState(() => release = v),
          ),
        ],
      ),
    ),
    actions: [
      TextButton(
        onPressed: () => Navigator.pop(context),
        child: const Text('取消'),
      ),
      FilledButton(
        onPressed: () {
          if (!form.currentState!.validate()) return;
          Navigator.pop(context, <String, dynamic>{
            'releaseStage': release ? 'final' : 'trial',
            'web': {
              'name': label,
              'packageName': packageName,
              'versionCode': version,
              if (online) 'url': url else 'file': file,
            },
          });
        },
        child: const Text('生成 APK'),
      ),
    ],
  );
}
