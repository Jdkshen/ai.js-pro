package com.jdkshen.aijspro.mcp

import com.google.gson.JsonObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

class McpToolkitComponentRemovalTest {
    @get:Rule val temp=TemporaryFolder()

    @Test fun successfulDeletionDoesNotResurfaceOldInstallJob() {
        val runtime=FakeRuntime(temp.newFolder())
        val toolkit=toolkit(runtime)
        val started=toolkit.call("apk_component_install",ToolkitIo.json("component" to "jadx"))["data"].asJsonObject
        awaitFinal(toolkit,started.tString("jobId"))
        assertTrue(component(toolkit).has("latestJob"))
        toolkit.call("apk_component_remove",ToolkitIo.json("component" to "jadx"))
        assertFalse(component(toolkit).tBool("installed"))
        assertFalse(component(toolkit).has("latestJob"))
    }

    @Test fun backgroundInstallGuardsDeletionButStatusAndCancelRemainAvailable() {
        val runtime=FakeRuntime(temp.newFolder())
        runtime.started=CountDownLatch(1);runtime.release=CountDownLatch(1)
        val toolkit=toolkit(runtime)
        val started=toolkit.call("apk_component_install",ToolkitIo.json("component" to "jadx"))["data"].asJsonObject
        assertTrue(runtime.started!!.await(3,TimeUnit.SECONDS))
        assertTrue(component(toolkit).has("latestJob"))
        try { toolkit.call("apk_component_remove",ToolkitIo.json("component" to "jadx"));fail() }
        catch(_:ToolkitComponentUseGuard.BusyException) { }
        toolkit.call("apk_job_cancel",ToolkitIo.json("jobId" to started.tString("jobId")))
        runtime.release!!.countDown()
        awaitFinal(toolkit,started.tString("jobId"))
        toolkit.call("apk_component_remove",ToolkitIo.json("component" to "jadx"))
        assertFalse(component(toolkit).tBool("installed"))
    }

    private fun toolkit(runtime:ToolkitRuntime)=McpToolkit(temp.newFolder(),temp.newFolder(),JsonObject(),runtime=runtime)
    private fun component(toolkit:McpToolkit)=toolkit.call("apk_component_status",JsonObject())["data"].asJsonObject
        .getAsJsonArray("components").single().asJsonObject
    private fun awaitFinal(toolkit:McpToolkit,id:String) {
        val end=System.nanoTime()+TimeUnit.SECONDS.toNanos(5)
        while(toolkit.call("apk_job_status",ToolkitIo.json("jobId" to id))["data"].asJsonObject["finishedAt"].isJsonNull) {
            check(System.nanoTime()<end);Thread.sleep(5)
        }
    }
    private class FakeRuntime(val home:File):ToolkitRuntime {
        var started:CountDownLatch?=null;var release:CountDownLatch?=null
        var installed=true;var removedAt=0L
        override fun acquireComponentUse():AutoCloseable=ToolkitComponentUseGuard.acquireUse(home)
        override fun capabilities()=ToolkitIo.json("components" to listOf(ToolkitIo.json(
            "id" to "jadx","installed" to installed,"lastRemovedAt" to removedAt)))
        override fun install(args:JsonObject):JsonObject {
            started?.countDown();release?.await(5,TimeUnit.SECONDS)
            installed=true;return ToolkitIo.json("installed" to true)
        }
        override fun remove(args:JsonObject):JsonObject=ToolkitComponentUseGuard.acquireRemoval(home).use {
            installed=false;removedAt=System.currentTimeMillis();ToolkitIo.json("installed" to false)
        }
        override fun compileResources(args:JsonObject)=JsonObject()
        override fun decompile(input:File,locator:String,args:JsonObject)=JsonObject()
    }
}
