"quickjs";
// 用内置图片演示旋转、滤镜、拼接和 Base64 往返。

const resources = [];
function keep(frame) {
    if (!frame) throw new Error('生成图像失败');
    resources.push(frame);
    return frame;
}

function checkSize(frame, width, height, step) {
    if (frame.width !== width || frame.height !== height) {
        throw new Error(step + ' 尺寸不符：' + frame.width + ' × ' + frame.height);
    }
}

try {
    const source = keep(images.read('asset://sample/Rhino 引擎/图片与图色处理/找图/super_mario.jpg'));
    const frame = keep(images.clip(source, 205, 115, 64, 48));
    checkSize(keep(images.rotate(frame, 90)), 48, 64, '旋转 90°');
    checkSize(keep(images.rotate(frame, 180)), 64, 48, '旋转 180°');
    checkSize(keep(images.rotate(frame, 270)), 48, 64, '旋转 270°');

    const grayscale = keep(images.grayscale(frame));
    const threshold = keep(images.threshold(grayscale, 128, 255, 0));
    const blurred = keep(images.blur(threshold, 5));
    checkSize(blurred, 64, 48, '灰度、阈值和模糊');
    checkSize(keep(images.scale(frame, 0.5)), 32, 24, '缩放');

    const encoded = images.toBase64(frame, 'png', 100);
    const decoded = keep(images.fromBase64(encoded));
    checkSize(decoded, 64, 48, 'Base64 解码');
    if (images.pixel(decoded, 7, 8) !== images.pixel(frame, 7, 8)) {
        throw new Error('PNG 编解码像素不一致');
    }
    const merged = keep(images.concat(frame, decoded, 'horizontal'));
    checkSize(merged, 128, 48, '水平拼接');
    console.log('IMAGES_ADVANCED_OK', {pngBase64Length: encoded.length, merged: [128, 48]});
} finally {
    for (let i = resources.length - 1; i >= 0; i--) resources[i].recycle();
}
