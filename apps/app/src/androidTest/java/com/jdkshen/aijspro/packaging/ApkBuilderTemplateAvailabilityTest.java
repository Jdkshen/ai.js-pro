package com.jdkshen.aijspro.packaging;

import android.content.Context;

import androidx.test.platform.app.InstrumentationRegistry;

import com.jdkshen.aijspro.build.ApkBuilderPluginHelper;

import org.junit.Assume;
import org.junit.Test;

import org.json.JSONObject;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

/** A read-only probe must describe recovery without triggering first-use provisioning. */
public class ApkBuilderTemplateAvailabilityTest {

    @Test
    public void missingTemplateExplainsHowToInstallIt() throws Exception {
        Context context = InstrumentationRegistry.getInstrumentation().getTargetContext();
        Assume.assumeFalse("本机已有打包模板，跳过缺失提示用例",
                ApkBuilderPluginHelper.isTemplateAvailable(context));

        assertFalse(ApkBuilderPluginHelper.templateStatus(context).available);
        JSONObject status = ApkBuilderPluginHelper.templateSummary(context, false);
        assertFalse(status.getBoolean("available"));
        String recovery = status.getJSONArray("nextActions").getString(0);
        assertTrue(recovery, recovery.contains("apk-template"));
        assertTrue(recovery, recovery.contains("/sdcard/template.apk"));
        assertFalse(ApkBuilderPluginHelper.isTemplateAvailable(context));
    }
}
