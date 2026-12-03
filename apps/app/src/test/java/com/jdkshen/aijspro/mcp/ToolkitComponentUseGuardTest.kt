package com.jdkshen.aijspro.mcp

import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.nio.channels.FileChannel
import java.nio.file.StandardOpenOption
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

class ToolkitComponentUseGuardTest {
    @get:Rule val temp=TemporaryFolder()

    @Test fun nestedUsersBlockRemovalUntilLastCloseAndCloseIsIdempotent() {
        val home=temp.newFolder()
        val first=ToolkitComponentUseGuard.acquireUse(home)
        val second=ToolkitComponentUseGuard.acquireUse(home)
        assertBusy { ToolkitComponentUseGuard.acquireRemoval(home).close() }
        first.close();first.close()
        assertBusy { ToolkitComponentUseGuard.acquireRemoval(home).close() }
        second.close()
        ToolkitComponentUseGuard.acquireRemoval(home).use {
            assertBusy { ToolkitComponentUseGuard.acquireUse(home).close() }
            assertBusy { ToolkitComponentUseGuard.acquireRemoval(home).close() }
        }
        ToolkitComponentUseGuard.acquireUse(home).close()
    }

    @Test fun separateHomesDoNotBlockEachOther() {
        ToolkitComponentUseGuard.acquireUse(temp.newFolder()).use {
            ToolkitComponentUseGuard.acquireRemoval(temp.newFolder()).close()
        }
    }

    @Test fun independentFileLockAlsoBlocksDestructiveAction() {
        val home=temp.newFolder()
        val path=File(home,".mcp-component-use.lock").toPath()
        FileChannel.open(path,StandardOpenOption.CREATE,StandardOpenOption.READ,StandardOpenOption.WRITE).use { channel ->
            channel.lock(0,Long.MAX_VALUE,true).use {
                assertBusy { ToolkitComponentUseGuard.acquireRemoval(home).close() }
            }
        }
        ToolkitComponentUseGuard.acquireRemoval(home).close()
    }

    @Test fun cancellationKeepsLeaseUntilActualWorkerExit() {
        val home=temp.newFolder()
        val started=CountDownLatch(1);val release=CountDownLatch(1)
        val jobs=ToolkitJobs(temp.newFolder(),{_,_->
            started.countDown()
            while(release.count>0) try { release.await() } catch(_:InterruptedException) { }
            ToolkitIo.ok(ToolkitIo.json("done" to true))
        },{_,_->ToolkitComponentUseGuard.acquireUse(home)})
        val state=jobs.start(ToolkitIo.json("operation" to "apk_search","arguments" to ToolkitIo.json()))
        val args=ToolkitIo.json("jobId" to state.tString("jobId"))
        assertTrue(started.await(3,TimeUnit.SECONDS))
        jobs.cancel(args)
        assertBusy { ToolkitComponentUseGuard.acquireRemoval(home).close() }
        release.countDown();awaitFinal(jobs,args)
        ToolkitComponentUseGuard.acquireRemoval(home).close()
    }

    @Test fun queuedCancelledWorkRetainsAdmissionLeaseAndReleasesOnWorkerFinally() {
        val running=CountDownLatch(2);val release=CountDownLatch(1)
        val acquired=AtomicInteger();val closed=AtomicInteger()
        val jobs=ToolkitJobs(temp.newFolder(),{_,_->
            running.countDown();release.await(5,TimeUnit.SECONDS)
            ToolkitIo.ok(ToolkitIo.json("done" to true))
        },{_,_->acquired.incrementAndGet();AutoCloseable{closed.incrementAndGet()}})
        val request=ToolkitIo.json("operation" to "apk_search","arguments" to ToolkitIo.json())
        val first=jobs.start(request);val second=jobs.start(request)
        assertTrue(running.await(3,TimeUnit.SECONDS))
        val third=jobs.start(request)
        jobs.cancel(ToolkitIo.json("jobId" to third.tString("jobId")))
        assertEquals(3,acquired.get());assertEquals(0,closed.get())
        release.countDown()
        listOf(first,second,third).forEach{awaitFinal(jobs,ToolkitIo.json("jobId" to it.tString("jobId")))}
        assertEquals(3,closed.get())
    }

    @Test fun failedAdmissionDoesNotLeaveQueuedJob() {
        val jobs=ToolkitJobs(temp.newFolder(),{_,_->error("not executed")},{_,_->throw IllegalStateException("busy")})
        try { jobs.start(ToolkitIo.json("operation" to "apk_search"));fail() } catch(_:IllegalStateException) { }
        assertEquals(0,jobs.list().get("activeJobs").asInt)
    }

    @Test fun failedWorkerReleasesLease() {
        val home=temp.newFolder()
        val jobs=ToolkitJobs(temp.newFolder(),{_,_->throw IllegalStateException("failed")},
            {_,_->ToolkitComponentUseGuard.acquireUse(home)})
        val state=jobs.start(ToolkitIo.json("operation" to "apk_search"))
        awaitFinal(jobs,ToolkitIo.json("jobId" to state.tString("jobId")))
        ToolkitComponentUseGuard.acquireRemoval(home).close()
    }

    private fun assertBusy(action:()->Unit) {
        try { action();fail("delete/use must be rejected while a conflicting lease is held") }
        catch(_:ToolkitComponentUseGuard.BusyException) { }
    }
    private fun awaitFinal(jobs:ToolkitJobs,args:com.google.gson.JsonObject) {
        val end=System.nanoTime()+TimeUnit.SECONDS.toNanos(5)
        while(jobs.status(args).get("finishedAt").isJsonNull){check(System.nanoTime()<end);Thread.sleep(5)}
    }
}
