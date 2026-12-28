"nodejs";

const { accessibility, home, back, toggleRecents,
    openNotifications, lockScreen } = require('accessibility');

const { OS } = require('device');

async function main() {
    if (require('plugins').getDisplayInfo()) {
        // 虚拟屏只支持按屏返回、主页。不要锁定手机或展开系统通知。
        await back();
        await home();
        console.log('已向虚拟屏发送返回和主页，未执行手机全局操作');
        return;
    }
    await accessibility.enableService({ toast: true });
    console.log(toggleRecents());
    setTimeout(() => {
        back();
        home();
        openNotifications();
        if (OS.sdkVersionCode >= OS.ANDROID_P.code) {
            lockScreen();
        }
    }, 1000);
}

main();
