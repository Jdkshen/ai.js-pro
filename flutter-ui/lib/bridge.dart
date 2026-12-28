import 'dart:convert';
import 'dart:async';

import 'package:flutter/services.dart';

/// Keep the original StateError contract and the v2 response identity.
class BridgeRequestError extends StateError {
  final String? errorCode;
  final String? requestId;
  final bool unknownOutcome;
  BridgeRequestError(
    super.message, {
    this.errorCode,
    this.requestId,
    this.unknownOutcome = false,
  });
}

/// Queue rejection happens before execution. Callers may offer a manual retry.
class BridgeBusyError extends BridgeRequestError {
  final int retryAfterMs;
  BridgeBusyError(super.message, this.retryAfterMs, {super.requestId})
    : super(errorCode: 'BRIDGE_BUSY');
}

/// Owns only the pending reads of one page. Discarding a page must never
/// translate to a task stop or cancel a different page's query.
class BridgeReadScope {
  final _pending = <void Function()>{};
  bool _disposed = false;

  Future<dynamic> read(String method, [Map<String, dynamic>? args]) async {
    if (_disposed) throw StateError('页面已关闭');
    if (!const {'tasks', 'logs', 'liveLogs'}.contains(method)) {
      throw ArgumentError.value(method, 'method');
    }
    return LocalBridge._unwrap(await LocalBridge._send(method, args, this));
  }

  void cancelPending() {
    for (final cancel in _pending.toList()) {
      cancel();
    }
  }

  void dispose() {
    _disposed = true;
    cancelPending();
  }
}

/// JSON over StringCodec keeps this frontend independent of obfuscated Java names.
class LocalBridge {
  static const channel = BasicMessageChannel<String>(
    'autojs.local.bridge',
    StringCodec(),
  );

  static void Function()? onNativePackagingReady;
  static void Function()? onPendingAction;
  static final Stream<dynamic> logEvents = const EventChannel(
    'autojs.local.logs',
  ).receiveBroadcastStream();
  static bool _notificationsInstalled = false;

  /// F2（task-48）：原生→Dart 的**状态推送**五类事件。
  ///
  /// 订阅方**只做数据刷新**（收到事件后重新调用对应桥方法拉数据），不要在这里改 UI 布局/导航；
  /// 事件载荷形如 {"event":"taskChanged","reason":"script_started","path":"main.js","state":"running"}。
  /// 节流由原生侧做（150ms 合并、同 key 只发一次），这里拿到的已经是合并后的结果。
  static final Stream<Map<String, dynamic>> taskChanged = _eventsOf(
    'taskChanged',
  );
  static final Stream<Map<String, dynamic>> accessibilityState = _eventsOf(
    'accessibilityState',
  );
  static final Stream<Map<String, dynamic>> debugConnectionState = _eventsOf(
    'debugConnectionState',
  );
  static final Stream<Map<String, dynamic>> prefsChanged = _eventsOf(
    'prefsChanged',
  );
  static final Stream<Map<String, dynamic>> vdPreviewHidden = _eventsOf(
    'vdPreviewHidden',
  );
  static final Stream<Map<String, dynamic>> processResumed = _eventsOf(
    'processResumed',
  );

  static final Map<String, StreamController<Map<String, dynamic>>>
  _controllers = <String, StreamController<Map<String, dynamic>>>{};

  /// 推送事件名（与 docs/guides/Flutter本地桥API.md / tools/flutter-bridge-contract.mjs 对齐）。
  static const Set<String> pushedEventNames = <String>{
    'taskChanged',
    'accessibilityState',
    'debugConnectionState',
    'prefsChanged',
    'processResumed',
    'vdPreviewHidden',
  };

  static Stream<Map<String, dynamic>> _eventsOf(String name) {
    return _controllers
        .putIfAbsent(
          name,
          () => StreamController<Map<String, dynamic>>.broadcast(),
        )
        .stream;
  }

  static void _dispatch(Map<String, dynamic> value) {
    final event = value['event'];
    if (event is! String) return;
    final controller = _controllers[event];
    // 未知事件忽略（原生侧可能先于 Dart 增加事件）。
    controller?.add(value);
  }

  static void listenForNativePackaging() {
    if (_notificationsInstalled) return;
    _notificationsInstalled = true;
    channel.setMessageHandler((message) async {
      try {
        final value = jsonDecode(message ?? '{}');
        if (value is Map && value['event'] == 'nativePackagingReady') {
          onNativePackagingReady?.call();
        } else if (value is Map && value['event'] == 'pendingAction') {
          onPendingAction?.call();
        }
        if (value is Map) {
          _dispatch(Map<String, dynamic>.from(value));
        }
      } catch (_) {}
      return '{}';
    });
  }

  static Future<dynamic> call(
    String method, [
    Map<String, dynamic>? arguments,
  ]) async {
    return _unwrap(await _send(method, arguments));
  }

  static dynamic _unwrap(Map<String, dynamic> value) {
    if (value['ok'] != true) {
      // P3-1（task-162）：message 是权威字段（error 只是兼容镜像）⇒ message 优先，
      // 缺 message 再退回 error，最后才是「操作失败」。
      final message =
          value['message']?.toString() ?? value['error']?.toString() ?? '操作失败';
      final requestId = value['requestId']?.toString();
      if (value['errorCode'] == 'BRIDGE_BUSY' &&
          value['retryable'] == true &&
          value['unknownOutcome'] != true) {
        throw BridgeBusyError(
          message,
          value['retryAfterMs'] as int? ?? 1000,
          requestId: requestId,
        );
      }
      throw BridgeRequestError(
        message,
        errorCode: value['errorCode']?.toString(),
        requestId: requestId,
        unknownOutcome: value['unknownOutcome'] == true,
      );
    }
    return value['data'];
  }

  /// P3-1（task-162）：返回整张信封（ok / reasonCode / errorCode / message / data / paging；
  /// `empty` 是**保留字段**，当前未引入 —— 空结果由工具自身字段表达，如 items=[]、hasMore=false）。
  ///
  /// 与 call 的区别：不把失败折叠成异常、也不丢信封字段 —— 需要区分
  /// 「失败（ok=false + reasonCode + message）」「空结果（ok=true，由工具字段自描述）」
  /// 「成功（ok=true + data）」的调用点用它。纯新增：call 与既有调用点行为不变。
  static Future<Map<String, dynamic>> callEnvelope(
    String method, [
    Map<String, dynamic>? arguments,
  ]) async {
    final value = await _send(method, arguments);
    if (value['ok'] == null) {
      // 缺 ok ⇒ 不是本契约的回包（老桥/异常实现）⇒ 按失败处理，但保留原始字段。
      return <String, dynamic>{
        ...value,
        'ok': false,
        'message':
            value['message']?.toString() ??
            value['error']?.toString() ??
            '操作失败',
      };
    }
    return value;
  }

  // Both Flutter entry points already read the appearance before displaying
  // a page. Negotiate there (and at bootstrap) without a separate startup RPC.
  static String? _session;
  static int _sequence = 0;
  static Set<String> _methods = const {};
  static Future<void>? _refreshing;
  static int _offerSequence = 0;

  static void _negotiate(Map<String, dynamic> value) {
    if (value['ok'] != true) return;
    final data = value['data'];
    final supported =
        data is Map &&
        data['bridgeProtocol'] == 2 &&
        data['bridgeSession'] is String &&
        (data['bridgeSession'] as String).isNotEmpty &&
        data['bridgeMethods'] is List;
    final session = supported ? data['bridgeSession'] as String : null;
    if (_session != session) _sequence = 0;
    _session = session;
    _methods = supported
        ? (data['bridgeMethods'] as List).whereType<String>().toSet()
        : const {};
  }

  // A retained Dart isolate can outlive the attached Android Activity. Only
  // re-read capabilities, never repeat the command rejected by the new owner.
  static Future<void> _refreshSession() async {
    try {
      await _send('appearance');
    } catch (_) {
      // Stay on the previous session until the next successful negotiation.
    } finally {
      _refreshing = null;
    }
  }

  /// Never retry a failed write. Cancellation only releases the corresponding
  /// native reply slot, even if a caller has already stopped waiting locally.
  static Future<void> _releaseWait(String id) async {
    final session = _session;
    if (session == null || !id.startsWith('$session.')) return;
    try {
      await channel
          .send(
            jsonEncode({
              'method': 'cancelBridgeWait',
              'bridgeProtocol': 2,
              'requestId': '$session.${++_sequence}',
              'args': {'requestId': id},
            }),
          )
          .timeout(const Duration(seconds: 2));
    } catch (_) {
      // A detached Activity closes all its own slots.
    }
  }

  static Map<String, dynamic> _failure(
    String id,
    String code,
    String message,
  ) => {
    'ok': false,
    'bridgeProtocol': 2,
    'requestId': id,
    'errorCode': code,
    'message': message,
    'error': message,
    'retryable': false,
    'unknownOutcome': true,
  };

  static Future<Map<String, dynamic>> _send(
    String method, [
    Map<String, dynamic>? arguments,
    BridgeReadScope? scope,
  ]) async {
    final slow =
        method.startsWith('import') ||
        method == 'shizukuEnableAccessibility' ||
        method == 'toolkitCall' ||
        // 示例包按需下载最大约 9MB，20s 默认超时不够（原注释，Lead 审阅时补回）。
        method == 'share' ||
        method == 'shareFile' ||
        method == 'projectBuildShare' ||
        // task-154：组件安装要解压+逐文件 sha256，带 template.apk 的 apkbuilder 组件 78MB 可能超 20s。
        method == 'componentsFileInstall' ||
        method == 'componentsFileDeactivate';
    final offer = method == 'appearance' || method == 'bootstrap';
    final offerId = offer ? ++_offerSequence : null;
    final session = _session;
    final id = !offer && session != null && _methods.contains(method)
        ? '$session.${++_sequence}'
        : null;
    final message = jsonEncode({
      'method': method,
      'args': arguments ?? {},
      if (offer) 'bridgeMaxProtocol': 2,
      if (id != null) 'bridgeProtocol': 2,
      if (id != null) 'requestId': id,
    });
    // System pickers and guest transfers can stay open for minutes. A timeout here
    // would leave a write in progress while allowing the user to submit it twice.
    final vm =
        method == 'androidGuestVmControl' || method == 'androidVmosControl';
    final apkWrite =
        method == 'projectBuild' || method == 'projectBuildInstall';
    final hostedRun = method == 'hostedRun';
    void Function()? cancel;
    try {
      var pending = channel.send(message);
      if (scope != null && id != null) {
        final cancelled = Completer<String?>();
        cancel = () {
          if (cancelled.isCompleted) return;
          cancelled.complete(
            jsonEncode(_failure(id, 'BRIDGE_CANCELLED', '已取消等待')),
          );
          unawaited(_releaseWait(id));
        };
        scope._pending.add(cancel);
        pending = Future.any([pending, cancelled.future]);
      }
      final reply = method == 'androidVmDocument'
          ? await pending
          : await pending.timeout(
              method == 'virtualDisplayControl'
                  ? const Duration(seconds: 90)
                  : slow || vm
                  ? const Duration(minutes: 5)
                  : const Duration(seconds: 20),
            );
      if (reply == null) {
        if (id == null) throw StateError('Android 功能接口尚未连接');
        return _failure(id, 'BRIDGE_DISCONNECTED', 'Android 功能接口已断开，请核对操作结果');
      }
      final value = jsonDecode(reply) as Map<String, dynamic>;
      if (offerId == _offerSequence) _negotiate(value);
      if (id == null) {
        if (hostedRun && (value['ok'] is! bool ||
            (value['ok'] == true && value['data'] is! bool))) {
          throw const FormatException('缺少托管运行回执');
        }
        if (method == 'projectBuild' &&
            value['ok'] == true &&
            value['data'] is! Map) {
          throw const FormatException('缺少编译任务');
        }
        return value;
      }
      if (value['requestId'] != id ||
          value['bridgeProtocol'] != 2 ||
          value['ok'] is! bool ||
          (value['ok'] == true
              ? !value.containsKey('data') ||
                    (hostedRun && value['data'] is! bool) ||
                    (apkWrite && value['data'] is! Map)
              : value['errorCode'] is! String ||
                    value['message'] is! String ||
                    value['retryable'] is! bool ||
                    value['unknownOutcome'] is! bool ||
                    (value.containsKey('retryAfterMs') &&
                        value['retryAfterMs'] is! int) ||
                    (value['retryable'] == true &&
                        (value['errorCode'] != 'BRIDGE_BUSY' ||
                            value['unknownOutcome'] == true)))) {
        return _failure(id, 'BRIDGE_BAD_REPLY', '应答与请求不匹配，请核对操作结果');
      }
      if (value['errorCode'] == 'BRIDGE_SESSION' && _session == session) {
        unawaited(_refreshing ??= _refreshSession());
      }
      return value;
    } on TimeoutException {
      if (id == null) {
        if (apkWrite || hostedRun) {
          throw BridgeRequestError(
            '等待超时，请先核对操作结果',
            errorCode: 'BRIDGE_TIMEOUT',
            unknownOutcome: true,
          );
        }
        rethrow;
      }
      unawaited(_releaseWait(id));
      return _failure(id, 'BRIDGE_TIMEOUT', '等待超时，请先核对操作结果');
    } catch (_) {
      if (id == null) {
        if (apkWrite || hostedRun) {
          throw BridgeRequestError(
            '未收到有效应答，请核对操作结果',
            errorCode: 'BRIDGE_BAD_REPLY',
            unknownOutcome: true,
          );
        }
        rethrow;
      }
      return _failure(id, 'BRIDGE_BAD_REPLY', '未收到有效应答，请核对操作结果');
    } finally {
      if (cancel != null) scope?._pending.remove(cancel);
    }
  }

  static Future<Map<String, dynamic>> bootstrap() async {
    for (var attempt = 0; attempt < 12; attempt++) {
      try {
        return Map<String, dynamic>.from(await call('bootstrap'));
      } catch (_) {
        if (attempt == 11) rethrow;
      }
      await Future<void>.delayed(const Duration(milliseconds: 300));
    }
    throw StateError('无法连接 Android 运行引擎');
  }
}
