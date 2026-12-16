package com.jdkshen.aijspro.vm

/** One immutable request per boot. The guest compositor may negotiate another size. */
internal class GuestHardware private constructor(
    val memoryMiB: Int,
    val mode: String,
    val resolution: String,
) {
    val width = resolution.substringBefore('x').toInt()
    val height = resolution.substringAfter('x').toInt()

    fun density(phoneDpi: Int): Int = (
        if (mode == PHONE && phoneDpi > 0) phoneDpi else (minOf(width, height) * 160 + 180) / 360
    ).coerceIn(160, 640)

    companion object {
        const val DEFAULT_MEMORY = 4096
        const val DEFAULT_DISPLAY = "720x1280"
        const val PHONE = "phone"
        val initialLocales = listOf("phone", "zh-CN", "image")
        val graphicsOptions = listOf("auto", "software", "gfxstream")
        val memoryOptions = listOf(2048, 3072, DEFAULT_MEMORY)
        val resolutions = listOf(DEFAULT_DISPLAY, "800x600", "1024x768", "1280x720", PHONE)

        // Match the screenshot reader's allocation limits before starting a guest.
        fun frameFits(width: Int, height: Int) =
            width in 240..4096 && height in 240..4096 && width * height <= 9_000_000

        fun phoneSize(width: Int, height: Int): String? =
            if (frameFits(width, height)) "${width}x$height" else null

        fun resolve(memory: Int?, display: String?, running: GuestHardware? = null,
                    phone: () -> Pair<Int, Int>? = { null }): GuestHardware {
            val ram = memory ?: running?.memoryMiB ?: DEFAULT_MEMORY
            val mode = display ?: running?.mode ?: DEFAULT_DISPLAY
            require(ram in memoryOptions) { "memoryMiB 仅支持 2048、3072 或 4096" }
            require(mode in resolutions) { "resolution 需要 ${resolutions.joinToString()}" }
            if (running != null) {
                // Repeated starts must not resize a live instance after phone rotation.
                check(ram == running.memoryMiB && mode == running.mode) { "请先停止虚拟机，再修改内存或显示模式" }
                return running
            }
            val size = if (mode == PHONE) {
                val (width, height) = checkNotNull(phone()) { "无法获取手机分辨率，请选择固定显示模式" }
                checkNotNull(phoneSize(width, height)) { "手机分辨率 ${width}×$height 超出虚拟机画面限制，请选择固定显示模式" }
            } else mode
            return GuestHardware(ram, mode, size)
        }
    }
}
