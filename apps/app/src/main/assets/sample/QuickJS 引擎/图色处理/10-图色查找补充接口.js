"quickjs";
// 图色查找补充接口
// 用途：findColorEquals / detectsColor / findImageInRegion / colors 工具补充用法 / countColor 颜色计数
// 已有可用截图时使用截图，否则使用 OpenCV 合成帧。
// 覆盖：images / colors

function withFrame(callback) {
    var frame = null;
    var synthetic = false;
    try {
        frame = images.captureScreen();
    } catch (error) {
        frame = null;
    }
    if (frame === null || frame === undefined) {
        var opencv = images.opencv;
        var mat = new opencv.Mat(64, 64, opencv.CvType.CV_8UC4);
        try {
            mat.setTo(new opencv.Scalar(16, 96, 240, 255));
            frame = images.matToImage(mat);
        } finally {
            mat.release();
        }
        synthetic = true;
    }
    try {
        return callback(frame, synthetic);
    } finally {
        frame.recycle();
    }
}

withFrame(function (frame, synthetic) {
    var target = synthetic ? '#1060F0' : '#FFFFFF';
    console.log('帧来源 = ' + (synthetic ? 'OpenCV 合成帧' : '屏幕截图')
        + '，目标颜色 = ' + target + '，尺寸 ' + frame.width + 'x' + frame.height);

    // 1) findColorEquals：精确匹配（threshold = 0）
    console.log('findColorEquals = ' + JSON.stringify(images.findColorEquals(frame, target)));

    // 2) detectsColor：逐点判定是否与目标色相似
    var point = images.findColor(frame, target, { threshold: 4 });
    if (point !== null) {
        console.log('detectsColor(命中点) = ' + images.detectsColor(frame, target, point.x, point.y, 4));
    } else {
        console.log('未命中目标色，用左上角像素判定 = '
            + images.detectsColor(frame, target, 0, 0, 255));
    }

    // 3) findImageInRegion：在指定区域内做模板匹配（模板用帧自身裁剪，必定命中）
    var template = images.clip(frame, 0, 0, Math.min(32, frame.width), Math.min(32, frame.height));
    try {
        var found = images.findImageInRegion(frame, template, 0, 0, frame.width, frame.height, 0.9);
        console.log('findImageInRegion(全屏) = ' + JSON.stringify(found));

        // 8x8 过小区域（模板 32x32 > 区域 8x8）：与 Rhino/Pro 一致 —— 报「Template … is larger than …」错误
        var rejectedOversizedTemplate = false;
        try {
            images.findImageInRegion(frame, template, 0, 0, 8, 8, 0.9);
        } catch (error) {
            if (!String(error).includes('larger than')) throw error;
            rejectedOversizedTemplate = true;
            console.log('findImageInRegion 已拒绝过小的搜索区域');
        }
        if (!rejectedOversizedTemplate) throw new Error('过小的模板搜索区域未被拒绝');
    } finally {
        template.recycle();
    }

    // 4) 颜色工具：colors.isSimilar / rgb / argb / 通道读取
    var parsed = colors.parseColor(target);
    console.log('colors.parseColor = ' + parsed
        + ', isSimilar(自身) = ' + colors.isSimilar(parsed, target, 0)
        + ', alpha = ' + colors.alpha(parsed)
        + ', red = ' + colors.red(parsed)
        + ', toString = ' + colors.toString(parsed));

    // 5) countColor：数「与参考色相近」的像素个数（纯原生计数、不建对象；比 findAllPointsForColor 省内存）
    var region = [0, 0, Math.min(200, frame.width), Math.min(200, frame.height)];
    var exactCount = images.countColor(frame, target, { region: region, threshold: 0 });
    if (synthetic && exactCount !== region[2] * region[3]) throw new Error('合成帧精确计数不符');
    console.log('countColor(' + region[2] + 'x' + region[3] + ', threshold 4) = '
        + images.countColor(frame, target, { region: region, threshold: 4 })
        + '，threshold 0（精确）= ' + exactCount);
    console.log('countColor 不给 region = 整帧计数 = ' + images.countColor(frame, target));
});

console.log('=== IMAGE_LOOKUP_EXTRA_DONE ===');
