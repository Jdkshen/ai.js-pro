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

    @Test fun componentIdsUseTheSharedSafeNameContract() {
        // 手机 componentsAutoStatus retry 用 ComponentMetadata.isSafeName；MCP 必须与它同源，而不是另一套长度/首字符限制。
        for (id in listOf("_abc", "-abc", "a".repeat(81), "vendor.feature-2_test")) {
            ToolkitFileComponents.validate("file_component_download", ToolkitIo.json("id" to id))
            ToolkitFileComponents.validate("file_component_remove", ToolkitIo.json("id" to id))
        }
        for (id in listOf("", ".", ".internal", "..", "a/b", "ocr+test", "a..b", "has space")) {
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
