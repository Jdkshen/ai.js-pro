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
        List<String> expected = new ArrayList<>(Arrays.asList("ocr", "apkbuilder", "apk-template", "yolo-sample", "xiangqi", "privilege-adb", "vendor.feature-2_test", "ThirdParty"));
        java.util.Collections.sort(expected);
        assertEquals(expected, ComponentAutoProvisioner.knownIds(null));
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
        assertEquals(7, ids.size());
    }
}
