package com.aijs.editor.theme;

/** Native workspace roles, checked against flutter-ui/lib/workspace_palette.dart. */
public final class WorkspaceColors {
    public static final float DISABLED_ALPHA = 0.38f;
    public static final int LIGHT_CANVAS = 0xFFF3F4F9;
    public static final int DARK_CANVAS = 0xFF101117;
    private static final WorkspaceColors LIGHT = new WorkspaceColors(false);
    private static final WorkspaceColors DARK = new WorkspaceColors(true);

    public final int canvas, accent, onAccent, divider, outline, field, error;
    public final int background, drawer, toolbar, tabs, selectedTool;
    public final int primary, secondary, icons, popup, status, navigation, scrim;

    private WorkspaceColors(boolean dark) {
        canvas = dark ? DARK_CANVAS : LIGHT_CANVAS;
        accent = dark ? 0xFFB4A8FF : 0xFF5949C3;
        onAccent = dark ? 0xFF241B51 : 0xFFFFFFFF;
        divider = dark ? 0xFF2B2D38 : 0xFFE9EAF0;
        outline = dark ? 0xFF2D2F3D : 0xFFE5E6EF;
        field = dark ? 0xFF222431 : 0xFFF5F5FA;
        error = dark ? 0xFFFFAEB3 : 0xFFA1273E;
        drawer = dark ? 0xFF1B1D28 : 0xFFFDFDFF;
        popup = dark ? 0xFF191B24 : 0xFFFFFFFF;
        background = popup;
        toolbar = drawer;
        tabs = canvas;
        selectedTool = dark ? 0xFF24223B : 0xFFF3F2FD;
        primary = dark ? 0xFFF4F4FC : 0xFF1C1E2A;
        secondary = dark ? 0xFFBAC0D0 : 0xFF505365;
        icons = secondary;
        status = canvas;
        navigation = canvas;
        scrim = dark ? 0x78000000 : 0x33000000;
    }

    public static WorkspaceColors get(boolean dark) { return dark ? DARK : LIGHT; }
}
