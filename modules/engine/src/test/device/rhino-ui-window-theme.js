"ui";
// Exercise post-create theme changes while keeping an explicit window background intact.
(function () {
    var styles = com.google.android.material.R$style;
    var win = activity.getWindow();
    function color() { return win.getDecorView().getBackground().getColor(); }
    function expected() {
        var a = activity.getTheme().obtainStyledAttributes([android.R.attr.windowBackground]);
        try { return a.getDrawable(0).getColor(); }
        finally { a.recycle(); }
    }
    function assertTheme(style) {
        activity.setTheme(style);
        if (color() !== expected()) throw Error("Out of sync window background");
    }
    try {
        assertTheme(styles.Theme_MaterialComponents_Light_NoActionBar);
        var light = color();
        assertTheme(styles.Theme_MaterialComponents_NoActionBar);
        if (light === color()) throw Error("No distinguishable light and dark backgrounds");
        var override = colors.parseColor("#773355");
        win.setBackgroundDrawable(new android.graphics.drawable.ColorDrawable(override));
        activity.setTheme(styles.Theme_MaterialComponents_Light_NoActionBar);
        if (color() !== override) throw Error("Explicit window background replaced");
        console.log("THEME_WINDOW_OK");
    } catch (err) {
        console.error(String(err));
        throw err;
    } finally {
        ui.finish();
    }
})();
