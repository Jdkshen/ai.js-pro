part of 'main.dart';

class AndroidToolchainEntry extends StatelessWidget {
  const AndroidToolchainEntry({super.key});

  @override
  Widget build(BuildContext context) => ListTile(
    key: const ValueKey('android-toolchain-entry'),
    leading: const Icon(Icons.build_circle_outlined),
    title: const Text('编译工具链'),
    subtitle: const Text('Android · C / C++'),
    trailing: const Icon(Icons.chevron_right_rounded),
    onTap: () => Navigator.of(context).push(
      MaterialPageRoute<void>(builder: (_) => const AndroidToolchainPage()),
    ),
  );
}

class AndroidToolchainPage extends StatefulWidget {
  const AndroidToolchainPage({super.key});

  @override
  State<AndroidToolchainPage> createState() => _AndroidToolchainPageState();
}

class _AndroidToolchainPageState extends State<AndroidToolchainPage> {
  static const gradleComponents = {
    'android-jdk': (name: 'JDK', icon: Icons.code_rounded),
    'android-sdk': (name: 'Android SDK', icon: Icons.android_outlined),
    'android-gradle': (name: 'Gradle', icon: Icons.build_outlined),
  };

  Map<String, dynamic>? status;
  String? error;
  bool busy = false;

  @override
  void initState() {
    super.initState();
    readStatus();
  }

  Map<String, dynamic> group(String name) {
    final value = status?[name];
    return value is Map ? Map<String, dynamic>.from(value) : const {};
  }

  Future<void> readStatus([Map<String, String>? configuration]) async {
    if (busy) return;
    setState(() {
      busy = true;
      error = null;
    });
    try {
      final value = configuration == null
          ? await LocalBridge.call('androidToolchainStatus')
          : await LocalBridge.call('androidToolchainConfigure', configuration);
      if (value is! Map || value['java'] is! Map || value['gradle'] is! Map) {
        throw StateError('工具链状态格式异常');
      }
      if (mounted) setState(() => status = Map<String, dynamic>.from(value));
      if (mounted && configuration != null) message(context, '已保存工具链配置');
    } catch (failure) {
      if (mounted) setState(() => error = BridgeCall.readable(failure));
    } finally {
      if (mounted) setState(() => busy = false);
    }
  }

  Future<void> openComponents(Set<String> ids, String title) async {
    await Navigator.of(context).push(
      MaterialPageRoute<void>(
        builder: (_) => ComponentsPage(
          unified: true,
          showPackaging: false,
          focusedToolkitIds: ids,
          focusedToolkitTitle: title,
        ),
      ),
    );
    if (mounted) await readStatus();
  }

  Color _statusColor(Object? ready) {
    final colors = Theme.of(context).colorScheme;
    final dark = colors.brightness == Brightness.dark;
    return switch (ready) {
      true => AppTheme.successFor(dark),
      false => AppTheme.warningFor(dark),
      _ => colors.onSurfaceVariant,
    };
  }

  Widget componentStatus(String id, String name, IconData icon) {
    final component = group('components')[id];
    final info = component is Map ? component : const {};
    final gradle = group('gradle');
    final missing = gradle['missing'];
    final resolved = missing is List
        ? switch (id) {
            'android-jdk' => !missing.contains('jdk'),
            'android-sdk' => !missing.any(
              const {'sdk', 'sdkBuildTools', 'aapt2'}.contains,
            ),
            'android-gradle' => !missing.contains('gradleDistribution'),
            _ => null,
          }
        : gradle['ready'] == true
        ? true
        : null;
    // The resolved toolchain may come from a configured path or a wrapper cache.
    final ready = resolved ?? info['ready'];
    final selectedPath =
        gradle[switch (id) {
          'android-jdk' => 'jdkHome',
          'android-sdk' => 'sdkHome',
          _ => 'gradleHome',
        }];
    final managedHome = info['home'];
    final version =
        managedHome is String &&
            managedHome.isNotEmpty &&
            managedHome == selectedPath
        ? info['version']?.toString().trim() ?? ''
        : '';
    final cached =
        id == 'android-gradle' &&
        gradle['wrapperCachePresent'] == true &&
        (selectedPath == null || selectedPath == '');
    final label = switch (ready) {
      true when cached => '已检测到 Gradle 缓存',
      true => version.isEmpty ? '已检测到' : '已检测到 · $version',
      false => info['installed'] == true ? '已安装 · 未就绪' : '未就绪',
      _ => '待检测',
    };
    return ListTile(
      key: ValueKey('android-toolchain-component-$id'),
      dense: true,
      leading: Icon(icon),
      title: Text(name),
      subtitle: Text(label, style: TextStyle(color: _statusColor(ready))),
      trailing: const Icon(Icons.chevron_right_rounded),
      onTap: () => openComponents({id}, name),
    );
  }

  Future<void> editPaths() async {
    final saved = group('configuration');
    const labels = {
      'jdkHome': 'JDK 目录',
      'sdkHome': 'Android SDK 目录',
      'gradleHome': 'Gradle 发行版目录',
      'gradleUserHome': 'Gradle 缓存目录',
    };
    final values = {
      for (final key in labels.keys) key: saved[key]?.toString() ?? '',
    };
    final updated = await showDialog<Map<String, String>>(
      context: context,
      builder: (dialog) => AlertDialog(
        title: const Text('配置工具链目录'),
        scrollable: true,
        content: Column(
          mainAxisSize: MainAxisSize.min,
          children: [
            const Align(
              alignment: Alignment.centerLeft,
              child: Text('留空时自动查找。请使用能在此手机运行的工具。'),
            ),
            for (final entry in labels.entries)
              Padding(
                padding: const EdgeInsets.only(top: 12),
                child: TextFormField(
                  key: ValueKey('android-toolchain-${entry.key}'),
                  initialValue: values[entry.key],
                  onChanged: (value) => values[entry.key] = value.trim(),
                  decoration: InputDecoration(labelText: entry.value),
                  autocorrect: false,
                  enableSuggestions: false,
                ),
              ),
          ],
        ),
        actions: [
          TextButton(
            onPressed: () => Navigator.of(dialog).pop(),
            child: const Text('取消'),
          ),
          FilledButton(
            onPressed: () => Navigator.of(dialog).pop(values),
            child: const Text('保存'),
          ),
        ],
      ),
    );
    if (mounted && updated != null) await readStatus(updated);
  }

  Future<void> openTerminal() async {
    try {
      await LocalBridge.call('openTerminal', {'backend': 'app'});
    } catch (failure) {
      if (mounted) message(context, BridgeCall.readable(failure));
    }
  }

  Future<void> copyRoot(String path) async {
    try {
      await Clipboard.setData(ClipboardData(text: path));
      if (mounted) message(context, '已复制工具链目录');
    } catch (failure) {
      if (mounted) message(context, BridgeCall.readable(failure));
    }
  }

  String javaStatus() {
    final java = group('java');
    final resources = group('apkResources');
    if (java['ready'] == true) {
      final version = resources['version']?.toString().trim() ?? '';
      return resources['installed'] == true && version.isNotEmpty
          ? '已就绪 · $version'
          : '已就绪';
    }
    if (java.isEmpty) return '状态待检测';
    const toolNames = {
      'android26': 'Android 8.0 或以上',
      'javaCompiler': 'Java 编译器',
      'aapt2': 'AAPT2',
      'androidJar': 'android.jar',
    };
    final missing = java['missing'];
    final names = missing is List
        ? missing
              .whereType<String>()
              .map((key) => toolNames[key] ?? key)
              .join('、')
        : '';
    return names.isEmpty ? '未就绪' : '待配置 · $names';
  }

  Widget sectionTitle(String label) => Padding(
    padding: const EdgeInsets.fromLTRB(12, 18, 12, 7),
    child: Semantics(
      header: true,
      child: Text(
        label,
        style: Theme.of(context).textTheme.titleSmall
            ?.copyWith(color: Theme.of(context).colorScheme.primary),
      ),
    ),
  );

  Widget toolGroup(List<Widget> rows) {
    return Card(
      margin: EdgeInsets.zero,
      clipBehavior: Clip.antiAlias,
      child: Column(
        children: [
          for (var index = 0; index < rows.length; index++) ...[
            if (index > 0) const Divider(height: 1, indent: 16, endIndent: 16),
            rows[index],
          ],
        ],
      ),
    );
  }

  Widget categoryPage(String category, List<Widget> children) => ListView(
    key: PageStorageKey('android-toolchain-$category'),
    padding: const EdgeInsets.fromLTRB(12, 0, 12, 24),
    children: children,
  );

  @override
  Widget build(BuildContext context) {
    final root = status?['root']?.toString() ?? '';
    final settingsError = status?['settingsError']?.toString() ?? '';
    final statusError = error;
    final android = categoryPage('android', [
      if (statusError != null)
        Padding(
          padding: const EdgeInsets.all(8),
          child: DegradedLine(statusError, error: true, maxLines: 4),
        ),
      sectionTitle('Android Java'),
      toolGroup([
        ListTile(
          leading: const Icon(Icons.integration_instructions_outlined),
          title: const Text('APK 资源组件'),
          subtitle: Text(
            javaStatus(),
            style: TextStyle(color: _statusColor(group('java')['ready'])),
          ),
          trailing: const Icon(Icons.chevron_right_rounded),
          onTap: () => openComponents(const {'apk-resources'}, 'APK 资源组件'),
        ),
      ]),
      sectionTitle('Gradle 工程'),
      toolGroup([
        ListTile(
          leading: const Icon(Icons.download_outlined),
          title: const Text('下载与更新工具链'),
          trailing: const Icon(Icons.chevron_right_rounded),
          onTap: () =>
              openComponents(gradleComponents.keys.toSet(), 'Android 工具链组件'),
        ),
        for (final entry in gradleComponents.entries)
          componentStatus(entry.key, entry.value.name, entry.value.icon),
      ]),
    ]);
    final native = categoryPage('native', [
      sectionTitle('编译器与链接器'),
      toolGroup([
        ListTile(
          leading: const Icon(Icons.memory_outlined),
          title: const Text('C / C++ 工具链'),
          subtitle: const Text('Clang · LLD'),
          trailing: const Icon(Icons.chevron_right_rounded),
          onTap: () => openComponents(const {'cpp'}, 'C / C++ 工具链'),
        ),
        ListTile(
          leading: const Icon(Icons.terminal_outlined),
          title: const Text('打开编译终端'),
          trailing: const Icon(Icons.chevron_right_rounded),
          onTap: openTerminal,
        ),
      ]),
    ]);
    final maintenance = categoryPage('maintenance', [
      sectionTitle('运行环境'),
      toolGroup([
        ListTile(
          leading: const Icon(Icons.terminal_outlined),
          title: const Text('打开终端'),
          trailing: const Icon(Icons.chevron_right_rounded),
          onTap: openTerminal,
        ),
        ListTile(
          key: const ValueKey('android-guest-vm-entry'),
          leading: const Icon(Icons.phonelink_setup_outlined),
          title: const Text('Android 虚拟机'),
          trailing: const Icon(Icons.chevron_right_rounded),
          onTap: () => Navigator.of(context).push(
            MaterialPageRoute<void>(builder: (_) => const AndroidGuestVmPage()),
          ),
        ),
        ListTile(
          key: const ValueKey('android-vmos-entry'),
          leading: const Icon(Icons.phonelink_outlined),
          title: const Text('VMOS+'),
          subtitle: const Text('Android 15'),
          trailing: const Icon(Icons.chevron_right_rounded),
          onTap: () => Navigator.of(context).push(
            MaterialPageRoute<void>(
              builder: (_) => const AndroidGuestVmPage.vmos(),
            ),
          ),
        ),
      ]),
      sectionTitle('本机设置'),
      if (settingsError.isNotEmpty || statusError != null)
        Padding(
          padding: const EdgeInsets.all(8),
          child: DegradedLine(
            settingsError.isNotEmpty ? '工具链配置读取失败。重新保存目录可恢复。' : statusError!,
            error: true,
            maxLines: 4,
          ),
        ),
      toolGroup([
        ListTile(
          leading: const Icon(Icons.folder_open_outlined),
          title: const Text('配置工具链目录'),
          subtitle: const Text('留空时自动识别'),
          trailing: const Icon(Icons.chevron_right_rounded),
          onTap: busy || status == null ? null : editPaths,
        ),
        if (root.isNotEmpty)
          ListTile(
            title: const Text('工具链目录'),
            subtitle: SelectableText(root),
            trailing: IconButton(
              tooltip: '复制工具链目录',
              icon: const Icon(Icons.copy_outlined),
              onPressed: () => copyRoot(root),
            ),
          ),
      ]),
    ]);
    return AnnotatedRegion<SystemUiOverlayStyle>(
      value: utilitySystemBars(context),
      child: DefaultTabController(
        length: 3,
        child: Scaffold(
          appBar: AppBar(
            title: const Text('工具链'),
            actions: [
              IconButton(
                tooltip: '刷新工具链状态',
                onPressed: busy ? null : () => readStatus(),
                icon: const Icon(Icons.refresh),
              ),
            ],
            bottom: const TabBar(
              labelPadding: EdgeInsets.symmetric(horizontal: 4),
              tabs: [
                Tab(text: 'Android 编译'),
                Tab(text: 'C / C++'),
                Tab(text: '运行与设置'),
              ],
            ),
          ),
          body: Column(
            children: [
              if (busy) const LinearProgressIndicator(minHeight: 2),
              Expanded(
                child: TabBarView(children: [android, native, maintenance]),
              ),
            ],
          ),
        ),
      ),
    );
  }
}
