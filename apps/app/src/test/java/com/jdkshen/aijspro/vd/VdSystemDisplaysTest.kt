package com.jdkshen.aijspro.vd

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import com.jdkshen.aijspro.vd.VdSystemDisplays.Screen

class VdSystemDisplaysTest {
    private val main = Screen(0, "phone", 1080, 2400)
    private val stale = Screen(19, "vd2", 720, 1591)
    private val second = Screen(24, "vd2-2", 720, 1591)

    @Test fun distinguishesSameNameUnrelatedDisplayAndActiveSiblings() {
        val check = VdSystemDisplays.reconcile(mapOf(1 to 35, 2 to 24),
            listOf(main, second, stale, stale.copy(id = 35), stale.copy(id = 27),
                stale.copy(id = 91, name = "vd2-backup")))
        assertTrue(check.verified)
        assertEquals(listOf(19, 27), check.residuals.map { it.id })
        assertEquals(2, check.json()["residuals"].asJsonArray.size())
    }

    @Test fun stopRequiresOriginalIdGoneEvenWhenServiceIsEmpty() {
        val result = VdSystemDisplays.reconcile(mapOf(2 to 24), listOf(main, stale, second))
        assertNotNull(result.stopError(1, 19))
        assertNotNull(result.stopError(1, -1))
        assertNull(result.stopError(1, 38))
        assertNull(result.stopError(3, -1))
        val renamed = VdSystemDisplays.reconcile(emptyMap(), listOf(main, stale.copy(name = "renamed")))
        assertNotNull(renamed.stopError(1, 19))
    }

    @Test fun missingPrimaryOrMismatchedServiceIsNotAValidEmptyResult() {
        assertFalse(VdSystemDisplays.reconcile(emptyMap(), emptyList()).verified)
        assertFalse(VdSystemDisplays.reconcile(mapOf(1 to 24), listOf(main, second)).verified)
        assertNull(VdSystemDisplays.reconcile(emptyMap(), listOf(main)).stopError(1, -1))
    }

    @Test fun acceptsOnlyCompleteAndUniqueServiceRecords() {
        assertTrue(VdLegacyServices.parse("END").isEmpty())
        assertEquals(listOf(21, 52), VdLegacyServices.parse("OLD 52 700\nOLD 21 20\nEND\n").map { it.pid })
        for (bad in listOf("OLD 3 29", "UNKNOWN\nEND", "OLD 3 4\nOLD 3 45\nEND",
            "OLD 0 1\nEND", "OLD -1 9\nEND", "OLD 12 xyz\nEND", "OLD 8 0\nEND", ""))
            assertTrue(bad, runCatching { VdLegacyServices.parse(bad) }.isFailure)
    }

    @Test fun rejectsStaleOrUnconfirmedCleanup() {
        val services = VdLegacyServices.parse("OLD 44 583\nEND")
        val row = JSONObject().put("pid", 44).put("startTicks", "583")
        val args = JSONObject().put("displayIds", JSONArray().put(19))
            .put("legacyServices", JSONArray().put(row))
        fun rejected() = assertTrue(runCatching { VdLegacyServices.confirm(args, listOf(19), services) }.isFailure)
        rejected()
        args.put("confirm", true)
        VdLegacyServices.confirm(args, listOf(19), services)
        row.put("startTicks", "584")
        rejected()
        row.put("startTicks", "583").put("pid", "44")
        rejected()
        row.put("pid", 44)
        args.put("displayIds", JSONArray().put(20))
        rejected()
        args.put("displayIds", JSONArray().put(19).put(19))
        rejected()
    }

    @Test fun sameNameForeignScreenIsNotAResidualWithoutOwnershipEvidence() {
        val foreign = Screen(51, "vd2", 1, 1)
        val clean = VdSystemDisplays.reconcile(emptyMap(), listOf(main, foreign), owned = emptySet())
        assertTrue(clean.verified)
        assertTrue(clean.residuals.isEmpty())
        assertNull(clean.stopError(1, -1))
        assertNull(clean.stopError(2, -1))
        // A same-name display while slot 2 is active is still foreign, not a residual.
        val busy = VdSystemDisplays.reconcile(mapOf(2 to 24), listOf(main, foreign, second), owned = setOf(24))
        assertEquals(emptyList<Screen>(), busy.residuals)
        // An owned residual is still reported and still blocks the idle stop.
        val mine = VdSystemDisplays.reconcile(emptyMap(), listOf(main, stale, foreign), owned = setOf(19))
        assertEquals(listOf(19), mine.residuals.map { it.id })
        assertNotNull(mine.stopError(1, -1))
        assertNotNull(mine.stopError(1, 19))
        assertNull(mine.stopError(2, -1))
    }

    @Test fun ownershipOnlyRecordsIdsReportedActiveForTheirSlotAndStillListed() {
        assertEquals(setOf(24), VdSystemDisplays.ownership(emptySet(), mapOf(2 to 24), listOf(main, second, stale)))
        assertEquals(emptySet<Int>(), VdSystemDisplays.ownership(emptySet(), emptyMap(), listOf(main, stale)))
        assertEquals(emptySet<Int>(), VdSystemDisplays.ownership(setOf(19), emptyMap(), listOf(main, second)))
        assertEquals(emptySet<Int>(), VdSystemDisplays.ownership(emptySet(), mapOf(2 to 24), listOf(main, stale)))
        val next = VdSystemDisplays.ownership(setOf(19), mapOf(2 to 24),
            listOf(main, stale, second, Screen(52, "vd2-3", 1, 1)))
        assertEquals(setOf(19, 24), next)
        // An incomplete listing without the default display never wipes the ledger.
        assertEquals(setOf(19), VdSystemDisplays.ownership(setOf(19), emptyMap(), emptyList()))
    }
}
