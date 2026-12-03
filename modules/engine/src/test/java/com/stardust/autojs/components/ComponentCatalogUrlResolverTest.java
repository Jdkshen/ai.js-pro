package com.stardust.autojs.components;

import org.junit.Test;
import java.util.Arrays;
import java.util.Collections;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import static org.junit.Assert.*;

/** Resolver tests do no network and require no Android Context: the injected reader is local. */
public class ComponentCatalogUrlResolverTest {
    private static final String PUBLIC="https://default.invalid/components.json";
    private static void restore() {
        ComponentAutoProvisioner.setCatalogUrlResolver(null);
        ComponentAutoProvisioner.setCatalogUrl(null);
        ComponentDownloader.setDefaultCatalogUrlForTests(null);
    }

    @Test public void noResolverPreservesManualConfigurationAndBothSources() {
        try {
            ComponentDownloader.setDefaultCatalogUrlForTests(PUBLIC);
            ComponentAutoProvisioner.setCatalogUrl("http://manual.invalid/components.json");
            ComponentAutoProvisioner.Status status=ComponentAutoProvisioner.status(null,"ocr");
            assertEquals("http://manual.invalid/components.json",status.catalogUrl);
            assertEquals(Arrays.asList(status.catalogUrl,PUBLIC),status.catalogUrls);
        }finally{restore();}
    }

    @Test public void everyStatusReadsChangedSettingsAndEmptyMeansOnlyDefault() {
        AtomicReference<String> settings=new AtomicReference<>("http://first.invalid/components.json");
        AtomicInteger reads=new AtomicInteger();
        try {
            ComponentDownloader.setDefaultCatalogUrlForTests(PUBLIC);
            ComponentAutoProvisioner.setCatalogUrlResolver(host -> {reads.incrementAndGet();return settings.get();});
            assertEquals("http://first.invalid/components.json",ComponentAutoProvisioner.status(null,"ocr").catalogUrl);
            settings.set("http://second.invalid/components.json");
            assertEquals(Arrays.asList(settings.get(),PUBLIC),ComponentAutoProvisioner.status(null,"ocr").catalogUrls);
            settings.set("");
            ComponentAutoProvisioner.Status empty=ComponentAutoProvisioner.status(null,"ocr");
            assertEquals(ComponentAutoProvisioner.DEFAULT_CATALOG_URL,empty.catalogUrl);
            assertEquals(Collections.singletonList(PUBLIC),empty.catalogUrls);
            assertEquals(3,reads.get());
        }finally{restore();}
    }

    @Test public void resolverFailureWarnsAndRestoresExplicitManualFallback() {
        try {
            ComponentDownloader.setDefaultCatalogUrlForTests(PUBLIC);
            ComponentAutoProvisioner.setCatalogUrl("http://manual.invalid/components.json");
            ComponentAutoProvisioner.setCatalogUrlResolver(host -> {throw new IllegalStateException("local settings unavailable");});
            ComponentAutoProvisioner.Status status=ComponentAutoProvisioner.status(null,"ocr");
            assertEquals("http://manual.invalid/components.json",status.catalogUrl);
            assertEquals(Arrays.asList(status.catalogUrl,PUBLIC),status.catalogUrls);
            assertTrue(status.warnings.toString().contains("local settings unavailable"));
            ComponentAutoProvisioner.setCatalogUrlResolver(null);
            assertEquals(status.catalogUrl,ComponentAutoProvisioner.catalogUrl());
        }finally{restore();}
    }
}
