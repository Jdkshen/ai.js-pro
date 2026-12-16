package com.jdkshen.aijspro.mcp

/** Wall-clock stages survive service/process restarts. Only an installer callback proves success. */
internal object ApkInstallPolicy {
    const val QUEUED = "waiting_foreground"
    const val PERMISSION = "waiting_permission"
    const val STAGING = "staging"
    const val CONFIRM = "waiting_confirmation"
    const val INSTALLING = "installing"
    const val UNCERTAIN = "unverified"
    const val EXPIRED = "expired"
    const val CANCELLED = "cancelled"
    const val INSTALLED = "installed"
    const val FAILED = "failed"

    fun timeoutMs(stage: String): Long = when (stage) {
        QUEUED -> 120_000L
        PERMISSION, CONFIRM -> 300_000L
        STAGING, INSTALLING -> 600_000L
        else -> 0L
    }

    fun pending(stage: String) = timeoutMs(stage) > 0L

    fun reconcile(stage: String, elapsedMs: Long, sessionExists: Boolean?, stagingLive: Boolean): String {
        if (!pending(stage)) return stage
        if (stage == STAGING && !stagingLive) return EXPIRED
        // A session may disappear just before the terminal broadcast arrives.
        if (sessionExists == false && stage in setOf(QUEUED, CONFIRM, INSTALLING)) return UNCERTAIN
        if (elapsedMs in 0 until timeoutMs(stage)) return stage
        return if (stage == INSTALLING) UNCERTAIN else EXPIRED
    }

    fun acceptCallback(stage: String, session: Int, received: Int, success: Boolean): Boolean {
        if (session < 0 || received != session || stage == INSTALLED) return false
        // A terminal success may race cancellation, expiry or a query observing session removal.
        return pending(stage) || stage == UNCERTAIN || success
    }

    fun failure(message: String, blocked: Boolean): Pair<String, String> = when {
        "VERSION_DOWNGRADE" in message -> "version_downgrade" to "提高目标 APK 的 versionCode，重新构建后再试。"
        "UPDATE_INCOMPATIBLE" in message || "SIGNATURE" in message.uppercase() ->
            "signature_conflict" to "请用已安装版本的签名证书重新签名，再核对包名。"
        blocked || "USER_RESTRICTED" in message ->
            "install_blocked" to "请检查系统安装来源授权和设备管理策略。"
        else -> "install_failed" to "检查系统安装错误、包名、签名和可用空间后重试。"
    }
}
