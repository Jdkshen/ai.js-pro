package com.jdkshen.aijspro.mcp

import com.google.gson.JsonArray
import com.google.gson.JsonObject
import com.google.gson.Gson
import org.junit.Assert.*
import org.junit.Test

class VdTreeActionsTest {
    private val gson = Gson()
    private fun json(s: String) = gson.fromJson(s, JsonObject::class.java)
    private val screen = json("""{"ok":true,"displayId":9,"width":600,"height":900}""")
    private val main = json("""{"id":1,"displayId":0,"type":1,"layer":99,"packageName":"main"}""")
    private val app = json("""{"id":7,"displayId":9,"type":1,"layer":2,"packageName":"demo"}""")
    private val other = json("""{"id":8,"displayId":10,"type":1,"layer":100,"packageName":"other"}""")
    private var windows = listOf(main, app, other)
    private val taps = mutableListOf<List<Int>>()
    private var reads = 0
    private var afterRead: () -> Unit = {}
    private var tapAllowed = true
    private val nodes = JsonArray().apply {
        add(row(0, -1, "", "[20,0][550,1000]"))
        add(row(1, 0, "设置", "[0,800][200,970]"))
    }
    private val result = json("""{"success":true,"displayId":9,"windowId":7,"packageName":"demo"}""").apply {
        add("nodes", nodes)
    }

    private fun row(id: Int, parent: Int, text: String, box: String) = JsonObject().apply {
        addProperty("nodeId", id); addProperty("parentId", parent)
        add("attributes", JsonObject().apply {
            addProperty("class", "TextView"); addProperty("text", text)
            addProperty("visible-to-user", "true"); addProperty("enabled", "true")
            addProperty("bounds", box)
        })
    }

    private val reader = pagedReader()

    private fun click() = reader.read(json("""{"text":"设置","display":"9"}"""), true)
    private fun reject(code: String, response: JsonObject = click()) {
        assertFalse(response["ok"].asBoolean)
        assertEquals(code, response["code"].asString)
        assertFalse(response["performed"].asBoolean)
        assertTrue(taps.isEmpty())
    }

    @Test fun reselectsGoneWindowForReadOnlyAndNeverRedirectsAClick() {
        var currentId = 7
        val transient = VdTreeReader({ screen }, { args ->
            if (args.has("windowsOnly")) {
                json("""{"success":true,"windows":[{"id":$currentId,"displayId":9,"type":1,"layer":2}]}""")
            } else if (currentId == 7) {
                currentId = 8
                json("""{"success":false,"code":"WINDOW_NOT_FOUND"}""")
            } else McpUiSnapshotPages().first(result.deepCopy().apply { addProperty("windowId", currentId) }, 200)
        }, { _, _, _ -> error("click retargeted") })
        val read = transient.read(JsonObject(), false)
        assertTrue(read["ok"].asBoolean)
        assertEquals(8, read["windowId"].asInt)
        currentId = 7
        reject("WINDOW_NOT_FOUND", transient.read(json("""{"text":"设置"}"""), true))
    }

    @Test fun readsOnlyTargetWindowAndClipsToParentAndDisplay() {
        val tree = reader.read(json("""{"text":"设置"}"""), false)
        assertTrue(tree["ok"].asBoolean)
        val row = tree.getAsJsonArray("nodes").single().asJsonObject
        assertEquals("[20,800,180,100]", row["bounds"].toString())
        assertTrue(click()["performed"].asBoolean)
        assertEquals(listOf(listOf(110, 850, 9)), taps)
    }

    @Test fun filteredAndLimitedOutputIsNotASelectionShortcut() {
        nodes.add(row(2, 0, "设置", "[100,20][180,60]"))
        val tree = reader.read(json("""{"text":"设置","maxNodes":1,"withBounds":false}"""), false)
        assertTrue(tree["truncated"].asBoolean)
        assertTrue(tree["outputLimited"].asBoolean)
        assertFalse(tree["snapshotTruncated"].asBoolean)
        assertEquals(3, tree["snapshotNodeCount"].asInt)
        assertEquals(3, tree["visibleCount"].asInt)
        assertEquals(2, tree["matchedCount"].asInt)
        assertEquals(1, tree["count"].asInt)
        assertFalse(tree.getAsJsonArray("nodes").single().asJsonObject.has("bounds"))
        reject("VD_NODE_AMBIGUOUS")
    }

    @Test fun neverUsesMainOrAnotherDisplayAsFallback() {
        windows = listOf(main, other)
        val tree = reader.read(JsonObject(), false)
        assertTrue(tree["ok"].asBoolean)
        assertEquals("no-node", tree["reason"].asString)
        assertEquals("vdshot+OCR", tree["fallback"].asString)
        assertEquals(0, tree.getAsJsonArray("nodes").size())
        reject("VD_NODE_NOT_FOUND")
        assertEquals(0, reads)
    }

    @Test fun rejectsWrongScreenAndInvalidSelectorsBeforeAccess() {
        reject("VD_DISPLAY_MISMATCH", reader.read(json("""{"text":"设置","display":8}"""), true))
        for (args in listOf("{}", """{"text":" "}""", """{"text":"设置","display":0}""",
            """{"text":"设置","display":9.1}""", """{"text":"设置","maxNodes":0}""")) {
            reject("INVALID_ARGUMENT", reader.read(json(args), true))
        }
        screen.addProperty("displayId", 0)
        reject("VD_NOT_RUNNING")
        assertEquals(0, reads)
    }

    @Test fun incompleteSnapshotNeverProvesUniqueMatch() {
        result.addProperty("truncated", true)
        reject("VD_TREE_TRUNCATED")
        result.addProperty("success", false)
        result.addProperty("code", "WINDOW_SERVICE_UNAVAILABLE")
        reject("WINDOW_SERVICE_UNAVAILABLE")
    }

    @Test fun hiddenOffscreenDisabledAndPrivateTargetsCannotBeTapped() {
        val attrs = nodes[1].asJsonObject.getAsJsonObject("attributes")
        attrs.addProperty("enabled", false)
        reject("VD_NODE_DISABLED")
        attrs.addProperty("enabled", true)
        attrs.addProperty("visible-to-user", false)
        reject("VD_NODE_NOT_FOUND")
        attrs.addProperty("visible-to-user", true)
        attrs.addProperty("password", true)
        attrs.addProperty("content-desc", "secret")
        val text = reader.read(JsonObject(), false).toString()
        assertFalse(text.contains("设置") || text.contains("secret"))
        reject("VD_NODE_NOT_FOUND")
        attrs.addProperty("password", false)
        attrs.addProperty("bounds", "[0,-60][400,-20]")
        reject("VD_NODE_NOT_FOUND")
    }

    @Test fun rejectsLayoutMovementAndScreenChanges() {
        afterRead = { nodes[1].asJsonObject.getAsJsonObject("attributes").addProperty("bounds", "[100,20][150,60]") }
        reject("VD_NODE_CHANGED")
        afterRead = { screen.addProperty("width", 960) }
        reject("VD_DISPLAY_CHANGED")
    }

    @Test fun refusesOccludingWindowsAndStaleWindowHandles() {
        windows = listOf(app, json("""{"id":3,"displayId":9,"type":2,"layer":4}"""))
        reject("VD_WINDOW_OCCLUDED")
        windows = listOf(app)
        afterRead = { windows = listOf(main) }
        reject("VD_WINDOW_CHANGED")
    }

    @Test fun emptySurfaceHierarchyOffersOcrWithoutTapping() {
        val attrs = nodes[1].asJsonObject.getAsJsonObject("attributes")
        attrs.addProperty("class", "android.view.SurfaceView")
        attrs.addProperty("text", "")
        val response = reader.read(JsonObject(), false)
        assertEquals("no-node", response["reason"].asString)
        assertTrue(response["ok"].asBoolean)
        reject("VD_NODE_NOT_FOUND")
    }

    @Test fun descriptionCanIdentifyUniqueVisibleControl() {
        val attrs = nodes[1].asJsonObject.getAsJsonObject("attributes")
        attrs.addProperty("text", "")
        attrs.addProperty("content-desc", "设置")
        assertTrue(click()["performed"].asBoolean)
        assertEquals(listOf(listOf(110, 850, 9)), taps)
    }

    @Test fun propagatesFailedTap() {
        tapAllowed = false
        val response = click()
        assertFalse(response["ok"].asBoolean)
        assertFalse(response["performed"].asBoolean)
        assertEquals(1, taps.size)
    }

    private val offsets = mutableListOf<Int>()

    private fun longFeed(duplicate: Boolean = false) {
        if (!duplicate) nodes[1].asJsonObject.getAsJsonObject("attributes").addProperty("text", "首页")
        for (i in 2..198) nodes.add(row(i, 0, "", "[20,0][50,20]"))
        // The parent ends page one. Its child on page two extends past both parent and display.
        nodes.add(row(199, 0, "", "[40,700][170,1000]"))
        nodes.add(row(200, 199, "设置", "[0,800][200,970]"))
    }

    private fun pagedReader(changePage: (JsonObject) -> Unit = {}): VdTreeReader {
        val pages = McpUiSnapshotPages()
        return VdTreeReader({ screen }, { args ->
            if (args.has("windowsOnly")) {
                JsonObject().apply {
                    addProperty("success", true)
                    add("windows", JsonArray().apply { windows.forEach { add(it) } })
                }
            } else {
                val page = if (args.has("cursor")) {
                    assertEquals(setOf("cursor"), args.keySet())
                    pages.next(args["cursor"].asString)
                } else {
                    assertEquals(9, args["displayId"].asInt)
                    assertEquals(7, args["windowId"].asInt)
                    assertEquals("demo", args["packageName"].asString)
                    assertEquals(200, args["pageSize"].asInt)
                    assertEquals(262144, args["maxBytes"].asInt)
                    assertEquals(128, args["maxDepth"].asInt)
                    assertEquals(4000, args["timeoutMillis"].asInt)
                    reads++
                    if (!result["success"].asBoolean) result
                    else pages.first(result, args["pageSize"].asInt, args["maxBytes"].asInt).also { afterRead() }
                }
                page["pageOffset"]?.let { offsets.add(it.asInt) }
                changePage(page)
                page
            }
        }, { x, y, display ->
            taps.add(listOf(x, y, display))
            JsonObject().apply { addProperty("ok", tapAllowed) }
        })
    }

    private fun setting(target: VdTreeReader, click: Boolean = true) =
        target.read(json("""{"text":"设置","maxNodes":1}"""), click)

    @Test fun retainsParentClippingAcrossPagesAndRechecksTheEntireTreeBeforeTapping() {
        longFeed()
        val target = pagedReader()
        val tree = setting(target, click = false)
        assertTrue(tree["ok"].asBoolean)
        assertFalse(tree["truncated"].asBoolean)
        val child = tree.getAsJsonArray("nodes").single().asJsonObject
        assertEquals(199, child["parent"].asInt)
        assertEquals("[40,800,130,100]", child["bounds"].toString())
        assertTrue(setting(target)["performed"].asBoolean)
        assertEquals(listOf(0, 200, 0, 200, 0, 200), offsets)
        assertEquals(listOf(listOf(105, 850, 9)), taps)
    }

    @Test fun duplicateOnLaterPagePreventsTapEvenWithOneOutputRow() {
        longFeed(duplicate = true)
        reject("VD_NODE_AMBIGUOUS", setting(pagedReader()))
        assertEquals(listOf(0, 200), offsets)
    }

    @Test fun byteBudgetCanSplitALayoutBeforeTheNodeLimit() {
        val text = "长".repeat(600)
        nodes[1].asJsonObject.getAsJsonObject("attributes").addProperty("text", "首页")
        for (i in 2..170) nodes.add(row(i, 0, text, "[20,0][50,20]"))
        nodes.add(row(171, 0, "设置", "[0,800][200,970]"))
        assertTrue(setting(pagedReader())["performed"].asBoolean)
        assertEquals(4, offsets.size)
        assertTrue(offsets[1] in 1..170)
        assertEquals(offsets.take(2), offsets.takeLast(2))
        assertEquals(listOf(listOf(110, 850, 9)), taps)
    }

    @Test fun genuineSnapshotTruncationIsNotClearedByReachingTheFinalPage() {
        longFeed()
        result.addProperty("truncated", true)
        result.addProperty("truncationReason", "maxNodes")
        val partial = setting(pagedReader(), click = false)
        assertTrue(partial["snapshotTruncated"].asBoolean)
        assertFalse(partial["outputLimited"].asBoolean)
        assertEquals("maxNodes", partial["snapshotTruncationReason"].asString)
        reject("VD_TREE_TRUNCATED", setting(pagedReader()))
    }

    @Test fun damagedContinuationNeverProvesUniqueness() {
        longFeed()
        for (key in listOf("snapshotId", "snapshotNodeCount", "pageOffset", "nodeCount")) {
            val target = pagedReader { page ->
                if (page["pageOffset"].asInt > 0) {
                    if (key == "snapshotId") page.addProperty(key, "unrelated")
                    else page.addProperty(key, page[key].asInt + 1)
                }
            }
            reject("VD_TREE_INCOMPLETE", setting(target))
        }
    }

    @Test fun missingTailOrReplayedNodeCannotHideADuplicate() {
        longFeed(duplicate = true)
        reject("VD_TREE_INCOMPLETE", setting(pagedReader { page ->
            page.remove("nextCursor")
            page.addProperty("hasMore", false)
        }))
        reject("VD_TREE_INCOMPLETE", setting(pagedReader { page ->
            if (page["pageOffset"].asInt > 0) page.getAsJsonArray("nodes")[0].asJsonObject.addProperty("nodeId", 0)
        }))
    }

    @Test fun replacementWindowOnTheSecondReadStopsTheTap() {
        longFeed()
        val target = pagedReader { page ->
            if (reads == 2 && page["pageOffset"].asInt > 0) page.addProperty("windowId", 8)
        }
        reject("VD_WINDOW_CHANGED", setting(target))
        assertEquals(listOf(0, 200, 0, 200), offsets)
    }
}
