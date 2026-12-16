// SPDX-License-Identifier: GPL-3.0-only
package com.jdkshen.aijspro.lite;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** One connection from a Lineage 20 connectivity dump. Never mix default network
 * IDs, capabilities or DNS from a previous/disconnected agent with a new one. */
final class GuestLink {
    private static final Pattern DEFAULT = Pattern.compile("(?m)^\\s*Active default network: *(\\d+)\\s*$");
    private static final Pattern AGENT = Pattern.compile("NetworkAgentInfo\\{network\\{(\\d+)\\}");
    private static final Pattern DNS = Pattern.compile("DnsAddresses:\\s*\\[([^]]*)\\]");
    private static final Pattern VALIDATED = Pattern.compile("\\bCapabilities: [A-Z0-9_&]*\\bVALIDATED\\b");
    final boolean connected, validated;
    private final String dns;

    private GuestLink(boolean connected, boolean validated, String dns) {
        this.connected = connected;
        this.validated = validated;
        this.dns = dns;
    }

    static GuestLink parse(String output) {
        Matcher route = DEFAULT.matcher(output);
        if (route.find()) {
            for (String line : output.split("\n")) {
                Matcher id = AGENT.matcher(line);
                if (!id.find() || !id.group(1).equals(route.group(1)) ||
                        !line.contains("Ethernet CONNECTED") || !line.contains("InterfaceName: eth0 ")) continue;
                Matcher addresses = DNS.matcher(line);
                List<String> parsed = new ArrayList<>();
                if (addresses.find()) {
                    for (String address : addresses.group(1).trim().split("[\\s,]+")) {
                        if (address.startsWith("/")) address = address.substring(1);
                        if (!address.isEmpty()) parsed.add(address);
                    }
                }
                return new GuestLink(true, VALIDATED.matcher(line).find(), String.join(",", parsed));
            }
        }
        return new GuestLink(false, false, "");
    }

    boolean matches(String servers) {
        return connected && !dns.isEmpty() && dns.equals(servers);
    }
}
