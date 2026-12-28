package com.stardust.autojs.core.ui.inflater;

import org.junit.Test;

import static com.stardust.autojs.core.ui.inflater.DynamicLayoutInflater.resolveViewClassName;
import static org.junit.Assert.assertEquals;

public class BottomNavigationAliasTest {
    @Test public void proConsoleAndCanonicalNamesUseMaterialView() {
        String full = "com.google.android.material.bottomnavigation.BottomNavigationView";
        assertEquals(full, resolveViewClassName("bottomnaviagtion"));
        assertEquals(full, resolveViewClassName("bottomnavigation"));
        assertEquals(full, resolveViewClassName(full));
    }

    @Test public void otherTagsKeepExactLookup() {
        assertEquals("example.bottomnaviagtion", resolveViewClassName("example.bottomnaviagtion"));
        assertEquals("android.widget.bottomnavigatoin", resolveViewClassName("bottomnavigatoin"));
        assertEquals("android.widget.TextView", resolveViewClassName("TextView"));
    }
}
