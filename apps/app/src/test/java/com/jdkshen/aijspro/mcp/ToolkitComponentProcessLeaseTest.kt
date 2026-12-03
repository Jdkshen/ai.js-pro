package com.jdkshen.aijspro.mcp

import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

class ToolkitComponentProcessLeaseTest {
    @get:Rule val temp=TemporaryFolder()

    @Test fun destroyRequestDoesNotReleaseWhileProcessRemainsAlive() {
        val home=temp.newFolder();val process=DelayedExitProcess()
        val reaped=CountDownLatch(1)
        val owner=ToolkitComponentProcessLease(ToolkitComponentUseGuard.acquireUse(home))
        owner.attach(process){reaped.countDown()}
        assertTrue(process.waiting.await(3,TimeUnit.SECONDS))
        process.destroy();owner.closeIfUnattached()
        assertTrue(process.destroyRequested.get());assertTrue(process.isAlive)
        assertThrows(ToolkitComponentUseGuard.BusyException::class.java) {
            ToolkitComponentUseGuard.acquireRemoval(home).close()
        }
        process.exit()
        assertTrue(reaped.await(3,TimeUnit.SECONDS))
        awaitReleased(home)
    }

    @Test fun naturalExitReleasesWithoutAnySessionCloseOrFurtherToolCall() {
        val home=temp.newFolder();val process=DelayedExitProcess()
        val owner=ToolkitComponentProcessLease(ToolkitComponentUseGuard.acquireUse(home))
        owner.attach(process)
        assertTrue(process.waiting.await(3,TimeUnit.SECONDS))
        process.exit()
        awaitReleased(home)
        assertFalse(process.destroyRequested.get())
    }

    @Test fun launchFailureBeforeProcessCreationReleasesImmediately() {
        val home=temp.newFolder()
        val owner=ToolkitComponentProcessLease(ToolkitComponentUseGuard.acquireUse(home))
        owner.closeIfUnattached()
        ToolkitComponentUseGuard.acquireRemoval(home).close()
    }

    @Test fun cleanupRunsBeforeReleaseAndFailureCannotLeakLease() {
        val home=temp.newFolder();val process=DelayedExitProcess()
        val cleanup=CountDownLatch(1);val proceed=CountDownLatch(1)
        val owner=ToolkitComponentProcessLease(ToolkitComponentUseGuard.acquireUse(home))
        owner.attach(process){cleanup.countDown();proceed.await();throw IllegalStateException("cleanup failed")}
        process.exit();assertTrue(cleanup.await(3,TimeUnit.SECONDS))
        assertThrows(ToolkitComponentUseGuard.BusyException::class.java) {
            ToolkitComponentUseGuard.acquireRemoval(home).close()
        }
        proceed.countDown();awaitReleased(home)
    }

    private fun awaitReleased(home:java.io.File) {
        val end=System.nanoTime()+TimeUnit.SECONDS.toNanos(3)
        while(true) {
            try { ToolkitComponentUseGuard.acquireRemoval(home).close();return }
            catch(_:ToolkitComponentUseGuard.BusyException){check(System.nanoTime()<end);Thread.sleep(5)}
        }
    }
    private class DelayedExitProcess:Process() {
        val waiting=CountDownLatch(1)
        private val exited=CountDownLatch(1)
        val destroyRequested=AtomicBoolean()
        fun exit(){exited.countDown()}
        override fun getOutputStream()=ByteArrayOutputStream()
        override fun getInputStream()=ByteArrayInputStream(byteArrayOf())
        override fun getErrorStream()=ByteArrayInputStream(byteArrayOf())
        override fun waitFor():Int { waiting.countDown();exited.await();return 0 }
        override fun exitValue():Int { if(exited.count>0)throw IllegalThreadStateException();return 0 }
        override fun destroy(){destroyRequested.set(true)}
        override fun destroyForcibly():Process { destroy();return this }
    }
}
