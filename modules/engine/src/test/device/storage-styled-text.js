// Standalone worker, all three engines. Only the run's fresh storage is used.
(function () {
    var node = typeof process === "object" && process.versions && process.versions.node;
    var quick = !node && typeof Java !== "undefined" && typeof Java.type === "function";
    function type(name) {
        if (node) return $autojs.java.findClass(name);
        if (quick) return Java.type(name);
        return name.split(".").reduce(function (p, k) { return p[k]; }, Packages);
    }
    var ctx = node ? $autojs.androidContext : context;
    var name = "test-styled-" + String(type("java.util.UUID").randomUUID());
    var store = storages.create(name);
    var Raw = type("com.stardust.autojs.core.storage.LocalStorage");
    var raw = new Raw(ctx, name);
    var Editable = type("android.text.SpannableStringBuilder");
    var Spanned = type("android.text.SpannedString");
    var count = 0;
    function check(ok, message) {
        if (!ok) throw Error(message);
        count++;
    }

    try {
        var text = new Editable("甲乙");
        text.insert(1, "中文😀");
        var expected = "甲中文😀乙";
        store.put("text", text);
        store.put("list", [{ title: text }, new Spanned(text), new Editable("")]);
        text.append("after");
        var again = $storages.create(name);
        check(again.get("text") === expected, "text must be a snapshot");
        var list = again.get("list");
        check(list[0].title === expected && list[1] === expected && list[2] === "", "nested text");
        check(JSON.parse(String(raw.getString("text", null))) === expected, "stored an object or handle");
        if (!node && !quick) check(JSON.parse(JSON.stringify(text)) === expected + "after", "Rhino JSON");

        var old = {mGapStart: 1, mGapLength: 2, mText: ["甲", "残", "留", "乙"],
            mSpanStarts: [], mSpanEnds: [], mSpanFlags: [], mSpans: [], mSpanCount: 0};
        var oldJson = JSON.stringify(old);
        raw.put("old", oldJson);
        check(again.get("old") === "甲乙", "editing gap");
        check(String(raw.getString("old", null)) === oldJson, "read modified old data");
        raw.put("span", JSON.stringify([{mText: "按钮", mSpans: [], mSpanCount: 0, mSpanData: []}]));
        check(again.get("span")[0] === "按钮", "old styled label");
        old.mGapLength = 20;
        store.put("invalid", old);
        check(again.get("invalid").mGapLength === 20, "invalid gap");
        old.mGapLength = 2;
        old.business = true;
        store.put("other", old);
        check(again.get("other").business === true, "preserve unrelated objects");
        store.put("plain", [null, false, 0, "", {mText: "normal"}]);
        check(JSON.stringify(again.get("plain")) === '[null,false,0,"",{"mText":"normal"}]', "plain data");
        check(again.get("absent", false) === false, "fallback");
    } finally {
        storages.remove(name);
        if (type("android.os.Build$VERSION").SDK_INT >= 24) {
            check(ctx.deleteSharedPreferences("autojs.localstorage." + name), "cleanup");
        }
    }
    console.log("STORAGE_TEXT_OK=" + count);
})();
