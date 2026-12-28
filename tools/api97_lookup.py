"""K40 run_test probes for read-only lookup and legacy global app aliases.

The host APK's bundled manifest must not declare script plugin components:
ComponentRegistry.activeOrNull restores missing bundled components on demand.
Each lookup returns a Boolean only, including on host failure.
"""
from __future__ import annotations


def _collection(engine, access, module, key):
    owner = module if access == "global" else 'require("' + module + '")'
    call = owner + "." + key + "()"
    # No iteration, size, item lookup, logging or exception text in the result.
    if engine == "nodejs" and module == "work_manager":
        return ("(async function(){try{return Array.isArray(await " + call +
                ")}catch(e){return false}})()")
    check = ("(" + call + " instanceof java.util.List)" if engine == "rhino"
             else "Array.isArray(" + call + ")")
    return "(function(){try{return " + check + "}catch(e){return false}})()"


def _alias(engine, key):
    if key in ("launch", "launchPackage"):
        # Android package names cannot contain '/' or ':'.
        return key + '("invalid.package:/api97")===false'
    if engine == "rhino":
        # No String overload takes zero arguments. No package/label lookup or
        # Settings Intent can be reached without resolving the Java method.
        return ("(function(){try{" + key + "();return false}catch(e){"
                r"return /Can.t find method .*\." + key + r"\(\)/i.test(String(e))}})()")
    # Both QuickJS aliases coerce to String before calling the Android bridge.
    # A real label (even a random one) could match. Never use an unknown package
    # for openAppSetting, since Android may launch Settings regardless.
    return ("(function(){try{" + key + "({valueOf:null,toString:null});return false}"
            "catch(e){return /TypeError: toPrimitive/.test(String(e))}})()")


def cases(remaining):
    for engine, access, module, name in remaining:
        key = name.split(".")[-1]
        if module in ("work_manager", "timers") and key in ("getAllTasks", "getAllIntentTasks"):
            yield engine, access, name, _collection(engine, access, module, key), "checked"
        elif engine == "nodejs" and module == "plugins" and key in ("all", "list"):
            yield engine, access, name, _collection(engine, access, module, key), "checked"
        elif (module == "global" and access == "global" and engine in ("quickjs", "rhino")
              and key in ("launch", "launchApp", "launchPackage", "openAppSetting")):
            yield engine, access, name, _alias(engine, key), "negative"
