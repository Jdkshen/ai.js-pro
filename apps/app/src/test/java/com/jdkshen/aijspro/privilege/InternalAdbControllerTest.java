package com.jdkshen.aijspro.privilege;

import org.junit.Assume;
import org.junit.Test;

import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.NetworkInterface;
import java.util.Collections;
import java.util.Enumeration;

import static org.junit.Assert.fail;

/** The bootstrap command must only be sent to a numeric address owned by this device. */
public class InternalAdbControllerTest {
    @Test public void acceptsIpv4AndIpv6LoopbackWithoutDns() throws Exception {
        InternalAdbController.requireLocalHost("127.0.0.1");
        InternalAdbController.requireLocalHost("::1");
        InternalAdbController.requireLocalHost("0:0:0:0:0:0:0:1");
    }

    @Test public void acceptsAnAssignedNumericInterfaceAddress() throws Exception {
        String assigned = null;
        Enumeration<NetworkInterface> interfaces = NetworkInterface.getNetworkInterfaces();
        if (interfaces != null) {
            outer: for (NetworkInterface nic : Collections.list(interfaces)) {
                for (InetAddress address : Collections.list(nic.getInetAddresses())) {
                    if (address instanceof Inet4Address && !address.isLoopbackAddress()
                            && !address.isAnyLocalAddress() && !address.isMulticastAddress()) {
                        assigned = address.getHostAddress();
                        break outer;
                    }
                }
            }
        }
        Assume.assumeTrue("This JVM has no assigned non-loopback IPv4 address", assigned != null);
        InternalAdbController.requireLocalHost(assigned);
    }

    @Test public void rejectsAnotherHostsNumericAddress() throws Exception {
        int checked = 0;
        for (String host : new String[]{"192.0.2.1", "198.51.100.7", "203.0.113.9", "2001:db8::1"}) {
            // TEST-NET addresses are normally unassigned. Keep the test valid even on
            // a deliberately configured lab machine using one of these addresses.
            if (NetworkInterface.getByInetAddress(InetAddress.getByName(host)) != null) continue;
            expectRejected(host);
            checked++;
        }
        Assume.assumeTrue("All reserved test endpoints are assigned to this JVM", checked > 0);
    }

    @Test public void rejectsNamesBeforeAnyDnsLookup() throws Exception {
        for (String host : new String[]{"localhost", "localhost.localdomain", "example.invalid",
                "127.0.0.1.example.invalid", "0x7f000001", "2130706433"}) {
            expectRejected(host);
        }
    }

    @Test public void rejectsWildcardMulticastAndUnspecifiedAddresses() throws Exception {
        for (String host : new String[]{"*", "0.0.0.0", "::", "0:0:0:0:0:0:0:0",
                "255.255.255.255", "224.0.0.1", "ff02::1"}) {
            expectRejected(host);
        }
    }

    @Test public void rejectsMalformedIpv4AndEndpointSyntax() throws Exception {
        for (String host : new String[]{"", "127.1", "127.0.1", "127.0.0", "127.0.0.1.1",
                "256.0.0.1", "127.0.0.999", "-1.0.0.1", "+127.0.0.1", "127..0.1",
                "127.0.0.1:5555", "http://127.0.0.1", "127.0.0.1/24", "127.0.0.1\u0000",
                " 127.0.0.1", "127.0.0.1 "}) {
            expectRejected(host);
        }
    }

    private static void expectRejected(String host) throws Exception {
        try {
            InternalAdbController.requireLocalHost(host);
            fail("Accepted a non-local or non-numeric ADB endpoint: " + host);
        } catch (IllegalArgumentException expected) {
            // A syntax/locality rejection is the contract. DNS/network exceptions do
            // not count as rejection: validation must never try to resolve a name.
        }
    }
}
