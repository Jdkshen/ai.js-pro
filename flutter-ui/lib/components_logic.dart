// 「组件管理」页的纯逻辑（task-145 / T2）。
//
// 为什么要单独一个文件：页面（lib/components_page.dart）是 `part of 'main.dart'` 的，
// 没法被 test/ 直接 import；把「解析 / 文案 / 开关映射」这些**不依赖 Widget** 的规则放在这里，
// 就能在 test/components_page_test.dart 里直接断言「给定桥回包 ⇒ 期望文案/按钮」（不用起界面）。
//
// 数据来源：宿主桥 componentsList / componentsTrim（apps/app/src/flutterpoc/.../ComponentsBridge.java）。
// 字段含义见该文件类注释；这里只做展示层映射，**不自己造数**。
//
// task-154 追加：**文件形态组件**（可选下载的 zip 组件）三个桥的纯逻辑 ——
//   · componentsFileList     → FileComponentSnapshot / FileComponentEntry（状态/版本/目录/大小/未装点名原因）
//   · componentsFileInstall  → FileInstallResult（成功摘要 / 失败原因+hint / warnings 原样带出）
//   · componentsFileDeactivate → FileDeactivateResult（停用仅删 active，文件删除另走 remove）
// 分工：安装事实只由宿主给（本文件不扫目录、不猜版本）；未装原因必须带 [CODE] 点名；
// 路径校验是**页面早提示**（最终白名单在宿主桥，两边都做不算重复）。
import 'plugin_logic.dart' show sizeTextOf;

/// File component names and known script aliases participate in the same search.
bool matchesComponentQuery(String query, Iterable<Object?> values) {
  final keyword = query.trim().toLowerCase();
  return keyword.isEmpty || values.join(' ').toLowerCase().contains(keyword);
}

String fileComponentNameForId(String id, {String fallback = ''}) {
  switch (id.toLowerCase()) {
    case 'ocr': return 'OCR 组件';
    case 'apkbuilder':
    case 'apkbuild':
    case 'apk-build': return '打包组件';
    case 'apk-template': return 'APK 运行时模板';
    case 'yolo-sample': return 'YOLO 示例模型';
    case 'xiangqi': return '象棋组件';
    case 'ffmpeg': return 'FFmpeg 音视频组件';
    case 'privilege-adb': return '内置 ADB 组件';
    default: return fallback.isEmpty ? id : fallback;
  }
}

String unifiedComponentName(FileComponentEntry item) =>
    fileComponentNameForId(item.id, fallback: item.displayName);

String fileComponentSearchAliases(String id) {
  switch (id.toLowerCase()) {
    case 'ocr': return r'$ocr org.autojs.autojspro.plugin.ocr 文字识别';
    case 'apkbuilder':
    case 'apkbuild':
    case 'apk-build': return 'com.jdkshen.apkbuilder.plugin 打包 SDK';
    case 'apk-template': return '打包模板 独立 APK 编译 template.apk Rhino QuickJS Node.js';
    case 'yolo-sample': return 'QuickJS 目标检测 图像识别 ONNX yolo26_160.onnx DNN';
    case 'xiangqi': return r'$pikafish com.jdkshen.xiangqi.plugin 象棋识别';
    case 'ffmpeg': return 'org.autojs.plugin.ffmpeg 音频 视频 转码 处理';
    default: return '';
  }
}

String fileComponentSummaryMeta(FileComponentEntry item) => [
  if (item.version.isNotEmpty) '版本 ' + item.version,
  if (item.sizeBytes > 0) sizeTextOf(item.sizeBytes),
].join(' · ');

bool fileComponentHasDownloadError(AutoProvisionStatus? status) =>
    status != null && !status.isBusy &&
        (status.code.isNotEmpty || status.state == provisionStateFailed || status.isTransientFailure);

/// Show extra guidance only when it adds to the card's status badge.
String fileComponentSummaryHint(FileComponentEntry item, AutoProvisionStatus? status) {
  if (status?.isBusy == true) {
    if (status!.state == provisionStateInstalling) return '正在校验并安装组件包。';
    if (status.stage == provisionStageCatalog) return '正在读取下载源，请稍候。';
    return '正在下载 · ' + provisionProgressText(status);
  }
  if (fileComponentHasDownloadError(status)) {
    switch (status!.code.replaceAll(RegExp(r'[\[\]]'), '').trim()) {
      case 'CATALOG_MISSING_COMPONENT':
        return '下载源暂未提供此组件，可更新来源或从 ZIP 安装。';
      case 'CATALOG_FETCH_FAILED':
        return '读取下载源失败，请检查网络后重试。';
      case 'DOWNLOAD_SHA_MISMATCH':
      case 'INSTALL_HASH_MISMATCH':
        return '组件包校验失败，请查看详情后重新获取。';
      default:
        return '下载未成功，请展开技术详情查看原因。';
    }
  }
  if (item.hasPendingUpgrade) return '新版本已下载，重启 App 后生效。';
  if (item.template?['declaredPresent'] == true && item.template?['present'] != true)
    return '打包模板不完整，请重新安装组件包。';
  if (!item.installed && fileComponentReasonCode(item) != '[COMPONENT_NOT_INSTALLED]')
    return '组件尚未就绪，请展开技术详情查看原因。';
  if (status?.warnings.isNotEmpty == true && item.installed) return '组件已就绪，安装提示可在详情查看。';
  switch (item.id) {
    case 'apk-template':
      return item.installed
          ? '三引擎共用本地模板，可离线打包独立 APK。'
          : '首次打包独立 APK 时自动下载，也可提前下载供离线使用。';
    case 'yolo-sample':
      return item.installed
          ? 'QuickJS 目标检测示例可离线读取此模型。'
          : '首次运行 QuickJS 目标检测示例时自动下载。';
    case 'ffmpeg':
      return item.installed
          ? '脚本可通过 org.autojs.plugin.ffmpeg 调用音视频处理功能。'
          : '按需下载音视频处理组件，无需另装插件 APK。';
    case 'apkbuilder':
      return '提供打包 SDK。仅需生成独立 APK 时，可用「APK 运行时模板」。';
  }
  if (!item.installed) return '可下载组件包，或从 ZIP 文件安装。';
  return '';
}

/// 一个组件（= 打包链路里真实存在的一样东西：内建 OCR / OpenCV / Node 运行时 / 运行时模板）。
class ComponentEntry {
  const ComponentEntry({
    required this.id,
    required this.name,
    required this.desc,
    required this.pathPattern,
    required this.sizeBytes,
    required this.compressedBytes,
    required this.entries,
    required this.installed,
    required this.trimmed,
    required this.removable,
    required this.readOnly,
    required this.presentOnDevice,
    required this.toggleKey,
    required this.stateSource,
    this.note = '',
    this.sizeMiB = 0,
    this.sampleEntries = const <String>[],
  });

  final String id;
  final String name;
  final String desc;

  /// 判据（人可读）：哪些条目被算进这个组件，便于用户/开发者核对。
  final String pathPattern;

  /// 未压缩字节（unzip -l 的 size 列口径）。
  final int sizeBytes;

  /// 压缩后字节（≈ 它在本机 APK 里实际占多少）。
  final int compressedBytes;
  final int entries;

  /// 按当前工程配置，该组件**会随打包产物一起带上**。
  final bool installed;

  /// 显式镜像：是否已被裁剪（= !installed）。
  final bool trimmed;

  /// 是否有可写的裁剪开关（模板是只读项；未指定工程时也为 false）。
  final bool removable;

  /// 只读展示项（目前只有「运行时模板」）：**永远**没有操作按钮，与"未指定工程"区分开。
  final bool readOnly;

  /// 本机 App 里真的有这些资产（sizeBytes > 0）。
  final bool presentOnDevice;
  final String toggleKey;

  /// project（读自 project.json）/ default（未指定工程，按默认口径）。
  final String stateSource;
  final String note;
  final double sizeMiB;
  final List<String> sampleEntries;

  static ComponentEntry fromJson(Map<String, dynamic> json) {
    return ComponentEntry(
      id: _text(json, 'id'),
      name: _text(json, 'name'),
      desc: _text(json, 'desc'),
      pathPattern: _text(json, 'pathPattern'),
      sizeBytes: _int(json, 'sizeBytes'),
      compressedBytes: _int(json, 'compressedBytes'),
      entries: _int(json, 'entries'),
      installed: json['installed'] == true,
      trimmed: json['trimmed'] == true,
      removable: json['removable'] == true,
      readOnly: json['readOnly'] == true,
      presentOnDevice: json['presentOnDevice'] == true,
      toggleKey: _text(json, 'toggleKey'),
      stateSource: _text(json, 'stateSource', 'default'),
      note: _text(json, 'note'),
      sizeMiB: json['sizeMiB'] is num ? (json['sizeMiB'] as num).toDouble() : 0,
      sampleEntries: json['sampleEntries'] is List
          ? List<String>.from(
              (json['sampleEntries'] as List).map((value) => value.toString()),
            )
          : const <String>[],
    );
  }
}

/// componentsList 的整包结果（页面只读它）。
class ComponentSnapshot {
  const ComponentSnapshot({
    this.projectPath = '',
    this.projectName = '',
    this.readOnlyReason = '',
    this.revision = '',
    this.hostApk = '',
    this.sizeNote = '',
    this.hasProject = false,
    this.writable = false,
    this.hostApkBytes = 0,
    this.items = const <ComponentEntry>[],
  });

  final String projectPath;
  final String projectName;
  final String readOnlyReason;
  final String revision;
  final String hostApk;
  final String sizeNote;
  final bool hasProject;
  final bool writable;
  final int hostApkBytes;
  final List<ComponentEntry> items;

  static ComponentSnapshot fromJson(Map<String, dynamic> json) {
    final rawItems = json['items'];
    return ComponentSnapshot(
      projectPath: _text(json, 'projectPath'),
      projectName: _text(json, 'projectName'),
      readOnlyReason: _text(json, 'readOnlyReason'),
      revision: _text(json, 'revision'),
      hostApk: _text(json, 'hostApk'),
      sizeNote: _text(json, 'sizeNote'),
      hasProject: json['hasProject'] == true,
      writable: json['writable'] == true,
      hostApkBytes: _int(json, 'hostApkBytes'),
      items: rawItems is List
          ? rawItems
                .whereType<Map>()
                .map(
                  (value) =>
                      ComponentEntry.fromJson(Map<String, dynamic>.from(value)),
                )
                .toList()
          : const <ComponentEntry>[],
    );
  }

  /// 当前会随包、且本机真有资产的那些组件的未压缩合计。
  int get packedBytes => items
      .where((item) => item.installed && item.presentOnDevice)
      .fold<int>(0, (sum, item) => sum + item.sizeBytes);

  /// 已被裁剪掉的组件的未压缩合计（用来回答「我砍掉多少」）。
  int get trimmedBytes => items
      .where((item) => item.trimmed && item.presentOnDevice)
      .fold<int>(0, (sum, item) => sum + item.sizeBytes);

  ComponentEntry? itemOf(String id) {
    for (final item in items) {
      if (item.id == id) return item;
    }
    return null;
  }
}

/// 体积文案：未压缩（与打包页同口径）+ 本机 APK 内实际占用。
String componentSizeText(ComponentEntry item) {
  final uncompressed = sizeTextOf(item.sizeBytes);
  final compressed = sizeTextOf(item.compressedBytes);
  if (uncompressed.isEmpty && compressed.isEmpty) return '0 B';
  if (uncompressed.isEmpty) return compressed + '（APK 内）';
  if (compressed.isEmpty) return uncompressed + '（未压缩）';
  return uncompressed + '（未压缩）· ' + compressed + '（APK 内）';
}

/// 状态徽标文案（四态：只读 / 未指定工程 / 已裁剪 / 随包）。
String componentStateLabel(ComponentEntry item) {
  if (item.readOnly) return '只读';
  if (item.stateSource == 'default') return '随包 · 只读';
  return item.trimmed ? '已裁剪' : '随包';
}

/// Keep the choice-facing description readable; raw host descriptions remain in details.
String componentDescriptionText(ComponentEntry item) {
  switch (item.id) {
    case 'ocr':
      return '文字识别模型与原生库。裁剪后，打包产物无法使用内建 OCR。';
    case 'opencv':
      return '图像处理能力。裁剪会影响依赖 OpenCV 的引擎和组件。';
    case 'nodejs':
      return 'Node.js 脚本运行环境。裁剪后，打包产物无法运行 Node 脚本。';
    case 'template':
      return item.presentOnDevice
          ? '用于生成打包产物的运行时骨架，暂不支持裁剪。'
          : '本机安装包未内置模板，可在组件页下载「APK 运行时模板」。';
    default:
      return item.desc;
  }
}

/// 操作按钮文案（与 [componentStateLabel] 反着来）。
String componentActionLabel(ComponentEntry item) {
  if (item.readOnly) return '只读';
  if (!item.removable) return '需选工程';
  return item.trimmed ? '恢复随包' : '移除（不随包）';
}

/// componentsTrim 的参数（**唯一构造点**：路径/id/目标状态/revision 一起走）。
Map<String, dynamic> trimArguments({
  required String projectPath,
  required ComponentEntry item,
  required bool enabled,
  String revision = '',
}) {
  final args = <String, dynamic>{
    'path': projectPath,
    'id': item.id,
    'enabled': enabled,
  };
  if (revision.isNotEmpty) args['revision'] = revision;
  return args;
}

/// 「选择工程」用的目录查询参数（复用既有 list 桥：它已经返回 project=true 的目录）。
const Map<String, dynamic> projectListArguments = <String, dynamic>{
  'owner': 'scripts',
  'recursive': true,
};

/// 从 list 桥的条目里挑出工程目录（端点目录带 project.json ⇒ 宿主给 project=true）。
List<Map<String, dynamic>> projectCandidatesOf(Object? listing) {
  final result = <Map<String, dynamic>>[];
  if (listing is! List) return result;
  for (final value in listing) {
    if (value is! Map) continue;
    final item = Map<String, dynamic>.from(value);
    if (item['project'] != true) continue;
    final path = _text(item, 'path');
    if (path.isEmpty) continue;
    result.add(<String, dynamic>{
      'path': path,
      'name': _text(item, 'name', path),
    });
  }
  result.sort(
    (a, b) => (a['name'] as String).toLowerCase().compareTo(
      (b['name'] as String).toLowerCase(),
    ),
  );
  return result;
}

// ===========================================================================
// 文件形态组件（task-154）：componentsFileList / componentsFileInstall /
// componentsFileDeactivate 三个桥的纯逻辑映射。
//
// 契约（w16 钉死，见 ComponentsBridge.java；改字段先改那边再改这里）：
//   · componentsFileList → {root, deviceAbi, exists, measuredAt, items[], components[](别名),
//                            problems[], ignored[], installedIds[]}
//   · componentsFileInstall {zipPath, id(可空), replace} →
//       成功 {ok:true, id, name, version, versionCode, abi, files, shaVerified, replaced,
//             elapsedMs, warnings[], dir, list{同 FileList 形状}}
//       失败 {ok:false, code, error, hint, list{}}  ← **失败不抛异常**，靠 data.ok 判
//   · componentsFileDeactivate {id} →
//       成功 {ok:true, id, removed, note, list} / 失败 {ok:false, code, error, hint, list}
//
// 三条硬规矩（页面照这个显示，不许改写）：
//   1) 安装事实只由宿主给（版本/目录/大小/是否 active），本文件不扫目录、不猜；
//   2) 未装原因必须**点名**（[COMPONENT_NOT_INSTALLED] 等 code），不许只写「不可用」；
//   3) 0 条 SHA-256 校验不许显示成「已校验」（shaVerified=0 时只写文件数）。
// ===========================================================================

/// 一条「文件形态组件」（componentsFileList 的 items[]）。
class FileComponentEntry {
  const FileComponentEntry({
    required this.id,
    this.name = '',
    this.version = '',
    this.versionCode = 0,
    this.installed = false,
    this.active = '',
    this.dir = '',
    this.versionDir = '',
    this.sizeBytes = 0,
    this.totalBytes = 0,
    this.files = -1,
    this.abi = '',
    this.versions = 0,
    this.versionNames = const <String>[],
    this.newestVersion = '',
    this.pendingUpgrade = '',
    this.lastError = '',
    this.readyRaw = '',
    this.note = '',
    this.template,
    this.localFilesPresent,
  });

  final String id;

  /// 可读名（component.json 的 displayName；缺省 = id）。
  final String name;

  /// 生效版本；未装时是空串（**键仍在**，不是缺字段）。
  final String version;
  final int versionCode;

  /// 宿主判定「当前生效」= id/active 能读出且该版本目录是 READY。
  final bool installed;

  /// id/active 原文（空串 = 没有该标记）。
  final String active;

  /// 已装 ⇒ 生效版本目录；未装 ⇒ 组件 id 目录。
  final String dir;

  /// 已装 ⇒ 生效版本目录；未装 ⇒ 空串。
  final String versionDir;

  /// 已装 ⇒ 生效版本目录内文件总字节；未装 ⇒ 0。
  final int sizeBytes;

  /// 整个组件目录字节（含旧版本/trash）⇒ 用来提示「可回收的空间」。
  final int totalBytes;

  /// READY 记录的文件数；-1 = READY 里没有该字段/解析失败（**不显示成 0**）。
  final int files;

  /// READY 里的 abi（没有 native 时为空串）。
  final String abi;

  /// 磁盘上 READY 完整的版本目录数。
  final int versions;
  final List<String> versionNames;

  /// 磁盘最新已装好版本（没有 = 空串）。
  final String newestVersion;

  /// 磁盘有更新版本但本进程仍用旧版（.so 不能卸载）⇒ 重启 App 生效。
  final String pendingUpgrade;

  /// 未装/坏条目的点名原因（含 [CODE] 与组件/路径）；已装 = 空串。
  final String lastError;

  /// READY 原文（version|abi|files|source=…）。
  final String readyRaw;

  /// 给人看的一句补充（为什么 0 字节 / 为什么没 active / 重启提示）。
  final String note;

  /// 仅 apkbuilder 这类带打包模板的组件有：{present, usable, bytes, file, reason, …}。
  final Map<String, dynamic>? template;
  final bool? localFilesPresent;

  static FileComponentEntry fromJson(Map<String, dynamic> json) {
    return FileComponentEntry(
      id: _text(json, 'id'),
      name: _text(json, 'name'),
      version: _text(json, 'version'),
      versionCode: _int(json, 'versionCode'),
      installed: json['installed'] == true,
      active: _text(json, 'active'),
      dir: _text(json, 'dir'),
      versionDir: _text(json, 'versionDir'),
      sizeBytes: _int(json, 'sizeBytes'),
      totalBytes: _int(json, 'totalBytes'),
      files: json['files'] is num ? (json['files'] as num).toInt() : -1,
      abi: _text(json, 'abi'),
      versions: _int(json, 'versions'),
      versionNames: json['versionNames'] is List
          ? List<String>.from(
              (json['versionNames'] as List).map((value) => value.toString()),
            )
          : const <String>[],
      newestVersion: _text(json, 'newestVersion'),
      pendingUpgrade: _text(json, 'pendingUpgrade'),
      lastError: _text(json, 'lastError'),
      readyRaw: _text(json, 'readyRaw'),
      note: _text(json, 'note'),
      template: json['template'] is Map
          ? Map<String, dynamic>.from(json['template'] as Map)
          : null,
      localFilesPresent: json['removable'] is bool ? json['removable'] as bool
          : json['hasLocalFiles'] is bool ? json['hasLocalFiles'] as bool
          : _int(json, 'cacheBytes') > 0 ? true : null,
    );
  }

  /// 页面显示名：宿主给了名字用名字，没给就**显示 id**（不是空串）。
  String get displayName => name.isEmpty ? id : name;

  bool get hasPendingUpgrade => pendingUpgrade.isNotEmpty;

  /// Inactive and older versions still occupy disk and can be explicitly removed.
  bool get hasLocalFiles => localFilesPresent ?? (installed || versions > 0 || totalBytes > 0 || sizeBytes > 0);
}

/// componentsFileList 的整包结果（安装/停用的回包也带一份同名 list）。
class FileComponentSnapshot {
  const FileComponentSnapshot({
    this.root = '',
    this.deviceAbi = '',
    this.exists = false,
    this.measuredAt = 0,
    this.items = const <FileComponentEntry>[],
    this.problems = const <String>[],
    this.ignored = const <String>[],
    this.installedIds = const <String>[],
    this.listError = '',
  });

  final String root;
  final String deviceAbi;

  /// 组件根目录 files/components 是否已建（false ⇒ 还一个组件都没装过）。
  final bool exists;

  /// 宿主测量时间（毫秒时间戳；0 = 没给）。
  final int measuredAt;
  final List<FileComponentEntry> items;

  /// 坏条目点名原因（ComponentStore.scan 原样）。
  final List<String> problems;

  /// 被跳过的 .tmp- / .trash- 目录名。
  final List<String> ignored;

  /// 已安装（active 可用）的 id 列表（宿主原样）。
  final List<String> installedIds;

  /// A failed refresh is distinct from a successfully read empty list.
  final String listError;

  static FileComponentSnapshot fromJson(Map<String, dynamic> json) {
    // 主键 items；components 是宿主给的别名（同一数组）⇒ 两个都认，测试钉 items。
    final rawItems = json['items'] ?? json['components'];
    return FileComponentSnapshot(
      root: _text(json, 'root'),
      deviceAbi: _text(json, 'deviceAbi'),
      exists: json['exists'] == true,
      measuredAt: _int(json, 'measuredAt'),
      listError: _text(json, 'listError'),
      items: rawItems is List
          ? rawItems
                .whereType<Map>()
                .map(
                  (value) => FileComponentEntry.fromJson(
                    Map<String, dynamic>.from(value),
                  ),
                )
                .toList()
          : const <FileComponentEntry>[],
      problems: json['problems'] is List
          ? List<String>.from(
              (json['problems'] as List).map((value) => value.toString()),
            )
          : const <String>[],
      ignored: json['ignored'] is List
          ? List<String>.from(
              (json['ignored'] as List).map((value) => value.toString()),
            )
          : const <String>[],
      installedIds: json['installedIds'] is List
          ? List<String>.from(
              (json['installedIds'] as List).map((value) => value.toString()),
            )
          : const <String>[],
    );
  }

  /// 已安装条数（与 installedIds 交叉核对用；两者不一致时页面以条目为准并提示）。
  int get installedCount => items.where((item) => item.installed).length;

  FileComponentEntry? itemOf(String id) {
    for (final item in items) {
      if (item.id == id) return item;
    }
    return null;
  }
}

/// 未装原因码（lastError 里的 [CODE]）。
///
/// 宿主没给 lastError 时回退 [COMPONENT_NOT_INSTALLED] —— 这不是编造：
/// installed == false 的判据就是 id/active 不存在/不可读。
String fileComponentReasonCode(FileComponentEntry item) {
  if (item.installed) return '';
  final match = RegExp(r'\[([A-Za-z0-9_]+)\]').firstMatch(item.lastError);
  if (match != null) return '[' + match.group(1)! + ']';
  return '[COMPONENT_NOT_INSTALLED]';
}

/// 状态徽标：已装 / 未安装（**不写「不可用」**；原因码由 [fileComponentReasonText] 在下一行点名，
/// 徽标本身保持短，避免长 code 把窄屏的标题行挤爆）。
String fileComponentStateLabel(FileComponentEntry item) {
  return item.installed ? '已装' : '未安装';
}

/// 未装原因整行：点名 code + 宿主给的原因；宿主没给就如实说「没有生效版本」。
String fileComponentReasonText(FileComponentEntry item) {
  if (item.installed) return '';
  final raw = item.lastError.trim();
  if (raw.isEmpty) {
    return fileComponentReasonCode(item) +
        ' 未安装：组件目录里没有生效版本（files/components/<id>/active 不存在或不可读）';
  }
  return raw.startsWith('[') ? raw : fileComponentReasonCode(item) + ' ' + raw;
}

/// 版本行（1.0.1（versionCode 101）；没有版本信息就如实说未知）。
String fileComponentVersionText(FileComponentEntry item) {
  if (item.version.isEmpty) return '版本未知';
  return item.versionCode > 0
      ? item.version + '（versionCode ' + item.versionCode.toString() + '）'
      : item.version;
}

/// 体积/文件数行（2.3 MB · 10 个文件；files=-1 不显示成 0）。
String fileComponentSizeText(FileComponentEntry item) {
  final size = sizeTextOf(item.sizeBytes);
  final files = item.files >= 0 ? item.files.toString() + ' 个文件' : '';
  if (size.isEmpty && files.isEmpty) return '0 B';
  if (files.isEmpty) return size;
  if (size.isEmpty) return files;
  return size + ' · ' + files;
}

/// 打包模板摘要（仅带 template 的组件有；否则空串）。
///
/// 判据**全部用宿主给的字段**（别拿 present 反推故障，w16 已确认两种非故障情形）：
///   · present=false + declaredPresent=true  ⇒ 清单声明随包但文件不在：建议重装该组件（这才是残缺）；
///   · present=false + declaredPresent=false ⇒ 清单本来就没说随包（模板由宿主其它通道提供）：
///     **属预期**，不能写成「缺失」；
///   · present=true + usable=false           ⇒ 可能是有意的（例如瘦身模板没有 lib/ 条目、
///     这条路径不接管、回落宿主原链路）⇒ 只印 reason 原文，不说故障。
String fileComponentTemplateText(FileComponentEntry item) {
  final template = item.template;
  if (template == null) return '';
  final present = template['present'] == true;
  final usable = template['usable'] == true;
  final declared = template['declaredPresent'] == true;
  final bytes = template['bytes'] is num
      ? (template['bytes'] as num).toInt()
      : 0;
  final reason = (template['reason'] ?? '').toString().trim();
  final size = sizeTextOf(bytes);
  final parts = <String>[];
  if (!present) {
    if (declared) {
      // 不自己编方括号 code（宿主对模板只给 present/declaredPresent/usable/reason，
      // 真正的码在 reason 原文里，如 [APKBUILD_TEMPLATE_MISSING]）⇒ code 只有宿主一个来源，
      // logcat / 文档 / 真机排障三条线才对得上。
      parts.add('模板缺失（清单声明随包但文件不在），建议重装该组件');
    } else {
      parts.add('模板未随组件包提供（清单未声明，属预期）');
    }
  } else {
    parts.add(usable ? '打包模板已就位' : '打包模板已就位（本路径不接管）');
    if (size.isNotEmpty) parts.add(size);
  }
  if (reason.isNotEmpty) parts.add(reason);
  return parts.join(' · ');
}

/// 「从 zip 安装」的路径校验（**页面早提示**；最终白名单在宿主桥，
/// 两边都做不是重复：宿主永远是对的，前端只是让用户少走一趟）。
///
/// 规则：非空绝对路径、不含 ..、.zip 结尾，且落在允许目录
/// （/sdcard、/storage 或应用私有目录 /data/user/0/、/data/data/）。
///
/// 返回 null = 通过；否则返回人可读原因。
String? componentZipPathError(String raw) {
  final path = raw.trim();
  if (path.isEmpty) return '请填写组件包（.zip）路径';
  if (path.contains('://')) return '请填写本机文件路径（不支持 URL）';
  if (!path.startsWith('/')) {
    return '请填写绝对路径（以 / 开头，例如 /sdcard/Download/ocr-component.zip）';
  }
  if (path.split('/').contains('..')) return '路径里不允许包含 ..';
  if (!path.toLowerCase().endsWith('.zip')) return '组件包必须是 .zip 文件';
  const allowed = <String>[
    '/sdcard/',
    '/storage/',
    '/data/user/0/',
    '/data/data/',
  ];
  final privateProfile = RegExp(r'^/data/user(?:_de)?/[0-9]+/').hasMatch(path);
  if (!privateProfile && !allowed.any((prefix) => path.startsWith(prefix))) {
    return '路径不在允许范围：只支持 /sdcard、/storage 或应用私有目录（/data/user/0/、/data/data/）';
  }
  return null;
}

/// componentsFileInstall 的参数（**唯一构造点**）：id 留空就不传（= 以包内 id 为准）。
Map<String, dynamic> fileInstallArguments({
  required String zipPath,
  String id = '',
  bool replace = false,
}) {
  final args = <String, dynamic>{'zipPath': zipPath.trim(), 'replace': replace};
  final expected = id.trim();
  if (expected.isNotEmpty) args['id'] = expected;
  return args;
}

/// componentsFileDeactivate 的参数。
Map<String, dynamic> fileDeactivateArguments(String id) => <String, dynamic>{
  'id': id.trim(),
};

/// componentsFileInstall 的回包（成功/失败都在 data 里；**失败不抛异常**，
/// 靠 [ok] 判定 —— 桥的历史教训：抛异常会被上层 catch 吞成静默失败）。
class FileInstallResult {
  const FileInstallResult({
    this.ok = false,
    this.id = '',
    this.name = '',
    this.version = '',
    this.versionCode = 0,
    this.code = '',
    this.files = 0,
    this.shaVerified = 0,
    this.replaced = false,
    this.elapsedMs = 0,
    this.dir = '',
    this.warnings = const <String>[],
    this.error = '',
    this.hint = '',
    this.list,
  });

  final bool ok;
  final String id;
  final String name;
  final String version;
  final int versionCode;

  /// 失败码（INSTALL_BAD_PATH 等；成功时为空）。
  final String code;

  /// 解压出的文件数。
  final int files;

  /// 实际校验过的 SHA-256 条数（0 = 包没声明 files ⇒ **不能**显示成「已校验」）。
  final int shaVerified;
  final bool replaced;
  final int elapsedMs;
  final String dir;
  final List<String> warnings;

  /// 失败原因（含 [CODE] 与路径）。
  final String error;

  /// 一句话可执行建议。
  final String hint;

  /// 动作后宿主顺手回的**最新列表**（与 componentsFileList 同形）⇒ 页面直接换，不用多打一次桥。
  final FileComponentSnapshot? list;

  static FileInstallResult fromJson(Map<String, dynamic> json) {
    return FileInstallResult(
      ok: json['ok'] == true,
      id: _text(json, 'id'),
      name: _text(json, 'name'),
      version: _text(json, 'version'),
      versionCode: _int(json, 'versionCode'),
      code: _text(json, 'code'),
      files: _int(json, 'files'),
      shaVerified: _int(json, 'shaVerified'),
      replaced: json['replaced'] == true,
      elapsedMs: _int(json, 'elapsedMs'),
      dir: _text(json, 'dir'),
      warnings: json['warnings'] is List
          ? List<String>.from(
              (json['warnings'] as List).map((value) => value.toString()),
            )
          : const <String>[],
      error: _text(json, 'error'),
      hint: _text(json, 'hint'),
      list: json['list'] is Map
          ? FileComponentSnapshot.fromJson(
              Map<String, dynamic>.from(json['list'] as Map),
            )
          : null,
    );
  }
}

/// 安装成功的一句文案（文件数/校验数/是否替换；shaVerified=0 时**不写「已校验」**）。
String installSuccessText(FileInstallResult result) {
  final id = result.id.isEmpty
      ? (result.name.isEmpty ? '组件' : result.name)
      : result.id;
  final parts = <String>[
    '已安装「' + id + '」' + (result.version.isEmpty ? '' : ' ' + result.version),
  ];
  if (result.files > 0) parts.add(result.files.toString() + ' 个文件');
  if (result.shaVerified > 0) {
    parts.add('校验 ' + result.shaVerified.toString() + ' 个 SHA-256');
  } else {
    parts.add('未声明逐文件 SHA-256（本次只做清单/解压校验）');
  }
  if (result.replaced) parts.add('已替换同版本旧目录');
  return parts.join('，');
}

/// 安装失败文案：[CODE] 原因 + 可选建议（都缺就给「桥未给原因」——不静默）。
String installFailureText(FileInstallResult result) {
  var reason = result.error.trim();
  if (reason.isEmpty) reason = '桥未给原因';
  final code = result.code.trim();
  final head = code.isEmpty || reason.contains('[' + code + ']')
      ? reason
      : '[' + code + '] ' + reason;
  final hint = result.hint.trim();
  return hint.isEmpty ? head : head + '（建议：' + hint + '）';
}

/// componentsFileDeactivate 的回包（失败同样是 data.ok=false，不抛异常）。
class FileDeactivateResult {
  const FileDeactivateResult({
    this.ok = false,
    this.id = '',
    this.removed = false,
    this.note = '',
    this.code = '',
    this.error = '',
    this.hint = '',
    this.list,
  });

  final bool ok;
  final String id;

  /// 是否真删掉了 active 标记（false = 本来就没有，已是停用/未安装）。
  final bool removed;

  /// 宿主给的一句补充。
  final String note;
  final String code;
  final String error;
  final String hint;
  final FileComponentSnapshot? list;

  static FileDeactivateResult fromJson(Map<String, dynamic> json) {
    return FileDeactivateResult(
      ok: json['ok'] == true,
      id: _text(json, 'id'),
      removed: json['removed'] == true,
      note: _text(json, 'note'),
      code: _text(json, 'code'),
      error: _text(json, 'error'),
      hint: _text(json, 'hint'),
      list: json['list'] is Map
          ? FileComponentSnapshot.fromJson(
              Map<String, dynamic>.from(json['list'] as Map),
            )
          : null,
    );
  }

  /// 操作结果一句文案（成功/失败都可直接用）。
  String get summary {
    if (!ok) {
      var reason = error.trim();
      if (reason.isEmpty) reason = '桥未给原因';
      final codeText = code.trim();
      final head = codeText.isEmpty || reason.contains('[' + codeText + ']')
          ? reason
          : '[' + codeText + '] ' + reason;
      final hintText = hint.trim();
      return hintText.isEmpty ? head : head + '（建议：' + hintText + '）';
    }
    if (note.isNotEmpty) return note;
    if (removed) return id + '：已停用（保留本机文件，可在组件页删除）';
    return id + '：本来就没有 active 标记（无需停用）';
  }
}

/// 「停用」只切换启用状态；需要释放本机文件时使用独立的「删除」。
String deactivateConfirmText(FileComponentEntry item) {
  return '停用「' +
      item.displayName +
      '」？\n\n'
          '停用后新调用不再使用该组件，列表保留安装记录。已加载的代码需要重启 App 才能完全停用。\n'
          '停用会保留本机文件，需要释放存储空间时请使用“删除”。再次使用相关功能时会请求下载或恢复组件。';
}

// ===========================================================================
// 自动下载状态（task-156）：componentsAutoStatus 的纯逻辑映射。
//
// 宿主唯一实现：java .../components/ComponentAutoProvisioner.java（状态机）+ ComponentsBridge.autoStatus（回包）；
// 改字段先改宿主再改这里。回包形状：
//   {root, checkedAt, catalogUrl, items:[{…}], states:[同一数组的别名], retried, error, note}
//
// 三条硬规矩（页面照这个显示，不许改写）：
//   1) 状态只由宿主给（state / code / retryInMs / percent / progressBytes），本文件**不**推断「下到哪一步」；
//   2) 失败必须点名 [CODE] —— 宿主 code 为空时才回退 [AUTO_STATUS_UNKNOWN]；
//   3) 进度只在 downloading / installing 时显示；totalBytes <= 0 一律写「大小未知」，**不许**写成 0%。
//
// 状态口径（宿主 ComponentAutoProvisioner 的五个 state）：
//   idle        = 未装且没在跑；code 为空 = 从未尝试；code 非空 = 上次**瞬态**失败（退避过后会自动再试）
//   downloading = 后台任务在跑（可能还在拉清单，此时 totalBytes=0）
//   installing  = 近似状态：字节收满后宿主在「校验 sha256 → 解压 → 切 active」
//   ready       = 已装可用（version 非空）
//   failed      = **终态**失败（重试无意义，按 hint 处理；retriable=false）
// ===========================================================================

/// 宿主状态字符串（与 ComponentAutoProvisioner.STATE_* 逐字一致；只在这里出现一次）。
const String provisionStateIdle = 'idle';
const String provisionStateDownloading = 'downloading';
const String provisionStateInstalling = 'installing';
const String provisionStateReady = 'ready';
const String provisionStateFailed = 'failed';

/// 宿主阶段（Status.stage）：只用于把「下载中」说得更准，缺省就是空串。
const String provisionStageCatalog = 'catalog';
const String provisionStageDownload = 'download';
const String provisionStageInstall = 'install';

/// 一条自动下载状态（componentsAutoStatus 的 items[]）。
class AutoProvisionStatus {
  const AutoProvisionStatus({
    required this.id,
    this.state = provisionStateIdle,
    this.stage = '',
    this.version = '',
    this.dir = '',
    this.installed = false,
    this.progressBytes = 0,
    this.totalBytes = 0,
    this.percent = -1,
    this.bytes = 0,
    this.shaVerified = false,
    this.fromCache = false,
    this.code = '',
    this.error = '',
    this.hint = '',
    this.retriable = true,
    this.failures = 0,
    this.trigger = '',
    this.retryInMs = 0,
    this.nextRetryAt = 0,
    this.updatedAt = 0,
    this.partial = '',
    this.warnings = const <String>[],
    this.catalogUrls = const <String>[],
    this.selectedSource = '',
  });

  final String id;

  /// idle / downloading / installing / ready / failed（宿主原样）。
  final String state;

  /// catalog / download / install / ''（宿主原样，只用于措辞）。
  final String stage;

  /// 已装版本（ready 时非空）。
  final String version;
  final String dir;
  final bool installed;
  final int progressBytes;

  /// 期望总字节；<= 0 表示未知（**不显示成 0%**）。
  final int totalBytes;

  /// 宿主算好的百分比；-1 表示未知。
  final int percent;
  final int bytes;

  /// 本次下载的 zip 是否过了整包 sha256（缓存命中为 false ⇒ **不能**写成「已校验」）。
  final bool shaVerified;

  /// 本机已有同版本、没联网。
  final bool fromCache;

  /// 失败 code（纯 code，页面显示成 [CODE]）。
  final String code;
  final String error;
  final String hint;

  /// 重试是否有意义（宿主判：瞬态 true / 终态 false）。
  final bool retriable;
  final int failures;

  /// 触发来源（ocr-first-use / ui-retry / manual）。
  final String trigger;

  /// 距下次允许重试的毫秒数（宿主算好，前端不用对表）。
  final int retryInMs;
  final int nextRetryAt;
  final int updatedAt;

  /// 下载器的临时文件路径（诊断用，可能为空串）。
  final String partial;
  final List<String> warnings;
  final List<String> catalogUrls;
  final String selectedSource;

  static AutoProvisionStatus fromJson(Map<String, dynamic> json) {
    return AutoProvisionStatus(
      id: _text(json, 'id'),
      state: _text(json, 'state', provisionStateIdle),
      stage: _text(json, 'stage'),
      version: _text(json, 'version'),
      dir: _text(json, 'dir'),
      installed: json['installed'] == true,
      progressBytes: _int(json, 'progressBytes'),
      totalBytes: _int(json, 'totalBytes'),
      percent: json['percent'] is num ? (json['percent'] as num).toInt() : -1,
      bytes: _int(json, 'bytes'),
      shaVerified: json['shaVerified'] == true,
      fromCache: json['fromCache'] == true,
      code: _text(json, 'code'),
      error: _text(json, 'error'),
      hint: _text(json, 'hint'),
      retriable: json['retriable'] != false,
      failures: _int(json, 'failures'),
      trigger: _text(json, 'trigger'),
      retryInMs: _int(json, 'retryInMs'),
      nextRetryAt: _int(json, 'nextRetryAt'),
      updatedAt: _int(json, 'updatedAt'),
      partial: _text(json, 'partial'),
      catalogUrls: json['catalogUrls'] is List
          ? (json['catalogUrls'] as List).whereType<String>().toList() : const [],
      selectedSource: _text(json, 'selectedSource'),
      warnings: json['warnings'] is List
          ? List<String>.from(
              (json['warnings'] as List).map((value) => value.toString()),
            )
          : const <String>[],
    );
  }

  bool get isBusy =>
      state == provisionStateDownloading || state == provisionStateInstalling;

  /// 瞬态失败 = idle + 有 code（宿主的判定：终态会进 failed）。
  bool get isTransientFailure => state == provisionStateIdle && code.isNotEmpty;

  /// 从未尝试过（idle 且没有失败记录）。
  bool get isNeverTried => state == provisionStateIdle && code.isEmpty;
}

/// componentsAutoStatus 的整包结果。
class AutoProvisionSnapshot {
  const AutoProvisionSnapshot({
    this.root = '',
    this.checkedAt = 0,
    this.catalogUrl = '',
    this.items = const <AutoProvisionStatus>[],
    this.retried = '',
    this.error = '',
  });

  final String root;
  final int checkedAt;

  /// 宿主用的组件清单地址（诊断用：换网/换机器时先看这一行）。
  final String catalogUrl;
  final List<AutoProvisionStatus> items;

  /// 本次请求触发重试的 id（没重试 = 空串）。
  final String retried;

  /// **请求层面**的问题（例如重试没给 id）；不是下载状态本身。
  final String error;

  static AutoProvisionSnapshot fromJson(Map<String, dynamic> json) {
    // 主键 items；states 是宿主给的别名（同一数组）⇒ 两个都认，测试钉 items。
    final rawItems = json['items'] ?? json['states'];
    return AutoProvisionSnapshot(
      root: _text(json, 'root'),
      checkedAt: _int(json, 'checkedAt'),
      catalogUrl: _text(json, 'catalogUrl'),
      items: rawItems is List
          ? rawItems
                .whereType<Map>()
                .map(
                  (value) => AutoProvisionStatus.fromJson(
                    Map<String, dynamic>.from(value),
                  ),
                )
                .toList()
          : const <AutoProvisionStatus>[],
      retried: _text(json, 'retried'),
      error: _text(json, 'error'),
    );
  }

  AutoProvisionStatus? itemOf(String id) {
    for (final item in items) {
      if (item.id == id) return item;
    }
    return null;
  }

  /// A retry response may contain only the requested component.
  AutoProvisionSnapshot merge(AutoProvisionSnapshot update) {
    final byId = <String, AutoProvisionStatus>{
      for (final item in items) item.id: item,
      for (final item in update.items) item.id: item,
    };
    return AutoProvisionSnapshot(
      root: update.root,
      checkedAt: update.checkedAt,
      catalogUrl: update.catalogUrl,
      items: byId.values.toList(),
      retried: update.retried,
      error: update.error,
    );
  }
}

/// One aggregate state read needs at most one inventory refresh, even if several downloads finish.
bool provisionNeedsInventoryRefresh(AutoProvisionSnapshot? previous, AutoProvisionSnapshot next) {
  if (previous == null) return false; // Initial entry already requests the real inventory.
  return next.items.any((item) {
    if (item.isBusy) return false;
    final old = previous.itemOf(item.id);
    if (old == null) return item.installed;
    return old.isBusy || old.installed != item.installed || old.version != item.version || old.dir != item.dir;
  });
}

/// 失败 code（[CODE] 形式）：宿主没给 code 时回退 [AUTO_STATUS_UNKNOWN]（**不**编造成别的码）。
String provisionCode(AutoProvisionStatus status) {
  final code = status.code.trim();
  return code.isEmpty ? '[AUTO_STATUS_UNKNOWN]' : '[' + code + ']';
}

/// 进度百分比（0..100）；未知返回 null（页面据此显示「大小未知」而不是 0%）。
int? provisionPercentOf(AutoProvisionStatus status) {
  if (status.percent >= 0 && status.percent <= 100) return status.percent;
  if (status.totalBytes <= 0) return null;
  final value = (status.progressBytes * 100) ~/ status.totalBytes;
  return value < 0 ? 0 : (value > 100 ? 100 : value);
}

/// 进度文案：「8.2 MB / 14.1 MB · 58%」；大小未知时如实说未知。
String provisionProgressText(AutoProvisionStatus status) {
  final done = sizeTextOf(status.progressBytes);
  final total = sizeTextOf(status.totalBytes);
  final percent = provisionPercentOf(status);
  if (total.isEmpty) {
    return done.isEmpty ? '大小未知' : '已收 ' + done + '（大小未知）';
  }
  final sizePart = (done.isEmpty ? '0 B' : done) + ' / ' + total;
  return percent == null
      ? sizePart
      : sizePart + ' · ' + percent.toString() + '%';
}

/// 状态标签（短，给行首用）。
String provisionStateLabel(AutoProvisionStatus status) {
  switch (status.state) {
    case provisionStateDownloading:
      return status.stage == provisionStageCatalog ? '获取清单中' : '下载中';
    case provisionStateInstalling:
      return '安装中';
    case provisionStateReady:
      return '已就绪';
    case provisionStateFailed:
      return '失败';
    case provisionStateIdle:
      return status.isTransientFailure ? '等待重试' : '未下载';
    default:
      // 宿主将来加了新状态：如实显示原值，**不**猜成 idle（猜了就会把故障画成正常）
      return status.state;
  }
}

/// 「自动下载」那一行的正文（含 [CODE] 与 host 给的 hint；不静默、不自己造原因）。
String provisionDetailText(AutoProvisionStatus status) {
  switch (status.state) {
    case provisionStateDownloading:
      if (status.stage == provisionStageCatalog) {
        return '自动下载：正在获取组件清单（还没开始收字节）';
      }
      return '自动下载：下载中 · ' + provisionProgressText(status);
    case provisionStateInstalling:
      return '自动下载：安装中（校验 sha256 → 解压 → 切换 active；进度 ' +
          provisionProgressText(status) +
          '）';
    case provisionStateReady:
      final version = status.version.isEmpty ? '版本未知' : status.version;
      final parts = <String>['自动下载：已就绪（' + version + '）'];
      if (status.fromCache) {
        parts.add('本机已有该版本，未联网');
      } else if (status.shaVerified) {
        parts.add('已校验整包 SHA-256');
      } else if (status.bytes > 0) {
        // 有字节但宿主没说校验过 ⇒ 照实写「未给校验结论」，不许写成已校验
        parts.add('下载 ' + sizeTextOf(status.bytes) + '（宿主未给整包校验结论）');
      }
      return parts.join(' · ');
    case provisionStateFailed:
      final head =
          provisionCode(status) +
          ' ' +
          (status.error.trim().isEmpty ? '宿主未给原因' : status.error.trim());
      final hint = status.hint.trim();
      final tail = hint.isEmpty ? '' : '（建议：' + hint + '）';
      return '自动下载失败：' + head + tail + (provisionCanRecheckCatalog(status)
          ? '（清单更新后可手动重新检查）' : status.retriable ? '' : '（此错误重试无意义）');
    case provisionStateIdle:
      if (status.isTransientFailure) {
        final head =
            provisionCode(status) +
            ' ' +
            (status.error.trim().isEmpty ? '宿主未给原因' : status.error.trim());
        final wait = provisionRetryWaitText(status);
        return '自动下载未成功：' + head + (wait.isEmpty ? '' : '（' + wait + '）');
      }
      return '自动下载：尚未开始（使用相关功能时按需下载组件包，也可点击立即下载）';
    default:
      return '自动下载：状态未知（' + status.state + '）';
  }
}

/// 「还要等多久才能重试」；不需要等（或退避已过）返回空串。
String provisionRetryWaitText(AutoProvisionStatus status) {
  if (status.retryInMs <= 0) return '';
  final seconds = (status.retryInMs / 1000).ceil();
  return '约 ' + seconds.toString() + ' 秒后可重试';
}

/// 重试按钮是否可点：终态失败不可点（宿主 retriable=false）；退避窗口内也不可点。
bool provisionRetryEnabled(AutoProvisionStatus status) {
  if (status.isBusy) return false;
  if (provisionCanRecheckCatalog(status)) return true;
  if (!status.retriable) return false;
  if (status.retryInMs > 0) return false;
  // 已就绪的组件没有「重试」语义（要升级走安装/更新流程）
  return status.state != provisionStateReady;
}

/// 重试按钮文案（退避中显示还要等多久，免得用户连点；从未尝试过就说「立即下载」）。
String provisionRetryText(AutoProvisionStatus status) {
  if (provisionCanRecheckCatalog(status)) return '重新检查清单';
  if (!status.retriable && !status.isBusy) return '不可重试';
  final wait = provisionRetryWaitText(status);
  if (wait.isNotEmpty) return '重试（' + wait + '）';
  if (status.isNeverTried) return '立即下载';
  return '重试下载';
}

/// A changed catalogue can repair catalogue failures without bypassing package/ABI validation.
bool provisionCanRecheckCatalog(AutoProvisionStatus status) =>
    status.state == provisionStateFailed && !status.retriable &&
    status.code.replaceAll(RegExp(r'[\[\]]'), '').trim().startsWith('CATALOG_');

/// 下载器的非致命提示（例如「清单未声明逐文件 SHA-256」）；没有就空串。
String provisionWarningsText(AutoProvisionStatus status) {
  if (status.warnings.isEmpty) return '';
  return '下载器提示：' + status.warnings.join('；');
}

/// componentsAutoStatus 的参数（**唯一构造点**）：不传 id = 查全部。
Map<String, dynamic> provisionStatusArguments({String id = ''}) {
  final args = <String, dynamic>{};
  final trimmed = id.trim();
  if (trimmed.isNotEmpty) args['id'] = trimmed;
  return args;
}

/// 重试参数：id 必填 + retry=true（宿主据此调一次 ensureAsync；仍是后台任务，不阻塞）。
Map<String, dynamic> provisionRetryArguments(String id) => <String, dynamic>{
  'id': id.trim(),
  'retry': true,
};

/// 退避镜像（宿主 ComponentAutoProvisioner.BACKOFF_MS 的同一张表）。
///
/// **唯一真值仍是宿主**：状态里的 retryInMs 由宿主算好，本函数只在宿主没给
/// （例如老版本桥）时兜底，并让「第 N 次失败该等多久」这条策略能被 Dart 用例钉住。
/// 改表要两边一起改（宿主那侧是唯一执行方）。
int provisionBackoffMs(int failures) {
  const backoff = <int>[2000, 5000, 15000, 60000, 300000];
  if (failures < 1) return 0;
  final index = failures > backoff.length ? backoff.length - 1 : failures - 1;
  return backoff[index];
}

String _text(Map<String, dynamic> json, String key, [String fallback = '']) {
  final value = json[key];
  if (value == null) return fallback;
  final text = value.toString();
  return text.isEmpty ? fallback : text;
}

int _int(Map<String, dynamic> json, String key) {
  final value = json[key];
  if (value is num) return value.toInt();
  if (value is String) return int.tryParse(value) ?? 0;
  return 0;
}

/// MCP tooling stays in ToolchainStore; these entries are display data, never file-component manifests.
class ToolkitComponentEntry {
  ToolkitComponentEntry(this.raw);
  final Map<String, dynamic> raw;
  String get id => _text(raw, 'id');
  String get name => _text(raw, 'name', const {
    'jadx': 'JADX', 'apk-resources': 'Android 资源工具', 'apktool': 'Apktool',
    'radare2': 'Radare2', 'r2ghidra': 'Ghidra 反编译', 'yara': 'YARA',
    'unicorn': 'Unicorn', 'frida': 'Frida 客户端', 'frida-gadget': 'Frida Gadget',
    'cpp': 'C / C++ 编译环境', 'java': 'Java 编译器', 'd8': 'D8 / DEX', 'smali': 'Smali',
  }[id] ?? id);
  String get description => _text(raw, 'description', _text(raw, 'desc'));
  bool get installed => raw['installed'] == true;
  bool get builtin => raw['builtin'] == true || raw['backend'] == 'builtin';
  bool get available => raw['available'] == true;
  bool get installable => !builtin && raw['installable'] != false;
  bool get hasLocalFiles => !builtin && (raw['removable'] is bool ? raw['removable'] as bool
      : raw['hasLocalFiles'] is bool ? raw['hasLocalFiles'] as bool : (installed || installedBytes > 0 ||
      _int(raw, 'totalBytes') > 0 || _int(raw, 'versions') > 0 ||
      (raw['versions'] is List && (raw['versions'] as List).isNotEmpty) ||
      (raw['localVersions'] is List && (raw['localVersions'] as List).isNotEmpty)));
  bool get updateAvailable => raw['updateAvailable'] == true || raw['needsUpdate'] == true;
  String get version => _text(raw, 'installedVersion', _text(raw, 'version'));
  String get availableVersion => _text(raw, 'availableVersion');
  int get installedBytes => _int(raw, 'installedBytes') > 0
      ? _int(raw, 'installedBytes') : _int(raw, 'unpackedSize');
  int get downloadBytes => _int(raw, 'downloadBytes');
  String get source => _text(raw, 'sourceLabel', _text(raw, 'downloadSource', _text(raw, 'selectedSource')));
  String get manifestUrl => _text(raw, 'manifestUrl');
  String get reason => _text(raw, 'reason', _text(raw, 'error'));
  ToolkitComponentJob? get job {
    final value = raw['job'] ?? raw['latestJob'];
    if (value is! Map) return null;
    final result = ToolkitComponentJob(Map<String, dynamic>.from(value));
    return result.id.isEmpty ? null : result;
  }
  bool matches(String query) => matchesComponentQuery(query,
      [id, name, description, version, availableVersion, source, 'MCP 工具']);
}

class ToolkitComponentJob {
  ToolkitComponentJob(this.raw);
  final Map<String, dynamic> raw;
  String get id => _text(raw, 'jobId');
  String get state => _text(raw, 'state', 'QUEUED').toUpperCase();
  bool get busy => const {'QUEUED', 'RUNNING', 'CANCELLING'}.contains(state);
  bool get unresolved => busy || state == 'STATUS_UNKNOWN';
  bool get failed => const {'FAILED', 'FAILED_BUT_PARTIAL', 'CANCELLED', 'TIMED_OUT'}.contains(state);
  String get reason => _text(raw, 'reason', _text(raw, 'errorHint'));
  String get errorCode => _text(raw, 'errorCode');
  Map<String, dynamic> get progress => raw['progress'] is Map
      ? Map<String, dynamic>.from(raw['progress'] as Map) : const {};
  int? get percent {
    final value = progress['percent'];
    if (value is! num || !value.isFinite || value < 0 || value > 100) return null;
    return value.round();
  }
  String get progressText {
    if (state == 'QUEUED') return '排队中';
    if (state == 'CANCELLING') return '正在取消';
    if (state == 'STATUS_UNKNOWN') return '进度暂时无法读取';
    final phase = _text(progress, 'phase');
    final label = const {'catalog': '检查下载源', 'download': '下载中',
      'verify': '校验中', 'install': '安装中', 'extract': '解压中'}[phase] ?? '处理中';
    final received = _int(progress, 'bytesRead'), total = _int(progress, 'totalBytes');
    return [label, if (percent != null) '$percent%',
      if (total > 0) '${sizeTextOf(received)} / ${sizeTextOf(total)}'].join(' · ');
  }
}

Map<String, dynamic> toolkitComponentData(dynamic reply) {
  if (reply is! Map) throw StateError('MCP 工具返回格式异常');
  if (reply['ok'] == false) {
    final error = reply['error'];
    throw StateError(error is Map
        ? [error['code'], error['message'] ?? error['reason'] ?? '工具调用失败']
            .where((value) => value != null && value.toString().isNotEmpty).join(' · ')
        : error?.toString() ?? '工具调用失败');
  }
  final data = reply['data'] ?? reply;
  if (data is! Map) throw StateError('MCP 工具数据格式异常');
  return Map<String, dynamic>.from(data);
}

List<ToolkitComponentEntry> toolkitComponentEntries(Map<String, dynamic> data) {
  final items = data['components'] ?? data['items'];
  if (items is! List) throw StateError('MCP 工具组件清单格式异常');
  return items.whereType<Map>().map((value) => ToolkitComponentEntry(Map<String, dynamic>.from(value)))
      .where((value) => value.id.isNotEmpty).toList();
}
