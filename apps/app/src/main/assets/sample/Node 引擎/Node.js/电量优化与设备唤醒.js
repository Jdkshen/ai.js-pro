"nodejs";

const {
   isIgnoringBatteryOptimizations,
   requestIgnoreBatteryOptimizations,
   wakeUp,
   isScreenOn,
} = require('power_manager');
const { delay } = require('lang');
const { OS } = require('device');
const { showToast } = require('toast');
const { lockScreen, accessibility } = require('accessibility');

async function main() {
   if (require('plugins').getDisplayInfo()) {
      console.log('是否忽略电池优化:', isIgnoringBatteryOptimizations());
      console.log('手机屏幕是否亮着:', isScreenOn());
      console.log('锁屏、唤醒和电池优化设置由手机共享，虚拟屏只读。');
      return;
   }
   // 请求忽略电池优化
   if (!isIgnoringBatteryOptimizations()) {
      console.log('requestIgnoreBatteryOptimizations');
      requestIgnoreBatteryOptimizations();
      await delay(5000);
   }
   console.log('当前屏幕是否亮着:', isScreenOn());

   // 锁定屏幕，Android 9以上用无障碍权限锁屏，否则提示用户自行锁屏
   if (OS.sdkVersionCode >= OS.ANDROID_P.code) {
      await accessibility.enableService();
      showToast('将自动锁定屏幕再自动唤醒屏幕');
      await delay(2000);
      lockScreen();
   } else {
      showToast('请立即锁定屏幕，几秒后将自动唤醒屏幕');
      await delay(2000);
   }

   await delay(5000);
   console.log('当前屏幕是否亮着:', isScreenOn());
   // 唤醒屏幕
   wakeUp();
}

main();