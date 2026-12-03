package com.jdkshen.aijspro.mcp

/** Names are cheap; only the selected/current DEX owns decompressed bytes and parser state. */
internal class ToolkitDexSource(private val names: List<String>, private val read: (String) -> ByteArray) {
    fun open(
        requestedDex: String? = null,
        canContinue: () -> Boolean = { ToolkitIo.ensureActive(); true },
    ): Sequence<Pair<String, ToolkitDex>> = sequence {
        for (name in names) {
            if (requestedDex != null && name != requestedDex) continue
            if (!canContinue()) break
            val bytes = read(name)
            // Third-party decompression/parsing is synchronous. Check both sides rather
            // than claiming a hard deadline can interrupt an individual parser call.
            if (!canContinue()) break
            val dex = ToolkitDex(bytes)
            if (!canContinue()) break
            yield(name to dex)
        }
    }
}
