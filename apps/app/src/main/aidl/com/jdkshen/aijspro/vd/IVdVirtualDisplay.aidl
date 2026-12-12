package com.jdkshen.aijspro.vd;

import android.os.Bundle;
import android.view.Surface;

interface IVdVirtualDisplay {
    String start();
    String stop();
    String tap(int x, int y);
    String swipe(int x1, int y1, int x2, int y2, int ms);
    String key(String k);
    String grab();
    String status();
    String saveJpeg(String path);

    // 路线 A（画中画直通）：把输出 Surface 交给服务端建屏，零拷贝；帧由 Activity PixelCopy 推回
    String attachSurface(in Surface surface, int width, int height, int dpi);
    String detachSurface();
    void pushJpeg(in byte[] jpeg);

    // 实时三段式触摸（§4.39）：用 InputManager.injectInputEvent 而不是 fork input 进程，
    // 让「按住拖动」每 16ms 跟手，而不是抬手才一次性重放。
    String touchBegin(int displayId, int x, int y, long downTime);
    String touchMove(int displayId, int x, int y, long eventTime);
    String touchEnd(int displayId, int x, int y, long eventTime);
    String touchCancel(int displayId, int x, int y, long eventTime);
    String attachOwnedSurface(in Surface surface, int width, int height, int dpi, String owner);
    String detachOwnedSurface(String owner);
    String touchOwned(String owner, int action, int displayId, int x, int y, long time);
    String pushOwnedJpeg(String owner, in byte[] jpeg);

    // Append to preserve the transaction IDs and response format of the legacy methods.
    Bundle exportJpeg(String path, String expectedEpoch, long minimumSequence);
    Bundle pushOwnedJpegFrame(String owner, in byte[] jpeg, long observedUptimeMs);
}
