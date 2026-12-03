/* SPDX-License-Identifier: Apache-2.0 */
import com.jdkshen.aijspro.privilege.component.AdbComponent;
import org.json.JSONObject;
public final class AdbComponentContractTest {
    private static int checks;
    private static void error(String expected, String actual) throws Exception {
        JSONObject json = new JSONObject(actual);
        if (json.getBoolean("ok") || !expected.equals(json.getString("error"))) throw new AssertionError(actual);
        if (actual.contains("123456") || actual.contains("PRIVATE_SECRET_MARKER")) throw new AssertionError("secret leak");
        ++checks;
    }
    public static void main(String[] args) throws Exception {
        if (args.length != 0 && !AdbComponent.ping().equals("privilege-adb/" + args[0])) throw new AssertionError("component version mismatch");
        Class<?>[] signature = {String.class,int.class,String.class,String.class,String.class,int.class};
        if (AdbComponent.class.getMethod("pair", signature).getReturnType() != String.class
                || AdbComponent.class.getMethod("shell", signature).getReturnType() != String.class) throw new AssertionError("ABI");
        if (AdbComponent.nativePing()) throw new AssertionError("claimed native loaded before loading");
        error("INVALID_HOST", AdbComponent.pair("example.com", 1234, "123456", "PRIVATE_SECRET_MARKER", "missing", 1000));
        error("INVALID_HOST", AdbComponent.pair("127.0.0.1\n", 1234, "123456", "x", "missing", 1000));
        error("INVALID_PORT", AdbComponent.pair("127.0.0.1", 0, "123456", "x", "missing", 1000));
        error("INVALID_PORT", AdbComponent.shell("::1", 65536, "PRIVATE_SECRET_MARKER", "x", "missing", 1000));
        error("INVALID_TIMEOUT", AdbComponent.pair("127.0.0.1", 1234, "123456", "x", "missing", 499));
        error("INVALID_TIMEOUT", AdbComponent.pair("127.0.0.1", 1234, "123456", "x", "missing", 120001));
        error("INVALID_PAIRING_CODE", AdbComponent.pair("127.0.0.1", 1234, "12345x", "x", "missing", 1000));
        error("INVALID_PAIRING_CODE", AdbComponent.pair("127.0.0.1", 1234, null, "x", "missing", 1000));
        error("INVALID_COMMAND", AdbComponent.shell("127.0.0.1", 1234, "", "x", "missing", 1000));
        error("INVALID_COMMAND", AdbComponent.shell("127.0.0.1", 1234, "a\0b", "x", "missing", 1000));
        error("INVALID_COMMAND", AdbComponent.shell("127.0.0.1", 1234, new String(new char[16385]).replace('\0','a'), "x", "missing", 1000));
        error("LIBRARY_PATH_REQUIRED", AdbComponent.shell("127.0.0.1", 1234, "id", "PRIVATE_SECRET_MARKER", null, 1000));
        error("INVALID_LIBRARY_PATH", AdbComponent.shell("127.0.0.1", 1234, "id", "PRIVATE_SECRET_MARKER", "missing", 1000));
        System.out.println("Public API ABI + " + checks + " input/error/redaction checks passed");
    }
}
