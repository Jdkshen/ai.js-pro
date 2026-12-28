"""Real Android accessibility actions against fixtures/api98/Pick.java.

Start .Pick on an otherwise empty virtual display and use vdscript on the same
display. Never call a bare action on a phone screen. The fixture owns one
accessible node, including decor. Clipboard actions use a private ClipData.
"""
import json


PACKAGE = "org.example.aijspro.k40.actionsd9a3a974"

# Initial value, resulting value and arguments. QuickJS select is a dialog,
# and the two short write-only property aliases are specific to Rhino.
_ACTIONS = {
    "focus": ("false", "true", ""),
    "clearFocus": ("true", "false", ""),
    "accessibilityFocus": ("false", "true", ""),
    "clearAccessibilityFocus": ("true", "false", ""),
    "expand": ("false", "true", ""),
    "collapse": ("true", "false", ""),
    "contextClick": ("false", "true", ""),
    "dismiss": ("true", "false", ""),
    "show": ("0,0", "4,0", ""),
    "scrollTo": ("0,0", "2,1", "2,1"),
    "setProgress": ("17", "68", "68"),
    "setSelection": ("2,5", "1,6", "1,6"),
    "copy": ("ABCDEFGH,-", "ABCDEFGH,CDE", ""),
    "cut": ("ABCDEFGH,-", "ABFGH,CDE", ""),
    "paste": ("ABCDEFGH,XY", "ABXYFGH,XY", ""),
    "select": ("false", "true", ""),
    "progress": ("17", "73", "73"),
    "selection": ("2,5", "0,7", "0,7"),
}
_RHINO = {"select", "progress", "selection"}


_PROBE = r"""
(function(){
    var pkg="PACKAGE",rt=RUNTIME,d=$plugins.getDisplayInfo(),target=rt.getScriptDisplay();
    function check(ok,msg){if(!ok)throw Error(msg);}
    check(d&&d.displayId>0&&target&&Number(target.getId())===Number(d.displayId)&&
        (EXPECTED===0||Number(d.displayId)===EXPECTED),"VD binding required");
    var bridge=rt.accessibilityBridge,cls=bridge.getClass();
    while(cls&&String(cls.getSimpleName())!=="AccessibilityBridge")cls=cls.getSuperclass();
    var field=cls.getDeclaredField("scriptDisplayId");
    field.setAccessible(true);
    check(Number(field.getInt(bridge))===Number(d.displayId),"VD bridge mismatch");
    function sole(){
        var list=selector().find();
        check(list&&Number(list.size())===1,"expected one accessibility node");
        var n=list.get(0);
        check(n&&String(n.packageName())===pkg&&Number(n.childCount())===0&&
            /^A98\//.test(String(n.desc()))&&n.enabled()&&n.editable(),"foreign node");
        return n;
    }
    var req="A98/NAME/"+Date.now().toString(36)+Math.floor(Math.random()*1e7);
    function waitFor(phase){
        var until=Date.now()+1800,n;
        do{
            n=sole();
            if(String(n.desc())===req+"/"+phase)return n;
            sleep(40);
        }while(Date.now()<until);
        throw Error("missing "+phase+" got "+String(n.desc()));
    }
    check(sole().setText(req)===true,"prepare rejected");
    var before=waitFor("ready/BEFORE");
    check(String(before.text())==="ABCDEFGH"&&before.scrollable(),"fixture not ready");
    check(NAME(ARGS)===true,"global action rejected");
    var after=waitFor("done/AFTER");
    check(String(after.text())==="TEXT","unexpected editor content");
    EXTRA
    return true;
})()
""".strip()


def bodies(engine, display_id=0):
    if engine not in ("quickjs", "rhino"):
        return {}
    if type(display_id) is not int or display_id < 0:
        raise ValueError("display_id must be zero (any bound VD) or a positive display ID")
    runtime = ("runtime" if engine == "rhino" else
               'Java.type("com.stardust.autojs.engine.QuickJsApiExtensions")'
               '.forEngine(Number(engines.myEngine().id)).getRuntime()')
    base = (_PROBE.replace("PACKAGE", PACKAGE).replace("RUNTIME", runtime)
            .replace("EXPECTED", str(display_id)))
    result = {}
    for name, (start, end, args) in _ACTIONS.items():
        if engine == "quickjs" and name in _RHINO:
            continue
        text = {"cut": "ABFGH", "paste": "ABXYFGH"}.get(name, "ABCDEFGH")
        extra = ""
        prop = {
            "focus": "focused", "clearFocus": "focused",
            "accessibilityFocus": "accessibilityFocused", "clearAccessibilityFocus": "accessibilityFocused",
            "select": "selected", "dismiss": "dismissable",
        }.get(name)
        if prop:
            extra = 'check(after.' + prop + '()===' + end + ',"node flag mismatch");'
        if name in ("progress", "setProgress"):
            extra = ('var range=after.getRangeInfo();check(range&&Number(range.getCurrent())==='
                     + end + ',"node range mismatch");')
        result[name] = (base.replace("NAME", name).replace("BEFORE", start)
                        .replace("AFTER", end).replace("ARGS", args)
                        .replace("TEXT", text).replace("EXTRA", extra))
    return result


def cases(inventory):
    checks = {engine: bodies(engine) for engine in ("rhino", "quickjs")}
    for engine, access, module, name in inventory:
        if access == module == "global" and name in checks.get(engine, {}):
            yield engine, access, name, checks[engine][name], "checked"


def script(engine, display_id):
    """Return a full script for one explicitly bound VD. No default-screen fallback."""
    if display_id <= 0 or engine not in ("quickjs", "rhino"):
        raise ValueError("Choose rhino or quickjs and a positive display ID")
    start = "// @engine " + engine + "\n(function(){var results=[];\n"
    lines = []
    for name, expr in bodies(engine, display_id).items():
        label = json.dumps(name)
        lines.append("try{results.push([" + label + "," + expr + "])}"
                     "catch(e){results.push([" + label + ",String(e).slice(0,130)])}")
    return start + "\n".join(lines) + '\nconsole.log("A98="+JSON.stringify(results));})();'


if __name__ == "__main__":
    import argparse

    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--engine", choices=("rhino", "quickjs"), required=True)
    parser.add_argument("--display-id", type=int, required=True)
    args = parser.parse_args()
    if args.display_id <= 0:
        parser.error("--display-id must be a positive virtual display ID")
    print(script(args.engine, args.display_id))
