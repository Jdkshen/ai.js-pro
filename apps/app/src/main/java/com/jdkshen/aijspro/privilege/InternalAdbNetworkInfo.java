package com.jdkshen.aijspro.privilege;

import java.net.InetAddress;
import java.net.NetworkInterface;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;

/** Local interface metadata only; does not send packets or resolve DNS names. */
final class InternalAdbNetworkInfo {
    static final class Address {
        final String networkInterface;
        final InetAddress address;
        Address(String networkInterface, InetAddress address) { this.networkInterface = networkInterface; this.address = address; }
        String literal() { return address.getHostAddress(); }
    }
    final List<Address> addresses;
    final String deviceIp;

    InternalAdbNetworkInfo(List<Address> supplied) {
        ArrayList<Address> local = new ArrayList<>();
        for (Address item : supplied) if (item != null && item.address != null && !item.address.isAnyLocalAddress()
                && !item.address.isLoopbackAddress() && !item.address.isMulticastAddress()) local.add(item);
        local.sort(Comparator.comparingInt(InternalAdbNetworkInfo::rank).reversed()
                .thenComparing(Address::literal));
        addresses = Collections.unmodifiableList(local);
        deviceIp = local.isEmpty() ? "" : local.get(0).literal();
    }

    static InternalAdbNetworkInfo empty() { return new InternalAdbNetworkInfo(Collections.emptyList()); }

    static InternalAdbNetworkInfo read() throws Exception {
        ArrayList<Address> local = new ArrayList<>();
        java.util.Enumeration<NetworkInterface> networks = NetworkInterface.getNetworkInterfaces();
        if (networks != null) for (NetworkInterface network : Collections.list(networks)) {
            if (!network.isUp() || network.isLoopback()) continue;
            for (InetAddress address : Collections.list(network.getInetAddresses())) local.add(new Address(network.getName(), address));
        }
        return new InternalAdbNetworkInfo(local);
    }

    InetAddress match(List<InetAddress> candidates) {
        if (candidates == null) return null;
        // Prefer the same actual interface address shown in deviceIp; scope strings
        // may differ between mDNS and NetworkInterface, so match address bytes.
        for (Address own : addresses) for (InetAddress candidate : candidates)
            if (InternalAdbPairingPolicy.localAddress(candidate, Collections.singletonList(own.address))) return own.address;
        for (InetAddress candidate : candidates) if (candidate != null && candidate.isLoopbackAddress()) return candidate;
        return null;
    }

    boolean contains(InetAddress candidate) {
        if (candidate != null && candidate.isLoopbackAddress()) return true;
        ArrayList<InetAddress> values = new ArrayList<>();
        for (Address address : addresses) values.add(address.address);
        return InternalAdbPairingPolicy.localAddress(candidate, values);
    }

    static InetAddress numericHost(String supplied) throws Exception {
        if (supplied == null || supplied.isEmpty() || supplied.length() > 128) throw new IllegalArgumentException("只支持本机数字 IP 地址");
        String host = supplied;
        int scope = host.indexOf('%');
        if (scope >= 0) {
            if (!host.substring(scope + 1).matches("[A-Za-z0-9_.-]{1,32}")) throw new IllegalArgumentException("IPv6 scope 无效");
            host = host.substring(0, scope);
        }
        if (host.contains(":")) {
            if (!host.matches("[0-9a-fA-F:.]+")) throw new IllegalArgumentException("只支持本机数字 IP 地址");
            try { return InetAddress.getByName(host); } // Numeric IPv6 only; no DNS lookup.
            catch (java.net.UnknownHostException invalid) { throw new IllegalArgumentException("IPv6 地址无效"); }
        }
        if (scope >= 0 || !host.matches("[0-9]+\\.[0-9]+\\.[0-9]+\\.[0-9]+")) throw new IllegalArgumentException("只支持本机数字 IP 地址");
        String[] octets = host.split("\\.", -1); byte[] bytes = new byte[4];
        for (int i = 0; i < 4; i++) {
            int value;
            try { value = Integer.parseInt(octets[i]); } catch (NumberFormatException invalid) { throw new IllegalArgumentException("IPv4 地址无效"); }
            if (value < 0 || value > 255) throw new IllegalArgumentException("IPv4 地址无效");
            bytes[i] = (byte) value;
        }
        return InetAddress.getByAddress(bytes);
    }

    private static int rank(Address address) {
        String name = address.networkInterface == null ? "" : address.networkInterface.toLowerCase(Locale.ROOT);
        int rank = name.startsWith("wlan") || name.startsWith("wifi") ? 100
                : name.startsWith("eth") || name.startsWith("en") ? 80
                : name.startsWith("tun") || name.startsWith("tap") || name.startsWith("wg") ? 0 : 40;
        return rank + (address.address.getAddress().length == 4 ? 20 : address.address.isLinkLocalAddress() ? -40 : 5);
    }
}
