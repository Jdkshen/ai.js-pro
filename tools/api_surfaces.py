"""Reproducible script entry index for the offline manual (no engine execution).

Read *only* application-owned public registration sites. This is conservative
static evidence, not a claim that the feature works on every phone. A property
listed here may be a getter, a compatibility shim or require an extra component.
"""
from __future__ import annotations

from pathlib import Path
import re

_MAIN = Path("modules/engine/src/main")
_JS = _MAIN / "assets"
_MOD = _JS / "modules"
_RUNTIME = _MAIN / "java/com/stardust/autojs"
_ID = r"[A-Za-z$][\w$]*"
# Only show argument lists we can lift verbatim (no defaults / destructuring).
_PARAM = r"(?:\.\.\.)?[A-Za-z_$][\w$]*"
_ARGS = rf"\(\s*((?:{_PARAM}(?:\s*,\s*{_PARAM})*\s*,?)?)\s*\)"
_FUNCTION = re.compile(r"(?:async\s+)?function(?:\s+[\w$]+)?\s*" + _ARGS + r"\s*\{")
_ARROW = re.compile(r"(?:async\s+)?(?:" + _ARGS + r"|(" + _ID + r"))\s*=>")
_LITERAL = re.compile(
    r'''(?:"(?:\\.|[^"\\\r\n])*"|'(?:\\.|[^'\\\r\n])*'|''' +
    r'''\x60(?:\\.|[^\x60\\])*\x60|//[^\n]*|/\*[\s\S]*?\*/)'''
)
_BLANK = re.compile(r"\s*")
_TOKENS = re.compile(r"[{}()\[\],]")
_STRING = re.compile(r"""['"]([\w$]+)['"]""")
_IGNORE = {"constructor", "prototype", "valueOf", "toJSON", "toString", "toSource"}


def _mask(text):
    # Suppress assignments in JS comments and strings, retaining offsets.
    return _LITERAL.sub(lambda m: " " * len(m[0]), text)


def _members(code, start):
    """Yield immediate object member offsets, ignoring nested function bodies."""
    depth = 0
    yield start
    for token in _TOKENS.finditer(code, start):
        char = token[0]
        if char in "([{":
            depth += 1
        elif char in ")]}":
            if not depth:
                return
            depth -= 1
        elif not depth:
            yield token.end()


def _array(text, key):
    found = re.search(key + r"\s*\[([^][]+)\]", text)
    return _STRING.findall(found[1]) if found else []


def _params(rhs):
    fn = _FUNCTION.match(rhs) or _ARROW.match(rhs)
    if fn is not None:
        args = next(arg for arg in fn.groups() if arg is not None)
        return ", ".join(a.strip() for a in args.split(",") if a.strip())
    return None


class _Index:
    def __init__(self, root):
        self.root = root
        self.rows = {}
        self.cache = {}

    def source(self, path):
        self.path = path.as_posix()
        if path not in self.cache:
            raw = (self.root / path).read_text(encoding="utf-8-sig")
            if path.suffix == ".cpp":
                raw = raw.split('kBootstrapScript[] = R"JS(', 1)[1].split(')JS"', 1)[0]
            code = _mask(raw)
            # Resolve shorthand exports only when there's one named function.
            functions = {}
            for fn in re.finditer(r"\bfunction\s+([a-z][\w$]*)\s*" + _ARGS + r"\s*\{", code):
                functions[fn[1]] = fn[2].strip() if fn[1] not in functions else None
            self.cache[path] = raw, code, functions
        self.text, self.code, self.functions = self.cache[path]

    def add(self, module, member="", kind="entry", params=None, *, alias="", access="global"):
        name = member if module == "global" else module + ("." + member if member else "")
        if member in _IGNORE or member.startswith("_") or name.startswith("_") or not name:
            return
        if not member and kind == "entry":
            kind = "module"
        if params is not None:
            kind = "function"
        if alias:
            kind = "alias"
        key = (self.engine, access, name)
        item = dict(engine=self.engine, module=module, name=name, kind=kind, access=access,
                    signature=f"{name}({params})" if params else "", source=self.path)
        if alias:
            item["aliasOf"] = alias
        previous = self.rows.get(key)
        if previous and (previous.get("aliasOf") or
                         previous["signature"] and not item["signature"] or
                         kind in ("entry", "module") and previous["kind"] != "entry"):
            return
        self.rows[key] = item

    def value(self, module, name, start, access):
        rhs = self.code[start:start + 210].lstrip()
        params = _params(rhs)
        kind = "entry"
        if re.match(r"(?:async\s+)?function\b|__aiNative", rhs):
            kind = "function"
        elif re.match(r"[-\d]|true\b|false\b|null\b", rhs):
            kind = "property"
        elif params is None:
            ref = re.match(r"([a-z][\w$]*)\s*[,};]", rhs) or re.match(r"promiseCall\((\w+)\)\s*[,}]", rhs)
            if ref:
                params = self.functions.get(ref[1])
        self.add(module, name, kind, params, access=access)

    def obj(self, module, marker, access="global", *, last=False, start=0):
        found = list(re.compile(marker + r"\s*\{", re.M).finditer(self.code, start))
        if not found:
            return
        for offset in _members(self.code, found[-1 if last else 0].end()):
            # A preceding documentation block can be much longer than 200 chars.
            start = _BLANK.match(self.code, offset).end()
            field = re.match(r"(?:(get|set|async)\s+)?(" + _ID + r")\s*([:,}(])",
                             self.code[start:start + 200])
            if field is None:
                # Quoted object keys are hidden by the lexer.
                field = re.match(r"""\s*()(['"])([a-zA-Z$][\w$]*)\2\s*:""",
                                 self.text[offset:offset + 200])
                if field:
                    self.value(module, field[3], offset + field.end(), access)
            elif field[1] in ("get", "set"):
                self.add(module, field[2], "property", access=access)
            elif field[3] == ":":
                self.value(module, field[2], start + field.end(), access)
            elif field[3] == "(":
                args = re.match(_ARGS + r"\s*\{", self.code[start + field.end() - 1:start + field.end() + 180])
                self.add(module, field[2], "function", args[1] if args else None, access=access)
            else:
                self.add(module, field[2], params=self.functions.get(field[2]), access=access)

    def fields(self, module, var=None, access="global"):
        var = re.escape(var or module)
        for match in re.finditer(r"(?<![\w$.])" + var + r"\.(" + _ID + r")\s*=(?!=|>)", self.code):
            self.value(module, match[1], match.end(), access)
        for match in re.finditer(r"(?:Object\.defineProperty\(" + var + r",|" +
                                 var + r"\.__defineGetter__\()\s*['\"](" + _ID + ")['\"]", self.text):
            self.add(module, match[1], "property", access=access)

    def variable(self, module, var=None, access="global"):
        var = var or module
        self.obj(module, r"\b(?:var|const|let)\s+" + re.escape(var) + r"\s*=", access)
        self.fields(module, var, access)

    def globals(self, var, *, ignore=()):
        for m in re.finditer(r"(?m)^[ \t]*" + var + r"\.(" + _ID + r")\s*=(?!=|>)", self.code):
            name = m[1]
            if name in ignore:
                continue
            rhs = self.code[m.end():m.end() + 160].strip()
            if name.startswith("$") or re.match(r"(?:Object.freeze\()?\{", rhs):
                self.add(name)
            else:
                self.value("global", name, m.end(), "global")

    def alias(self, name, target, access="global"):
        self.add(name, alias=target, access=access)

    def common(self):
        self.source(_MOD / "common-api.js")
        for module in ("files", "device", "storages"):
            self.add(module)
            self.alias("$" + module, module)
            if module == "device":
                if self.engine == "nodejs":
                    self.obj("device", r"var properties = (?=\{brightness:)")
                    self.fields("device")
            else:
                self.variable(module)
            methods = "fileMethods" if module == "files" else module + "Methods"
            for name in _array(self.text, "var " + methods + " ="):
                self.add(module, name, "function")
        for name in _array(self.text, "var deviceFields ="):
            self.add("device", name, "property")
        for match in re.finditer(r"""missing\(files,\s*'(\w+)',\s*""", self.text):
            self.value("files", match[1], match.end(), "global")
        self.variable("io")
        self.obj("engines", r"var api =")
        if self.engine == "nodejs":
            self.add("global", "open", "function")
        elif self.engine == "quickjs":
            self.obj("settings", r"g.settings = g.\$settings =")
            self.alias("$settings", "settings")

        self.source(_MOD / "pro-base64.js")
        self.alias("$base64", "base64")
        self.obj("base64", r"g\.\$base64\s*=")
        self.source(_MOD / "common-color.js")
        self.alias("$colors", "colors")
        self.obj("colors", r"var constants =")
        for match in re.finditer(r"""(?:own|add)\('(\w+)',\s*""", self.text):
            self.value("colors", match[1], match.end(), "global")
        for name in _array(self.text, r"(?=\['alpha', 'red')"):
            self.add("colors", name, "function", "value")
        self.variable("color", "colorModule", "require")

        self.source(_MOD / "common-lang.js")
        self.variable("lang", access="require")
        self.variable("java_utils", "javaUtils", "require")
        self.source(_MOD / "common-device.js")
        self.obj("device", r"var api =", "require")

        self.opencv()
        if self.engine != "nodejs":
            self.source(_MOD / "sift-api.js")
            self.fields("images")
            self.source(_MOD / "shizuku-api.js")
            self.obj("shizuku", r"return Object\.freeze\(")

    def opencv(self):
        self.source(_MOD / "opencv-api.js")
        self.alias("$opencv", "opencv")
        self.variable("opencv", "cv")
        for var, cls in (("mp", "Mat"), ("rp", "Rect")):
            self.fields("opencv." + cls + ".prototype", var)
        for entry in re.finditer(r"\bcv\.(\w+)\.prototype\.(\w+)\s*=(?!=)", self.code):
            self.value("opencv." + entry[1] + ".prototype", entry[2], entry.end(), "global")
        for depth in _array(self.text, r"(?=\['8U','8S')"):
            for channels in range(1, 5):
                self.add("opencv", f"CV_{depth}C{channels}", "property")
        for prefix, models in re.findall(r"models\('(haar|lbp)','([\w ]+)'\)", self.text):
            for model in models.split():
                name = f"{prefix}_{model}".upper().replace("LICENSE_PLATE", "LICENCE_PLATE")
                self.add("opencv", name, "property")
        for detector in re.findall(r"(?:detector|register)\('(\w+)',(?:true|false),", self.text):
            self.add("opencv", detector + "Detector", "function")
        for model in re.findall(r"register\('(\w+)',\[", self.text):
            self.add("opencv", "Superpixel" + model, "function")
        for name in _array(self.text, r"(?=\['accumulate','accumulateSquare')"):
            self.add("opencv", name, "function", "src, dst, mask")
            self.add("opencv.Mat.prototype", name, "function", "src, mask")
        for name in _array(self.text, r"(?=\['KNN','MOG2')"):
            self.add("opencv", "BackgroundSubtractor" + name, "function")
        for name in _array(self.text, r"(?=\['NM','CNN')"):
            self.add("opencv", "loadOCRHMMClassifier" + name, "function", "path")
        norms = re.search(r"var norms\s*=\s*\{([^}]+)\}", self.code)
        if norms:
            for name in re.findall(r"(\w+)\s*:", norms[1]):
                self.add("opencv", "match" + name, "function", "a, b")
                self.add("opencv", "matchKnn" + name, "function", "a, b, k")
        for ops, _, args in re.findall(r"\[([^][\n]+)\]\.forEach\(function \((op|name)\) "
                                       r"\{[^}]*?cv\[\2\]\s*=\s*function\s*" + _ARGS, self.text):
            for name in _STRING.findall(ops):
                self.add("opencv", name, "function", ", ".join(p.strip() for p in args.split(",")))
        for part1, part2 in re.findall(r"\('([\w ]+)'\+\s*'([\w ]+)'\)\s*\.split\(' '\)\.forEach\(function \(op\)", self.text):
            for name in (part1 + part2).split():
                self.add("opencv", name, "function")
        # Dynamic Mat wrappers include both fixed argument lists and conditional bodies.
        # Keep instance methods separate from cv[op] module-level wrappers.
        for group, args in re.findall(r"\[([\w', ]+)\]\.forEach\(function \(op\) \{\s*"
                                      r"mp\[op\]\s*=\s*function\s*" + _ARGS, self.text):
            for name in _STRING.findall(group):
                self.add("opencv.Mat.prototype", name, "function", args)
        if "obj[key+'Async']" in self.text:
            # Match the public Promise wrapper's exclusions in opencv-api.js.
            targets = {"opencv", "opencv.Mat.prototype", "opencv.Rect.prototype"}
            objects = self.text.partition("[cv,mp,rp,")[2].partition("]")[0]
            targets.update("opencv." + c + ".prototype" for c in re.findall(r"cv\.(\w+)\.prototype", objects))
            for item in list(self.rows.values()):
                # Mat assigns callable aliases (mp.split = mp.splitChannels) and draw(...) factories.
                if item["engine"] != self.engine or item["module"] not in targets or (
                    item["kind"] != "function" and item["module"] != "opencv.Mat.prototype"
                ):
                    continue
                key = item["name"].split(".")[-1]
                if (key[0].islower() or key == "NMSBoxes") and key != "release" and not key.endswith("Async"):
                    self.add(item["module"], key + "Async", "function")
        if self.engine != "rhino":
            self.add("opencv", access="require")
            self.alias("@autojs/opencv", "opencv", "require")

    def rhino(self):
        self.source(_JS / "init.js")
        self.globals("global", ignore=("JSON", "Promise", "module", "exports", "Shell"))
        names = _array(self.text, r"var modules =")
        for name in _array(self.text, "var aliasNames ="):
            self.alias("$" + name, name)
        for name in ("work_manager", "settings"):
            self.add(name)
        for name in ("zip", "work_manager", "settings"):
            self.alias("$" + name, "zips" if name == "zip" else name)
        for name in _array(self.text, "var methods ="):
            self.add("work_manager", name, "function")
        self.fields("crypto")
        delegated = []
        for name in names + ["timers", "globals", "util", "touch"]:
            self.source(_MOD / ("__" + name + "__.js"))
            self.globals("(?:global|scope)", ignore=("activity", "$remoteAccessibility"))
            for row in re.findall(r"__asGlobal__\([^,]+,\s*\[([^\]]+)\]", self.text):
                for fn in _STRING.findall(row):
                    self.add("global", fn, "function")
            if name in ("globals", "io"):
                continue
            if name == "selector":
                self.add("global", "selector", "function", "")
                continue
            self.add(name)
            self.variable(name, "exports" if name == "util" else name)
            if name in ("touch", "web"):
                self.obj(name, r"^    return ")
            if name == "automator":
                self.variable("auto")
            if name == "events":
                self.variable("keys")
            if name == "images":
                self.fields("colors")
                delegated = _array(self.text, r"__assignFunctions__\(runtime\.images,\s*images,")
                for key in delegated:
                    self.add(name, key, "function")
                for key in _array(self.text, r"(?=\['on', 'once')"):
                    self.add(name, key, "function")
        self.java_api("images", _RUNTIME / "runtime/api/Images.java", delegated)
        self.source(_MOD / "pro-rhino.js")
        self.add("$notifications")
        self.add("$tasks")
        if "g.requestScreenCaptureAsync =" in self.code:
            self.add("global", "requestScreenCaptureAsync", "function")
        self.fields("$notifications", "g.$notifications")
        self.fields("$tasks", "tasks")
        for name in _array(self.text, r"(?=\['addDailyTask','addWeeklyTask')"):
            self.add("$tasks", name, "function", "arg, callback")
            self.add("timers", name, "function", "arg, callback")

        # Only wrappers directly inherited from an assigned Java runtime object.
        # Never mine Java packages generically. Exclude lifecycle hooks.
        for module, cls in (
                ("app", "AppUtils"), ("events", "Events"), ("timers", "Timers"),
                ("media", "Media"), ("sensors", "Sensors"), ("threads", "Threads"),
                ("crypto", "Crypto"), ("zips", "Zips"), ("sqlite", "Sqlite"),
                ("$debug", "Debug"), ("$power_manager", "PowerManager")):
            self.java_api(module, _RUNTIME / "runtime/api" / (cls + ".java"))
        self.source(Path("modules/automator/src/main/java/com/stardust/automator/UiGlobalSelector.kt"))
        for name in re.findall(r"^    (?:open )?fun (\w+)\(", self.code, re.M):
            self.add("global", name, "function")
        self.java_api("global", _RUNTIME / "core/accessibility/UiSelector.java")

    def java_api(self, module, path, include=None):
        self.source(path)
        deny = {"forScriptDisplay", "getFileProviderAuthority", "setTopActivity", "getTopActivity",
                "setCurrentActivity", "onKeyEvent", "onTouch", "onToast", "onGesture", "onNotification",
                "onPrimaryClipChanged", "onScanCompleted", "onMediaScannerConnected", "recycle",
                "getMainTimer", "getTimerForThread", "getTimerForCurrentThread", "getTimerForCurrentOrMainThread",
                "hasPendingCallbacks", "newTimer", "hasRunningThreads", "exit", "shouldQuit", "refreshScreenSize"}
        for fn in re.finditer(r"^    public (?:static |final |synchronized )*[\w.<>\[\]]+ (\w+)\(([^()]*)\)", self.code, re.M):
            name = fn[1]
            if name in deny or (include is not None and name not in include):
                continue
            args = fn[2].strip()
            if module == "files" and args.startswith(("InputStream", "OutputStream")):
                continue  # use the script-friendly path overload
            params = None
            if not args:
                params = ""
            elif not re.search(r"[<>{}]", args):
                parts = args.split(",")
                if all(re.fullmatch(r"\s*[\w.\[\] ]+\s+\w+\s*", p) for p in parts):
                    params = ", ".join(p.split()[-1] for p in parts)
            key = (self.engine, "global", name if module == "global" else module + "." + name)
            if key not in self.rows or not self.rows[key]["signature"]:
                self.add(module, name, "function", params)

    def quickjs(self):
        self.source(_MAIN / "cpp/quickjs_jni.cpp")
        self.globals("global", ignore=("activity", "global", "Packages", "java", "javax", "org",
                                      "com", "edu", "android", "androidx", "kotlin", "dalvik"))
        for name in re.findall(r"^    global\.(" + _ID + r") = (?:Object\.freeze\()?\{", self.code, re.M):
            self.obj(name, r"^    global\." + re.escape(name) + r" = (?:Object\.freeze\()?", last=True)
        for module in ("colors", "images", "files", "http", "yolo", "ocr", "pikafish", "drawing",
                       "events", "media", "dialogs", "floaty", "ui", "continuation", "auto", "util"):
            self.variable(module)
        self.variable("engines", "_engines")
        for row in re.finditer(r"^    global\.(context|rawInput|sqlite) = \(function \(\) \{", self.code, re.M):
            self.obj(row[1], re.escape(row[0]) + r"[\s\S]*?^        return (?:Object.freeze\()?")
        for family in ("STRING", "INT", "BOOL", "BOUNDS"):
            for name in _array(self.text, "AUTOMATOR_" + family + "_FILTERS ="):
                self.add("global", name, "function")
        for start in ("find", "launch", "alert"):
            for name in _array(self.text, r"(?=\['" + start + "',)"):
                self.add("global", name, "function")
        for name in ("ui", "ocr", "pikafish"):
            self.alias("$" + name, name)

        for filename in ("pro-modern-compat", "pro-modern-platform"):
            self.source(_MOD / (filename + ".js"))
            for reg in re.finditer(r"^    register\('(\w+)',\s*([\w$]+|\{)", self.text, re.M):
                name, value = reg.groups()
                if name in ("device", "lang", "color", "java_utils"):
                    continue  # superseded by shared adapters
                self.add(name, access="require")
                if value == "{":
                    # Masking string literals makes same-length module names indistinguishable.
                    self.obj(name, re.escape(self.code[reg.start():reg.start(2)]), "require", start=reg.start())
                else:
                    self.variable(name, value, "require")

        self.fields("app", "appCompat")
        for key, var in (("dialogs", "dialogs"), ("console", "next"), ("plugins", "plugins"), ("sjbc", "sjbc")):
            postfix = "-compat" if key in ("dialogs", "console") else ""
            self.source(_MOD / ("qjs-" + key + postfix + ".js"))
            self.variable(key, var)
        self.source(_MOD / "qjs-touch-capture.js")
        self.obj("images", r"g\.images\s*=\s*g\.\$images\s*=\s*Object.freeze\(Object.assign\(\{\}, originalImages,")
        self.obj("touch", r"g\.touch\s*=\s*g\.\$touch\s*=")
        self.source(_MOD / "ui-accessibility.js")
        self.fields("ui", "ui")
        self.source(_MOD / "qjs-studio-events.js")
        self.fields("ui", "g.ui")
        self.source(_MOD / "qjs-pro-compat.js")
        self.fields("auto", "g.auto")
        self.obj("auto", r"Object.defineProperties\(g\.auto,")
        self.obj("console", r"const logMethods =")
        key_codes = re.search(r"const keyCodes\s*=\s*\{([^}]+)\}", self.code)
        if key_codes:
            for name in re.findall(r"(\w+)\s*:", key_codes[1]):
                self.add("keys", name, "function")
        self.obj("crypto", r"g.crypto = extend\(g.crypto, Object.assign\(\{\}, crypto,")
        self.globals("g", ignore=("Shell", "RootAutomator"))
        self.fields("ui", "g.ui")
        for module in ("app", "engines", "events", "console", "colors", "http", "sensors", "util"):
            self.obj(module, r"g\." + module + r" = extend\(g\." + module + ",")
        for module, var in (("images", "imageMethods"), ("crypto", "crypto"), ("zip", "zip"),
                            ("keys", "keys"), ("work_manager", "tasks"), ("timers", "tasks")):
            self.variable(module, var)
        for name in _array(self.text, r"(?=\['RootAutomator','selector',)"):
            if name != "notifications":
                self.alias("$" + name, name)
        for name in ("touch", "plugins", "keys", "dialogs", "floaty"):
            self.alias("$" + name, name)
        self.obj("$notifications", r"g\.\$notifications\s*=")
        for module, names in re.findall(r"g\.(\w+) = extend\([^\n]*?delegate\(\(\) => runtime\(\)\.\w+,\s*'([\w ]+)'", self.text):
            for name in names.split():
                self.add(module, name, "function")
        for module in ("timers", "work_manager"):
            task_delegate = re.search(r"delegate\(taskApi, '([\w ]+)'\)", self.text)
            if task_delegate:
                for key in task_delegate[1].split():
                    self.add(module, key, "function")
            for key in _array(self.text, r"(?=\['addDailyTask','addDisposableTask')"):
                self.add(module, key, "function", "params")
        for module, start in (("zip", "zipFile"), ("crypto", "encrypt")):
            for key in _array(self.text, r"(?=\['" + start + "',)"):
                self.add(module, key, "function")

    def node(self):
        folder = _JS / "node24"
        self.source(folder / "prelude.js")
        self.globals("globalThis", ignore=("Packages", "java", "javax", "org", "android", "androidx",
                                          "com", "net", "io", "setTimeout", "clearTimeout", "host",
                                          "module", "exports", "shell"))
        self.variable("$java", "javaApi")
        self.variable("$autojs", "autojs")
        self.obj("handler_thread", r"^    handler_thread:", "require")
        table = self.code.split("globalThis.__ajsBuiltinModules = {", 1)[1].split("\n  };", 1)[0]
        for module, var in re.findall(r"^    (\w+): (\w+)", table, re.M):
            if module in ("device", "color"):
                continue  # replaced by common-device and common-color
            self.add(module, access="require")
            self.variable(module, var, "require")
            self.obj(module, r"^  var " + var + r" = \(function \(\) \{(?:(?!^  \}\)\(\);)[\s\S])*?^    return", "require")
        self.variable("settings", "settings", "require")
        self.obj("settings", r"var keys = (?=\{stableMode)", "require")
        self.obj("settings", r"Object.defineProperties\(settings,", "require")
        axios = self.code.partition("class Axios {")[2].partition("\n    }")[0]
        for key, args in re.findall(r"^      (?:async )?(\w+)" + _ARGS, axios, re.M):
            self.add("axios", key, "function", args, access="require")
        self.fields("axios", "client", "require")
        self.fields("axios", "axios", "require")
        self.fields("axios", "Axios.prototype", "require")
        self.obj("axios", r"Object\.assign\(axios,", "require")
        for names in re.findall(r"\[([^][\n]+)\]\.forEach\(function \(method\) \{\s*Axios\.prototype\[method\]", self.text):
            for name in _STRING.findall(names):
                self.add("axios", name, "function", access="require")
        self.source(folder / "ui.js")
        self.variable("ui", access="require")
        for key in ("ocr", "zip", "root_automator"):
            self.source(folder / "modules" / (key + ".js"))
            self.obj(key, r"^    return ", "require", last=True)
        for key in ("images", "media", "plugins"):
            self.source(folder / "modules" / (key + ".js"))
            self.variable(key, access="require")
            if key == "images":
                self.globals("globalThis")
                for member, ref in re.findall(r"^      (\w+): image\.(\w+),", self.code, re.M):
                    linked = self.rows.get((self.engine, "require", "image." + ref))
                    if linked and linked["signature"]:
                        self.add("images", member, "function", linked["signature"].partition("(")[2][:-1],
                                 access="require")
        self.source(folder / "modules/accessibility_extra.js")
        self.obj("accessibility", r"var extended = Object.assign\(\{\}, legacy,", "require")
        self.fields("accessibility", "extended", "require")
        self.variable("ui_selector", "uiSelectorModule", "require")
        self.variable("ui_object", "uiObjectModule", "require")
        self.alias("selector", "ui_selector", "require")
        self.obj("lazy_ui_object", r"return (?=\{LazyUiObject:)", "require")
        self.source(folder / "modules/floating_window.js")
        self.obj("floating_window", r"var module = Object.assign\(\{\}, legacy,", "require")
        self.fields("floating_window", "module", "require")
        self.source(folder / "modules/legacy-runtime.js")
        self.variable("util")
        self.fields("engines", "enginesModule", "require")
        self.fields("app", "appModule", "require")
        self.fields("events", "globalEvents")
        for name in re.findall(r"globalThis\.\$(\w+) =", self.code):
            self.alias("$" + name, name)
        self.source(folder / "modules/console.js")
        self.fields("console", "output")
        for name in re.findall(r"\b(\w+): '[VDIWE]'", self.text):
            self.add("console", name, "function")

    def shared_exports(self):
        # The same object is exposed as both a module and a global by these
        # adapters. Do not assume this holds for similarly named modules.
        if self.engine == "rhino":
            return
        mappings = [("global", "require", name, name) for name in ("files", "storages")]
        if self.engine == "nodejs":
            mappings += [("require", "global", name, name)
                         for name in ("app", "engines", "images", "shizuku", "yolo")]
            mappings += [("global", "require", "engines", "engines"),
                         ("require", "global", "settings", "$settings")]
        for src, dst, name, target in mappings:
            for row in list(self.rows.values()):
                if (row["engine"] != self.engine or row["access"] != src or
                        row["module"] != name or "." not in row["name"]):
                    continue
                member = row["name"].split(".", 1)[1]
                self.path = row["source"]
                self.add(target, member, row["kind"], row["signature"].partition("(")[2][:-1] or None,
                         access=dst)

    def build(self):
        for self.engine in ("rhino", "quickjs", "nodejs"):
            getattr(self, "node" if self.engine == "nodejs" else self.engine)()
            self.common()
            # The bridge proxies these from runtime.api.Files and Device.
            for cls in ("Files", "Device"):
                name = cls.lower()
                keys = {k["name"].split(".", 1)[1] for k in self.rows.values()
                        if k["module"] == name and k["engine"] == self.engine and k["access"] == "global"
                        and "." in k["name"]}
                self.java_api(name, _RUNTIME / "runtime/api" / (cls + ".java"), keys)
            self.shared_exports()
        return [self.rows[key] for key in sorted(self.rows)]


def inventory(root: Path) -> list[dict]:
    """Collect canonical module and member names without probing a device."""
    return _Index(root).build()
