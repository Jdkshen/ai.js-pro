package com.jdkshen.aijspro.vd

import org.junit.Assert.*
import org.junit.Test

class VdGameLimitTest {
    private val pkg = "com.example.game"
    private val empty = "No intervention found for package $pkg"
    private val thirty = "[Name:$pkg Modes: {4=[Game Mode:4,Scaling:-1.0,Use Angle:false,Fps:30,Loading Boost Duration:-1]}]"
    private var profile = empty
    private var mode = "standard"
    private var owned = false
    private var commands = mutableListOf<String>()
    private var loseAck = false
    private var ignored = false

    private fun request(action: String) = VdGameLimit.policy(pkg, 0, action, owned, { owned = it }) { cmd ->
        when (cmd) {
            "cmd game list-modes $pkg" -> "$pkg current mode: $mode, available game modes: [standard,custom]"
            "cmd game list-configs $pkg" -> "$pkg interventions: \n $profile"
            "cmd game set --user 0 --fps 30 $pkg" -> {
                assertTrue(owned)
                commands.add(cmd)
                if (!ignored) {
                    mode = "custom"
                    profile = thirty
                }
                if (loseAck) throw IllegalStateException("timeout")
                "OK"
            }
            "cmd game reset --user 0 $pkg" -> {
                assertTrue(owned)
                commands.add(cmd)
                if (!ignored) {
                    mode = "standard"
                    profile = empty
                }
                ""
            }
            else -> throw AssertionError(cmd)
        }
    }

    @Test fun readOnlyUntilConfirmedAndRestoreVerified() {
        assertTrue(request("status").getBoolean("supported"))
        assertTrue(commands.isEmpty())
        assertTrue(request("enable").getBoolean("enabled"))
        assertTrue(request("status").getBoolean("enabled"))
        assertEquals(1, commands.size)
        assertFalse(request("restore").getBoolean("enabled"))
        assertFalse(owned)
        assertEquals(2, commands.size)
        assertFalse(request("restore").getBoolean("enabled"))
        assertEquals(2, commands.size)
    }

    @Test fun systemOrForeignProfileIsNeverResetOrReplaced() {
        profile = thirty
        mode = "custom"
        assertFalse(request("restore").getBoolean("supported"))
        assertFalse(request("enable").getBoolean("supported"))
        owned = true
        profile = thirty.replace("Fps:30", "Fps:45")
        assertFalse(request("restore").getBoolean("supported"))
        profile = thirty.replace("Scaling:-1.0", "Scaling:0.75")
        assertFalse(request("restore").getBoolean("supported"))
        assertTrue(commands.isEmpty())
    }

    @Test fun acknowledgementLossLeavesRecoveryAvailable() {
        loseAck = true
        assertTrue(runCatching { request("enable") }.isFailure)
        assertTrue(owned)
        assertTrue(request("status").getBoolean("enabled"))
        ignored = true
        assertFalse(request("restore").getBoolean("ok"))
        assertTrue(owned)
        ignored = false
        assertTrue(request("restore").getBoolean("ok"))
        assertFalse(owned)
    }

    @Test fun ignoresUnappliedRequestAndInvalidArguments() {
        ignored = true
        assertFalse(request("enable").getBoolean("ok"))
        assertFalse(owned)
        assertFalse(request("unknown").getBoolean("ok"))
        var executed = false
        assertTrue(runCatching {
            VdGameLimit.policy("x y", 0, "enable", false, {}) { executed = true; "" }
        }.isFailure)
        assertFalse(executed)
    }
}
