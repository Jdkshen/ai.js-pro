package com.jdkshen.aijspro.mcp

import com.google.gson.JsonObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class ToolkitDexStreamingTest {
    @get:Rule val temp = TemporaryFolder()
    private fun args(vararg values: Pair<String, Any?>) = ToolkitIo.json(*values)
    private fun bytes(name: String, vararg types: String): ByteArray = ToolkitDexFixtures.assemble(temp.root, name,
        *types.map { type -> """
            .class public $type
            .super Ljava/lang/Object;
            .field public static final text:Ljava/lang/String; = "field-$type"
            .method public static value()Ljava/lang/String;
                .registers 1
                const-string v0, "method-$type"
                return-object v0
            .end method
        """.trimIndent() }.toTypedArray())

    @Test fun selectedDexIsFilteredBeforeReadAndConstructionIsLazy() {
        val good = bytes("selected", "Lfixture/A;", "Lfixture/B;")
        val loaded = ArrayList<String>()
        val source = ToolkitDexSource(listOf("classes.dex", "classes2.dex")) { name ->
            loaded.add(name)
            if (name == "classes.dex") good else error("Unselected DEX must not be read")
        }
        val api = ToolkitDexInterface.streaming(listOf("classes.dex", "classes2.dex")) { source.open(it) }
        assertTrue(loaded.isEmpty())
        val page = api.listClasses(args("dexEntry" to "classes.dex", "limit" to 1))
        assertEquals(listOf("classes.dex"), loaded)
        assertEquals(2, page.get("total").asInt)
        assertEquals(1, page.get("returned").asInt)
        assertTrue(page.get("hasMore").asBoolean)
        assertEquals(2, page.getAsJsonArray("dexEntries").size())
    }

    @Test fun tinySixDexPagesKeepExactTotalsAndOriginalOrder() {
        val names = listOf("classes.dex", "classes10.dex", "classes2.dex", "classes3.dex", "classes4.dex", "classes5.dex")
        val payloads = names.mapIndexed { i, name -> name to bytes("pages$i", "Lfixture/C${i}B;", "Lfixture/C${i}A;") }.toMap()
        val source = ToolkitDexSource(names) { payloads.getValue(it) }
        val api = ToolkitDexInterface.streaming(names) { source.open(it) }
        val actual = ArrayList<String>()
        var cursor: String? = null
        do {
            val request = args("prefix" to "Lfixture/", "limit" to 3)
            cursor?.let { request.addProperty("cursor", it) }
            val page = api.listClasses(request)
            assertEquals(12, page.get("total").asInt)
            actual.addAll(page.getAsJsonArray("items").map { it.asJsonObject.tString("type") })
            cursor = page.get("nextCursor").takeUnless { it.isJsonNull }?.asString
        } while (cursor != null)
        assertEquals(names.indices.flatMap { listOf("Lfixture/C${it}A;", "Lfixture/C${it}B;") }, actual)
        val methods = api.listMethods(args("limit" to 1))
        assertEquals(12, methods.get("total").asInt)
        assertEquals(1, methods.get("returned").asInt)
        val second = api.listMethods(args("limit" to 1, "cursor" to methods.tString("nextCursor")))
        assertNotEquals(methods.getAsJsonArray("items")[0], second.getAsJsonArray("items")[0])
    }

    @Test fun limitOnlyMaterializesCurrentPageMetadata() {
        val payload = bytes("offpage", "Lfixture/A;", "Lfixture/B;")
        val buffer = ByteBuffer.wrap(payload).order(ByteOrder.LITTLE_ENDIAN)
        val classDefs = buffer.getInt(0x64)
        // Off-page B has a deliberately invalid superclass. Types/count remain valid.
        buffer.putInt(classDefs + 32 + 8, Int.MAX_VALUE)
        val api = ToolkitDexInterface(listOf("classes.dex" to ToolkitDex(payload)))
        val page = api.listClasses(args("limit" to 1))
        assertEquals(2, page.get("total").asInt)
        assertEquals("Lfixture/A;", page.getAsJsonArray("items")[0].asJsonObject.tString("type"))
    }

    @Test fun archiveSelectionDoesNotParseMalformedUnselectedDex() {
        val good = bytes("archive", "Lfixture/Good;")
        val apk = File(temp.root, "tiny.apk")
        ZipOutputStream(apk.outputStream()).use { zip ->
            for ((name, payload) in listOf("classes.dex" to good, "classes2.dex" to byteArrayOf(0))) {
                zip.putNextEntry(ZipEntry(name)); zip.write(payload); zip.closeEntry()
            }
        }
        val page = ToolkitDexInterface.fromFile(apk).listClasses(args("dexEntry" to "classes.dex", "limit" to 1))
        assertEquals(1, page.get("total").asInt)
    }

    @Test fun prefixSkipsUnrelatedMemberDecodingBeforeStringMaterialization() {
        val payload = bytes("prefix", "Lbad/Body;", "Lkeep/Body;")
        val buffer = ByteBuffer.wrap(payload).order(ByteOrder.LITTLE_ENDIAN)
        val classDefs = buffer.getInt(0x64)
        var cursor = buffer.getInt(classDefs + 24)
        fun uleb(): Int {
            var result = 0
            var shift = 0
            do {
                val value = payload[cursor++].toInt() and 0xff
                result = result or ((value and 0x7f) shl shift)
                shift += 7
            } while (value and 0x80 != 0)
            return result
        }
        val staticFields = uleb(); val instanceFields = uleb()
        val directMethods = uleb(); uleb() // virtual_methods_size
        repeat(staticFields + instanceFields) { uleb(); uleb() }
        assertTrue(directMethods > 0)
        uleb(); uleb() // method_idx_diff, access_flags
        val codeOffset = uleb()
        assertTrue(codeOffset > 0)
        assertEquals(0x1a, buffer.getShort(codeOffset + 16).toInt() and 0xff) // const-string
        // Keep class headers/member tables valid; only Lbad's method string reference is invalid.
        buffer.putShort(codeOffset + 18, Short.MAX_VALUE)
        assertThrows(RuntimeException::class.java) {
            ToolkitDex(payload).visitStrings { true }
        }
        val values = ArrayList<String>()
        val complete = ToolkitDex(payload).visitStrings("Lkeep/") { values.add(it.tString("value")); true }
        assertTrue(complete)
        assertEquals(listOf("field-Lkeep/Body;", "method-Lkeep/Body;"), values)
    }

    @Test fun stringVisitorHonorsCallerStopWithoutCollectingTheRest() {
        val dex = ToolkitDex(bytes("visitor", "Lfixture/A;"))
        val values = ArrayList<String>()
        assertFalse(dex.visitStrings { values.add(it.tString("value")); false })
        assertEquals(listOf("field-Lfixture/A;"), values)
        assertEquals(1, dex.strings(1).size)
        assertFalse(dex.visitStrings(canContinue = { false }) { error("must not emit") })
    }

    @Test fun loaderChecksBudgetBeforeReadAndAfterReadBeforeThirdPartyParse() {
        var active = false
        val loaded = ArrayList<String>()
        val source = ToolkitDexSource(listOf("classes.dex", "classes2.dex")) {
            loaded.add(it); active = false; byteArrayOf(0) // Invalid bytes prove parsing is skipped.
        }
        assertTrue(source.open(canContinue = { active }).toList().isEmpty())
        assertTrue(loaded.isEmpty())
        active = true
        assertTrue(source.open(canContinue = { active }).toList().isEmpty())
        assertEquals(listOf("classes.dex"), loaded)
    }

    @Test fun searchCancellationDuringReadProducesPartialNotACompleteZero() {
        val source = ToolkitDexSource(listOf("classes.dex", "classes2.dex")) {
            Thread.currentThread().interrupt(); byteArrayOf(0)
        }
        try {
            val search = ToolkitApkSearch(emptyList(), { error("no ZIP reads") }, { null },
                { error("budgeted factory must be used") }, budgetedDexes = { source.open(canContinue = it) })
            val result = search.search(args("target" to "dex_strings", "query" to "needle"))
            assertTrue(result.partial)
            assertTrue(result.hits.isEmpty())
            assertTrue(result.metadata.getAsJsonArray("partialTargets").any { it.asString == "dex_strings" })
            assertTrue(result.metadata.tBool("cancelled"))
            assertEquals("CANCELLED", result.metadata.tString("stopReason"))
        } finally { Thread.interrupted() }
    }

    @Test fun overviewAggregatesCancellationAndSkipsRemainingTargets() {
        var loads = 0
        val source = ToolkitDexSource(listOf("classes.dex", "classes2.dex")) {
            loads++; Thread.currentThread().interrupt(); byteArrayOf(0)
        }
        try {
            val result = ToolkitApkSearch(emptyList(), { error("no ZIP reads") }, { null },
                { error("budgeted factory must be used") }, { source.open(canContinue = it) })
                .search(args("target" to "overview", "query" to "needle"))
            assertTrue(result.partial)
            assertTrue(result.metadata.tBool("cancelled"))
            assertEquals("CANCELLED", result.metadata.tString("stopReason"))
            assertEquals(1, loads)
            assertTrue(result.metadata.getAsJsonArray("partialTargets").any { it.asString == "dex_names" })
            assertTrue(result.metadata.getAsJsonArray("skippedTargets").any { it.asString == "dex_strings" })
        } finally { Thread.interrupted() }
    }

    @Test fun alreadyInterruptedOverviewReturnsExplicitCancellationWithoutLoading() {
        try {
            Thread.currentThread().interrupt()
            val result = ToolkitApkSearch(emptyList(), { error("no ZIP reads") }, { error("no resources") },
                { error("no DEX reads") }).search(args("query" to "needle"))
            assertTrue(result.partial)
            assertTrue(result.metadata.tBool("cancelled"))
            assertTrue(result.metadata.getAsJsonArray("searchedTargets").size() == 0)
        } finally { Thread.interrupted() }
    }

    @Test fun cancellationDiagnosticsDoNotClaimBudgetExhaustionOrSuggestAutomaticRetry() {
        val cancelled = ToolkitApkSearchDiagnostics.classify(true, 9_000, 0,
            args("cancelled" to true, "partialTargets" to listOf("dex_strings")), args("target" to "dex_strings"))
        assertEquals("CANCELLED", cancelled.fields.tString("stopReason"))
        assertFalse(cancelled.fields.tBool("complete"))
        assertFalse(cancelled.fields.tBool("budgetExhausted"))
        assertFalse(cancelled.fields.tBool("emptyResult"))
        assertEquals("UNKNOWN_CANCELLED", cancelled.fields.tString("zeroResultMeaning"))
        assertEquals(0, cancelled.nextActions.size())
        val budget = ToolkitApkSearchDiagnostics.classify(true, 9_000, 0,
            args("partialTargets" to listOf("dex_strings")), args("target" to "dex_strings"))
        assertEquals("TIME_BUDGET", budget.fields.tString("stopReason"))
        assertTrue(budget.fields.tBool("budgetExhausted"))
        assertFalse(budget.fields.tBool("cancelled"))
    }

    @Test fun jobCancellationRetainsPartialSearchHitsAndFinishesCancelled() {
        val payload = bytes("jobcancel", "Lfixture/A;")
        val waiting = CountDownLatch(1)
        val source = ToolkitDexSource(listOf("classes.dex", "classes2.dex")) { name ->
            if (name == "classes.dex") payload else {
                waiting.countDown()
                try { CountDownLatch(1).await() } catch (_: InterruptedException) { Thread.currentThread().interrupt() }
                byteArrayOf(0)
            }
        }
        val jobs = ToolkitJobs(temp.newFolder("search-jobs")) { _, _ ->
            val result = ToolkitApkSearch(emptyList(), { error("no ZIP reads") }, { null },
                { error("budgeted factory must be used") }, { source.open(canContinue = it) })
                .search(args("target" to "dex_strings", "query" to "field-"))
            ToolkitIo.ok(result.metadata.apply {
                addProperty("truncated", result.partial)
                add("items", ToolkitIo.json("hits" to result.hits).get("hits"))
            })
        }
        val started = jobs.start(args("operation" to "apk_search", "arguments" to args(), "timeoutSeconds" to 10))
        val jobArgs = args("jobId" to started.tString("jobId"))
        assertTrue(waiting.await(3, TimeUnit.SECONDS))
        assertTrue(jobs.cancel(jobArgs).tBool("cancellationRequested"))
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(3)
        while (jobs.status(jobArgs).get("finishedAt").isJsonNull) {
            check(System.nanoTime() < deadline) { "Cancelled job did not finish" }
            Thread.sleep(5)
        }
        assertEquals("CANCELLED", jobs.status(jobArgs).tString("state"))
        val response = com.google.gson.JsonParser().parse(jobs.result(jobArgs).tString("content")).asJsonObject
        val data = response.getAsJsonObject("data")
        assertTrue(data.tBool("cancelled"))
        assertEquals(1, data.getAsJsonArray("items").size())
    }
}
