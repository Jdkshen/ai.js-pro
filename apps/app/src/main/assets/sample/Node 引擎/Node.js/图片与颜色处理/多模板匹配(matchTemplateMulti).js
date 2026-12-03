"nodejs";
// 多模板匹配(matchTemplateMulti)
// templates 数组一次调用，返回每个模板各自的最佳匹配（同源图 Mat 内循环）。
const files = require('files');
const OUT = require('path').join(__dirname, '04_matchTemplateMulti.json');
function writeResult(value) {
    try { files.write(OUT, JSON.stringify(value)); } catch (error) { console.error('写结果失败：', error); }
    console.log(JSON.stringify(value));
}

const images = require('image');
const templates = [];
let scene;
try {
    const base = typeof __dirname === 'string' ? __dirname : files.cwd();
    scene = images.readImageSync(base + '/template.png');
    // 图片四角是纯透明区域，选有纹理的块，避免常量模板产生满屏假命中。
    const boxes = [[60, 110, 32, 32], [100, 100, 32, 32], [200, 40, 40, 40]];
    for (const box of boxes) templates.push(images.clipSync(scene, ...box));
    const started = Date.now();
    const results = scene.matchTemplateMulti(templates, { threshold: 0.9, level: 0, limit: 4 });
    const ms = Date.now() - started;
    const best = results.map(function (list, index) {
        const first = list[0] || null;
        if (!first || first.x !== boxes[index][0] || first.y !== boxes[index][1]) {
            throw new Error('模板 ' + index + ' 的最佳坐标与裁剪位置不一致');
        }
        return {
            templateIndex: index,
            count: list.length,
            best: first ? { x: first.x, y: first.y, similarity: first.similarity } : null
        };
    });
    writeResult({
        ok: true, api: 'Image.matchTemplateMulti',
        scene: { width: scene.width, height: scene.height },
        templateCount: templates.length, ms, best,
        note: '返回数组与 templates 同序；每个模板只跑一次检测'
    });
} catch (error) {
    writeResult({ ok: false, api: 'Image.matchTemplateMulti', error: String(error && error.stack || error) });
    process.exitCode = 1;
} finally {
    for (const template of templates) template.recycle();
    if (scene) scene.recycle();
}
