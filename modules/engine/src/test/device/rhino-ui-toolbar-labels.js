"ui";
// Keep this probe local. The toolbar has to expose its real labels before the first layout.
(function () {
    function check(ok, message) {
        if (!ok) throw Error("TOOLBAR_LABELS: " + message);
    }
    try {
        ui.layout('<vertical><toolbar id="bar"/><toolbar id="preset" title="Preset"/></vertical>');
        var bar = ui.bar;
        var custom = new android.widget.TextView(activity);
        custom.setText("Same");
        bar.addView(custom);
        var initial = bar.getChildCount();
        bar.title = "Same";
        var title = bar.getTitleTextView();
        check(title && !title.equals(custom) && title.getParent().equals(bar), "title ownership");
        title.setTextSize(20);
        check(title.equals(bar.titleTextView), "Rhino property access");
        check(bar.getSubtitleTextView() == null, "no implicit subtitle");
        check(bar.getChildCount() === initial + 1, "no extra title");

        bar.setSubtitle("Same");
        var subtitle = bar.getSubtitleTextView();
        check(subtitle && !subtitle.equals(custom) && !subtitle.equals(title), "same text");
        bar.setTitle("Changed");
        bar.setSubtitle("More");
        check(String(title.getText()) === "Changed" && String(subtitle.getText()) === "More",
            "changes use the original labels");
        bar.setTitle("");
        bar.setTitle("Again");
        check(bar.getTitleTextView().equals(title) && bar.getChildCount() === initial + 2, "reuse");
        check(String(ui.preset.getTitleTextView().getText()) === "Preset", "XML title");
        console.log("RHINO_UI_TOOLBAR_LABELS_OK");
    } catch (err) {
        console.error(String(err));
        throw err;
    } finally {
        ui.finish();
    }
})();
