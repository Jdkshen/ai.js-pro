"nodejs";

const { device } = require('device');

// 读取常用设备状态，运行示例不会触发振动。
console.log(`device.battery = ${device.battery}`);
console.log(`device.batteryPluggedTypes = ${device.batteryPluggedTypes}`);
console.log(`device.bootloader = ${device.bootloader}`);
console.log(`device.brightness = ${device.brightness}`);
console.log(`device.brightnessMode = ${device.brightnessMode}`);
console.log(`device.cpuApis = ${device.cpuApis}`);
console.log(`device.display = ${device.display}`);
console.log(`device.displayMetrics = ${device.displayMetrics}`);
console.log(`device.fingerprint = ${device.fingerprint}`);
console.log(`device.getVolume('alarm') = ${device.getVolume('alarm')}`);
console.log(`device.getVolumeRange('voice_call') =`, device.getVolumeRange('voice_call'));
console.log(`device.hardware = ${device.hardware}`);
console.log(`device.screenHeight = ${device.screenHeight}`);
console.log(`device.screenWidth = ${device.screenWidth}`);
console.log(`device.externalStorageDirectory = ${device.externalStorageDirectory}`);

console.log(`device.memoryInfo =`, device.memoryInfo);
console.log(`device.product =`, device.product);

// 需要演示振动时，可解除下方两行注释。
// device.vibrate(1000);
// setTimeout(() => device.cancelVibration(), 500);
