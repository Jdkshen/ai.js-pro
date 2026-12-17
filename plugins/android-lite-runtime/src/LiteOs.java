// SPDX-License-Identifier: GPL-3.0-only
package com.jdkshen.aijspro.lite;

/** Linux constants not exposed by android.system.OsConstants before API 27. */
final class LiteOs {
    private LiteOs() {}
    /** Linux O_CLOEXEC = 02000000 (same value on all Android ABIs). */
    static final int O_CLOEXEC = 0x80000;
}
