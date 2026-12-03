"rhino";
var names = [
    ["accelerometer", "加速度"], ["orientation", "方向"], ["gyroscope", "角速度"],
    ["magnetic_field", "磁场"], ["gravity", "重力"], ["linear_acceleration", "线性加速度"],
    ["ambient_temperature", "气温"], ["light", "光照"], ["pressure", "气压"],
    ["proximity", "距离"], ["relative_humidity", "相对湿度"]
];

// 每类传感器最多每 500 毫秒打印一次，3 秒后释放监听。
names.forEach(function (item) {
    var sensor = sensors.register(item[0]);
    if (!sensor) {
        log("设备没有 " + item[1] + " 传感器");
        return;
    }
    var nextLogAt = 0;
    sensor.on("change", function () {
        var now = Date.now();
        if (now < nextLogAt) return;
        nextLogAt = now + 500;
        var readings = [];
        for (var i = 1; i < arguments.length; i++) {
            readings.push(Number(arguments[i]).toFixed(2));
        }
        log(item[1] + " " + readings.join("、"));
    });
});
setTimeout(function () {
    sensors.unregisterAll();
    log("传感器示例结束");
}, 3000);
