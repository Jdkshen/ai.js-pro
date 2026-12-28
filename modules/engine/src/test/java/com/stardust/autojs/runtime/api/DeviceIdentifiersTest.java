package com.stardust.autojs.runtime.api;

import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;

public class DeviceIdentifiersTest {
    @Test public void emptyAndRedactedValuesAreNotIdentifiers() {
        for (String missing : new String[]{null, "", "  ", "null", "UNKNOWN", "00", "-1"}) {
            assertNull(DeviceIdentifiers.imei(missing));
            assertNull(DeviceIdentifiers.wifiMac(missing));
        }
        assertNull(DeviceIdentifiers.imei("000000000000000"));
        assertNull(DeviceIdentifiers.wifiMac("02:00:00:00:00:00"));
        assertNull(DeviceIdentifiers.wifiMac("00:00:00:00:00:00"));
    }

    @Test public void imeiIsNotAnArbitraryPhoneId() {
        assertNull(DeviceIdentifiers.imei("A123456789FFFF"));
        assertNull(DeviceIdentifiers.imei("1234567890123456"));
        assertEquals("012345678901234", DeviceIdentifiers.imei(" 012345678901234 "));
    }

    @Test public void wifiMacKeepsRealAndRandomizedStationAddresses() {
        assertNull(DeviceIdentifiers.wifiMac("ff:ff:ff:ff:ff:ff"));
        assertNull(DeviceIdentifiers.wifiMac("01:23:45:67:89:ab"));
        assertNull(DeviceIdentifiers.wifiMac("a2:34:56:78:90"));
        assertEquals("00:11:22:33:44:55", DeviceIdentifiers.wifiMac("00:11:22:33:44:55"));
        assertEquals("02:ab:cd:12:34:56", DeviceIdentifiers.wifiMac("02:ab:cd:12:34:56\n"));
    }
}
