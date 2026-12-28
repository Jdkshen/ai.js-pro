import 'dart:async';
import 'dart:convert';
import 'dart:io';

import 'package:flutter/material.dart';
import 'package:flutter/rendering.dart';
import 'package:flutter/services.dart';
import 'package:flutter_test/flutter_test.dart';

import '../lib/app_theme.dart';
import '../lib/bridge.dart';
import '../lib/components_logic.dart';
import '../lib/glass.dart';
import '../lib/main.dart';

/// task-145（T2）「组件管理」页的验收测试。
///
/// 分两层：
///  A) 纯逻辑（lib/components_logic.dart）：桥回包 → 文案/按钮/写回参数，逐条断言；
///  B) 真起界面（ComponentsPage）：假桥喂真实形态的 JSON，断言四张卡、只读项没有按钮、
///     点「移除（不随包）」发出的请求参数（**只写那一个开关**，带 revision）。
///
/// 数据用的是**真实形态**（字段/取值来自 ComponentsBridge.java 的返回），
/// 具体数字取本机实测的量级，测试只断言「怎么显示/怎么发请求」，不断言某台机器的体积。

Map<String, dynamic> componentJson({
  required String id,
  required String name,
  required String desc,
  required int sizeBytes,
  required int compressedBytes,
  required int entries,
  required bool installed,
  required bool trimmed,
  required bool removable,
  required bool present,
  bool readOnly = false,
  bool? hasProjectFlag,
  required String toggleKey,
  String note = '',
  String stateSource = 'project',
}) {
  return <String, dynamic>{
    'id': id,
    'name': name,
    'desc': desc,
    'pathPattern': 'lib/**/' + id + '*.so',
    'sizeBytes': sizeBytes,
    'sizeMiB': sizeBytes / (1024 * 1024),
    'compressedBytes': compressedBytes,
    'entries': entries,
    'installed': installed,
    'trimmed': trimmed,
    'removable': removable,
    'readOnly': readOnly,
    'presentOnDevice': present,
    'toggleKey': toggleKey,
    'stateSource': stateSource,
    'toggleValue': null,
    'trimValue': true,
    'restoreValue': null,
    'note': note,
    'sampleEntries': <String>[],
  };
}

List<Map<String, dynamic>> sampleItems({
  bool ocrTrimmed = false,
  bool opencvTrimmed = false,
  bool nodeTrimmed = false,
}) {
  return <Map<String, dynamic>>[
    componentJson(
      id: 'ocr',
      name: '内建 OCR',
      desc: 'ppocr 与 mlkit 文字识别模型/原生库',
      sizeBytes: 0,
      compressedBytes: 0,
      entries: 0,
      installed: !ocrTrimmed,
      trimmed: ocrTrimmed,
      removable: true,
      present: false,
      toggleKey: 'optimization.removeOcr',
      note: '本机 App 里没有 OCR 模型/原生库（OCR 已拆成组件插件），所以体积是 0',
    ),
    componentJson(
      id: 'opencv',
      name: 'OpenCV',
      desc: '图像处理原生库',
      sizeBytes: 32938256,
      compressedBytes: 25713000,
      entries: 8,
      installed: !opencvTrimmed,
      trimmed: opencvTrimmed,
      removable: true,
      present: true,
      toggleKey: 'optimization.removeOpenCv',
    ),
    componentJson(
      id: 'nodejs',
      name: 'Node.js 运行时',
      desc: 'Node 引擎（assets/node24 + source-engine-upgrade）',
      sizeBytes: 117749318,
      compressedBytes: 44300000,
      entries: 24,
      installed: !nodeTrimmed,
      trimmed: nodeTrimmed,
      removable: true,
      present: true,
      toggleKey: 'features.nodejs',
    ),
    componentJson(
      id: 'template',
      name: '运行时模板',
      desc: '打包用的 template.apk，只读：没有裁剪开关',
      sizeBytes: 15935039,
      compressedBytes: 15394076,
      entries: 1,
      installed: true,
      trimmed: false,
      removable: false,
      readOnly: true,
      present: true,
      toggleKey: '',
    ),
  ];
}

Map<String, dynamic> listPayload({
  bool hasProject = true,
  List<Map<String, dynamic>>? items,
}) {
  return <String, dynamic>{
    'projectPath': hasProject ? '/scripts/demo' : '',
    'projectName': hasProject ? 'demo' : '',
    'hasProject': hasProject,
    'writable': hasProject,
    'readOnlyReason': hasProject ? '' : '未指定工程：按默认口径显示（这些组件默认随包），裁剪按钮不可用',
    'revision': hasProject ? 'rev-1' : '',
    'hostApk': '/data/app/~~x/base.apk',
    'hostApkBytes': 119020186,
    'measuredAt': 1763300000000,
    'sizeNote': '未压缩口径（unzip -l 的 size 列，与打包页「大小构成」同源）',
    'items': items ?? sampleItems(),
  };
}

/// task-154「文件形态组件」：契约由 w16 在 ComponentsBridge 里钉死（字段名逐字对齐）。
const String fileRoot = '/data/user/0/com.stardust.autojs/files/components';

/// task-156「自动下载」：宿主默认清单地址（ComponentAutoProvisioner.DEFAULT_CATALOG_URL）。
/// 测试只断言「页面把宿主给的地址原样显示」，不联网、不请求这个地址。
const String autoCatalogUrl =
    'http://192.168.10.7:8080/components/components.json';

Map<String, dynamic> fileComponentJson({
  required String id,
  String name = '',
  String version = '',
  int versionCode = 0,
  bool installed = false,
  String active = '',
  String dir = '',
  String versionDir = '',
  int sizeBytes = 0,
  int totalBytes = 0,
  int files = -1,
  String abi = '',
  int versions = 0,
  List<String> versionNames = const <String>[],
  String newestVersion = '',
  String pendingUpgrade = '',
  String lastError = '',
  String readyRaw = '',
  String note = '',
  Map<String, dynamic>? template,
}) {
  return <String, dynamic>{
    'id': id,
    'name': name,
    'version': version,
    'versionCode': versionCode,
    'installed': installed,
    'active': active.isEmpty ? null : active,
    'dir': dir,
    'versionDir': versionDir,
    'sizeBytes': sizeBytes,
    'totalBytes': totalBytes,
    'files': files,
    'abi': abi,
    'versions': versions,
    'versionNames': versionNames,
    'newestVersion': newestVersion,
    'pendingUpgrade': pendingUpgrade.isEmpty ? null : pendingUpgrade,
    'lastError': lastError,
    'readyRaw': readyRaw,
    'note': note,
    'template': template,
  };
}

/// 注意：这里的 name/note/template.reason 都是**测试夹具**，不是真机输出。
/// 真机上 apkbuilder「已装 + 单版本 + 无待生效升级」时 note 是空串（正常态），
/// template 各字段以宿主为准 —— 测试只断言「页面怎么显示」，不断言某台机器一定有哪句。
List<Map<String, dynamic>> sampleFileComponents({
  bool ocrInstalled = true,
  String pendingUpgrade = '',
}) {
  return <Map<String, dynamic>>[
    fileComponentJson(
      id: 'ocr',
      name: 'OCR 组件',
      version: ocrInstalled ? '1.0.1' : '',
      versionCode: ocrInstalled ? 101 : 0,
      installed: ocrInstalled,
      active: ocrInstalled ? '1.0.1' : '',
      dir: ocrInstalled ? fileRoot + '/ocr/1.0.1' : fileRoot + '/ocr',
      versionDir: ocrInstalled ? fileRoot + '/ocr/1.0.1' : '',
      sizeBytes: ocrInstalled ? 2499935 : 0,
      totalBytes: ocrInstalled ? 2499935 : 0,
      files: ocrInstalled ? 10 : -1,
      versions: ocrInstalled ? 1 : 0,
      versionNames: ocrInstalled ? <String>['1.0.1'] : const <String>[],
      newestVersion: ocrInstalled ? '1.0.1' : '',
      pendingUpgrade: ocrInstalled ? pendingUpgrade : '',
      lastError: ocrInstalled
          ? ''
          : '[COMPONENT_NOT_INSTALLED] 组件未安装（组件=ocr）（路径=' +
                fileRoot +
                '/ocr/active）',
      readyRaw: ocrInstalled ? '1.0.1|arm64-v8a|10|source=zip' : '',
    ),
    fileComponentJson(
      id: 'apkbuilder',
      name: 'APK 打包组件',
      dir: fileRoot + '/apkbuilder',
      totalBytes: 78700000,
      note: '带 78 MB 运行时模板，装好后打包页直接可用',
      lastError:
          '[COMPONENT_NOT_INSTALLED] 组件未安装（组件=apkbuilder）（路径=' +
          fileRoot +
          '/apkbuilder/active）',
      template: <String, dynamic>{
        'present': false,
        'usable': false,
        'bytes': 0,
        'file': '',
        'reason':
            '[APKBUILD_TEMPLATE_MISSING] 宿主里没有可用的 template.apk（fixture 文案）',
        'declaredPresent': true,
        'sha256': '',
      },
    ),
  ];
}

/// componentsFileList 的回包（items 为主键；components 是宿主给的别名）。
Map<String, dynamic> fileListPayload({
  List<Map<String, dynamic>>? items,
  bool ocrInstalled = true,
  String pendingUpgrade = '',
  List<String> problems = const <String>[],
}) {
  final list =
      items ??
      sampleFileComponents(
        ocrInstalled: ocrInstalled,
        pendingUpgrade: pendingUpgrade,
      );
  return <String, dynamic>{
    'root': fileRoot,
    'deviceAbi': 'arm64-v8a',
    'exists': true,
    'measuredAt': 1763300000000,
    'items': list,
    'components': list,
    'problems': problems,
    'ignored': <String>[],
    'installedIds': <String>[
      for (final item in list)
        if (item['installed'] == true) item['id'].toString(),
    ],
  };
}

/// 一条自动下载状态（componentsAutoStatus 的 items[]；字段与 ComponentAutoProvisioner.Status 一一对应）。
///
/// 注意：这里的 code/error/hint 是**测试夹具**，不是真机输出；真机的 code 由宿主下载器/状态机给。
Map<String, dynamic> autoStatusJson({
  required String id,
  String state = 'idle',
  String stage = '',
  String version = '',
  bool installed = false,
  int progressBytes = 0,
  int totalBytes = 0,
  int percent = -1,
  int bytes = 0,
  bool shaVerified = false,
  bool fromCache = false,
  String code = '',
  String error = '',
  String hint = '',
  bool retriable = true,
  int failures = 0,
  String trigger = '',
  int retryInMs = 0,
  int updatedAt = 0,
  String partial = '',
  List<String> warnings = const <String>[],
}) {
  return <String, dynamic>{
    'id': id,
    'state': state,
    'stage': stage,
    'version': version,
    'dir': installed ? fileRoot + '/' + id + '/' + version : '',
    'installed': installed,
    'progressBytes': progressBytes,
    'totalBytes': totalBytes,
    'percent': percent,
    'bytes': bytes,
    'shaVerified': shaVerified,
    'fromCache': fromCache,
    'code': code,
    'error': error,
    'hint': hint,
    'retriable': retriable,
    'failures': failures,
    'trigger': trigger,
    'retryInMs': retryInMs,
    'nextRetryAt': retryInMs > 0 ? 1763300000000 + retryInMs : 0,
    'updatedAt': updatedAt,
    'partial': partial,
    'warnings': warnings,
    'catalogUrl': autoCatalogUrl,
  };
}

/// 默认回包：ocr 已就绪（自动下载装好过），apkbuilder 从未尝试。
Map<String, dynamic> autoStatusPayload({
  List<Map<String, dynamic>>? items,
  String error = '',
  String retried = '',
}) {
  final list =
      items ??
      <Map<String, dynamic>>[
        autoStatusJson(
          id: 'ocr',
          state: 'ready',
          version: '1.0.1',
          installed: true,
          bytes: 14753207,
          shaVerified: true,
          updatedAt: 1763300000000,
        ),
        autoStatusJson(id: 'apkbuilder'),
      ];
  return <String, dynamic>{
    'root': fileRoot,
    'checkedAt': 1763300000000,
    'catalogUrl': autoCatalogUrl,
    'items': list,
    'states': list,
    'retried': retried,
    'error': error,
    'note': '夹具（字段形状来自 ComponentsBridge.autoStatus）',
  };
}

/// 便捷：夹具字段 → AutoProvisionStatus（测试里少写一层 fromJson）。
AutoProvisionStatus autoOf(Map<String, dynamic> json) =>
    AutoProvisionStatus.fromJson(json);

void main() {
  group('components_logic', () {
    test('解析桥回包：四个组件、模板只读、合计只算本机真有的资产', () {
      final snapshot = ComponentSnapshot.fromJson(listPayload());
      expect(snapshot.items.length, 4);
      expect(snapshot.items.map((item) => item.id).toList(), <String>[
        'ocr',
        'opencv',
        'nodejs',
        'template',
      ]);
      expect(snapshot.itemOf('template')!.removable, isFalse);
      expect(snapshot.itemOf('ocr')!.presentOnDevice, isFalse);
      // 合计跳过 0 字节的 OCR（本机没有资产）
      expect(snapshot.packedBytes, 32938256 + 117749318 + 15935039);
      expect(snapshot.trimmedBytes, 0);
    });

    test('已裁剪的组件从「随包合计」里消失、进「已裁剪」', () {
      final snapshot = ComponentSnapshot.fromJson(
        listPayload(items: sampleItems(opencvTrimmed: true)),
      );
      expect(snapshot.trimmedBytes, 32938256);
      expect(snapshot.packedBytes, 117749318 + 15935039);
    });

    test('大小文案同时给未压缩与 APK 内两种口径；0 字节给 0 B', () {
      final snapshot = ComponentSnapshot.fromJson(listPayload());
      final opencv = snapshot.itemOf('opencv')!;
      final text = componentSizeText(opencv);
      expect(text.contains('未压缩'), isTrue);
      expect(text.contains('APK 内'), isTrue);
      expect(componentSizeText(snapshot.itemOf('ocr')!), '0 B');
    });

    test('状态与按钮文案四态', () {
      final project = ComponentSnapshot.fromJson(listPayload());
      expect(componentStateLabel(project.itemOf('opencv')!), '随包');
      expect(componentActionLabel(project.itemOf('opencv')!), '移除（不随包）');
      final trimmed = ComponentSnapshot.fromJson(
        listPayload(items: sampleItems(opencvTrimmed: true)),
      );
      expect(componentStateLabel(trimmed.itemOf('opencv')!), '已裁剪');
      expect(componentActionLabel(trimmed.itemOf('opencv')!), '恢复随包');
      // 模板永远只读
      expect(componentStateLabel(project.itemOf('template')!), '只读');
      expect(componentActionLabel(project.itemOf('template')!), '只读');
      // 未指定工程（宿主给 stateSource=default）
      final defaults = ComponentSnapshot.fromJson(
        listPayload(
          hasProject: false,
          items: <Map<String, dynamic>>[
            componentJson(
              id: 'opencv',
              name: 'OpenCV',
              desc: '图像处理原生库',
              sizeBytes: 100,
              compressedBytes: 50,
              entries: 1,
              installed: true,
              trimmed: false,
              removable: true,
              present: true,
              toggleKey: 'optimization.removeOpenCv',
              stateSource: 'default',
            ),
          ],
        ),
      );
      expect(componentStateLabel(defaults.itemOf('opencv')!), '随包 · 只读');
    });

    test('裁剪参数：只带 path/id/enabled/revision，空 revision 不传', () {
      final item = ComponentSnapshot.fromJson(listPayload()).itemOf('opencv')!;
      expect(
        trimArguments(
          projectPath: '/scripts/demo',
          item: item,
          enabled: false,
          revision: 'rev-1',
        ),
        <String, dynamic>{
          'path': '/scripts/demo',
          'id': 'opencv',
          'enabled': false,
          'revision': 'rev-1',
        },
      );
      expect(
        trimArguments(projectPath: '/scripts/demo', item: item, enabled: true),
        <String, dynamic>{
          'path': '/scripts/demo',
          'id': 'opencv',
          'enabled': true,
        },
      );
    });

    test('工程候选只认 project=true 的目录并按名字排序', () {
      final candidates = projectCandidatesOf(<dynamic>[
        <String, dynamic>{'name': 'b 工程', 'path': '/s/b', 'project': true},
        <String, dynamic>{'name': '普通目录', 'path': '/s/x', 'project': false},
        <String, dynamic>{'name': 'a 工程', 'path': '/s/a', 'project': true},
        <String, dynamic>{'name': '坏条目', 'project': true},
      ]);
      expect(candidates.length, 2);
      expect(candidates.first['path'], '/s/a');
      expect(candidates.last['path'], '/s/b');
      expect(projectCandidatesOf(null), isEmpty);
    });

    test('页面与后端接线：桥名/键位/入口都在', () {
      final page = File('lib/components_page.dart').readAsStringSync();
      expect(page.contains("'componentsList'"), isTrue);
      expect(page.contains("'componentsTrim'"), isTrue);
      // task-154：文件形态组件三个桥 + 节标题 + 卡片键
      expect(page.contains("'componentsFileList'"), isTrue);
      expect(page.contains("'componentsFileInstall'"), isTrue);
      expect(page.contains("'componentsFileDeactivate'"), isTrue);
      expect(page.contains('文件形态组件'), isTrue);
      expect(page.contains("ValueKey('components-file-card-'"), isTrue);
      expect(page.contains("ValueKey('components-file-deactivate-'"), isTrue);
      expect(page.contains("ValueKey('components-file-install')"), isTrue);
      // 不做下载/卸载：本页不许出现插件安装那几个桥
      for (final forbidden in <String>[
        'pluginInstall',
        'pluginUninstall',
        'installPlugin',
      ]) {
        expect(
          page.contains(forbidden),
          isFalse,
          reason: '组件管理页不应出现 ' + forbidden,
        );
      }
      expect(page.contains("ValueKey('component-card-'"), isTrue);
      expect(page.contains("ValueKey('component-action-'"), isTrue);
      final drawer = File('lib/service_drawer.dart').readAsStringSync();
      expect(drawer.contains('ValueKey(\'drawer-components\')'), isFalse);
      expect(
        File('lib/main.dart')
            .readAsStringSync()
            .contains('unifiedComponents: true'),
        isTrue,
      );
    });

    test('列表读取错误与空列表区分，保留宿主原因', () {
      final failed = FileComponentSnapshot.fromJson({'listError': '读取目录失败'});
      expect(failed.listError, '读取目录失败');
      expect(FileComponentSnapshot.fromJson({'items': []}).listError, isEmpty);
    });

    test('文件形态组件：解析 items、状态/原因/版本/大小文案都点名', () {
      final snapshot = FileComponentSnapshot.fromJson(fileListPayload());
      expect(snapshot.root, fileRoot);
      expect(snapshot.deviceAbi, 'arm64-v8a');
      expect(snapshot.exists, isTrue);
      expect(snapshot.items.length, 2);
      expect(snapshot.installedCount, 1);
      expect(snapshot.installedIds, <String>['ocr']);
      final ocr = snapshot.itemOf('ocr')!;
      expect(ocr.displayName, 'OCR 组件');
      expect(fileComponentStateLabel(ocr), '已装');
      expect(fileComponentReasonText(ocr), '');
      expect(fileComponentVersionText(ocr), '1.0.1（versionCode 101）');
      expect(fileComponentSizeText(ocr), '2.4 MB · 10 个文件');
      final apk = snapshot.itemOf('apkbuilder')!;
      expect(fileComponentStateLabel(apk), '未安装');
      expect(fileComponentReasonCode(apk), '[COMPONENT_NOT_INSTALLED]');
      expect(
        fileComponentReasonText(apk).contains('[COMPONENT_NOT_INSTALLED]'),
        isTrue,
      );
      expect(fileComponentVersionText(apk), '版本未知');
      // 模板 code 只来自宿主 reason 原文（这里 fixture 用宿主真实码 [APKBUILD_TEMPLATE_MISSING]）
      expect(
        fileComponentTemplateText(apk).contains('[APKBUILD_TEMPLATE_MISSING]'),
        isTrue,
      );
      expect(fileComponentTemplateText(apk).contains('建议重装该组件'), isTrue);
      // 页面不自己造 template 码
      expect(
        fileComponentTemplateText(apk).contains('COMPONENT_TEMPLATE_MISSING'),
        isFalse,
      );
      // items 是主键；components 别名缺了也能解析（宿主两个键都写，但只钉 items）
      final aliasOnly = Map<String, dynamic>.from(fileListPayload());
      aliasOnly.remove('items');
      expect(FileComponentSnapshot.fromJson(aliasOnly).items.length, 2);
      // 桥没给 name ⇒ 显示 id（不是空串）
      final unnamed = FileComponentSnapshot.fromJson(<String, dynamic>{
        'items': <Map<String, dynamic>>[fileComponentJson(id: 'ocr')],
      });
      expect(unnamed.itemOf('ocr')!.displayName, 'ocr');
      // files=-1（READY 里没这个字段）不显示成「0 个文件」
      expect(fileComponentSizeText(unnamed.itemOf('ocr')!), '0 B');
      // 桥没给 lastError ⇒ 也点名 [COMPONENT_NOT_INSTALLED]（判据就是没有 active）
      expect(
        fileComponentReasonText(unnamed.itemOf('ocr')!),
        contains('[COMPONENT_NOT_INSTALLED]'),
      );
    });

    test('文件形态组件：待生效版本 / 旧版本占用 / 扫描问题都进数据', () {
      final snapshot = FileComponentSnapshot.fromJson(
        fileListPayload(
          pendingUpgrade: '1.0.2',
          problems: <String>['[COMPONENT_NOT_READY] xxx'],
        ),
      );
      final ocr = snapshot.itemOf('ocr')!;
      expect(ocr.hasPendingUpgrade, isTrue);
      expect(ocr.pendingUpgrade, '1.0.2');
      expect(snapshot.problems.single.contains('COMPONENT_NOT_READY'), isTrue);
      // 未装但磁盘有旧版本 ⇒ totalBytes 保留（页面提示可回收空间），sizeBytes 仍是 0
      final apk = snapshot.itemOf('apkbuilder')!;
      expect(apk.totalBytes, 78700000);
      expect(apk.sizeBytes, 0);
      expect(apk.files, -1);
      expect(fileComponentSizeText(apk), '0 B');
      // 模板摘要：present=false ⇒ 明确说缺失 + 原因
      expect(
        fileComponentTemplateText(apk).contains('宿主里没有可用的 template.apk'),
        isTrue,
      );
    });

    test('打包模板摘要：present/declaredPresent/usable 三旗标各走各的判据', () {
      // 清单声明随包但文件不在 ⇒ 才是残缺（点名 + 建议重装）
      final missing = FileComponentEntry.fromJson(
        fileComponentJson(
          id: 'apkbuilder',
          template: <String, dynamic>{
            'present': false,
            'declaredPresent': true,
            'usable': false,
            'bytes': 0,
            'reason': '[APKBUILD_TEMPLATE_MISSING] 清单 template.present=true 却找不到 ⇒ 组件包残缺，建议重装该组件',
          },
        ),
      );
      final missingText = fileComponentTemplateText(missing);
      // 标题是页面中文，code 只来自宿主 reason 原文（不新造 COMPONENT_*）
      expect(missingText.contains('建议重装该组件'), isTrue);
      expect(missingText.contains('[APKBUILD_TEMPLATE_MISSING]'), isTrue);
      expect(missingText.contains('COMPONENT_TEMPLATE_MISSING'), isFalse);
      // 清单本来就没说随包 ⇒ 属预期（不能写成「缺失」）
      final expected = FileComponentEntry.fromJson(
        fileComponentJson(
          id: 'apkbuilder',
          template: <String, dynamic>{
            'present': false,
            'declaredPresent': false,
            'usable': false,
            'bytes': 0,
            'reason': '',
          },
        ),
      );
      final expectedText = fileComponentTemplateText(expected);
      expect(expectedText.contains('属预期'), isTrue);
      expect(expectedText.contains('COMPONENT_TEMPLATE_MISSING'), isFalse);
      expect(expectedText.contains('建议重装'), isFalse);
      // 宿主对两种 present=false 都发同一个码，靠 reason 后半句区分「残缺 vs 属预期」
      expect(
        fileComponentTemplateText(
          FileComponentEntry.fromJson(
            fileComponentJson(
              id: 'apkbuilder',
              template: <String, dynamic>{
                'present': false,
                'declaredPresent': false,
                'usable': false,
                'bytes': 0,
                'reason': '[APKBUILD_TEMPLATE_MISSING] 清单 template.present=false ⇒ 属预期',
              },
            ),
          ),
        ).contains('[APKBUILD_TEMPLATE_MISSING]'),
        isTrue,
      );
      // present=true + usable=false 可能是有意的（瘦身模板不接管这条路径）⇒ 只印 reason
      final slim = FileComponentEntry.fromJson(
        fileComponentJson(
          id: 'apkbuilder',
          template: <String, dynamic>{
            'present': true,
            'declaredPresent': true,
            'usable': false,
            'bytes': 0,
            'reason': '[APKBUILD_TEMPLATE_SLIM] 瘦身模板没有 lib/ 条目，本路径不接管（回落宿主原链路）',
          },
        ),
      );
      final slimText = fileComponentTemplateText(slim);
      expect(slimText.contains('本路径不接管'), isTrue);
      expect(slimText.contains('[APKBUILD_TEMPLATE_SLIM]'), isTrue);
      expect(slimText.contains('建议重装'), isFalse);
      // 正常就位
      final ok = FileComponentEntry.fromJson(
        fileComponentJson(
          id: 'apkbuilder',
          template: <String, dynamic>{
            'present': true,
            'declaredPresent': true,
            'usable': true,
            'bytes': 78700000,
            'reason': '',
          },
        ),
      );
      expect(fileComponentTemplateText(ok).contains('打包模板已就位'), isTrue);
      expect(fileComponentTemplateText(ok).contains('MB'), isTrue);
      // 非 apkbuilder（template=null）⇒ 空串（不显示这一行）
      expect(
        fileComponentTemplateText(
          FileComponentEntry.fromJson(fileComponentJson(id: 'ocr')),
        ),
        isEmpty,
      );
    });

    test('从 zip 安装：路径校验（绝对路径 / 无 .. / .zip / 白名单）', () {
      expect(componentZipPathError(''), '请填写组件包（.zip）路径');
      expect(componentZipPathError('   '), isNotNull);
      expect(componentZipPathError('/sdcard/Download/ocr.zip'), isNull);
      expect(componentZipPathError('  /storage/emulated/0/ocr.ZIP  '), isNull);
      expect(
        componentZipPathError('/data/user/0/com.stardust.autojs/files/ocr.zip'),
        isNull,
      );
      expect(
        componentZipPathError('/data/data/com.stardust.autojs/files/x.zip'),
        isNull,
      );
      expect(componentZipPathError('relative/ocr.zip'), contains('绝对路径'));
      expect(componentZipPathError('http://x/ocr.zip'), contains('不支持 URL'));
      expect(componentZipPathError('/sdcard/../etc/ocr.zip'), contains('..'));
      expect(
        componentZipPathError('/sdcard/Download/ocr.apk'),
        contains('.zip'),
      );
      expect(componentZipPathError('/system/ocr.zip'), contains('不在允许范围'));
    });

    test('安装/停用参数：唯一构造点（id 空不传、路径 trim、replace 透传）', () {
      expect(
        fileInstallArguments(zipPath: ' /sdcard/a.zip '),
        <String, dynamic>{'zipPath': '/sdcard/a.zip', 'replace': false},
      );
      expect(
        fileInstallArguments(
          zipPath: '/sdcard/a.zip',
          id: ' ocr ',
          replace: true,
        ),
        <String, dynamic>{
          'zipPath': '/sdcard/a.zip',
          'replace': true,
          'id': 'ocr',
        },
      );
      expect(fileDeactivateArguments(' ocr '), <String, dynamic>{'id': 'ocr'});
    });

    test('安装回包：成功摘要不吹校验、失败带 code/error/hint、list 直接换', () {
      final ok = FileInstallResult.fromJson(<String, dynamic>{
        'ok': true,
        'id': 'ocr',
        'version': '1.0.1',
        'versionCode': 101,
        'files': 10,
        'shaVerified': 9,
        'replaced': false,
        'warnings': <String>[],
        'dir': fileRoot + '/ocr/1.0.1',
        'list': fileListPayload(),
      });
      expect(ok.ok, isTrue);
      expect(installSuccessText(ok).contains('已安装「ocr」 1.0.1'), isTrue);
      expect(installSuccessText(ok).contains('10 个文件'), isTrue);
      expect(installSuccessText(ok).contains('校验 9 个 SHA-256'), isTrue);
      expect(ok.list!.installedCount, 1);
      // shaVerified=0（包没声明 files）⇒ 不许显示成「已校验」
      final zero = FileInstallResult.fromJson(<String, dynamic>{
        'ok': true,
        'id': 'x',
        'version': '1',
        'files': 3,
        'shaVerified': 0,
      });
      expect(installSuccessText(zero).contains('个 SHA-256'), isFalse);
      expect(installSuccessText(zero).contains('未声明逐文件 SHA-256'), isTrue);
      final failed = FileInstallResult.fromJson(<String, dynamic>{
        'ok': false,
        'code': 'COMPONENT_VERSION_EXISTS',
        'error': '组件版本目录已存在（version=1.0.1）',
        'hint': 'bump version 后重试',
        'list': fileListPayload(),
      });
      expect(failed.ok, isFalse);
      final text = installFailureText(failed);
      expect(text.contains('[COMPONENT_VERSION_EXISTS]'), isTrue);
      expect(text.contains('建议：bump version 后重试'), isTrue);
      expect(failed.list, isNotNull);
      // 桥连 error/hint 都没给也不静默（历史教训：抛异常会被 catch 吞掉）
      expect(
        installFailureText(
          FileInstallResult.fromJson(<String, dynamic>{'ok': false}),
        ),
        contains('桥未给原因'),
      );
    });

    test('停用回包：removed/note 文案 + 失败带 code/hint + 确认文案写清影响', () {
      final done = FileDeactivateResult.fromJson(<String, dynamic>{
        'ok': true,
        'id': 'ocr',
        'removed': true,
        'note': 'ocr：已停用（目录下次启动回收）',
        'list': fileListPayload(ocrInstalled: false),
      });
      expect(done.summary.contains('已停用'), isTrue);
      expect(done.list!.installedCount, 0);
      final noop = FileDeactivateResult.fromJson(<String, dynamic>{
        'ok': true,
        'id': 'ocr',
        'removed': false,
      });
      expect(noop.summary.contains('无需停用'), isTrue);
      final failed = FileDeactivateResult.fromJson(<String, dynamic>{
        'ok': false,
        'code': 'DEACTIVATE_UNKNOWN_ID',
        'error': '组件不存在',
        'hint': '先刷新列表',
      });
      expect(failed.summary.contains('[DEACTIVATE_UNKNOWN_ID]'), isTrue);
      expect(failed.summary.contains('建议：先刷新列表'), isTrue);
      final ocr = FileComponentSnapshot.fromJson(fileListPayload())
          .itemOf('ocr')!;
      final confirm = deactivateConfirmText(ocr);
      expect(confirm.contains('OCR 组件'), isTrue);
      expect(confirm.contains('保留本机文件'), isTrue);
      expect(confirm.contains('“删除”'), isTrue);
    });

    // ---------------- 自动下载状态（task-156）----------------

    test('单组件重试回包保留其它组件状态', () {
      final initial = AutoProvisionSnapshot.fromJson(
        autoStatusPayload(
          items: [
            autoStatusJson(id: 'ocr'),
            autoStatusJson(id: 'apkbuilder', state: 'ready', version: '1.0'),
          ],
        ),
      );
      final merged = initial.merge(
        AutoProvisionSnapshot.fromJson(
          autoStatusPayload(
            items: [autoStatusJson(id: 'ocr', state: 'failed')],
          ),
        ),
      );
      expect(merged.itemOf('ocr')!.state, 'failed');
      expect(merged.itemOf('apkbuilder')!.version, '1.0');
    });

    test('自动下载状态：items 主键与 states 别名都认，字段原样解析', () {
      final snapshot = AutoProvisionSnapshot.fromJson(
        autoStatusPayload(
          retried: 'ocr',
          items: <Map<String, dynamic>>[
            autoStatusJson(
              id: 'ocr',
              state: 'downloading',
              stage: 'download',
              progressBytes: 8 * 1024 * 1024,
              totalBytes: 14753207,
              percent: 56,
              trigger: 'ocr-first-use',
            ),
            autoStatusJson(id: 'apkbuilder'),
          ],
        ),
      );
      expect(snapshot.catalogUrl, autoCatalogUrl);
      expect(snapshot.retried, 'ocr');
      expect(snapshot.items.length, 2);
      final ocr = snapshot.itemOf('ocr')!;
      expect(ocr.state, 'downloading');
      expect(ocr.stage, 'download');
      expect(ocr.progressBytes, 8 * 1024 * 1024);
      expect(ocr.totalBytes, 14753207);
      expect(ocr.percent, 56);
      expect(ocr.trigger, 'ocr-first-use');
      expect(ocr.isBusy, isTrue);
      expect(snapshot.itemOf('missing'), isNull);
      // 只有 states（别名）没有 items 也要认（宿主两个键都给，但别为小事挂掉）
      final alias = AutoProvisionSnapshot.fromJson(<String, dynamic>{
        'states': <Map<String, dynamic>>[autoStatusJson(id: 'ocr')],
      });
      expect(alias.items.single.id, 'ocr');
      // 空/坏回包不抛
      expect(
        AutoProvisionSnapshot.fromJson(const <String, dynamic>{}).items,
        isEmpty,
      );
    });

    test('自动下载文案：五态各说各的话，失败必须点名 [CODE]', () {
      // 从未尝试
      final never = autoOf(autoStatusJson(id: 'ocr'));
      expect(never.isNeverTried, isTrue);
      expect(provisionStateLabel(never), '未下载');
      expect(provisionDetailText(never).contains('尚未开始'), isTrue);
      expect(provisionDetailText(never).contains('按需下载组件包'), isTrue);
      expect(provisionDetailText(never).contains('APK'), isFalse);
      // 下载中（含百分比）
      final downloading = autoOf(
        autoStatusJson(
          id: 'ocr',
          state: 'downloading',
          stage: 'download',
          progressBytes: 5 * 1024 * 1024,
          totalBytes: 10 * 1024 * 1024,
          percent: 50,
        ),
      );
      expect(provisionStateLabel(downloading), '下载中');
      expect(provisionDetailText(downloading).contains('下载中'), isTrue);
      expect(provisionDetailText(downloading).contains('50%'), isTrue);
      // 还在拉清单（没有字节）
      final catalog = autoOf(
        autoStatusJson(id: 'ocr', state: 'downloading', stage: 'catalog'),
      );
      expect(provisionStateLabel(catalog), '获取清单中');
      expect(provisionDetailText(catalog).contains('组件清单'), isTrue);
      // 安装中
      final installing = autoOf(
        autoStatusJson(
          id: 'ocr',
          state: 'installing',
          stage: 'install',
          progressBytes: 14753207,
          totalBytes: 14753207,
          percent: 100,
        ),
      );
      expect(provisionStateLabel(installing), '安装中');
      expect(provisionDetailText(installing).contains('解压'), isTrue);
      // 已就绪
      final ready = autoOf(
        autoStatusJson(
          id: 'ocr',
          state: 'ready',
          version: '1.0.1',
          installed: true,
        ),
      );
      expect(provisionStateLabel(ready), '已就绪');
      expect(provisionDetailText(ready).contains('已就绪（1.0.1）'), isTrue);
      // 终态失败：必须点名 [CODE] 且说清「重试无意义」
      final failed = autoOf(
        autoStatusJson(
          id: 'ocr',
          state: 'failed',
          code: 'DOWNLOAD_SHA_MISMATCH',
          error: '整包 sha256 对不上（路径=/data/x）',
          hint: '让发布侧重新出包',
          retriable: false,
        ),
      );
      expect(provisionCode(failed), '[DOWNLOAD_SHA_MISMATCH]');
      final failedText = provisionDetailText(failed);
      expect(failedText.contains('[DOWNLOAD_SHA_MISMATCH]'), isTrue);
      expect(failedText.contains('整包 sha256 对不上'), isTrue);
      expect(failedText.contains('建议：让发布侧重新出包'), isTrue);
      expect(failedText.contains('重试无意义'), isTrue);
      // 瞬态失败归 idle（宿主口径）：仍然点名 + 说清等多久
      final transient = autoOf(
        autoStatusJson(
          id: 'ocr',
          code: 'CATALOG_FETCH_FAILED',
          error: '拉清单失败：连接超时',
          retryInMs: 15000,
          failures: 3,
        ),
      );
      expect(transient.isTransientFailure, isTrue);
      expect(provisionStateLabel(transient), '等待重试');
      final transientText = provisionDetailText(transient);
      expect(transientText.contains('[CATALOG_FETCH_FAILED]'), isTrue);
      expect(transientText.contains('约 15 秒后可重试'), isTrue);
      // 宿主没给 code：回退 [AUTO_STATUS_UNKNOWN]，不编造别的码
      final noCode = autoOf(autoStatusJson(id: 'ocr', code: '', error: ''));
      expect(provisionCode(noCode), '[AUTO_STATUS_UNKNOWN]');
    });

    test('进度文案：总大小未知/百分比未知都不写成 0%', () {
      // 大小未知（宿主 totalBytes<=0）
      final unknown = autoOf(
        autoStatusJson(id: 'ocr', state: 'downloading', stage: 'catalog'),
      );
      expect(provisionPercentOf(unknown), isNull);
      expect(provisionProgressText(unknown), '大小未知');
      // 已收一些但总大小未知
      final partialUnknown = autoOf(
        autoStatusJson(
          id: 'ocr',
          state: 'downloading',
          progressBytes: 2 * 1024 * 1024,
        ),
      );
      expect(provisionProgressText(partialUnknown), '已收 2.0 MB（大小未知）');
      // 宿主没算 percent（-1）但两边都有 ⇒ 自己算一个（不改口径：同一公式）
      final half = autoOf(
        autoStatusJson(
          id: 'ocr',
          state: 'downloading',
          progressBytes: 5 * 1024 * 1024,
          totalBytes: 10 * 1024 * 1024,
          percent: -1,
        ),
      );
      expect(provisionPercentOf(half), 50);
      expect(provisionProgressText(half), '5.0 MB / 10.0 MB · 50%');
      // 宿主给了 percent 就用宿主的（不重算、不覆盖）
      final hostPercent = autoOf(
        autoStatusJson(
          id: 'ocr',
          state: 'downloading',
          progressBytes: 1,
          totalBytes: 100,
          percent: 42,
        ),
      );
      expect(provisionPercentOf(hostPercent), 42);
      // 超额（不该发生）也不超 100
      final overflow = autoOf(
        autoStatusJson(
          id: 'ocr',
          state: 'downloading',
          progressBytes: 200,
          totalBytes: 100,
        ),
      );
      expect(provisionPercentOf(overflow), 100);
    });

    test('退避镜像与宿主 BACKOFF_MS 同表（2s/5s/15s/60s/300s + 封顶）', () {
      // 宿主 ComponentAutoProvisioner.BACKOFF_MS = {2s, 5s, 15s, 60s, 300s}，之后封顶 300s
      expect(provisionBackoffMs(0), 0);
      expect(provisionBackoffMs(1), 2000);
      expect(provisionBackoffMs(2), 5000);
      expect(provisionBackoffMs(3), 15000);
      expect(provisionBackoffMs(4), 60000);
      expect(provisionBackoffMs(5), 300000);
      expect(provisionBackoffMs(9), 300000);
      expect(provisionBackoffMs(99), 300000);
    });

    test('重试按钮：终态不可点、退避中不可点、从未尝试说「立即下载」', () {
      // 从未尝试 ⇒ 可点，文案「立即下载」
      final never = autoOf(autoStatusJson(id: 'ocr'));
      expect(provisionRetryEnabled(never), isTrue);
      expect(provisionRetryText(never), '立即下载');
      // 瞬态失败且退避已过 ⇒ 可点，「重试下载」
      final retryable = autoOf(
        autoStatusJson(id: 'ocr', code: 'DOWNLOAD_NETWORK_FAILED'),
      );
      expect(provisionRetryEnabled(retryable), isTrue);
      expect(provisionRetryText(retryable), '重试下载');
      // 退避窗口内 ⇒ 不可点，文案带等待时间（别让用户连点）
      final waiting = autoOf(
        autoStatusJson(
          id: 'ocr',
          code: 'DOWNLOAD_NETWORK_FAILED',
          retryInMs: 5000,
        ),
      );
      expect(provisionRetryEnabled(waiting), isFalse);
      expect(provisionRetryText(waiting), '重试（约 5 秒后可重试）');
      // 终态失败（宿主 retriable=false）⇒ 不可点，文案「不可重试」
      final permanent = autoOf(
        autoStatusJson(
          id: 'ocr',
          state: 'failed',
          code: 'DOWNLOAD_SHA_MISMATCH',
          retriable: false,
        ),
      );
      expect(provisionRetryEnabled(permanent), isFalse);
      expect(provisionRetryText(permanent), '不可重试');
      final catalog = autoOf(autoStatusJson(id: 'apkbuilder', state: 'failed',
        code: 'CATALOG_MISSING_COMPONENT', retriable: false));
      expect(provisionRetryEnabled(catalog), isTrue);
      expect(provisionRetryText(catalog), '重新检查清单');
      // 下载中 ⇒ 不可点（宿主单飞，点了也没用）
      final busy = autoOf(
        autoStatusJson(
          id: 'ocr',
          state: 'downloading',
          progressBytes: 1,
          totalBytes: 10,
          percent: 10,
        ),
      );
      expect(provisionRetryEnabled(busy), isFalse);
      // 已就绪 ⇒ 没有「重试」语义（升级走安装流程）
      final ready = autoOf(
        autoStatusJson(
          id: 'ocr',
          state: 'ready',
          version: '1.0.1',
          installed: true,
        ),
      );
      expect(provisionRetryEnabled(ready), isFalse);
    });

    test('ready 文案不把「没给校验结论」写成「已校验」', () {
      final cached = autoOf(
        autoStatusJson(
          id: 'ocr',
          state: 'ready',
          version: '1.0.1',
          installed: true,
          fromCache: true,
        ),
      );
      expect(provisionDetailText(cached).contains('未联网'), isTrue);
      final verified = autoOf(
        autoStatusJson(
          id: 'ocr',
          state: 'ready',
          version: '1.0.1',
          installed: true,
          bytes: 14753207,
          shaVerified: true,
        ),
      );
      expect(provisionDetailText(verified).contains('已校验整包 SHA-256'), isTrue);
      final unverified = autoOf(
        autoStatusJson(
          id: 'ocr',
          state: 'ready',
          version: '1.0.1',
          installed: true,
          bytes: 14753207,
          shaVerified: false,
        ),
      );
      final text = provisionDetailText(unverified);
      expect(text.contains('宿主未给整包校验结论'), isTrue);
      expect(text.contains('已校验'), isFalse);
      // 下载器 warnings 原样带出（不吞）
      final warned = autoOf(
        autoStatusJson(
          id: 'ocr',
          state: 'ready',
          version: '1.0.1',
          installed: true,
          warnings: <String>['清单未声明逐文件 SHA-256'],
        ),
      );
      expect(
        provisionWarningsText(warned).contains('清单未声明逐文件 SHA-256'),
        isTrue,
      );
      expect(provisionWarningsText(verified), '');
    });

    test('参数构造：只读查询不带 retry，重试才带 id+retry', () {
      expect(provisionStatusArguments(), isEmpty);
      expect(provisionStatusArguments(id: '   '), isEmpty);
      expect(provisionStatusArguments(id: ' ocr '), <String, dynamic>{
        'id': 'ocr',
      });
      expect(provisionRetryArguments('ocr'), <String, dynamic>{
        'id': 'ocr',
        'retry': true,
      });
    });
  });

  group('ComponentsPage 界面', () {
    late List<Map<String, dynamic>> trimRequests;
    late Map<String, dynamic> payload;
    late Map<String, dynamic> filePayload;
    var extraTools = 0;
    late List<Map<String, dynamic>> fileInstallRequests;
    late List<Map<String, dynamic>> fileDeactivateRequests;
    late List<Map<String, dynamic>> autoRequests;
    late List<String> removedFileIds;
    late Map<String, dynamic> autoPayload;

    /// 让 componentsAutoStatus 桥失败（模拟「桥/原生侧炸了」而不是「状态是 idle」）
    late bool failAutoStatus;
    late bool failActionList;
    late int packagingReads;
    late bool apkEnabled;
    late List<String> apkActions;
    late List<String> bridgeCalls;
    Completer<void>? autoRetryGate;
    Completer<void>? autoReadGate;

    setUp(() {
      GlassRefraction.preference = false;
      trimRequests = <Map<String, dynamic>>[];
      payload = listPayload();
      extraTools = 0;
      filePayload = fileListPayload();
      fileInstallRequests = <Map<String, dynamic>>[];
      fileDeactivateRequests = <Map<String, dynamic>>[];
      autoRequests = <Map<String, dynamic>>[];
      removedFileIds = <String>[];
      autoPayload = autoStatusPayload();
      failAutoStatus = false;
      failActionList = false;
      packagingReads = 0;
      apkEnabled = true;
      apkActions = [];
      bridgeCalls = [];
      autoRetryGate = null;
      autoReadGate = null;
      TestDefaultBinaryMessengerBinding.instance.defaultBinaryMessenger
          .setMockDecodedMessageHandler<String>(LocalBridge.channel, (
            message,
          ) async {
            final request = jsonDecode(message!) as Map;
            final method = request['method'];
            bridgeCalls.add(method.toString());
            if (method == 'pluginCatalog')
              return jsonEncode({
                'ok': true,
                'data': {'plugins': []},
              });
            if (method == 'updateSource' || method == 'pluginIcon')
              return jsonEncode({'ok': true, 'data': ''});
            if (method == 'pluginStates')
              return jsonEncode({
                'ok': true,
                'data': {
                  'disabled': apkEnabled ? [] : ['org.test.ocr'],
                },
              });
            if (method == 'pluginSetEnabled') {
              apkActions.add(method.toString());
              apkEnabled = (request['args'] as Map)['enabled'] == true;
              return jsonEncode({
                'ok': true,
                'data': {'enabled': apkEnabled},
              });
            }
            if (method == 'importPlugin') {
              apkActions.add(method.toString());
              return jsonEncode({
                'ok': true,
                'data': {'cancelled': true},
              });
            }
            if (method == 'componentsList') {
              packagingReads++;
              return jsonEncode(<String, dynamic>{'ok': true, 'data': payload});
            }
            if (method == 'componentsTrim') {
              final args = Map<String, dynamic>.from(request['args'] as Map);
              trimRequests.add(args);
              // 宿主的行为：写回后重新读一遍，把最新状态一起回（这里照做）
              payload = listPayload(
                items: sampleItems(opencvTrimmed: args['enabled'] != true),
              );
              return jsonEncode(<String, dynamic>{
                'ok': true,
                'data': payload,
                'action': <String, dynamic>{'id': args['id']},
              });
            }
            if (method == 'componentsFileList') {
              return jsonEncode(<String, dynamic>{
                'ok': true,
                'data': filePayload,
              });
            }
            if (method == 'componentsFileInstall') {
              final args = Map<String, dynamic>.from(request['args'] as Map);
              fileInstallRequests.add(args);
              // 契约：失败**不抛异常**，data.ok=false + code/error/hint + 最新 list。
              if (args['zipPath'].toString().contains('bad')) {
                return jsonEncode(<String, dynamic>{
                  'ok': true,
                  'data': <String, dynamic>{
                    'ok': false,
                    'code': 'COMPONENT_MANIFEST_INVALID',
                    'error': '组件包里的 component.json 不合法（字段=version）',
                    'hint': '确认组件包完整，或换一个包重试',
                    'list': failActionList
                        ? {'listError': '目录暂不可读'}
                        : filePayload,
                  },
                });
              }
              filePayload = fileListPayload(ocrInstalled: true);
              return jsonEncode(<String, dynamic>{
                'ok': true,
                'data': <String, dynamic>{
                  'ok': true,
                  'id': 'ocr',
                  'name': 'OCR 组件',
                  'version': '1.0.1',
                  'versionCode': 101,
                  'abi': 'arm64-v8a',
                  'files': 10,
                  'shaVerified': 9,
                  'replaced': false,
                  'elapsedMs': 420,
                  'warnings': <String>[],
                  'dir': fileRoot + '/ocr/1.0.1',
                  'list': filePayload,
                },
              });
            }
            if (method == 'componentsAutoStatus') {
              if (failAutoStatus) {
                return jsonEncode(<String, dynamic>{
                  'ok': false,
                  'error': '桥调用失败（夹具）：读 <id>/active 抛异常',
                });
              }
              final args = Map<String, dynamic>.from(
                (request['args'] as Map?) ?? const <String, dynamic>{},
              );
              autoRequests.add(args);
              if (args['retry'] != true && autoReadGate != null) await autoReadGate!.future;
              if (args['retry'] == true) {
                final gate = autoRetryGate;
                if (gate != null) await gate.future;
                // 宿主行为：retry 只调一次 ensureAsync（后台线程），回包是**最新状态** ——
                // 这里模拟成「已受理，正在拉清单」，页面据此显示进度条而不是假装下载完。
                // 注意给**确定**进度（percent 已知）：不确定进度条会一直动画，pumpAndSettle 永远等不到静止
                autoPayload = autoStatusPayload(
                  retried: args['id'].toString(),
                  items: <Map<String, dynamic>>[
                    for (final current in (autoPayload['items'] as List))
                      if ((current as Map)['id'] != args['id'])
                        Map<String, dynamic>.from(current),
                    autoStatusJson(
                      id: args['id'].toString(),
                      state: 'downloading',
                      stage: 'download',
                      progressBytes: 100,
                      totalBytes: 10000,
                      percent: 1,
                      trigger: 'ui-retry',
                    ),
                  ],
                );
              }
              return jsonEncode(<String, dynamic>{
                'ok': true,
                'data': autoPayload,
              });
            }
            if (method == 'toolkitCall' && (request['args'] as Map)['name'] == 'apk_component_status') {
              return jsonEncode({'ok': true, 'data': {'components': [
                {'id': 'jadx', 'name': 'JADX', 'installed': false},
                for (var i = 0; i < extraTools; i++)
                  {'id': 'tool$i', 'name': '工具 $i', 'installed': i.isEven,
                    'version': '1.0.0', 'note': '占用空间和版本信息' * (i % 10)},
              ]}});
            }
            if (method == 'toolkitCall' && (request['args'] as Map)['name'] == 'file_component_remove') {
              final id = request['args']['arguments']['id'] as String;
              removedFileIds.add(id);
              filePayload = fileListPayload(items: [fileComponentJson(id: id, dir: '$fileRoot/$id')]);
              autoPayload = autoStatusPayload(items: [autoStatusJson(id: id)]);
              return jsonEncode({'ok': true, 'data': {'installed': false, 'id': id}});
            }
            if (method == 'componentsFileDeactivate') {
              final args = Map<String, dynamic>.from(request['args'] as Map);
              fileDeactivateRequests.add(args);
              filePayload = fileListPayload(ocrInstalled: false);
              autoPayload = autoStatusPayload(
                items: [autoStatusJson(id: args['id'].toString())],
              );
              return jsonEncode(<String, dynamic>{
                'ok': true,
                'data': <String, dynamic>{
                  'ok': true,
                  'id': args['id'],
                  'removed': true,
                  'note': 'ocr：已停用（目录下次启动回收）',
                  'list': filePayload,
                },
              });
            }
            throw StateError('Unexpected request: ' + method.toString());
          });
    });

    tearDown(() {
      GlassRefraction.reset();
      TestDefaultBinaryMessengerBinding.instance.defaultBinaryMessenger
          .setMockDecodedMessageHandler<String>(LocalBridge.channel, null);
    });

    Future<void> show(
      WidgetTester tester, {
      String projectPath = '/scripts/demo',
      Size size = const Size(393, 852),
      bool dark = false,
      double textScale = 1,
    }) async {
      await tester.binding.setSurfaceSize(size);
      addTearDown(() => tester.binding.setSurfaceSize(null));
      await tester.pumpWidget(
        MaterialApp(
          theme: AppTheme.create(dark),
          builder: (context, child) => MediaQuery(
            data: MediaQuery.of(context)
                .copyWith(textScaler: TextScaler.linear(textScale)),
            child: child!,
          ),
          home: ComponentsPage(projectPath: projectPath),
        ),
      );
      await tester.pumpAndSettle();
    }

    Future<void> expandFileDetails(WidgetTester tester, String id) async {
      if (find.byKey(ValueKey('components-file-copy-' + id)).evaluate().isNotEmpty) return;
      final tile = find.byKey(ValueKey('components-file-details-' + id));
      await tester.ensureVisible(tile);
      await tester.tap(find.descendant(of: tile, matching: find.text('技术详情')));
      await tester.pumpAndSettle();
    }

    Future<void> showPollingPage(WidgetTester tester, {bool active = true}) async {
      await tester.pumpWidget(MaterialApp(home: Scaffold(body: SingleChildScrollView(
        child: ComponentsPage(key: const ValueKey('script-auto-poll-page'),
            embedded: true, showPackaging: false, active: active),
      ))));
      await tester.pump(); await tester.pump();
    }

    testWidgets('后台下载完成自动重读清单，1.0.7更新为1.0.9真实版本与大小', (tester) async {
      filePayload = fileListPayload(items: [fileComponentJson(id: 'apkbuilder',
          installed: true, version: '1.0.7', dir: '$fileRoot/apkbuilder/1.0.7', sizeBytes: 1024)]);
      autoPayload = autoStatusPayload(items: [autoStatusJson(id: 'apkbuilder',
          state: 'ready', installed: true, version: '1.0.7')]);
      await showPollingPage(tester);
      final action = find.byKey(const ValueKey('components-file-auto-retry-apkbuilder'));
      await tester.ensureVisible(action); await tester.tap(action); await tester.pump(); await tester.pump();
      expect(tester.widget<ButtonStyleButton>(action).onPressed, isNull);
      expect(autoRequests.where((args) => args['retry'] == true).length, 1);
      filePayload = fileListPayload(items: [fileComponentJson(id: 'apkbuilder',
          installed: true, version: '1.0.9', dir: '$fileRoot/apkbuilder/1.0.9', sizeBytes: 75 * 1024 * 1024)]);
      autoPayload = autoStatusPayload(items: [autoStatusJson(id: 'apkbuilder',
          state: 'ready', installed: true, version: '1.0.9')]);
      await tester.pump(const Duration(milliseconds: 810)); await tester.pump(); await tester.pump();
      final meta = tester.widget<Text>(find.byKey(const ValueKey('components-file-summary-meta-apkbuilder')));
      expect(meta.data, contains('1.0.9')); expect(meta.data, contains('75.0 MB'));
      expect(tester.widget<ButtonStyleButton>(action).onPressed, isNotNull);
      expect(find.descendant(of: action, matching: find.text('检查更新')), findsOneWidget);
      expect(bridgeCalls.where((name) => name == 'componentsFileList').length, 2);
      final reads = autoRequests.length;
      await tester.pump(const Duration(seconds: 3));
      expect(autoRequests.length, reads);
      expect(autoRequests.where((args) => args['retry'] == true).length, 1);
      expect(bridgeCalls.where((name) => name == 'componentsFileList').length, 2);
      await tester.pumpWidget(const SizedBox());
    });

    testWidgets('多个脚本组件终态只汇总读取一次，失败保留旧版且不自动下载', (tester) async {
      filePayload = fileListPayload(items: [fileComponentJson(id: 'apkbuilder',
          installed: true, version: '1.0.7', dir: '$fileRoot/apkbuilder/1.0.7')]);
      autoPayload = autoStatusPayload(items: [for (final id in ['ocr', 'apkbuilder', 'xiangqi'])
        autoStatusJson(id: id, state: 'downloading', stage: 'download', progressBytes: 50, totalBytes: 100, percent: 50)]);
      await showPollingPage(tester);
      autoPayload = autoStatusPayload(items: [
        autoStatusJson(id: 'ocr', state: 'ready', installed: true, version: '1.0.3'),
        autoStatusJson(id: 'apkbuilder', state: 'ready', installed: true, version: '1.0.7',
            code: 'DOWNLOAD_SHA_MISMATCH', error: '更新校验失败，旧版仍可用'),
        autoStatusJson(id: 'xiangqi', state: 'failed', code: 'CATALOG_MISSING_COMPONENT', error: '源未提供'),
      ]);
      await tester.pump(const Duration(milliseconds: 810)); await tester.pump(); await tester.pump();
      expect(autoRequests, [{'compact': true}, {'compact': true}]);
      expect(bridgeCalls.where((name) => name == 'componentsFileList').length, 2);
      expect(tester.widget<Text>(find.byKey(const ValueKey('components-file-summary-meta-apkbuilder'))).data, contains('1.0.7'));
      final hint = tester.widget<DegradedLine>(find.byKey(const ValueKey('components-file-hint-apkbuilder')));
      expect(hint.error, isTrue);
      await tester.pump(const Duration(seconds: 3));
      expect(autoRequests.length, 2); expect(fileInstallRequests, isEmpty);
      await tester.pumpWidget(const SizedBox());
    });

    testWidgets('脚本状态在隐藏页暂停，回来只读收敛并释放dispose定时器', (tester) async {
      filePayload = fileListPayload(items: [fileComponentJson(id: 'apkbuilder', installed: true, version: '1.0.7')]);
      autoPayload = autoStatusPayload(items: [autoStatusJson(id: 'apkbuilder', state: 'installing',
          installed: true, version: '1.0.7', progressBytes: 100, totalBytes: 100, percent: 100)]);
      await showPollingPage(tester);
      await showPollingPage(tester, active: false);
      final hiddenReads = autoRequests.length;
      await tester.pump(const Duration(seconds: 2)); expect(autoRequests.length, hiddenReads);
      filePayload = fileListPayload(items: [fileComponentJson(id: 'apkbuilder', installed: true, version: '1.0.9')]);
      autoPayload = autoStatusPayload(items: [autoStatusJson(id: 'apkbuilder', state: 'ready', installed: true, version: '1.0.9')]);
      await showPollingPage(tester);
      expect(tester.widget<Text>(find.byKey(const ValueKey('components-file-summary-meta-apkbuilder'))).data, contains('1.0.9'));
      expect(autoRequests.length, hiddenReads + 1);
      expect(autoRequests.every((args) => args['retry'] != true), isTrue);
      await tester.pumpWidget(const SizedBox());
      final doneReads = autoRequests.length;
      await tester.pump(const Duration(seconds: 2)); expect(autoRequests.length, doneReads);
    });

    testWidgets('状态桥在途不重复poll，终态只重读一份清单', (tester) async {
      autoPayload = autoStatusPayload(items: [autoStatusJson(id: 'apkbuilder',
          state: 'downloading', stage: 'download', progressBytes: 50, totalBytes: 100, percent: 50)]);
      await showPollingPage(tester);
      final gate = Completer<void>(); autoReadGate = gate;
      await tester.pump(const Duration(milliseconds: 810)); await tester.pump();
      expect(autoRequests.length, 2);
      await tester.pump(const Duration(seconds: 3)); expect(autoRequests.length, 2);
      autoPayload = autoStatusPayload(items: [autoStatusJson(id: 'apkbuilder', state: 'ready', installed: true, version: '1.0.9')]);
      filePayload = fileListPayload(items: [fileComponentJson(id: 'apkbuilder', installed: true, version: '1.0.9')]);
      gate.complete(); await tester.pump(); await tester.pump();
      expect(bridgeCalls.where((name) => name == 'componentsFileList').length, 2);
      expect(autoRequests.every((args) => args['retry'] != true), isTrue);
      await tester.pumpWidget(const SizedBox());
    });

    testWidgets('320dp 放大字体：短状态不挤说明，技术详情默认收起且可展开', (tester) async {
      payload = listPayload(
        hasProject: false,
        items: [
          componentJson(
            id: 'opencv',
            name: 'OpenCV',
            desc: '原始图像说明：lib/**/opencv*.so',
            sizeBytes: 32938256,
            compressedBytes: 13212057,
            entries: 8,
            installed: true,
            trimmed: false,
            removable: false,
            present: true,
            toggleKey: 'optimization.removeOpenCv',
            stateSource: 'default',
            note: '注意：QuickJS 依赖 OpenCV，裁剪后可能无法加载。',
          ),
        ],
      );
      await show(
        tester,
        projectPath: '',
        size: const Size(320, 2600),
        dark: true,
        textScale: 1.3,
      );
      final card = tester.getRect(
        find.byKey(const ValueKey('component-card-opencv')),
      );
      final badge = tester.getRect(
        find.byKey(const ValueKey('component-state-opencv')),
      );
      final description = tester.getRect(
        find.byKey(const ValueKey('component-description-opencv')),
      );
      expect(find.text('随包 · 只读'), findsOneWidget);
      expect(badge.width, lessThan(card.width * .4));
      expect(description.left, closeTo(card.left + 16, 1));
      expect(description.width, greaterThan(card.width * .8));
      expect(description.top, greaterThan(badge.bottom));
      final warning = tester.widget<Text>(
        find.byKey(const ValueKey('component-note-opencv')),
      );
      expect(warning.data, contains('QuickJS'));
      expect(warning.maxLines, isNull);
      final paragraph = tester.renderObject<RenderParagraph>(
        find.descendant(
          of: find.byKey(const ValueKey('component-note-opencv')),
          matching: find.byType(RichText),
        ),
      );
      expect(paragraph.didExceedMaxLines, isFalse);
      expect(paragraph.size.height, greaterThan(24));
      expect(
        find.byKey(
          const ValueKey('component-path-opencv'),
          skipOffstage: false,
        ),
        findsNothing,
      );
      expect(
        find.byKey(const ValueKey('components-source'), skipOffstage: false),
        findsNothing,
      );
      expect(
        find.byKey(const ValueKey('component-size-opencv')),
        findsOneWidget,
      );
      await tester.tap(find.text('组件详情'));
      await tester.pumpAndSettle();
      expect(
        find.byKey(const ValueKey('component-path-opencv')),
        findsOneWidget,
      );
      expect(find.text('配置：optimization.removeOpenCv'), findsOneWidget);
      await tester.tap(find.text('统计详情'));
      await tester.pumpAndSettle();
      expect(find.byKey(const ValueKey('components-source')), findsOneWidget);
      expect(tester.takeException(), isNull);
      await tester.pumpWidget(const SizedBox());
    });

    testWidgets('320dp 放大字体：裁剪操作另行靠右，大小与说明保持可见', (tester) async {
      await show(tester, size: const Size(320, 2600), textScale: 1.3);
      final card = tester.getRect(
        find.byKey(const ValueKey('component-card-opencv')),
      );
      final action = tester.getRect(
        find.byKey(const ValueKey('component-action-opencv')),
      );
      final description = tester.getRect(
        find.byKey(const ValueKey('component-description-opencv')),
      );
      expect(action.right, closeTo(card.right - 16, 1));
      expect(action.top, greaterThan(description.bottom));
      final size = tester.widget<Text>(
        find.byKey(const ValueKey('component-size-opencv')),
      );
      expect(size.data, contains('未压缩'));
      expect(size.data, contains('APK 内'));
      expect(tester.takeException(), isNull);
      await tester.pumpWidget(const SizedBox());
    });

    testWidgets('统一组件页只管理组件包，不读取APK目录或提供兼容安装入口', (tester) async {
      final records = sampleFileComponents();
      records.add(fileComponentJson(id: 'xiangqi', name: 'xiangqi',
        dir: fileRoot + '/xiangqi',
        lastError: '[COMPONENT_NOT_INSTALLED] 组件未安装（组件=xiangqi）'));
      filePayload = fileListPayload(items: records);
      autoPayload = autoStatusPayload(items: [
        ...((autoPayload['items'] as List).cast<Map<String, dynamic>>()),
        autoStatusJson(id: 'xiangqi'),
      ]);
      var apkLoaderCalls = 0;
      await tester.binding.setSurfaceSize(const Size(393, 2600));
      addTearDown(() => tester.binding.setSurfaceSize(null));
      await tester.pumpWidget(
        MaterialApp(
          theme: AppTheme.create(false),
          home: Scaffold(
            body: CatalogPage(
              plugin: true,
              unifiedComponents: true,
              revision: 0,
              loader: (_) async {
                ++apkLoaderCalls;
                return [
                {
                  'id': 'apk-ocr',
                  'name': 'OCR APK 组件',
                  'packageName': 'org.test.ocr',
                  'installed': true,
                  'version': '1.0',
                },
                ];
              },
            ),
          ),
        ),
      );
      await tester.pumpAndSettle();
      expect(find.text('OCR APK 组件'), findsNothing);
      expect(find.text('APK 组件'), findsNothing);
      expect(find.text('APK 打包组件'), findsNothing);
      expect(find.text('打包组件'), findsOneWidget);
      expect(find.text('象棋组件'), findsOneWidget);
      expect(find.byKey(const ValueKey('components-file-card-xiangqi')), findsOneWidget);
      expect(
        find.byKey(const ValueKey('components-file-card-ocr')),
        findsOneWidget,
      );
      expect(
        find.byKey(const ValueKey('components-file-install')),
        findsOneWidget,
      );
      expect(find.text('安装本地组件 APK'), findsNothing);
      expect(find.byType(Scaffold), findsOneWidget);
      expect(find.byType(AppBar), findsNothing);
      expect(packagingReads, 0);
      expect(find.text('兼容管理'), findsNothing);
      expect(find.byKey(const ValueKey('components-compatibility-boundary')), findsNothing);
      expect(find.text('安装旧版组件（兼容）'), findsNothing);
      expect(find.byType(Switch), findsNothing);
      expect(apkLoaderCalls, 0);
      expect(bridgeCalls.where((name) => name.startsWith('plugin') || name == 'localCatalog'), isEmpty);
      expect(apkActions, isEmpty);
      await tester.tap(find.byKey(const ValueKey('components-tab-packaging')));
      await tester.pumpAndSettle();
      expect(packagingReads, 1);
      expect(
        find.byKey(const ValueKey('component-card-opencv')),
        findsOneWidget,
      );
      expect(find.byType(Scaffold), findsOneWidget);
      expect(find.byType(AppBar), findsNothing);
      await tester.tap(find.byKey(const ValueKey('components-tab-local')));
      await tester.pumpAndSettle();
      expect(find.text('OCR APK 组件'), findsNothing);
      expect(
        find.byKey(const ValueKey('components-file-card-ocr')),
        findsOneWidget,
      );
      expect(packagingReads, 1);
      expect(apkLoaderCalls, 0);
      expect(bridgeCalls.where((name) => name.startsWith('plugin') || name == 'localCatalog'), isEmpty);
      expect(tester.takeException(), isNull);
      await tester.pumpWidget(const SizedBox());
    });

    testWidgets('FFmpeg 删除后仍能按需重新下载，不走 APK 安装', (tester) async {
      filePayload = fileListPayload(items: [
        fileComponentJson(id: 'ffmpeg', installed: true, version: '1.0.0',
          versionCode: 1, sizeBytes: 200, totalBytes: 200, abi: 'arm64-v8a',
          dir: '$fileRoot/ffmpeg', active: '1.0.0', versions: 1),
      ]);
      autoPayload = autoStatusPayload(items: [autoStatusJson(id: 'ffmpeg', state: 'ready')]);
      await tester.binding.setSurfaceSize(const Size(393, 1600));
      addTearDown(() => tester.binding.setSurfaceSize(null));
      await tester.pumpWidget(MaterialApp(
        theme: AppTheme.create(false),
        home: Scaffold(body: CatalogPage(plugin: true, unifiedComponents: true, revision: 0)),
      ));
      await tester.pumpAndSettle();
      final remove = find.byKey(const ValueKey('components-file-remove-ffmpeg'));
      expect(remove, findsOneWidget);
      expect(autoRequests.every((request) => request['retry'] != true), isTrue);
      await tester.ensureVisible(remove);
      await tester.tap(remove);
      await tester.pumpAndSettle();
      expect(removedFileIds, isEmpty);
      await tester.tap(find.byKey(const ValueKey('components-remove-confirm-ok')));
      await tester.pumpAndSettle();
      expect(removedFileIds, ['ffmpeg']);
      expect(remove, findsNothing);
      final retry = find.byKey(const ValueKey('components-file-auto-retry-ffmpeg'));
      await tester.ensureVisible(retry);
      await tester.tap(retry);
      await tester.pumpAndSettle();
      expect(autoRequests.where((request) => request['retry'] == true),
          [{'id': 'ffmpeg', 'retry': true}]);
      expect(find.byKey(const ValueKey('components-file-auto-progress-ffmpeg')), findsOneWidget);
      expect(apkActions, isEmpty);
      expect(tester.takeException(), isNull);
      await tester.pumpWidget(const SizedBox());
    });

    testWidgets('统一搜索只查询组件包，旧APK记录不会因包名搜索而显示', (tester) async {
      filePayload = fileListPayload(items: [
        ...sampleFileComponents(),
        fileComponentJson(id: 'apk-template'),
        fileComponentJson(id: 'yolo-sample', installed: true, version: '1.0.0'),
        fileComponentJson(id: 'ffmpeg', name: 'ffmpeg', dir: fileRoot + '/ffmpeg'),
        fileComponentJson(id: 'xiangqi', name: 'xiangqi', dir: fileRoot + '/xiangqi'),
      ]);
      await tester.binding.setSurfaceSize(const Size(393, 2600));
      addTearDown(() => tester.binding.setSurfaceSize(null));
      await tester.pumpWidget(MaterialApp(
        theme: AppTheme.create(false),
        home: Scaffold(body: CatalogPage(
          plugin: true, unifiedComponents: true, revision: 0,
          loader: (_) async => [
            {'id': 'old-ocr', 'name': '旧识别插件', 'packageName': 'org.test.ocr',
              'installed': true, 'version': '1.0'},
            {'id': 'not-installed', 'name': '未安装的旧插件', 'packageName': 'org.test.absent',
              'installed': false, 'version': '1.0'},
          ],
        )),
      ));
      await tester.pumpAndSettle();
      await tester.tap(find.byTooltip('搜索组件'));
      await tester.pumpAndSettle();
      final search = find.widgetWithText(TextField, '搜索组件名称或 ID');
      await tester.enterText(search, 'apkbuilder');
      await tester.pumpAndSettle();
      expect(find.byKey(const ValueKey('components-file-card-apkbuilder')), findsOneWidget);
      expect(find.byKey(const ValueKey('components-file-card-ocr')), findsNothing);
      expect(find.text('打包组件'), findsOneWidget);
      expect(find.text('APK 运行时模板'), findsNothing);
      await tester.enterText(search, '打包模板');
      await tester.pumpAndSettle();
      expect(find.text('APK 运行时模板'), findsOneWidget);
      expect(find.byIcon(Icons.android_outlined), findsOneWidget);
      expect(find.textContaining('首次打包独立 APK'), findsOneWidget);
      expect(find.text('打包组件'), findsNothing);
      await tester.enterText(search, 'yolo26_160.onnx');
      await tester.pumpAndSettle();
      expect(find.text('YOLO 示例模型'), findsOneWidget);
      expect(find.byIcon(Icons.center_focus_strong_outlined), findsOneWidget);
      expect(find.textContaining('目标检测示例可离线'), findsOneWidget);
      await tester.enterText(search, 'org.test.ocr');
      await tester.pumpAndSettle();
      expect(find.byKey(const ValueKey('components-file-card-apkbuilder')), findsNothing);
      expect(find.text('旧识别插件'), findsNothing);
      expect(find.text('没有匹配的组件'), findsOneWidget);
      for (final query in ['org.autojs.plugin.ffmpeg', '转码']) {
        await tester.enterText(search, query);
        await tester.pumpAndSettle();
        expect(find.byKey(const ValueKey('components-file-card-ffmpeg')), findsOneWidget);
        expect(find.text('FFmpeg 音视频组件'), findsOneWidget);
        expect(find.byIcon(Icons.movie_filter_outlined), findsOneWidget);
        expect(find.textContaining('无需另装插件 APK'), findsOneWidget);
      }
      expect(autoRequests.where((request) => request['id'] == 'ffmpeg' && request['retry'] == true), isEmpty);
      await tester.enterText(search, 'com.jdkshen.xiangqi.plugin');
      await tester.pumpAndSettle();
      expect(find.byKey(const ValueKey('components-file-card-xiangqi')), findsOneWidget);
      expect(find.text('象棋组件'), findsOneWidget);
      expect(find.text('没有匹配的组件'), findsNothing);
      await tester.enterText(search, 'org.test.absent');
      await tester.pumpAndSettle();
      expect(find.text('未安装的旧插件'), findsNothing);
      expect(find.text('没有匹配的组件'), findsOneWidget);
      expect(apkActions, isEmpty, reason: '组件搜索不能触发APK安装/停用');
      expect(bridgeCalls.where((name) => name.startsWith('plugin') || name == 'localCatalog'), isEmpty);
      expect(tester.takeException(), isNull);
      await tester.pumpWidget(const SizedBox());
    });

    testWidgets('长组件表按需创建卡片，首项仍可定位到末尾 ZIP 操作', (tester) async {
      filePayload = fileListPayload(items: [
        for (var i = 0; i < 50; i++)
          fileComponentJson(id: 'local$i', name: '组件 $i', dir: '$fileRoot/local$i'),
      ]);
      await tester.pumpWidget(const MaterialApp(
        home: Scaffold(body: CatalogPage(plugin: true, unifiedComponents: true, revision: 0)),
      ));
      await tester.pumpAndSettle();
      expect(find.byKey(const ValueKey('components-file-card-local49')), findsNothing);
      expect(find.byKey(const ValueKey('components-file-zip')), findsNothing);
      expect(bridgeCalls, isNot(contains('toolkitCall')));
      final shortcut = find.byKey(const ValueKey('components-file-local-install-local0'));
      await tester.ensureVisible(shortcut);
      await tester.tap(shortcut);
      await tester.pumpAndSettle();
      expect(find.byKey(const ValueKey('components-file-zip')).hitTestable(), findsOneWidget);
      expect(tester.takeException(), isNull);
      await tester.pumpWidget(const SizedBox());
    });

    testWidgets('中段跳到 ZIP 安装时校正按需加载后混排卡片的高度估算', (tester) async {
      extraTools = 24;
      filePayload = fileListPayload(items: [
        for (var i = 0; i < 12; i++)
          fileComponentJson(id: 'local$i', name: '组件 $i', dir: '$fileRoot/local$i'),
      ]);
      await tester.binding.setSurfaceSize(const Size(360, 680));
      addTearDown(() => tester.binding.setSurfaceSize(null));
      await tester.pumpWidget(const MaterialApp(
        home: Scaffold(body: CatalogPage(plugin: true, unifiedComponents: true, revision: 0)),
      ));
      await tester.pumpAndSettle();
      final shortcut = find.byKey(const ValueKey('components-file-local-install-local4'));
      await tester.scrollUntilVisible(shortcut, 220, scrollable: find.byType(Scrollable).first);
      await tester.pumpAndSettle();
      expect(bridgeCalls, isNot(contains('toolkitCall')));
      await tester.tap(shortcut);
      await tester.pumpAndSettle(const Duration(milliseconds: 16));
      expect(bridgeCalls.where((name) => name == 'toolkitCall').length, 1);
      expect(find.byKey(const ValueKey('components-file-zip')).hitTestable(), findsOneWidget);
      expect(tester.takeException(), isNull);
      await tester.pumpWidget(const SizedBox());
    });

    testWidgets('长列表点工具分类和搜索主动取清单，滚近工具区域时只读一次', (tester) async {
      filePayload = fileListPayload(items: [
        for (var i = 0; i < 30; i++)
          fileComponentJson(id: 'local$i', name: '组件 $i', dir: '$fileRoot/local$i'),
      ]);
      for (final access in ['category', 'search', 'scroll']) {
        bridgeCalls.clear();
        await tester.pumpWidget(const MaterialApp(
          home: Scaffold(body: CatalogPage(plugin: true, unifiedComponents: true, revision: 0)),
        ));
        await tester.pumpAndSettle();
        expect(bridgeCalls, isNot(contains('toolkitCall')));
        final row = find.byKey(const ValueKey('components-toolkit-card-jadx'));
        if (access == 'category') {
          await tester.tap(find.byKey(const ValueKey('components-category-toolkit')));
        } else if (access == 'search') {
          await tester.tap(find.byTooltip('搜索组件'));
          await tester.pumpAndSettle();
          await tester.enterText(find.byType(TextField).first, 'jadx');
        } else {
          await tester.scrollUntilVisible(row, 360,
              scrollable: find.byType(Scrollable).first, maxScrolls: 50);
        }
        await tester.pumpAndSettle();
        expect(row, findsOneWidget, reason: access);
        expect(bridgeCalls.where((name) => name == 'toolkitCall').length, 1);
        await tester.pumpWidget(const SizedBox());
      }
    });

    testWidgets('再进组件只变时间戳时复用行，清单变化仍更新', (tester) async {
      Widget page(bool active) => MaterialApp(
        home: Scaffold(body: CatalogPage(
          plugin: true, unifiedComponents: true, revision: 0, active: active,
        )),
      );
      filePayload = fileListPayload(items: [
        fileComponentJson(id: 'ocr', name: 'OCR', installed: true, version: '1.0.0'),
      ]);
      await tester.pumpWidget(page(true));
      await tester.pumpAndSettle();
      final row = find.byKey(const ValueKey('components-file-card-ocr'));
      final first = tester.widget(row);
      await tester.pumpWidget(page(false));
      await tester.pumpAndSettle();
      filePayload['measuredAt'] = 1234567;
      autoPayload['checkedAt'] = 1234567;
      await tester.pumpWidget(page(true));
      await tester.pumpAndSettle();
      expect(tester.widget(row), same(first));
      await tester.pumpWidget(page(false));
      filePayload = fileListPayload(items: [
        fileComponentJson(id: 'ocr', name: 'OCR', installed: true, version: '1.0.1'),
      ]);
      await tester.pumpWidget(page(true));
      await tester.pumpAndSettle();
      expect(tester.widget(row), isNot(same(first)));
      expect(find.textContaining('1.0.1'), findsWidgets);
      expect(bridgeCalls.where((name) => name == 'componentsFileList').length, 3);
    });

    testWidgets('未进入组件页不读取目录，进入和刷新仅调用文件组件桥', (tester) async {
      Widget page(bool active, int revision) => MaterialApp(
        home: Scaffold(body: CatalogPage(
          key: const ValueKey('component-hub-lifecycle'),
          plugin: true, unifiedComponents: true, revision: revision, active: active,
          loader: (_) async => throw StateError('APK目录不应在组件中心读取'),
        )),
      );
      await tester.pumpWidget(page(false, 0));
      await tester.pumpAndSettle();
      expect(bridgeCalls, isEmpty);
      await tester.pumpWidget(page(true, 0));
      await tester.pumpAndSettle();
      expect(bridgeCalls.where((name) => name == 'componentsFileList').length, 1);
      expect(bridgeCalls.where((name) => name == 'componentsAutoStatus').length, 1);
      await tester.tap(find.byTooltip('刷新组件'));
      await tester.pumpAndSettle();
      expect(bridgeCalls.where((name) => name == 'componentsFileList').length, 2);
      expect(bridgeCalls.where((name) => name == 'componentsAutoStatus').length, 2);
      await tester.pumpWidget(page(false, 1));
      await tester.pumpAndSettle();
      expect(bridgeCalls.where((name) => name == 'componentsFileList').length, 2);
      await tester.pumpWidget(page(true, 1));
      await tester.pumpAndSettle();
      expect(bridgeCalls.where((name) => name == 'componentsFileList').length, 3);
      expect(bridgeCalls.where((name) => name == 'componentsAutoStatus').length, 3);
      expect(bridgeCalls.where((name) => name.startsWith('plugin') || name == 'localCatalog'), isEmpty);
      expect(autoRequests.every((args) => args['retry'] != true), isTrue,
        reason: '打开和刷新不应自动安装组件');
      expect(tester.takeException(), isNull);
      await tester.pumpWidget(const SizedBox());
    });

    testWidgets('象棋组件使用真实文件组件下载动作，APK路径不能送安装桥', (tester) async {
      filePayload = fileListPayload(items: [
        fileComponentJson(id: 'xiangqi', name: 'xiangqi', dir: fileRoot + '/xiangqi'),
      ]);
      autoPayload = autoStatusPayload(items: [autoStatusJson(id: 'xiangqi')]);
      await tester.binding.setSurfaceSize(const Size(393, 1600));
      addTearDown(() => tester.binding.setSurfaceSize(null));
      await tester.pumpWidget(MaterialApp(
        theme: AppTheme.create(false),
        home: Scaffold(body: CatalogPage(plugin: true, unifiedComponents: true, revision: 0)),
      ));
      await tester.pumpAndSettle();
      expect(find.text('象棋组件'), findsOneWidget);
      final download = find.byKey(const ValueKey('components-file-auto-retry-xiangqi'));
      await tester.ensureVisible(download);
      await tester.tap(download);
      await tester.pumpAndSettle();
      expect(autoRequests.last, {'id': 'xiangqi', 'retry': true});
      expect(find.byKey(const ValueKey('components-file-auto-progress-xiangqi')), findsOneWidget);
      final zip = find.byKey(const ValueKey('components-file-zip'));
      await tester.ensureVisible(zip);
      await tester.enterText(zip, '/sdcard/Download/xiangqi.apk');
      final install = find.byKey(const ValueKey('components-file-install'));
      await tester.ensureVisible(install);
      await tester.tap(install);
      await tester.pumpAndSettle();
      expect(fileInstallRequests, isEmpty);
      expect(bridgeCalls.where((name) => name.startsWith('plugin') || name == 'installPlugin'), isEmpty);
      expect(tester.takeException(), isNull);
      await tester.pumpWidget(const SizedBox());
    });

    testWidgets('故障长文默认收口，正常卡片不露路径，展开和复制仍保留完整诊断', (tester) async {
      const tail = 'diagnostic-complete-tail';
      final raw = '[COMPONENT_NOT_INSTALLED] /data/user/0/example/files/components/apkbuilder '
          + List.filled(14, '完整错误与重复诊断说明。').join() + tail;
      filePayload = fileListPayload();
      final entries = filePayload['items'] as List;
      final builder = entries.firstWhere((item) => item['id'] == 'apkbuilder') as Map;
      builder['lastError'] = raw;
      builder['note'] = raw;
      autoPayload = autoStatusPayload(items: [
        autoStatusJson(id: 'apkbuilder', state: 'failed', code: 'CATALOG_MISSING_COMPONENT',
          error: '[CATALOG_MISSING_COMPONENT] ' + raw, hint: raw, retriable: false),
        autoStatusJson(id: 'ocr', state: 'ready', version: '1.0.1', installed: true)
          ..['warnings'] = [raw],
      ]);
      String? copied;
      TestDefaultBinaryMessengerBinding.instance.defaultBinaryMessenger
          .setMockMethodCallHandler(SystemChannels.platform, (call) async {
        if (call.method == 'Clipboard.setData') copied = (call.arguments as Map)['text'] as String;
        return null;
      });
      addTearDown(() => TestDefaultBinaryMessengerBinding.instance.defaultBinaryMessenger
          .setMockMethodCallHandler(SystemChannels.platform, null));
      await tester.binding.setSurfaceSize(const Size(320, 852));
      addTearDown(() => tester.binding.setSurfaceSize(null));
      await tester.pumpWidget(MaterialApp(
        builder: (_, child) => MediaQuery(data: const MediaQueryData(
          size: Size(320, 852), textScaler: TextScaler.linear(1.4)), child: child!),
        home: const Scaffold(body: SingleChildScrollView(child: ComponentsPage(
          embedded: true, showPackaging: false, unified: true))),
      ));
      await tester.pumpAndSettle();
      final card = find.byKey(const ValueKey('components-file-card-apkbuilder'));
      expect(tester.getSize(card).height, lessThan(360));
      final badge = find.byKey(const ValueKey('components-file-state-apkbuilder'));
      expect(tester.getRect(badge).right, closeTo(tester.getRect(card).right - 16, 1));
      expect(find.byKey(const ValueKey('components-file-reason-apkbuilder')), findsNothing);
      expect(find.textContaining(tail), findsNothing);
      expect(find.textContaining('/data/user/0/'), findsNothing);
      expect(find.textContaining('versionCode'), findsNothing);
      final hint = tester.widget<DegradedLine>(find.byKey(
        const ValueKey('components-file-hint-apkbuilder')));
      expect(hint.error, isTrue);
      expect(hint.text, contains('下载源暂未提供此组件'));
      expect(hint.text, isNot(contains('COMPONENT_NOT_INSTALLED')));
      expect(find.byKey(const ValueKey('components-file-deactivate-ocr')), findsOneWidget);
      await expandFileDetails(tester, 'apkbuilder');
      final diagnostic = tester.widget<DegradedLine>(find.byKey(
        const ValueKey('components-file-auto-apkbuilder')));
      expect(diagnostic.text, contains(tail));
      expect(diagnostic.maxLines, isNull);
      final copy = find.byKey(const ValueKey('components-file-copy-apkbuilder'));
      await tester.ensureVisible(copy);
      await tester.tap(copy);
      await tester.pumpAndSettle();
      expect(copied, contains(tail));
      expect(copied, contains('/data/user/0/example'));
      expect(copied, contains('CATALOG_MISSING_COMPONENT'));
      expect(tester.takeException(), isNull);
      await tester.pumpWidget(const SizedBox());
    });

    testWidgets('警告在单行默认样式下仍完整换行，实际段落未截断', (tester) async {
      payload = listPayload(items: [{...sampleItems()[1], 'note':
        '注意：libquickjs_jni.so 直接依赖 libopencv_java5.so，裁剪后 QuickJS 可能加载失败。'}]);
      await tester.binding.setSurfaceSize(const Size(320, 1800));
      addTearDown(() => tester.binding.setSurfaceSize(null));
      await tester.pumpWidget(
        MaterialApp(
          theme: AppTheme.create(true),
          builder: (context, child) => DefaultTextStyle(
            style: Theme.of(context).textTheme.bodyMedium!,
            maxLines: 1,
            overflow: TextOverflow.ellipsis,
            child: child!,
          ),
          home: const ComponentsPage(),
        ),
      );
      await tester.pumpAndSettle();
      final rich = find.descendant(
        of: find.byKey(const ValueKey('component-note-opencv')),
        matching: find.byType(RichText),
      );
      final paragraph = tester.renderObject<RenderParagraph>(rich);
      expect(paragraph.didExceedMaxLines, isFalse);
      expect(paragraph.maxLines, isNull);
      expect(paragraph.size.height, greaterThan(24));
      expect(tester.takeException(), isNull);
      await tester.pumpWidget(const SizedBox());
    });

    testWidgets('四张组件卡都在，模板是只读（没有操作按钮）', (tester) async {
      await show(tester);
      for (final id in <String>['ocr', 'opencv', 'nodejs', 'template']) {
        expect(
          find.byKey(ValueKey('component-card-' + id), skipOffstage: false),
          findsOneWidget,
        );
      }
      expect(
        find.byKey(const ValueKey('component-action-template')),
        findsNothing,
      );
      expect(
        find.byKey(
          const ValueKey('component-action-opencv'),
          skipOffstage: false,
        ),
        findsOneWidget,
      );
      expect(find.text('组件管理'), findsOneWidget);
      expect(
        find.byKey(const ValueKey('components-total'), skipOffstage: false),
        findsOneWidget,
      );
      expect(tester.takeException(), isNull);
      await tester.pumpWidget(const SizedBox());
    });

    testWidgets('点「移除（不随包）」只发 componentsTrim（path+id+enabled+revision）', (
      tester,
    ) async {
      await show(tester);
      final button = find.byKey(
        const ValueKey('component-action-opencv'),
        skipOffstage: false,
      );
      await tester.ensureVisible(button);
      await tester.tap(button);
      await tester.pumpAndSettle();
      expect(trimRequests.length, 1);
      expect(trimRequests.single, <String, dynamic>{
        'path': '/scripts/demo',
        'id': 'opencv',
        'enabled': false,
        'revision': 'rev-1',
      });
      // 状态跟着宿主回包走：变成「已裁剪」，按钮变成「恢复随包」
      expect(find.text('已裁剪', skipOffstage: false), findsWidgets);
      await tester.pumpWidget(const SizedBox());
    });

    testWidgets('未指定工程时明确说出来，且没有可点的裁剪按钮', (tester) async {
      // 宿主回包 hasProject=false ⇒ 后端把这些项标成 removable=false、stateSource=default
      payload = listPayload(
        hasProject: false,
        items: <Map<String, dynamic>>[
          componentJson(
            id: 'opencv',
            name: 'OpenCV',
            desc: '图像处理原生库',
            sizeBytes: 100,
            compressedBytes: 50,
            entries: 1,
            installed: true,
            trimmed: false,
            removable: false,
            present: true,
            toggleKey: 'optimization.removeOpenCv',
            stateSource: 'default',
          ),
        ],
      );
      await show(tester, projectPath: '');
      expect(
        find.byKey(
          const ValueKey('components-readonly-reason'),
          skipOffstage: false,
        ),
        findsOneWidget,
      );
      expect(
        find.byKey(
          const ValueKey('component-action-opencv'),
          skipOffstage: false,
        ),
        findsNothing,
      );
      expect(find.text('随包 · 只读', skipOffstage: false), findsWidgets);
      expect(tester.takeException(), isNull);
      await tester.pumpWidget(const SizedBox());
    });

    testWidgets('文件形态组件节：已装/未装两条都显示，未装点名原因，旧版本占用可见', (tester) async {
      // 高视口：文件形态节在页面底部，够高免得每步都滚动（页面本身仍可滚）
      filePayload = fileListPayload(pendingUpgrade: '1.0.2');
      await show(tester, size: const Size(393, 2600));
      expect(
        find.byKey(
          const ValueKey('components-file-section'),
          skipOffstage: false,
        ),
        findsOneWidget,
      );
      expect(
        find.byKey(
          const ValueKey('components-file-card-ocr'),
          skipOffstage: false,
        ),
        findsOneWidget,
      );
      expect(
        find.byKey(
          const ValueKey('components-file-card-apkbuilder'),
          skipOffstage: false,
        ),
        findsOneWidget,
      );
      expect(find.text('已装', skipOffstage: false), findsWidgets);
      expect(find.text('未安装', skipOffstage: false), findsWidgets);
      // 未装原因要点名（不许只写「不可用」）
      await expandFileDetails(tester, 'apkbuilder');
      final reason = tester.widget<DegradedLine>(
        find.byKey(
          const ValueKey('components-file-reason-apkbuilder'),
          skipOffstage: false,
        ),
      );
      expect(reason.text.contains('[COMPONENT_NOT_INSTALLED]'), isTrue);
      // 已装那条给「停用」；未装那条不给
      expect(
        find.byKey(
          const ValueKey('components-file-deactivate-ocr'),
          skipOffstage: false,
        ),
        findsOneWidget,
      );
      expect(
        find.byKey(
          const ValueKey('components-file-deactivate-apkbuilder'),
          skipOffstage: false,
        ),
        findsNothing,
      );
      // 目录 / 大小 / 旧版本占用 / 根目录
      await expandFileDetails(tester, 'ocr');
      final dirText = tester.widget<Text>(
        find.byKey(
          const ValueKey('components-file-dir-ocr'),
          skipOffstage: false,
        ),
      );
      expect(dirText.data, '目录：' + fileRoot + '/ocr/1.0.1');
      expect(find.text('2.4 MB · 10 个文件', skipOffstage: false), findsOneWidget);
      expect(
        find.byKey(
          const ValueKey('components-file-leftover-apkbuilder'),
          skipOffstage: false,
        ),
        findsOneWidget,
      );
      expect(
        find.byKey(const ValueKey('components-file-root'), skipOffstage: false),
        findsOneWidget,
      );
      // 待生效版本（只有真机装第二个版本才出现；这里用固定回包断言文案）
      await expandFileDetails(tester, 'ocr');
      final pending = tester.widget<DegradedLine>(
        find.byKey(
          const ValueKey('components-file-pending-ocr'),
          skipOffstage: false,
        ),
      );
      expect(pending.text.contains('1.0.2'), isTrue);
      expect(pending.text.contains('重启 App 后生效'), isTrue);
      // 未装行的 note 与 lastError 互补（都要显示，别浪费宿主给的结论）
      await expandFileDetails(tester, 'apkbuilder');
      final note = tester.widget<DegradedLine>(
        find.byKey(
          const ValueKey('components-file-note-apkbuilder'),
          skipOffstage: false,
        ),
      );
      expect(note.text.contains('78 MB 运行时模板'), isTrue);
      // 模板摘要直接用宿主的 present/usable/reason（不自己写判据）
      await expandFileDetails(tester, 'apkbuilder');
      final template = tester.widget<DegradedLine>(
        find.byKey(
          const ValueKey('components-file-template-apkbuilder'),
          skipOffstage: false,
        ),
      );
      expect(template.text.contains('模板缺失'), isTrue);
      expect(template.text.contains('建议重装该组件'), isTrue);
      // code 来自宿主 reason 原文（页面不造码）
      expect(template.text.contains('[APKBUILD_TEMPLATE_MISSING]'), isTrue);
      expect(template.text.contains('COMPONENT_TEMPLATE_MISSING'), isFalse);
      expect(tester.takeException(), isNull);
      await tester.pumpWidget(const SizedBox());
    });

    testWidgets(
      '从 zip 安装：填路径 → 发 componentsFileInstall（zipPath+replace，无 id）→ 用回包 list 刷新',
      (tester) async {
        filePayload = fileListPayload(ocrInstalled: false);
        await show(tester, size: const Size(393, 2600));
        expect(find.text('未安装', skipOffstage: false), findsWidgets);
        await tester.enterText(
          find.byKey(const ValueKey('components-file-zip')),
          '/sdcard/Download/ocr.zip',
        );
        await tester.pump();
        // 合法路径不显示校验错误
        expect(
          find.byKey(const ValueKey('components-file-zip-error')),
          findsNothing,
        );
        await tester.tap(find.byKey(const ValueKey('components-file-install')));
        await tester.pumpAndSettle();
        expect(fileInstallRequests.length, 1);
        expect(fileInstallRequests.single, <String, dynamic>{
          'zipPath': '/sdcard/Download/ocr.zip',
          'replace': false,
        });
        final note = tester.widget<DegradedLine>(
          find.byKey(
            const ValueKey('components-file-action-note'),
            skipOffstage: false,
          ),
        );
        expect(note.text.contains('已安装「ocr」'), isTrue);
        expect(note.text.contains('10 个文件'), isTrue);
        // 回包里的 list 直接换掉页面数据（OCR 变已装）
        expect(find.text('已安装 1 / 2 个', skipOffstage: false), findsOneWidget);
        expect(tester.takeException(), isNull);
        await tester.pumpWidget(const SizedBox());
      },
    );

    testWidgets('安装失败：data.ok=false 时显示 code/error/hint（不静默、不抛）', (
      tester,
    ) async {
      filePayload = fileListPayload(ocrInstalled: false);
      await show(tester, size: const Size(393, 2600));
      await tester.enterText(
        find.byKey(const ValueKey('components-file-zip')),
        '/sdcard/Download/bad.zip',
      );
      await tester.pump();
      await tester.tap(find.byKey(const ValueKey('components-file-install')));
      await tester.pumpAndSettle();
      expect(fileInstallRequests.length, 1);
      final error = tester.widget<DegradedLine>(
        find.byKey(
          const ValueKey('components-file-action-error'),
          skipOffstage: false,
        ),
      );
      expect(error.text.contains('[COMPONENT_MANIFEST_INVALID]'), isTrue);
      expect(error.text.contains('建议：确认组件包完整'), isTrue);
      // 失败回包里的 list 也要被采用（页面不崩、条目仍在）
      expect(
        find.byKey(
          const ValueKey('components-file-card-ocr'),
          skipOffstage: false,
        ),
        findsOneWidget,
      );
      expect(tester.takeException(), isNull);
      await tester.pumpWidget(const SizedBox());
    });

    testWidgets('非法路径：边输边提示，点安装只提示不发桥', (tester) async {
      await show(tester, size: const Size(393, 2600));
      await tester.enterText(
        find.byKey(const ValueKey('components-file-zip')),
        'Download/ocr.zip',
      );
      await tester.pump();
      expect(
        find.byKey(
          const ValueKey('components-file-zip-error'),
          skipOffstage: false,
        ),
        findsOneWidget,
      );
      await tester.tap(find.byKey(const ValueKey('components-file-install')));
      await tester.pumpAndSettle();
      expect(fileInstallRequests, isEmpty);
      expect(
        find.byKey(
          const ValueKey('components-file-action-error'),
          skipOffstage: false,
        ),
        findsOneWidget,
      );
      expect(tester.takeException(), isNull);
      await tester.pumpWidget(const SizedBox());
    });

    testWidgets('停用：二次确认（取消不发、确认才发）→ 按回包 list 刷新成未装', (tester) async {
      await show(tester, size: const Size(393, 2600));
      await tester.tap(
        find.byKey(const ValueKey('components-file-deactivate-ocr')),
      );
      await tester.pumpAndSettle();
      expect(
        find.byKey(const ValueKey('components-file-deactivate-confirm')),
        findsOneWidget,
      );
      expect(fileDeactivateRequests, isEmpty);
      // 取消：不发桥
      await tester.tap(find.widgetWithText(TextButton, '取消'));
      await tester.pumpAndSettle();
      expect(
        find.byKey(const ValueKey('components-file-deactivate-confirm')),
        findsNothing,
      );
      expect(fileDeactivateRequests, isEmpty);
      // 确认：发 {id: ocr}
      await tester.tap(
        find.byKey(const ValueKey('components-file-deactivate-ocr')),
      );
      await tester.pumpAndSettle();
      await tester.tap(
        find.byKey(const ValueKey('components-file-deactivate-confirm-ok')),
      );
      await tester.pumpAndSettle();
      expect(fileDeactivateRequests.single, <String, dynamic>{'id': 'ocr'});
      // 回包 list：ocr 变未装 ⇒ 停用按钮消失、状态变「未安装 [CODE]」
      expect(
        find.byKey(
          const ValueKey('components-file-deactivate-ocr'),
          skipOffstage: false,
        ),
        findsNothing,
      );
      expect(find.text('未安装', skipOffstage: false), findsWidgets);
      expect(tester.takeException(), isNull);
      await tester.pumpWidget(const SizedBox());
    });

    for (final id in ['ocr', 'apkbuilder', 'xiangqi']) {
      testWidgets('统一组件页 $id 已就绪时可显式检查更新并阻止重复请求', (tester) async {
        filePayload = fileListPayload(items: [fileComponentJson(
          id: id, name: fileComponentNameForId(id), installed: true,
          version: '1.0.2', dir: '$fileRoot/$id/1.0.2',
        )]);
        // A ready host state can mark retries unnecessary; checking for a new
        // version must still be possible without pretending it is a failed job.
        autoPayload = autoStatusPayload(items: [autoStatusJson(
          id: id, state: 'ready', installed: true, version: '1.0.2',
          retriable: false, retryInMs: 60000,
        )]);
        await tester.binding.setSurfaceSize(const Size(393, 1800));
        addTearDown(() => tester.binding.setSurfaceSize(null));
        await tester.pumpWidget(MaterialApp(
          theme: AppTheme.create(false),
          home: Scaffold(body: CatalogPage(
            plugin: true, unifiedComponents: true, revision: 0,
          )),
        ));
        await tester.pumpAndSettle();
        final action = find.byKey(ValueKey('components-file-auto-retry-$id'));
        expect(find.descendant(of: action, matching: find.text('检查更新')), findsOneWidget);
        expect(tester.widget<ButtonStyleButton>(action).onPressed, isNotNull);
        expect(autoRequests, [{'compact': true}]);
        // Ordinary page refresh only reads snapshots; an update requires a tap.
        await tester.tap(find.byTooltip('刷新组件'));
        await tester.pumpAndSettle();
        expect(autoRequests.every((args) => args['retry'] != true), isTrue);
        final gate = Completer<void>();
        autoRetryGate = gate;
        await tester.ensureVisible(action);
        await tester.tap(action);
        await tester.pump();
        expect(autoRequests.where((args) => args['retry'] == true).toList(), [
          {'id': id, 'retry': true},
        ]);
        expect(tester.widget<ButtonStyleButton>(action).onPressed, isNull);
        expect(find.descendant(of: action, matching: find.text('处理中')), findsOneWidget);
        await tester.tap(action);
        await tester.pump();
        expect(autoRequests.where((args) => args['retry'] == true).length, 1);
        gate.complete();
        await tester.pumpAndSettle();
        expect(tester.widget<ButtonStyleButton>(action).onPressed, isNull);
        expect(find.descendant(of: action, matching: find.text('处理中')), findsOneWidget);
        expect(fileInstallRequests, isEmpty);
        expect(apkActions, isEmpty);
        expect(tester.takeException(), isNull);
        await tester.pumpWidget(const SizedBox());
      });
    }

    testWidgets('ready 组件停用后回读 idle 并恢复下载按钮', (tester) async {
      autoPayload = autoStatusPayload(
        items: [
          autoStatusJson(
            id: 'ocr',
            state: 'ready',
            installed: true,
            version: '1.0.1',
          ),
        ],
      );
      await show(tester, size: const Size(393, 2800));
      await tester.tap(
        find.byKey(const ValueKey('components-file-deactivate-ocr')),
      );
      await tester.pumpAndSettle();
      await tester.tap(
        find.byKey(const ValueKey('components-file-deactivate-confirm-ok')),
      );
      await tester.pumpAndSettle();
      final button = tester.widget<ButtonStyleButton>(
        find.byKey(
          const ValueKey('components-file-auto-retry-ocr'),
          skipOffstage: false,
        ),
      );
      expect(button.onPressed, isNotNull);
      await expandFileDetails(tester, 'ocr');
      final line = tester.widget<DegradedLine>(
        find.byKey(
          const ValueKey('components-file-auto-ocr'),
          skipOffstage: false,
        ),
      );
      expect(line.text, contains('尚未开始'));
      expect(tester.takeException(), isNull);
      await tester.pumpWidget(const SizedBox());
    });

    testWidgets('自动下载状态：下载中显示进度条+百分比，ready 显示版本，源地址可见', (tester) async {
      autoPayload = autoStatusPayload(
        items: <Map<String, dynamic>>[
          autoStatusJson(
            id: 'ocr',
            state: 'downloading',
            stage: 'download',
            progressBytes: 7376603,
            totalBytes: 14753207,
            percent: 50,
            trigger: 'ocr-first-use',
          ),
          autoStatusJson(
            id: 'apkbuilder',
            state: 'ready',
            version: '1.2.0',
            installed: true,
          ),
        ],
      );
      await show(tester, size: const Size(393, 2600));
      // 进度条：宿主给了 percent ⇒ 确定进度条 50%
      final bar = tester.widget<LinearProgressIndicator>(
        find.byKey(
          const ValueKey('components-file-auto-progress-ocr'),
          skipOffstage: false,
        ),
      );
      expect(bar.value, closeTo(0.5, 0.001));
      await expandFileDetails(tester, 'ocr');
      final line = tester.widget<DegradedLine>(
        find.byKey(
          const ValueKey('components-file-auto-ocr'),
          skipOffstage: false,
        ),
      );
      expect(line.text.contains('下载中'), isTrue);
      expect(line.text.contains('50%'), isTrue);
      expect(line.text.contains('14.1 MB'), isTrue);
      // ready 那条给「已就绪（版本）」
      await expandFileDetails(tester, 'apkbuilder');
      final readyLine = tester.widget<DegradedLine>(
        find.byKey(
          const ValueKey('components-file-auto-apkbuilder'),
          skipOffstage: false,
        ),
      );
      expect(readyLine.text.contains('已就绪'), isTrue);
      expect(readyLine.text.contains('1.2.0'), isTrue);
      // 自动下载源地址（诊断用；宿主给什么显示什么）
      final catalog = tester.widget<Text>(
        find.byKey(
          const ValueKey('components-file-auto-catalog'),
          skipOffstage: false,
        ),
      );
      expect(catalog.data, '自动下载源：' + autoCatalogUrl);
      // 下载中不给可点的重试（宿主单飞）
      final retry = tester.widget<ButtonStyleButton>(
        find.byKey(
          const ValueKey('components-file-auto-retry-ocr'),
          skipOffstage: false,
        ),
      );
      expect(retry.onPressed, isNull);
      expect(tester.takeException(), isNull);
      await tester.pumpWidget(const SizedBox());
    });

    testWidgets('下载在创建目录前失败也显示原因与重试', (tester) async {
      filePayload = fileListPayload(items: []);
      autoPayload = autoStatusPayload(
        items: [
          autoStatusJson(
            id: 'ocr',
            state: 'failed',
            code: 'CATALOG_FETCH_FAILED',
            error: '首次清单连接失败',
            retriable: true,
          ),
        ],
      );
      await show(tester, size: const Size(393, 2600));
      expect(
        find.byKey(
          const ValueKey('components-file-card-ocr'),
          skipOffstage: false,
        ),
        findsOneWidget,
      );
      await expandFileDetails(tester, 'ocr');
      final line = tester.widget<DegradedLine>(
        find.byKey(
          const ValueKey('components-file-auto-ocr'),
          skipOffstage: false,
        ),
      );
      expect(line.text, contains('首次清单连接失败'));
      expect(tester.takeException(), isNull);
      await tester.pumpWidget(const SizedBox());
    });

    testWidgets('安装后列表回读失败保留原列表并显示错误', (tester) async {
      failActionList = true;
      await show(tester, size: const Size(393, 3000));
      await tester.enterText(
        find.byKey(const ValueKey('components-file-zip')),
        '/sdcard/Download/bad.zip',
      );
      await tester.tap(find.byKey(const ValueKey('components-file-install')));
      await tester.pumpAndSettle();
      expect(
        find.byKey(
          const ValueKey('components-file-card-ocr'),
          skipOffstage: false,
        ),
        findsOneWidget,
      );
      final line = tester.widget<DegradedLine>(
        find.byKey(
          const ValueKey('components-file-error'),
          skipOffstage: false,
        ),
      );
      expect(line.text, contains('目录暂不可读'));
      expect(tester.takeException(), isNull);
      await tester.pumpWidget(const SizedBox());
    });

    testWidgets('自动下载失败：显示 [CODE] 与建议，点重试只发 {id, retry:true}', (tester) async {
      autoPayload = autoStatusPayload(
        items: <Map<String, dynamic>>[
          autoStatusJson(id: 'ocr'),
          autoStatusJson(
            id: 'apkbuilder',
            code: 'CATALOG_FETCH_FAILED',
            error: '拉清单失败：连接超时（catalog=' + autoCatalogUrl + '）',
            hint: '确认手机与更新源在同一 LAN，然后重试',
            failures: 2,
          ),
        ],
      );
      await show(tester, size: const Size(393, 2600));
      await expandFileDetails(tester, 'apkbuilder');
      final line = tester.widget<DegradedLine>(
        find.byKey(
          const ValueKey('components-file-auto-apkbuilder'),
          skipOffstage: false,
        ),
      );
      // 瞬态失败：点名 [CODE] + 原因 + 建议（灰字，不是红字）
      expect(line.text.contains('[CATALOG_FETCH_FAILED]'), isTrue);
      expect(line.text.contains('连接超时'), isTrue);
      expect(line.error, isFalse);
      final button = find.byKey(
        const ValueKey('components-file-auto-retry-apkbuilder'),
        skipOffstage: false,
      );
      await tester.ensureVisible(button);
      await tester.tap(button);
      await tester.pumpAndSettle();
      // 第一次是进页面时的**只读**查询（不带 retry），第二次才是用户点重试（带 retry:true）
      expect(autoRequests.length, 2);
      expect(autoRequests.first, {'compact': true});
      expect(autoRequests.last, <String, dynamic>{
        'id': 'apkbuilder',
        'retry': true,
      });
      // 回包是最新状态（下载中）⇒ 页面立刻显示进度条，而不是假装装好
      expect(
        find.byKey(
          const ValueKey('components-file-auto-progress-apkbuilder'),
          skipOffstage: false,
        ),
        findsOneWidget,
      );
      expect(tester.takeException(), isNull);
      await tester.pumpWidget(const SizedBox());
    });

    testWidgets('清单永久错误可显式重查，普通刷新保持只读', (tester) async {
      autoPayload = autoStatusPayload(items: [
        autoStatusJson(id: 'apkbuilder', state: 'failed',
          code: 'CATALOG_MISSING_COMPONENT', error: '当前清单没有该组件', retriable: false),
      ]);
      await show(tester, size: const Size(393, 2600));
      final retry = find.byKey(const ValueKey('components-file-auto-retry-apkbuilder'));
      expect(tester.widget<ButtonStyleButton>(retry).onPressed, isNotNull);
      expect(find.text('重新检查清单'), findsOneWidget);
      await tester.tap(find.byKey(const ValueKey('components-refresh')));
      await tester.pumpAndSettle();
      expect(autoRequests.every((args) => args['retry'] != true), isTrue);
      await tester.ensureVisible(retry);
      await tester.tap(retry);
      await tester.pumpAndSettle();
      expect(autoRequests.last, {'id': 'apkbuilder', 'retry': true});
      expect(find.byKey(const ValueKey('components-file-auto-progress-apkbuilder')), findsOneWidget);
      expect(tester.widget<ButtonStyleButton>(retry).onPressed, isNull);
      expect(tester.takeException(), isNull);
      await tester.pumpWidget(const SizedBox());
    });

    testWidgets('自动下载终态失败：红字 + [CODE] + 重试按钮禁用（宿主播 retriable=false）', (
      tester,
    ) async {
      autoPayload = autoStatusPayload(
        items: <Map<String, dynamic>>[
          autoStatusJson(id: 'ocr'),
          autoStatusJson(
            id: 'apkbuilder',
            state: 'failed',
            code: 'DOWNLOAD_SHA_MISMATCH',
            error:
                '整包 sha256 对不上（路径=' +
                fileRoot +
                '/.download-apkbuilder-1.0.zip.part）',
            hint: '让发布侧重新出包并更新 components.json',
            retriable: false,
          ),
        ],
      );
      await show(tester, size: const Size(393, 2600));
      await expandFileDetails(tester, 'apkbuilder');
      final line = tester.widget<DegradedLine>(
        find.byKey(
          const ValueKey('components-file-auto-apkbuilder'),
          skipOffstage: false,
        ),
      );
      expect(line.error, isTrue);
      expect(line.text.contains('[DOWNLOAD_SHA_MISMATCH]'), isTrue);
      expect(line.text.contains('重试无意义'), isTrue);
      final button = tester.widget<ButtonStyleButton>(
        find.byKey(
          const ValueKey('components-file-auto-retry-apkbuilder'),
          skipOffstage: false,
        ),
      );
      expect(button.onPressed, isNull);
      expect(find.text('不可重试', skipOffstage: false), findsOneWidget);
      expect(tester.takeException(), isNull);
      await tester.pumpWidget(const SizedBox());
    });

    testWidgets('自动下载状态读取失败：页头点名原因 + 可重试（不静默）', (tester) async {
      failAutoStatus = true;
      await show(tester, size: const Size(393, 2600));
      final line = tester.widget<DegradedLine>(
        find.byKey(
          const ValueKey('components-file-auto-error'),
          skipOffstage: false,
        ),
      );
      expect(line.text.contains('自动下载状态读取失败'), isTrue);
      expect(line.text.contains('桥调用失败（夹具）'), isTrue);
      final retry = find.byKey(
        const ValueKey('components-file-auto-retry-read'),
        skipOffstage: false,
      );
      expect(retry, findsOneWidget);
      // 桥恢复后点重试 ⇒ 错误行消失、状态行出现（页面不把「读失败」当成「未下载」）
      failAutoStatus = false;
      await tester.ensureVisible(retry);
      await tester.tap(retry);
      await tester.pumpAndSettle();
      await expandFileDetails(tester, 'ocr');
      expect(
        find.byKey(
          const ValueKey('components-file-auto-error'),
          skipOffstage: false,
        ),
        findsNothing,
      );
      expect(
        find.byKey(
          const ValueKey('components-file-auto-ocr'),
          skipOffstage: false,
        ),
        findsOneWidget,
      );
      expect(tester.takeException(), isNull);
      await tester.pumpWidget(const SizedBox());
    });
  });
}
