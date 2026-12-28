"ui";
// Offline regression for an older Rhino Drawer/CoordinatorLayout screen.
// No network, scripts, shell, settings, storage, permissions, external activity or overlay.
(function () {
    var result = {};
    function check(name, value) {
        result[name] = !!value;
        if (!value) throw Error("Legacy console layout: " + name);
    }
    try {
        activity.setTheme(com.google.android.material.R$style.Theme_MaterialComponents_DayNight_DarkActionBar);
        ui.layout(
            <drawer id="drawer">
                <vertical>
                    <appbar><linear gravity="center||left"><toolbar id="toolbar" layout_weight="1"/></linear></appbar>
                    <viewpager>
                        <frame>
                            <vertical id="parent">
                                <horizontal><input id="inp0" layout_weight="1"/><button id="选择文件" h="40" textSize="12sp"/></horizontal>
                                <radiogroup orientation="horizontal"><radio id="choice" checked="true"/></radiogroup>
                                <card><console id="console" w="*" h="100"/></card>
                            </vertical>
                        </frame>
                    </viewpager>
                </vertical>
                <androidx.coordinatorlayout.widget.CoordinatorLayout id="coordinator" layout_width="match_parent">
                    <com.google.android.material.floatingactionbutton.FloatingActionButton id="reportButton" src="@drawable/ic_play_arrow_black_48dp"/>
                    <com.google.android.material.bottomappbar.BottomAppBar id="bottomAppBar" layout_gravity="bottom"/>
                </androidx.coordinatorlayout.widget.CoordinatorLayout>
                <vertical layout_gravity="left" w="160">
                    <horizontal id="legacyRow"><vertical><text text="State"/></vertical><Switch checked="true"/></horizontal>
                    <horizontal id="named"><Switch id="checkable" checked="true"/></horizontal>
                    <horizontal id="multiple"><Switch/><checkbox/></horizontal>
                    <horizontal id="nested"><vertical><Switch/></vertical></horizontal>
                    <horizontal id="compact"><switch/></horizontal>
                </vertical>
            </drawer>
        );
        $ui.console.setConsole(runtime.console);
        $ui.console.input.setTextColor(colors.BLACK);
        $ui.console.setInputEnabled(false);
        $ui.console.setColor("D", "#ffffff");
        $ui.console.setTextSize(12);
        check("console", !!$ui.console.input);
        var toolbar = ui.toolbar;
        toolbar.title = "Toolbar";
        toolbar.getTitleTextView().setTextSize(20);
        activity.setSupportActionBar(toolbar);
        toolbar.setupWithDrawer(ui.drawer);
        check("toolbar", String(toolbar.getTitleTextView().getText()) === "Toolbar");
        var bar = ui.bottomAppBar;
        var fab = ui.reportButton;
        bar.setFabCradleMargin(15);
        bar.setFabCradleRoundedCornerRadius(50);
        bar.setHideOnScroll(false);
        fab.getLayoutParams().setAnchorId(bar.getId());
        check("anchor", Number(fab.getLayoutParams().getAnchorId()) === Number(bar.getId()));
        check("src", String(fab.attr("src")) === "@drawable/ic_play_arrow_black_48dp");
        fab.attr("src", "@drawable/ic_stop_black_48dp");
        check("toggle", String(fab.attr("src")) === "@drawable/ic_stop_black_48dp");
        var oldCount = 0, newCount = 0, childCount = 0, wrongCount = 0, rowClicks = 0;
        var row = ui.legacyRow, child = row.getChildAt(1), state = null;
        var receive = function (checked, source) {
            oldCount++;
            state = checked === row.isChecked() && child.equals(source);
        };
        check("rowIdentity", row instanceof android.widget.LinearLayout && child !== row && row.getChildCount() === 2);
        check("initial", row.isChecked() && row.checked && String(row.attr("checked")) === "true");
        row.on("click", function () { rowClicks++; });
        child.on("check", function () { childCount++; });
        row.on("check", receive);
        child.setChecked(false);
        child.setChecked(false);
        child.setEnabled(false);
        child.setEnabled(true);
        check("rowCheck", oldCount === 1 && childCount === 1 && state && !row.isChecked());
        row.checked = true;
        row.setChecked(false);
        check("rowWrite", oldCount === 3 && childCount === 3 && state && !child.isChecked());
        row.removeListener("check", receive);
        row.attr("checked", "true");
        check("unbind", oldCount === 3 && childCount === 4 && row.checked);
        row.once("check", receive);
        child.toggle();
        child.toggle();
        row.performClick();
        check("onceAndClick", oldCount === 4 && childCount === 6 && rowClicks === 1);
        [ui.named, ui.multiple, ui.nested].forEach(function (v) {
            v.on("check", function () { wrongCount++; });
            check("notToggle" + v.getId(), typeof v.isChecked !== "function");
        });
        ui.multiple.getChildAt(0).toggle();
        ui.multiple.getChildAt(1).toggle();
        ui.nested.getChildAt(0).getChildAt(0).toggle();
        ui.compact.setChecked(true);
        check("switchCompat", ui.compact.checked && ui.compact.getChildAt(0).isChecked());
        ui.checkable.on("check", function () { newCount++; });
        ui.checkable.setChecked(false);
        check("rejectAmbiguous", wrongCount === 0 && !(row instanceof android.widget.CompoundButton));
        check("switchCheck", newCount === 1 && !ui.checkable.isChecked());
        check("firstChildOnly", !ui.parent.getChildAt(0).findViewById(ui.choice.getId()));
        console.log("ZIP99=" + JSON.stringify(result));
    } finally {
        ui.finish();
    }
})();
