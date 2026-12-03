package com.jdkshen.aijspro.mcp

import android.app.ActivityOptions
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.graphics.Rect
import android.os.Bundle
import androidx.test.platform.app.InstrumentationRegistry
import com.google.gson.JsonArray
import com.google.gson.JsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class McpAppFreeformTransportTest {
    @Test
    fun sendsFreeformModeAndBoundsWhilePreservingAnimationOptions() {
        val target = InstrumentationRegistry.getInstrumentation().targetContext
        val expectedComponent = checkNotNull(target.packageManager.getLaunchIntentForPackage(target.packageName)?.component)
        val bounds = listOf(1, 2, 9, 10)
        val animations = mapOf(
            "system" to ActivityOptions.makeBasic(),
            "none" to ActivityOptions.makeCustomAnimation(target, 0, 0),
            "fade" to ActivityOptions.makeCustomAnimation(target, android.R.anim.fade_in, android.R.anim.fade_out),
            "slide" to ActivityOptions.makeCustomAnimation(target, android.R.anim.slide_in_left, android.R.anim.slide_out_right),
        )
        val animationKeys = listOf(
            "android:activity.animType",
            "android:activity.animEnterRes",
            "android:activity.animExitRes",
        )

        for ((animation, referenceOptions) in animations) {
            val context = LaunchRecorder(target)
            val args = JsonObject().apply {
                addProperty("packageName", target.packageName)
                addProperty("animation", animation)
                addProperty("boundsUnit", "px")
                add("bounds", JsonArray().apply { bounds.forEach { add(it) } })
            }

            val result = McpAppFreeform.launch(context, args)
            val intent = checkNotNull(context.intent)
            val options = checkNotNull(context.options)
            val expectedAnimation = referenceOptions.toBundle()

            assertEquals(expectedComponent, intent.component)
            assertEquals(Intent.FLAG_ACTIVITY_NEW_TASK, intent.flags)
            assertEquals(5, options.getInt("android.activity.windowingMode"))
            assertEquals(Rect(1, 2, 9, 10), launchBounds(options))
            for (key in animationKeys) {
                assertEquals("$animation: $key", expectedAnimation?.getInt(key, -1) ?: -1, options.getInt(key, -1))
            }
            assertEquals("REQUESTED", result.get("status").asString)
            assertEquals("app", result.get("backend").asString)
            assertEquals(5, result.get("requestedWindowingMode").asInt)
            assertEquals(bounds, result.getAsJsonArray("requestedBounds").map { it.asInt })
            assertEquals(animation, result.get("requestedAnimation").asString)
            assertFalse(result.get("runtimeVerified").asBoolean)
            assertTrue(result.get("actualWindowingMode").isJsonNull)
            assertTrue(result.get("actualBounds").isJsonNull)
        }
    }

    @Suppress("DEPRECATION")
    private fun launchBounds(options: Bundle): Rect? = options.getParcelable("android:activity.launchBounds")

    private class LaunchRecorder(context: Context) : ContextWrapper(context) {
        var intent: Intent? = null
        var options: Bundle? = null

        override fun startActivity(intent: Intent, options: Bundle?) {
            check(this.intent == null)
            this.intent = Intent(intent)
            this.options = options?.let(::Bundle)
        }
    }
}
