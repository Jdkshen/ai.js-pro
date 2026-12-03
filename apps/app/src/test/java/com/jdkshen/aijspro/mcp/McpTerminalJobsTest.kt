package com.jdkshen.aijspro.mcp

import com.google.gson.JsonObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayOutputStream
import java.io.ByteArrayInputStream
import java.io.InputStream
import java.io.OutputStream
import java.io.PipedInputStream
import java.io.PipedOutputStream
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

class McpTerminalJobsTest {
    @get:Rule val temp = TemporaryFolder()

    private class Child : Process() {
        val stdout = PipedInputStream(65536)
        val producer = PipedOutputStream(stdout)
        val stdin = ByteArrayOutputStream()
        val ended = CountDownLatch(1)
        var code = 0
        fun print(text: String) { producer.write(text.toByteArray(Charsets.UTF_8)); producer.flush() }
        fun finish(exit: Int = 0) { code = exit; producer.close(); ended.countDown() }
        override fun getInputStream(): InputStream = stdout
        override fun getErrorStream(): InputStream = ByteArrayInputStream(byteArrayOf())
        override fun getOutputStream(): OutputStream = stdin
        override fun waitFor(): Int { ended.await(); return code }
        override fun exitValue(): Int { if (ended.count != 0L) throw IllegalThreadStateException(); return code }
        override fun destroy() { if (ended.count != 0L) finish(137) }
    }

    private fun id(json: JsonObject) = json.get("jobId").asString
    private fun done(jobs: McpTerminalJobs, id: String): JsonObject {
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(4)
        while (true) {
            val state = jobs.read(id, waitMillis = 100)
            if (!state.get("processActive").asBoolean) return state
            assertTrue("job did not finish: $state", System.nanoTime() < deadline)
            Thread.sleep(5)
        }
    }
    private fun running(jobs: McpTerminalJobs, id: String) {
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(2)
        while (jobs.read(id).get("status").asString == "STARTING") {
            assertTrue(System.nanoTime() < deadline); Thread.sleep(5)
        }
    }

    @Test fun streamsUnicodeWithoutNewlinesBeforeExitAndPaginates() {
        val child = Child()
        McpTerminalJobs(temp.root, { _, _, _ -> McpTerminalJobs.RunningCommand(child, child::destroy) }).use { jobs ->
            val id = id(jobs.execute("compile")); running(jobs, id)
            child.print("编译中…"); Thread.sleep(30)
            val first = jobs.read(id, maxChars = 2, waitMillis = 500)
            assertEquals("编译", first.get("output").asString)
            assertTrue(first.get("running").asBoolean)
            val second = jobs.read(id, first.get("nextOffset").asLong)
            assertEquals("中…", second.get("output").asString)
            child.finish(7)
            val final = done(jobs, id)
            assertEquals("FAILED", final.get("status").asString)
            assertEquals(7, final.get("exitCode").asInt)
        }
    }

    @Test fun outputIsBoundedAndOldOffsetsReportLoss() {
        val child = Child()
        McpTerminalJobs(temp.root, { _, _, _ -> McpTerminalJobs.RunningCommand(child, child::destroy) }, outputCapacity = 32).use { jobs ->
            val id = id(jobs.execute("verbose")); running(jobs, id)
            child.print("A".repeat(1000) + "end"); child.finish()
            val state = done(jobs, id)
            assertEquals(32, state.get("output").asString.length)
            assertEquals(971, state.get("outputStart").asInt)
            assertEquals(1003, state.get("nextOffset").asInt)
            assertTrue(state.get("truncated").asBoolean)
            assertTrue(state.get("output").asString.endsWith("end"))
        }
    }

    @Test fun stdinIsQueuedWithoutAddingNewlineAndEofPreventsFurtherInput() {
        val child = Child()
        McpTerminalJobs(temp.root, { _, _, _ -> McpTerminalJobs.RunningCommand(child, child::destroy) }).use { jobs ->
            val id = id(jobs.execute("read")); running(jobs, id)
            assertTrue(jobs.write(id, "hello\n", true).get("accepted").asBoolean)
            val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(2)
            while (jobs.read(id).get("pendingInput").asInt > 0) {
                assertTrue(System.nanoTime() < deadline); Thread.sleep(5)
            }
            assertEquals("hello\n", child.stdin.toString("UTF-8"))
            try { jobs.write(id, "more", false); fail("closed stdin accepted data") } catch (_: IllegalStateException) {}
            jobs.stop(id); assertEquals("STOPPED", done(jobs, id).get("status").asString)
        }
    }

    @Test fun stopOnlyTerminatesTheChosenJob() {
        val children = mutableListOf<Child>()
        McpTerminalJobs(temp.root, { _, _, _ ->
            val child = Child(); synchronized(children) { children.add(child) }
            McpTerminalJobs.RunningCommand(child, child::destroy)
        }).use { jobs ->
            val first = id(jobs.execute("one")); running(jobs, first)
            val second = id(jobs.execute("two", backend = McpTerminalJobs.BACKEND_SHIZUKU)); running(jobs, second)
            assertEquals("app", jobs.read(first).get("backend").asString)
            assertEquals("shizuku", jobs.read(second).get("backend").asString)
            jobs.stop(first)
            assertEquals("STOPPED", done(jobs, first).get("status").asString)
            assertEquals("app", jobs.read(first).get("backend").asString)
            assertTrue(jobs.read(second).get("running").asBoolean)
            assertEquals("shizuku", jobs.read(second).get("backend").asString)
            jobs.stop(second); done(jobs, second)
        }
    }

    @Test fun defaultsToAppAndRoutesBackendOnlyThroughTheReservedLaunchEnv() {
        val seen = mutableListOf<Map<String, String>>()
        McpTerminalJobs(temp.root, { _, _, env ->
            synchronized(seen) { seen += env }
            val child = Child()
            McpTerminalJobs.RunningCommand(child, child::destroy)
        }).use { jobs ->
            val app = id(jobs.execute("app-command", environment = mapOf("MCP_TEST_ENV" to "yes"))); running(jobs, app)
            val shizuku = id(jobs.execute("shizuku-command", backend = McpTerminalJobs.BACKEND_SHIZUKU))
            running(jobs, shizuku)
            val adb = id(jobs.execute("adb-command", backend = McpTerminalJobs.BACKEND_ADB))
            running(jobs, adb)
            assertEquals("app", jobs.read(app).get("backend").asString)
            assertEquals("shizuku", jobs.read(shizuku).get("backend").asString)
            assertEquals("adb", jobs.read(adb).get("backend").asString)
            val byBackend = synchronized(seen) {
                seen.associateBy { it[McpTerminalJobs.INTERNAL_BACKEND_ENV] }
            }
            assertEquals(setOf("app", "shizuku", "adb"), byBackend.keys)
            assertEquals("yes", byBackend.getValue("app")["MCP_TEST_ENV"])
            assertTrue(byBackend.getValue("app").containsKey(McpTerminalJobs.INTERNAL_BACKEND_ENV))
            jobs.stop(app); jobs.stop(shizuku); jobs.stop(adb)
            assertEquals("STOPPED", done(jobs, app).get("status").asString)
            assertEquals("STOPPED", done(jobs, shizuku).get("status").asString)
            assertEquals("STOPPED", done(jobs, adb).get("status").asString)
        }
    }

    @Test fun internalAdbFailureIsNotRetriedUnderAnotherIdentity() {
        val attempts = mutableListOf<String>()
        McpTerminalJobs(temp.root, { _, _, env ->
            synchronized(attempts) { attempts += env.getValue(McpTerminalJobs.INTERNAL_BACKEND_ENV) }
            throw IllegalStateException("内部 ADB 尚未激活")
        }).use { jobs ->
            val job = id(jobs.execute("id", backend = McpTerminalJobs.BACKEND_ADB))
            val state = done(jobs, job)
            assertEquals("FAILED", state.get("status").asString)
            assertEquals("adb", state.get("effectiveBackend").asString)
            assertTrue(state.get("executionBackend").isJsonNull)
            assertFalse(state.get("backendVerified").asBoolean)
            assertTrue(state.get("error").asString.contains("尚未激活"))
            assertEquals(listOf("adb"), synchronized(attempts) { attempts.toList() })
        }
    }

    @Test fun actualLauncherBackendOutranksSpoofedStdoutRoutingAndSurvivesStop() {
        val child = Child()
        McpTerminalJobs(temp.root, { _, _, _ ->
            McpTerminalJobs.RunningCommand(child, child::destroy).withExecutionBackend("adb")
        }).use { jobs ->
            val job = id(jobs.execute("id", backend = "adb")); running(jobs, job)
            child.print("AIJS_BACKEND_ROUTING routed=true routedFrom=adb routedTo=shizuku\n")
            jobs.read(job, waitMillis = 100)
            jobs.stop(job)
            val state = done(jobs, job)
            assertEquals("adb", state.get("executionBackend").asString)
            assertEquals("adb", state.get("effectiveBackend").asString)
            assertTrue(state.get("backendVerified").asBoolean)
            assertFalse(state.get("routed").asBoolean)
            assertEquals("STOPPED", state.get("status").asString)
        }
    }

    @Test fun rejectsUnknownBackendAndUserSuppliedInternalBackendEnvBeforeLaunching() {
        val launches = AtomicInteger()
        McpTerminalJobs(temp.root, { _, _, _ -> launches.incrementAndGet(); error("unexpected") }).use { jobs ->
            listOf("", "APP", "root", "shizuku ").forEach { backend ->
                try {
                    jobs.execute("x", backend = backend)
                    fail("invalid backend accepted: $backend")
                } catch (_: IllegalArgumentException) {}
            }
            try {
                jobs.execute("x", environment = mapOf(
                    McpTerminalJobs.INTERNAL_BACKEND_ENV to McpTerminalJobs.BACKEND_SHIZUKU))
                fail("user env forged the internal backend marker")
            } catch (_: IllegalArgumentException) {}
            assertEquals(0, launches.get())
        }
    }

    @Test fun timeoutKillsTheCommandAndRemainsDistinctFromReadWait() {
        val child = Child()
        McpTerminalJobs(temp.root, { _, _, _ -> McpTerminalJobs.RunningCommand(child, child::destroy) }).use { jobs ->
            val id = id(jobs.execute("long-build", timeoutSeconds = 1))
            assertTrue(jobs.read(id, waitMillis = 50).get("running").asBoolean)
            assertEquals("TIMED_OUT", done(jobs, id).get("status").asString)
            assertEquals(0, child.ended.count.toInt())
        }
    }

    @Test fun closeDuringLaunchCannotLeakAProcessOrReopenJobs() {
        val admitted = CountDownLatch(1)
        val release = CountDownLatch(1)
        val child = Child()
        val jobs = McpTerminalJobs(temp.root, { _, _, _ ->
            admitted.countDown(); release.await()
            McpTerminalJobs.RunningCommand(child, child::destroy)
        })
        val id = id(jobs.execute("starting"))
        assertTrue(admitted.await(2, TimeUnit.SECONDS))
        jobs.close(); release.countDown()
        assertEquals("STOPPED", done(jobs, id).get("status").asString)
        assertEquals(0, child.ended.count.toInt())
        try { jobs.execute("late"); fail("closed manager accepted work") } catch (_: IllegalStateException) {}
    }

    @Test fun capacityIsNotReleasedUntilCancelledLaunchFinishes() {
        val release = CountDownLatch(1)
        val jobs = McpTerminalJobs(temp.root, { _, _, _ ->
            release.await(); val child = Child(); McpTerminalJobs.RunningCommand(child, child::destroy)
        }, maxRunning = 1)
        try {
            val id = id(jobs.execute("first")); jobs.stop(id)
            try { jobs.execute("second"); fail("starting cancellation bypassed limit") } catch (_: IllegalStateException) {}
            release.countDown(); done(jobs, id)
        } finally { release.countDown(); jobs.close() }
    }

    @Test fun launchFailureIsRecordedAndDoesNotExhaustCapacity() {
        McpTerminalJobs(temp.root, { _, _, _ -> error("exec denied") }, maxRunning = 1).use { jobs ->
            repeat(3) {
                val final = done(jobs, id(jobs.execute("compiler")))
                assertEquals("FAILED", final.get("status").asString)
                assertEquals("exec denied", final.get("error").asString)
            }
        }
    }

    @Test fun rejectsCwdEscapeAndInvalidInputBeforeLaunching() {
        val launches = AtomicInteger()
        McpTerminalJobs(temp.root, { _, _, _ -> launches.incrementAndGet(); error("unexpected") }).use { jobs ->
            val invalid = listOf<() -> Unit>(
                { jobs.execute("x", "../") }, { jobs.execute("x", "missing") },
                { jobs.execute("") }, { jobs.execute("x\u0000") },
                { jobs.execute("x", timeoutSeconds = 0) }, { jobs.execute("x", timeoutSeconds = 3601) },
                { jobs.execute("x", environment = mapOf("A=B" to "x")) },
                { jobs.execute("x", environment = mapOf("A" to "x\u0000")) }
            )
            invalid.forEach { attempt -> try { attempt(); fail("invalid argument accepted") } catch (_: IllegalArgumentException) {} }
            assertEquals(0, launches.get())
        }
    }
    @Test fun parserHandlesOrderedUnorderedFalseAndMissingRoutingFields() {
        val auto = McpTerminalJobs.parseRoutingAnnotation(
            "AIJS_BACKEND_ROUTING routed=true routedFrom=app routedTo=shizuku requirement=SHELL_ONLY autoRoute=true",
            McpTerminalJobs.BACKEND_APP,
        )
        assertTrue(auto.routed)
        assertEquals(McpTerminalJobs.BACKEND_APP, auto.requestedBackend)
        assertEquals(McpTerminalJobs.BACKEND_SHIZUKU, auto.effectiveBackend)
        assertEquals("SHELL_ONLY", auto.requirement)

        val unordered = McpTerminalJobs.parseRoutingAnnotation(
            "AIJS_BACKEND_ROUTING requirement=SHELL_ONLY routedTo=shizuku routed=true routedFrom=app",
            McpTerminalJobs.BACKEND_APP,
        )
        assertTrue(unordered.routed)
        assertEquals(McpTerminalJobs.BACKEND_SHIZUKU, unordered.effectiveBackend)

        val blocked = McpTerminalJobs.parseRoutingAnnotation(
            "AIJS_BACKEND_ROUTING routed=false requestedBackend=app effectiveBackend=app " +
                "requirement=SHELL_ONLY; 该命令需要 shizuku 后端，建议改用 backend=shizuku",
            McpTerminalJobs.BACKEND_APP,
        )
        assertFalse(blocked.routed)
        assertEquals(McpTerminalJobs.BACKEND_APP, blocked.effectiveBackend)
        assertTrue(blocked.hint.contains("backend=shizuku"))

        val missingTarget = McpTerminalJobs.parseRoutingAnnotation(
            "AIJS_BACKEND_ROUTING routed=true routedFrom=app", McpTerminalJobs.BACKEND_APP)
        assertFalse(missingTarget.routed)
        assertEquals(McpTerminalJobs.BACKEND_APP, missingTarget.effectiveBackend)

        val notFirstLine = McpTerminalJobs.parseRoutingAnnotation(
            "normal log\nAIJS_BACKEND_ROUTING routed=true routedFrom=app routedTo=shizuku",
            McpTerminalJobs.BACKEND_APP,
        )
        assertFalse(notFirstLine.routed)
        assertEquals(McpTerminalJobs.BACKEND_APP, notFirstLine.effectiveBackend)

        val noMarker = McpTerminalJobs.parseRoutingAnnotation(
            "routed=true routedFrom=app routedTo=shizuku", McpTerminalJobs.BACKEND_APP)
        assertFalse(noMarker.routed)
    }

    @Test fun readAndListExposeRoutingFieldsAndOnlyFirstLineWins() {
        val children = mutableListOf<Child>()
        McpTerminalJobs(temp.root, { _, _, _ ->
            val child = Child(); synchronized(children) { children.add(child) }
            McpTerminalJobs.RunningCommand(child, child::destroy)
        }).use { jobs ->
            val id = id(jobs.execute("pm list packages", backend = McpTerminalJobs.BACKEND_APP)); running(jobs, id)
            val child = synchronized(children) { children.single() }
            child.print("AIJS_BACKEND_ROUTING routed=true routedFrom=app routedTo=shizuku " +
                "requirement=SHELL_ONLY autoRoute=true\noriginal pm list output\n")
            child.finish()
            val state = done(jobs, id)
            assertEquals(McpTerminalJobs.BACKEND_APP, state.get("backend").asString)
            assertEquals(McpTerminalJobs.BACKEND_APP, state.get("requestedBackend").asString)
            assertEquals(McpTerminalJobs.BACKEND_SHIZUKU, state.get("effectiveBackend").asString)
            assertTrue(state.get("routed").asBoolean)
            assertEquals("SHELL_ONLY", state.get("routingRequirement").asString)
            assertEquals("", state.get("routingHint").asString)
            assertEquals("original pm list output\n", state.get("output").asString.substringAfter('\n'))
            val listed = jobs.list().single()
            assertEquals(McpTerminalJobs.BACKEND_APP, listed.get("requestedBackend").asString)
            assertEquals(McpTerminalJobs.BACKEND_SHIZUKU, listed.get("effectiveBackend").asString)
            assertTrue(listed.get("routed").asBoolean)

            val second = id(jobs.execute("boot")); running(jobs, second)
            val secondChild = synchronized(children) { children.last() }
            secondChild.print("normal output\nAIJS_BACKEND_ROUTING routed=true routedFrom=app routedTo=shizuku\n")
            secondChild.finish()
            val ignored = done(jobs, second)
            assertFalse(ignored.get("routed").asBoolean)
            assertEquals(McpTerminalJobs.BACKEND_APP, ignored.get("effectiveBackend").asString)
        }
    }

    @Test fun blockedRoutingKeepsRequestedAndHintStructured() {
        val children = mutableListOf<Child>()
        McpTerminalJobs(temp.root, { _, _, _ ->
            val child = Child(); synchronized(children) { children.add(child) }
            McpTerminalJobs.RunningCommand(child, child::destroy)
        }).use { jobs ->
            val id = id(jobs.execute("pm install app.apk", backend = McpTerminalJobs.BACKEND_APP)); running(jobs, id)
            val child = synchronized(children) { children.single() }
            child.print("AIJS_BACKEND_ROUTING routed=false requestedBackend=app effectiveBackend=app " +
                "requirement=SHELL_ONLY; 该命令需要 shizuku 后端，建议改用 backend=shizuku\n" +
                "inaccessible or not found\n")
            child.finish(127)
            val state = done(jobs, id)
            assertFalse(state.get("routed").asBoolean)
            assertEquals(McpTerminalJobs.BACKEND_APP, state.get("effectiveBackend").asString)
            assertEquals("SHELL_ONLY", state.get("routingRequirement").asString)
            assertTrue(state.get("routingHint").asString.contains("backend=shizuku"))
            assertTrue(state.get("output").asString.contains("inaccessible or not found"))
        }
    }

    @Test fun annotationWithoutNewlineIsParsedWhenTheJobFinishes() {
        val child = Child()
        McpTerminalJobs(temp.root, { _, _, _ -> McpTerminalJobs.RunningCommand(child, child::destroy) }).use { jobs ->
            val id = id(jobs.execute("route")); running(jobs, id)
            child.print("AIJS_BACKEND_ROUTING routed=true routedFrom=app routedTo=shizuku requirement=SHELL_ONLY")
            child.finish()
            val state = done(jobs, id)
            assertTrue(state.get("routed").asBoolean)
            assertEquals(McpTerminalJobs.BACKEND_SHIZUKU, state.get("effectiveBackend").asString)
        }
    }

    @Test fun plainOutputKeepsDefaultRoutingFields() {
        val child = Child()
        McpTerminalJobs(temp.root, { _, _, _ -> McpTerminalJobs.RunningCommand(child, child::destroy) }).use { jobs ->
            val id = id(jobs.execute("ls")); running(jobs, id)
            child.print("file1\nfile2\n"); child.finish()
            val state = done(jobs, id)
            assertFalse(state.get("routed").asBoolean)
            assertEquals(McpTerminalJobs.BACKEND_APP, state.get("requestedBackend").asString)
            assertEquals(McpTerminalJobs.BACKEND_APP, state.get("effectiveBackend").asString)
            assertEquals("", state.get("routingRequirement").asString)
            assertEquals("", state.get("routingHint").asString)
        }
    }

}
