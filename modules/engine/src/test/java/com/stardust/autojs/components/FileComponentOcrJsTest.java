package com.stardust.autojs.components;

import org.junit.Test;
import org.mozilla.javascript.Context;
import org.mozilla.javascript.Scriptable;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Paths;
import static org.junit.Assert.*;

public class FileComponentOcrJsTest {
    @Test public void defaultUsesFileComponentAndTheRealSessionLifecycle() throws Exception {
        assertEquals("ppocr:ocr:1:true:0", evaluate(
                "var s=ocr.create();s.detect({});s.release();"
                        + "s.backend+':'+seen[2]+':'+detected+':'+s.isReleased()+':'+apkLookups;"));
    }

    @Test public void actualOcrOptionsAreForwardedRatherThanReplacedByComponentDefaults() throws Exception {
        assertEquals("ppocr:/custom-models:2:0.6:640:true:256", evaluate(
                "ocr.create({backend:'paddle',models:'/custom-models',threads:2,minScore:0.6,targetSize:640,useFp16:true,recMaxWidth:256});"
                        + "[seen[3],seen[4],seen[6],seen[7],seen[8],seen[9],seen[10]].join(':');"));
    }

    @Test public void missingComponentFailureCannotFallBackToAnInstalledApk() throws Exception {
        assertEquals("true:0", evaluate(
                "fail=true;var failed=false;try{ocr.create();}catch(e){failed=String(e).indexOf('COMPONENT_NOT_INSTALLED')>=0;}"
                        + "failed+':'+apkLookups;"));
    }

    private static String evaluate(String code) throws Exception {
        String source=new String(Files.readAllBytes(Paths.get("src/main/assets/modules/__ocr__.js")),StandardCharsets.UTF_8);
        Context cx=Context.enter();
        try {
            cx.setOptimizationLevel(-1);
            cx.setLanguageVersion(Context.VERSION_ES6);
            Scriptable scope=cx.initStandardObjects();
            cx.evaluateString(scope,"var module={exports:{}},seen=[],detected=0,released=false,apkLookups=0,fail=false;"
                    + "var console={info:function(){},warn:function(){}};"
                    + "var context={getPackageManager:function(){apkLookups++;throw Error('APK path touched');}};"
                    + "var runtime={};var com={stardust:{autojs:{runtime:{api:{Ocr:{liveCount:function(){return 0;}},PPOcr:{liveCount:function(){return 0;}}}}}}};"
                    + "var Packages={com:{stardust:{autojs:{components:{ComponentOcrBridge:{createOcrSession:function(){"
                    + "seen=Array.prototype.slice.call(arguments);if(fail)throw Error('COMPONENT_NOT_INSTALLED:ocr');"
                    + "return {detect:function(){detected++;return [];},release:function(){released=true;},isReleased:function(){return released;}};"
                    + "}}}}}}};", "setup",1,null);
            cx.evaluateString(scope,source,"file-component-ocr",1,null);
            return Context.toString(cx.evaluateString(scope,"var ocr=module.exports(runtime,this);"+code,"test",1,null));
        } finally { Context.exit(); }
    }
}
