part of 'main.dart';

class _GuestPhoneTab extends StatefulWidget {
  const _GuestPhoneTab({required this.initial, required this.onGuestOpened});
  final Map<String, dynamic> initial;
  final VoidCallback onGuestOpened;
  @override
  State<_GuestPhoneTab> createState() => _GuestPhoneState();
}

class _GuestPhoneState extends State<_GuestPhoneTab>
    with WidgetsBindingObserver {
  late Map<String, dynamic> state = widget.initial;
  Map? style;
  bool busy = false;
  String? error, notice;
  bool get ready =>
      state['state'] == 'RUNNING' &&
      state['bootCompleted'] == true &&
      !_guestPaused(state) &&
      state['sessionId'] != null &&
      state['instanceId'] != null;

  @override
  void initState() {
    super.initState();
    WidgetsBinding.instance.addObserver(this);
    unawaited(_load());
  }

  @override
  void dispose() {
    WidgetsBinding.instance.removeObserver(this);
    super.dispose();
  }

  @override
  void didChangeAppLifecycleState(AppLifecycleState s) {
    if (s == AppLifecycleState.resumed &&
        mounted &&
        ModalRoute.of(context)?.isCurrent == true) {
      unawaited(_load());
    }
  }

  Future<void> _load([String op = 'inspect']) async {
    if (busy) return;
    setState(() {
      busy = true;
      error = notice = null;
    });
    try {
      if (op == 'inspect') {
        final next = await LocalBridge.call('androidGuestVmControl', {
          'action': 'status',
        });
        if (!mounted) return;
        if (next is! Map ||
            next['instanceId'] != widget.initial['instanceId'] ||
            next['sessionId'] != widget.initial['sessionId']) {
          state = {};
          style = null;
          throw StateError('会话已变化，请返回虚拟机重新进入');
        }
        state = Map<String, dynamic>.from(next);
      }
      if (!ready) return;
      final data = await LocalBridge.call('androidGuestVmControl', {
        'action': 'guest_phone',
        'op': op,
        'instanceId': state['instanceId'],
        'sessionId': state['sessionId'],
      });
      if (!mounted) return;
      if (op == 'settings') {
        if (data is! Map || data['opened'] != true)
          throw StateError('未确认打开虚拟机设置');
        widget.onGuestOpened();
        return;
      }
      if (data is! Map || data['guest'] is! Map || data['phone'] is! Map)
        throw StateError('没有读到显示设置');
      style = data;
      if (op != 'inspect')
        notice = op == 'restore' ? '已恢复原来的显示设置' : '已同步并核对三项显示设置';
    } catch (e) {
      if (op == 'inspect') style = null;
      error = BridgeCall.readable(e);
    } finally {
      if (mounted) setState(() => busy = false);
    }
  }

  Future<void> _open(String op) async {
    try {
      await LocalBridge.call('androidGuestVmControl', {
        'action': 'phone_settings',
        'op': op,
      });
    } catch (e) {
      if (mounted) setState(() => error = BridgeCall.readable(e));
    }
  }

  Widget _card(String name, IconData icon, List<Widget> children) {
    final theme = Theme.of(context);
    return Padding(
      padding: const EdgeInsets.only(bottom: 14),
      child: Material(
        color: theme.colorScheme.surfaceContainerLow,
        borderRadius: BorderRadius.circular(19),
        child: Padding(
          padding: const EdgeInsets.all(16),
          child: Column(
            crossAxisAlignment: CrossAxisAlignment.stretch,
            children: [
              Row(
                children: [
                  Icon(icon, size: 20, color: theme.colorScheme.primary),
                  const SizedBox(width: 10),
                  Expanded(
                    child: Text(
                      name,
                      style: theme.textTheme.titleMedium?.copyWith(
                        fontWeight: FontWeight.w700,
                      ),
                    ),
                  ),
                ],
              ),
              const SizedBox(height: 10),
              ...children,
            ],
          ),
        ),
      ),
    );
  }

  Widget _line(String label, String value) => Padding(
    padding: const EdgeInsets.symmetric(vertical: 5),
    child: Row(
      crossAxisAlignment: CrossAxisAlignment.start,
      children: [
        Expanded(
          flex: 4,
          child: Text(
            label,
            style: TextStyle(
              color: Theme.of(context).colorScheme.onSurfaceVariant,
            ),
          ),
        ),
        Expanded(flex: 6, child: Text(value, textAlign: TextAlign.end)),
      ],
    ),
  );
  Widget _note(String text) => Padding(
    padding: const EdgeInsets.only(top: 6),
    child: Text(
      text,
      style: Theme.of(context).textTheme.bodySmall?.copyWith(
        height: 1.5,
        color: Theme.of(context).colorScheme.onSurfaceVariant,
      ),
    ),
  );
  Widget _button(String name, String op) =>
      TextButton(onPressed: busy ? null : () => _open(op), child: Text(name));
  String _yn(Object? v, String y, String n) => v == null
      ? '待确认'
      : v == true
      ? y
      : n;
  String _summary(dynamic value) {
    if (value is! Map) return '待确认';
    final font = value['font']?.toString().trim();
    final tone = switch (value['night']) {
      'yes' => '深色',
      'no' => '浅色',
      _ => '自动',
    };
    final clock = switch (value['clock']) {
      '24' => '24 小时',
      '12' => '12 小时',
      _ => '默认时间制',
    };
    return [
      tone,
      clock,
      font == null || font.isEmpty || font == 'null' ? '默认字号' : '字号 $font×',
    ].join(' · ');
  }

  @override
  Widget build(BuildContext context) {
    final net = state['network'] is Map ? state['network'] as Map : const {};
    final zone = state['regional'] is Map ? state['regional'] as Map : const {};
    final channel = switch (net['hostTransport']) {
      'wifi' => 'Wi-Fi',
      'cellular' => '移动数据',
      'ethernet' => '有线网络',
      'vpn' => 'VPN',
      'none' => '未连接',
      'other' => '其他',
      _ => '待确认',
    };
    final dns = switch (net['dnsState']) {
      'synced' => '与手机一致',
      'updated' => '已更新',
      'unsupported' => '当前网络不支持',
      'unavailable' => '未获取',
      'failed' => '更新失败',
      _ => '待确认',
    };
    return ListView(
      padding: const EdgeInsets.all(16),
      children: [
        Row(
          children: [
            Expanded(
              child: Text(
                ready ? '当前实例 · Android 13' : '请先启动虚拟机',
                style: Theme.of(context).textTheme.titleSmall,
              ),
            ),
            TextButton.icon(
              onPressed: busy ? null : () => _load(),
              icon: const Icon(Icons.refresh, size: 18),
              label: const Text('刷新'),
            ),
          ],
        ),
        if (busy) const LinearProgressIndicator(minHeight: 2),
        if (error != null || notice != null)
          Padding(
            padding: const EdgeInsets.symmetric(vertical: 10),
            child: Text(
              error ?? notice!,
              style: TextStyle(
                color: error != null
                    ? Theme.of(context).colorScheme.error
                    : Theme.of(context).colorScheme.primary,
              ),
            ),
          ),
        _card('网络与移动数据', Icons.network_check_rounded, [
          _line('手机网络', channel),
          _line('手机联网检测', _yn(net['hostValidated'], '通过', '未通过')),
          _line('计费网络', _yn(net['metered'], '是', '否')),
          if (ready) ...[
            _line('虚拟机网卡', _yn(net['guestConnected'], 'eth0 · 已连接', '未连接')),
            _line('DNS', dns),
            _line('客体联网检测', _yn(net['guestValidated'], '通过', '未确认外网')),
          ],
          _note('虚拟机通过手机联网。手机使用移动数据时会消耗套餐流量，客体内没有独立 SIM 卡。'),
          Wrap(
            spacing: 8,
            children: [_button('手机网络设置', 'network'), _button('流量使用情况', 'data')],
          ),
        ]),
        _card('蓝牙与文件', Icons.bluetooth_rounded, [
          _line(
            '手机蓝牙音频',
            _yn(style?['bluetoothAudio'], '已检测到输出设备', '未检测到输出设备'),
          ),
          _note('在手机上配对音箱或耳机。虚拟机应用不能直接扫描或连接蓝牙设备。传文件时，在「文件互传」中点分享，选择手机提供的蓝牙入口。'),
          Align(
            alignment: Alignment.centerLeft,
            child: _button('手机蓝牙设置', 'bluetooth'),
          ),
        ]),
        _card('系统与显示', Icons.phonelink_setup_rounded, [
          _line('客体语言', zone['locale']?.toString() ?? '待确认'),
          _line('客体时区', zone['timeZone']?.toString() ?? '待确认'),
          _line('手机显示', _summary(style?['phone'])),
          _line('客体显示', _summary(style?['guest'])),
          _note('按当前手机外观同步深浅色、时间制和字号。只修改此实例，可恢复原值。'),
          Wrap(
            spacing: 8,
            children: [
              FilledButton.tonal(
                onPressed: !ready || busy || style == null
                    ? null
                    : () => _load('sync'),
                child: const Text('同步手机显示'),
              ),
              if (style?['canRestore'] == true)
                TextButton(
                  onPressed: !ready || busy ? null : () => _load('restore'),
                  child: const Text('恢复显示原值'),
                ),
              TextButton(
                onPressed: !ready || busy ? null : () => _load('settings'),
                child: const Text('打开客体设置'),
              ),
            ],
          ),
        ]),
        _card('应用授权', Icons.shield_outlined, [
          const Text('从虚拟机首页进入「应用权限」，逐个确认普通权限。'),
          _note('内置实例共享手机内核，没有独立启动分区，不支持刷入 Magisk。「客体 Root 管理」仅用于内置操作。'),
        ]),
      ],
    );
  }
}
