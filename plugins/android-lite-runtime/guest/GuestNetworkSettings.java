// SPDX-License-Identifier: GPL-3.0-only
package com.jdkshen.aijspro.guest;

import android.os.Build;
import android.os.IBinder;

import java.io.File;
import java.net.InetAddress;
import java.util.ArrayList;
import java.util.List;

/** Runs in the Android 13 guest only. Updates the existing static eth0 configuration,
 * leaving the address, gateway, domains and proxy unchanged. */
public final class GuestNetworkSettings {
    private static List<InetAddress> parse(String value) throws Exception {
        String[] entries = value.split(",", -1);
        if (entries.length > 4) throw new IllegalArgumentException();
        List<InetAddress> servers = new ArrayList<>();
        for (String entry : entries) {
            String[] parts = entry.split("\\.", -1);
            if (parts.length != 4) throw new IllegalArgumentException();
            byte[] addr = new byte[4];
            for (int i = 0; i < 4; i++) {
                if (!parts[i].matches("0|[1-9][0-9]{0,2}")) throw new IllegalArgumentException();
                int part = Integer.parseInt(parts[i]);
                if (part > 255) throw new IllegalArgumentException();
                addr[i] = (byte)part;
            }
            InetAddress server = InetAddress.getByAddress(addr);
            if (addr[0] == 0 || server.isLoopbackAddress() || (addr[0] & 255) >= 224 ||
                    servers.contains(server)) throw new IllegalArgumentException();
            servers.add(server);
        }
        return servers;
    }

    @SuppressWarnings("unchecked")
    private static String apply(List<InetAddress> requested) throws Exception {
        Object binder = Class.forName("android.os.ServiceManager").getMethod("getService", String.class)
                .invoke(null, "ethernet");
        if (binder == null) return "unsupported";
        Class<?> service = Class.forName("android.net.IEthernetManager");
        Object manager = Class.forName(service.getName() + "$Stub")
                .getMethod("asInterface", IBinder.class).invoke(null, binder);
        Class<?> ip = Class.forName("android.net.IpConfiguration");
        Class<?> fixed = Class.forName("android.net.StaticIpConfiguration");
        Object config = service.getMethod("getConfiguration", String.class).invoke(manager, "eth0");
        if (config == null) return "unsupported";
        Object routing = ip.getMethod("getStaticIpConfiguration").invoke(config);
        if (routing == null || !"STATIC".equals(String.valueOf(ip.getMethod("getIpAssignment").invoke(config))))
            return "unsupported";
        List<InetAddress> servers = (List<InetAddress>)fixed.getMethod("getDnsServers").invoke(routing);
        if (requested.equals(servers)) return "unchanged";
        servers.clear();
        servers.addAll(requested);
        ip.getMethod("setStaticIpConfiguration", fixed).invoke(config, routing);
        service.getMethod("setConfiguration", String.class, ip).invoke(manager, "eth0", config);
        // A submitted update is not an acknowledgement from ConnectivityService.
        // The provider independently verifies it against fresh LinkProperties.
        return "submitted";
    }

    public static void main(String[] args) {
        String result = "unsupported";
        try {
            if (args.length == 1 && Build.VERSION.SDK_INT == 33 &&
                    new File("/system/product/etc/init/vine-rootless.rc").isFile())
                result = apply(parse(args[0]));
        } catch (ReflectiveOperationException | LinkageError e) {
            result = "unsupported";
        } catch (Exception e) {
            result = "failed";
        }
        System.out.println("LITE_DNS=" + result);
    }
}
