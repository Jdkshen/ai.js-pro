package com.jdkshen.aijspro.privilege;

import org.junit.Test;
import java.net.InetAddress;
import java.util.Arrays;
import java.util.Collections;
import static org.junit.Assert.*;

public class InternalAdbNetworkInfoTest {
    private InetAddress ip(int last) throws Exception { return InetAddress.getByAddress(new byte[]{(byte) 192, (byte) 168, 10, (byte) last}); }

    @Test public void showsWifiAddressInsteadOfLoopbackVpnOrCellular() throws Exception {
        InternalAdbNetworkInfo info = new InternalAdbNetworkInfo(Arrays.asList(
                new InternalAdbNetworkInfo.Address("tun0", InetAddress.getByAddress(new byte[]{10, 0, 0, 1})),
                new InternalAdbNetworkInfo.Address("rmnet0", InetAddress.getByAddress(new byte[]{10, 1, 0, 1})),
                new InternalAdbNetworkInfo.Address("lo", InetAddress.getByAddress(new byte[]{127, 0, 0, 1})),
                new InternalAdbNetworkInfo.Address("wlan0", ip(5))));
        assertEquals("192.168.10.5", info.deviceIp);
        assertEquals(3, info.addresses.size());
        assertEquals("", InternalAdbNetworkInfo.empty().deviceIp);
    }

    @Test public void filtersOtherLanDevicesAndChecksEveryResolvedAddress() throws Exception {
        InternalAdbNetworkInfo info = new InternalAdbNetworkInfo(Collections.singletonList(new InternalAdbNetworkInfo.Address("wlan0", ip(5))));
        assertFalse(info.contains(ip(4)));
        assertNull(info.match(Collections.singletonList(ip(4))));
        assertEquals(ip(5), info.match(Arrays.asList(ip(4), ip(5))));
        assertTrue(info.contains(ip(5)));
    }

    @Test public void acceptsLocalIpv6LiteralScopeWithoutDns() throws Exception {
        InetAddress address = InternalAdbNetworkInfo.numericHost("fe80::7%wlan0");
        assertArrayEquals(address.getAddress(), InternalAdbNetworkInfo.numericHost("fe80::7%24").getAddress());
        assertEquals("192.168.10.5", InternalAdbNetworkInfo.numericHost("192.168.10.5").getHostAddress());
        assertTrue(InternalAdbNetworkInfo.numericHost("::1").isLoopbackAddress());
    }

    @Test public void rejectsNamesUrlsPortSuffixesAndMalformedAddresses() throws Exception {
        for (String host : new String[]{null, "", "localhost", "phone.local", "https://192.168.10.5", "192.168.10.5:41537",
                "127.0.0.1:5555", "[::1]", "[fe80::7%wlan0]", "[::1]:5555", "1:2:3:4:5:6:7:8:9",
                "999.168.10.5", "1.2.3", "1.2.3.4.5", "fe80::7%wlan0;id", "127.0.0.1%wlan0", "192.168.10.5\n"}) {
            try { InternalAdbNetworkInfo.numericHost(host); fail("invalid numeric address accepted"); }
            catch (IllegalArgumentException expected) { }
        }
    }
}
