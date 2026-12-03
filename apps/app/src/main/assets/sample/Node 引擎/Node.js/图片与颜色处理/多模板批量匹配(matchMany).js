"nodejs";
// 多模板批量匹配(matchMany)
// windows × templates 一次宿主调用完成，输出每个窗口的最佳结果与总耗时。
const files = require('files');
const OUT = require('path').join(__dirname, '03_matchMany.json');
function writeResult(value) {
    try { files.write(OUT, JSON.stringify(value)); } catch (error) { console.error('写结果失败：', error); }
    console.log(JSON.stringify(value));
}

const images = require('image');
let scene, templateA, templateB;
try {
    const base = typeof __dirname === 'string' ? __dirname : files.cwd();
    scene = images.readImageSync(base + '/template.png');
    // 模板 A 只完整位于窗口 0。模板 B 位于两个窗口内。
    templateA = images.clipSync(scene, 60, 110, 32, 32);
    templateB = images.clipSync(scene, 120, 60, 40, 40);
    const windows = [
        [0, 0, 220, 220],
        [100, 40, 220, 220]
    ];
    const started = Date.now();
    const results = scene.matchMany(windows, [templateA, templateB], { threshold: 0.9, level: 0, limit: 3 });
    const ms = Date.now() - started;
    for (const [windowIndex, templateIndex, x, y] of [[0, 0, 60, 110], [0, 1, 120, 60], [1, 1, 120, 60]]) {
        const best = results[windowIndex][templateIndex][0];
        if (!best || best.x !== x || best.y !== y) {
            throw new Error('窗口 ' + windowIndex + ' 中模板 ' + templateIndex + ' 的源图坐标不正确');
        }
    }
    // results[windowIndex][templateIndex] = 匹配数组（坐标是源图坐标系）。
    const summary = results.map(function (perTemplate, w) {
        return perTemplate.map(function (list, t) {
            const best = list[0] || null;
            return {
                window: windows[w], templateIndex: t,
                best: best ? { x: best.x, y: best.y, similarity: best.similarity } : null
            };
        });
    });
    writeResult({
        ok: true, api: 'Image.matchMany',
        windows: windows.length, templates: 2, ms,
        summary,
        note: '每个窗口独立返回 × 每个模板的匹配列表；宿主已把窗口偏移加回源图坐标'
    });
} catch (error) {
    writeResult({ ok: false, api: 'Image.matchMany', error: String(error && error.stack || error) });
    process.exitCode = 1;
} finally {
    if (templateA) templateA.recycle();
    if (templateB) templateB.recycle();
    if (scene) scene.recycle();
}
