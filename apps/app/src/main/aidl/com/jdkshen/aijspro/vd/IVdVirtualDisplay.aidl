package com.jdkshen.aijspro.vd;

import android.os.Bundle;
import android.os.ParcelFileDescriptor;
import android.view.Surface;

interface IVdVirtualDisplay {
    const int MAX_SCREENS = 3;

    // Keep IDs 0..30 stable for existing Binder clients.
    String start() = 0;
    String stop() = 1;
    String tap(int x, int y) = 2;
    String swipe(int x1, int y1, int x2, int y2, int ms) = 3;
    String key(String k) = 4;
    String grab() = 5;
    String status() = 6;
    String saveJpeg(String path) = 7;

    // 路线 A（画中画直通）：把输出 Surface 交给服务端建屏，零拷贝；帧由 Activity PixelCopy 推回
    String attachSurface(in Surface surface, int width, int height, int dpi) = 8;
    String detachSurface() = 9;
    void pushJpeg(in byte[] jpeg) = 10;

    // 实时三段式触摸（§4.39）：用 InputManager.injectInputEvent 而不是 fork input 进程，
    // 让「按住拖动」每 16ms 跟手，而不是抬手才一次性重放。
    String touchBegin(int displayId, int x, int y, long downTime) = 11;
    String touchMove(int displayId, int x, int y, long eventTime) = 12;
    String touchEnd(int displayId, int x, int y, long eventTime) = 13;
    String touchCancel(int displayId, int x, int y, long eventTime) = 14;
    String attachOwnedSurface(in Surface surface, int width, int height, int dpi, String owner) = 15;
    String detachOwnedSurface(String owner) = 16;
    String touchOwned(String owner, int action, int displayId, int x, int y, long time) = 17;
    String pushOwnedJpeg(String owner, in byte[] jpeg) = 18;

    // Append to preserve the transaction IDs and response format of the legacy methods.
    Bundle exportJpeg(String path, String expectedEpoch, long minimumSequence) = 19;
    Bundle pushOwnedJpegFrame(String owner, in byte[] jpeg, long observedUptimeMs) = 20;

    // 0 leaves that dimension unchanged.
    String startSized(int w, int h, int dpi, boolean force) = 21;
    String tapOnDisplay(int x, int y, int displayId) = 22;
    String attachOwnedSurfaceOnDisplay(in Surface surface, int width, int height, int dpi, String owner, int displayId) = 23;
    String keyOwned(String owner, int displayId, String k) = 24;
    String swipeOnDisplay(int x1, int y1, int x2, int y2, int ms, int displayId) = 25;
    String keyOnDisplay(int displayId, String key) = 26;
    ParcelFileDescriptor openScriptFrame(int displayId, String expectedEpoch, long minimumSequence) = 27;
    String foregroundOnDisplay(int displayId) = 28;
    String startScriptGesture(int displayId, in Bundle request) = 29;
    String cancelScriptGesture(int displayId, IBinder token) = 30;

    // Stable, 1-based slots. Only slot 1 owns the legacy HTTP endpoint.
    IBinder screen(int slot) = 31;
    String stopOnDisplay(int displayId) = 32;
    // The external UserService belongs to the app process that bound it.
    boolean attachHost(IBinder owner) = 33;
    // Per-service secret for the legacy 17802 loopback HTTP port (external Shizuku only).
    // Never include it in status() JSON, HTTP replies or logs; only same-app callers ask for it.
    String httpToken() = 34;

    // FLT-04: manual preview multi-touch. Every edge carries the complete pointer snapshot
    // (pointerIds/xs/ys are equal length; actionIndex indexes them for POINTER_DOWN/UP).
    // A single finger uses this path too, with one-element arrays.
    String touchOwnedPointers(String owner, int action, int displayId, int actionIndex, in int[] pointerIds, in int[] xs, in int[] ys, long time) = 35;

    // Opt-in game profile only. Omitted refresh rate still uses transaction 21.
    const int GAME_REFRESH_RATE = 30;
    String startWithRefreshRate(int w, int h, int dpi, int refreshRate) = 36;

    // Background preview only. Pixel data, when present, travels out of band.
    Bundle readStreamFrame(int displayId, int x, int y, int width, int height, String knownEpoch, long knownSequence, int timeoutMs, boolean compare) = 37;

    // Private lease validation only. Never return the owner/token to script code.
    String previewEpoch(int displayId, String owner) = 38;

    // ShizukuApiConstants.USER_SERVICE_TRANSACTION_destroy minus FIRST_CALL_TRANSACTION.
    void destroy() = 16777114;
}
