"nodejs";
// 批量像素读取(getPixels)
// 同时演示矩形批读、散点批读及颜色计数。使用内置图片，无需截图授权。
const assert = require('assert').strict;
const path = require('path');
const files = require('files');
const OUT = require('path').join(__dirname, '01_getPixels.json');
function writeResult(value) {
    try { files.write(OUT, JSON.stringify(value)); } catch (error) { console.error('写结果失败：', error); }
    console.log(JSON.stringify(value));
}

const images = require('image');
let image;
try {
    image = images.readImageSync(path.join(__dirname, 'template.png'));
    const size = images.sizeOf(image);
    const width = Math.min(48, size.width);
    const height = Math.min(48, size.height);
    const region = [0, 0, width, height];

    // argb：4 字节/像素，适合直接做颜色判断；gray：1 字节/像素，适合匹配/OCR。
    const argbStarted = Date.now();
    const argb = image.getPixels({ format: 'argb', region: region });
    const argbMs = Date.now() - argbStarted;
    const grayStarted = Date.now();
    const gray = image.getPixels({ format: 'gray', region: region });
    const grayMs = Date.now() - grayStarted;

    assert.equal(argb.data.length, width * height * 4);
    assert.equal(gray.data.length, width * height);
    // getPixels 的 ARGB 数据按小端排列，像素值仍为 0xAARRGGBB。
    const bytes = new DataView(argb.data.buffer, argb.data.byteOffset, argb.data.byteLength);
    const points = [[0, 0], [width - 1, 0], [0, height - 1], [width - 1, height - 1]];
    const sampled = image.samplePixels(points);
    const pixelStarted = Date.now();
    points.forEach(([x, y], index) => {
        const value = image.pixel(x, y);
        const pixel = Number(typeof value.toInt === 'function' ? value.toInt() : value) | 0;
        assert.equal(bytes.getInt32((y * width + x) * 4, true), pixel);
        assert.equal(sampled[index], pixel);
    });
    const pixelMs = Date.now() - pixelStarted;

    const target = bytes.getInt32(0, true);
    let expectedCount = 0;
    for (let offset = 0; offset < bytes.byteLength; offset += 4) {
        // 找色和颜色计数都忽略 alpha。
        if ((bytes.getInt32(offset, true) & 0xffffff) === (target & 0xffffff)) expectedCount++;
    }
    const count = image.countColor(target, { threshold: 0, region });
    assert.equal(count, expectedCount);

    writeResult({
        ok: true,
        api: 'Image.getPixels',
        image: { width: size.width, height: size.height },
        region,
        argb: {
            width: argb.width, height: argb.height, format: argb.format,
            bytes: argb.data.length, firstBytes: Array.from(argb.data.slice(0, 8)), ms: argbMs
        },
        gray: {
            width: gray.width, height: gray.height, format: gray.format,
            bytes: gray.data.length, firstValues: Array.from(gray.data.slice(0, 8)), ms: grayMs
        },
        pixelCompare: {
            count: points.length, ms: pixelMs,
            note: 'pixel() 适合查单点，samplePixels() 适合散点，getPixels() 适合读取整块区域'
        },
        colorCount: count
    });
} catch (error) {
    writeResult({ ok: false, api: 'Image.getPixels', error: String(error && error.stack || error) });
    process.exitCode = 1;
} finally {
    if (image) image.recycle();
}
