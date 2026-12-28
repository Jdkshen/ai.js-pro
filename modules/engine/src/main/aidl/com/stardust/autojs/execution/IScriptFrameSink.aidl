package com.stardust.autojs.execution;
import android.graphics.Bitmap;
import android.os.ParcelFileDescriptor;

// Synchronous: the sender owns the immutable bitmap through the parcel write.
interface IScriptFrameSink {
    void deliver(String requestId, in Bitmap pixels);
    void deliverJpeg(String requestId, in ParcelFileDescriptor pipe);
}
