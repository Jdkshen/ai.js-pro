package com.stardust.autojs.components;

import android.content.Context;
import android.content.res.AssetManager;
import android.content.res.Resources;
import android.os.Build;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.zip.CRC32;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

/** Provides a verified file component's raw model assets to the real MLKit native pipeline. */
final class ComponentMlKitAssets {
    static final String LIBRARY = "libmlkit_google_ocr_pipeline.so";
    static final String PREFIX = "assets/mlkit-google-ocr-models/";
    static final String PROBE = "mlkit-google-ocr-models/taser_tflite_gocrchinese_and_latin_mbv2_aksara_layout_gcn_mobile_runner.binarypb";
    private static final Map<Resources, Set<String>> ATTACHED = new IdentityHashMap<>();
    private static final List<Object> RETAINED = new ArrayList<>();

    private ComponentMlKitAssets() { }

    static void requirePayload(ComponentDescriptor descriptor) {
        if (!descriptor.manifest().nativeLibraries.contains(LIBRARY)
                || !descriptor.libraryFile(LIBRARY).isFile()
                || !descriptor.metadata().files().containsKey("assets/" + PROBE)
                || !new File(descriptor.assetsDir(), PROBE).isFile()) {
            throw new ComponentException("OCR_MLKIT_COMPONENT_UPGRADE_REQUIRED", descriptor.id(),
                    descriptor.versionDir().getAbsolutePath(),
                    "OCR 文件组件缺少完整 MLKit native/模型载荷，请在组件页升级 OCR 组件包后重试");
        }
    }

    static synchronized void prepare(Context context, ComponentDescriptor descriptor) {
        requirePayload(descriptor);
        try {
            if (context == null) throw new IllegalStateException("MLKit Application Context 不存在");
            Resources resources = context.getResources();
            String key = descriptor.versionDir().getCanonicalPath();
            Set<String> installed = ATTACHED.get(resources);
            if (installed == null || !installed.contains(key)) {
                if (Build.VERSION.SDK_INT >= 30) {
                    RETAINED.add(Api30.attach(resources, descriptor.versionDir()));
                } else {
                    File archive = legacyAssetArchive(descriptor, context.getCodeCacheDir());
                    Method add = AssetManager.class.getMethod("addAssetPath", String.class);
                    Object cookie = add.invoke(resources.getAssets(), archive.getAbsolutePath());
                    if (!(cookie instanceof Number) || ((Number) cookie).intValue() == 0) {
                        throw new IllegalStateException("AssetManager 拒绝组件模型资源包：" + archive);
                    }
                }
                if (installed == null) { installed = new HashSet<>(); ATTACHED.put(resources, installed); }
                installed.add(key);
            }
            try (InputStream probe = context.getAssets().open(PROBE)) {
                if (probe.read() < 0) throw new IllegalStateException("MLKit 组件模型为空：" + PROBE);
            }
            ComponentLog.i("ComponentMlKitAssets", "MLKit real AssetManager ready from file component " + key);
        } catch (Exception failure) {
            throw new ComponentException("OCR_MLKIT_ASSETS_UNAVAILABLE", descriptor.id(),
                    descriptor.versionDir().getAbsolutePath(),
                    "无法把组件模型提供给真实 MLKit AssetManager：" + failure, failure);
        }
    }

    private static final class Api30 {
        static Object attach(Resources resources, File directory) throws Exception {
            android.content.res.loader.ResourcesProvider provider =
                    android.content.res.loader.ResourcesProvider.loadFromDirectory(directory.getAbsolutePath(), null);
            android.content.res.loader.ResourcesLoader loader = new android.content.res.loader.ResourcesLoader();
            loader.addProvider(provider);
            try {
                resources.addLoaders(loader);
                return loader;
            } catch (Throwable error) {
                loader.removeProvider(provider);
                provider.close();
                throw error;
            }
        }
    }

    /** Older Android only accepts a ZIP asset path; this is a data archive, never an installed APK. */
    static File legacyAssetArchive(ComponentDescriptor descriptor, File cache) throws Exception {
        File directory = new File(cache, "component-mlkit/" + descriptor.id() + "-" + descriptor.version());
        if (!directory.isDirectory() && !directory.mkdirs()) throw new java.io.IOException("无法创建 MLKit 资产缓存");
        File archive = File.createTempFile("models-", ".zip", directory);
        byte[] buffer = new byte[65536];
        try (ZipOutputStream output = new ZipOutputStream(new FileOutputStream(archive))) {
            for (String name : descriptor.metadata().files().keySet()) {
                if (!name.startsWith(PREFIX)) continue;
                File source = new File(descriptor.versionDir(), name);
                CRC32 crc = new CRC32();
                try (InputStream input = new FileInputStream(source)) {
                    int count; while ((count = input.read(buffer)) != -1) crc.update(buffer, 0, count);
                }
                ZipEntry entry = new ZipEntry(name);
                entry.setMethod(ZipEntry.STORED); entry.setSize(source.length()); entry.setCrc(crc.getValue());
                output.putNextEntry(entry);
                try (InputStream input = new FileInputStream(source)) {
                    int count; while ((count = input.read(buffer)) != -1) output.write(buffer, 0, count);
                }
                output.closeEntry();
            }
        }
        archive.setReadOnly();
        return archive;
    }
}
