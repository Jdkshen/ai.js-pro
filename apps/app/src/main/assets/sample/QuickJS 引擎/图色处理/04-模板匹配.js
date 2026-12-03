"quickjs";
// 用内置图片练习全图找图和区域模板匹配。
const imageRoot = 'asset://sample/Rhino 引擎/图片与图色处理/找图/';
const expected = { x: 221, y: 130 };
const warmup = 3;
const rounds = 15;

function isExpected(point) {
    return point != null && point.x === expected.x && point.y === expected.y;
}

function measure(name, search, verify) {
    const samples = [];
    for (let index = 0; index < warmup + rounds; index++) {
        const start = performance.now();
        const result = search();
        const elapsed = performance.now() - start;
        if (!verify(result)) throw new Error(name + ' 未找到预期坐标 (' + expected.x + ', ' + expected.y + ')');
        if (index >= warmup) samples.push(elapsed);
    }
    samples.sort(function (a, b) { return a - b; });
    console.log(name + '，样本 ' + rounds + ' 次，中位数 ' +
        samples[Math.floor(rounds / 2)].toFixed(3) + ' ms，P95 ' +
        samples[Math.ceil(rounds * 0.95) - 1].toFixed(3) + ' ms');
}

let source = null;
let template = null;
try {
    source = images.read(imageRoot + 'super_mario.jpg');
    template = images.read(imageRoot + 'block.png');
    if (!source || !template) throw new Error('无法读取示例图像');

    measure('全图 findImage', function () {
        return images.findImage(source, template, { threshold: 0.98 });
    }, isExpected);

    const region = [205, 115, 64, 48];
    measure('指定区域 matchTemplate', function () {
        return images.matchTemplate(source, template, { region: region, threshold: 0.98, max: 3 });
    }, function (result) {
        return result.matches.some(function (match) { return isExpected(match.point); });
    });

    const best = images.matchTemplate(source, template, {
        region: region, threshold: 0.98, max: 1
    }).best();
    console.log('QUICKJS_TEMPLATE_MATCH_OK', { point: best.point, similarity: best.similarity });
} finally {
    if (template) template.recycle();
    if (source) source.recycle();
}
