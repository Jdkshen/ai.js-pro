/* SPDX-License-Identifier: Apache-2.0 */
package com.jdkshen.aijspro.privilege.component;

import android.security.keystore.KeyGenParameterSpec;
import android.security.keystore.KeyProperties;
import org.json.JSONObject;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.security.*;
import java.security.spec.RSAKeyGenParameterSpec;
import java.util.Arrays;
import javax.crypto.*;
import javax.crypto.spec.GCMParameterSpec;

/** Downloadable, no-root wireless ADB client. Never call on Android's main thread. */
public final class AdbComponent {
    private static volatile String loadedLibrary;
    private static final int MAX_TIMEOUT = 120000;
    private AdbComponent() {}

    public static String ping() { return "privilege-adb/1.0.1"; }
    /** Probe only loads this component classloader's native library; no socket or identity access. */
    public static boolean nativePing() {
        try {
            if (loadedLibrary == null) System.loadLibrary("adb");
            return protocolVersionNative() == 1;
        } catch (Throwable unavailable) { return false; }
    }
    public static Object loadDefault(android.content.Context host, android.content.Context pluginContext,
                                     Object runtime, Object scope) { return new AdbComponent(); }

    /** Pairing port is the port in the system's pairing-code dialog, NOT its connect port. */
    public static String pair(String host, int port, String code, String privateKeyDir,
                              String libraryPath, int timeoutMs) {
        byte[] key = null;
        try {
            validate(host, port, timeoutMs);
            if (code == null || !code.matches("[0-9]{6}")) throw new IllegalArgumentException("INVALID_PAIRING_CODE");
            load(libraryPath);
            key = identity(privateKeyDir);
            byte[] password = code.getBytes(StandardCharsets.US_ASCII);
            try { pairNative(host, port, password, key, timeoutMs); }
            finally { Arrays.fill(password, (byte) 0); }
            return new JSONObject().put("ok", true).put("paired", true).put("transport", "adb-tls")
                    .put("requiresConnectPort", true).toString();
        } catch (Throwable e) { return failure(e); }
        finally { if (key != null) Arrays.fill(key, (byte) 0); }
    }

    /** Runs one shell_v2 command using the identity already trusted by Android's adbd. */
    public static String shell(String host, int port, String command, String privateKeyDir,
                               String libraryPath, int timeoutMs) {
        byte[] key = null;
        try {
            validate(host, port, timeoutMs);
            if (command == null || command.isEmpty() || command.indexOf('\0') >= 0
                    || command.getBytes(StandardCharsets.UTF_8).length > 16384)
                throw new IllegalArgumentException("INVALID_COMMAND");
            load(libraryPath);
            key = identity(privateKeyDir);
            byte[][] result = shellNative(host, port, command.getBytes(StandardCharsets.UTF_8), key, timeoutMs);
            int exit = result[2][0] & 255;
            return new JSONObject().put("ok", exit == 0).put("connected", true).put("transport", "adb-tls")
                    .put("exitCode", exit).put("stdout", new String(result[0], StandardCharsets.UTF_8))
                    .put("stderr", new String(result[1], StandardCharsets.UTF_8)).put("truncated", false).toString();
        } catch (Throwable e) { return failure(e); }
        finally { if (key != null) Arrays.fill(key, (byte) 0); }
    }

    private static void validate(String host, int port, int timeout) {
        // Only numeric IPs: DNS lookup can exceed the caller's total deadline.
        if (host == null || host.length() > 64 || !host.matches("[0-9a-fA-F:.]+"))
            throw new IllegalArgumentException("INVALID_HOST");
        if (port < 1 || port > 65535) throw new IllegalArgumentException("INVALID_PORT");
        if (timeout < 500 || timeout > MAX_TIMEOUT) throw new IllegalArgumentException("INVALID_TIMEOUT");
    }

    private static synchronized void load(String supplied) throws IOException {
        if (supplied == null) throw new IOException("LIBRARY_PATH_REQUIRED");
        File file = new File(supplied);
        if (file.isDirectory()) file = new File(file, "libadb.so");
        String path = file.getCanonicalPath();
        if (!file.isFile() || !file.isAbsolute() || !file.getName().equals("libadb.so"))
            throw new IOException("INVALID_LIBRARY_PATH");
        if (loadedLibrary != null) {
            if (!loadedLibrary.equals(path)) throw new IOException("COMPONENT_RESTART_REQUIRED");
            return;
        }
        System.load(path);
        loadedLibrary = path;
    }

    private static synchronized byte[] identity(String supplied) throws Exception {
        if (supplied == null) throw new IOException("PRIVATE_KEY_DIRECTORY_REQUIRED");
        File dir = new File(supplied).getCanonicalFile();
        String path = dir.getPath();
        // Identity must never be placed on shared/external storage or inside a downloadable component.
        if (!(path.startsWith("/data/user/") || path.startsWith("/data/user_de/") || path.startsWith("/data/data/")))
            throw new IOException("PRIVATE_KEY_DIRECTORY_REQUIRED");
        if (!dir.isDirectory() && !dir.mkdirs()) throw new IOException("KEY_STORAGE_UNAVAILABLE");
        // The class can be loaded from more than one app process; serialize identity creation on disk.
        try (RandomAccessFile lockFile = new RandomAccessFile(new File(dir, "adb-identity.lock"), "rw");
             java.nio.channels.FileLock ignored = lockFile.getChannel().lock()) {
            return identityLocked(dir);
        }
    }

    private static byte[] identityLocked(File dir) throws Exception {
        String path = dir.getPath();
        File file = new File(dir, "adb-identity.pk8.aesgcm");
        String alias = "aijspro.adb." + Integer.toHexString(path.hashCode());
        KeyStore store = KeyStore.getInstance("AndroidKeyStore");
        store.load(null);
        boolean exists = file.exists();
        Key secret = store.getKey(alias, null);
        // Do not silently replace a lost/invalid identity: the previous pairing would stop working.
        if (secret == null && exists) throw new IOException("IDENTITY_KEY_UNAVAILABLE_REPAIR_REQUIRED");
        if (secret == null) {
            KeyGenerator generator = KeyGenerator.getInstance("AES", "AndroidKeyStore");
            generator.init(new KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_ENCRYPT | KeyProperties.PURPOSE_DECRYPT)
                    .setBlockModes(KeyProperties.BLOCK_MODE_GCM).setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                    .setKeySize(256).build());
            secret = generator.generateKey();
        }
        Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
        if (exists) {
            if (file.length() < 29 || file.length() > 8192) throw new IOException("IDENTITY_CORRUPT_REPAIR_REQUIRED");
            byte[] bytes = new byte[(int) file.length()];
            try (DataInputStream input = new DataInputStream(new FileInputStream(file))) { input.readFully(bytes); }
            try {
                cipher.init(Cipher.DECRYPT_MODE, secret, new GCMParameterSpec(128, bytes, 0, 12));
                try { return cipher.doFinal(bytes, 12, bytes.length - 12); }
                catch (GeneralSecurityException error) { throw new IOException("IDENTITY_CORRUPT_REPAIR_REQUIRED"); }
            } finally { Arrays.fill(bytes, (byte) 0); }
        }
        KeyPairGenerator generator = KeyPairGenerator.getInstance("RSA");
        generator.initialize(new RSAKeyGenParameterSpec(2048, RSAKeyGenParameterSpec.F4));
        byte[] key = generator.generateKeyPair().getPrivate().getEncoded();
        File temporary = File.createTempFile("adb-identity-", ".tmp", dir);
        try {
            if (!temporary.setReadable(false, false) || !temporary.setWritable(false, false)
                    || !temporary.setReadable(true, true) || !temporary.setWritable(true, true))
                throw new IOException("KEY_STORAGE_PERMISSIONS");
            cipher.init(Cipher.ENCRYPT_MODE, secret);
            byte[] sealed = cipher.doFinal(key);
            try (FileOutputStream output = new FileOutputStream(temporary)) {
                output.write(cipher.getIV()); output.write(sealed); output.getFD().sync();
            } finally { Arrays.fill(sealed, (byte) 0); }
            if (!temporary.renameTo(file)) throw new IOException("KEY_STORAGE_UNAVAILABLE");
            return key;
        } catch (Throwable error) { Arrays.fill(key, (byte) 0); throw error; }
        finally { if (temporary.exists()) temporary.delete(); }
    }

    private static String failure(Throwable error) {
        String message = error.getMessage();
        // Only allow our fixed machine codes, never arbitrary native/TLS/provider messages or secrets.
        String code = message != null && message.matches("[A-Z][A-Z0-9_]{2,80}") ? message : "ADB_COMPONENT_ERROR";
        try { return new JSONObject().put("ok", false).put("error", code)
                .put("errorType", error.getClass().getSimpleName()).toString(); }
        catch (Exception ignored) { return "{\"ok\":false,\"error\":\"ADB_COMPONENT_ERROR\"}"; }
    }

    private static native void pairNative(String host, int port, byte[] code, byte[] privateKey, int timeoutMs) throws IOException;
    private static native byte[][] shellNative(String host, int port, byte[] command, byte[] privateKey, int timeoutMs) throws IOException;
    private static native int protocolVersionNative();
}
