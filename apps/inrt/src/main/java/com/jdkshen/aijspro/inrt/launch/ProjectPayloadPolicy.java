package com.jdkshen.aijspro.inrt.launch;

import com.stardust.autojs.project.ScriptProtection;

/** Only explicitly unprotected, asset-backed builds can run without key metadata. */
final class ProjectPayloadPolicy {
    private ProjectPayloadPolicy() {}

    static boolean requiresKey(int level, boolean encryptedHeader, boolean hasModulePack,
                               String salt, String fingerprint) {
        if (level == ScriptProtection.LEVEL_NONE) {
            if (encryptedHeader || hasModulePack || !empty(salt) || !empty(fingerprint)) {
                throw new IllegalStateException("脚本保护配置与入口或模块容器不一致，请重新打包");
            }
            return false;
        }
        if (!encryptedHeader || empty(salt) || empty(fingerprint)) {
            throw new IllegalStateException("加密脚本缺失载荷头、随机盐或签名指纹，请重新打包");
        }
        return true;
    }

    private static boolean empty(String value) {
        return value == null || value.isEmpty();
    }
}
