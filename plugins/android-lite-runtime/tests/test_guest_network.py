# SPDX-License-Identifier: GPL-3.0-only
"""JDK-only regression for the guest route parser, link changes and scoped DNS updates."""
from pathlib import Path
import subprocess
import tempfile
import unittest


FIXTURES = {
"org/json/JSONException.java": "package org.json; public class JSONException extends Exception {}",
"org/json/JSONObject.java": """
package org.json;
public class JSONObject {
    private final java.util.HashMap<String,Object> data=new java.util.HashMap<>();
    public JSONObject put(String k,Object v) throws JSONException {data.put(k,v);return this;}
    public Object get(String k){return data.get(k);}
    public boolean containsKey(String k){return data.containsKey(k);}
    public boolean isEmpty(){return data.isEmpty();}
    public String toString(){return data.toString();}
}
""",
"android/net/Network.java": "package android.net;public class Network {}",
"android/net/LinkProperties.java": """
package android.net;
import java.net.*;
public class LinkProperties {
    public String address="192.0.2.1";
    public java.util.List<InetAddress> getDnsServers(){
        try{return java.util.Collections.singletonList(InetAddress.getByName(address));}
        catch(Exception e){throw new AssertionError(e);}
    }
}
""",
"android/net/NetworkCapabilities.java": """
package android.net;
public class NetworkCapabilities {
    public static final int TRANSPORT_VPN=1,TRANSPORT_WIFI=2,TRANSPORT_CELLULAR=3,TRANSPORT_ETHERNET=4,
            NET_CAPABILITY_VALIDATED=5,NET_CAPABILITY_NOT_METERED=6;
    public int transport=TRANSPORT_WIFI;
    public boolean validated=true;
    public boolean hasTransport(int t){return t==transport;}
    public boolean hasCapability(int c){return c==5 ? validated : transport==2;}
}
""",
"android/net/ConnectivityManager.java": """
package android.net;
public class ConnectivityManager {
    public Network active=new Network();
    public LinkProperties links=new LinkProperties();
    public NetworkCapabilities caps=new NetworkCapabilities();
    public NetworkCallback cb;
    public Network getActiveNetwork(){return active;}
    public LinkProperties getLinkProperties(Network n){return links;}
    public NetworkCapabilities getNetworkCapabilities(Network n){return caps;}
    public void registerDefaultNetworkCallback(NetworkCallback c){cb=c;}
    public void unregisterNetworkCallback(NetworkCallback c){if(cb==c)cb=null;}
    public static class NetworkCallback {
        public void onAvailable(Network n){}
        public void onLost(Network n){}
        public void onLinkPropertiesChanged(Network n, LinkProperties l){}
        public void onCapabilitiesChanged(Network n, NetworkCapabilities c){}
    }
}
""",
"android/content/Context.java": """
package android.content;
public class Context {
    public final android.net.ConnectivityManager cm=new android.net.ConnectivityManager();
    public <T> T getSystemService(Class<T> type) {return type.cast(cm);}
}
""",
"android/os/HandlerThread.java": """
package android.os;
public class HandlerThread {
    public HandlerThread(String name){}
    public void start(){}
    public Object getLooper(){return this;}
}
""",
"android/os/Handler.java": """
package android.os;
public class Handler {
    private static final java.util.List<Runnable> q=new java.util.ArrayList<>();
    public Handler(Object looper){}
    public void removeCallbacks(Runnable r){q.remove(r);}
    public void postDelayed(Runnable r, long delay){q.add(r);}
    public static void flush(){while(!q.isEmpty())q.remove(0).run();}
}
""",
"android/util/AtomicFile.java": """
package android.util;
import java.io.*;
public class AtomicFile {
    final File f;
    public AtomicFile(File f){this.f=f;}
    public FileOutputStream startWrite() throws IOException {return new FileOutputStream(f);}
    public void failWrite(FileOutputStream stream) throws IOException {stream.close();}
    public void finishWrite(FileOutputStream stream) throws IOException {stream.close();}
}
""",
"NetworkTest.java": r"""
package com.jdkshen.aijspro.lite;
import java.io.*;
import java.nio.file.Files;
import android.content.Context;
import android.net.*;
import android.os.Handler;
import org.json.JSONObject;

class Helper {
    String readback, dns;
    int writes;
    String call(String... args){return readback;}
}
class GuestFiles {
    private final Helper driver;
    GuestFiles(File dir, Helper driver, boolean flag){this.driver=driver;}
    String runNetwork(Context context, String dns){
        driver.writes++;
        driver.dns=dns;
        return "warning\nLITE_DNS=submitted\n";
    }
}

public class NetworkTest {
    static void check(boolean ok){if(!ok)throw new AssertionError();}
    static String agent(int id, String addresses, String capability){
        return "  NetworkAgentInfo{network{"+id+"} handle{42} ni{Ethernet CONNECTED extra: ...} "
            +"lp{{InterfaceName: eth0 LinkAddresses: [ 192.0.2.2/24 ] DnsAddresses: [ "+addresses+" ] "
            +"Domains: null }} nc{[ Transports: ETHERNET Capabilities: INTERNET&"+capability+"&NOT_VPN ]}\n";
    }
    static String route(String address){
        return "exit=0\nActive default network: 100\n"+agent(100,address,"PARTIAL_CONNECTIVITY");
    }
    public static void main(String[] args) throws Exception {
        String original=route("/192.0.2.1");
        String wrong=agent(101,"/192.0.2.8","VALIDATED");
        GuestLink link=GuestLink.parse(original+wrong);
        check(link.connected && !link.validated && link.matches("192.0.2.1") && !link.matches("192.0.2.8"));
        check(!GuestLink.parse(wrong).connected);
        check(!GuestLink.parse(original.replace("eth0 ","eth01 ")).connected);
        check(!GuestLink.parse(original.replace("CONNECTED","DISCONNECTED")).connected);
        check(!GuestLink.parse(original.replace(": 100",": 101")).connected);
        check(GuestLink.parse(original.replace("PARTIAL_CONNECTIVITY","VALIDATED")).validated);
        check(!GuestLink.parse(original.replace("PARTIAL_CONNECTIVITY","EVER_VALIDATED")).validated);
        check(GuestLink.parse(route("/192.0.2.1,/192.0.2.2")).matches("192.0.2.1,192.0.2.2"));
        check(GuestLink.parse(route("192.0.2.1 192.0.2.2")).matches("192.0.2.1,192.0.2.2"));
        Context c=new Context();
        File dir=new File(".");
        GuestNetwork.prepare(c,dir);
        check("192.0.2.1\n".equals(new String(Files.readAllBytes(new File(dir,"lite-dns").toPath()),"UTF-8")));
        int[] changes={0};
        GuestNetwork n=new GuestNetwork(c,()->changes[0]++);
        Helper h=new Helper();
        n.start(h);
        JSONObject result=n.check(dir,h,original);
        check(Boolean.TRUE==result.get("ready") && h.writes==0 && Boolean.FALSE==result.get("metered"));
        check(!result.toString().contains("192.0.2"));
        c.cm.cb.onCapabilitiesChanged(c.cm.active,c.cm.caps);Handler.flush();
        check(changes[0]==0);
        c.cm.active=new Network();
        c.cm.links.address="198.51.100.1";
        c.cm.caps.transport=NetworkCapabilities.TRANSPORT_CELLULAR;
        c.cm.cb.onAvailable(c.cm.active);
        c.cm.cb.onLinkPropertiesChanged(c.cm.active,c.cm.links);
        c.cm.cb.onCapabilitiesChanged(c.cm.active,c.cm.caps);Handler.flush();
        check(changes[0]==1 && !n.describe().containsKey("ready"));
        h.readback=original;
        result=n.check(dir,h,original);
        check(Boolean.FALSE==result.get("ready") && "pending".equals(result.get("dnsState")) && h.writes==1);
        check(Boolean.TRUE==result.get("metered") && "cellular".equals(result.get("hostTransport")));
        check("198.51.100.1".equals(h.dns) && !result.toString().contains(h.dns));
        Handler.flush();
        check(changes[0]==2);
        h.readback=route("/198.51.100.1");
        result=n.check(dir,h,original);
        check(Boolean.TRUE==result.get("ready") && "updated".equals(result.get("dnsState")));
        c.cm.caps.validated=false;
        check(Boolean.FALSE==n.check(dir,h,h.readback).get("ready"));
        c.cm.links.address="2001:db8::1";
        check("unsupported".equals(n.check(dir,h,original).get("dnsState")));
        c.cm.active=null;
        c.cm.cb.onLost(null);Handler.flush();
        check("none".equals(n.describe().get("hostTransport")) && h.writes==2);
        ConnectivityManager.NetworkCallback stale=c.cm.cb;
        n.stop();
        n.start(new Helper());
        stale.onAvailable(null);Handler.flush();
        check(changes[0]==3 && n.check(dir,h,original).isEmpty());
        n.stop();
        check(c.cm.cb==null && n.describe()==null);
        System.out.println("Guest network checks passed");
    }
}
"""
}


class GuestNetworkTest(unittest.TestCase):
    def test_guest_network(self):
        source = Path(__file__).resolve().parents[1] / "src"
        with tempfile.TemporaryDirectory() as folder:
            for name, text in FIXTURES.items():
                path = Path(folder) / name
                path.parent.mkdir(parents=True, exist_ok=True)
                path.write_text(text, encoding="utf-8")
            subprocess.run(["javac", "--release", "8", "-encoding", "UTF-8", "-proc:none", "-d", ".",
                            str(source / "GuestNetwork.java"), str(source / "GuestLink.java"),
                            *FIXTURES], check=True, cwd=folder)
            subprocess.run(["java", "-cp", ".", "com.jdkshen.aijspro.lite.NetworkTest"],
                           check=True, cwd=folder)


if __name__ == "__main__":
    unittest.main()
