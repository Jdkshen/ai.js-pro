"nodejs";

const sensors = require('sensors');
const { delay } = require('lang');

async function main() {
    const supported = [];
    const readings = {};
    try {
        for (const name of ['accelerometer', 'orientation', 'ambient_temperature', 'relative_humidity']) {
            const sensor = sensors.getSensor(name);
            if (!sensor) {
                console.log('设备未提供传感器：' + name);
                continue;
            }
            supported.push(sensor);
            sensor.enableSensorEvent(sensors.SensorDelay.Normal).on('change', (event, ...values) => {
                const prior = readings[name];
                readings[name] = { samples: prior ? prior.samples + 1 : 1, latest: values };
            });
        }
        if (supported.length) await delay(3000);
        console.log(JSON.stringify({ ok: true, supported: supported.length, readings }));
    } finally {
        for (const sensor of supported) sensor.disableSensorEvent();
    }
}

main().catch(error => {
    console.error(error);
    process.exitCode = 1;
});
