"nodejs";

const settings = require('settings');

// 默认只读。Object.keys 只列出五个内置属性，不包含 isEnabled 和 setEnabled。
console.log('内置属性 ' + Object.keys(settings).join(', '));
console.log('稳定模式 ' + settings.stableMode.value);
console.log('使用 Root 启用无障碍服务 ' + settings.enableAccessibilityServiceByRoot.value);
console.log('音量上键停止所有脚本 ' + settings.stopAllOnVolumeUp.value);
console.log('启动时隐藏日志 ' + settings.noConsoleOnLaunch.value);
// 仅在主程序内取消下一行注释，独立 APK 没有此服务。
// console.log('前台服务 ' + settings.foregroundService.value);

// 自定义键区分大小写，未写入时为 false。两个键互相独立，都不会让屏幕常亮。
console.log('stayAwake = ' + settings.isEnabled('stayAwake'));
console.log('stay_awake = ' + settings.isEnabled('stay_awake'));

// 可用 settings 或全局 $settings。要测试跨引擎共享，可取消下一行注释再运行。
// settings.setEnabled('demo.showHints', true);
console.log('demo.showHints = ' + $settings.isEnabled('demo.showHints'));
