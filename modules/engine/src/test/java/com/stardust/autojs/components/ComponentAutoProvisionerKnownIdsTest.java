package com.stardust.autojs.components;

import org.junit.After;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import java.io.File;
import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import static org.junit.Assert.*;

public class ComponentAutoProvisionerKnownIdsTest {
    @Rule public TemporaryFolder temporary = new TemporaryFolder();
    private Field rootField;
    private Object savedRoot;
    private Map<String, Object> sessions;
    private Map<String, Object> savedSessions;

    @Before @SuppressWarnings("unchecked") public void useIsolatedDiscoveryState() throws Exception {
        rootField = ComponentAutoProvisioner.class.getDeclaredField("sLastRoot");
        rootField.setAccessible(true);
        savedRoot = rootField.get(null);
        rootField.set(null, temporary.getRoot());
        Field field = ComponentAutoProvisioner.class.getDeclaredField("SESSIONS");
        field.setAccessible(true);
        sessions = (Map<String, Object>) field.get(null);
        savedSessions = new HashMap<>(sessions);
        sessions.clear();
    }

    @After public void restoreDiscoveryState() throws Exception {
        rootField.set(null, savedRoot);
        sessions.clear(); sessions.putAll(savedSessions);
    }

    @Test public void diskDiscoveryIgnoresHiddenRuntimeDataAndKeepsAllSafeThirdPartyIds() throws Exception {
        for (String name : Arrays.asList(".data", ".tmp-install", ".trash-old", ".future-internal", "vendor.feature-2_test", "ThirdParty")) {
            assertTrue(new File(temporary.getRoot(), name).mkdir());
        }
        assertTrue(new File(temporary.getRoot(), "ordinary-file").createNewFile());
        List<String> expected = new ArrayList<>(Arrays.asList("ocr", "apkbuilder", "apk-template", "yolo-sample", "xiangqi", "ffmpeg", "privilege-adb", "vendor.feature-2_test", "ThirdParty"));
        java.util.Collections.sort(expected);
        assertEquals(expected, ComponentAutoProvisioner.knownIds(null));
    }

    @Test public void previousHostsReadyTemplateDoesNotSatisfyNewHostPin() throws Exception {
        String resource = "assets/template.apk";
        File dir = temporary.newFolder("apk-template", "1.0.0");
        File file = new File(dir, resource);
        assertTrue(file.getParentFile().mkdirs());
        java.nio.file.Files.write(file.toPath(), new byte[]{1, 2, 3});
        String digest = ComponentInstaller.sha256(file);
        org.json.JSONObject metadata = new org.json.JSONObject().put("schema", 1)
                .put("id", "apk-template").put("version", "1.0.0").put("versionCode", 1)
                .put("resource", resource).put("files", new org.json.JSONObject().put(resource, digest));
        ComponentArchive.writeText(new File(dir, ComponentManifest.FILE_NAME), metadata.toString());
        ComponentArchive.writeText(new File(dir, ComponentStore.READY_MARKER), "1.0.0||1|source=zip");
        ComponentDescriptor active = ComponentDescriptor.read(dir);
        org.json.JSONObject pin = metadata.put("resourceBytes", 3).put("resourceSha256", digest);
        assertSame(active, ComponentAutoProvisioner.matchingResource(active, pin));
        assertNull(ComponentAutoProvisioner.matchingResource(active, pin.put("versionCode", 2)));
        assertNull(ComponentAutoProvisioner.matchingResource(active, pin.put("versionCode", 1).put("version", "1.0.1")));
        assertNull(ComponentAutoProvisioner.matchingResource(active, pin.put("version", "1.0.0").put("resourceBytes", 4)));
        assertTrue(file.isFile()); // Discovery never deactivates or removes the previous payload.
    }

    @Test public void staleHiddenSnapshotKeysCannotReappearButScriptDiscoveredComponentsRemain() throws Exception {
        Constructor<?> constructor = Class.forName(ComponentAutoProvisioner.class.getName() + "$Session")
                .getDeclaredConstructor(String.class);
        constructor.setAccessible(true);
        for (String id : Arrays.asList(".data", ".future-internal", "vendor.discovered-in-script")) {
            sessions.put(id, constructor.newInstance(id));
        }
        List<String> ids = ComponentAutoProvisioner.knownIds(null);
        assertFalse(ids.contains(".data"));
        assertFalse(ids.contains(".future-internal"));
        assertTrue(ids.contains("vendor.discovered-in-script"));
        assertTrue(ids.contains("apk-template"));
        assertTrue(ids.contains("yolo-sample"));
        assertTrue(ids.contains("ffmpeg"));
        assertEquals(8, ids.size());
    }
}
