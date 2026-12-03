package com.jdkshen.aijspro.mcp

import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Assert.assertFalse
import org.junit.Test

class ToolkitFileComponentsTest {
    @Test fun removeIsDiscoverableMutatingAndRequiresSafeId() {
        ToolkitFileComponents.validate("file_component_remove", ToolkitIo.json("id" to "own-test"))
        val tool=ToolkitFileComponents.definitions().single { it.asJsonObject["name"].asString=="file_component_remove" }.asJsonObject
        assertFalse(tool.getAsJsonObject("annotations")["readOnlyHint"].asBoolean)
        assertTrue(tool["description"].asString.contains("COMPONENT_IN_USE"))
        assertThrows(IllegalArgumentException::class.java) {
            ToolkitFileComponents.validate("file_component_remove",ToolkitIo.json("id" to "../ocr"))
        }
        assertThrows(IllegalArgumentException::class.java) {
            ToolkitFileComponents.validate("file_component_remove",ToolkitIo.json("path" to "/storage/emulated/0/脚本"))
        }
    }
    @Test fun downloadRejectsIdsTheStoreCannotUse() {
        ToolkitFileComponents.validate("file_component_download", ToolkitIo.json("id" to "ocr"))
        for (id in listOf("ocr+test", "../ocr", "ocr..old", "", "/ocr")) {
            assertThrows(IllegalArgumentException::class.java) {
                ToolkitFileComponents.validate("file_component_download", ToolkitIo.json("id" to id))
            }
        }
    }

    @Test fun badInstallOptionsAreRejectedBeforeStartingAJob() {
        assertThrows(IllegalArgumentException::class.java) {
            ToolkitFileComponents.validate("file_component_install", ToolkitIo.json("path" to "a.zip", "timeoutSeconds" to 1801))
        }
        assertThrows(IllegalArgumentException::class.java) {
            ToolkitFileComponents.validate("file_component_install", ToolkitIo.json("path" to "a.zip", "background" to "false"))
        }
    }
}
