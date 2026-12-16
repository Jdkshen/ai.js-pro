package com.jdkshen.aijspro.mcp

import com.google.gson.JsonArray
import com.google.gson.JsonObject
import java.io.File

/** Diff one file at a time. The cursor is a revision-bound (file, record, UTF16 offset). */
internal object McpWorkspaceDiff {
    private const val CONTEXT = 3
    private const val CELLS = 750_000
    private const val MAX_LINES = 50000
    private const val PART = 1024

    private class Lines(val text: String) {
        val starts = mutableListOf(0)
        val oversized: Boolean
        init {
            var p = 0
            while (p < text.length && starts.size <= MAX_LINES) {
                when (text[p++]) {
                    '\r' -> { if (text.getOrNull(p) == '\n') p++; starts.add(p) }
                    '\n' -> starts.add(p)
                }
            }
            oversized = p < text.length
            if (starts.last() < text.length) starts.add(text.length)
        }
        val size get() = starts.size - 1
        operator fun get(i: Int) = text.substring(starts[i], starts[i+1])
        fun equalsAt(i: Int, b: Lines, j: Int): Boolean {
            val n = starts[i+1] - starts[i]
            return n == b.starts[j+1]-b.starts[j] && text.regionMatches(starts[i], b.text, b.starts[j], n)
        }
    }
    private data class Row(val kind: String, val a: Int, val b: Int, val title: String? = null)
    private class Comparison(val a: Lines, val b: Lines) {
        val rows = ArrayList<Row>()
        var precise = true
        var adds = 0
        var removes = 0
        init {
            val ops = ArrayList<Row>()
            var i = 0; var j = 0
            fun eq() { ops.add(Row("context",i++,j++)) }
            fun del() { ops.add(Row("remove",i++,j)); removes++ }
            fun add() { ops.add(Row("add",i,j++)); adds++ }
            var e = a.size; var f = b.size
            while (i < e && j < f && a.equalsAt(i,b,j)) eq()
            while (e > i && f > j && a.equalsAt(e-1,b,f-1)) { e--; f-- }
            val n = e-i; val m = f-j
            precise = !a.oversized && !b.oversized && n.toLong()*m <= CELLS
            if (precise && n > 0 && m > 0) {
                val lcs = IntArray((n+1)*(m+1))
                val stride = m+1
                val start = i
                val left = (start until e).map { a[it] }
                val right = (start until f).map { b[it] }
                for (x in n-1 downTo 0) for (y in m-1 downTo 0) {
                    val k = x*stride+y
                    lcs[k] = if (left[x] == right[y]) 1+lcs[k+stride+1] else maxOf(lcs[k+stride], lcs[k+1])
                }
                while (i < e && j < f) {
                    val k = (i-start)*stride+j-start
                    if (left[i-start] == right[j-start]) eq()
                    else if (lcs[k+stride] >= lcs[k+1]) del() else add()
                }
            }
            while (i < e) del()
            while (j < f) add()
            while (i < a.size) eq()
            var lo = -1; var hi = -1
            fun emit() {
                if (lo < 0) return
                val first = ops[lo]
                val span = ops.subList(lo,hi)
                val old = span.count { it.kind != "add" }; val new = span.count { it.kind != "remove" }
                val startOld = first.a + if (old == 0) 0 else 1
                val startNew = first.b + if (new == 0) 0 else 1
                rows.add(Row("hunk",first.a,first.b,"@@ -$startOld,$old +$startNew,$new @@"))
                rows.addAll(span)
            }
            ops.forEachIndexed { k, row ->
                if (row.kind != "context") {
                    val from = maxOf(0,k-CONTEXT)
                    if (from > hi) { emit(); lo = from }
                    hi = minOf(ops.size,k+1+CONTEXT)
                }
            }
            emit()
        }
    }
    fun page(ws: McpWorkspaceStore.Workspace, base: File, work: File, originals: Set<String>,
             cursor: String?, structured: Boolean): JsonObject {
        val paths = ws.changedPaths
        val result = ToolkitIo.json("workspaceId" to ws.id, "stagedRevision" to ws.stagedRevision,
            "changedFiles" to paths.size)
        val data = JsonArray()
        val text = StringBuilder()
        var fi = 0; var ri = 0; var offset = 0
        if (!cursor.isNullOrEmpty()) {
            val parts = cursor.split(':')
            require(parts.size == 4 && parts[0] == ws.stagedRevision) { "STAGED_REVISION_CONFLICT 请从头读取差异" }
            fi = parts[1].toInt(); ri = parts[2].toInt(); offset = parts[3].toInt()
            require(fi in paths.indices && ri >= 0 && offset >= 0) { "无效差异游标" }
        }
        var budget = if (structured) 14000 else 32000
        var accurate = true
        fileLoop@ while (fi < paths.size && budget > 0) {
            val path = paths[fi]
            val before = File(base,path).takeIf { path in originals }
            val after = File(work,path).takeIf { it.isFile }
            fun lines(file: File?) = Lines(file?.readBytes()?.decodeToString(throwOnInvalidSequence = true).orEmpty())
            val cmp = Comparison(lines(before),lines(after))
            val kind = if (before == null) "added" else if (after == null) "deleted" else "modified"
            accurate = accurate && cmp.precise
            val rows = JsonArray()
            if (structured) data.add(ToolkitIo.json("path" to path,"kind" to kind,"additions" to cmp.adds,
                "deletions" to cmp.removes,"precise" to cmp.precise).apply { add("lines",rows) })
            else text.append("--- ").append(if (before == null) "/dev/null" else "a/$path")
                .append("\n+++ ").append(if (after == null) "/dev/null" else "b/$path").append('\n')
            budget -= path.length*2+180
            require(ri in cmp.rows.indices || (ri == 0 && cmp.rows.isEmpty() && offset == 0)) { "无效差异游标" }
            while (ri < cmp.rows.size) {
                val op = cmp.rows[ri]
                val raw = op.title ?: if (op.kind == "add") cmp.b[op.b] else cmp.a[op.a]
                val line = raw.removeSuffix("\n").removeSuffix("\r")
                require(offset == 0 || offset in 1 until line.length) { "无效差异游标" }
                do {
                    var end = minOf(line.length,offset+PART)
                    if (end < line.length && line[end].isLowSurrogate()) end--
                    val part = line.substring(offset,end)
                    val continued = end < line.length
                    if (structured) {
                        rows.add(JsonObject().apply {
                            addProperty("kind",op.kind); addProperty("text",part)
                            if (op.kind in setOf("context","remove")) addProperty("oldLine",op.a+1)
                            if (op.kind in setOf("context","add")) addProperty("newLine",op.b+1)
                            if (continued) addProperty("continued",true)
                            if (offset > 0) addProperty("partOffset",offset)
                            if (!continued && op.title == null) addProperty("eol",raw.substring(line.length))
                        })
                    } else {
                        if (offset == 0) text.append(when(op.kind) { "add" -> "+"; "remove" -> "-"; "context" -> " "; else -> "" })
                        text.append(part)
                        if (!continued) {
                            text.append('\n')
                            if (op.title == null && raw == line) text.append("\\ No newline at end of file\n")
                        }
                    }
                    budget -= part.length + if (structured) 110 else 4
                    offset = if (continued) end else 0
                    if (!continued) ri++
                    if (budget <= 0 && ri < cmp.rows.size) break@fileLoop
                } while (offset > 0)
            }
            ri = 0; fi++
        }
        val more = fi < paths.size
        result.addProperty("precise",accurate)
        result.addProperty("truncated",more)
        if (more) result.addProperty("nextCursor","${ws.stagedRevision}:$fi:$ri:$offset")
        if (structured) result.add("files",data)
        else {
            if (!accurate) text.append("\n[差异过大，按范围展示，统计为估算]")
            if (more) text.append("\n[Diff 已截断，续读 cursor=").append(result["nextCursor"].asString).append(']')
            result.addProperty("diff",text.toString().ifEmpty { "无修改" })
        }
        return result
    }
}
