part of 'main.dart';

const _npmRegistryKey = 'key_npm_registry';
const _npmOfficialRegistry = 'https://registry.npmjs.org/';
const _npmMirrorRegistry = 'https://registry.npmmirror.com/';

bool _validNpmRegistry(String value) {
  if (value.isEmpty) return true;
  final uri = Uri.tryParse(value.contains('://') ? value : 'https://$value');
  return uri != null &&
      (uri.scheme == 'https' || uri.scheme == 'http') &&
      uri.host.isNotEmpty &&
      !uri.authority.contains('@') &&
      !uri.hasQuery &&
      !uri.hasFragment &&
      !RegExp(r'[\s\\]').hasMatch(value);
}

class GeneralSettingsPage extends StatefulWidget {
  final String root;
  final ValueChanged<bool> onTheme;
  const GeneralSettingsPage(
      {Key? key, required this.root, required this.onTheme})
      : super(key: key);
  @override
  State<GeneralSettingsPage> createState() => _GeneralSettingsPageState();
}

class _GeneralSettingsPageState extends State<GeneralSettingsPage>
    with WidgetsBindingObserver {
  Map<String, dynamic>? preferences;
  String? error, updating;
  String? configuredRoot, previousRoot;
  bool privateWorkspace = false;
  bool loading = false;
  // 「编辑器」分组：原生 Ace 工作区的真实字号（8–40，默认 14）。
  int editorTextSize = 14;
  // 「关于」分组：更新源为空串表示使用内置源。
  String updateSource = '';
  bool reloadQueued = false, foreground = true, routeVisible = true;
  static const numeric = [
    ['consoleMaxLogCount', '控制台日志条数', 256, 1000000, '条'],
    ['logMaxFileSize', '单个日志文件上限', 4, 1000000, 'KB'],
    ['logMaxBackups', '日志备份数量', 0, 100, '个'],
    ['consoleInitialReadFileSize', '打开控制台时读取日志', 4, 1000000, 'KB'],
  ];

  @override
  void initState() {
    super.initState();
    WidgetsBinding.instance.addObserver(this);
    load();
    // 字号与更新源独立读取：任一失败都不影响运行设置的加载 / 错误提示。
    loadEditorTextSize();
    loadUpdateSource();
  }

  @override
  void dispose() {
    WidgetsBinding.instance.removeObserver(this);
    super.dispose();
  }

  @override
  void didChangeAppLifecycleState(AppLifecycleState state) {
    foreground = state == AppLifecycleState.resumed;
    if (foreground) {
      if (ModalRoute.of(context)?.isCurrent == false)
        reloadQueued = true;
      else
        load();
    }
  }

  @override
  void didChangeDependencies() {
    super.didChangeDependencies();
    routeVisible = ModalRoute.of(context)?.isCurrent != false;
    // Native settings can return while a Flutter dialog is still covering this
    // route. Flush that requested read after the route becomes visible again.
    if (reloadQueued && foreground && routeVisible) {
      WidgetsBinding.instance.addPostFrameCallback((_) {
        if (mounted) load();
      });
    }
  }

  Map<String, dynamic> checked(dynamic result) {
    if (result is! Map || result['stableMode'] is! bool) {
      throw StateError('运行设置格式异常');
    }
    final values = Map<String, dynamic>.from(result);
    for (final setting in numeric) {
      if (values[setting[0]] is! num) throw StateError('运行设置数值不可读');
    }
    return values;
  }

  Future<void> load() async {
    if (loading || updating != null || !foreground || !routeVisible) {
      reloadQueued = true;
      return;
    }
    do {
      reloadQueued = false;
      setState(() => loading = true);
      try {
        final values = checked(await LocalBridge.call('runtimePreferences'));
        final root = await LocalBridge.call('scriptsRoot');
        // 编辑器按这些键改变绘制，读到就要同步过去。
        EditorPreferences.instance.apply(values);
        // A resume that happened during this read requires a newer snapshot.
        if (mounted && !reloadQueued) {
          setState(() {
            preferences = values;
            if (root is Map && root['path'] is String) {
              configuredRoot = root['path'] as String;
              privateWorkspace = root['privateWorkspace'] == true;
              previousRoot = root['previousRoot'] as String?;
            }
            error = null;
          });
        }
      } catch (e) {
        if (mounted && !reloadQueued) setState(() => error = BridgeCall.readable(e));
      } finally {
        if (mounted) setState(() => loading = false);
      }
    } while (mounted &&
        reloadQueued &&
        foreground &&
        routeVisible &&
        updating == null);
  }

  Future<void> update(String key, dynamic value) async {
    if (loading || updating != null || preferences == null) return;
    setState(() => updating = key);
    try {
      final values = checked(await LocalBridge.call(
          'runtimePreferences', {'key': key, 'value': value}));
      final saved = values[key];
      if (key == _npmRegistryKey) {
        // The native bridge normalizes a valid URL before returning it.
        if (saved is! String ||
            !_validNpmRegistry(saved) ||
            saved.isEmpty != (value == '')) {
          throw StateError('设置保存结果尚未确认');
        }
      } else if (saved != value) {
        throw StateError('设置保存结果尚未确认');
      }
      EditorPreferences.instance.apply(values);
      if (mounted) {
        setState(() {
          preferences = values;
          error = null;
        });
      }
    } catch (e) {
      if (mounted) {
        setState(() => error = key == _npmRegistryKey
            ? 'npm 镜像未保存，请检查地址后重试。'
            : BridgeCall.readable(e));
      }
    } finally {
      if (mounted) {
        setState(() => updating = null);
        if (reloadQueued && foreground) load();
      }
    }
  }

  Future<void> number(List<Object> setting) async {
    final key = setting[0] as String;
    final value = await showDialog<int>(
        context: context,
        builder: (_) => _RuntimeNumberDialog(
            title: setting[1] as String,
            current: (preferences![key] as num).toInt(),
            minimum: setting[2] as int,
            maximum: setting[3] as int,
            unit: setting[4] as String));
    if (mounted && value != null) await update(key, value);
  }

  /// 原生 Ace 工作区当前字号。读不到时保留当前显示（默认 14），不影响其它分组。
  Future<void> loadEditorTextSize() async {
    try {
      final reply = await LocalBridge.call('editorSettings');
      final size = reply is Map ? reply['textSize'] : null;
      if (size is num && size >= 8 && size <= 40 && mounted) {
        setState(() => editorTextSize = size.round());
      }
    } catch (_) {
      // 桥尚未接入或读取失败时沿用默认值。
    }
  }

  Future<void> editEditorTextSize() async {
    if (loading || updating != null) return;
    final value = await showDialog<int>(
        context: context,
        builder: (_) => _RuntimeNumberDialog(
            title: '编辑器字号',
            current: editorTextSize,
            minimum: 8,
            maximum: 40,
            unit: 'sp'));
    if (!mounted || value == null || updating != null) return;
    setState(() => updating = 'editorSettings');
    try {
      final reply =
          await LocalBridge.call('editorSettings', {'textSize': value});
      final size = reply is Map ? reply['textSize'] : null;
      if (size is! num || size < 8 || size > 40) {
        throw StateError('编辑器字号保存结果未确认');
      }
      if (mounted) setState(() => editorTextSize = size.round());
    } catch (e) {
      if (mounted) message(context, '编辑器字号未保存：${BridgeCall.readable(e)}');
    } finally {
      if (mounted) setState(() => updating = null);
    }
  }

  /// 空串只使用默认公网源；自定义源与默认公网源同时检查。
  Future<void> loadUpdateSource() async {
    try {
      final reply = await LocalBridge.call('updateSource');
      final url = reply is Map ? reply['url'] : null;
      if (url is String && mounted) setState(() => updateSource = url);
    } catch (_) {
      // 桥尚未接入或读取失败时按内置源展示。
    }
  }

  Future<void> editUpdateSource() async {
    if (loading || updating != null) return;
    final controller = TextEditingController(text: updateSource);
    final value = await showDialog<String>(
        context: context,
        builder: (dialog) => AlertDialog(
                title: const Text('更新源'),
                content: TextField(
                    controller: controller,
                    autofocus: true,
                    decoration: const InputDecoration(
                        hintText: '自定义更新清单地址（可选）',
                        helperText: '与默认公网源同时检查；留空只用公网源', helperMaxLines: 2)),
                actions: [
                  TextButton(
                      onPressed: () => Navigator.pop(dialog),
                      child: const Text('取消')),
                  TextButton(
                      onPressed: () =>
                          Navigator.pop(dialog, controller.text.trim()),
                      child: const Text('保存'))
                ]));
    // Dispose after the dialog's exit animation has released its TextField.
    await Future<void>.delayed(const Duration(milliseconds: 250));
    controller.dispose();
    if (!mounted || value == null || value == updateSource) return;
    setState(() => updating = 'updateSource');
    try {
      final reply = await LocalBridge.call('updateSource', {'url': value});
      final url = reply is Map ? reply['url'] : null;
      if (url is! String) throw StateError('更新源保存结果未确认');
      if (mounted) setState(() => updateSource = url);
    } catch (e) {
      if (mounted) message(context, '更新源未保存：${BridgeCall.readable(e)}');
    } finally {
      if (mounted) setState(() => updating = null);
    }
  }

  /// 关于：对齐高级版「关于项目与开发者」——独立页面（图标 / 名称 / 版本 / 作者 / 最近提交 / 链接）。
  void openAboutPage() {
    Navigator.of(context).push(
        MaterialPageRoute<void>(builder: (_) => const GlassAboutPage()));
  }

  /// 开源许可：Flutter 自带 LicensePage，读取 main.dart 里注册的 LicenseRegistry。
  void openLicensesPage() {
    Navigator.of(context).push(MaterialPageRoute<void>(
        builder: (_) => const LicensePage(
            applicationName: _appDisplayName,
            applicationLegalese: '$_appDisplayName · 本地脚本运行器')));
  }

  /// 检查更新 / 问题反馈：仍交给原生实现（更新检查/下载/安装链路在 Java 侧）。
  Future<void> aboutAction(String method, String label) async {
    if (loading || updating != null) return;
    try {
      final result = await LocalBridge.call(method);
      if (result == false) throw StateError('原生功能未确认执行');
    } catch (e) {
      if (mounted) message(context, '$label失败：${BridgeCall.readable(e)}');
    }
  }

  Future<void> switchWorkspace() async {
    if (updating != null || loading) return;
    final old = configuredRoot ?? widget.root;
    final restore = privateWorkspace ? previousRoot : null;
    if (privateWorkspace && restore == null) return;
    if (!await _confirmScriptWorkspace(context, restore: restore) || !mounted) return;
    if (updating != null || old != (configuredRoot ?? widget.root)) return;
    setState(() => updating = 'scriptsRoot');
    try {
      final updated = await _selectScriptWorkspace(old, restore: restore != null);
      if (!mounted) return;
      setState(() {
        configuredRoot = updated;
        previousRoot = restore == null ? old : null;
        privateWorkspace = restore == null;
      });
      message(context, restore == null ? '已切换到专属目录，可从「新建 → 导入」添加脚本' : '已恢复原目录');
    } catch (e) {
      if (mounted) message(context, '切换失败：${BridgeCall.readable(e)}');
    } finally {
      if (mounted) {
        setState(() => updating = null);
        if (reloadQueued) unawaited(load());
      }
    }
  }

  Future<void> editScriptRoot() async {
    if (updating != null) return;
    final root = configuredRoot ?? widget.root;
    final value = await _DirectoryPicker.open(context,
        initial: root, root: root, settings: true);
    if (!mounted || value == null || value.isEmpty) return;
    setState(() => updating = 'scriptsRoot');
    try {
      final updated = await _saveScriptRoot(value, root);
      if (mounted) {
        setState(() {
          configuredRoot = updated;
          reloadQueued = true;
        });
        message(context, '脚本目录已保存，返回脚本页即可使用');
      }
    } catch (e) {
      if (mounted) message(context, '脚本目录未修改：${BridgeCall.readable(e)}');
    } finally {
      if (mounted) {
        setState(() => updating = null);
        if (reloadQueued) unawaited(load());
      }
    }
  }

  void open(Widget page) =>
      Navigator.of(context).push(MaterialPageRoute<void>(builder: (_) => page));

  /// 与原版设置页同名的项。键名是保留运行库自己偏好存储里的真实键
  /// （用 `__pref_probe` 从 Pref.get() 导出确认），所以原厂引擎读得到，
  /// 不只是改我们这套界面。
  static const List<List<String>> runFlags = [
    ['key_use_volume_control_running', '音量上键停止所有脚本', '按音量上键停止全部运行中的脚本'],
    ['key_localize_message', '中文报错信息', '脚本报错与提示改用中文'],
    ['key_guard_mode', '保护模式', '在本软件界面无法运行自动操作命令以免误触'],
  ];
  Widget flagTile(List<String> item) {
    final key = item[0];
    return SwitchListTile(
        key: ValueKey('pref-$key'),
        title: Text(item[1]),
        subtitle: Text(item[2]),
        value: preferences?[key] == true,
        onChanged: loading || updating != null || preferences == null
            ? null
            : (value) => update(key, value));
  }

  Future<void> editNpmRegistry() async {
    final saved = preferences?[_npmRegistryKey];
    final value = await showDialog<String>(
      context: context,
      builder: (_) => _NpmRegistryDialog(
        initialValue: saved is String && _validNpmRegistry(saved) ? saved : '',
      ),
    );
    if (value == null || !mounted) return;
    await update(_npmRegistryKey, value);
  }

  Widget npmRegistryTile() {
    final saved = preferences?[_npmRegistryKey];
    final String subtitle;
    if (saved is! String || saved.isEmpty) {
      subtitle = '官方默认 · $_npmOfficialRegistry';
    } else if (_validNpmRegistry(saved)) {
      subtitle = saved;
    } else {
      subtitle = '原镜像地址无效，请重新选择';
    }
    return ListTile(
      key: const ValueKey('pref-key_npm_registry'),
      title: const Text('npm 镜像'),
      subtitle: Text(subtitle),
      trailing: updating == _npmRegistryKey
          ? const SizedBox(
              width: 20,
              height: 20,
              child: CircularProgressIndicator(strokeWidth: 2),
            )
          : const Icon(Icons.chevron_right),
      onTap: loading || updating != null ? null : editNpmRegistry,
    );
  }

  static const _settingsDivider =
      Divider(height: 1, indent: 16, endIndent: 16);

  Widget heading(String value) {
    final theme = Theme.of(context);
    return Padding(
      padding: const EdgeInsets.fromLTRB(12, 18, 12, 8),
      child: Semantics(
        header: true,
        child: Text(
          value,
          style: theme.textTheme.titleSmall?.copyWith(
            color: theme.colorScheme.primary,
            fontWeight: FontWeight.w600,
          ),
        ),
      ),
    );
  }

  void selectAppearance(ThemeMode mode) {
    try {
      if (!ThemePreferenceScope.selectMode(context, mode)) {
        widget.onTheme(mode == ThemeMode.dark);
      }
    } catch (error) {
      message(context, BridgeCall.readable(error));
    }
  }

  @override
  Widget build(BuildContext context) => GlassBackground(
      child: Scaffold(
          appBar: AppBar(
              systemOverlayStyle: utilitySystemBars(context),
              foregroundColor: Theme.of(context).colorScheme.onSurface,
              title: const Text('设置'),
              actions: [
                ActionIcon(
                    tooltip: '刷新运行设置',
                    icon: const Icon(Icons.refresh),
                    onPressed: loading || updating != null ? null : load)
              ]),
          body: Column(children: [
            SizedBox(
              height: 2,
              child: loading && preferences == null && error == null
                  ? const LinearProgressIndicator(
                      minHeight: 2, semanticsLabel: '正在读取运行设置')
                  : null,
            ),
            if (error != null)
              Padding(
                  padding: const EdgeInsets.fromLTRB(16, 8, 16, 8),
                  child: Row(children: [
                    Icon(Icons.error_outline,
                        size: 18, color: Theme.of(context).colorScheme.error),
                    const SizedBox(width: 8),
                    Expanded(
                        child: SelectableText(error!,
                            maxLines: 3,
                            style: TextStyle(
                                fontSize: 12,
                                color: Theme.of(context).colorScheme.error))),
                    TextButton(
                        onPressed: loading || updating != null ? null : load,
                        child: const Text('重试')),
                  ])),
            Expanded(
                // 用 SingleChildScrollView 而不是 ListView：ListView 只给可见区域
                // 建元素，设置项变多以后下面的分组在测试与无障碍节点里都不存在，
                // ensureVisible / 节点抓取会直接找不到。
                child: SingleChildScrollView(
                    padding: MediaQuery.sizeOf(context).width < 360
                        ? const EdgeInsets.fromLTRB(12, 0, 12, 24)
                        : const EdgeInsets.fromLTRB(20, 0, 20, 24),
                    child: Column(
                        crossAxisAlignment: CrossAxisAlignment.stretch,
                        children: [
                          heading('工作空间'),
                          GlassSurface(
                              blur: false,
                              padding: const EdgeInsets.all(14),
                              child: Column(
                                  crossAxisAlignment: CrossAxisAlignment.start,
                                  children: [
                                    const Text('脚本目录',
                                        style: TextStyle(fontSize: 17)),
                                    const SizedBox(height: 8),
                                    SelectableText(
                                        configuredRoot ?? widget.root,
                                        style: TextStyle(
                                            color: Theme.of(context).colorScheme.onSurfaceVariant,
                                            fontSize: 14, height: 1.5)),
                                    if (privateWorkspace) ...[
                                      const SizedBox(height: 6),
                                      const Text('应用专属目录 · 卸载或清除数据前请备份'),
                                    ],
                                    Wrap(spacing: 4, children: [
                                      TextButton.icon(
                                          onPressed: updating == null ? editScriptRoot : null,
                                          icon: const Icon(Icons.folder_open),
                                          label: const Text('更改目录')),
                                      if (!privateWorkspace || previousRoot != null)
                                        TextButton.icon(
                                            onPressed: updating == null && !loading ? switchWorkspace : null,
                                            icon: Icon(privateWorkspace ? Icons.restore : Icons.folder_special_outlined),
                                            label: Text(privateWorkspace ? '恢复原目录' : '应用专属目录')),
                                    ]),
                                  ])),
                          heading('外观'),
                          GlassSurface(
                              blur: false,
                              padding: const EdgeInsets.all(12),
                              child: _AppearancePreviews(
                                modes: [
                                  ThemeMode.light,
                                  ThemeMode.dark,
                                  if (ThemePreferenceScope.canSelectMode(
                                      context))
                                    ThemeMode.system,
                                ],
                                selected: ThemePreferenceScope.modeOf(context),
                                onSelected:
                                    ThemePreferenceScope.isSaving(context)
                                        ? null
                                        : selectAppearance,
                              )),
                          if (preferences != null) ...[
                            heading('调试与脚本运行'),
                            GlassSurface(
                                blur: false,
                                padding: EdgeInsets.zero,
                                child: Column(children: [
                                  for (var i = 0; i < runFlags.length; i++) ...[
                                    if (i > 0) _settingsDivider,
                                    flagTile(runFlags[i]),
                                  ],
                                ])),
                            heading('Node.js'),
                            GlassSurface(
                                blur: false,
                                padding: EdgeInsets.zero,
                                child: npmRegistryTile()),
                          ],
                          heading('编辑器'),
                          GlassSurface(
                              blur: false,
                              padding: EdgeInsets.zero,
                              child: ListTile(
                                  key: const ValueKey(
                                      'settings-editor-text-size'),
                                  leading: const Icon(Icons.format_size),
                                  title: const Text('编辑器字号'),
                                  subtitle: Text('$editorTextSize sp'),
                                  trailing: updating == 'editorSettings'
                                      ? const SizedBox(
                                          width: 20,
                                          height: 20,
                                          child: CircularProgressIndicator(
                                              strokeWidth: 2))
                                      : const Icon(Icons.chevron_right),
                                  onTap: loading || updating != null
                                      ? null
                                      : editEditorTextSize)),
                          heading('运行与日志'),
                          SizedBox(
                            height: 2,
                            child: (loading && preferences != null) || updating != null
                                ? const LinearProgressIndicator(
                                    minHeight: 2, semanticsLabel: '正在更新运行设置')
                                : null,
                          ),
                          if (preferences == null)
                            GlassSurface(
                                blur: false,
                                child: Column(children: [
                                  Text(loading ? '正在读取运行设置…' : '运行设置暂不可读'),
                                  if (!loading)
                                    TextButton(
                                        onPressed: load,
                                        child: const Text('重试'))
                                ]))
                          else
                            GlassSurface(
                                blur: false,
                                padding: EdgeInsets.zero,
                                child: Column(children: [
                                  SwitchListTile(
                                      key:
                                          const ValueKey('runtime-stable-mode'),
                                      title: const Text('稳定模式'),
                                      subtitle: const Text('使用原脚本引擎的稳定运行设置'),
                                      value: preferences!['stableMode'] == true,
                                      onChanged: loading || updating != null
                                          ? null
                                          : (value) =>
                                              update('stableMode', value)),
                                  for (final setting in numeric) ...[
                                    _settingsDivider,
                                    ListTile(
                                        key: ValueKey('runtime-${setting[0]}'),
                                        title: Text(setting[1] as String),
                                        subtitle: Text(
                                            '${preferences![setting[0]]} ${setting[4]}'),
                                        trailing: updating == setting[0]
                                            ? const SizedBox(
                                                width: 20,
                                                height: 20,
                                                child:
                                                    CircularProgressIndicator(
                                                        strokeWidth: 2))
                                            : const Icon(Icons.chevron_right),
                                        onTap: loading || updating != null
                                            ? null
                                            : () => number(setting)),
                                  ],
                                ])),
                          const SizedBox(height: 8),
                          GlassSurface(
                              blur: false,
                              padding: EdgeInsets.zero,
                              child: Column(children: [
                                ListTile(
                                    leading:
                                        const Icon(Icons.receipt_long_outlined),
                                    title: const Text('运行日志'),
                                    subtitle: const Text('实时统一流 · 等级过滤/搜索'),
                                    trailing: const Icon(Icons.chevron_right),
                                    // 日志统一走 Flutter「运行日志」页（LiveLogs 统一流）；
                                    // 单实例：已有日志页就回到它，连点不叠加。
                                    onTap: () => pushOnce(context, 'log',
                                        (_) => const LogPage())),
                                _settingsDivider,
                                ListTile(
                                    leading: const Icon(
                                        Icons.restore_from_trash_outlined),
                                    title: const Text('回收站'),
                                    subtitle: const Text('恢复移入回收站的脚本和目录'),
                                    trailing: const Icon(Icons.chevron_right),
                                    onTap: () => open(const TrashPage())),
                              ])),
                          heading('关于'),
                          GlassSurface(
                              blur: false,
                              padding: EdgeInsets.zero,
                              child: Column(children: [
                                ListTile(
                                    key: const ValueKey('about-check-update'),
                                    leading:
                                        const Icon(Icons.system_update_alt),
                                    title: const Text('检查更新'),
                                    trailing: const Icon(Icons.chevron_right),
                                    onTap: () =>
                                        aboutAction('checkUpdate', '检查更新')),
                                _settingsDivider,
                                ListTile(
                                    key: const ValueKey('about-update-source'),
                                    leading: const Icon(Icons.link),
                                    title: const Text('更新源'),
                                    subtitle: Text(updateSource.isEmpty
                                        ? '默认公网源'
                                        : '自定义源 + 默认公网源\n$updateSource',
                                        maxLines: 3, overflow: TextOverflow.ellipsis),
                                    trailing: updating == 'updateSource'
                                        ? const SizedBox(
                                            width: 20,
                                            height: 20,
                                            child: CircularProgressIndicator(
                                                strokeWidth: 2))
                                        : const Icon(Icons.chevron_right),
                                    onTap: loading || updating != null
                                        ? null
                                        : editUpdateSource),
                                _settingsDivider,
                                ListTile(
                                    key: const ValueKey('about-issue-report'),
                                    leading:
                                        const Icon(Icons.feedback_outlined),
                                    title: const Text('问题反馈'),
                                    trailing:
                                        const Icon(Icons.open_in_new, size: 20),
                                    onTap: () => aboutAction(
                                        'openIssueReport', '打开问题反馈')),
                                _settingsDivider,
                                ListTile(
                                    key: const ValueKey('about-app'),
                                    leading: const Icon(Icons.info_outline),
                                    title: const Text('关于'),
                                    trailing: const Icon(Icons.chevron_right),
                                    onTap: openAboutPage),
                                _settingsDivider,
                                ListTile(
                                    key: const ValueKey('about-licenses'),
                                    leading:
                                        const Icon(Icons.description_outlined),
                                    title: const Text('开源许可'),
                                    trailing: const Icon(Icons.chevron_right),
                                    onTap: openLicensesPage),
                              ])),
                        ])))
          ])));
}

class _AppearancePreviews extends StatelessWidget {
  const _AppearancePreviews({
    required this.modes,
    required this.selected,
    required this.onSelected,
  });

  final List<ThemeMode> modes;
  final ThemeMode selected;
  final ValueChanged<ThemeMode>? onSelected;

  @override
  Widget build(BuildContext context) => LayoutBuilder(
    builder: (context, bounds) {
      const gap = 8.0;
      final minimumWidth = MediaQuery.textScalerOf(context).scale(76);
      final columns = ((bounds.maxWidth + gap) / (minimumWidth + gap))
          .floor()
          .clamp(1, modes.length);
      final width = (bounds.maxWidth - gap * (columns - 1)) / columns;
      return Wrap(
        spacing: gap,
        runSpacing: gap,
        children: [
          for (final mode in modes)
            SizedBox(
              width: width,
              child: _AppearancePreview(
                mode: mode,
                selected: mode == selected,
                onTap: mode == selected || onSelected == null
                    ? null
                    : () => onSelected!(mode),
              ),
            ),
        ],
      );
    },
  );
}

class _AppearancePreview extends StatelessWidget {
  const _AppearancePreview({
    required this.mode,
    required this.selected,
    required this.onTap,
  });

  final ThemeMode mode;
  final bool selected;
  final VoidCallback? onTap;

  static Widget miniature(bool dark) {
    final surface = GlassBackground.colourFor(dark);
    final panel = GlassStyle.panelColor(dark);
    final accent = AppTheme.primaryFor(dark);
    Widget bar(double fraction, Color color) => FractionallySizedBox(
      widthFactor: fraction,
      child: Container(
        height: 3,
        decoration: BoxDecoration(
          color: color,
          borderRadius: BorderRadius.circular(3),
        ),
      ),
    );

    return ColoredBox(
      color: surface,
      child: Padding(
        padding: const EdgeInsets.all(5),
        child: Column(
          crossAxisAlignment: CrossAxisAlignment.start,
          children: [
            bar(.40, accent),
            const SizedBox(height: 4),
            Expanded(
              child: Container(
                width: double.infinity,
                decoration: BoxDecoration(
                  color: panel,
                  borderRadius: BorderRadius.circular(5),
                  border: Border.fromBorderSide(GlassStyle.outline(dark)),
                ),
                padding: const EdgeInsets.symmetric(horizontal: 4),
                child: Column(
                  crossAxisAlignment: CrossAxisAlignment.start,
                  mainAxisAlignment: MainAxisAlignment.center,
                  children: [
                    bar(.68, accent.withValues(alpha: .78)),
                    const SizedBox(height: 4),
                    bar(.44, accent.withValues(alpha: .35)),
                  ],
                ),
              ),
            ),
          ],
        ),
      ),
    );
  }

  @override
  Widget build(BuildContext context) {
    final theme = Theme.of(context);
    final colors = theme.colorScheme;
    final label = switch (mode) {
      ThemeMode.light => '浅色',
      ThemeMode.dark => '深色',
      ThemeMode.system => '跟随系统',
    };
    final shape = RoundedRectangleBorder(
      borderRadius: BorderRadius.circular(12),
      side: BorderSide(
        color: selected ? colors.primary : colors.outlineVariant,
        width: selected ? 1.5 : 1,
      ),
    );
    return Semantics(
      key: ValueKey('settings-theme-${mode.name}'),
      label: label,
      selected: selected,
      enabled: selected || onTap != null,
      button: true,
      onTap: onTap,
      child: ExcludeSemantics(
        child: Material(
          shape: shape,
          color: selected ? colors.primaryContainer : colors.surface,
          clipBehavior: Clip.antiAlias,
          child: InkWell(
            onTap: onTap,
            child: Padding(
              padding: const EdgeInsets.fromLTRB(6, 6, 6, 8),
              child: Column(
                children: [
                  Stack(
                    children: [
                      ClipRRect(
                        borderRadius: BorderRadius.circular(7),
                        child: SizedBox(
                          height: 42,
                          child: mode == ThemeMode.system
                              ? Row(
                                  children: [
                                    Expanded(child: miniature(false)),
                                    Expanded(child: miniature(true)),
                                  ],
                                )
                              : miniature(mode == ThemeMode.dark),
                        ),
                      ),
                      if (selected)
                        PositionedDirectional(
                          end: 2,
                          top: 2,
                          child: DecoratedBox(
                            decoration: BoxDecoration(
                              color: colors.primary,
                              shape: BoxShape.circle,
                              border: Border.all(color: colors.surface),
                            ),
                            child: Padding(
                              padding: const EdgeInsets.all(3),
                              child: Icon(Icons.check_rounded,
                                  color: colors.onPrimary, size: 12),
                            ),
                          ),
                        ),
                    ],
                  ),
                  const SizedBox(height: 6),
                  Text(
                    label,
                    textAlign: TextAlign.center,
                    style: theme.textTheme.labelMedium?.copyWith(
                      color: selected ? colors.primary : colors.onSurface,
                      fontWeight: selected ? FontWeight.w700 : FontWeight.w500,
                    ),
                  ),
                ],
              ),
            ),
          ),
        ),
      ),
    );
  }
}

class _NpmRegistryDialog extends StatefulWidget {
  final String initialValue;

  const _NpmRegistryDialog({required this.initialValue});

  @override
  State<_NpmRegistryDialog> createState() => _NpmRegistryDialogState();
}

class _NpmRegistryDialogState extends State<_NpmRegistryDialog> {
  final _formKey = GlobalKey<FormState>();
  late final _address = TextEditingController(text: widget.initialValue);

  @override
  void dispose() {
    _address.dispose();
    super.dispose();
  }

  void _select(String address) {
    _address.text = address;
    _formKey.currentState?.validate();
  }

  void _save() {
    if (_formKey.currentState!.validate()) {
      Navigator.pop(context, _address.text.trim());
    }
  }

  @override
  Widget build(BuildContext context) => AlertDialog(
        title: const Text('npm 镜像'),
        scrollable: true,
        content: Form(
          key: _formKey,
          child: Column(
            mainAxisSize: MainAxisSize.min,
            crossAxisAlignment: CrossAxisAlignment.start,
            children: [
              const Text('用于 Node.js 脚本调用内置 npm 安装依赖，下次执行 npm 命令时使用。'),
              const SizedBox(height: 12),
              Wrap(
                spacing: 8,
                runSpacing: 4,
                children: [
                  ActionChip(
                    label: const Text('官方默认'),
                    onPressed: () => _select(''),
                  ),
                  ActionChip(
                    label: const Text('npmmirror'),
                    onPressed: () => _select(_npmMirrorRegistry),
                  ),
                ],
              ),
              const SizedBox(height: 8),
              TextFormField(
                controller: _address,
                keyboardType: TextInputType.url,
                autocorrect: false,
                enableSuggestions: false,
                textInputAction: TextInputAction.done,
                decoration: const InputDecoration(
                  labelText: '镜像地址',
                  hintText: _npmOfficialRegistry,
                  helperText: '留空使用 npm 官方源',
                  errorMaxLines: 2,
                ),
                validator: (value) => _validNpmRegistry(value?.trim() ?? '')
                    ? null
                    : '请输入镜像域名或 HTTP(S) 地址，勿带账号、密码或查询参数',
                onFieldSubmitted: (_) => _save(),
              ),
            ],
          ),
        ),
        actions: [
          TextButton(
            onPressed: () => Navigator.pop(context),
            child: const Text('取消'),
          ),
          TextButton(onPressed: _save, child: const Text('保存')),
        ],
      );
}

class _RuntimeNumberDialog extends StatefulWidget {
  final String title, unit;
  final int current, minimum, maximum;
  const _RuntimeNumberDialog(
      {required this.title,
      required this.current,
      required this.minimum,
      required this.maximum,
      required this.unit});
  @override
  State<_RuntimeNumberDialog> createState() => _RuntimeNumberDialogState();
}

class _RuntimeNumberDialogState extends State<_RuntimeNumberDialog> {
  late final input = TextEditingController(text: '${widget.current}');
  String? error;
  @override
  void dispose() {
    input.dispose();
    super.dispose();
  }

  void submit() {
    final value = int.tryParse(input.text);
    if (value == null || value < widget.minimum || value > widget.maximum) {
      setState(() =>
          error = '请输入 ${widget.minimum}–${widget.maximum} ${widget.unit}');
      return;
    }
    Navigator.of(context).pop(value);
  }

  @override
  Widget build(BuildContext context) => AlertDialog(
          title: Text(widget.title),
          content: TextField(
              controller: input,
              autofocus: true,
              keyboardType: TextInputType.number,
              inputFormatters: [FilteringTextInputFormatter.digitsOnly],
              decoration: InputDecoration(
                  suffixText: widget.unit,
                  helperText: '${widget.minimum}–${widget.maximum}',
                  errorText: error),
              onSubmitted: (_) => submit()),
          actions: [
            TextButton(
                onPressed: () => Navigator.pop(context),
                child: const Text('返回')),
            TextButton(onPressed: submit, child: const Text('保存')),
          ]);
}

class TrashPage extends StatefulWidget {
  const TrashPage({Key? key}) : super(key: key);
  @override
  State<TrashPage> createState() => _TrashPageState();
}

class _TrashPageState extends State<TrashPage> {
  List<Map<String, dynamic>>? records;
  String? error, restoring;
  bool loading = false;
  final restoredTokens = <String>{};
  @override
  void initState() {
    super.initState();
    load();
  }

  Future<void> load({bool afterRestore = false}) async {
    // A pull gesture during restoration must not start a pre-restoration read
    // that can later put the restored record back into this page.
    if (loading || (restoring != null && !afterRestore)) return;
    setState(() => loading = true);
    try {
      final result = await LocalBridge.call('trashList');
      if (result is! List || result.any((item) => item is! Map)) {
        throw StateError('回收记录格式异常');
      }
      final values = result
          .map((item) => Map<String, dynamic>.from(item))
          .where((item) => !restoredTokens.contains(item['token']?.toString()))
          .toList();
      if (mounted) {
        setState(() {
          records = values;
          error = null;
        });
      }
    } catch (e) {
      if (mounted) setState(() => error = BridgeCall.readable(e));
    } finally {
      if (mounted) setState(() => loading = false);
    }
  }

  Future<void> restore(Map<String, dynamic> record) async {
    if (restoring != null || loading) return;
    final confirmed = await showDialog<bool>(
        context: context,
        builder: (_) => AlertDialog(
                title: Text('恢复 ${record['name']}？'),
                content: SingleChildScrollView(
                    child: Column(
                        crossAxisAlignment: CrossAxisAlignment.start,
                        mainAxisSize: MainAxisSize.min,
                        children: [
                      const Text('将恢复到原位置；已有同名文件时保留回收记录。'),
                      const SizedBox(height: 12),
                      SelectableText(record['originalPath']?.toString() ?? ''),
                    ])),
                actions: [
                  TextButton(
                      onPressed: () => Navigator.pop(context, false),
                      child: const Text('返回')),
                  TextButton(
                      onPressed: () => Navigator.pop(context, true),
                      child: const Text('恢复')),
                ]));
    if (!mounted || confirmed != true) return;
    if (loading || restoring != null) {
      message(context, '正在更新回收记录，请稍后重试');
      return;
    }
    setState(() => restoring = record['token']?.toString());
    try {
      final result =
          await LocalBridge.call('restoreTrash', {'token': record['token']});
      if (result is! Map ||
          result['path'] is! String ||
          result['path'].isEmpty) {
        throw StateError('恢复未返回文件位置');
      }
      if (!mounted) return;
      // The native restore reply confirms this immutable trash token has been
      // restored. Keep that fact even if the subsequent list read fails.
      final token = record['token']?.toString();
      if (token != null) {
        setState(() {
          restoredTokens.add(token);
          records?.removeWhere((item) => item['token']?.toString() == token);
        });
      }
      await load(afterRestore: true);
      if (mounted) message(context, '已恢复\n${result['path']}');
    } catch (e) {
      if (mounted) setState(() => error = BridgeCall.readable(e));
    } finally {
      if (mounted) setState(() => restoring = null);
    }
  }

  String time(Map record) {
    final value = record['deletedAt'];
    if (value is! num) return '';
    final date = DateTime.fromMillisecondsSinceEpoch(value.toInt());
    String pad(int value) => '$value'.padLeft(2, '0');
    return '${date.year}-${pad(date.month)}-${pad(date.day)} ${pad(date.hour)}:${pad(date.minute)}';
  }

  @override
  Widget build(BuildContext context) => GlassBackground(
      child: Scaffold(
          appBar: AppBar(
              systemOverlayStyle: utilitySystemBars(context),
              foregroundColor: Theme.of(context).colorScheme.onSurface,
              title: const Text('回收站'),
              actions: [
                ActionIcon(
                    tooltip: '刷新回收站',
                    icon: const Icon(Icons.refresh),
                    onPressed: loading || restoring != null ? null : load)
              ]),
          body: Column(children: [
            SizedBox(
              height: 2,
              child: loading ? const LinearProgressIndicator(minHeight: 2) : null,
            ),
            if (error != null)
              Padding(
                  padding: const EdgeInsets.all(12),
                  child: Text(error!,
                      style: TextStyle(
                          color: Theme.of(context).colorScheme.error))),
            Expanded(
                child: records == null && error == null
                    ? const Center(child: CircularProgressIndicator())
                    : RefreshIndicator(
                        onRefresh: load,
                        child: ListView.builder(
                            physics: const AlwaysScrollableScrollPhysics(),
                            padding: const EdgeInsets.fromLTRB(10, 8, 10, 24),
                            itemCount:
                                (records ?? []).isEmpty ? 1 : records!.length,
                            itemBuilder: (_, index) {
                              if ((records ?? []).isEmpty) {
                                return Padding(
                                    padding: const EdgeInsets.all(32),
                                    child: Column(children: [
                                      const Icon(
                                          Icons.restore_from_trash_outlined,
                                          size: 44),
                                      const SizedBox(height: 12),
                                      Text(
                                          error == null ? '回收站为空' : '回收记录暂不可读'),
                                      if (error != null)
                                        TextButton(
                                            onPressed: load,
                                            child: const Text('重试')),
                                    ]));
                              }
                              final record = records![index];
                              return Padding(
                                  padding: const EdgeInsets.only(bottom: 8),
                                  child: GlassSurface(
                                      blur: false,
                                      padding: EdgeInsets.zero,
                                      child: ListTile(
                                          leading: Icon(
                                              record['directory'] == true
                                                  ? Icons.folder_outlined
                                                  : Icons.description_outlined),
                                          title: Text(
                                              record['name']?.toString() ??
                                                  '回收文件'),
                                          subtitle: Text(
                                              '${record['originalPath'] ?? ''}\n${time(record)}',
                                              maxLines: 3,
                                              overflow: TextOverflow.ellipsis),
                                          trailing: restoring == record['token']
                                              ? const SizedBox(
                                                  width: 20,
                                                  height: 20,
                                                  child:
                                                      CircularProgressIndicator(
                                                          strokeWidth: 2))
                                              : IconButton(
                                                  tooltip: '恢复 ${record['name']}',
                                                  icon: const Icon(Icons.restore),
                                                  onPressed: loading || restoring != null ? null : () => restore(record)),
                                          onTap: loading || restoring != null ? null : () => restore(record))));
                            })))
          ])));
}




/// 关于页（对齐高级版「关于项目与开发者」）：图标、名称/版本、作者/最近提交与链接。
class GlassAboutPage extends StatefulWidget {
  const GlassAboutPage({super.key});

  @override
  State<GlassAboutPage> createState() => _GlassAboutPageState();
}

class _GlassAboutPageState extends State<GlassAboutPage> {
  static const String _repoUrl = 'https://github.com/Jdkshen/ai.js-pro';
  static const String _releasesUrl = 'https://github.com/Jdkshen/ai.js-pro/releases';
  static const String _licenseUrl =
      'https://github.com/Jdkshen/ai.js-pro/blob/main/LICENSE.md';
  Map<String, dynamic>? _info;

  @override
  void initState() {
    super.initState();
    _load();
  }

  Future<void> _load() async {
    Map<String, dynamic>? info;
    try {
      final result = await LocalBridge.call('aboutInfo');
      if (result is Map) {
        info = result.map((key, value) => MapEntry('$key', value));
      }
    } catch (_) {
      // 桥不可用时仍展示静态关于页。
    }
    if (mounted) setState(() => _info = info);
  }

  String _text(String key, String fallback) {
    final value = _info?[key];
    final text = value == null ? '' : '$value'.trim();
    return (text.isEmpty || text == 'unknown') ? fallback : text;
  }

  Future<void> _openUrl(String url) async {
    try {
      await LocalBridge.call('openUrl', {'url': url});
    } catch (e) {
      if (mounted) message(context, '打开链接失败：${BridgeCall.readable(e)}');
    }
  }

  Future<void> _issueReport() async {
    try {
      await LocalBridge.call('openIssueReport');
    } catch (e) {
      if (mounted) message(context, '$e');
    }
  }

  void _showPrivacy() {
    showDialog<void>(
        context: context,
        builder: (dialogContext) => AlertDialog(
            title: const Text('隐私政策'),
            content: const Text('本应用不收集任何个人数据。脚本、日志、配置与运行记录都保存在本机；'
                '无障碍、截图、悬浮窗等权限仅在系统授权后由本机使用。'
                'MCP 与电脑连接只在你主动开启时监听本机/局域网；服务完全免令牌，客户端只需填写地址。'),
            actions: [
              TextButton(
                  onPressed: () => Navigator.of(dialogContext).pop(),
                  child: const Text('关闭'))
            ]));
  }

  Widget _link(String label, IconData icon, VoidCallback onTap) => ListTile(
        leading: Icon(icon),
        title: Text(label),
        onTap: onTap,
      );

  @override
  Widget build(BuildContext context) {
    final muted = Theme.of(context).colorScheme.onSurfaceVariant;
    final versionName = _text('versionName', '');
    final versionCode = _text('versionCode', '');
    final versionLabel = versionName.isEmpty
        ? '版本未知'
        : (versionCode.isEmpty ? versionName : '$versionName ($versionCode)');
    final author = _text('author', 'Jdkshen');
    final commit = _text('gitCommit', '');
    final commitDate = _text('gitDate', '');
    final commitSubject = _text('gitSubject', '');
    final commitLine = [
      '最近提交：' + (commit.isEmpty ? '未知' : commit),
      if (commitDate.isNotEmpty) commitDate,
      if (commitSubject.isNotEmpty) commitSubject,
    ].join(' · ');

    return GlassBackground(
        child: Scaffold(
            appBar: AppBar(
                systemOverlayStyle: utilitySystemBars(context),
                foregroundColor: Theme.of(context).colorScheme.onSurface,
                title: const Text('关于')),
            body: LayoutBuilder(
                builder: (context, constraints) => SingleChildScrollView(
                    child: ConstrainedBox(
                        constraints: BoxConstraints(minHeight: constraints.maxHeight),
                        child: Padding(
                            padding: const EdgeInsets.fromLTRB(20, 8, 20, 16),
                            child: Column(
                                mainAxisAlignment: MainAxisAlignment.spaceBetween,
                                children: [
                                  Column(
                                      crossAxisAlignment:
                                          CrossAxisAlignment.stretch,
                                      children: [
                                        const SizedBox(height: 16),
                                        Center(
                                            child: ClipRRect(
                                                borderRadius:
                                                    BorderRadius.circular(28),
                                                child: Image.asset(
                                                    'assets/brand/icon_ai_js_pro.png',
                                                    width: 104,
                                                    height: 104,
                                                    fit: BoxFit.cover))),
                                        const SizedBox(height: 16),
                                        const Text(_appDisplayName,
                                            textAlign: TextAlign.center,
                                            style: TextStyle(
                                                fontSize: 24,
                                                fontWeight: FontWeight.w600)),
                                        const SizedBox(height: 6),
                                        Text('自动化工作流 JavaScript IDE',
                                            textAlign: TextAlign.center,
                                            style: TextStyle(
                                                fontSize: 14, color: muted)),
                                        const SizedBox(height: 6),
                                        Text(versionLabel,
                                            textAlign: TextAlign.center,
                                            style: TextStyle(
                                                fontSize: 13, color: muted)),
                                        const SizedBox(height: 12),
                                        Text('作者：$author',
                                            textAlign: TextAlign.center,
                                            style: TextStyle(
                                                fontSize: 12, color: muted)),
                                        const SizedBox(height: 2),
                                        Text(commitLine,
                                            textAlign: TextAlign.center,
                                            maxLines: 1,
                                            overflow: TextOverflow.ellipsis,
                                            style: TextStyle(
                                                fontSize: 12, color: muted)),
                                        const SizedBox(height: 24),
                                        GlassSurface(
                                            blur: false,
                                            padding: EdgeInsets.zero,
                                            child: Column(children: [
                                              _link('GitHub 仓库', Icons.code,
                                                  () => _openUrl(_repoUrl)),
                                              _link(
                                                  '更新日志',
                                                  Icons.history,
                                                  () => _openUrl(
                                                      _releasesUrl)),
                                              _link(
                                                  '问题反馈',
                                                  Icons.bug_report_outlined,
                                                  _issueReport),
                                              _link(
                                                  '开放源代码许可',
                                                  Icons.article_outlined,
                                                  () => _openUrl(
                                                      _licenseUrl)),
                                            ])),
                                      ]),
                                  Wrap(
                                      alignment: WrapAlignment.center,
                                      children: [
                                        TextButton(
                                            onPressed: () =>
                                                _openUrl(_licenseUrl),
                                            child: const Text(
                                                '《软件许可与服务协议》',
                                                style:
                                                    TextStyle(fontSize: 12))),
                                        TextButton(
                                            onPressed: _showPrivacy,
                                            child: const Text('《隐私政策》',
                                                style:
                                                    TextStyle(fontSize: 12))),
                                      ]),
                                ])))))));
  }
}
