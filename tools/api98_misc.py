"""Isolated run_test probes. Run each one in its own engine.

QuickJS continuation cases live in api97_boundaries. The legacy Rhino
constructors are exercised only in the per-context JS 1.3 compatibility mode.
Media checks cover the request or direct callback contract, not MediaStore
indexing. The private test file does not need to be exposed to the gallery.
"""
import json
import struct

from api98_exec import _wrapper


def _legacy(name):
    test = {
        "Call": """
        var call=new Call();
        call.marker=98;
        return Object.prototype.toString.call(call)==="[object Call]"&&call.marker===98;
        """,
        "With": """
        var target={marker:98},scope=new With(target);
        return Object.getPrototypeOf(scope)===target&&scope.marker===98;
        """,
    }[name]
    return """(function(){
    var C=org.mozilla.javascript.Context,c=C.getCurrentContext(),old=c.getLanguageVersion();
    if(old>=C.VERSION_1_4){
        try{new NAME();return false;}catch(error){if(!/deprecated/i.test(String(error)))throw error;}
    }
    try{
        c.setLanguageVersion(C.VERSION_1_3);
        TEST
    }finally{
        c.setLanguageVersion(old);
        if(c.getLanguageVersion()!==old)throw Error("language version restore");
    }
})()""".replace("NAME", name).replace("TEST", test)


_MODULE = """
var path=fixture(".json"),name=path.slice(cwd.length+1),id=path+".parent";
var cache=Module.require.cache;
check(!Object.prototype.hasOwnProperty.call(cache,path)&&
    !Object.prototype.hasOwnProperty.call(cache,id),"existing module");
try{
    files.write(path,JSON.stringify({value:token}));
    var parent=new Module(id),data=parent.require("./"+name);
    return parent.id===id&&data.value===token&&Module.require("./"+name)===data;
}finally{
    delete cache[path];
    delete cache[id];
    check(!(path in cache)&&!(id in cache),"module cache cleanup");
}
"""


_AWAIT = """(function(){
    var done=false;
    var p=new Promise(function(resolve){
        setTimeout(function(){done=true;resolve("api98");},25);
    });
    return continuation.await(p)==="api98"&&done;
})()"""


# Private to this QuickJS engine. Reset to unfiltered console output before
# the harness prints the run_test result.
_LOG = """
var path=fixture(".log"),before=console.getGlobalLogConfig();
try{
    console.setGlobalLogConfig({rootLevel:"info",file:path});
    var config=console.getGlobalLogConfig();
    console.log("filtered-"+token);
    console.info("visible-"+token);
    var text=String(files.read(path));
    return config.scope==="engine"&&config.file===path&&config.rootLevel==="INFO"&&
        text.indexOf("filtered-"+token)<0&&text.indexOf("visible-"+token)>=0;
}finally{
    console.setGlobalLogConfig(before||{rootLevel:"ALL"});
    check(console.getGlobalLogConfig().file!==path,"log cleanup");
}
"""

# Unattached clients queue inject() until a page is attached. No WebView,
# page, network, page callback or UI interaction is involved.
_CLIENT = """(function(){
    var first=newInjectableWebClient(),second=newInjectableWebClient();
    return first.__handle>0&&second.__handle>0&&first.__handle!==second.__handle&&
        first.inject("1+2")===undefined&&second.inject("2+3")===undefined;
})()"""

_THREAD = """(async function(){
    var M=$java.findClass("java.lang.Math");
    if(M.max(98,1)!==98)return false;
    try{
        $java.setDefaultThreadMode(M,"io");
        var p=M.max(1,98);
        return p!=null&&typeof p.then==="function"&&(await p)===98;
    }finally{
        $java.setDefaultThreadMode(M,"current");
        if(M.max(98,1)!==98)throw Error("thread mode restore");
    }
})()"""

# On API 26+ the generated DEX stays in memory. AndroidClassLoader still
# creates a class-1 directory for the first class of a fresh Node execution.
# Claim its unique owner directory before the call. Never clear a shared cache.
_CLASS = """
var owner=String(ctx.getResourceOwner()),root=String(ctx.getCodeCacheDir().getCanonicalPath());
check(Number(android.os.Build.VERSION.SDK_INT)>=26&&/^node24-[a-f0-9-]{36}$/.test(owner),"DEX scope");
var base=root+"/"+owner,dir=new F(base),sub=new F(base+"/class-1");
check(String(dir.getCanonicalPath())===base&&dir.mkdir(),"DEX directory in use");
try{
    var pkg="org.aijsprobe.a"+token.replace(/-/g,"");
    var Generated=await api.defineClass(class Api98List extends java.util.ArrayList {
        constructor(){super();this.count=0;}
        add(value){this.count++;return super.add(value);}
    },{packageName:pkg});
    var list=new Generated();
    return java.util.Collections.addAll(list,[token,"98"])===true&&list.count===2&&
        list.size()===2&&String(list.get(0))===token&&String(list.getClass().getName())===pkg+".Api98List";
}finally{
    check(String(dir.getCanonicalPath())===base&&dir.isDirectory(),"DEX owner changed");
    if(sub.exists())check(String(sub.getCanonicalPath())===base+"/class-1"&&sub.isDirectory()&&
        sub["delete"]()&&!sub.exists(),"DEX cache cleanup");
    check(dir["delete"]()&&!dir.exists(),"DEX owner cleanup");
}
"""


def _media(engine, access, name):
    # A valid, silent 16-bit PCM WAV in app-private no_backup/mcp-test-*.
    # No player, public collection queries, permissions or volume changes.
    wav = struct.pack("<4sI4s4sIHHIIHH4sI", b"RIFF", 68, b"WAVE", b"fmt ",
                      16, 1, 1, 8000, 16000, 2, 16, b"data", 32) + bytes(32)
    obj = 'require("media")' if access == "require" else "media"
    write = {
        "nodejs": 'require("node:fs").writeFileSync(path,Buffer.from(data));',
        "quickjs": 'files.writeBytes(path,new Uint8Array(data));',
        "rhino": """
            var bytes=java.lang.reflect.Array.newInstance(java.lang.Byte.TYPE,data.length);
            for(var i=0;i<data.length;i++)bytes[i]=data[i]>127?data[i]-256:data[i];
            files.writeBytes(path,bytes);
        """,
    }[engine]
    code = 'var path=fixture(".wav"),data=' + json.dumps(list(wav)) + ";" + write
    code += 'check(Number(new F(path).length())===data.length,"WAV fixture");'
    if name == "media.scanFile":
        expected = "true" if engine == "nodejs" else "undefined"
        code += 'check(api.scanFile(path)===' + expected + ',"scan return");'
    elif name == "media.onMediaScannerConnected":
        code += 'check(api.onMediaScannerConnected()===undefined,"connect callback");'
    else:
        code += ('var uri=android.net.Uri.fromFile(new F(path));'
                 'check(api.onScanCompleted(path,uri)===undefined,"scan callback");')
    return _wrapper(engine, obj, code + "return Number(new F(path).length())===data.length;")


def cases(inventory):
    for engine, access, module, name in inventory:
        if engine == "rhino" and name in ("Call", "With"):
            expr = _legacy(name)
        elif engine == "rhino" and name == "Module":
            expr = _wrapper(engine, "Module", _MODULE)
        elif engine == "rhino" and name == "continuation.await":
            expr = _AWAIT
        elif engine == "quickjs" and name == "newInjectableWebClient":
            expr = _CLIENT
        elif engine == "quickjs" and name == "console.setGlobalLogConfig":
            expr = _wrapper(engine, "console", _LOG)
        elif engine == "nodejs" and name == "$java.setDefaultThreadMode":
            expr = _THREAD
        elif engine == "nodejs" and name in ("$java.defineClass", "rhino.defineClass"):
            expr = _wrapper(engine, "$java" if access == "global" else 'require("rhino")', _CLASS)
        elif name in ("media.scanFile", "media.onMediaScannerConnected", "media.onScanCompleted"):
            expr = _media(engine, access, name)
        else:
            continue
        yield engine, access, name, expr, "checked"
