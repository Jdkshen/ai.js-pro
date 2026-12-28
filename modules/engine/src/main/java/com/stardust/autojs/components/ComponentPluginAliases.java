package com.stardust.autojs.components;

/** Stable script names for the bundled file components. Other SDK packages remain third party. */
public final class ComponentPluginAliases {
    public static final String OCR_PACKAGE = "org.autojs.autojspro.plugin.ocr";
    public static final String APKBUILDER_PACKAGE = "com.jdkshen.apkbuilder.plugin";
    public static final String XIANGQI_PACKAGE = "com.jdkshen.xiangqi.plugin";

    public static final String FFMPEG_PACKAGE = "org.autojs.plugin.ffmpeg";
    private static final java.util.List<String> IDS = java.util.Collections.unmodifiableList(
            java.util.Arrays.asList("ocr", "apkbuilder", "xiangqi", "ffmpeg"));

    private ComponentPluginAliases() { }

    /** Script-capable file components only. Data-only assets have their own catalog. */
    public static java.util.List<String> knownIds() { return IDS; }

    public static boolean isKnownId(String id) { return IDS.contains(id); }

    public static String idForPackage(String name) {
        if (OCR_PACKAGE.equals(name) || "ocr".equals(name)) return "ocr";
        if (APKBUILDER_PACKAGE.equals(name) || "apkbuilder".equals(name)) return "apkbuilder";
        if (XIANGQI_PACKAGE.equals(name) || "xiangqi".equals(name)) return "xiangqi";
        if (FFMPEG_PACKAGE.equals(name) || "ffmpeg".equals(name)) return "ffmpeg";
        return null;
    }

    public static String packageForId(String id) {
        if ("ocr".equals(id)) return OCR_PACKAGE;
        if ("apkbuilder".equals(id)) return APKBUILDER_PACKAGE;
        if ("xiangqi".equals(id)) return XIANGQI_PACKAGE;
        if ("ffmpeg".equals(id)) return FFMPEG_PACKAGE;
        return null;
    }

    /** First SDK release that reads file-component Context paths instead of APK assets/PM. */
    public static int minimumFileContextSdkVersionCode(String name) {
        String id = idForPackage(name);
        if ("apkbuilder".equals(id)) return 4;
        if ("xiangqi".equals(id)) return 8;
        if ("ffmpeg".equals(id)) return 1;
        // OCR uses the host implementation, not the component DEX SDK. Third parties are unaffected.
        return 0;
    }

    /** Missing versionCode is parsed as zero, so an unidentified old restricted SDK is rejected. */
    public static boolean supportsFileContextSdk(String name, int versionCode) {
        int minimum = minimumFileContextSdkVersionCode(name);
        return minimum == 0 || versionCode >= minimum;
    }
}
