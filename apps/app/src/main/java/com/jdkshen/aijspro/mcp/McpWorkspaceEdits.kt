package com.jdkshen.aijspro.mcp

import com.google.gson.JsonObject
import com.google.re2j.Pattern

/** A patch is relative to the original content. Never normalize untouched bytes. */
internal object McpWorkspaceEdits {
    fun patch(bytes: ByteArray, change: JsonObject): ByteArray {
        val input = bytes.decodeToString(throwOnInvalidSequence = true)
        val bom = input.startsWith('\uFEFF')
        val text = input.removePrefix("\uFEFF")
        val kind = change.tString("mode","replace_match")
        val write = change.tString("writeText")
        if (kind in McpCodeInsertion.modes) {
            require(!change.has("endLine") && change.tString("matchText","").isEmpty()) {
                "$kind 不接受 endLine 或非空 matchText"
            }
            val line = if (change.has("startLine")) change.tInt("startLine", 1, 1) else null
            val insert = McpCodeInsertion.resolve(text, kind, line, write)
            val offset = insert.offset + if (bom) 1 else 0
            return input.replaceRange(offset, offset, insert.text).encodeToByteArray(throwOnInvalidSequence = true)
        }
        val newline = Regex("\r\n|\r|\n").find(text)?.value ?: "\n"
        val replacement = ToolkitTextEdits.normalize(write).replace("\n",newline)
        val output = when (kind) {
            "replace_lines" -> {
                require(change.has("startLine")) { "缺少 startLine" }
                val from = change.tInt("startLine",1,1)
                val to = change.tInt("endLine",from,1)
                require(from >= 1 && to >= from) { "INVALID_LINE_RANGE 需要从 1 开始的闭区间" }
                var line = 1; var start = 0; var end = -1
                for (sep in Regex("\r\n|\r|\n").findAll(text)) {
                    if (line == to) { end = sep.range.first; break }
                    if (++line == from) start = sep.range.last+1
                }
                if (end < 0 && line == to && (text.isEmpty() || text.last() !in "\r\n")) end = text.length
                require(end >= start) { "INVALID_LINE_RANGE 第 $from–$to 行超出文件" }
                text.replaceRange(start,end,replacement)
            }
            "replace_regex" -> {
                val pattern = change.tString("matchText")
                require(pattern.length in 1..512) { "正则长度应为 1–512" }
                val match = Pattern.compile(pattern).matcher(text)
                require(match.find()) { "TEXT_MATCH_NOT_FOUND 正则未匹配" }
                val start = match.start(); val end = match.end()
                require(start < end && !match.find()) { "TEXT_MATCH_AMBIGUOUS 正则应唯一匹配非空内容" }
                text.replaceRange(start,end,replacement)
            }
            "replace_match","insert_before_match","insert_after_match" -> {
                val matchText = change.tString("matchText")
                require(matchText.isNotEmpty()) { "匹配文本不能为空" }
                val at = text.indexOf(matchText)
                if (at >= 0 && text.indexOf(matchText,at+1) < 0 && '\r' !in text) {
                    val start = if (kind == "insert_after_match") at + matchText.length else at
                    text.replaceRange(start,if (kind == "replace_match") at + matchText.length else start,replacement)
                } else ToolkitTextEdits.apply(text,com.google.gson.JsonArray().apply {
                    add(ToolkitIo.json("mode" to kind,"matchText" to matchText,"writeText" to write))
                },true)
            }
            else -> throw IllegalArgumentException("不支持的局部编辑模式 $kind")
        }
        return (if (bom) "\uFEFF$output" else output).encodeToByteArray(throwOnInvalidSequence = true)
    }
}
