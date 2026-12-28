package com.jdkshen.aijspro.vd

import android.os.IBinder
import org.junit.After
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import java.lang.reflect.Proxy

/**
 * L-06 回归：slot 2/3 的 child Binder 死亡时，旧代码用 service === target（root 对 child 恒 false）
 * 永远不清绑定。这里用 Binder 身份判断：root 也死就清整个绑定；仅 child 死则只清它的 channel 缓存。
 */
class VdHostBindingCleanupTest {
    private val serviceField = VdHost::class.java.getDeclaredField("service").apply { isAccessible = true }
    private val channelsField = VdHost::class.java.getDeclaredField("channels").apply { isAccessible = true }

    @Suppress("UNCHECKED_CAST")
    private fun channelMap(): MutableMap<Int, Any> = channelsField.get(VdHost) as MutableMap<Int, Any>

    @After fun resetHostState() {
        serviceField.set(VdHost, null)
        channelMap().clear()
    }

    @Test fun deadSlotChildClearsDeadRootBindingForEveryExtraSlot() {
        for (slot in 2..IVdVirtualDisplay.MAX_SCREENS) {
            val root = display(binder(false, "root"), "root")
            val child = display(binder(false, "child-$slot"), "child-$slot")
            serviceField.set(VdHost, root)
            channelMap()[slot] = channel(root, child)

            val result = VdHost.invoke("TAP", child) { throw IllegalStateException("binder died") }

            assertFalse("slot $slot", result["ok"].asBoolean)
            assertTrue(result["error"].asString.startsWith("VD_TAP_FAILED："))
            assertNull("dead root binding must be cleared by a dead slot-$slot child", serviceField.get(VdHost))
            assertTrue("channels must be cleared with the binding", channelMap().isEmpty())
        }
    }

    @Test fun deadRootTargetStillClearsBinding() {
        val root = display(binder(false, "root"), "root")
        serviceField.set(VdHost, root)
        val result = VdHost.invoke("KEY", root) { throw IllegalStateException("binder died") }
        assertFalse(result["ok"].asBoolean)
        assertNull(serviceField.get(VdHost))
    }

    @Test fun deadChildWithLiveRootDropsOnlyItsChannelCache() {
        val root = display(binder(true, "root"), "root")
        val child = display(binder(false, "child-2"), "child-2")
        serviceField.set(VdHost, root)
        channelMap()[2] = channel(root, child)

        val result = VdHost.invoke("TAP", child) { throw IllegalStateException("child died") }

        assertFalse(result["ok"].asBoolean)
        assertSame("a live root binding must be kept", root, serviceField.get(VdHost))
        assertFalse("stale child channel must be dropped so endpoint() re-asks the service", channelMap().containsKey(2))
    }

    @Test fun aliveTargetFailureKeepsBinding() {
        val root = display(binder(true, "root"), "root")
        val child = display(binder(true, "child-2"), "child-2")
        serviceField.set(VdHost, root)
        channelMap()[2] = channel(root, child)

        val result = VdHost.invoke("TAP", child) { throw IllegalStateException("input failed") }

        assertFalse(result["ok"].asBoolean)
        assertSame(root, serviceField.get(VdHost))
        assertTrue(channelMap().containsKey(2))
    }

    private fun channel(root: IVdVirtualDisplay, target: IVdVirtualDisplay): Any {
        val channelClass = VdHost::class.java.declaredClasses.single { it.simpleName == "Channel" }
        val constructor = channelClass.getDeclaredConstructor(IVdVirtualDisplay::class.java, IVdVirtualDisplay::class.java)
        constructor.isAccessible = true
        return constructor.newInstance(root, target)
    }

    private fun display(binder: IBinder, tag: String): IVdVirtualDisplay {
        lateinit var proxy: IVdVirtualDisplay
        proxy = Proxy.newProxyInstance(
            VdHostBindingCleanupTest::class.java.classLoader, arrayOf(IVdVirtualDisplay::class.java)
        ) { _, method, args ->
            when (method.name) {
                "asBinder" -> binder
                "toString" -> tag
                "hashCode" -> System.identityHashCode(proxy)
                "equals" -> proxy === args?.getOrNull(0)
                else -> throw UnsupportedOperationException("unexpected IVdVirtualDisplay.${method.name}")
            }
        } as IVdVirtualDisplay
        return proxy
    }

    private fun binder(alive: Boolean, tag: String): IBinder {
        lateinit var proxy: IBinder
        proxy = Proxy.newProxyInstance(
            VdHostBindingCleanupTest::class.java.classLoader, arrayOf(IBinder::class.java)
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
