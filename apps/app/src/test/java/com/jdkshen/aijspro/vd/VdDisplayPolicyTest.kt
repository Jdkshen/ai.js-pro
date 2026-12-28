package com.jdkshen.aijspro.vd

import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Test

class VdDisplayPolicyTest {
    private val attempts = mutableListOf<Int>()
    private val result = Any()

    @Test fun withoutPermissionOnlyCreatesAnOrdinaryDisplay() {
        assertSame(result, VdDisplayPolicy.create(3, 0, 48) { attempts.add(it); result })
        assertEquals(listOf(3), attempts)
    }

    @Test fun onlyRequestTheCompleteFocusPolicy() {
        assertEquals(0, VdDisplayPolicy.focusFlags(16, 0))
        assertEquals(0, VdDisplayPolicy.focusFlags(0, 32))
        assertEquals(48, VdDisplayPolicy.focusFlags(16, 32))
        assertSame(result, VdDisplayPolicy.create(3, 8, 48) { attempts.add(it); result })
        assertEquals(listOf(59), attempts)
    }

    @Test fun rejectedFocusPreservesTrustedDisplayBeforeOrdinaryFallback() {
        for (error in listOf(SecurityException(), IllegalArgumentException(), null)) {
            attempts.clear()
            val display = VdDisplayPolicy.create(3, 8, 48) {
                attempts.add(it)
                if (it == 11) result else if (error != null) throw error else null
            }
            assertSame(result, display)
            assertEquals(listOf(59, 11), attempts)
        }
        attempts.clear()
        assertSame(result, VdDisplayPolicy.create(3, 8, 48) {
            attempts.add(it)
            if (it == 3) result else null
        })
        assertEquals(listOf(59, 11, 3), attempts)
    }

    @Test fun acceptsFirstDisplayWithoutRecreatingIt() {
        assertSame(result, VdDisplayPolicy.create(3, 8, 0) { attempts.add(it); result })
        assertEquals(listOf(11), attempts)
    }

    @Test fun vendorRejectionOrNullRetriesOnceWithOriginalFlags() {
        for (error in listOf(SecurityException(), IllegalArgumentException(), null)) {
            attempts.clear()
            val display = VdDisplayPolicy.create(3, 8, 0) {
                attempts.add(it)
                if (it == 3) result else if (error != null) throw error else null
            }
            assertSame(result, display)
            assertEquals(listOf(11, 3), attempts)
        }
    }

    @Test fun failuresUnrelatedToPolicyAreNotRetried() {
        assertThrows(IllegalStateException::class.java) {
            VdDisplayPolicy.create<Any>(3, 8, 0) { attempts.add(it); error("surface closed") }
        }
        assertEquals(listOf(11), attempts)
    }
}
