"""One run_test per execution probe. Supply the test APK's public signing
certificate SHA-256 in AIJS_API98_CERT_SHA256 to include signed SJBC fixtures.

execAutoFile is excluded here. The legacy raw backend requires su; the
explicit ADB short-tap suite requires a dedicated foreground test fixture.
"""
from functools import lru_cache
import json
import os
from pathlib import Path
import re
import subprocess

from api98_jobs import _guard


_FILES = """
var owned=[];
function fixture(ext){
    var p=cwd+"/api98-"+token+ext,f=new F(p);
    check(String(f.getCanonicalPath())===p&&f.createNewFile(),"fixture collision");
    owned.push([p,f]);
    return p;
}
try{
"""
_CLEANUP = """
}finally{
    var failed=[];
    while(owned.length){
        var pair=owned.pop(),p=pair[0],f=pair[1];
        try{
            if(String(f.getCanonicalPath())!==p||!f.isFile()||!f["delete"]()||f.exists())failed.push(p);
        }catch(e){failed.push(p);}
    }
    check(!failed.length,"leftover "+failed.join(","));
}
})()
"""


def _wrapper(engine, obj, code):
    start = "(async " if engine == "nodejs" else "("
    return start + "function(){" + _guard(engine, obj) + _FILES + code + _CLEANUP


# A child never polls, accesses other files or starts UI. It exits even if
# its parent disappears, and only writes into the pre-existing marker file.
_CHILD = r"""
var label="api98-"+token,mark=fixture(".txt"),expected="done:"+token;
files.write(mark,token);
var source="// @engine quickjs\nvar p="+JSON.stringify(mark)+",k="+JSON.stringify(token)+";"+
    "if(files.exists(p)&&String(files.read(p))===k)files.write(p,'done:'+k);";
var config={path:[cwd],workingDirectory:cwd,loopTimes:1};
function marked(){return String(files.read(mark))===expected;}
ASYNC function waitFor(predicate,ms){
    var until=Date.now()+ms;
    while(!predicate()){
        if(Date.now()>=until)return false;
        PAUSE
    }
    return true;
}
"""
_TARGET = """
var path=fixture(".js");
files.write(path,source);
check(String(files.read(path))===source,"wrong child script");
"""
_CONTROLLER = """
var h=api.startFloatingController(path,config,{runImmediately:false});
try{
    check(String(h.getPath())===path&&!h.isRunning()&&!marked(),"controller initial state");
    check(h.start()===true,"controller start");
    check(AWAIT waitFor(function(){return marked()&&!h.isRunning();},7000),"controller result");
    return true;
}finally{
    try{
        if(h.isRunning()){
            h.stop();
            check(AWAIT waitFor(function(){return !h.isRunning();},1500),"controller still active");
        }
    }finally{h.close();}
}
"""
_ENGINE = """
function engine(){return ENGINE;}
function ended(){var e=engine();return e!=null&&e.isDestroyed();}
try{
    check(waitFor(ended,7000),"child timeout");
    check(marked(),"child marker missing");
    return true;
}finally{
    if(!ended()){
        var target=engine();
        if(target)target.forceStop();
        check(waitFor(ended,1500),"child still active");
    }
}
"""
_NODE = """
var state="",child=null;
function started(){child=h.engineOrNull;}
function success(){state="ok";}
function exception(exec,error){state="error "+String(error);}
function ended(){
    if(!state)return false;
    return !child||!api.getRunningEngines().some(function(e){return e.id===child.id;});
}
try{
    h.on("start",started);
    h.on("success",success);
    h.on("exception",exception);
    check(await waitFor(ended,7000),"child timeout");
    check(state==="ok",state);
    check(marked(),"child marker missing");
    return true;
}finally{
    try{
        if(!state){
            child=child||h.engineOrNull;
            if(child&&child.id!==api.myEngine().id&&String(child.source)===origin)child.forceStop();
            check(await waitFor(ended,1500),"child still active");
        }
    }finally{
        h.off("start",started);
        h.off("success",success);
        h.off("exception",exception);
    }
}
"""


def _execution(engine, access, method):
    obj = 'require("engines")' if access == "require" else "engines"
    code = _CHILD
    if method != "execScript":
        code += _TARGET
    if method == "startFloatingController":
        code += _CONTROLLER
    else:
        code += ("var origin=label,h=api.execScript(label,source,config);"
                 if method == "execScript" else
                 "var origin=path,h=api.execScriptFile(path,config);")
        if engine == "nodejs":
            code += _NODE
        else:
            handle = ("h.getEngine()" if engine == "rhino" else
                      "h.javaObject.getEngine()" if access == "require" else "h")
            code += _ENGINE.replace("ENGINE", handle)
    node = engine == "nodejs"
    code = (code.replace("ASYNC ", "async " if node else "")
            .replace("AWAIT ", "await " if node else "")
            .replace("PAUSE", "await new Promise(function(r){setTimeout(r,40);});" if node else "sleep(40);"))
    return _wrapper(engine, obj, code)


# Use the repository compiler and v5 packer in memory, with the same host
# order as sjbc-pack.mjs. The two distinct prints detect a dropped entry index.
_COMPILE = """
const {compile}=require("./ajs2sjbc.js");
const {buildV5}=require("./pack_v5.js");
const {masterFromCert}=require("./keyderiv.js");
const program=compile('function probe(){print("api98-entry");} print("api98-main");',
    ["print","len","push","slice0"]);
const blob=buildV5(program,masterFromCert(process.argv[1]));
process.stdout.write(JSON.stringify(Array.from(blob)));
"""


@lru_cache(maxsize=1)
def _sjbc_bytes(cert):
    if not re.fullmatch(r"[0-9a-fA-F]{64}", cert):
        raise ValueError("AIJS_API98_CERT_SHA256 must be the test APK signing certificate SHA-256")
    return subprocess.check_output(
        ["node", "-e", _COMPILE, cert], cwd=Path(__file__).resolve().parent / "sjbc",
        text=True, timeout=10,
    )


def _sjbc(cert, name):
    call, expected = (("api.run(path)", "api98-main") if name == "sjbc.run" else
                      ("api.runEntry(path,1)", "api98-entry"))
    return _wrapper("quickjs", "sjbc", """
var path=fixture(".sjbc"),bytes=new Uint8Array(BYTES);
files.writeBytes(path,bytes);
check(Number(new F(path).length())===bytes.length,"SJBC write");
var result=CALL;
return result.ok===true&&result.path===path&&result.steps>0&&
    result.entries.length===2&&result.entries[0]!==result.entries[1]&&
    result.prints.length===1&&result.prints[0]==="EXPECTED";
""".replace("BYTES", _sjbc_bytes(cert)).replace("CALL", call).replace("EXPECTED", expected))


def cases(inventory):
    cert = os.environ.get("AIJS_API98_CERT_SHA256", "").strip()
    for engine, access, module, name in inventory:
        if module == "engines" and name in (
            "engines.execScript", "engines.execScriptFile", "engines.startFloatingController",
        ):
            expression = _execution(engine, access, name.split(".")[-1])
        elif cert and engine == "quickjs" and name in ("sjbc.run", "sjbc.runEntry"):
            expression = _sjbc(cert, name)
        else:
            continue
        yield engine, access, name, expression, "checked"
