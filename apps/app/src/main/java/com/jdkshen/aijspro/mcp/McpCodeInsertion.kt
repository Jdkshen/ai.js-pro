package com.jdkshen.aijspro.mcp

/** Positions are in the original decoded text, without a BOM. Never split a CRLF. */
internal object McpCodeInsertion {
    val lineModes = setOf("insert_before_line", "insert_after_line")
    val modes = lineModes + setOf("prepend", "append")
    data class Request(val mode: String, val startLine: Int?, val writeText: String)
    data class Insertion(val offset: Int, val text: String)

    fun resolve(text: String, mode: String, startLine: Int?, writeText: String): Insertion =
        resolveAll(text, listOf(Request(mode, startLine, writeText))).single()

    /** Scan once, even for a batch of edits supplied in reverse line order. */
    fun resolveAll(text: String, requests: List<Request>): List<Insertion> {
        val result = arrayOfNulls<Insertion>(requests.size)
        val lines = mutableListOf<Int>()
        requests.forEachIndexed { index, request ->
            val (mode, line, write) = request
            require(mode in modes) { "不支持的插入模式 $mode" }
            require(write.isNotEmpty()) { "$mode 需要非空 writeText" }
            if (mode in lineModes) {
                require(line != null && line > 0) { "$mode 需要从 1 开始的整数 startLine" }
                lines.add(index)
            } else {
                require(line == null) { "$mode 不接受 startLine" }
                result[index] = Insertion(if (mode == "prepend") 0 else text.length, write)
            }
        }
        lines.sortBy { requests[it].startLine }
        var at = 0
        var line = 1
        var start = 0
        var previousBreak = "\n"
        while (at < lines.size) {
            val request = requests[lines[at]]
            if (text.isEmpty() && line == 1 && request.startLine == 1 && request.mode == "insert_before_line") {
                result[lines[at++]] = Insertion(0, request.writeText)
                continue
            }
            require(start < text.length) { "INVALID_LINE_RANGE 第 ${request.startLine} 行超出文件" }
            var end = start
            while (end < text.length && text[end] != '\n' && text[end] != '\r') end++
            val next = when {
                end == text.length -> end
                text[end] == '\r' && text.getOrNull(end + 1) == '\n' -> end + 2
                else -> end + 1
            }
            if (next != end) previousBreak = if (next - end == 2) "\r\n" else if (text[end] == '\n') "\n" else "\r"
            while (at < lines.size && requests[lines[at]].startLine == line) {
                val index = lines[at++]
                val current = requests[index]
                val block = ToolkitTextEdits.normalize(current.writeText).removeSuffix("\n").replace("\n", previousBreak)
                result[index] = when {
                    current.mode == "insert_before_line" -> Insertion(start, block + previousBreak)
                    next == end -> Insertion(end, previousBreak + block)
                    else -> Insertion(next, block + previousBreak)
                }
            }
            start = next
            line++
        }
        return result.map { checkNotNull(it) }
    }
}
