// SPDX-License-Identifier: GPL-3.0-only
package com.jdkshen.aijspro.lite;

import android.content.Context;
import android.net.ConnectivityManager;
import android.net.LinkProperties;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.os.Handler;
import android.os.HandlerThread;
import android.util.AtomicFile;

import org.json.JSONException;
import org.json.JSONObject;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashSet;
import java.util.Objects;
import java.util.Set;

/** Rootless sockets use the application's default route. The guest's synthetic
 * Ethernet agent still needs a matching DNS configuration when that route changes. */
final class GuestNetwork {
    private final Context context;
    private final ConnectivityManager cm;
    private final Runnable changed;
    private final Handler events;
    private volatile Watch watch;

    GuestNetwork(Context context, Runnable changed) {
        this.context = context;
        this.cm = context.getSystemService(ConnectivityManager.class);
        this.changed = changed;
        HandlerThread worker = new HandlerThread("lite-network");
        worker.start();
        this.events = new Handler(worker.getLooper());
    }

    private static final class Host {
        final Network network;
        final String transport, servers;
        final boolean validated;
        final Boolean metered;
        final boolean ipv6Only;

        Host(Network network, NetworkCapabilities caps, LinkProperties links) {
            this.network = network;
            if (network == null) transport = "none";
            else if (caps == null) transport = "unknown";
            else if (caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN)) transport = "vpn";
            else if (caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)) transport = "wifi";
            else if (caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR)) transport = "cellular";
            else if (caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET)) transport = "ethernet";
            else transport = "other";
            validated = caps != null && caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED);
            metered = caps == null ? null : !caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED);
            Set<String> v4 = new LinkedHashSet<>();
            boolean hasV6 = false;
            if (links != null) for (InetAddress server : links.getDnsServers()) {
                if (server.isAnyLocalAddress() || server.isLoopbackAddress() || server.isMulticastAddress()) continue;
                if (server instanceof Inet4Address) {
                    int first = server.getAddress()[0] & 255;
                    if (first != 0 && first < 224) v4.add(server.getHostAddress());
                    if (v4.size() == 4) break;
                } else hasV6 = true;
            }
            servers = String.join(",", v4);
            ipv6Only = v4.isEmpty() && hasV6;
        }

        boolean same(Host other) {
            return other != null && Objects.equals(network, other.network) &&
                    transport.equals(other.transport) && servers.equals(other.servers) &&
                    validated == other.validated && Objects.equals(metered, other.metered) &&
                    ipv6Only == other.ipv6Only;
        }

        JSONObject report(GuestLink guest, String dnsState) {
            JSONObject out = new JSONObject();
            try {
                out.put("hostTransport", transport).put("hostValidated", validated)
                        .put("metered", metered).put("dnsState", dnsState).put("ipv6OnlyDns", ipv6Only);
                if (guest != null) {
                    out.put("guestConnected", guest.connected).put("guestValidated", guest.validated)
                            .put("ready", validated && guest.matches(servers));
                }
            } catch (JSONException impossible) { throw new AssertionError(impossible); }
            return out;
        }
    }

    private static Host read(ConnectivityManager cm) {
        try {
            Network network = cm.getActiveNetwork();
            if (network != null) {
                NetworkCapabilities caps = cm.getNetworkCapabilities(network);
                LinkProperties links = cm.getLinkProperties(network);
                if (network.equals(cm.getActiveNetwork())) return new Host(network, caps, links);
            }
        } catch (RuntimeException ignored) { /* offline startup is allowed */ }
        return new Host(null, null, null);
    }

    static void prepare(Context context, File instance) throws IOException {
        Host host = read(context.getSystemService(ConnectivityManager.class));
        String list = host.servers.isEmpty() ? "" : host.servers.replace(',', '\n') + "\n";
        AtomicFile file = new AtomicFile(new File(instance, "lite-dns"));
        FileOutputStream stream = file.startWrite();
        try {
            stream.write(list.getBytes(StandardCharsets.US_ASCII));
            file.finishWrite(stream);
        } catch (IOException ex) { file.failWrite(stream); throw ex; }
    }

    // NetworkCallback delivers several events per switch. Coalesce them before
    // sampling the default link. Signal changes alone never issue a guest command.
    private final class Watch extends ConnectivityManager.NetworkCallback implements Runnable {
        private final Helper owner;
        Watch(Helper owner) { this.owner = owner; }
        private volatile Host host = read(cm);
        private volatile JSONObject report = host.report(null, "pending");
        private boolean registered;
        private final Runnable followUp = () -> { if (watch == this) changed.run(); };

        private void schedule() {
            if (watch != this) return;
            events.removeCallbacks(this);
            events.postDelayed(this, 250);
        }
        @Override public void onAvailable(Network network) { schedule(); }
        @Override public void onLost(Network network) { schedule(); }
        @Override public void onLinkPropertiesChanged(Network n, LinkProperties links) { schedule(); }
        @Override public void onCapabilitiesChanged(Network n, NetworkCapabilities caps) { schedule(); }
        @Override public void run() {
            if (watch != this) return;
            Host next = read(cm);
            synchronized (this) {
                if (watch != this || next.same(host)) return;
                host = next;
                report = next.report(null, "pending");
            }
            changed.run();
        }
    }

    // Start/stop are serialized with the provider session. A prior worker can only
    // write to its own Watch, never to a replacement instance.
    void start(Helper owner) {
        stop();
        Watch current = new Watch(owner);
        watch = current;
        try {
            cm.registerDefaultNetworkCallback(current);
            current.registered = true;
        } catch (RuntimeException ignored) { /* status refresh still samples the link */ }
    }

    void stop() {
        Watch old = watch;
        watch = null;
        if (old == null) return;
        events.removeCallbacks(old);
        events.removeCallbacks(old.followUp);
        if (old.registered) try { cm.unregisterNetworkCallback(old); }
        catch (RuntimeException ignored) {}
    }

    JSONObject describe() {
        Watch current = watch;
        return current == null ? null : current.report;
    }

    // Called on LiteProvider's worker after boot. No addresses, identifiers or
    // guest command output are returned to the external status API.
    JSONObject check(File instance, Helper engine, String output) {
        Watch current = watch;
        if (current == null || current.owner != engine) return new JSONObject();
        Host host = read(cm);
        synchronized (current) { current.host = host; }
        GuestLink link = GuestLink.parse(output);
        String state;
        if (host.servers.isEmpty()) state = host.ipv6Only ? "unsupported" : "unavailable";
        else if (link.matches(host.servers)) state = "synced";
        else {
            try {
                if (watch != current || host != current.host) return new JSONObject();
                String answer = new GuestFiles(instance, engine, false).runNetwork(context, host.servers);
                String marker = "";
                for (String line : answer.split("\n"))
                    if (line.startsWith("LITE_DNS=")) marker = line.substring(9).trim();
                if ("submitted".equals(marker)) {
                    String readback = engine.call("exec", instance.getName(), "4000", "/system/bin/sh", "-c",
                            "dumpsys connectivity | grep -E 'Active default network:|NetworkAgentInfo.*InterfaceName: eth0' | head -6");
                    link = GuestLink.parse(readback.startsWith("exit=0\n") ? readback : "");
                    state = link.matches(host.servers) ? "updated" : "pending";
                    if ("pending".equals(state)) {
                        events.removeCallbacks(current.followUp);
                        events.postDelayed(current.followUp, 1500);
                    }
                } else if ("unchanged".equals(marker)) state = "pending";
                else state = "unsupported".equals(marker) ? "unsupported" : "failed";
            } catch (Exception e) { state = "failed"; }
        }
        synchronized (current) {
            if (watch != current || host != current.host) return new JSONObject();
            current.report = host.report(link, state);
            return current.report;
        }
    }
}
