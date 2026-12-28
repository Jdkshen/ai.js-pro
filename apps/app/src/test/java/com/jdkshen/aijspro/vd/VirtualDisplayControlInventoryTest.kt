package com.jdkshen.aijspro.vd

import com.google.gson.JsonArray
import com.google.gson.JsonObject
import com.jdkshen.aijspro.mcp.McpVdTool
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

/**
 * L-05 回归：VirtualDisplayControl.handle 的 inventory（screens/systemCheck）必须与 execute
 * 的 active/displayId 来自同一 lifecycle 临界区，不能锁外重读拼出跨时刻的快照。
 * handle 依赖 Android Context；这里直接验证它使用的共享 helper 的临界区与对齐语义。
 */
class VirtualDisplayControlInventoryTest {
    @Test fun inventoryIsCapturedInsideTheSameLifecycleCriticalSection() {
        val inventoryEntered = CountDownLatch(1)
        val releaseInventory = CountDownLatch(1)
        val done = CountDownLatch(1)
        val interleaved = AtomicBoolean(false)
        val failure = AtomicReference<Throwable?>(null)
        val holder = Thread {
            try {
                VirtualDisplayControl.withDisplayInventory(
                    execute = { "started" },
                    inventory = {
                        inventoryEntered.countDown()
                        releaseInventory.await(5, TimeUnit.SECONDS)
                        JsonObject().apply { addProperty("ok", true) }
                    })
            } catch (t: Throwable) {
                failure.set(t)
            } finally {
                done.countDown()
            }
        }
        holder.start()
        assertTrue("inventory supplier must be reached", inventoryEntered.await(3, TimeUnit.SECONDS))
        val contender = Thread { McpVdTool.withDisplayLifecycle { interleaved.set(true) } }
        contender.start()
        Thread.sleep(150)
        assertFalse("another lifecycle operation must not run while inventory is being read", interleaved.get())
        releaseInventory.countDown()
        holder.join(5_000)
        contender.join(5_000)
        assertTrue("holder finished", done.await(1, TimeUnit.SECONDS))
        assertNull(failure.get())
        assertTrue("the lifecycle lock must be released afterwards", interleaved.get())
    }

    @Test fun executeMayReenterTheLifecycleLockLikeMcpVdToolCall() {
        var reentered = false
        val (value, inventory) = VirtualDisplayControl.withDisplayInventory(
            execute = { McpVdTool.withDisplayLifecycle { reentered = true; "started" } },
            inventory = { JsonObject().apply { addProperty("slot", 2) } })
        assertTrue("execute must be able to re-enter the lifecycle lock", reentered)
        assertEquals("started", value)
        assertEquals(2, inventory["slot"].asInt)
    }

    @Test fun matchingInventoryKeepsScriptSuccessAndAlignsStateFromSnapshot() {
        val result = JSONObject("{ok:true,active:true,displayId:42,previewActive:false," +
            "trustedDisplay:false,focusIsolated:false,width:100,height:100,dpi:200,status:'ATTACHED',executionId:8}")
        val inventory = inventory(
            targetSlot = 2, active = true, displayId = 42,
            width = 720, height = 1591, dpi = 320, trusted = true, isolated = false)

        VirtualDisplayControl.alignScriptResultWithInventory(result, inventory, 2) { it == 42 }

        assertTrue(result.getBoolean("ok"))
        assertEquals(42, result.getInt("displayId"))
        assertEquals(720, result.getInt("width"))
        assertEquals(1591, result.getInt("height"))
        assertEquals(320, result.getInt("dpi"))
        assertTrue("preview state must be re-evaluated for the snapshot display", result.getBoolean("previewActive"))
        assertTrue(result.getBoolean("trustedDisplay"))
        assertFalse(result.getBoolean("focusIsolated"))
        assertEquals("ATTACHED", result.getString("status"))
        assertEquals(8, result.getInt("executionId"))
        assertFalse(result.has("error"))
    }

    @Test fun staleScriptSuccessIsRejectedWhenInventoryShowsTheScreenStopped() {
        val result = JSONObject("{ok:true,active:true,displayId:42,previewActive:true," +
            "trustedDisplay:true,focusIsolated:true,width:720,height:1591,dpi:320,status:'ATTACHED'}")
        val inventory = inventory(targetSlot = 3, active = false, displayId = -1)

        VirtualDisplayControl.alignScriptResultWithInventory(result, inventory, 3) { false }

        assertFalse("a stop that happened before the snapshot must not be reported as active",
            result.getBoolean("active"))
        assertEquals(-1, result.getInt("displayId"))
        assertEquals(-1, result.getInt("width"))
        assertFalse(result.getBoolean("previewActive"))
        assertFalse(result.getBoolean("trustedDisplay"))
        assertFalse(result.getBoolean("focusIsolated"))
        assertFalse("stale success must be downgraded", result.getBoolean("ok"))
        assertEquals("虚拟屏已变化，请刷新后重试", result.getString("error"))
    }

    @Test fun alignedFailureKeepsItsOwnErrorButTakesStateFromTheSnapshot() {
        val result = JSONObject("{ok:false,error:'脚本执行失败',active:false,displayId:-1,width:-1,height:-1,dpi:-1}")
        val inventory = inventory(targetSlot = 1, active = true, displayId = 7, width = 640, height = 1000, dpi = 280)

        VirtualDisplayControl.alignScriptResultWithInventory(result, inventory, 1) { false }

        assertEquals("脚本执行失败", result.getString("error"))
        assertFalse(result.getBoolean("ok"))
        assertTrue(result.getBoolean("active"))
        assertEquals(7, result.getInt("displayId"))
        assertEquals(640, result.getInt("width"))
    }

    private fun inventory(
        targetSlot: Int,
        active: Boolean,
        displayId: Int,
        width: Int = if (active) 720 else -1,
        height: Int = if (active) 1591 else -1,
        dpi: Int = if (active) 320 else -1,
        trusted: Boolean = false,
        isolated: Boolean = false,
    ): JsonObject = JsonObject().apply {
        add("screens", JsonArray().also { rows ->
            for (slot in 1..3) rows.add(JsonObject().apply {
                addProperty("slot", slot)
                addProperty("ok", slot == targetSlot && active)
                addProperty("active", slot == targetSlot && active)
                addProperty("displayId", if (slot == targetSlot) displayId else -1)
                addProperty("width", if (slot == targetSlot) width else -1)
                addProperty("height", if (slot == targetSlot) height else -1)
                addProperty("dpi", if (slot == targetSlot) dpi else -1)
                addProperty("trustedDisplay", slot == targetSlot && trusted)
                addProperty("focusIsolated", slot == targetSlot && isolated)
            })
        })
        addProperty("ok", true)
    }
}
