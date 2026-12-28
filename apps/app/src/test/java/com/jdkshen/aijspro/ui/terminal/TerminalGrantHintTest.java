package com.jdkshen.aijspro.ui.terminal;

import org.junit.Test;
import static org.junit.Assert.*;

public class TerminalGrantHintTest {
    private static final String PKG = "com.jdkshen.aijspro";
    private static final String GRANT = "pm grant " + PKG + " android.permission.WRITE_SECURE_SETTINGS";

    @Test public void missingManifestBeatsTransportHint() {
        assertTrue(TerminalGrantHint.afterFailure("adb shell " + GRANT, PKG, true, () -> false).contains("未声明"));
        assertTrue(TerminalGrantHint.afterFailure(GRANT, PKG, false, () -> false).contains("未声明"));
    }

    @Test public void computerPrefixAndWrongBackendAreExplained() {
        assertTrue(TerminalGrantHint.afterFailure("adb shell " + GRANT, PKG, false, () -> true).contains("去掉"));
        assertTrue(TerminalGrantHint.afterFailure(GRANT, PKG, true, () -> true).contains("内置 ADB"));
        assertTrue(TerminalGrantHint.afterFailure(GRANT.replace("grant", "grant --user 0"), PKG, false, () -> true).contains("id -u"));
        assertTrue(TerminalGrantHint.afterFailure(GRANT.replace(PKG, "包名"), PKG, false, () -> true).contains(PKG));
    }

    @Test public void otherCommandsDoNotReadOrDiagnoseOurManifest() {
        for (String other : new String[]{"id", GRANT.replace(PKG,"com.example.other"), GRANT + " && echo ok",
                GRANT.replace("grant","revoke"), "echo " + GRANT}) {
            assertEquals("", TerminalGrantHint.afterFailure(other, PKG, true, () -> { throw new AssertionError(); }));
        }
        assertFalse(TerminalGrantHint.afterFailure(GRANT, PKG, false, () -> null).contains("未声明"));
    }

    @Test public void onlySilentGenericCommandsNeedAnExitLine() {
        for (String command : new String[]{"true", GRANT.replace(PKG, "com.example"), "adb shell " + GRANT,
                GRANT + "; true", "echo " + GRANT}) {
            assertTrue(TerminalGrantHint.afterSuccess(command, PKG, false, 0,
                    () -> { throw new AssertionError(); }).contains("退出码 0"));
            assertEquals("", TerminalGrantHint.afterSuccess(command, PKG, true, 0,
                    () -> { throw new AssertionError(); }));
        }
    }

    @Test public void permissionReadbackDistinguishesGrantRevokeAndMismatch() {
        String revoke = GRANT.replace("grant", "revoke");
        assertTrue(TerminalGrantHint.afterSuccess(GRANT, PKG, false, 0, () -> true).contains("已授权"));
        assertTrue(TerminalGrantHint.afterSuccess(GRANT, PKG, true, 0, () -> false).contains("与命令预期不符"));
        assertTrue(TerminalGrantHint.afterSuccess(revoke, PKG, false, 0, () -> false).contains("未授权"));
        assertTrue(TerminalGrantHint.afterSuccess(revoke, PKG, false, 0, () -> true).contains("与命令预期不符"));
        assertTrue(TerminalGrantHint.afterSuccess(GRANT, PKG, false, 0, () -> null).contains("无法核验"));
    }

    @Test public void explicitOtherProfileMustNotUseLocalPermissionState() {
        String other = GRANT.replace("grant", "grant --user 999");
        assertTrue(TerminalGrantHint.afterSuccess(other, PKG, false, 0,
                () -> { throw new AssertionError(); }).contains("用户 999，未核验"));
        assertTrue(TerminalGrantHint.afterSuccess(other, PKG, false, 999, () -> true).contains("已授权"));
        assertTrue(TerminalGrantHint.afterSuccess(GRANT.replace("grant", "grant --user current"),
                PKG, false, 0, () -> false).contains("用户 0）WRITE_SECURE_SETTINGS 未授权"));
    }
}
