package com.stardust.autojs.components;

import java.io.File;

/** Verified read boundary for packaging; includes the original installed manifest receipt. */
public final class ComponentExport {
    private ComponentExport() { }

    public static ComponentDescriptor verifiedActive(File root, String id) {
        ComponentDescriptor descriptor = ComponentStore.requireActive(root, id);
        ComponentTransaction.checkPublisher(root, id, descriptor.version());
        if (!ComponentPluginAliases.supportsFileContextSdk(id, descriptor.metadata().versionCode())) {
            throw new ComponentException("COMPONENT_UPGRADE_REQUIRED", id, descriptor.versionDir().getPath(),
                    "请先更新文件组件再随包：" + id + "，需要 versionCode >= "
                            + ComponentPluginAliases.minimumFileContextSdkVersionCode(id));
        }
        try {
            ComponentIntegrity.verify(descriptor.versionDir());
            requireCoveredPayload(descriptor.versionDir(), descriptor.versionDir(), descriptor.metadata());
            return descriptor;
        } catch (Exception failure) {
            throw new ComponentException("COMPONENT_EXPORT_INTEGRITY", id, descriptor.versionDir().getPath(),
                    "组件安装收据或 SHA 校验失败，停止随包；请重新安装组件：" + failure.getMessage(), failure);
        }
    }

    private static void requireCoveredPayload(File root, File file, ComponentMetadata metadata) {
        if (file.isDirectory()) {
            File[] children = file.listFiles();
            if (children == null) throw new IllegalStateException("无法读取组件载荷目录：" + file);
            for (File child : children) requireCoveredPayload(root, child, metadata);
            return;
        }
        String path = root.toURI().relativize(file.toURI()).getPath();
        if (path.equals("component.json") || path.equals(".installed-files.json")
                || path.equals(ComponentInstaller.ARCHIVE_SHA_MARKER) || path.equals(ComponentStore.READY_MARKER)) return;
        if (!metadata.files().containsKey(path)) {
            throw new IllegalStateException("组件 files SHA 清单遗漏载荷，无法完整随包：" + path);
        }
    }
}
