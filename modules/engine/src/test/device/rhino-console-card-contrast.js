"ui";
// Verify the backing surface in a live layout, including Android's in-place
// ColorDrawable mutation when a script calls setBackgroundColor.
(function () {
    ui.layout(
        <vertical>
            <card cardBackgroundColor="#282828"><console id="darkCard" h="64"/></card>
            <card cardBackgroundColor="#ffffff"><console id="lightCard" h="64"/></card>
            <card cardBackgroundColor="#282828"><console id="custom" h="64"/></card>
            <card cardBackgroundColor="#282828"><console id="unchanged" h="64"/></card>
        </vertical>
    );
    var tests = 0;
    function assertColor(view, expected) {
        var actual = view.getBackground().getColor();
        if (actual !== expected) throw Error("background " + actual + " expected " + expected);
        tests++;
    }
    function paint(view, ink) {
        ["V", "D", "I", "W", "E"].forEach(function (level) { view.setColor(level, ink); });
    }
    var normal = ui.unchanged.getBackground().getColor();
    var night = normal === colors.parseColor("#14181d");
    var scriptBackground = colors.parseColor("#214464");
    ui.custom.setBackgroundColor(scriptBackground);
    paint(ui.darkCard, "#ffffff");
    paint(ui.lightCard, "#000000");
    paint(ui.custom, "#ffffff");
    ui.post(function () {
        assertColor(ui.darkCard, night ? normal : 0);
        assertColor(ui.lightCard, night ? 0 : normal);
        assertColor(ui.custom, scriptBackground);
        assertColor(ui.unchanged, normal);
        paint(ui.darkCard, night ? "#ffffff" : "#000000");
        paint(ui.lightCard, night ? "#ffffff" : "#000000");
        ui.post(function () {
            try {
                assertColor(ui.darkCard, normal);
                assertColor(ui.lightCard, normal);
                console.log("CONSOLE_CARD_OK=" + tests);
            } finally { ui.finish(); }
        }, 120);
    }, 180);
}());
