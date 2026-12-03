package com.stardust.autojs.runtime.api;

import java.util.concurrent.ExecutionException;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

/** A dead vendor worker must not leave its owning script permanently waiting. */
final class OcrTaskWaiter {
    private OcrTaskWaiter() { }
    static <T> T await(Future<T> result, long timeoutMillis)
            throws InterruptedException, ExecutionException, TimeoutException {
        if (timeoutMillis <= 0) throw new IllegalArgumentException("OCR 等待时间必须大于零");
        return result.get(timeoutMillis, TimeUnit.MILLISECONDS);
    }
}
