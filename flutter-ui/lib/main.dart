import 'dart:async';
import 'dart:convert';
import 'dart:io';
import 'package:flutter/material.dart';
import 'package:flutter/services.dart';
import 'package:flutter_localizations/flutter_localizations.dart';
import 'package:flutter/foundation.dart'
    show LicenseRegistry, LicenseEntryWithLineBreaks, mapEquals;
import 'bridge.dart';
import 'glass.dart';
import 'glass_navigation.dart';
import 'workspace_models.dart';
import 'plugin_logic.dart';
import 'bridge_call.dart';
import 'reason_codes.dart';
import 'workspace_visuals.dart';
import 'code_editing.dart';
import 'mono_font.dart';
import 'app_theme.dart';
import 'engine_diagnostics.dart';
import 'mcp_test_client.dart';
// task-145（T2「组件管理」页）：纯逻辑与页面分开，逻辑可被 test/ 直接断言。
import 'components_logic.dart';
part 'browser.dart';
part 'workspace_creation.dart';
part 'degraded.dart';
part 'utility_pages.dart';
part 'task_page.dart';
part 'catalog_page.dart';
part 'mcp_test_page.dart';
part 'computer_connection.dart';
part 'service_drawer.dart';
part 'settings_page.dart';
part 'device_page.dart';
part 'privilege_page.dart';
part 'permission_guide.dart';
part 'project_page.dart';
part 'toolkit_page.dart';
part 'android_toolchain_page.dart';
// task-145（T2）：新增「组件管理」页（只读列举 + 一键裁剪，不做下载）。
part 'components_page.dart';

const _appDisplayName = 'AI.js Pro';

/// 单实例页面导航：按 [RouteSettings.name] 登记导航栈里的页面。
///
/// 工具栏「运行日志」、设置页「运行日志」、任务页日志图标、悬浮条 pendingAction=log
/// 都可能打开同一个页面；连点或从不同入口重复打开时不该无限叠加——[pushOnce] 会先
/// 回到栈里已有的同名页面，没有再 push。原生 Ace 编辑器不是 Flutter 路由，
/// 用 [NativeEditorGate] 单独做门闩。
class OnceRoutes extends NavigatorObserver {
  static final Map<String, Route<dynamic>> _open = <String, Route<dynamic>>{};

  /// 已有同名页面则回到它并返回 true；否则返回 false，由调用方 push。
  static bool reveal(BuildContext context, String name) {
    final route = _open[name];
    if (route == null || !route.isActive) return false;
    final navigator = Navigator.of(context);
    if (route.isCurrent) return true;
    // 页面还在栈里但被压在别的页面下面：pop 回已有页面，而不是再叠一层。
    navigator.popUntil((candidate) => identical(candidate, route));
    return true;
  }

  static void _track(Route<dynamic>? route) {
    final name = route?.settings.name;
    if (name == null || name.isEmpty) return;
    _open[name] = route!;
  }

  static void _untrack(Route<dynamic>? route) {
    final name = route?.settings.name;
    if (name == null || name.isEmpty) return;
    if (identical(_open[name], route)) _open.remove(name);
  }

  @override
  void didPush(Route<dynamic> route, Route<dynamic>? previousRoute) =>
      _track(route);
  @override
  void didPop(Route<dynamic> route, Route<dynamic>? previousRoute) =>
      _untrack(route);
  @override
  void didRemove(Route<dynamic> route, Route<dynamic>? previousRoute) =>
      _untrack(route);
  @override
  void didReplace({Route<dynamic>? newRoute, Route<dynamic>? oldRoute}) {
    _untrack(oldRoute);
    _track(newRoute);
  }
}

/// 全局单实例路由观察者（[MaterialApp.navigatorObservers] 注册一次）。
final onceRoutes = OnceRoutes();

/// 单实例打开页面：同一 [name] 已打开时回到它，不重复 push。
/// [name] 需稳定（如 'log' / 'log:script:3'），供 [OnceRoutes] 识别同一个页面。
Future<void> pushOnce(
    BuildContext context, String name, WidgetBuilder builder) async {
  if (OnceRoutes.reveal(context, name)) return;
  await Navigator.of(context).push(MaterialPageRoute<void>(
      settings: RouteSettings(name: name), builder: builder));
}

/// 原生 Ace 编辑器门闩。
///
/// 编辑器是宿主 Activity，不在 Flutter 路由栈里（Dart 侧无法枚举 Activity），连点文件/
/// 工具按钮会把 Activity 叠多层。这里用「一次只允许拉起一个」的门闩挡住重复启动；
/// Flutter 回到前台（即编辑器已关闭）时 [release] 放行，打开失败也会立即放行。
class NativeEditorGate {
  static bool _opened = false;

  /// 尝试占用编辑器：已有编辑器在打开/前台时返回 false。
  static bool tryEnter() {
    if (_opened) return false;
    _opened = true;
    return true;
  }

  static void release() => _opened = false;
}

Future<void> main() async {
  WidgetsFlutterBinding.ensureInitialized();
  LicenseRegistry.addLicense(() async* {
    yield LicenseEntryWithLineBreaks(['$_appDisplayName 编辑器参考'],
        await rootBundle.loadString('third_party/aijs-editor/LICENSE.md'));
    yield LicenseEntryWithLineBreaks(['Shizuku API'],
        await rootBundle.loadString('third_party/shizuku-sdk/LICENSE'));
  });
  runApp(GlassApp(initialMode: await readInitialAppearance()));
}

ThemeMode appearanceMode(Map<dynamic, dynamic> value) => switch (value['themeMode']) {
      0 => ThemeMode.system,
      1 => ThemeMode.light,
      2 => ThemeMode.dark,
      _ => switch (value['dark']) {
          true => ThemeMode.dark,
          false => ThemeMode.light,
          _ => ThemeMode.system,
        },
    };

Future<ThemeMode> readInitialAppearance() async {
  try {
    final value = await LocalBridge.call('appearance')
        .timeout(const Duration(milliseconds: 800));
    if (value is Map) return appearanceMode(value);
  } catch (_) { /* Keep startup bounded if the host bridge is unavailable. */ }
  return ThemeMode.system;
}

@pragma('vm:entry-point')
Future<void> logMain() async {
  WidgetsFlutterBinding.ensureInitialized();
  runApp(GlassApp(logOnly: true, initialMode: await readInitialAppearance()));
}

class GlassApp extends StatefulWidget {
  final bool logOnly;
  final ThemeMode initialMode;
  const GlassApp({Key? key, this.logOnly = false, this.initialMode = ThemeMode.system})
      : super(key: key);
  @override
  State<GlassApp> createState() => _GlassAppState();
}

class _GlassAppState extends State<GlassApp> with WidgetsBindingObserver {
  // A lightweight appearance read completes before runApp; the native window
  // holds the matching surface until Flutter can draw its first themed frame.
  late ThemeMode mode;
  bool get dark => switch (mode) {
        ThemeMode.system =>
          WidgetsBinding.instance.platformDispatcher.platformBrightness == Brightness.dark,
        ThemeMode.dark => true,
        ThemeMode.light => false,
      };
  bool savingTheme = false;
  final messenger = GlobalKey<ScaffoldMessengerState>();

  /// 返回键协商通道（task-91 Java 侧）：Java 在 onBackPressed 里先问 Dart，
  /// 我们返回 true=已内部返回（Java 不退出）、false=根页面（Java finish 回桌面）。
  static const MethodChannel backChannel =
      MethodChannel('com.jdkshen.aijspro/back');

  /// Home 的 State 句柄：返回键逻辑都落在 Home（Navigator/抽屉/目录/标签页）。
  final homeKey = GlobalKey<_HomeState>();

  @override
  void initState() {
    super.initState();
    mode = widget.initialMode;
    WidgetsBinding.instance.addObserver(this);
    backChannel.setMethodCallHandler(handleBackCall);
    // 玻璃主题接线：折射着色器在首帧前异步装载。装载/编译失败时
    // GlassRefraction 会让导航镜片回落原有外观，这里不需要额外处理。
    GlassRefraction.ensure();
    // 编辑器显示选项（自动换行、行号槽、页分割线、补全）来自保留运行库的
    // 偏好存储；开机就读一次，这样不打开设置页也守这些设置。读不到就保持默认。
    loadEditorPreferences();
    if (widget.logOnly) {
      LocalBridge.bootstrap()
          .then(applyAppearance)
          .catchError((Object error) { });
    }
  }

  @override
  void dispose() {
    WidgetsBinding.instance.removeObserver(this);
    backChannel.setMethodCallHandler(null);
    super.dispose();
  }

  @override
  void didChangePlatformBrightness() {
    if (mode == ThemeMode.system) setState(() {});
  }

  void applyAppearance(Map<dynamic, dynamic> value) {
    if (!mounted || savingTheme) return;
    final loadedMode = appearanceMode(value);
    if (loadedMode != mode) setState(() => mode = loadedMode);
  }

  /// Java→Dart 返回键询问（task-91 契约）。
  ///
  /// - 有子页面/抽屉打开/目录内/非首个标签 → [homeKey] 内部返回并回 true；
  /// - 已在根页面 → false，Java 走自己的 finish（回到桌面）；
  /// - 未注册时 Java 会在 500ms 超时后走旧 fallback，不影响旧包。
  Future<dynamic> handleBackCall(MethodCall call) async {
    if (call.method != 'onBackPressed') return null;
    final handled = homeKey.currentState?.handleBackPressed() ?? false;
    if (!handled) {
      // 根页面：主动让 Java finish Activity（回桌面）；立即退出，不等 fallback 的
      // popRoute + 300ms。旧包没有 finish 方法时抛 MissingPluginException，回 false
      // 让 Java 按「根页面」fallback 处理。
      try {
        await backChannel.invokeMethod('finish');
      } catch (_) {
        return false;
      }
    }
    return true;
  }

  Future<void> loadEditorPreferences() async {
    try {
      final values = await LocalBridge.call('runtimePreferences');
      if (values is Map) {
        EditorPreferences.instance.apply(Map<String, dynamic>.from(values));
      }
    } catch (_) {
      // 读不到时沿用默认值，不影响编辑。
    }
  }

  Future<void> setThemeMode(ThemeMode value) async {
    if (savingTheme || value == mode) return;
    setState(() => savingTheme = true);
    try {
      final nativeMode = switch (value) {
        ThemeMode.system => 0,
        ThemeMode.light => 1,
        ThemeMode.dark => 2,
      };
      if (await LocalBridge.call('theme', {'themeMode': nativeMode}) != true) {
        throw StateError('主题保存结果未确认');
      }
      if (mounted) {
        setState(() => mode = value);
      }
    } catch (error) {
      if (mounted) {
        messenger.currentState?.hideCurrentSnackBar();
        messenger.currentState
            ?.showSnackBar(SnackBar(content: Text('主题未保存，保留原外观：$error')));
      }
    } finally {
      if (mounted) setState(() => savingTheme = false);
    }
  }

  ThemeData theme(bool isDark) {
    return AppTheme.create(isDark);
  }

  @override
  Widget build(BuildContext context) {
    SystemChrome.setSystemUIOverlayStyle(GlassBackground.systemBarsFor(dark));
    return MaterialApp(
        title: _appDisplayName,
        // Material 组件中文化：关于对话框按钮（查看许可/关闭）、日期选择等。
        localizationsDelegates: const [
          GlobalMaterialLocalizations.delegate,
          GlobalWidgetsLocalizations.delegate,
          GlobalCupertinoLocalizations.delegate,
        ],
        supportedLocales: const [Locale('zh', 'CN'), Locale('en')],
        locale: const Locale('zh', 'CN'),
        scaffoldMessengerKey: messenger,
        navigatorObservers: [onceRoutes, logRouteObserver],
        debugShowCheckedModeBanner: false,
        // The initial appearance is read before runApp, including the brand page.
        theme: theme(false),
        darkTheme: theme(true),
        themeMode: mode,
        // Keep the task/window fallback and Flutter root on the same opaque surface.
        color: GlassBackground.colourFor(dark),
        // Opaque from the first frame; no tinted gap during route transitions.
        builder: (context, child) => ThemePreferenceScope(
            saving: savingTheme,
            mode: mode,
            onSelected: setThemeMode,
            child: ColoredBox(
                color: GlassBackground.colourFor(dark),
                child: child!)),
        home: widget.logOnly ? const LogPage() : SplashGate(
            child: Home(
                key: homeKey,
                onTheme: (value) =>
                    setThemeMode(value ? ThemeMode.dark : ThemeMode.light),
                onThemeLoaded: applyAppearance)));
  }
}

class ThemePreferenceScope extends InheritedWidget {
  final bool saving;
  final ThemeMode? mode;
  final ValueChanged<ThemeMode>? onSelected;
  const ThemePreferenceScope(
      {Key? key, required this.saving, this.mode, this.onSelected,
       required Widget child})
      : super(key: key, child: child);
  static bool isSaving(BuildContext context) =>
      context
          .dependOnInheritedWidgetOfExactType<ThemePreferenceScope>()
          ?.saving ??
      false;
  static ThemeMode modeOf(BuildContext context) =>
      context.dependOnInheritedWidgetOfExactType<ThemePreferenceScope>()?.mode ??
      (Theme.of(context).brightness == Brightness.dark
          ? ThemeMode.dark
          : ThemeMode.light);
  static bool canSelectMode(BuildContext context) =>
      context.dependOnInheritedWidgetOfExactType<ThemePreferenceScope>()
          ?.onSelected != null;
  static bool selectMode(BuildContext context, ThemeMode mode) {
    final onSelected = context.getInheritedWidgetOfExactType<ThemePreferenceScope>()
        ?.onSelected;
    if (onSelected == null) return false;
    onSelected(mode);
    return true;
  }
  @override
  bool updateShouldNotify(ThemePreferenceScope old) =>
      old.saving != saving || old.mode != mode ||
      (old.onSelected == null) != (onSelected == null);
}

/// Launch brand screen, laid out like the original `res/layout/activity_splash.xml`:
/// the logo and the app name form one centred row 80 dp above the
/// bottom, and a small progress row sits 24 dp above the bottom. Both bitmaps are
/// the original APK's own drawables (`icon_autojs_logo`, `autojs`) and keep their
/// alpha channel, so they composite on either theme's background.
class BrandSplash extends StatelessWidget {
  const BrandSplash({Key? key}) : super(key: key);

  @override
  Widget build(BuildContext context) {
    final dark = Theme.of(context).brightness == Brightness.dark;
    final background = GlassBackground.colourFor(dark);
    final onBackground = Theme.of(context).colorScheme.onSurface;
    final primary = AppTheme.primaryFor(dark);
    return Scaffold(
        backgroundColor: background,
        body: Stack(children: [
          Positioned(
              left: 0,
              right: 0,
              bottom: 80,
              child: Row(
                  mainAxisAlignment: MainAxisAlignment.center,
                  mainAxisSize: MainAxisSize.min,
                  children: [
                    Image.asset('assets/brand/icon_ai_js_pro.png',
                        width: 56, height: 56),
                    const SizedBox(width: 12),
                    Text(_appDisplayName,
                        style: TextStyle(
                            fontSize: 26,
                            fontWeight: FontWeight.w500,
                            letterSpacing: 0.2,
                            color: onBackground))
                  ])),
          Positioned(
              left: 0,
              right: 0,
              bottom: 24,
              child: Row(
                  mainAxisAlignment: MainAxisAlignment.center,
                  mainAxisSize: MainAxisSize.min,
                  children: [
                    SizedBox(
                        width: 12,
                        height: 12,
                        child: CircularProgressIndicator(
                            strokeWidth: 2, color: primary)),
                    const SizedBox(width: 4),
                    // The original reads "检查登录状态"; this build never contacts
                    // a login server, so the label names what actually happens.
                    Text('正在准备脚本工作区',
                        style:
                            TextStyle(fontSize: 12, color: Theme.of(context).colorScheme.onSurfaceVariant))
                  ]))
        ]));
  }
}

/// Briefly cover the first frames while mounting the workspace immediately.
class SplashGate extends StatefulWidget {
  final Widget child;
  final Duration hold;
  const SplashGate(
      {Key? key,
      required this.child,
      this.hold = const Duration(milliseconds: 300)})
      : super(key: key);
  @override
  State<SplashGate> createState() => _SplashGateState();
}

class _SplashGateState extends State<SplashGate> {
  bool released = false;
  Timer? timer;

  @override
  void initState() {
    super.initState();
    timer = Timer(widget.hold, () {
      if (mounted) setState(() => released = true);
    });
  }

  @override
  void dispose() {
    timer?.cancel();
    super.dispose();
  }

  @override
  Widget build(BuildContext context) => Stack(fit: StackFit.expand, children: [
        ExcludeSemantics(
            excluding: !released,
            child: IgnorePointer(ignoring: !released, child: widget.child)),
        IgnorePointer(
            ignoring: released,
            child: ExcludeSemantics(
                excluding: released,
                child: AnimatedSwitcher(
                    duration: const Duration(milliseconds: 160),
                    child: released
                        ? const SizedBox.shrink()
                        : const BrandSplash(key: ValueKey('brand-splash')))))
      ]);
}

class Home extends StatefulWidget {
  final ValueChanged<bool> onTheme;
  final ValueChanged<Map<String, dynamic>>? onThemeLoaded;
  const Home({Key? key, required this.onTheme, this.onThemeLoaded})
      : super(key: key);
  @override
  State<Home> createState() => _HomeState();
}

class _HomeState extends State<Home> with WidgetsBindingObserver {
  Map<String, dynamic>? boot;
  String? failure;
  bool drawerOpen = false;
  bool nativePackagingBusy = false;
  late final VoidCallback nativePackagingReady = () {
    consumeNativePackaging();
  };
  int tab = 0, activeTab = 0, revision = 0;
  final pages = PageController();
  final scaffold = GlobalKey<ScaffoldState>();
  final scriptBrowser = GlobalKey<_FileBrowserState>();
  final sampleBrowser = GlobalKey<_FileBrowserState>();
  final resources = GlobalKey<_CatalogPageState>();
  final mcpTest = GlobalKey<_McpTestPageState>();
  bool resourceMcpSelected = false;
  bool resourceMcpVisited = false;
  final plugins = GlobalKey<_CatalogPageState>();
  final tasks = GlobalKey<_TaskPageState>();
  final icons = const [
    Icons.insert_drive_file,
    Icons.auto_stories,
    Icons.store,
    Icons.extension,
    Icons.desktop_windows_outlined
  ];
  final labels = const ['脚本', '示例', '资源', '组件', '管理'];
  @override
  void initState() {
    super.initState();
    WidgetsBinding.instance.addObserver(this);
    LocalBridge.listenForNativePackaging();
    LocalBridge.onNativePackagingReady = nativePackagingReady;
    LocalBridge.onPendingAction = consumeFloatingAction;
    initialize();
  }

  @override
  void dispose() {
    WidgetsBinding.instance.removeObserver(this);
    if (identical(LocalBridge.onNativePackagingReady, nativePackagingReady)) {
      LocalBridge.onNativePackagingReady = null;
    }
    if (identical(LocalBridge.onPendingAction, consumeFloatingAction)) {
      LocalBridge.onPendingAction = null;
    }
    pages.dispose();
    super.dispose();
  }

  void selectTab(int index) {
    if (!pages.hasClients) return;
    FocusScope.of(context).unfocus();
    pages.animateToPage(index,
        duration: const Duration(milliseconds: 280),
        curve: Curves.easeOutCubic);
  }

  void selectResourceMode(bool mcp) {
    if (resourceMcpSelected == mcp) return;
    FocusScope.of(context).unfocus();
    setState(() {
      resourceMcpSelected = mcp;
      resourceMcpVisited = resourceMcpVisited || mcp;
    });
  }

  /// 返回键 Dart 侧实现（task-90）：按层级消费一次返回。
  ///
  /// 顺序：Navigator 子页面/对话框（设置、日志、设备、打包页、权限引导等）
  /// → 侧栏抽屉 → 文件/示例目录内的搜索/新建面板与上一级目录
  /// → 非首个标签回到「脚本」页；都没有（根页面）返回 false，交给 Java finish 回桌面。
  ///
  /// 只消费一次；调用方（MethodChannel / WillPopScope）负责决定是否退出 Activity。
  bool handleBackPressed() {
    if (!mounted) return false;
    final navigator = Navigator.of(context);
    if (navigator.canPop()) {
      // 子页面/对话框：直接 pop 一层（与 OnceRoutes 页面栈配合）。
      navigator.pop();
      return true;
    }
    final scaffoldState = scaffold.currentState;
    if (scaffoldState != null && scaffoldState.isDrawerOpen) {
      scaffoldState.closeDrawer();
      return true;
    }
    final browser = tab == 0
        ? scriptBrowser.currentState
        : tab == 1
            ? sampleBrowser.currentState
            : null;
    if (browser?.dismissTransient() == true) return true;
    if (browser != null && browser.path != browser.widget.root) {
      browser.parent();
      return true;
    }
    if (tab == 2 && resourceMcpSelected) {
      selectResourceMode(false);
      return true;
    }
    if (tab == 4 && tasks.currentState?.clearSearch() == true) return true;
    if (tab != 0) {
      selectTab(0);
      return true;
    }
    return false;
  }

  void searchCurrentPage() {
    if (tab == 0)
      scriptBrowser.currentState?.toggleSearch();
    else if (tab == 1)
      sampleBrowser.currentState?.toggleSearch();
    else if (tab == 2) {
      if (resourceMcpSelected) {
        mcpTest.currentState?.showToolPicker();
      } else {
        resources.currentState?.toggleSearch();
      }
    } else if (tab == 3)
      plugins.currentState?.toggleSearch();
    else
      tasks.currentState?.toggleSearch();
  }

  /// 打开工具页；[name] 非空时走单实例导航（连点/多入口只保留一个页面）。
  Future<void> openUtility(Widget page, {String? name}) async {
    if (name != null && OnceRoutes.reveal(context, name)) {
      await refreshScriptRoot();
      if (mounted) setState(() => revision++);
      return;
    }
    await Navigator.of(context).push(MaterialPageRoute<void>(
        settings: name == null ? null : RouteSettings(name: name),
        builder: (_) => page));
    await refreshScriptRoot();
    if (mounted) setState(() => revision++);
  }

  Future<void> refreshScriptRoot() async {
    try {
      final value = await LocalBridge.call('scriptsRoot');
      if (!mounted || boot == null || value is! Map || value['path'] is! String)
        return;
      if (boot!['scripts'] != value['path']) {
        setState(() => boot = {...boot!, 'scripts': value['path']});
      }
    } catch (error) {
      if (mounted) message(context, '脚本目录读取失败：$error');
    }
  }

  bool onWorkspaceScroll(ScrollNotification event) {
    if (event.depth != 0 || event.metrics.axis != Axis.horizontal) return false;
    // onPageChanged fires halfway through a transition. Start scans and polling
    // only once the PageView has settled, keeping them out of the animation.
    if (event is ScrollStartNotification && activeTab != -1) {
      setState(() => activeTab = -1);
    } else if (event is ScrollEndNotification && pages.hasClients) {
      final settled = pages.page!.round();
      if (activeTab != settled) setState(() => activeTab = settled);
    }
    return false;
  }

  @override
  void didChangeAppLifecycleState(AppLifecycleState state) {
    if (state == AppLifecycleState.resumed && mounted) {
      // 回到 Flutter 即原生 Ace 编辑器已关闭：放行下一次「打开编辑器」。
      NativeEditorGate.release();
      setState(() => revision++);
      refreshScriptRoot();
      consumeFloatingAction();
      consumeNativePackaging();
    }
  }

  /// The floating controller's ✎ and ▤ raise this task after storing a request in
  /// preferences; resuming is the only channel back while the app was in the
  /// background, since the overlay has no live binding to this Dart isolate.
  Future<void> consumeFloatingAction() async {
    if (!mounted) return;
    try {
      final pending = await LocalBridge.call('pendingAction');
      if (!mounted || pending is! Map || pending['action'] == null) return;
      final action = pending['action'];
      if (action == 'log') {
        // 日志统一走 Flutter 的「运行日志」页（统一实时流 + 6 档过滤/搜索），
        // 单实例：悬浮条连点只在已有日志页上停住。
        openUtility(const LogPage(), name: 'log');
      } else if (action == 'edit' && pending['path'] is String) {
        // The packaged Ace editor is the editor: it runs as its own Activity, so the
        // pending-edit route hands the file straight to it instead of pushing a route.
        // 与文件列表打开共用 [NativeEditorGate]，连点不会叠出多层编辑器 Activity。
        if (!NativeEditorGate.tryEnter()) return;
        var launched = false;
        try {
          await LocalBridge.call(
              'aceOpenFile', {'path': pending['path'] as String});
          launched = true;
          if (mounted) setState(() => revision++);
        } finally {
          if (!launched) NativeEditorGate.release();
        }
      }
    } catch (_) {
      // A stale or unreadable request must never break the resume path.
    }
  }

  Future<void> initialize() async {
    setState(() => failure = null);
    try {
      final value = await LocalBridge.bootstrap();
      if (!mounted) return;
      setState(() => boot = value);
      final onThemeLoaded = widget.onThemeLoaded;
      if (onThemeLoaded != null) {
        onThemeLoaded(value);
      } else {
        widget.onTheme(value['dark'] == true);
      }
      await introduceStoragePermission(value['storagePermission']);
      // 首启权限引导：首帧后异步检查一次，不阻塞文件列表/后续初始化。
      schedulePermissionGuide();
      await consumeNativePackaging();
    } catch (error) {
      if (mounted) setState(() => failure = error.toString());
    }
  }

  /// 首次启动权限引导：首帧后异步弹一次（本进程只调度一次）。
  ///
  /// 不 await、不阻塞 bootstrap/文件列表；具体阈值与「只提示一次」标记在
  /// permission_guide.dart（读 deviceState，缺权限才弹）。
  void schedulePermissionGuide() {
    if (_permissionGuideScheduled) return;
    _permissionGuideScheduled = true;
    WidgetsBinding.instance.addPostFrameCallback((_) {
      if (mounted) showPermissionGuideIfNeeded(context);
    });
  }

  Future<void> consumeNativePackaging() async {
    if (!mounted || boot == null || nativePackagingBusy) return;
    nativePackagingBusy = true;
    try {
      final request = await LocalBridge.call('nativePackagingRequest');
      if (!mounted || request is! Map || request['path'] is! String) return;
      // 编辑器提交的文件或目录先解析为工程，再打开编译页。
      final prepared = await LocalBridge.call(
          'prepareSingleFile', {'path': request['path']});
      if (!mounted) return;
      if (prepared is! Map || prepared['path'] is! String) {
        throw StateError('无法识别要编译的工程');
      }
      await Navigator.of(context).push(MaterialPageRoute<void>(
          builder: (_) => ProjectPage(path: prepared['path'] as String)));
      if (mounted) setState(() => revision++);
    } catch (error) {
      if (mounted) message(context, '无法打开编译页：$error');
    } finally {
      nativePackagingBusy = false;
    }
  }

  Future<void> introduceStoragePermission(dynamic state) async {
    if (state is! Map ||
        state['granted'] != false ||
        state['prompted'] != false) return;
    try {
      // task-49：原生方法名是 storagePermission（storageIntroduce 是历史名、原生从来没有这个 case，
      // Dart 调它会拿到 ok=false → StateError）。这里改用现行名；动作与返回值语义完全一致
      // （拉起存储/所有文件访问授权并回 true，随后由本方法弹自己的说明框）。
      if (await LocalBridge.call('storagePermission') != true || !mounted)
        return;
      final accepted = await showDialog<bool>(
          context: context,
          builder: (context) => AlertDialog(
                  title: const Text('需要文件管理权限'),
                  content: Text(state['allFiles'] == true
                      ? '读取、保存脚本和管理文件需要访问存储。请在接下来的系统设置中开启“允许管理所有文件”。'
                      : '读取、保存脚本和管理文件需要访问存储。请在接下来的系统弹窗中允许文件访问。'),
                  actions: [
                    TextButton(
                        onPressed: () => Navigator.pop(context, false),
                        child: const Text('暂不授权')),
                    TextButton(
                        onPressed: () => Navigator.pop(context, true),
                        child: const Text('去授权'))
                  ]));
      if (!mounted || accepted != true) return;
      if (await LocalBridge.call('storagePermission') != true && mounted)
        message(context, '未能打开系统授权，请在设置中允许文件访问');
    } catch (error) {
      if (mounted) message(context, '文件权限申请失败：$error');
    }
  }

  Future<void> openWorkspace() async {
    if (boot == null) return;
    // Opens the packaged Ace editor with no document; the user picks a file inside it.
    try {
      await LocalBridge.call('openEditor', {});
    } catch (error) {
      if (mounted) message(context, error.toString());
    }
    if (mounted) setState(() => revision++);
  }

  Widget drawer() => ServiceDrawer(
      active: drawerOpen,
      root: boot?['scripts'] as String? ?? '',
      onTheme: widget.onTheme,
      openWorkspace: openWorkspace,
      onTab: selectTab,
      openPage: openUtility);

  Widget resourceModeBar(BuildContext context) {
    final theme = Theme.of(context);
    final colors = theme.colorScheme;
    final dark = theme.brightness == Brightness.dark;
    final rule = colors.outline.withValues(alpha: .5);
    return Padding(
      padding: const EdgeInsets.fromLTRB(8, 0, 8, 4),
      child: Material(
        color: GlassStyle.panelColor(dark),
        shape: GlassStyle.shape(dark),
        clipBehavior: Clip.antiAlias,
        child: Padding(
          padding: const EdgeInsets.all(6),
          child: SegmentedButton<bool>(
            segments: const [
              ButtonSegment(value: false, label: Text('脚本')),
              ButtonSegment(value: true, label: Text('MCP 测试')),
            ],
            expandedInsets: EdgeInsets.zero,
            showSelectedIcon: false,
            selected: {resourceMcpSelected},
            onSelectionChanged: (selection) =>
                selectResourceMode(selection.single),
            style: SegmentedButton.styleFrom(
              backgroundColor: colors.surface,
              foregroundColor: colors.onSurfaceVariant,
              selectedBackgroundColor: colors.primaryContainer,
              selectedForegroundColor: colors.onPrimaryContainer,
              side: BorderSide(color: rule),
              shape: RoundedRectangleBorder(
                borderRadius: BorderRadius.circular(10),
              ),
              minimumSize: const Size(0, 44),
              padding: const EdgeInsets.symmetric(horizontal: 8),
              textStyle: theme.textTheme.labelLarge?.copyWith(
                fontWeight: FontWeight.w600,
              ),
            ),
          ),
        ),
      ),
    );
  }

  Widget toolbar() => LayoutBuilder(builder: (context, constraints) {
        final compact = constraints.maxWidth < 360;
        final targetWidth = constraints.maxWidth < 310 ? 44.0 : 48.0;
        final searchLabel = switch (tab) {
          1 => '搜索示例',
          2 => resourceMcpSelected ? '搜索 MCP 工具' : '搜索资源',
          3 => '搜索组件',
          4 => '搜索任务',
          _ => '搜索文件',
        };
        return SizedBox(
            height: 56,
            child: Padding(
                padding: EdgeInsets.symmetric(horizontal: compact ? 6 : 12),
                child: Row(children: [
                  ActionIcon(
                      tooltip: '打开菜单',
                      width: targetWidth,
                      height: 48,
                      icon: const Icon(Icons.menu_rounded),
                      onPressed: () => scaffold.currentState?.openDrawer()),
                  SizedBox(width: compact ? 4 : 8),
                  Expanded(
                      child: FittedBox(
                          fit: BoxFit.scaleDown,
                          alignment: AlignmentDirectional.centerStart,
                          child: Text(_appDisplayName,
                              style: TextStyle(
                                  fontSize: compact ? 19 : 22,
                                  fontWeight: FontWeight.w500)))),
                  ActionIcon(
                      tooltip: '打开工作区',
                      width: targetWidth,
                      height: 48,
                      icon: const Icon(Icons.code),
                      onPressed: boot == null ? null : openWorkspace),
                  ActionIcon(
                      tooltip: '运行日志',
                      width: targetWidth,
                      height: 48,
                      icon: const Icon(Icons.assignment),
                      onPressed: () => openUtility(const LogPage(), name: 'log')),
                  ActionIcon(
                      tooltip: 'API 文档',
                      width: targetWidth,
                      height: 48,
                      icon: const Icon(Icons.bookmark),
                      onPressed: () => openApiDocumentation(context)),
                  ActionIcon(
                      tooltip: searchLabel,
                      width: targetWidth,
                      height: 48,
                      icon: const Icon(Icons.search),
                      onPressed: boot == null ? null : searchCurrentPage),
                ])));
      });

  Widget homeHeader(BuildContext context) {
    final dark = Theme.of(context).brightness == Brightness.dark;
    return DecoratedBox(
      decoration: BoxDecoration(
        borderRadius: BorderRadius.circular(GlassStyle.panelRadius),
        gradient: LinearGradient(
          begin: Alignment.topCenter,
          end: Alignment.bottomCenter,
          colors: [
            dark ? const Color(0xff26333e) : const Color(0xffe5eff9),
            GlassBackground.colourFor(dark),
          ],
        ),
      ),
      child: Column(children: [
        toolbar(),
        Padding(
          padding: MediaQuery.sizeOf(context).width < 360
              ? const EdgeInsets.fromLTRB(8, 0, 8, 8)
              : const EdgeInsets.fromLTRB(12, 0, 12, 8),
          child: GlassNavigation(
            controller: pages,
            icons: icons,
            labels: labels,
            selected: tab,
            enabled: boot != null,
            onSelect: selectTab,
          ),
        ),
      ]),
    );
  }

  @override
  Widget build(BuildContext context) => WillPopScope(
      // 兜底（旧原生仍走 navigationChannel.popRoute 时）：先做一次内部返回；
      // 无论是否消费都返回 false —— 不 pop Home 路由（pop 掉根路由会黑屏），
      // 是否退出 Activity 由 Java 返回键协商（task-91）或旧 fallback 的 finish 决定。
      onWillPop: () async {
        handleBackPressed();
        return false;
      },
      child: GlassBackground(
          child: Scaffold(
              key: scaffold,
              drawer: drawer(),
              onDrawerChanged: (value) => setState(() => drawerOpen = value),
              body: SafeArea(
                  child: Column(children: [
                homeHeader(context),
                Expanded(
                    child: boot == null
                        ? Center(
                            child: failure == null
                                ? const CircularProgressIndicator(
                                    semanticsLabel: '正在加载脚本工作区')
                                : SingleChildScrollView(
                                    padding: const EdgeInsets.all(24),
                                    child: GlassSurface(
                                        blur: false,
                                        padding: const EdgeInsets.all(16),
                                        child: Column(
                                            mainAxisSize: MainAxisSize.min,
                                            children: [
                                              Text('无法打开工作区',
                                                  style: Theme.of(context)
                                                      .textTheme.titleSmall),
                                              const SizedBox(height: 8),
                                              Text(failure!,
                                                  textAlign: TextAlign.center),
                                              const SizedBox(height: 8),
                                              TextButton.icon(
                                                  onPressed: initialize,
                                                  icon: const Icon(Icons.refresh),
                                                  label: const Text('重新连接'))
                                            ]))))
                        : NotificationListener<ScrollNotification>(
                          onNotification: onWorkspaceScroll,
                          child: PageView(
                            controller: pages,
                            onPageChanged: (index) {
                              FocusScope.of(context).unfocus();
                              setState(() => tab = index);
                            },
                            children: [
                                _WorkspacePage(
                                    active: tab == 0,
                                    child: FileBrowser(
                                        key: scriptBrowser,
                                        root: boot!['scripts'],
                                        title: scriptDirectoryTitle(boot!['scripts']),
                                        active: activeTab == 0 && !drawerOpen,
                                        revision: revision)),
                                _WorkspacePage(
                                    active: tab == 1,
                                    child: FileBrowser(
                                        key: sampleBrowser,
                                        root: boot!['samples'],
                                        title: '示例文件',
                                        readOnly: true,
                                        active: activeTab == 1 && !drawerOpen,
                                        revision: revision)),
                                _WorkspacePage(
                                    active: tab == 2,
                                    child: Column(
                                      children: [
                                        resourceModeBar(context),
                                        Expanded(
                                          child: IndexedStack(
                                            index: resourceMcpSelected ? 1 : 0,
                                            children: [
                                              CatalogPage(
                                                key: resources,
                                                plugin: false,
                                                active: activeTab == 2 &&
                                                    !drawerOpen &&
                                                    !resourceMcpSelected,
                                                revision: revision,
                                              ),
                                              if (resourceMcpVisited)
                                                McpTestPage(
                                                  key: mcpTest,
                                                  active: activeTab == 2 &&
                                                      !drawerOpen &&
                                                      resourceMcpSelected,
                                                ),
                                            ],
                                          ),
                                        ),
                                      ],
                                    )),
                                _WorkspacePage(
                                    active: tab == 3,
                                    child: CatalogPage(
                                        key: plugins,
                                        plugin: true,
                                        unifiedComponents: true,
                                        showSearchAction: false,
                                        active: activeTab == 3 && !drawerOpen,
                                        revision: revision)),
                                _WorkspacePage(
                                    active: tab == 4,
                                    child: TaskPage(
                                        key: tasks,
                                        active: activeTab == 4 && !drawerOpen,
                                        openDevice: () => openUtility(
                                            const DeviceSettingsPage())))
                              ])))
              ])))));
}

// Keep each workspace's directory, scroll position and service state while
// PageView lazily mounts the other tabs.
class _WorkspacePage extends StatefulWidget {
  final Widget child;
  final bool active;
  const _WorkspacePage({required this.child, required this.active});
  @override
  State<_WorkspacePage> createState() => _WorkspacePageState();
}

class _WorkspacePageState extends State<_WorkspacePage>
    with AutomaticKeepAliveClientMixin {
  @override
  bool get wantKeepAlive => true;
  @override
  Widget build(BuildContext context) {
    super.build(context);
    // Kept-alive loading indicators and other animations must not keep producing
    // frames after their page leaves the viewport.
    return TickerMode(enabled: widget.active, child: widget.child);
  }
}

class ActionIcon extends StatelessWidget {
  final String tooltip;
  final Widget icon;
  final VoidCallback? onPressed;
  final double width;
  final double height;
  const ActionIcon(
      {Key? key,
      required this.tooltip,
      required this.icon,
      required this.onPressed,
      this.width = 48,
      this.height = 56})
      : super(key: key);
  @override
  Widget build(BuildContext context) => Semantics(
      label: tooltip,
      button: true,
      enabled: onPressed != null,
      onTap: onPressed,
      child: ExcludeSemantics(
          child: IconButton(
              tooltip: tooltip,
              icon: icon,
              padding: EdgeInsets.zero,
              constraints:
                  BoxConstraints.tightFor(width: width, height: height),
              onPressed: onPressed)));
}

void message(BuildContext context, String text) {
  final messenger = ScaffoldMessenger.of(context);
  messenger.hideCurrentSnackBar();
  messenger.showSnackBar(SnackBar(content: Text(text)));
}

String formatSize(dynamic bytes) {
  final size = (bytes as num?)?.toInt() ?? 0;
  return size < 1024
      ? '$size B'
      : size < 1024 * 1024
          ? '${(size / 1024).toStringAsFixed(1)} KB'
          : '${(size / 1024 / 1024).toStringAsFixed(1)} MB';
}

Future<String?> askName(BuildContext context) async {
  final input = TextEditingController(text: '新脚本.js');
  final result = await showDialog<String>(
      context: context,
      builder: (context) => AlertDialog(
              title: const Text('新建脚本'),
              content: TextField(
                  controller: input,
                  autofocus: true,
                  decoration:
                      const InputDecoration(labelText: '文件名（.js / .node.js）')),
              actions: [
                TextButton(
                    onPressed: () => Navigator.pop(context),
                    child: const Text('取消')),
                TextButton(
                    onPressed: () {
                      final name = input.text.trim();
                      if (name.isNotEmpty &&
                          !name.contains('/') &&
                          !name.contains('\\') &&
                          name != '.' &&
                          name != '..' &&
                          name.endsWith('.js')) Navigator.pop(context, name);
                    },
                    child: const Text('创建'))
              ]));
  // A route's closing animation can still paint its TextField after the result resolves.
  Future<void>.delayed(const Duration(seconds: 1), input.dispose);
  return result;
}
