package com.stardust.autojs.runtime.api;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

public class YoloSampleComponentTest {
    private static final String MODEL = "sample/QuickJS 引擎/YOLO目标检测/DNN/models/yolo26_160.onnx";

    @Test
    public void bothShippedDirectoryNamesResolveTheExample() {
        assertTrue(Yolo.isSampleModelAsset(MODEL));
        assertTrue(Yolo.isSampleModelAsset(MODEL.replace("QuickJS 引擎", "QuickJS 新引擎")));
    }

    @Test
    public void customOrMissingFilesMustNotProvisionTheExample() {
        assertFalse(Yolo.isSampleModelAsset(null));
        assertFalse(Yolo.isSampleModelAsset(""));
        assertFalse(Yolo.isSampleModelAsset("models/yolo26_160.onnx"));
        assertFalse(Yolo.isSampleModelAsset("/sdcard/" + MODEL));
        assertFalse(Yolo.isSampleModelAsset(MODEL.replace("160", "640")));
        assertFalse(Yolo.isSampleModelAsset(MODEL.replace("yolo26_160.onnx", "labels.txt")));
        assertFalse(Yolo.isSampleModelAsset(MODEL + ".bak"));
    }
}
