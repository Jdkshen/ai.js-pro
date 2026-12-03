"nodejs";
// 在内置图片中找回裁剪出的模板。用原分辨率计算特征，无需截图授权或联网。
const path = require('path');
const image = require('image');

async function main() {
    const scene = await image.readImage(path.join(__dirname, 'hellokitty.jpg'));
    let template, sceneFeatures, objectFeatures;
    try {
        const x = 40, y = 30, width = 120, height = 120;
        template = image.clipSync(scene, x, y, width, height);
        const started = Date.now();
        sceneFeatures = await scene.detectAndComputeFeatures({ scale: 1 });
        objectFeatures = await template.detectAndComputeFeatures({ scale: 1 });
        // 调试时可传入 { drawMatches: path.join(__dirname, 'matches.jpg') } 输出匹配图。
        const result = await image.matchFeatures(sceneFeatures, objectFeatures);
        const expected = { x: x + width / 2, y: y + height / 2 };
        if (!result?.center || Math.abs(result.center.x - expected.x) > 5 ||
                Math.abs(result.center.y - expected.y) > 5) {
            throw new Error('特征匹配未找到内置模板，结果：' + JSON.stringify(result));
        }
        console.log(JSON.stringify({
            ok: true, api: 'image.matchFeatures', center: result.center, expected,
            matches: result.matches, ms: Date.now() - started
        }));
    } finally {
        if (objectFeatures) objectFeatures.recycle();
        if (sceneFeatures) sceneFeatures.recycle();
        if (template) template.recycle();
        scene.recycle();
    }
}

main().catch(error => {
    console.error(error);
    process.exitCode = 1;
});
