package com.jdkshen.aijspro.autojs.build

import com.stardust.autojs.components.ComponentInstaller
import com.stardust.autojs.components.ComponentBundledInstaller
import com.stardust.autojs.components.ComponentMetadata
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException
import java.security.MessageDigest
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream

class FileComponentPackagingTest {
    @get:Rule val temp = TemporaryFolder()

    private fun project(name: String, json: String, script: String = "console.log('hello');"): File =
        temp.newFolder(name).apply {
            File(this, "project.json").writeText(json)
            File(this, "main.js").writeText(script)
        }

    @Test fun explicitDependenciesAndExplicitEmptyOverrideStaticReferences() {
        assertEquals(setOf("xiangqi"), FileComponentPackaging.requestedIds(project("explicit", "{\"components\":[\"com.jdkshen.xiangqi.plugin\"]}")))
        assertEquals(emptySet<String>(), FileComponentPackaging.requestedIds(project("empty", "{\"components\":[]}", "var x = require('ocr');")))
    }

    @Test fun buildPlanIgnoresDormantFilesAndPreservesExplicitConfiguration() {
        val p = project("entry-plan", """{"plugins":{"org.autojs.plugin.ffmpeg":{}}}""", "require('./lib');")
        File(p, "lib.js").writeText("plugins.load('xiangqi')")
        File(p, "unused.js").writeText("require('ocr')")
        val plan = ScriptBuildDependencies.analyze(p, "main.js")
        assertEquals(setOf("ffmpeg", "xiangqi"), FileComponentPackaging.select(p, plan).ids)
        File(p, "project.json").writeText("""{"components":["ocr"]}""")
        assertEquals(setOf("ocr"), FileComponentPackaging.select(p, plan).ids)
        File(p, "project.json").writeText("""{"components":[]}""")
        assertTrue(FileComponentPackaging.select(p, plan).ids.isEmpty())
    }

    @Test fun staticReferencesInferOnlyTheRequiredKnownComponents() {
        assertEquals(setOf("ocr", "xiangqi"), FileComponentPackaging.requestedIds(
            project("inferred", "{}", "var o = require('ocr'); var c = plugins.load('com.jdkshen.xiangqi.plugin');")))
        assertEquals(emptySet<String>(), FileComponentPackaging.requestedIds(project("plain", "{}")))
    }

    @Test fun ffmpegFullPackageOrShortNameSelectJustTheMediaComponent() {
        assertEquals(setOf("ffmpeg"), FileComponentPackaging.requestedIds(
            project("media-full", "{}", "const pkg='org.autojs.plugin.ffmpeg'; plugins.load(pkg);")))
        assertEquals(setOf("ffmpeg"), FileComponentPackaging.requestedIds(
            project("media-short", "{}", "\$plugins.load('ffmpeg');")))
        assertEquals(setOf("ffmpeg"), FileComponentPackaging.requestedIds(
            project("media-declared", "{\"plugins\":{\"org.autojs.plugin.ffmpeg\":true}}")))
        assertTrue(FileComponentPackaging.requestedIds(
            project("media-other", "{}", "plugins.load('org.autojs.plugin.ffmpeg.extra');")).isEmpty())
        assertTrue(FileComponentPackaging.requestedIds(
            project("media-external", "{\"components\":[]}", "plugins.load('org.autojs.plugin.ffmpeg');")).isEmpty())
    }

    @Test fun singleFilePackagingReadsOnlyThatScriptWithoutAdoptingTheParentProject() {
        val parent = project("single-file-parent", "{\"components\":[]}", "plugins.load('xiangqi');")
        val source = File(parent, "standalone.js").apply { writeText("var detector = require('ocr');") }
        assertEquals(setOf("ocr"), FileComponentPackaging.requestedIds(source))
        val workspace = temp.newFolder("single-file-work")
        val staged = FileComponentPackaging.stage(installFixture("single-file-root"), source, workspace)
        assertEquals("ocr", staged.getJSONArray("components").getJSONObject(0).getString("id"))
        assertTrue(File(workspace, "assets/aijs-components/ocr.zip").isFile)
        assertFalse(File(workspace, "assets/aijs-components/xiangqi.zip").exists())
    }

    @Test fun shorthandReferencesRequireAPluginReceiver() {
        val references = project("plugin-receivers", "{}",
            "plugins . load ( 'xiangqi' ); \$plugins.load(\"apkbuilder\");")
        assertEquals(setOf("xiangqi", "apkbuilder"), FileComponentPackaging.requestedIds(references))
        val unrelated = project("ordinary-loaders", "{}",
            "imageLoader.load('ocr'); cache.load('xiangqi'); myplugins.load('apkbuilder');")
        assertEquals(emptySet<String>(), FileComponentPackaging.requestedIds(unrelated))
    }

    @Test fun generatedAndDependencyDirectoriesDoNotInjectProjectComponents() {
        val p = project("ignored-source", "{}")
        for (directory in listOf("node_modules", "build", ".cache", "APK输出")) {
            File(p, "$directory/child").mkdirs()
            File(p, "$directory/child/generated.js").writeText("plugins.load('xiangqi');")
        }
        File(p, "src").mkdirs()
        File(p, "src/feature.mjs").writeText("require('ocr');")
        assertEquals(setOf("ocr"), FileComponentPackaging.requestedIds(p))
    }

    @Test fun explicitEmptyDependencyListDoesNotCreateAnyBundledComponentAssets() {
        val workspace = temp.newFolder("explicit-empty-work")
        val result = FileComponentPackaging.stage(temp.newFolder("explicit-empty-root"),
            project("explicit-empty-project", "{\"components\":[]}", "require('ocr');"), workspace)
        assertEquals(0, result.getJSONArray("components").length())
        assertTrue(result.getBoolean("inferenceComplete"))
        assertFalse(File(workspace, "assets/aijs-components").exists())
    }

    @Test fun removalFlagWinsAndInvalidDependencyShapeFailsClearly() {
        assertEquals(emptySet<String>(), FileComponentPackaging.requestedIds(
            project("removed", "{\"components\":[\"ocr\"],\"optimization\":{\"removeOcr\":true}}")))
        for ((name,json) in listOf("bad-shape" to "{\"components\":{\"ocr\":true}}", "bad-id" to "{\"components\":[\"../outside\"]}")) {
            try { FileComponentPackaging.requestedIds(project(name, json)); fail("must reject $json") }
            catch (expected: java.io.IOException) { assertTrue(expected.message!!.isNotBlank()) }
        }
    }

    @Test fun largeSourceDoesNotBreakOrdinaryPackagingAndReportsIncompleteInference() {
        val p = project("large", "{}", "//" + "x".repeat(4 * 1024 * 1024))
        val result = FileComponentPackaging.stage(temp.newFolder("large-root"), p, temp.newFolder("large-work"))
        assertFalse(result.getBoolean("inferenceComplete"))
        assertEquals(0,result.getJSONArray("components").length())
    }

    @Test fun verifiedPayloadCanBeInstalledIntoAnIndependentPrivateRootWithoutTheOriginalRoot() {
        val root = installFixture("source-root")
        val p = project("export", "{\"components\":[\"ocr\"]}")
        val workspace = temp.newFolder("export-work")
        val result = FileComponentPackaging.stage(root, p, workspace)
        val zip = File(workspace, "assets/aijs-components/ocr.zip")
        assertEquals(FileComponentPackaging.sha256(zip),result.getJSONArray("components").getJSONObject(0).getString("sha256"))
        ZipFile(zip).use { archive ->
            assertNotNull(archive.getEntry("component.json"))
            assertNotNull(archive.getEntry("assets/model.txt"))
            assertNull(archive.getEntry("READY"))
            assertNull(archive.getEntry(".archive-sha256"))
            assertNull(archive.getEntry(".installed-files.json"))
        }
        val independent = temp.newFolder("independent-app-files-components")
        val installed = ComponentInstaller.install(independent,zip,"ocr",false,"arm64-v8a")
        assertEquals("1.0.0",installed.descriptor.version())
        assertEquals("fixture-model",File(installed.descriptor.versionDir(),"assets/model.txt").readText())
        assertFalse(installed.descriptor.versionDir().canonicalPath.startsWith(root.canonicalPath))
    }

    @Test fun stagedManifestAndZipRestoreThroughTheActualBundledInstallerWithoutTheOriginalRoot() {
        val sourceRoot = installFixture("bundled-source-root")
        val workspace = temp.newFolder("bundled-work")
        val staged = FileComponentPackaging.stage(sourceRoot,
            project("bundled-project", "{\"components\":[\"ocr\"]}"), workspace)
        val assetRoot = File(workspace, "assets")
        val diskManifest = JSONObject(File(assetRoot, ComponentBundledInstaller.MANIFEST_ASSET).readText())
        assertEquals(staged.getJSONArray("components").toString(), diskManifest.getJSONArray("components").toString())
        assertTrue(sourceRoot.deleteRecursively())
        val opens = mutableListOf<String>()
        val restoredRoot = temp.newFolder("bundled-independent-root")
        val cache = temp.newFolder("bundled-independent-cache")
        val source = ComponentBundledInstaller.Source { asset ->
            opens.add(asset)
            File(assetRoot, asset).inputStream()
        }
        val core = ComponentBundledInstaller.Core(restoredRoot, cache, source, "arm64-v8a")
        val restored = core.ensureDeclared("ocr")
        assertNotNull(restored)
        assertEquals("fixture-model", File(restored.versionDir(), "assets/model.txt").readText())
        assertEquals(listOf("aijs-components/manifest.json", "aijs-components/ocr.zip"), opens)
        assertNotNull(core.ensureDeclared("ocr"))
        assertEquals(2, opens.size)
        assertTrue(cache.listFiles()!!.isEmpty())
        assertNull(core.ensureDeclared("xiangqi"))
    }

    @Test fun modifiedInstalledPayloadCannotProduceASignedLookingBundle() {
        val root = installFixture("tamper-root")
        File(root,"ocr/1.0.0/assets/model.txt").writeText("tampered")
        try {
            FileComponentPackaging.stage(root,project("tamper-project","{\"components\":[\"ocr\"]}"),temp.newFolder("tamper-work"))
            fail("must reject modified component")
        } catch (expected: java.io.IOException) { assertTrue(expected.message!!.contains("SHA")) }
    }

    @Test fun changingPayloadAndItsManifestHashTogetherStillFailsTheOriginalInstallReceipt() {
        val root = installFixture("joint-tamper-root")
        val directory = File(root, "ocr/1.0.0")
        val model = File(directory, "assets/model.txt").apply { writeText("self-consistent-tamper") }
        val manifestFile = File(directory, "component.json")
        val manifest = JSONObject(manifestFile.readText())
        manifest.getJSONObject("files").put("assets/model.txt", FileComponentPackaging.sha256(model))
        manifestFile.writeText(manifest.toString())
        // Both new declarations match the new payload. Only the original install receipt detects this change.
        assertEquals(2, ComponentInstaller.verifyHashes(directory, ComponentMetadata.read(directory).files()))
        expectIOException("SHA") {
            FileComponentPackaging.stage(root, project("joint-tamper-project", "{\"components\":[\"ocr\"]}"),
                temp.newFolder("joint-tamper-work"))
        }
    }

    @Test fun changingOnlyTheManifestStillFailsExportIntegrity() {
        val root = installFixture("manifest-tamper-root")
        val manifestFile = File(root, "ocr/1.0.0/component.json")
        manifestFile.writeText(JSONObject(manifestFile.readText()).put("notes", "changed-after-install").toString())
        expectIOException("SHA") {
            FileComponentPackaging.stage(root, project("manifest-tamper-project", "{\"components\":[\"ocr\"]}"),
                temp.newFolder("manifest-tamper-work"))
        }
    }

    @Test fun missingInstallReceiptCannotBeReplacedBySelfDeclaredPayloadHashes() {
        val root = installFixture("missing-receipt-root")
        assertTrue(File(root, "ocr/1.0.0/.installed-files.json").delete())
        expectIOException("收据") {
            FileComponentPackaging.stage(root, project("missing-receipt-project", "{\"components\":[\"ocr\"]}"),
                temp.newFolder("missing-receipt-work"))
        }
    }

    @Test fun installedOnlySdkVersionsAreRejectedWhileFileAwareSdkVersionsCanBeExported() {
        for ((id, oldCode, newCode) in listOf(Triple("apkbuilder", 3, 4), Triple("xiangqi", 7, 8))) {
            val p = project("$id-version-project", "{\"components\":[\"$id\"]}")
            expectIOException("versionCode >= $newCode") {
                FileComponentPackaging.stage(installFixture("$id-old-root", id, oldCode), p,
                    temp.newFolder("$id-old-work"))
            }
            val staged = FileComponentPackaging.stage(installFixture("$id-new-root", id, newCode), p,
                temp.newFolder("$id-new-work"))
            assertEquals(newCode, staged.getJSONArray("components").getJSONObject(0).getInt("versionCode"))
        }
    }

    @Test fun archiveSizeUsesTheSameInclusiveLimitAsTheBundledRestorer() {
        FileComponentPackaging.checkArchiveSize(1)
        FileComponentPackaging.checkArchiveSize(ComponentBundledInstaller.MAX_ARCHIVE_BYTES)
        for (bytes in listOf(-1L, 0L, ComponentBundledInstaller.MAX_ARCHIVE_BYTES + 1, Long.MAX_VALUE)) {
            expectIOException("大小限制") { FileComponentPackaging.checkArchiveSize(bytes) }
        }
    }

    @Test fun nativeComponentRequiresAnUnambiguousMatchingProducedAbi() {
        val root = installFixture("native-component-root", nativeAbi = "arm64-v8a")
        val p = project("native-component-project", "{\"components\":[\"ocr\"]}")
        for ((name, abis) in listOf("missing" to emptyList(), "wrong" to listOf("armeabi-v7a"),
            "mixed" to listOf("arm64-v8a", "armeabi-v7a"))) {
            val workspace = temp.newFolder("native-$name-work")
            val staged = FileComponentPackaging.stage(root, p, workspace)
            abis.forEach { writeHostLibrary(workspace, it) }
            expectIOException("arm64-v8a") { FileComponentPackaging.verifyProducedAbis(workspace, staged) }
        }
        val matching = temp.newFolder("native-matching-work")
        val staged = FileComponentPackaging.stage(root, p, matching)
        assertEquals("arm64-v8a", staged.getJSONArray("components").getJSONObject(0).getString("abi"))
        writeHostLibrary(matching, "arm64-v8a")
        FileComponentPackaging.verifyProducedAbis(matching, staged)
    }

    @Test fun anAbiDirectoryWithoutAnySharedLibraryDoesNotCountAsAProducedAbi() {
        val workspace = temp.newFolder("empty-abi-work")
        File(workspace, "lib/arm64-v8a").mkdirs()
        File(workspace, "lib/arm64-v8a/README.txt").writeText("no library")
        val staged = FileComponentPackaging.stage(installFixture("empty-abi-root", nativeAbi = "arm64-v8a"),
            project("empty-abi-project", "{\"components\":[\"ocr\"]}"), workspace)
        expectIOException("arm64-v8a") { FileComponentPackaging.verifyProducedAbis(workspace, staged) }
    }

    @Test fun componentsWithoutNativeAbiDoNotRestrictTheProducedHostArchitectures() {
        val workspace = temp.newFolder("java-only-work")
        val staged = FileComponentPackaging.stage(installFixture("java-only-root"),
            project("java-only-project", "{\"components\":[\"ocr\"]}"), workspace)
        FileComponentPackaging.verifyProducedAbis(workspace, staged)
        writeHostLibrary(workspace, "arm64-v8a")
        writeHostLibrary(workspace, "armeabi-v7a")
        FileComponentPackaging.verifyProducedAbis(workspace, staged)
        FileComponentPackaging.verifyProducedAbis(workspace, JSONObject().put("components", JSONArray()))
    }

    @Test fun aMissingRequiredComponentFailsInsteadOfCopyingFromAnInstalledApk() {
        try {
            FileComponentPackaging.stage(temp.newFolder("missing-root"),project("missing-project","{\"components\":[\"ocr\"]}"),temp.newFolder("missing-work"))
            fail("must reject missing file component")
        } catch (expected: java.io.IOException) { assertTrue(expected.message!!.contains("ocr")) }
    }

    private fun expectIOException(messagePart: String, action: () -> Unit) {
        try {
            action()
            fail("must reject invalid packaging input")
        } catch (expected: IOException) {
            assertTrue("expected '$messagePart' in '${expected.message}'", expected.message!!.contains(messagePart))
        }
    }

    private fun writeHostLibrary(workspace: File, abi: String) {
        // These bytes exercise archive/ABI selection only, never native execution.
        File(workspace, "lib/$abi").mkdirs()
        File(workspace, "lib/$abi/libhost.so").writeBytes(byteArrayOf(0x7f, 0x45, 0x4c, 0x46))
    }

    private fun installFixture(name: String, id: String = "ocr", versionCode: Int = 1, nativeAbi: String = ""): File {
        val root = temp.newFolder(name)
        val payload = linkedMapOf("dex/classes.dex" to "dex\n035\u0000".toByteArray(), "assets/model.txt" to "fixture-model".toByteArray())
        if (nativeAbi.isNotEmpty()) payload["lib/$nativeAbi/libfixture.so"] = byteArrayOf(0x7f, 0x45, 0x4c, 0x46)
        val hashes = JSONObject();payload.forEach { (key,value) -> hashes.put(key, MessageDigest.getInstance("SHA-256").digest(value).joinToString("") { "%02x".format(it.toInt() and 255) }) }
        val native = if (nativeAbi.isEmpty()) JSONObject().put("load","none").put("libraries",JSONArray()) else
            JSONObject().put("load","component").put("abi",nativeAbi).put("libraries",JSONArray().put("libfixture.so"))
        val manifest = JSONObject().put("schema",1).put("id",id).put("version","1.0.0").put("versionCode",versionCode)
            .put("entry",JSONObject().put("dex","dex/classes.dex").put("class","fixture.Component").put("method","loadDefault"))
            .put("native",native)
            .put("files",hashes)
        val zip = File(temp.root,"$name.zip")
        ZipOutputStream(zip.outputStream()).use { out ->
            for ((key,value) in linkedMapOf("component.json" to manifest.toString().toByteArray()) + payload) {
                out.putNextEntry(ZipEntry(key));out.write(value);out.closeEntry()
            }
        }
        ComponentInstaller.install(root,zip,id,false,"arm64-v8a")
        return root
    }
}
