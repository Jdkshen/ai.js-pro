part of 'main.dart';

class ProjectPage extends StatefulWidget {
  final String path;
  const ProjectPage({Key? key, required this.path}) : super(key: key);
  @override
  State<ProjectPage> createState() => _ProjectPageState();
}

class _ProjectPageState extends State<ProjectPage> with WidgetsBindingObserver {
  static const signingFields = {'signingPassword', 'signingAliasPassword'};
  static const allAbis = ['arm64-v8a', 'armeabi-v7a'];
  static const abiChoices = <String, List<String>>{
    'all': allAbis,
    'arm64-v8a': ['arm64-v8a'],
    'armeabi-v7a': ['armeabi-v7a']
  };
  static const abiLabels = <String, String>{
    'all': '全部架构（不限制，由打包模板决定）',
    'arm64-v8a': '仅 arm64-v8a（64 位）',
    'armeabi-v7a': '仅 armeabi-v7a（32 位）'
  };
  // Common permissions taken from the original application manifest.
  static const permissionOptions = <String, String>{
    'android.permission.INTERNET': '网络访问（INTERNET）',
    'android.permission.ACCESS_NETWORK_STATE': '网络状态（ACCESS_NETWORK_STATE）',
    'android.permission.ACCESS_WIFI_STATE': 'Wi-Fi 状态（ACCESS_WIFI_STATE）',
    'android.permission.READ_EXTERNAL_STORAGE': '读取外部存储（READ_EXTERNAL_STORAGE）',
    'android.permission.WRITE_EXTERNAL_STORAGE':
        '写入外部存储（WRITE_EXTERNAL_STORAGE）',
    'android.permission.MANAGE_EXTERNAL_STORAGE':
        '管理全部文件（MANAGE_EXTERNAL_STORAGE）',
    'android.permission.SYSTEM_ALERT_WINDOW': '悬浮窗（SYSTEM_ALERT_WINDOW）',
    'android.permission.FOREGROUND_SERVICE': '前台服务（FOREGROUND_SERVICE）',
    'android.permission.RECEIVE_BOOT_COMPLETED': '开机自启（RECEIVE_BOOT_COMPLETED）',
    'android.permission.WAKE_LOCK': '保持唤醒（WAKE_LOCK）',
    'android.permission.VIBRATE': '振动（VIBRATE）',
    'android.permission.REQUEST_IGNORE_BATTERY_OPTIMIZATIONS':
        '忽略电池优化（REQUEST_IGNORE_BATTERY_OPTIMIZATIONS）',
    'android.permission.CAMERA': '相机（CAMERA）',
    'android.permission.RECORD_AUDIO': '录音（RECORD_AUDIO）',
    'android.permission.ACCESS_FINE_LOCATION': '精确位置（ACCESS_FINE_LOCATION）',
    'android.permission.READ_PHONE_STATE': '读取电话状态（READ_PHONE_STATE）',
    'android.permission.QUERY_ALL_PACKAGES': '查看已安装应用（QUERY_ALL_PACKAGES）',
    'android.permission.POST_NOTIFICATIONS': '发送通知（POST_NOTIFICATIONS）'
  };
  final form = GlobalKey<FormState>();
  final expandedSections = <String>{'脚本和加密'};
  static const configurationSections = {
    '脚本和加密', '运行库与资源', '打包优化', '架构与权限', '应用签名', '启动界面'
  };
  final fields = <String, TextEditingController>{
    for (final name in [
      'name',
      'packageName',
      'versionName',
      'versionCode',
      'main',
      'icon',
      'splashText',
      'assets',
      'useFeatures',
      'signingAlias',
      'signingPassword',
      'signingAliasPassword'
    ])
      name: TextEditingController()
  };
  Map<String, dynamic>? loaded, job;
  bool finalRelease = false;
  Map<String, dynamic> baseline = {};
  String? error, statusError;
  int encryptLevel = 0, loadToken = 0, jobGeneration = 0;
  bool displaySplash = true, hideLogs = false, logBridge = false, stableMode = false;
  bool loading = false, saving = false, submitting = false, actionBusy = false;
  bool statusBusy = false, leaving = false, appActive = true;
  bool editingConfiguration = false;
  List<String> abis = List<String>.from(allAbis);
  Set<String> permissions = <String>{};
  Set<String> startupPermissions = <String>{};
  Map<String, dynamic> features = {}, plugins = {}, selectedSigning = {};
  List<String>? explicitComponents;
  Map<String, bool> optimization = {
    'unusedResources': false,
    'removeOpenCv': false,
    'removeAccessibilityService': false,
    'obfuscateComponents': false
  };
  bool continuation = false;
  Map<String, dynamic> signing = {};
  Map<String, dynamic> packagedAbis = {};
  bool clearSigning = false;
  Map<String, dynamic>? nativeBridge;
  Timer? timer;
  bool get busy => loading || saving || submitting || actionBusy;
  bool get running => job?['status'] == 'running';
  bool get nativeProject => loaded?['projectKind'] == 'android';
  String get projectPath => loaded?['path']?.toString() ?? widget.path;
  String get revision => loaded?['revision']?.toString() ?? '';
  bool get dirty =>
      loaded != null &&
      !nativeProject &&
      (jsonEncode(values()) != jsonEncode(baseline) || signingPatch() != null);

  /// null when the stored list is not one of the supported combinations.
  String? get abiChoice {
    final current = List<String>.from(abis)..sort();
    for (final entry in abiChoices.entries) {
      final choice = List<String>.from(entry.value)..sort();
      if (current.join(',') == choice.join(',')) return entry.key;
    }
    return null;
  }

  bool get customSignature =>
      (selectedSigning['keystore']?.toString() ?? '').isNotEmpty;

  bool get hasSavedSigningPassword => signing['hasPassword'] == true;

  List<String> abiInfo(String name) => (packagedAbis[name] as List? ?? [])
      .map((value) => value.toString())
      .toList();

  String get abiHelper {
    final parts = <String>[];
    if (abiInfo('shipped').isNotEmpty)
      parts.add('本机运行库包含 ${abiInfo('shipped').join('、')}');
    if (abiInfo('template').isNotEmpty)
      parts.add('打包模板保留 ${abiInfo('template').join('、')}');
    return parts.isEmpty ? '按所选架构保留打包产物中的本地库' : parts.join('；');
  }

  List<String> get unavailableAbis {
    final shipped = abiInfo('shipped');
    if (shipped.isEmpty) return const [];
    return abis.where((abi) => !shipped.contains(abi)).toList();
  }

  List<String> get extraPermissions => (permissions
      .where((name) => !permissionOptions.containsKey(name))
      .toList()
    ..sort());

  Map<String, dynamic> values() => {
        'name': fields['name']!.text,
        'packageName': fields['packageName']!.text,
        'versionName': fields['versionName']!.text,
        'versionCode': fields['versionCode']!.text,
        'abis': List<String>.from(abis),
        'main': fields['main']!.text,
        'encryptLevel': encryptLevel,
        'icon': fields['icon']!.text,
        'assets': lines(fields['assets']!.text),
        'useFeatures': [
          if (continuation) 'continuation',
          ...lines(fields['useFeatures']!.text)
              .where((item) => item != 'continuation')
        ],
        'features': features,
        'plugins': plugins,
        'components': explicitComponents,
        'optimization': optimization,
        'signingConfig': {
          ...selectedSigning,
          'alias': fields['signingAlias']!.text
        },
        'permissionConfig': {
          'manifestPermissions': permissions.toList()..sort(),
          'requestListOnStartup': startupPermissions.toList()..sort()
        },
        'launchConfig': {
          'displaySplash': displaySplash,
          'hideLogs': hideLogs,
          'logBridge': logBridge,
          'stableMode': stableMode,
          'splashText': fields['splashText']!.text
        }
      };

  List<String> lines(String value) => value
      .split(RegExp(r'[\r\n]+'))
      .map((line) => line.trim())
      .where((line) => line.isNotEmpty)
      .toSet()
      .toList();

  /// Signing passwords never travel back to the page, so an empty field means "keep what is saved".
  Map<String, dynamic>? signingPatch() {
    final value = <String, dynamic>{};
    final password = fields['signingPassword']!.text;
    final aliasPassword = fields['signingAliasPassword']!.text;
    if (password.isNotEmpty) value['password'] = password;
    if (aliasPassword.isNotEmpty) value['aliasPassword'] = aliasPassword;
    if (clearSigning) value['clear'] = true;
    return value.isEmpty ? null : value;
  }

  @override
  void initState() {
    super.initState();
    WidgetsBinding.instance.addObserver(this);
    appActive = WidgetsBinding.instance.lifecycleState == null ||
        WidgetsBinding.instance.lifecycleState == AppLifecycleState.resumed;
    for (final controller in fields.values) {
      controller.addListener(changed);
    }
    load();
  }

  void changed() {
    if (mounted) setState(() {});
  }

  @override
  void dispose() {
    timer?.cancel();
    jobGeneration++;
    loadToken++;
    WidgetsBinding.instance.removeObserver(this);
    for (final controller in fields.values) {
      controller.dispose();
    }
    super.dispose();
  }

  @override
  void didChangeAppLifecycleState(AppLifecycleState state) {
    appActive = state == AppLifecycleState.resumed;
    if (!appActive) {
      timer?.cancel();
      timer = null;
    } else {
      pollStatus();
      armPolling();
    }
  }

  bool get foreground =>
      mounted && appActive && ModalRoute.of(context)?.isCurrent == true;

  void armPolling() {
    timer?.cancel();
    timer = null;
    if (!mounted || !appActive || (!running && statusError == null)) return;
    timer = Timer.periodic(const Duration(seconds: 2), (_) => pollStatus());
  }

  void acceptLoaded(dynamic value) {
    if (value is! Map ||
        value['revision'] is! String ||
        (value['revision'] as String).isEmpty) {
      throw StateError('项目接口未返回有效配置和版本，请重新读取');
    }
    final next = Map<String, dynamic>.from(value);
    if (next['projectKind'] == 'android') {
      setState(() {
        loaded = next;
        editingConfiguration = false;
        nativeBridge = null;
        error = null;
      });
      return;
    }
    if (next['config'] is! Map) {
      throw StateError('项目接口未返回有效配置，请重新读取');
    }
    final config = Map<String, dynamic>.from(next['config'] as Map);
    final launch = config['launchConfig'] is Map
        ? config['launchConfig'] as Map
        : const {};
    final nextFields = <String, String>{
      for (final name in fields.keys)
        name: signingFields.contains(name)
            ? ''
            : (name == 'splashText' ? launch[name] : config[name])
                    ?.toString() ??
                ''
    };
    nextFields['assets'] = (config['assets'] as List? ?? []).join('\n');
    nextFields['useFeatures'] = (config['useFeatures'] as List? ?? [])
        .where((value) => value != 'continuation')
        .join('\n');
    final rawSigning = config['signingConfig'] is Map
        ? config['signingConfig'] as Map
        : const {};
    nextFields['signingAlias'] = rawSigning['alias']?.toString() ?? '';
    final rawAbis = config['abis'];
    final nextAbis = rawAbis is List
        ? rawAbis.map((item) => item.toString()).toList()
        : List<String>.from(allAbis);
    final permissionConfig = config['permissionConfig'] is Map
        ? config['permissionConfig'] as Map
        : const {};
    final nextPermissions = permissionConfig['manifestPermissions'] is List
        ? (permissionConfig['manifestPermissions'] as List)
            .map((item) => item.toString())
            .toSet()
        : <String>{};
    final rawLevel = config['encryptLevel'];
    final nextLevel =
        rawLevel == null ? 0 : int.tryParse(rawLevel.toString()) ?? -1;
    setState(() {
      loaded = next;
      for (final name in fields.keys) {
        fields[name]!.text = nextFields[name]!;
      }
      encryptLevel = nextLevel;
      abis = nextAbis;
      permissions = nextPermissions;
      startupPermissions =
          (permissionConfig['requestListOnStartup'] as List? ?? [])
              .map((value) => value.toString())
              .toSet();
      features = config['features'] is Map
          ? Map<String, dynamic>.from(config['features'] as Map)
          : {};
      explicitComponents = (config['components'] as List?)?.whereType<String>().toList();
      plugins = config['plugins'] is Map
          ? Map<String, dynamic>.from(config['plugins'] as Map)
          : {};
      selectedSigning = {
        for (final key in ['keystore', 'alias', 'uuid'])
          key: rawSigning[key]?.toString() ?? ''
      };
      continuation =
          (config['useFeatures'] as List? ?? []).contains('continuation');
      final rawOptimization = config['optimization'] is Map
          ? config['optimization'] as Map
          : const {};
      optimization = {
        for (final key in optimization.keys) key: rawOptimization[key] == true,
        // task-103：removeOcr **只在文件里已有该键时**回填 —— 没有该键就不写回 project.json
        if (rawOptimization.containsKey('removeOcr'))
          'removeOcr': rawOptimization['removeOcr'] == true
      };
      signing = next['signing'] is Map
          ? Map<String, dynamic>.from(next['signing'] as Map)
          : <String, dynamic>{};
      packagedAbis = next['packaging'] is Map
          ? Map<String, dynamic>.from(next['packaging'] as Map)
          : <String, dynamic>{};
      nativeBridge = next['nativeBridge'] is Map
          ? Map<String, dynamic>.from(next['nativeBridge'] as Map)
          : null;
      clearSigning = false;
      displaySplash = launch['displaySplash'] != false;
      hideLogs = launch['hideLogs'] == true;
      logBridge = launch['logBridge'] == true;
      stableMode = launch['stableMode'] == true;
      baseline =
          Map<String, dynamic>.from(jsonDecode(jsonEncode(values())) as Map);
      error = null;
    });
  }

  Future<void> load() async {
    final token = ++loadToken;
    setState(() {
      loading = true;
      error = null;
    });
    try {
      final value =
          await LocalBridge.call('projectLoad', {'path': widget.path});
      if (!mounted || token != loadToken) return;
      acceptLoaded(value);
    } catch (failure) {
      if (mounted && token == loadToken)
        setState(() => error = BridgeCall.readable(failure));
    } finally {
      if (mounted && token == loadToken) {
        setState(() => loading = false);
        pollStatus();
      }
    }
  }

  Future<void> reload() async {
    if (busy) return;
    if (dirty) {
      final discard = await showDialog<bool>(
          context: context,
          builder: (dialog) => AlertDialog(
                  title: const Text('从磁盘重新读取？'),
                  content: const Text('这会丢弃本页未保存的修改，并读取项目当前配置。'),
                  actions: [
                    TextButton(
                        onPressed: () => Navigator.pop(dialog, false),
                        child: const Text('保留草稿')),
                    TextButton(
                        onPressed: () => Navigator.pop(dialog, true),
                        child: const Text('丢弃并重新读取'))
                  ]));
      if (!mounted || discard != true) return;
    }
    await load();
  }

  Map<String, dynamic> patch() {
    final current = values();
    final result = <String, dynamic>{};
    bool same(dynamic left, dynamic right) =>
        jsonEncode(left) == jsonEncode(right);
    const groups = [
      'launchConfig',
      'permissionConfig',
      'features',
      'plugins',
      'optimization',
      'signingConfig'
    ];
    for (final key in current.keys.where((key) => !groups.contains(key))) {
      if (!same(current[key], baseline[key])) {
        result[key] = key == 'versionCode'
            ? int.parse(current[key] as String)
            : current[key];
      }
    }
    for (final group in groups) {
      final currentGroup = current[group] as Map;
      final oldGroup =
          baseline[group] is Map ? baseline[group] as Map : const {};
      final change = <String, dynamic>{};
      for (final key in currentGroup.keys) {
        if (!same(currentGroup[key], oldGroup[key]))
          change[key.toString()] = currentGroup[key];
      }
      for (final key in oldGroup.keys) {
        if (!currentGroup.containsKey(key)) change[key.toString()] = null;
      }
      if (change.isNotEmpty) result[group] = change;
    }
    return result;
  }

  Future<bool> save() async {
    if (loading || saving || loaded == null || running || nativeProject) return false;
    final invalid = form.currentState?.validateGranularly();
    if (invalid == null) return false;
    if (invalid.isNotEmpty) {
      final sections = <String>{};
      for (final field in invalid) {
        field.context.visitAncestorElements((element) {
          final key = element.widget.key;
          if (element.widget is Offstage && key is ValueKey<String> &&
              configurationSections.contains(key.value)) {
            sections.add(key.value);
            return false;
          }
          return element.widget is! Form;
        });
      }
      FocusManager.instance.primaryFocus?.unfocus();
      setState(() => expandedSections.addAll(sections));
      final first = invalid.first;
      WidgetsBinding.instance.addPostFrameCallback((_) {
        if (!mounted || !first.mounted || !first.hasError) return;
        Scrollable.ensureVisible(first.context,
            alignment: .25, duration: const Duration(milliseconds: 220),
            curve: Curves.easeOut);
      });
      return false;
    }
    final change = patch();
    final signingChange = signingPatch();
    final version = revision;
    setState(() {
      saving = true;
      error = null;
    });
    try {
      final value = await LocalBridge.call('projectSave', {
        'path': projectPath,
        'revision': version,
        'value': change,
        if (signingChange != null) 'signing': signingChange
      });
      if (!mounted) return false;
      acceptLoaded(value);
      message(context, '项目配置已保存');
      return true;
    } catch (failure) {
      if (mounted) setState(() => error = '保存配置失败：${BridgeCall.readable(failure)}');
      return false;
    } finally {
      if (mounted) setState(() => saving = false);
    }
  }

  void acceptJob(dynamic value) {
    if (value == null) {
      if (job == null && statusError == null) return;
      setState(() {
        job = null;
        statusError = null;
      });
      return;
    }
    if (value is! Map ||
        value['id'] == null ||
        !['running', 'success', 'failed'].contains(value['status'])) {
      throw StateError('编译接口未返回有效任务状态');
    }
    final next = Map<String, dynamic>.from(value);
    final expected = projectPath.replaceFirst(RegExp(r'/+$'), '');
    if (next['projectPath']?.toString().replaceFirst(RegExp(r'/+$'), '') !=
        expected) {
      throw StateError('编译状态属于其他项目，已忽略');
    }
    if (statusError == null && _sameBridgeSnapshot(job, next)) return;
    setState(() {
      job = next;
      statusError = null;
    });
  }

  Future<void> pollStatus() async {
    if (!foreground || loaded == null || statusBusy || submitting || actionBusy) return;
    final generation = jobGeneration;
    final id = job?['id'];
    statusBusy = true;
    try {
      final value = await LocalBridge.call('projectBuildStatus',
          {'path': projectPath, if (id != null) 'id': id});
      if (!mounted || generation != jobGeneration) return;
      acceptJob(value);
    } catch (failure) {
      final reason = '读取编译状态失败：${BridgeCall.readable(failure)}';
      if (mounted && generation == jobGeneration && statusError != reason) {
        setState(() => statusError = reason);
      }
    } finally {
      statusBusy = false;
      if (mounted) armPolling();
    }
  }

  Future<void> buildProject() async {
    if (busy || running || loaded == null) return;
    setState(() {
      submitting = true;
      error = null;
    });
    try {
      jobGeneration++;
      final value = await _submitApkBuild({
        'path': projectPath,
        'revision': revision,
        'compileSource': true,
        if (finalRelease) 'releaseStage': 'final',
      });
      if (!mounted) return;
      acceptJob(value);
      if (running) message(context, '编译已在后台开始，离开页面后仍会继续');
    } catch (failure) {
      if (mounted)
        setState(() {
          statusError = null;
          if (failure is BridgeRequestError && failure.unknownOutcome) {
            job = null;
            error = failure.message;
          } else {
            error = '启动编译失败：${BridgeCall.readable(failure)}';
          }
        });
    } finally {
      if (mounted) {
        setState(() => submitting = false);
        armPolling();
      }
    }
  }

  Future<bool> leave() async {
    if (leaving || busy) {
      message(context, '请等待配置操作完成');
      return false;
    }
    if (!dirty) return true;
    leaving = true;
    try {
      final choice = await showDialog<int>(
          context: context,
          builder: (dialog) => AlertDialog(
                  title: const Text('保存项目配置？'),
                  content: Text(
                      '本页还有未保存的修改。${running ? '\n编译正在后台继续，完成前不能保存配置。离开页面不会停止编译。' : ''}'),
                  actions: [
                    TextButton(
                        onPressed: () => Navigator.pop(dialog, 0),
                        child: const Text('继续编辑')),
                    TextButton(
                        onPressed: () => Navigator.pop(dialog, 1),
                        child: const Text('放弃修改')),
                    TextButton(
                        onPressed:
                            running ? null : () => Navigator.pop(dialog, 2),
                        child: const Text('保存'))
                  ]));
      if (!mounted) return false;
      if (choice == 1) {
        acceptLoaded(loaded);
        return true;
      }
      return choice == 2 && await save();
    } finally {
      leaving = false;
    }
  }

  Future<void> back() async {
    if (!await leave() || !mounted || ModalRoute.isCurrentOf(context) == false) return;
    if (editingConfiguration) {
      setState(() => editingConfiguration = false);
    } else {
      Navigator.of(context).pop();
    }
  }

  Future<void> clearSigningPassword() async {
    if (busy || loaded == null || !hasSavedSigningPassword) return;
    final confirmed = await showDialog<bool>(
        context: context,
        builder: (dialog) => AlertDialog(
                title: const Text('清除已保存的签名密码？'),
                content: const Text('清除后，用项目自定义签名打包会需要重新填写密码。保存配置后生效。'),
                actions: [
                  TextButton(
                      onPressed: () => Navigator.pop(dialog, false),
                      child: const Text('取消')),
                  TextButton(
                      onPressed: () => Navigator.pop(dialog, true),
                      child: const Text('清除'))
                ]));
    if (mounted && confirmed == true) setState(() => clearSigning = true);
  }

  Future<void> chooseMain() async {
    final scripts =
        (loaded?['scripts'] as List? ?? []).whereType<String>().toList();
    if (scripts.isEmpty) {
      message(context, '项目内没有可选择的 JS/MJS 脚本，可填写真实相对路径');
      return;
    }
    final selected = await showDialog<String>(
        context: context,
        builder: (dialog) => AlertDialog(
                title: const Text('选择入口脚本'),
                content: SizedBox(
                    width: 360,
                    height: 320,
                    child: ListView(
                        children: scripts
                            .map((path) => ListTile(
                                title: Text(path),
                                selected: fields['main']!.text == path,
                                onTap: () => Navigator.pop(dialog, path)))
                            .toList())),
                actions: [
                  TextButton(
                      onPressed: () => Navigator.pop(dialog),
                      child: const Text('取消'))
                ]));
    if (mounted && selected != null) fields['main']!.text = selected;
  }

  Future<void> chooseIcon() async {
    if (busy || running) return;
    setState(() => actionBusy = true);
    try {
      final value =
          await LocalBridge.call('importProjectIcon', {'path': projectPath});
      if (mounted &&
          value is Map &&
          value['cancelled'] != true &&
          value['path'] is String)
        fields['icon']!.text = value['path'] as String;
    } catch (failure) {
      if (mounted) setState(() => error = '选择图标失败：${BridgeCall.readable(failure)}');
    } finally {
      if (mounted) setState(() => actionBusy = false);
    }
  }

  Future<Map<String, String>?> credentials(String title,
      {bool create = false}) async {
    final names = create
        ? [
            'name',
            'alias',
            'password',
            'aliasPassword',
            'years',
            'certificateName',
            'organization',
            'unit',
            'country',
            'state',
            'city'
          ]
        : ['password', 'aliasPassword'];
    final controls = {for (final key in names) key: TextEditingController()};
    controls['years']?.text = '25';
    controls['country']?.text = 'CN';
    final labels = {
      'name': '签名文件名',
      'alias': '密钥别名',
      'password': '签名文件密码',
      'aliasPassword': '别名密码（留空沿用文件密码）',
      'years': '有效期（年）',
      'certificateName': '证书姓名',
      'organization': '组织',
      'unit': '部门',
      'country': '国家代码',
      'state': '省份',
      'city': '城市'
    };
    final dialogForm = GlobalKey<FormState>();
    try {
      return await showDialog<Map<String, String>>(
          context: context,
          builder: (dialog) => AlertDialog(
                  title: Text(title),
                  content: SizedBox(
                      width: 360,
                      child: SingleChildScrollView(
                          child: Form(
                              key: dialogForm,
                              child: Column(
                                  mainAxisSize: MainAxisSize.min,
                                  children: names
                                      .map((key) => Padding(
                                          padding:
                                              const EdgeInsets.only(bottom: 12),
                                          child: TextFormField(
                                              controller: controls[key],
                                              obscureText:
                                                  key.contains('assword'),
                                              autocorrect: false,
                                              enableSuggestions: false,
                                              keyboardType: key == 'years'
                                                  ? TextInputType.number
                                                  : null,
                                              decoration: InputDecoration(
                                                  labelText: labels[key],
                                                  border:
                                                      const OutlineInputBorder(),
                                                  isDense: true),
                                              validator: (value) {
                                                if ([
                                                      'name',
                                                      'alias',
                                                      'password',
                                                      'certificateName'
                                                    ].contains(key) &&
                                                    (value?.isEmpty ?? true))
                                                  return '请填写${labels[key]}';
                                                if (create &&
                                                    key.contains('assword') &&
                                                    (value?.isNotEmpty ??
                                                        false) &&
                                                    value!.length < 6)
                                                  return '密码至少需要 6 个字符';
                                                if (key == 'years' &&
                                                    ((int.tryParse(value ??
                                                                    '') ??
                                                                0) <
                                                            1 ||
                                                        (int.tryParse(value ??
                                                                    '') ??
                                                                0) >
                                                            100))
                                                  return '请输入 1 到 100 年';
                                                if (key == 'country' &&
                                                    (value?.isNotEmpty ??
                                                        false) &&
                                                    !RegExp(r'^[A-Za-z]{2}$')
                                                        .hasMatch(value!))
                                                  return '例如 CN';
                                                return null;
                                              })))
                                      .toList())))),
                  actions: [
                    TextButton(
                        onPressed: () => Navigator.pop(dialog),
                        child: const Text('取消')),
                    TextButton(
                        onPressed: () {
                          if (dialogForm.currentState!.validate())
                            Navigator.pop(dialog, {
                              for (final entry in controls.entries)
                                entry.key: entry.value.text
                            });
                        },
                        child: Text(create ? '创建' : '读取别名'))
                  ]));
    } finally {
      for (final control in controls.values) control.dispose();
    }
  }

  void selectSigning(Map value, String alias,
      {String? password, String? aliasPassword}) {
    setState(() {
      selectedSigning = {
        'keystore': value['path'].toString(),
        'alias': alias,
        'uuid': value['uuid']?.toString() ?? ''
      };
      fields['signingAlias']!.text = alias;
      fields['signingPassword']!.text = password ?? '';
      fields['signingAliasPassword']!.text = aliasPassword ?? '';
      clearSigning = false;
    });
  }

  Future<void> readSigning(Map value) async {
    final secret = await credentials('读取签名文件别名');
    if (!mounted || secret == null) return;
    setState(() => actionBusy = true);
    try {
      final result = await LocalBridge.call('projectSigningAliases', {
        'path': projectPath,
        'keystore': value['path'],
        'password': secret['password']
      });
      if (!mounted) return;
      final aliases = (result as List).map((item) => item.toString()).toList();
      final alias = await showDialog<String>(
          context: context,
          builder: (dialog) => AlertDialog(
                  title: const Text('选择密钥别名'),
                  content: SizedBox(
                      width: 360,
                      child: SingleChildScrollView(
                          child: Column(
                              mainAxisSize: MainAxisSize.min,
                              children: aliases
                                  .map((name) => ListTile(
                                      title: Text(name),
                                      onTap: () => Navigator.pop(dialog, name)))
                                  .toList()))),
                  actions: [
                    TextButton(
                        onPressed: () => Navigator.pop(dialog),
                        child: const Text('取消'))
                  ]));
      if (mounted && alias != null)
        selectSigning(value, alias,
            password: secret['password'],
            aliasPassword: secret['aliasPassword']);
    } catch (failure) {
      if (mounted) setState(() => error = '读取签名失败：${BridgeCall.readable(failure)}');
    } finally {
      if (mounted) setState(() => actionBusy = false);
    }
  }

  Future<void> importSigning() async {
    if (busy || running) return;
    setState(() => actionBusy = true);
    dynamic result;
    try {
      result =
          await LocalBridge.call('importProjectSigning', {'path': projectPath});
    } catch (failure) {
      if (mounted) setState(() => error = '导入签名失败：${BridgeCall.readable(failure)}');
    } finally {
      if (mounted) setState(() => actionBusy = false);
    }
    if (mounted && result is Map && result['cancelled'] != true)
      await readSigning(result);
  }

  Future<void> chooseSigning() async {
    if (busy || running) return;
    setState(() => actionBusy = true);
    dynamic result;
    try {
      result =
          await LocalBridge.call('projectSigningList', {'path': projectPath});
    } catch (failure) {
      if (mounted) setState(() => error = '读取签名列表失败：${BridgeCall.readable(failure)}');
    } finally {
      if (mounted) setState(() => actionBusy = false);
    }
    if (!mounted || result is! List) return;
    final entries = result.whereType<Map>().toList();
    if (customSignature &&
        !entries.any((entry) => entry['path'] == selectedSigning['keystore']))
      entries
          .insert(0, {'path': selectedSigning['keystore'], 'name': '项目现有签名'});
    if (entries.isEmpty) {
      message(context, '还没有签名文件，请导入或新建');
      return;
    }
    final chosen = await showDialog<Map>(
        context: context,
        builder: (dialog) => AlertDialog(
                title: const Text('选择签名文件'),
                content: SizedBox(
                    width: 360,
                    child: SingleChildScrollView(
                        child: Column(
                            mainAxisSize: MainAxisSize.min,
                            children: entries
                                .map((entry) => ListTile(
                                    title: Text(entry['name'].toString()),
                                    subtitle: Text(entry['path'].toString(),
                                        maxLines: 2),
                                    onTap: () => Navigator.pop(dialog, entry)))
                                .toList()))),
                actions: [
                  TextButton(
                      onPressed: () => Navigator.pop(dialog),
                      child: const Text('取消'))
                ]));
    if (mounted && chosen != null) await readSigning(chosen);
  }

  Future<void> createSigning() async {
    if (busy || running) return;
    final values = await credentials('创建 JKS 签名', create: true);
    if (!mounted || values == null) return;
    setState(() => actionBusy = true);
    try {
      final result = await LocalBridge.call('projectSigningCreate', {
        'path': projectPath,
        'name': values['name'],
        'alias': values['alias'],
        'password': values['password'],
        'aliasPassword': values['aliasPassword'],
        'years': int.parse(values['years']!),
        'certificate': {
          'name': values['certificateName'],
          for (final key in [
            'organization',
            'unit',
            'country',
            'state',
            'city'
          ])
            key: values[key]
        }
      });
      if (mounted && result is Map)
        selectSigning(result, result['alias'].toString(),
            password: values['password'],
            aliasPassword: values['aliasPassword']);
    } catch (failure) {
      if (mounted) setState(() => error = '创建签名失败：${BridgeCall.readable(failure)}');
    } finally {
      if (mounted) setState(() => actionBusy = false);
    }
  }

  Iterable<Map> get componentCatalog =>
      (loaded?['installedPlugins'] as List? ?? const []).whereType<Map>();

  String componentId(String key) {
    for (final item in componentCatalog) {
      if (item['packageName'] == key || item['id'] == key) {
        return item['id']?.toString() ?? key;
      }
    }
    return key;
  }

  Set<String> get selectedComponents {
    final manual = explicitComponents;
    if (manual != null) return manual.map(componentId).toSet();
    final analysis = loaded?['dependencies'] as Map?;
    return {
      ...(analysis?['components'] as List? ?? const []).whereType<String>(),
      if (const {'with-default-models', 'with-slim-models', 'with-models'}
          .contains(features['builtInOCR']) ||
          (plugins.containsKey('org.autojs.autojspro.plugin.mlkit.ocr') &&
              plugins['org.autojs.autojspro.plugin.mlkit.ocr'] != false)) 'ocr',
      for (final entry in plugins.entries)
        if (entry.value != false && componentCatalog.any((item) =>
              item['id'] == entry.key || item['packageName'] == entry.key))
          componentId(entry.key),
    };
  }

  Widget dependencySummary() {
    final analysis = loaded?['dependencies'] as Map?;
    final issue = loaded?['dependencyError'];
    if (analysis == null && issue == null) return const SizedBox.shrink();
    final missing = analysis?['missing'] as List? ?? const [];
    final warnings = analysis?['warnings'] as List? ?? const [];
    final ids = selectedComponents.where((id) =>
        id != 'ocr' || (optimization['removeOcr'] != true &&
            (explicitComponents != null || features['builtInOCR'] != 'disabled'))).toList();
    return Column(crossAxisAlignment: CrossAxisAlignment.start, children: [
      const SizedBox(height: 10),
      if (analysis != null) ...[
        Text('入口依赖 · ${analysis['scriptCount']} 个脚本 · ${analysis['resourceCount']} 个资源',
            key: const ValueKey('project-dependency-summary')),
        Text('${explicitComponents == null ? '自动识别' : '手动指定'} · ${ids.isEmpty ? '无附加组件' : ids.join('、')}',
            style: Theme.of(context).textTheme.bodySmall),
      ],
      if (analysis != null && analysis.containsKey('usesImages')) ...[
        if (analysis['complete'] == false || features['runtimeModules'] == 'full')
          Text(analysis['complete'] == false
              ? '含动态依赖，保留运行库。请手动补充动态调用的组件。'
              : '按配置保留运行库', style: Theme.of(context).textTheme.bodySmall)
        else
          Text('代码引用 · ${[
            if (analysis['usesNode'] == true || loaded?['engine'] == 'nodejs') 'Node.js',
            if (analysis['usesQuickJs'] == true || loaded?['engine'] == 'quickjs') 'QuickJS',
            if (loaded?['engine'] == 'rhino') 'Rhino',
            if (analysis['usesImages'] == true) '图色',
          ].join('、')}', style: Theme.of(context).textTheme.bodySmall),
      ],
      if (issue != null || missing.isNotEmpty)
        Text(issue?.toString() ?? '待补齐 · ${missing.take(3).join('、')}',
            style: TextStyle(color: Theme.of(context).colorScheme.error)),
      if (warnings.isNotEmpty)
        Text(warnings.first.toString(), style: Theme.of(context).textTheme.bodySmall),
    ]);
  }

  Future<void> addPlugin() async {
    final selected = selectedComponents;
    final choices = componentCatalog
        .where((item) => !selected.contains(item['id']))
        .toList();
    if (choices.isEmpty) {
      message(context, '没有更多可选的脚本组件');
      return;
    }
    final item = await showDialog<Map>(
        context: context,
        builder: (dialog) => SimpleDialog(title: const Text('添加脚本组件'),
          children: choices.map((item) => ListTile(
              title: Text(item['id']?.toString() ?? item['packageName'].toString()),
              subtitle: Text(item['installed'] == true
                  ? '已安装 ${item['version']}' : '编译时下载'),
              onTap: () => Navigator.pop(dialog, item))).toList()));
    if (mounted && item != null) {
      setState(() {
        if (explicitComponents == null) {
          plugins = {...plugins, item['packageName'].toString(): {}};
        } else {
          explicitComponents = [...explicitComponents!, item['id'].toString()];
        }
      });
    }
  }

  Widget featureChoice(String key, String label, Map<String, String> options) {
    final value = features[key];
    final choice = value == null || (value == 'auto' && options.containsKey('auto'))
        ? '__default'
        : options.containsKey(value)
            ? value.toString()
            : '__custom';
    return Padding(
        padding: const EdgeInsets.only(bottom: 14),
        child: DropdownButtonFormField<String>(
            key: ValueKey('project-feature-$key'),
            initialValue: choice,
            isExpanded: true,
            borderRadius:
                const BorderRadius.all(Radius.circular(GlassStyle.panelRadius)),
            dropdownColor: GlassStyle.panelColor(
                Theme.of(context).brightness == Brightness.dark),
            decoration: InputDecoration(labelText: label, isDense: true),
            items: [
              DropdownMenuItem(
                  value: '__default',
                  child: Text(options['auto'] ?? (key == 'builtInOCR' ? '按脚本依赖自动识别' : '沿用模板默认设置'))),
              ...options.entries.where((entry) => entry.key != 'auto').map((entry) =>
                  DropdownMenuItem(value: entry.key, child: Text(entry.value, maxLines: 1, overflow: TextOverflow.ellipsis))),
              if (choice == '__custom')
                const DropdownMenuItem(
                    value: '__custom', child: Text('保留项目现有自定义配置'))
            ],
            onChanged: busy
                ? null
                : (next) {
                    if (next != null && next != '__custom')
                      setState(() {
                        features = {...features};
                        if (next == '__default')
                          features.remove(key);
                        else
                          features[key] = next;
                      });
                  }));
  }

  String? relativePath(String? value,
      {bool optional = false, bool script = false}) {
    final text = value ?? '';
    if (text.isEmpty) return optional ? null : '请输入相对路径';
    if (text.startsWith('/') ||
        text.startsWith('\\') ||
        text.contains(':') ||
        text.replaceAll('\\', '/').split('/').contains('..'))
      return '请使用项目内的相对路径';
    if (script && !RegExp(r'\.(js|mjs|cjs)$', caseSensitive: false).hasMatch(text))
      return '入口必须是 JS、MJS 或 CJS 脚本';
    return null;
  }

  Widget textField(String key, String label,
          {String? helper,
          String? Function(String?)? validator,
          TextInputType? keyboard,
          bool obscure = false,
          bool? enabled,
          int maxLines = 1,
          Widget? suffix}) =>
      Padding(
          padding: const EdgeInsets.only(bottom: 14),
          child: TextFormField(
              key: ValueKey('project-$key'),
              controller: fields[key],
              enabled: enabled ?? !busy,
              keyboardType: keyboard,
              obscureText: obscure,
              maxLines: maxLines,
              autocorrect: false,
              enableSuggestions: false,
              validator: validator,
              decoration: InputDecoration(
                  labelText: label,
                  helperText: helper,
                  helperMaxLines: 3,
                  suffixIcon: suffix,
                  isDense: true)));

  /// task-86 修正（Lead 2026-11-10 读桥实现后抓到）：`projectLoad` 返回的是
  /// `{path, config, revision, engine, …}`，**整份 project.json 在 `loaded['config']` 下** ⇒
  /// 原来判 `loaded['sjbc']` 会让这一行**永远不显示**。这里统一从 `config['sjbc']` 取。
  Map<String, dynamic>? sjbcConfig() {
    final config = loaded?['config'];
    if (config is! Map) return null;
    final sjbc = config['sjbc'];
    return sjbc is Map ? Map<String, dynamic>.from(sjbc) : null;
  }

  /// task-86：SJBC 容器配置的**只读**展示行。
  ///
  /// 只展示 project.json 里已有的真值（assetsDir / certSha），**不可编辑**（避免第二份真值）；
  /// 没配 sjbc 的工程根本不显示这一行（调用点判 `sjbcConfig() != null`）。
  Widget sjbcRow() {
    final sjbc = sjbcConfig() ?? const <String, dynamic>{};
    final assetsDir = sjbc['assetsDir']?.toString() ?? 'assets/sjbc';
    final certSha = sjbc['certSha']?.toString();
    final fingerprint = (certSha == null || certSha.isEmpty)
        ? '未设置'
        : certSha.substring(0, certSha.length < 12 ? certSha.length : 12) + '…';
    return FutureBuilder<int?>(
        future: countSjbcFiles(assetsDir),
        builder: (context, snapshot) {
          final count =
              snapshot.hasData ? '（检测到 ' + snapshot.data.toString() + ' 个 .sjbc）' : '';
          return Padding(
              padding: const EdgeInsets.only(bottom: 8),
              child: Text(
                  'SJBC 资源目录：' + assetsDir + count + '\n期望指纹：' + fingerprint +
                      '（只读，真值在 project.json）',
                  style: const TextStyle(fontSize: 13)));
        });
  }

  /// 只读统计项目内 .sjbc 数量；拿不到就返回 null（不显示数字，也绝不抛）。
  Future<int?> countSjbcFiles(String assetsDir) async {
    try {
      final base = projectPath.replaceAll(RegExp(r'/+$'), '');
      final value = await LocalBridge.call('list', {'path': base + '/' + assetsDir});
      final items = value is List
          ? value
          : (value is Map && value['items'] is List ? value['items'] as List : const []);
      var count = 0;
      for (final item in items) {
        final path = item is Map
            ? (item['path'] ?? item['name'] ?? '').toString()
            : item.toString();
        if (path.toLowerCase().endsWith('.sjbc')) count += 1;
      }
      return count;
    } catch (_) {
      return null;
    }
  }

  Widget card(String title, List<Widget> children) {
    final scheme = Theme.of(context).colorScheme;
    final collapsible = configurationSections.contains(title);
    final expanded = !collapsible || expandedSections.contains(title);
    final icons = {
      '应用信息': Icons.apps_rounded, '脚本和加密': Icons.code_rounded,
      '运行库与资源': Icons.inventory_2_outlined, '打包优化': Icons.tune_rounded,
      '架构与权限': Icons.admin_panel_settings_outlined, '应用签名': Icons.key_outlined,
      '启动界面': Icons.phone_android_outlined, '本地编译': Icons.android_rounded
    };
    final subtitles = {
      '脚本和加密': '入口、加密等级与应用图标',
      '运行库与资源': '运行库、模型与附加文件',
      '打包优化': '资源精简与组件设置',
      '架构与权限': '${abis.length} 种架构 · ${permissions.length} 项权限',
      '应用签名': customSignature ? '使用自定义签名' : '使用内置签名',
      '启动界面': '启动页、日志与运行偏好'
    };
    return Padding(padding: const EdgeInsets.only(bottom: 12),
        child: Material(
            color: scheme.surfaceContainer,
            shape: GlassStyle.shape(scheme.brightness == Brightness.dark),
            clipBehavior: Clip.antiAlias,
            child: Column(crossAxisAlignment: CrossAxisAlignment.stretch, children: [
              InkWell(
                  key: ValueKey('project-section-$title'),
                  onTap: !collapsible ? null : () => setState(() {
                    if (expanded) expandedSections.remove(title); else expandedSections.add(title);
                  }),
                  child: Padding(padding: const EdgeInsets.all(16),
                      child: Row(children: [
                        Icon(icons[title] ?? Icons.description_outlined, size: 21, color: scheme.primary),
                        const SizedBox(width: 11),
                        Expanded(child: Column(crossAxisAlignment: CrossAxisAlignment.start, children: [
                          Text(title, style: TextStyle(fontSize: 15, fontWeight: FontWeight.w600, color: scheme.onSurface)),
                          if (subtitles[title] != null) ...[
                            const SizedBox(height: 4),
                            Text(subtitles[title]!, style: TextStyle(fontSize: 11, color: scheme.onSurfaceVariant))
                          ]
                        ])),
                        if (collapsible) Icon(expanded ? Icons.expand_less : Icons.expand_more,
                            size: 22, color: scheme.onSurfaceVariant)
                      ]))),
              // Keep collapsed fields mounted: validators and unsaved values still apply.
              Offstage(key: ValueKey<String>(title), offstage: !expanded,
                  child: Padding(padding: const EdgeInsets.fromLTRB(16, 0, 16, 16),
                      child: Column(crossAxisAlignment: CrossAxisAlignment.stretch, children: children)))
            ])));
  }

  Widget projectOverview() {
    final scheme = Theme.of(context).colorScheme;
    final name = nativeProject
        ? (loaded?['name']?.toString().trim() ?? '')
        : fields['name']!.text.trim();
    final segments = File(projectPath).uri.pathSegments.where((s) => s.isNotEmpty).toList();
    final title = name.isNotEmpty ? name : segments.isEmpty ? '工程' : segments.last;
    final kind = nativeProject
        ? switch (loaded?['nativeBuildKind']) {
            'gradle' => 'Android Gradle 工程',
            'java' => 'Android Java 工程',
            _ => 'Android 工程',
          }
        : const {'node': 'Node.js', 'nodejs': 'Node.js', 'quickjs': 'QuickJS', 'rhino': 'Rhino'}[loaded?['engine']] ?? '脚本项目';
    return Container(
        margin: const EdgeInsets.only(bottom: 20),
        padding: const EdgeInsets.all(18),
        decoration: BoxDecoration(
            color: scheme.primaryContainer,
            border: Border.all(color: scheme.primary.withValues(alpha: .14)),
            borderRadius: BorderRadius.circular(20)),
        child: Column(crossAxisAlignment: CrossAxisAlignment.start, children: [
          Row(crossAxisAlignment: CrossAxisAlignment.start, children: [
            WorkspaceFileIcon(
                file: {'directory': true, 'project': true, 'name': segments.isEmpty ? title : segments.last},
                size: 52),
            const SizedBox(width: 14),
            Expanded(child: Column(crossAxisAlignment: CrossAxisAlignment.start, children: [
              Text(title,
                  maxLines: 2, overflow: TextOverflow.ellipsis,
                  style: TextStyle(fontSize: 20, height: 1.25, fontWeight: FontWeight.w600, color: scheme.onSurface)),
              const SizedBox(height: 8),
              Wrap(spacing: 6, runSpacing: 6, children: [
                WorkspaceTag(kind),
                if (!nativeProject && fields['versionName']!.text.isNotEmpty)
                  WorkspaceTag('v${fields['versionName']!.text}'),
              ])
            ]))
          ]),
          if (!nativeProject) dependencySummary(),
          const SizedBox(height: 15),
          Container(height: 1, color: scheme.primary.withValues(alpha: .10)),
          const SizedBox(height: 10),
          Row(children: [
            Icon(Icons.folder_open_outlined, size: 16, color: scheme.onSurfaceVariant),
            const SizedBox(width: 8),
            Expanded(child: SelectableText(projectPath, maxLines: 2,
                style: TextStyle(fontSize: 11, height: 1.45, color: scheme.onSurfaceVariant))),
            IconButton(tooltip: '复制项目路径', visualDensity: VisualDensity.compact,
                icon: Icon(Icons.copy_outlined, size: 17, color: scheme.onSurfaceVariant),
                onPressed: () async {
                  await Clipboard.setData(ClipboardData(text: projectPath));
                  if (mounted) message(context, '项目路径已复制');
                })
          ]),
          Wrap(spacing: 12, crossAxisAlignment: WrapCrossAlignment.center, children: [
            DropdownButton<bool>(
              value: finalRelease,
              items: const [
                DropdownMenuItem(value: false, child: Text('试包')),
                DropdownMenuItem(value: true, child: Text('正式包')),
              ],
              onChanged: busy || running ? null : (value) => setState(() => finalRelease = value!),
            ),
            TextButton.icon(
              icon: const Icon(Icons.inventory_2_outlined),
              label: const Text('构建记录与网页打包'),
              onPressed: busy ? null : () async {
                await Navigator.push(context, MaterialPageRoute<void>(
                  builder: (_) => ApkExportsPage(path: projectPath),
                ));
                if (mounted) {
                  job = null;
                  await pollStatus();
                }
              },
            ),
          ]),
        ]));
  }

  String stageLabel(String raw) {
    const names = {
      'starting': '准备编译',
      'prepare': '准备项目',
      'check': '检查源码',
      'compile': '编译源码',
      'copy': '复制文件',
      'copy_project': '复制项目',
      'encrypt': '加密脚本',
      'package': '生成 APK',
      'zip': '压缩 APK',
      'sign': '签名',
      'verify': '校验 APK',
      'clean': '清理工作目录',
      'complete': '完成',
      'success': '完成',
      'error': '失败',
    };
    return names[raw] ?? raw;
  }

  bool get validArtifact =>
      job?['status'] == 'success' &&
      job?['path'] is String &&
      (job!['path'] as String).startsWith('/') &&
      RegExp(r'^[a-fA-F0-9]{64}$').hasMatch(job?['sha256']?.toString() ?? '') &&
      job?['size'] is num &&
      (job!['size'] as num) > 0;

  // Reading the ZIP directory is expensive. Sharing, installing or selecting
  // log text must not start a second scan of an unchanged APK.
  (String, String, String)? _artifactKey;
  Future<Map<String, dynamic>?>? _breakdown;
  Future<Map<String, dynamic>?> artifactBreakdown(Map current) {
    final key = ('${current['id']}', '${current['path']}', '${current['sha256']}');
    if (key != _artifactKey) {
      _artifactKey = key;
      _breakdown = apkBreakdown(key.$2);
    }
    return _breakdown!;
  }

  /// task-96：只读查询产物的大小构成（桥方法 apkBreakdown）；拿不到就返回 null，页面据此不显示。
  Future<Map<String, dynamic>?> apkBreakdown(String path) async {
    try {
      final value = await LocalBridge.call('apkBreakdown', {'path': path});
      if (value is Map) return Map<String, dynamic>.from(value);
      // task-100：桥回了但不是对象（例如空/纯字符串）→ 也要说清楚，不静默
      return {'error': '桥返回了非对象结果'};
    } catch (failure) {
      return {'error': failure.toString()};
    }
  }

  /// 桶 key → 中文标签（判据在桥侧 ApkSizeBreakdown.bucketOf，这里是纯展示映射）。
  String breakdownLabel(String key) {
    switch (key) {
      case 'engine':
        return '引擎与模板';
      case 'ocr':
        return '内建 OCR';
      case 'opencv':
        return 'OpenCV';
      case 'project':
        return '你的工程';
      default:
        return key;
    }
  }

  Future<void> artifactAction(String method) async {
    if (busy || !validArtifact) return;
    final id = job!['id'];
    jobGeneration++;
    setState(() => actionBusy = true);
    try {
      if (method == 'projectBuildInstall') {
        final result = await _submitApkInstall(job!);
        if (!mounted || job?['id'] != id) return;
        final row = result.row;
        setState(() {
          if (row != null) job!['installation'] = row;
          error = result.warning;
        });
        if (result.warning == null) {
          message(context, row == null ? '已打开安装页面，请在系统页面确认' : _installStatus(row));
        }
        return;
      }
      await LocalBridge.call('projectBuildShare', {'id': id});
      if (mounted) message(context, '已打开 APK 分享页面');
    } catch (failure) {
      if (mounted) message(context, BridgeCall.readable(failure));
    } finally {
      if (mounted) setState(() => actionBusy = false);
    }
  }

  Widget buildStatus() {
    final current = job;
    if (current == null && statusError == null) return const SizedBox.shrink();
    final status = current?['status'];
    return card('本地编译', [
      if (statusError != null)
        Text(statusError!,
            style: TextStyle(color: Theme.of(context).colorScheme.error)),
      if (current != null) ...[
        Row(children: [
          if (status == 'running')
            const Padding(
                padding: EdgeInsets.only(right: 10),
                child: SizedBox(
                    width: 18,
                    height: 18,
                    child: CircularProgressIndicator(strokeWidth: 2)))
          else
            Icon(
                status == 'success'
                    ? Icons.check_circle_outline
                    : Icons.error_outline,
                color: status == 'success'
                    ? AppTheme.successFor(Theme.of(context).brightness == Brightness.dark)
                    : Theme.of(context).colorScheme.error),
          const SizedBox(width: 8),
          Expanded(
              child: Text(
                  status == 'running'
                      ? '正在编译'
                      : status == 'success'
                          ? 'APK 已生成'
                          : '编译失败',
                  style: const TextStyle(fontSize: 16)))
        ]),
        if (current['stage'] != 'error' && (current['stage']?.toString() ?? '').isNotEmpty)
          Padding(
              padding: const EdgeInsets.only(top: 8),
              child: Text(stageLabel(current['stage'].toString()),
                  key: const ValueKey('project-build-stage'))),
        if (running)
          const Padding(
              padding: EdgeInsets.only(top: 8),
              child: Text('编译在后台执行，离开页面后仍会继续。返回本页可查看结果。',
                  style: TextStyle(fontSize: 12, height: 1.5))),
        if (status == 'failed')
          Padding(
              padding: const EdgeInsets.only(top: 8),
              child: SelectableText(
                  (current['error']?.toString().trim() ?? '').isEmpty
                      ? '编译失败，请查看日志。'
                      : current['error'].toString(),
                  style: TextStyle(
                      height: 1.45,
                      color: Theme.of(context).colorScheme.error))),
        if (status == 'success' && !validArtifact)
          const Padding(
              padding: EdgeInsets.only(top: 8),
              child: Text('返回的 APK 路径或校验信息不完整，请刷新真实状态。')),
        if (validArtifact) ...[
          const SizedBox(height: 10),
          SelectableText(current['path'].toString(),
              style: const TextStyle(fontSize: 12)),
          const SizedBox(height: 6),
          Text(
              [
                '${current['size']} 字节',
                if (current['packageName']?.toString().isNotEmpty == true)
                  current['packageName'].toString(),
                if (current['versionCode'] != null) '版本号 ${current['versionCode']}',
                if (!nativeProject && current['encryptLevel'] != null)
                  '加密等级 ${current['encryptLevel']}',
              ].join(' · '),
              style: const TextStyle(fontSize: 12)),
          if (current['abis'] is List && (current['abis'] as List).isNotEmpty)
            Padding(
                padding: const EdgeInsets.only(top: 6),
                child: Text('本次 APK 架构：${(current['abis'] as List).join('、')}',
                    key: const ValueKey('project-build-abis'),
                    style: const TextStyle(fontSize: 12))),
          // task-96：只读的「大小构成」（数据来自产物本身；拿不到就不显示，绝不写死估算）
          FutureBuilder<Map<String, dynamic>?>(
              key: const ValueKey('project-build-breakdown'),
              future: artifactBreakdown(current),
              builder: (context, snapshot) {
                final data = snapshot.data;
                // task-100：不再静默 —— 调用失败要显式说出来（原因来自桥/异常）
                final failure = data?['error']?.toString();
                if (failure != null) {
                  return Padding(
                      padding: const EdgeInsets.only(top: 6),
                      child: DegradedLine(
                          UiCopy.breakdownUnavailable + failure + '）'));
                }
                final buckets = data?['buckets'];
                if (data == null || buckets is! List) return const SizedBox.shrink();
                final parts = <String>[];
                for (final item in buckets) {
                  if (item is! Map) continue;
                  final mib = item['uncompressedMiB'];
                  if (mib is! num) continue;
                  parts.add(breakdownLabel(item['key']?.toString() ?? '') +
                      ' ~' + mib.toString() + ' MB');
                }
                if (parts.isEmpty) return const SizedBox.shrink();
                return Padding(
                    padding: const EdgeInsets.only(top: 6),
                    child: Text('大小构成（未压缩）：' + parts.join(' · '),
                        style: const TextStyle(fontSize: 12)));
              }),
          const SizedBox(height: 6),
          SelectableText('SHA-256：${current['sha256']}',
              style: const TextStyle(fontSize: 11)),
          if (current['installation'] is Map)
            _InstallStatus(current['installation'] as Map),
          Wrap(spacing: 4, children: [
            TextButton.icon(
                onPressed: () async {
                  await Clipboard.setData(
                      ClipboardData(text: current['path'].toString()));
                  if (mounted) message(context, 'APK 路径已复制');
                },
                icon: const Icon(Icons.copy, size: 18),
                label: const Text('复制路径')),
            TextButton.icon(
                onPressed: busy
                    ? null
                    : () => artifactAction('projectBuildShare'),
                icon: const Icon(Icons.share_outlined, size: 18),
                label: const Text('分享 APK')),
            TextButton.icon(
                onPressed: busy || current['installation']?['pending'] == true
                    ? null
                    : () => artifactAction('projectBuildInstall'),
                icon: const Icon(Icons.install_mobile_outlined, size: 18),
                label: const Text('安装 APK'))
          ])
        ],
          // task-115：模板来源（只读；label 为空/缺失就整行不显示，不猜）
          if (current['templateLabel'] is String &&
              (current['templateLabel'] as String).isNotEmpty)
            Padding(
                padding: const EdgeInsets.only(top: 6),
                child: Text('打包模板：' + (current['templateLabel'] as String),
                    key: const ValueKey('project-build-template-source'),
                    style: const TextStyle(fontSize: 12))),
          if ((current['templateSha256'] ?? '').toString().isNotEmpty)
            Padding(
                padding: const EdgeInsets.only(top: 4),
                child: SelectableText('模板 SHA-256：${current['templateSha256']}',
                    style: Theme.of(context).textTheme.bodySmall)),
          // task-110：打包提示（可折叠）。没有提示就不显示；字段缺失/读取失败要说出来（不静默）
          if (status == 'success')
            current['warnings'] is List
                ? ((current['warnings'] as List).isEmpty
                    ? const SizedBox.shrink()
                    : ExpansionTile(
                        key: PageStorageKey('project-build-warnings-' + current['id'].toString()),
                        tilePadding: EdgeInsets.zero,
                        title: Text(
                            '打包提示（' + (current['warnings'] as List).length.toString() + '）',
                            style: const TextStyle(fontSize: 14)),
                        children: (current['warnings'] as List)
                            .map((item) => Padding(
                                padding: const EdgeInsets.only(bottom: 6),
                                child: Text('· ' + item.toString(),
                                    style: const TextStyle(fontSize: 12))))
                            .toList()))
                : const Padding(
                    padding: EdgeInsets.only(top: 6),
                    child: Text(
                        UiCopy.packagingWarningsUnavailable +
              UiCopy.packagingWarningsUnavailableDetail,
                        style: TextStyle(fontSize: 12))),
        _ProjectBuildLog(
          key: PageStorageKey('project-events-${current['id']}'),
          events: current['events'] is List ? current['events'] as List : const [],
          failure: status == 'failed' ? current['error']?.toString() : null,
        )
      ],
      Align(
          alignment: Alignment.centerLeft,
          child: TextButton.icon(
              onPressed: submitting ? null : () {
                if (statusBusy) return;
                _artifactKey = null;
                pollStatus();
                if (validArtifact) setState(() {});
              },
              icon: const Icon(Icons.refresh, size: 18),
              label: const Text('刷新编译状态')))
    ]);
  }

  Widget configuration() => Form(
      key: form,
      child: Column(children: [
        card('应用信息', [
          textField('name', '应用名称',
              validator: (text) =>
                  (text?.trim().isEmpty ?? true) ? '请输入应用名称' : null),
          textField('packageName', '包名',
              helper: '例如 com.example.myapp',
              validator: (text) =>
                  !RegExp(r'^[A-Za-z][A-Za-z0-9_]*(\.[A-Za-z][A-Za-z0-9_]*)+$')
                          .hasMatch(text ?? '')
                      ? '请输入有效的应用包名'
                      : null),
          textField('versionName', '版本名称',
              validator: (text) =>
                  (text?.trim().isEmpty ?? true) ? '请输入版本名称' : null),
          textField('versionCode', '版本号', keyboard: TextInputType.number,
              validator: (text) {
            final number = int.tryParse(text ?? '');
            return number == null || number <= 0 || number > 2147483647
                ? '请输入有效的正整数版本号'
                : null;
          })
        ]),
        card('脚本和加密', [
          textField('main', '入口脚本',
              helper: '相对于项目目录的 JS/MJS 文件路径',
              validator: (text) => relativePath(text, script: true),
              suffix: IconButton(
                  tooltip: '选择入口脚本',
                  onPressed: busy ? null : chooseMain,
                  icon: const Icon(Icons.folder_open_outlined))),
          // task-115：UI 脚本的只读提示（不校验、不写回、不改打包行为）
          const Padding(
              padding: EdgeInsets.only(bottom: 8),
              child: Text(
                  'UI 脚本（含 ui.layout）在打包版里由宿主 Activity 运行；纯 auto 脚本无界面',
                  key: ValueKey('project-ui-script-note'),
                  style: TextStyle(fontSize: 12))),
          DropdownButtonFormField<int>(
              isExpanded: true,
              key: const ValueKey('project-encryptLevel'),
              initialValue: [0, 1, 2, 3].contains(encryptLevel) ? encryptLevel : null,
              borderRadius: const BorderRadius.all(
                  Radius.circular(GlassStyle.panelRadius)),
              dropdownColor: GlassStyle.panelColor(
                  Theme.of(context).brightness == Brightness.dark),
              decoration: const InputDecoration(
                  labelText: '脚本加密等级', isDense: true),
              items: [0, 1, 2, 3]
                  .map((level) => DropdownMenuItem<int>(
                      value: level,
                      // task-128：口径同步到 **v2 = AES-256-GCM**（W1 task-126 已定稿）：真 256 位密钥
                      // （SHA-256(...) 的 hex 再解码成 32 字节）、每个文件随机 12 字节 GCM IV、AAD = 头部前 12 字节、
                      // 16 字节 tag（篡改必失败）；密钥材料含签名证书指纹 ⇒ 绑定签名证书。
                      // UI **只给一句算法口径**（GCM + 绑定证书）：不暴露 native/JVM 走哪条路、不写死字节数 ✓。
                      // 历史口径（task-124 落过的 CBC，以及更早的「离线加密」）已作废：
                      // 密钥/IV 由「包名 + 随机盐 + 签名证书指纹」派生 ⇒ **绑定签名证书**（换证书重签解不开）。
                      // level 3(Snapshot) 仍被 ScriptProtection.normalize 的 min(level, MAX_LEVEL=2) 夹到 2，
                      // 所以文案保留该项但**写清为什么**（不做「看似可选其实等价」的静默）。
                      child: Text(const [
                        '不加密（用 SJBC 容器时推荐：容器自带加密）',
                        '加密（AES-256-GCM，绑定签名证书）',
                        '编译并加密（AES-256-GCM，绑定签名证书）',
                        'Snapshot（引擎当前最高等级为 2：按「编译并加密」处理）'
                      ][level])))
                  .toList(),
              validator: (level) => level == null ? '请选择 0 到 3 的加密等级' : null,
              onChanged: busy
                  ? null
                  : (level) {
                      if (level != null) setState(() => encryptLevel = level);
                    }),
          const SizedBox(height: 8),
          if (![0, 1, 2, 3].contains(encryptLevel))
            Padding(
                padding: const EdgeInsets.only(bottom: 8),
                child: Text(
                    '当前配置的加密等级为 $encryptLevel。本地页面仅支持 0 到 3；请选择支持的等级后再保存。',
                    style: TextStyle(
                        fontSize: 12,
                        color: Theme.of(context).colorScheme.error))),
          const Text(
              '由本机打包引擎处理所选等级，结果以实际日志和生成文件为准。'
              '用 SJBC 容器时建议选「不加密」：.sjbc 自带 AES-256-GCM + HKDF 双层加密，再套一层不会更安全，只会多一层开销；'
              '其余等级仍可选，表示在容器之外再套一层。',
              style: TextStyle(fontSize: 12)),
          // task-124：旧方案（无随机盐/未绑定证书）运行端已不支持 —— 只读短提示，不弹窗
          const Text('旧产物（无随机盐、未绑定签名证书）无法在本版运行，需用本版重新打包。',
              key: ValueKey('project-encryptLevel-legacy-note'),
              style: TextStyle(fontSize: 12)),
          const SizedBox(height: 14),
          textField('icon', '应用图标',
              helper: '项目内的图片相对路径；留空使用默认图标',
              validator: (text) => relativePath(text, optional: true),
              suffix: IconButton(
                  tooltip: '选择应用图标',
                  onPressed: busy || running ? null : chooseIcon,
                  icon: const Icon(Icons.image_outlined)))
        ]),
        card('运行库与资源', [
          featureChoice('runtimeModules', '运行库打包方式', {
            'auto': '按入口与模块自动精简',
            'full': '保留运行库，适合动态加载脚本'
          }),
          featureChoice('nodejs', 'Node.js 运行库', {
            'auto': '自动按项目决定',
            'enabled': '包含 Node.js 运行库',
            'disabled': '不包含 Node.js 运行库'
          }),
          featureChoice('builtInOCR', '内置 OCR', {
            'disabled': '关闭 OCR',
            'without-models': '包含 OCR 引擎，不带模型',
            'with-default-models': '包含默认模型',
            'with-slim-models': '包含精简模型',
            'with-models': '包含默认和精简模型'
          }),
          CheckboxListTile(
              key: const ValueKey('project-continuation'),
              contentPadding: EdgeInsets.zero,
              title: const Text('Rhino Continuation 支持'),
              subtitle: const Text('供使用 Continuation 的脚本使用'),
              value: continuation,
              onChanged: busy
                  ? null
                  : (value) => setState(() => continuation = value == true)),
          textField('useFeatures', '其他脚本功能',
              helper: '每行一个功能名称，保留项目已有功能', maxLines: 3),
          textField('assets', '打包资源', helper: '每行一个项目内的文件或目录相对路径', maxLines: 3,
              validator: (value) {
            for (final path in lines(value ?? '')) {
              final failure = relativePath(path);
              if (failure != null) return failure;
            }
            return null;
          }),
          // task-86：SJBC 资源**只读**展示（有 sjbc 字段才显示；不可编辑，真值在 project.json）
          // Lead 修正：sjbc 在 loaded['config']['sjbc'] 下（见 sjbcConfig()），不是 loaded['sjbc']。
          if (sjbcConfig() != null) sjbcRow(),
          Row(children: [
            const Expanded(child: Text('打包组件')),
            TextButton.icon(
                onPressed: busy ? null : addPlugin,
                icon: const Icon(Icons.add, size: 18),
                label: const Text('添加'))
          ]),
          SwitchListTile(
              key: const ValueKey('project-auto-components'),
              contentPadding: EdgeInsets.zero,
              title: const Text('从入口自动识别组件'),
              subtitle: Text(explicitComponents == null
                  ? '合并代码引用和手动添加的组件，缺少的官方组件在编译时下载。'
                  : '只包含下方指定的文件组件。重新开启将恢复自动识别和原插件声明。'),
              value: explicitComponents == null,
              onChanged: busy ? null : (enabled) => setState(() {
                explicitComponents = enabled ? null : selectedComponents.toList();
              })),
          if (explicitComponents != null) ...[
            for (final id in explicitComponents!)
              ListTile(contentPadding: EdgeInsets.zero, title: Text(id),
                  trailing: IconButton(
                      tooltip: '移除组件 $id',
                      icon: const Icon(Icons.close),
                      onPressed: busy ? null : () => setState(() =>
                          explicitComponents = [...explicitComponents!]..remove(id)))),
            if (explicitComponents!.isEmpty) const Text('不额外打包文件组件'),
          ] else ...[
          if (plugins.isEmpty)
            const Align(
                alignment: Alignment.centerLeft,
                child: Text('未手动添加组件', style: TextStyle(fontSize: 12))),
          ...plugins.keys.map((name) => ListTile(
              contentPadding: EdgeInsets.zero,
              title: Text(name),
              trailing: IconButton(
                  tooltip: '移除组件 $name',
                  icon: const Icon(Icons.close),
                  onPressed: busy
                      ? null
                      : () => setState(
                          () => plugins = {...plugins}..remove(name))))),
          ],
          const Text('组件经校验后随 APK 分发。第三方插件、动态引用和外部文件请另行核对。',
              style: TextStyle(fontSize: 12))
        ]),
        card('打包优化', [
          ...{
            'unusedResources': '移除未使用资源',
            'removeOpenCv': '移除 OpenCV',
            // task-103：与 removeOpenCv 同一套 optimization 读写路径；默认不勾（键不在 map 里 ⇒ 不写回）
            'removeOcr': '移除内建 OCR',
            'removeAccessibilityService': '移除无障碍服务',
            'obfuscateComponents': '混淆 Android 组件名'
          }.entries.map((entry) => CheckboxListTile(
              key: ValueKey('project-optimization-${entry.key}'),
              contentPadding: EdgeInsets.zero,
              title: Text(entry.value),
              value: optimization[entry.key] == true,
              onChanged: busy
                  ? null
                  : (value) => setState(() {
                        final next = {...optimization};
                        if (entry.key == 'removeOcr' && value != true) {
                          // task-108：取消勾选 = **删键** ⇒ 保存后 project.json 不会留下 removeOcr（回到「没有该键」的默认态）
                          next.remove('removeOcr');
                        } else {
                          next[entry.key] = value == true;
                        }
                        optimization = next;
                      }))),
          const Text(
              '自动精简会按入口和引用的脚本选择运行库。QuickJS 原生桥依赖 OpenCV。'
              '手动移除 OCR 或无障碍服务后，对应功能将不可用。',
              style: TextStyle(fontSize: 12))
        ]),
        card('架构与权限', [
          Text(abiHelper, style: const TextStyle(fontSize: 12)),
          const SizedBox(height: 14),
          DropdownButtonFormField<String>(
              isExpanded: true,
              key: const ValueKey('project-abi'),
              initialValue: abiChoice,
              borderRadius: const BorderRadius.all(
                  Radius.circular(GlassStyle.panelRadius)),
              dropdownColor: GlassStyle.panelColor(
                  Theme.of(context).brightness == Brightness.dark),
              decoration: const InputDecoration(
                  labelText: 'ABI 架构', isDense: true),
              items: abiLabels.entries
                  .map((entry) => DropdownMenuItem<String>(
                      value: entry.key,
                      enabled: entry.key == 'all' ||
                          abiInfo('shipped').isEmpty ||
                          abiInfo('shipped').contains(entry.key),
                      child: Text(entry.value, maxLines: 1, overflow: TextOverflow.ellipsis)))
                  .toList(),
              validator: (choice) => choice == null
                  ? '请选择 ABI 架构'
                  : (choice != 'all' && unavailableAbis.isNotEmpty)
                      ? '本机模板不包含此架构'
                      : null,
              onChanged: busy
                  ? null
                  : (choice) {
                      if (choice != null)
                        setState(() =>
                            abis = List<String>.from(abiChoices[choice]!));
                    }),
          const SizedBox(height: 10),
          if (abiChoice == null)
            Padding(
                padding: const EdgeInsets.only(bottom: 8),
                child: Text(
                    '当前配置的 ABI 为 ${abis.join('、')}。本地页面仅支持 arm64-v8a、armeabi-v7a；请重新选择后再保存。',
                    style: TextStyle(
                        fontSize: 12,
                        color: Theme.of(context).colorScheme.error))),
          if (unavailableAbis.isNotEmpty)
            Padding(
                padding: const EdgeInsets.only(bottom: 8),
                child: Text(
                    '本机运行库不包含 ${unavailableAbis.join('、')}，只打包该架构会没有本地库，请改选已包含的架构。',
                    style: TextStyle(
                        fontSize: 12,
                        color: Theme.of(context).colorScheme.error))),
          Row(children: [
            const Expanded(child: Text('权限', style: TextStyle(fontSize: 16))),
            TextButton(
                onPressed: busy
                    ? null
                    : () => setState(() => permissions =
                        permissionOptions.keys.toSet().union(permissions)),
                child: const Text('全选常用')),
            TextButton(
                onPressed: busy
                    ? null
                    : () => setState(() => permissions = permissions
                        .where((name) => !permissionOptions.containsKey(name))
                        .toSet()),
                child: const Text('清空'))
          ]),
          ...permissionOptions.entries.map((entry) => CheckboxListTile(
              key: ValueKey('project-permission-${entry.key}'),
              contentPadding: EdgeInsets.zero,
              dense: true,
              visualDensity: VisualDensity.compact,
              controlAffinity: ListTileControlAffinity.leading,
              title: Text(entry.value, style: const TextStyle(fontSize: 14)),
              value: permissions.contains(entry.key),
              onChanged: busy
                  ? null
                  : (checked) => setState(() {
                        if (checked == true)
                          permissions.add(entry.key);
                        else {
                          permissions.remove(entry.key);
                          startupPermissions.remove(entry.key);
                        }
                      }))),
          if (extraPermissions.isNotEmpty)
            Padding(
                padding: const EdgeInsets.only(top: 6),
                child: Text(
                    '项目已有的 ${extraPermissions.length} 项权限不在列表中，会原样保留：${extraPermissions.join('、')}',
                    style: const TextStyle(fontSize: 12))),
          ExpansionTile(
              key: const PageStorageKey('project-startup-permissions'),
              tilePadding: EdgeInsets.zero,
              title: Text('启动时申请权限（${startupPermissions.length} 项）'),
              children: [
                ...permissionOptions.entries.map((entry) => CheckboxListTile(
                    key: ValueKey('project-startup-permission-${entry.key}'),
                    contentPadding: EdgeInsets.zero,
                    dense: true,
                    controlAffinity: ListTileControlAffinity.leading,
                    title:
                        Text(entry.value, style: const TextStyle(fontSize: 14)),
                    value: startupPermissions.contains(entry.key),
                    onChanged: busy
                        ? null
                        : (checked) => setState(() {
                              if (checked == true) {
                                startupPermissions.add(entry.key);
                                permissions.add(entry.key);
                              } else {
                                startupPermissions.remove(entry.key);
                              }
                            }))),
                ...startupPermissions
                    .where((name) => !permissionOptions.containsKey(name))
                    .map((name) => CheckboxListTile(
                        contentPadding: EdgeInsets.zero,
                        title: Text(name),
                        value: true,
                        onChanged: busy
                            ? null
                            : (_) => setState(
                                () => startupPermissions.remove(name))))
              ]),
          const Text('启动时申请的权限会同时加入应用权限。特殊权限的授权页面由运行引擎处理。',
              style: TextStyle(fontSize: 12))
        ]),
        card('应用签名', [
          Text(
              customSignature
                  ? '签名文件：${selectedSigning['keystore']}'
                  : '使用内置签名',
              style: const TextStyle(fontSize: 12)),
          Wrap(spacing: 4, children: [
            TextButton.icon(
                onPressed: busy || running ? null : chooseSigning,
                icon: const Icon(Icons.folder_open, size: 18),
                label: const Text('选择签名')),
            TextButton.icon(
                onPressed: busy || running ? null : importSigning,
                icon: const Icon(Icons.file_download_outlined, size: 18),
                label: const Text('导入 JKS')),
            TextButton.icon(
                onPressed: busy || running ? null : createSigning,
                icon: const Icon(Icons.add, size: 18),
                label: const Text('新建签名')),
            if (customSignature)
              TextButton(
                  onPressed: busy || running
                      ? null
                      : () => setState(() {
                            selectedSigning = {
                              'keystore': '',
                              'alias': '',
                              'uuid': ''
                            };
                            fields['signingAlias']!.clear();
                            fields['signingPassword']!.clear();
                            fields['signingAliasPassword']!.clear();
                            clearSigning = true;
                          }),
                  child: const Text('使用内置签名'))
          ]),
          const SizedBox(height: 14),
          if (customSignature)
            textField('signingAlias', '密钥别名',
                validator: (value) =>
                    customSignature && (value?.isEmpty ?? true)
                        ? '请选择密钥别名'
                        : null),
          textField('signingPassword', '签名密码',
              obscure: true,
              enabled: customSignature && !busy,
              helper: hasSavedSigningPassword
                  ? '已保存签名密码；这里留空表示沿用已保存的密码'
                  : '使用项目自定义签名打包时必填'),
          textField('signingAliasPassword', '别名密码（可选）',
              obscure: true,
              enabled: customSignature && !busy,
              helper: '留空时与签名密码相同'),
          Row(children: [
            Expanded(
                child: Text(
                    clearSigning
                        ? '已标记清除，保存配置后生效'
                        : hasSavedSigningPassword
                            ? '已保存签名密码（不回显明文）'
                            : '尚未保存签名密码',
                    style: const TextStyle(fontSize: 12))),
            if (hasSavedSigningPassword)
              TextButton(
                  onPressed: busy || clearSigning ? null : clearSigningPassword,
                  child: const Text('清除已保存密码'))
          ]),
          const Text('密码保存在应用私有目录，不写入项目目录里的 project.json，也不会回显到本页；打包时传给本机签名步骤。',
              style: TextStyle(fontSize: 12))
        ]),
        card('启动界面', [
          SwitchListTile(
              key: const ValueKey('project-displaySplash'),
              contentPadding: EdgeInsets.zero,
              title: const Text('显示启动页'),
              value: displaySplash,
              onChanged: busy
                  ? null
                  : (value) => setState(() => displaySplash = value)),
          textField('splashText', '启动页文字'),
          SwitchListTile(
              key: const ValueKey('project-hideLogs'),
              contentPadding: EdgeInsets.zero,
              title: const Text('隐藏运行日志'),
              value: hideLogs,
              onChanged:
                  busy ? null : (value) => setState(() => hideLogs = value)),
          SwitchListTile(
              key: const ValueKey('project-logBridge'),
              contentPadding: EdgeInsets.zero,
              title: const Text('VSCode 日志'),
              subtitle: const Text(
                  '打包版允许 VSCode 查看脚本日志（仅日志，默认关闭；打开后打包版会在 9317 端口提供只读日志通道）',
                  style: TextStyle(fontSize: 12)),
              value: logBridge,
              onChanged:
                  busy ? null : (value) => setState(() => logBridge = value)),
          SwitchListTile(
              key: const ValueKey('project-stableMode'),
              contentPadding: EdgeInsets.zero,
              title: const Text('稳定模式'),
              value: stableMode,
              onChanged:
                  busy ? null : (value) => setState(() => stableMode = value))
        ])
      ]));

  Widget buildFooter() {
    final label = editingConfiguration
        ? (saving ? '正在保存…' : '保存配置')
        : switch ((submitting, running, job?['status'])) {
            (true, _, _) => '正在提交…',
            (_, true, _) => '正在编译…',
            (_, _, 'failed') => '重新编译',
            _ => '编译 APK',
          };
    return SafeArea(
      top: false,
      child: GlassSurface(
        radius: 0,
        blur: false,
        padding: const EdgeInsets.symmetric(horizontal: 16, vertical: 12),
        child: SizedBox(
          width: double.infinity,
          child: ElevatedButton.icon(
            icon: Icon(editingConfiguration ? Icons.save_outlined : Icons.android_rounded, size: 19),
            style: ElevatedButton.styleFrom(
              elevation: 0,
              minimumSize: const Size(0, 48),
              shape: RoundedRectangleBorder(borderRadius: BorderRadius.circular(13)),
            ),
            onPressed: busy || running ? null : (editingConfiguration ? save : buildProject),
            label: Text(label),
          ),
        ),
      ),
    );
  }

  @override
  Widget build(BuildContext context) {
    final scheme = Theme.of(context).colorScheme;
    final toolsNote = loaded?['buildToolsNote']?.toString().trim() ?? '';
    return GlassBackground(
      child: PopScope(
        canPop: !busy && !editingConfiguration && !leaving && !dirty,
        onPopInvokedWithResult: (didPop, _) {
          if (!didPop) unawaited(back());
        },
        child: Scaffold(
          backgroundColor: scheme.surfaceContainerLowest,
          appBar: AppBar(
            foregroundColor: scheme.onSurface,
            systemOverlayStyle: utilitySystemBars(context),
            leading: BackButton(onPressed: back),
            title: Text(editingConfiguration ? '项目配置' : '项目编译', style: const TextStyle(fontSize: 18)),
            actions: [
              ActionIcon(tooltip: '重新读取工程', onPressed: busy ? null : reload, icon: const Icon(Icons.refresh)),
            ],
          ),
          body: loaded == null && loading
              ? const Center(child: CircularProgressIndicator())
              : Align(
                  alignment: Alignment.topCenter,
                  child: ConstrainedBox(
                    constraints: const BoxConstraints(maxWidth: 760),
                    child: ListView(
                      key: PageStorageKey(editingConfiguration ? 'project-configuration' : 'project-compile'),
                      padding: const EdgeInsets.fromLTRB(16, 8, 16, 24),
                      children: [
                        if (loaded != null && !editingConfiguration) projectOverview(),
                        if (nativeBridge?['detected'] == true)
                          card('第三方 native 库提示', [
                            Text(
                              nativeBridge?['message']?.toString() ?? '检测到第三方 native 库，打包产物可能需 :script 运行时支持。',
                              key: const ValueKey('project-native-bridge'),
                              style: TextStyle(color: scheme.error),
                            ),
                            const SizedBox(height: 8),
                          ]),
                        if (error != null)
                          card('操作未完成', [
                            SelectableText(error!, key: const ValueKey('project-error'), style: TextStyle(color: scheme.error)),
                            if (editingConfiguration) ...[
                              const SizedBox(height: 8),
                              const Text('草稿会保留。若配置已被其他编辑器修改，请先核对，再确认重新读取。', style: TextStyle(fontSize: 12)),
                            ],
                            Align(
                              alignment: Alignment.centerLeft,
                              child: TextButton(onPressed: busy ? null : reload, child: const Text('重新读取工程')),
                            ),
                          ]),
                        if (editingConfiguration)
                          configuration()
                        else ...[
                          if (loaded != null && nativeProject)
                            card('编译环境', [
                              if (toolsNote.isNotEmpty) Text(toolsNote),
                              TextButton.icon(
                                onPressed: busy ? null : () => Navigator.of(context).push(
                                  MaterialPageRoute<void>(builder: (_) => const AndroidToolchainPage()),
                                ),
                                icon: const Icon(Icons.construction_outlined, size: 18),
                                label: const Text('管理工具链'),
                              ),
                            ]),
                          if (loaded != null && !nativeProject)
                            Align(
                              alignment: Alignment.centerLeft,
                              child: TextButton.icon(
                                onPressed: busy ? null : () => setState(() => editingConfiguration = true),
                                icon: const Icon(Icons.tune, size: 18),
                                label: const Text('项目配置'),
                              ),
                            ),
                          buildStatus(),
                        ],
                        if (loading) const LinearProgressIndicator(),
                      ],
                    ),
                  ),
                ),
          bottomNavigationBar: loaded == null ? null : buildFooter(),
        ),
      ),
    );
  }
}
