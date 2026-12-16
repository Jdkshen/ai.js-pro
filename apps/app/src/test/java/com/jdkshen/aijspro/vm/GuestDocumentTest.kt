package com.jdkshen.aijspro.vm

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class GuestDocumentTest {
    @Test fun pullRequiresAnActualFilename() {
        assertEquals("记录.txt", GuestDocument.documentTitle("pull", "记录.txt"))
        for (name in listOf("", "../文件", "a\\b")) {
            assertTrue(runCatching { GuestDocument.documentTitle("pull", name) }.isFailure)
        }
    }
}
