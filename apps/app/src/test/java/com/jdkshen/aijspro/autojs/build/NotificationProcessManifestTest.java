package com.jdkshen.aijspro.autojs.build;

import org.junit.Test;
import org.w3c.dom.Element;
import org.w3c.dom.NodeList;

import java.io.File;
import javax.xml.parsers.DocumentBuilderFactory;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;

public class NotificationProcessManifestTest {
    private static final String ANDROID = "http://schemas.android.com/apk/res/android";

    @Test public void listenerSharesScriptProcessInHostAndPackagingTemplate() throws Exception {
        File root = new File(System.getProperty("user.dir"));
        while (root != null && !new File(root, "apps/app/src/main/AndroidManifest.xml").isFile()) {
            root = root.getParentFile();
        }
        assertNotNull("Missing repository root", root);
        DocumentBuilderFactory factory = DocumentBuilderFactory.newInstance();
        factory.setNamespaceAware(true);
        for (String module : new String[]{"app", "inrt"}) {
            File file = new File(root, "apps/" + module + "/src/main/AndroidManifest.xml");
            NodeList services = factory.newDocumentBuilder().parse(file).getElementsByTagName("service");
            int declarations = 0;
            for (int i = 0; i < services.getLength(); i++) {
                Element service = (Element) services.item(i);
                if (!"com.stardust.notification.NotificationListenerService".equals(
                        service.getAttributeNS(ANDROID, "name"))) continue;
                declarations++;
                assertEquals(module, ":script", service.getAttributeNS(ANDROID, "process"));
                assertEquals(module, "android.permission.BIND_NOTIFICATION_LISTENER_SERVICE",
                        service.getAttributeNS(ANDROID, "permission"));
            }
            assertEquals(module, 1, declarations);
        }
    }
}
