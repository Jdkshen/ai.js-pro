"rhino";
// 默认只读。主程序与独立 APK 都支持以下四项。
log('稳定模式 ' + $settings.isEnabled('stable_mode'));
log('使用 Root 启用无障碍服务 ' + $settings.isEnabled('enable_accessibility_service_by_root'));
log('音量上键停止所有脚本 ' + $settings.isEnabled('stop_all_on_volume_up'));
log('启动时隐藏日志 ' + $settings.isEnabled('not_show_console'));
// 仅在主程序内取消下一行注释，独立 APK 没有此服务。
// log('前台服务 ' + $settings.isEnabled('foreground_service'));

// 自定义键区分大小写，未写入时为 false。两个键互相独立，都不会让屏幕常亮。
log('stayAwake = ' + $settings.isEnabled('stayAwake'));
log('stay_awake = ' + $settings.isEnabled('stay_awake'));

// 要测试跨引擎共享，可在一个引擎中取消下一行注释，运行后再从另一引擎读取。
// $settings.setEnabled('demo.showHints', true);
log('demo.showHints = ' + $settings.isEnabled('demo.showHints'));
