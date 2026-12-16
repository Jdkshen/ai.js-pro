"ui";
// No log clearing: the global console also contains messages from other scripts.
(function () {
    function check(ok, message) {
        if (!ok) throw Error("CONSOLE_CONTENT: " + message);
    }
    function verify(view) {
        var list = view.getContentView();
        check(list instanceof Packages.androidx.recyclerview.widget.RecyclerView, "not a log list");
        check(list.equals(view.contentView) && list.equals(view.findViewById(list.getId())), "wrong owner");
        check(list.getAdapter() != null && !list.equals(view.getInput()), "missing log adapter");
        list.setNestedScrollingEnabled(false);
        check(!view.getContentView().isNestedScrollingEnabled(), "nested scrolling still enabled");
        view.setColor("D", "#395A77");
        view.setColor("I", colors.parseColor("#00AA88"));
        view.setLogLevel("W");
        view.setLogLevel("V");
        return list;
    }
    try {
        activity.setTheme(com.google.android.material.R$style.Theme_MaterialComponents_DayNight_DarkActionBar);
        ui.layout('<vertical>' +
            '<com.google.android.material.textfield.TextInputLayout id="field">' +
            '<input id="entry" hint="Test"/></com.google.android.material.textfield.TextInputLayout>' +
            '<globalconsole id="sharedLog" h="120"/><console id="localLog" h="120"/></vertical>');
        var style = ui.R.style.hintAppearence;
        check(style > 0 && style === ui.R.style.TextAppearance_Design_Hint, "legacy hint");
        ui.field.setHintTextAppearance(style);
        check(ui.field.getEditText().equals(ui.entry), "input ownership");
        var shared = verify(ui.sharedLog);
        var listener = new Packages.androidx.recyclerview.widget.RecyclerView.OnChildAttachStateChangeListener({
            onChildViewAttachedToWindow: function (view) {},
            onChildViewDetachedFromWindow: function (view) {}
        });
        shared.addOnChildAttachStateChangeListener(listener);
        shared.removeOnChildAttachStateChangeListener(listener);
        var local = verify(ui.localLog);
        check(!shared.equals(local), "global and script views share one list");
        var file = new com.stardust.autojs.core.console.FileConsoleView(activity);
        verify(file);
        console.log("RHINO_UI_CONSOLE_CONTENT_OK");
    } catch (err) {
        console.error(String(err));
        throw err;
    } finally {
        ui.finish();
    }
})();
