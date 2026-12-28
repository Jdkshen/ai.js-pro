"ui";
// Exercise list holder reuse with no external storage or third-party apps.
(function () {
    ui.layout(
        <vertical>
            <list id="choices" h="176">
                <horizontal h="44">
                    <text layout_weight="1" text="{{this.fileName}}" />
                    <checkbox id="box" checked="{{this.checked}}" />
                </horizontal>
            </list>
            <list id="plain" h="80">
                <horizontal><checkbox id="flag" checked="{{this.checked}}" /></horizontal>
            </list>
        </vertical>
    );
    var rows = [], checks = 0, events = 0, selected = -1;
    function row(i) { return {fileName: i + ".txt", isDir: false, checkable: true, checked: false}; }
    for (var i = 0; i < 45; i++) rows.push(row(i));
    var list = ui.choices;
    list.on("item_bind", function (v, holder) {
        v.box.on("check", function (on) {
            events++;
            var pos = holder.position;
            if (on) {
                if (selected !== -1) {
                    rows[selected].checked = false;
                    list.adapter.notifyItemChanged(selected);
                }
                selected = pos;
            } else if (pos === selected) selected = -1;
        });
    });
    list.on("item_click", function (row, pos, view) { view.box.toggle(); });
    list.setDataSource(rows);
    var plain = [{checked: false}];
    ui.plain.on("item_bind", function (v) { v.flag.on("check", function () {}); });
    ui.plain.setDataSource(plain);
    function check(value, message) {
        if (!value) throw Error(message + " selected=" + selected + " events=" + events);
        checks++;
    }
    function visible(index) {
        var h = list.findViewHolderForAdapterPosition(index);
        check(h != null, "row not visible " + index);
        return h.itemView;
    }
    function step(fn) {
        ui.post(function () {
            fn();
        }, 280);
    }
    step(function () {
        ui.plain.getChildAt(0).flag.performClick();
        check(plain[0].checked === false, "ordinary one-way binding changed");
        visible(1).performClick();
        check(events === 1 && selected === 1, "row tap");
        list.scrollToPosition(44);
        step(function () {
            check(!visible(44).box.isChecked() && events === 1, "recycled holder inherited selection");
            list.scrollToPosition(0);
            step(function () {
                check(visible(1).box.isChecked() && selected === 1 && events === 1, "lost selection");
                visible(2).box.performClick();
                step(function () {
                    check(!visible(1).box.isChecked() && visible(2).box.isChecked(), "multiple selected");
                    check(selected === 2 && events === 2, "spurious check");
                    list.scrollToPosition(44);
                    step(function () {
                        visible(44).performClick();
                        check(selected === 44 && events === 3, "last row");
                        list.scrollToPosition(0);
                        step(function () {
                            check(selected === 44 && events === 3, "off-screen selection");
                            rows = [row(50), row(51), row(52)];
                            list.setDataSource(rows);
                            step(function () {
                                check(!visible(2).box.isChecked() && selected === -1, "stale directory selection");
                                visible(1).performClick();
                                check(selected === 1 && rows[1].checked, "new directory selection");
                                list.setDataSource(rows.slice());
                                step(function () {
                                    check(visible(1).box.isChecked() && selected === 1, "copied list");
                                    console.log("CHOICE_OK=" + checks);
                                    ui.finish();
                                });
                            });
                        });
                    });
                });
            });
        });
    });
}());
