"rhino";
// 仅生成内存位图，需已安装 OCR 文件组件。无需录屏或无障碍。
(function () {
    var graphics = android.graphics;
    var snapshot = graphics.Bitmap.createBitmap(1080, 2400, graphics.Bitmap.Config.ARGB_8888);
    var canvas = new graphics.Canvas(snapshot);
    var paint = new graphics.Paint(1);
    paint["setColor(int)"](-16777216);
    paint.setTextSize(50);
    var image = com.stardust.autojs.core.image.ImageWrapper.ofBitmap(snapshot);
    var session, mlkit;
    function draw(word) {
        canvas.drawColor(graphics.Color.WHITE, graphics.PorterDuff.Mode.SRC);
        canvas.drawText("TEST 3333", 60, 130, paint);
        canvas.drawText(word, 260, 973, paint);
        canvas.drawText(word, 260, 1273, paint);
    }
    function detect(top, expected) {
        var start = android.os.SystemClock.elapsedRealtimeNanos();
        var items = session.detect(image, {region: [200, top, 650, 140]});
        var elapsedMs = (android.os.SystemClock.elapsedRealtimeNanos() - start) / 1e6;
        var text = items.map(function (item) {
            var r = item.bounds;
            if (!r || r.top < top || r.bottom > top + 140 || r.left < 200 || r.right > 850) {
                throw Error("越界识别框 " + JSON.stringify(r) + " top=" + top);
            }
            return String(item.text);
        }).join("").replace(/\s/g, "");
        if (text !== expected) throw Error("期望 " + expected + "，实际 " + text);
        return {ms: elapsedMs, items: items};
    }
    try {
        session = $ocr.create({backend: "ppocr"});
        draw("文字识别 1234");
        var first = detect(880, "文字识别1234");
        // 原生结果对脚本可变，下一次不能复用已被修改的 Rect。
        first.items[0].raw().bounds.offset(731, 711);
        var repeated = [], changed = [];
        for (var i = 0; i < 11; i++) repeated.push(detect(880, "文字识别1234").ms);
        detect(1180, "文字识别1234");
        for (var k = 0; k < 11; k++) {
            var word = k % 2 ? "文字识别 1234" : "速度测试 5678";
            draw(word);
            changed.push(detect(880, word.replace(/\s/g, "")).ms);
        }
        detect(1850, "");
        mlkit = $ocr.create({backend: "mlkit"});
        if (mlkit.detect(image, {region: [1079, 2399, 1, 1]}).length) {
            throw Error("右下角纯白像素不应识别出文字");
        }
        console.log("OCR_ROI_OK " + JSON.stringify({
            coldMs: first.ms, sameMs: repeated, changedMs: changed
        }));
    } finally {
        try { if (mlkit) mlkit.release(); }
        finally {
            try { if (session) session.release(); }
            finally { image.recycle(); }
        }
    }
})();
