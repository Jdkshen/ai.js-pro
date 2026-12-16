# SPDX-License-Identifier: GPL-3.0-only
"""Exercise the guest app controls using a JDK, without a running device."""
from pathlib import Path
import subprocess
import tempfile
import unittest

STUBS = {
    'android/os/Bundle.java': '''
package android.os;
public class Bundle {
    public String json;
    public void putString(String key, String value) {
        if (!"json".equals(key)) throw new AssertionError();
        json = value;
    }
}
''',
    'org/json/JSONException.java': '''
package org.json;
public class JSONException extends Exception {}
''',
    'org/json/JSONObject.java': '''
package org.json;
public class JSONObject {
    private final java.util.Map<String, Object> values = new java.util.LinkedHashMap<>();
    public JSONObject put(String key, Object value) { values.put(key, value); return this; }
    public Object opt(String key) { return values.get(key); }
    public String optString(String key) { return String.valueOf(opt(key)); }
    public String toString() { return values.toString(); }
}
''',
    'org/json/JSONArray.java': '''
package org.json;
public class JSONArray {
    private final java.util.List<Object> values = new java.util.ArrayList<>();
    public JSONArray put(Object value) { values.add(value); return this; }
    public int length() { return values.size(); }
    public String toString() { return values.toString(); }
}
''',
    'AppTest.java': r'''
package com.jdkshen.aijspro.lite;

import org.json.JSONObject;
import java.io.IOException;
import java.util.Arrays;

final class Helper {
    int calls;
    String list="exit=0\nWARNING: linker: Warning: failed to find generated linker configuration\n"
          + "package:org.fossify.math versionCode:10\npackage:org.demo versionCode:4294967296\n";
    String dump="exit=0\nPackages:\n  Package [org.demo] (abc123):\n    userId=10125\n"
          + "    requested permissions:\n      android.permission.INTERNET\n"
          + "      android.permission.CAMERA\n      android.permission.POST_NOTIFICATIONS\n"
          + "    install permissions:\n      android.permission.INTERNET: granted=true\n"
          + "    User 0: ceDataInode=6298443 installed=true hidden=false stopped=false\n"
          + "      installReason=0\n      runtime permissions:\n"
          + "        android.permission.CAMERA: granted=false, flags=[ USER_SET ]\n"
          + "        android.permission.POST_NOTIFICATIONS: granted=true\n"
          + "    User 10: installed=true\n      runtime permissions:\n"
          + "        unrelated: granted=true\n\nQueries:\n";
    final String ok="exit=0\nStarting: Intent\nStatus: ok\nLaunchState: WARM\n"
          + "Activity: com.android.permissioncontroller/.permission.ui.ManagePermissionsActivity\n"
          + "TotalTime: 1895\nWaitTime: 1902\nComplete\n";
    String entries="exit=0\norg.demo/.MainActivity\n";
    String start=ok;
    String details=ok;
    String call(String... args) throws IOException {
        calls++;
        if (!args[0].equals("exec") || !args[1].equals("i01234abc")) throw new AssertionError();
        String cmd = String.join(" ", Arrays.copyOfRange(args,3,args.length));
        switch (cmd) {
            case "/system/bin/cmd package list packages -3 --show-versioncode --user 0": return list;
            case "/system/bin/dumpsys package org.demo": return dump;
            case "/system/bin/cmd package query-activities --components --user 0 -a android.intent.action.MAIN -c android.intent.category.LAUNCHER -p org.demo": return entries;
            case "/system/bin/cmd activity start-activity -W --user 0 -a android.intent.action.MANAGE_APP_PERMISSIONS --es android.intent.extra.PACKAGE_NAME org.demo -p com.android.permissioncontroller":
            case "/system/bin/cmd activity start-activity -W --user 0 -a android.intent.action.MAIN -c android.intent.category.LAUNCHER -n org.demo/.MainActivity":
                return start;
            case "/system/bin/cmd activity start-activity -W --user 0 -a android.settings.APPLICATION_DETAILS_SETTINGS -d package:org.demo -p com.android.settings":
                return details;
            default: throw new AssertionError("unexpected operation "+cmd);
        }
    }
}

public class AppTest {
    static String selected="i01234abc", session="session", state="RUNNING", pkg="org.demo";
    static Helper helper=new Helper();
    static String run(String op) throws Exception {
        JSONObject args=new JSONObject().put("op",op).put("instanceId","i01234abc")
            .put("sessionId","session").put("packageName",pkg);
        return GuestApps.handle(helper,selected,session,state,args).json;
    }
    static void reject(String op) throws Exception {
        try { run(op); throw new AssertionError(op+" accepted"); } catch(IOException expected) {}
    }
    static void check(boolean value){if(!value)throw new AssertionError();}
    public static void main(String[] args) throws Exception {
        session="stale"; reject("permissions"); session="session";
        selected="i11111111"; reject("inspect"); selected="i01234abc";
        state="PAUSED"; reject("list"); state="RUNNING";
        pkg="org.demo -n other"; reject("open"); pkg="org.demo\n"; reject("details");
        reject("grant"); reject("revoke"); check(helper.calls==0);
        pkg="org.dem"; reject("permissions"); pkg="com.android.settings"; reject("open");
        check(helper.calls==2);
        pkg="org.demo";
        String out=run("list");
        check(out.contains("versionCode=4294967296") && out.contains("count=2"));
        String list=helper.list; helper.list="exit=0\n";
        check(run("list").contains("count=0")); reject("inspect");
        helper.list="exit=0\nunknown option\n"; reject("list");
        helper.list="exit=1\n"; reject("list"); helper.list=list;
        out=run("inspect");
        check(out.contains("name=android.permission.CAMERA, granted=false"));
        check(out.contains("requestedCount=3") && out.contains("runtimeCount=2"));
        check(out.contains("grantedCount=1") && !out.contains("unrelated"));
        check(out.contains("runtimeReported=true"));
        String entries = helper.entries;
        helper.entries="exit=0\norg.demo.evil/.MainActivity\n"; reject("open");
        helper.entries="exit=0\norg.demo/.MainActivity -p evil\n"; reject("open");
        helper.entries="exit=0\nNo activities found\n"; reject("open");
        helper.entries=entries;
        check(run("open").contains("page=app"));
        String dump=helper.dump;
        helper.dump=dump.replace("Package [org.demo]", "Package [org.other]"); reject("inspect");
        helper.dump=dump.replace("installed=true", "installed=false"); reject("inspect");
        helper.dump=dump.replace("granted=false", "unknown"); reject("inspect");
        helper.dump=dump.substring(0,dump.indexOf("        android.permission.CAMERA"))+"\nQueries:\n";
        out=run("inspect"); check(out.contains("runtimeCount=0") && out.contains("runtimeReported=true"));
        check(run("permissions").contains("page=permissions"));
        check(run("open").contains("page=app"));
        check(run("details").contains("page=details"));
        helper.start="exit=0\nError: Activity not started, unable to resolve Intent";
        check(run("permissions").contains("page=details")); reject("open");
        helper.start="exit=1\njava.lang.SecurityException: Permission Denial";
        check(run("permissions").contains("page=details"));
        helper.details="exit=1\n"; reject("permissions");
        helper.details=helper.ok;
        helper.start="exit=0\nStarting: Intent\n"; reject("permissions");
        helper.start="exit=-1\n"; reject("permissions");
        helper.start="exit=0\nStatus: timeout\n"; reject("permissions");
        System.out.println("GuestApps checks passed");
    }
}
''',
}


class GuestAppsTest(unittest.TestCase):
    def test_app_controls(self):
        source = Path(__file__).resolve().parents[1] / 'src' / 'GuestApps.java'
        with tempfile.TemporaryDirectory() as folder:
            for name, contents in STUBS.items():
                path = Path(folder) / name
                path.parent.mkdir(exist_ok=True, parents=True)
                path.write_text(contents, encoding='utf8')
            subprocess.run(['javac', '-encoding', 'UTF-8', '-proc:none', '-d', '.',
                            str(source), *STUBS], cwd=folder, check=True)
            subprocess.run(['java', '-cp', '.', 'com.jdkshen.aijspro.lite.AppTest'], cwd=folder, check=True)


if __name__ == '__main__':
    unittest.main()
