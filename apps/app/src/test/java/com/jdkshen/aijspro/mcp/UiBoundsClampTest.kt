package com.jdkshen.aijspro.mcp

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * .4 实测问题 4：滚动列表里的节点 bounds 可能越界（如 [52,535][1228,-1163]），
 * 归一化后中心点会落在屏幕外，坐标注入点不到。这里钉住 clamp/求交的纯 JVM 语义。
 */
class UiBoundsClampTest {
    private val sw = 1080
    private val sh = 2400

    @Test
    fun negativeHeightAfterNormalisationStillYieldsOnScreenCenter() {
        // 原始 [52,535][1228,-1163] ⇒ 归一化后 top=-1163, bottom=535
        val b = UiBounds(52, -1163, 1228, 535)
        assertEquals("归一化后的原始中心点确实在屏幕外", -314, b.centerY)
        assertEquals("clamp 后必须落回屏幕内", 0, b.clampedCenterY(sh))
        assertEquals("x 本来就在屏内，不该被改动", 640, b.clampedCenterX(sw))
    }

    @Test
    fun intersectClipKeepsOnlyVisiblePart() {
        val b = UiBounds(52, -1163, 1228, 535)
        val clipped = b.intersectClip(sw, sh)
        assertEquals("可见部分从屏幕顶开始", 0, clipped!!.top)
        assertEquals("可见部分保留下边界", 535, clipped.bottom)
        assertEquals("左侧被裁到屏幕宽", 1080, clipped.right)
        assertEquals("裁剪后中心点可见", 267, clipped.centerY)
    }

    @Test
    fun fullyOffScreenReturnsNullSoCallerMustFailLoudly() {
        // 完全滚出屏幕上方
        assertNull("完全不可见必须给 null（让调用方明确失败，不许盲点）", UiBounds(100, -5000, 900, -4000).intersectClip(sw, sh))
        // 完全滚出屏幕下方
        assertNull(UiBounds(100, 5000, 900, 6000).intersectClip(sw, sh))
    }

    @Test
    fun normalBoundsAreUnchangedByClamping() {
        val b = UiBounds(100, 200, 900, 400)
        assertEquals(500, b.clampedCenterX(sw))
        assertEquals(300, b.clampedCenterY(sh))
        val c = b.intersectClip(sw, sh)!!
        assertEquals(100, c.left); assertEquals(200, c.top)
        assertEquals(900, c.right); assertEquals(400, c.bottom)
    }
}