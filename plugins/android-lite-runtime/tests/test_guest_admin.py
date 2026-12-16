# SPDX-License-Identifier: GPL-3.0-only
"""JDK-only contract tests; no phone, guest, shell, or Android build required."""
from pathlib import Path
import subprocess
import tempfile
import unittest


FIXTURES = {
    "android/content/SharedPreferences.java": """
package android.content;
public final class SharedPreferences extends java.util.HashMap<String,String> {
    public boolean fail;
    public String getString(String k,String v){return getOrDefault(k,v);}
    public SharedPreferences edit(){return this;}
    public SharedPreferences remove(String k){super.remove(k);return this;}
    public SharedPreferences putString(String k,String v){put(k,v);return this;}
    public boolean commit(){return !fail;}
}""",
    "android/os/Bundle.java": """
package android.os;
public class Bundle { public String json; public void putString(String key,String s){json=s;} }
""",
    "android/os/Process.java": """
package android.os;
public class Process { public static int uid=10420; public static int myUid(){return uid;} }
""",
    "org/json/JSONObject.java": """
package org.json;
public class JSONObject {
    java.util.Map<String,Object> data=new java.util.HashMap<>();
    public JSONObject put(String k,Object v){data.put(k,v);return this;}
    public Object opt(String k){return data.get(k);}
    public String optString(String k){return String.valueOf(data.get(k));}
    public String toString(){return data.toString();}
}""",
    "AdminTest.java": r"""
package com.jdkshen.aijspro.lite;
import android.content.SharedPreferences;
import java.io.IOException;
import java.util.Arrays;
import org.json.JSONObject;

final class Helper {
    int calls, writes, failAt=-1, ignoreAt=-1, uid=10420;
    String id="0";
    String[] scales={"null","1.0","1.25"};
    String call(String... a) throws IOException {
        calls++;
        if(a.length==1&&a[0].equals("hello"))return "engine=rootless\nuid="+uid+"\npid=1000";
        if(!a[0].equals("exec")||!a[1].equals("i01234abc"))throw new AssertionError();
        if(a[3].equals("/system/bin/id")&&a.length==5&&a[4].equals("-u"))
            return "exit=0\nWARNING: linker: Warning: failed to find generated linker configuration from \"/linkerconfig/ld.config.txt\"\n"+id+"\n";
        if(!a[3].equals("/system/bin/cmd")||!a[4].equals("settings")||!a[6].equals("global"))throw new AssertionError();
        int i=Arrays.asList("window_animation_scale","transition_animation_scale","animator_duration_scale").indexOf(a[7]);
        if(a[5].equals("get"))return "exit=0\n"+scales[i];
        if(++writes==ignoreAt)return "exit=0";
        boolean del=a[5].equals("delete");
        if(!del&&!a[5].equals("put"))throw new AssertionError();
        scales[i]=del?"null":a[8];
        if(writes==failAt)return "exit=4\n"; // write succeeded, acknowledgement failed
        return del?"exit=0\nDeleted 1 rows":"exit=0\n";
    }
}

public class AdminTest {
    static final String instance="i01234abc";
    static SharedPreferences prefs=new SharedPreferences();
    static Helper helper=new Helper();
    static GuestAdmin admin=new GuestAdmin(prefs);
    static String session="a";
    static String call(String op) throws Exception {
        JSONObject args=new JSONObject().put("op",op).put("instanceId",instance).put("sessionId",session);
        return admin.handle(helper,instance,session,"RUNNING",args).json;
    }
    static void reject(String op) throws Exception {
        try {call(op);throw new AssertionError("Unexpectedly accepted "+op);}catch(IOException expected){}
    }
    static void check(boolean ok){if(!ok)throw new AssertionError();}
    public static void main(String[] args) throws Exception {
        String[] initial=helper.scales.clone();
        reject("fast");reject("restore");reject("check");check(helper.calls==0);
        helper.uid=0;reject("enable");
        helper.uid=10421;reject("enable");
        helper.uid=10420;helper.id="2000";reject("enable");
        helper.id="error\n0";reject("enable");
        helper.id="0";check(call("enable").contains("enabled=true"));check(admin.enabled("a"));
        reject("shell");reject("restore");
        check(helper.writes==0);check(call("check").contains("1.25"));
        session="b";reject("fast");session="a";
        prefs.fail=true;reject("fast");check(helper.writes==0);prefs.fail=false;
        helper.failAt=2;reject("fast");check(Arrays.equals(initial,helper.scales)&&prefs.isEmpty());
        helper.ignoreAt=helper.writes+2;reject("fast");check(Arrays.equals(initial,helper.scales)&&prefs.isEmpty());
        check(call("fast").contains("0.5"));call("fast");
        check(Arrays.equals(helper.scales,new String[]{"0.5","0.5","0.5"}));
        int calls=helper.calls;
        check(call("disable").contains("enabled=false"));reject("fast");check(helper.calls==calls);
        admin=new GuestAdmin(prefs);session="b";reject("restore");
        call("enable");helper.failAt=helper.writes+2;reject("restore");
        check(Arrays.equals(helper.scales,new String[]{"0.5","0.5","0.5"})&&!prefs.isEmpty());
        call("restore");check(Arrays.equals(initial,helper.scales)&&prefs.isEmpty());
        helper.id="1";reject("fast");check(!admin.enabled(session));
        helper.id="0";call("enable");admin.clear();reject("check");
        System.out.println("GuestAdmin checks passed");
    }
}
"""
}


class GuestAdminTest(unittest.TestCase):
    def test_guest_admin(self):
        source = Path(__file__).resolve().parents[1] / "src" / "GuestAdmin.java"
        with tempfile.TemporaryDirectory() as folder:
            for name, text in FIXTURES.items():
                path = Path(folder) / name
                path.parent.mkdir(parents=True, exist_ok=True)
                path.write_text(text, encoding="utf-8")
            subprocess.run(["javac", "-encoding", "UTF-8", "-proc:none", "-d", ".", str(source),
                            *FIXTURES], check=True, cwd=folder)
            subprocess.run(["java", "-cp", ".", "com.jdkshen.aijspro.lite.AdminTest"],
                           check=True, cwd=folder)


if __name__ == "__main__":
    unittest.main()
