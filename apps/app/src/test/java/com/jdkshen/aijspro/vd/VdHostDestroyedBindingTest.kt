package com.jdkshen.aijspro.vd

import android.os.IBinder
import com.google.gson.JsonObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.lang.reflect.Proxy

/**
 * L-04 回归：idle retire 先置 destroyed=true、Binder 尚未死亡窗口里
 *  - root.screen(2/3) 抛 VD_SERVICE_DESTROYED 时 listScreens 必须降级为 idle 并清掉旧绑定，
 *    不能整包 VD_STATUS_FAILED；其它槽位错误也保留 per-slot 行、systemCheck 标未核验；
 *  - destroyed 回执只重试一次，且只清产生回执的旧绑定（并发重绑的新绑定不能被误清）。
 */
class VdHostDestroyedBindingTest {
    private val serviceField = VdHost::class.java.getDeclaredField("service").apply { isAccessible = true }
    private val internalBoundField = VdHost::class.java.getDeclaredField("internalBound").apply { isAccessible = true }
    private val channelsField = VdHost::class.java.getDeclaredField("channels").apply { isAccessible = true }
    private val routesField = VdHost::class.java.getDeclaredField("routes").apply { isAccessible = true }

    @Suppress("UNCHECKED_CAST")
    private fun channelMap(): MutableMap<Int, Any> = channelsField.get(VdHost) as MutableMap<Int, Any>

    @Suppress("UNCHECKED_CAST")
    private fun routeMap(): MutableMap<Int, Int> = routesField.get(VdHost) as MutableMap<Int, Int>

    @Before @After fun resetHostState() {
        serviceField.set(VdHost, null)
        internalBoundField.setBoolean(VdHost, false)
        channelMap().clear()
        routeMap().clear()
    }

    @Test fun destroyedScreenLookupDegradesToIdleAndClearsStaleBinding() {
        val root = display(binder(true, "root"), "root", status = idle(1)) { slot ->
            throw IllegalStateException("VD_SERVICE_DESTROYED")
        }
        serviceField.set(VdHost, root)

        val inventory = VdHost.listScreens()

        assertTrue("destroyed service must degrade to an idle inventory", inventory["ok"].asBoolean)
        assertFalse("no top-level failure after the destroyed window is reclaimed", inventory.has("error"))
        val screens = inventory.getAsJsonArray("screens")
        assertEquals(3, screens.size())
        for ((index, row) in screens.withIndex()) {
            val item = row.asJsonObject
            assertEquals("slot identity must be kept", index + 1, item["slot"].asInt)
            assertFalse(item["active"].asBoolean)
            assertEquals(-1, item["displayId"].asInt)
            assertFalse("destroyed must not leak a slot-level error", item.has("error"))
        }
        assertNull("stale destroyed binding must be cleared", serviceField.get(VdHost))
        assertTrue("channel cache must be cleared with the binding", channelMap().isEmpty())
    }

    @Test fun slotFailureKeepsPerSlotRowsAndMarksSystemCheckUnverified() {
        val root = display(binder(true, "root"), "root", status = idle(1))
        serviceField.set(VdHost, root)
        // slot 2 has a cached child whose status() call explodes; slots 1/3 still report idle.
        val throwingChild = display(binder(true, "child-2"), "child-2")
        val third = display(binder(true, "child-3"), "child-3", status = idle(3))
        channelMap()[2] = channel(root, throwingChild)
        channelMap()[3] = channel(root, third)

        val inventory = VdHost.listScreens()

        assertFalse("a slot failure still signals the failure", inventory["ok"].asBoolean)
        assertTrue(inventory["error"].asString.startsWith("VD_STATUS_FAILED："))
        assertEquals("VD_STATUS_FAILED", inventory["code"].asString)
        val screens = inventory.getAsJsonArray("screens")
        assertEquals("per-slot rows must survive a slot failure", 3, screens.size())
        for ((index, row) in screens.withIndex()) assertEquals(index + 1, row.asJsonObject["slot"].asInt)
        val degraded = screens[1].asJsonObject
        assertTrue(degraded["degraded"].asBoolean)
        assertFalse(degraded["ok"].asBoolean)
        assertFalse(degraded["active"].asBoolean)
        assertEquals(-1, degraded["displayId"].asInt)
        assertNotNull(degraded["error"].asString)
        assertFalse("systemCheck must not authorise actions on a partial inventory",
            inventory.getAsJsonObject("systemCheck")["verified"].asBoolean)
        assertSame("a live root is not evicted just because one slot failed", root, serviceField.get(VdHost))
    }

    @Test fun destroyedReplyRetriesExactlyOnceAndEvictsTheFailedBinding() {
        val root = display(binder(true, "root"), "root", status = idle(1)) { error("not called") }
        serviceField.set(VdHost, root)
        var attempts = 0
        val retried = JsonObject().apply { addProperty("ok", true); addProperty("result", "OK 42") }
        val destroyed = JsonObject().apply { addProperty("ok", false); addProperty("error", "ERR VD_SERVICE_DESTROYED") }
        val (reply, used) = VdHost.retryDestroyedOnce(root, destroyed) {
            attempts++
            retried to null
        }
        assertEquals("destroyed reply must trigger exactly one retry", 1, attempts)
        assertSame(retried, reply)
        assertNull(used)
        assertNull("the failed binding must be cleared before retrying", serviceField.get(VdHost))
    }

    @Test fun destroyedRetryUsesExceptionShapedReplyAndNeverLoops() {
        val root = display(binder(true, "root"), "root", status = idle(1)) { error("not called") }
        serviceField.set(VdHost, root)
        var attempts = 0
        val startedFailure = JsonObject().apply {
            addProperty("ok", false)
            addProperty("error", "VD_START_FAILED：IllegalStateException: VD_SERVICE_DESTROYED")
        }
        var outcome = JsonObject()
        outcome = VdHost.retryDestroyedOnce(root, startedFailure) {
            attempts++
            JsonObject().apply { addProperty("ok", false); addProperty("error", "ERR VD_SERVICE_DESTROYED") } to null
        }.first
        assertEquals("only one retry even when the retry still reports destroyed", 1, attempts)
        assertTrue(outcome["error"].asString.contains("VD_SERVICE_DESTROYED"))
    }

    @Test fun destroyedRetryDoesNotEvictAConcurrentNewBindingOrRetryOtherReplies() {
        val failedRoot = display(binder(true, "old-root"), "old-root", status = idle(1)) { error("not called") }
        val newRoot = display(binder(true, "new-root"), "new-root", status = idle(1)) { error("not called") }
        serviceField.set(VdHost, newRoot)
        var attempts = 0
        val destroyed = JsonObject().apply { addProperty("error", "ERR VD_SERVICE_DESTROYED") }
        val retried = JsonObject().apply { addProperty("result", "retried-on-new-binding") }
        val (reply, _) = VdHost.retryDestroyedOnce(failedRoot, destroyed) {
            attempts++
            retried to newRoot
        }
        assertEquals(1, attempts)
        assertSame("concurrent rebind must win", newRoot, serviceField.get(VdHost))
        assertSame("the single retry runs on the new binding", retried, reply)

        attempts = 0
        val retired = JsonObject().apply { addProperty("error", "ERR VD_SERVICE_RETIRED") }
        val (other, root) = VdHost.retryDestroyedOnce(newRoot, retired) {
            attempts++
            JsonObject() to null
        }
        assertEquals("RETIRED is not DESTROYED: no automatic retry", 0, attempts)
        assertSame(newRoot, root)
        assertSame(retired, other)
        assertSame(newRoot, serviceField.get(VdHost))

        attempts = 0
        VdHost.retryDestroyedOnce(null, destroyed) {
            attempts++
            JsonObject() to null
        }
        assertEquals("no known root means no retry", 0, attempts)
    }

    @Test fun destroyedScreenLookupInStatusForDisplayIsDisplayChangedNotStatusFailed() {
        val root = display(binder(true, "root"), "root", status = idle(1)) { slot ->
            throw IllegalStateException("VD_SERVICE_DESTROYED")
        }
        serviceField.set(VdHost, root)

        val result = VdHost.statusForDisplay(77)

        assertFalse(result["ok"].asBoolean)
        assertEquals("VD_DISPLAY_CHANGED", result["error"].asString)
        assertNull("looking up a destroyed screen must clear the stale binding", serviceField.get(VdHost))
    }

    private fun idle(slot: Int): String =
        "{\"ok\":false,\"slot\":$slot,\"displayId\":-1,\"width\":-1,\"height\":-1,\"dpi\":-1," +
            "\"trustedDisplay\":false,\"focusIsolated\":false,\"frames\":null,\"frameBytes\":null," +
            "\"lastFrameAgoMs\":null}"

    private fun channel(root: IVdVirtualDisplay, target: IVdVirtualDisplay): Any {
        val channelClass = VdHost::class.java.declaredClasses.single { it.simpleName == "Channel" }
        val constructor = channelClass.getDeclaredConstructor(IVdVirtualDisplay::class.java, IVdVirtualDisplay::class.java)
        constructor.isAccessible = true
        return constructor.newInstance(root, target)
    }

    private fun display(
        binder: IBinder,
        tag: String,
        status: String? = null,
        screen: ((Int) -> Unit)? = null,
    ): IVdVirtualDisplay {
        lateinit var proxy: IVdVirtualDisplay
        proxy = Proxy.newProxyInstance(
            VdHostDestroyedBindingTest::class.java.classLoader, arrayOf(IVdVirtualDisplay::class.java)
        ) { _, method, args ->
            when (method.name) {
                "asBinder" -> binder
                "toString" -> tag
                "hashCode" -> System.identityHashCode(proxy)
                "equals" -> proxy === args?.getOrNull(0)
                "status" -> status ?: throw RuntimeException("status exploded")
                "screen" -> {
                    screen?.invoke(args!![0] as Int)
                    throw UnsupportedOperationException("unexpected screen result")
                }
                else -> throw UnsupportedOperationException("unexpected IVdVirtualDisplay.${method.name}")
            }
        } as IVdVirtualDisplay
        return proxy
    }

    private fun binder(alive: Boolean, tag: String): IBinder {
        lateinit var proxy: IBinder
        proxy = Proxy.newProxyInstance(
            VdHostDestroyedBindingTest::class.java.classLoader, arrayOf(IBinder::class.java)
        ) { _, method, args ->
            when (method.name) {
                "isBinderAlive", "pingBinder" -> alive
                "asBinder" -> proxy
                "queryLocalInterface" -> null
                "toString" -> tag
                "hashCode" -> System.identityHashCode(proxy)
                "equals" -> proxy === args?.getOrNull(0)
                else -> defaultValue(method.returnType)
            }
        } as IBinder
        return proxy
    }

    private fun defaultValue(type: Class<*>): Any? = when (type) {
        java.lang.Boolean.TYPE -> false
        java.lang.Integer.TYPE -> 0
        java.lang.Long.TYPE -> 0L
        java.lang.Float.TYPE -> 0f
        java.lang.Double.TYPE -> 0.0
        java.lang.Short.TYPE -> 0.toShort()
        java.lang.Byte.TYPE -> 0.toByte()
        java.lang.Character.TYPE -> '\u0000'
        else -> null
    }
}
