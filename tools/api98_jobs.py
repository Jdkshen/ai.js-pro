"""Positive scheduler, custom settings and sensor probes for isolated MCP run_test."""
import json


# Each query/removal case also exercises a positive add. Identical expressions
# can be coalesced by the runner, but every entry can be run independently.
_ADD = {
    "addDailyTask", "addWeeklyTask", "addOneTimeTask", "addDisposableTask",
    "addIntentTask", "addBroadcastIntentTask", "addActivityIntentTask",
}
_FIXTURE = {
    "queryTimedTasks": "addDisposableTask", "removeTimedTask": "addDisposableTask",
    "queryIntentTasks": "addIntentTask", "removeIntentTask": "addIntentTask",
}


def _java(engine, name):
    if engine == "rhino":
        return "Packages." + name
    find = "$java.findClass" if engine == "nodejs" else "Java.type"
    return find + "(" + json.dumps(name) + ")"


def _guard(engine, obj):
    context = "$autojs.androidContext" if engine == "nodejs" else "context"
    return (
        "var api=" + obj + ",ctx=" + context + ",F=" + _java(engine, "java.io.File") + ";"
        "var token=String(" + _java(engine, "java.util.UUID") + ".randomUUID().toString());"
        + r"""
function check(ok,message){if(!ok)throw Error(message+" "+token);}
check(/^[a-f0-9-]{36}$/.test(token),"invalid nonce");
var cwd=String(files.cwd()).replace(/\/+$/,""),dir=new F(cwd);
check(/^\/.*\/mcp-test-\d+$/.test(cwd)&&String(dir.getCanonicalPath())===cwd&&
    String(dir.getParent())===String(ctx.getNoBackupFilesDir().getCanonicalPath()),"run_test required");
""")


# Calculate wall-clock fields with Android's calendar. The JS engine may use
# UTC. The host only schedules tasks within two days, except that a daily task
# must enter that window. Keep it at least eleven hours away.
_CLOCK = """
var now=CALENDAR.getInstance(),hour=(Number(now.get(11))+12)%24;
var weekday=(Number(now.get(7))-1+4)%7;
var time=("0"+hour).slice(-2)+":30",millis=(hour*60+30)*60000;
"""


def _options(engine, add):
    if add in ("addDailyTask", "addWeeklyTask"):
        code = _CLOCK.replace("CALENDAR", _java(engine, "java.util.Calendar"))
        if add == "addDailyTask":
            return code + "var flag=127,opts={path:path,time:time};"
        return code + "var flag=1<<weekday,opts={path:path,time:time,daysOfWeek:[weekday]};"
    if add in ("addDisposableTask", "addOneTimeTask"):
        return "var flag=0,millis=Date.now()+30*86400000,opts={path:path,date:millis};"
    # Always pass a private action, including for the Activity variant whose
    # default is ACTION_VIEW. Never actually send the intent.
    return ('var action="com.jdkshen.aijspro.api98."+token,'
            'opts={path:path,action:action,type:"' +
            ("activity" if add == "addActivityIntentTask" else "broadcast") + '"};')


_TASK = """
var path=cwd+"/api98-"+token+".js",file=new F(path);
OPTIONS
function rows(list){
    if(Array.isArray(list))return list;
    var a=[];
    for(var i=0,n=Number(list.size());i<n;i++)a.push(list.get(i));
    return a;
}
function idOf(t){return Number(ID);}
function pathOf(t){return String(PATH);}
function owned(t,id){return t!=null&&idOf(t)===id&&pathOf(t)===path&&MATCH;}
function valid(id){return id>0&&id<=9007199254740991&&Math.floor(id)===id&&!before[id];}
var before={},initial=rows(AWAIT api.queryKINDTasks({}));
for(var i=0;i<initial.length;i++){
    var t=initial[i];
    check(pathOf(t)!==path&&UNUSED,"task already exists");
    before[idOf(t)]=true;
}
check(String(file.getCanonicalPath())===path&&file.createNewFile(),"file collision");
try{
    files.write(path,"// api98 "+token);
    check(String(files.read(path))==="// api98 "+token,"fixture write");
    var id=0,verified=false;
    try{
        var result=AWAIT api.ADD(opts);
        id=idOf(result);
        check(valid(id)&&owned(result,id),"bad new task");
        var list=rows(AWAIT api.queryKINDTasks(FILTER));
        check(list.length===1&&owned(list[0],id),"bad query");
        var t=AWAIT api.getKINDTask(id);
        check(owned(t,id)&&VALUE,"bad readback");
        verified=true;
    }finally{
        // An add can throw after the insert. Recover by exact owned path
        // without assuming the filter under test works.
        var pending=rows(AWAIT api.queryKINDTasks({})).filter(function(row){return pathOf(row)===path;});
        for(var j=0;j<pending.length;j++){
            var key=idOf(pending[j]);
            check(valid(key)&&owned(pending[j],key),"unowned task");
            check(owned(AWAIT api.getKINDTask(key),key),"changed task");
            check((AWAIT api.removeKINDTask(key))===true,"remove failed");
            check((AWAIT api.getKINDTask(key))==null,"id remains");
        }
        check(rows(AWAIT api.queryKINDTasks({path:path})).length===0,"path remains");
        if(verified)check(pending.length===1&&idOf(pending[0])===id,"unexpected removal count");
    }
    return true;
}finally{
    check(String(file.getCanonicalPath())===path&&file.isFile()&&
        file["delete"]()&&!file.exists(),"fixture cleanup");
}
"""


def _task(engine, obj, add):
    node = engine == "nodejs"
    intent = add.endswith("IntentTask")
    def field(name):
        return "t." + name if node else "t.get" + name[0].upper() + name[1:] + "()"

    action = "String(" + field("action") + ")"
    timing = "Number(" + field("timeFlag") + ")===flag&&Number(" + field("millis") + ")===millis"
    source = (_TASK.replace("OPTIONS", _options(engine, add))
              .replace("ID", field("id")).replace("PATH", field("scriptPath"))
              .replace("MATCH", action + "===action" if intent else "true")
              .replace("UNUSED", action + "!==action" if intent else "true")
              .replace("VALUE", "true" if intent else timing)
              .replace("FILTER", "{path:path,action:action}" if intent else "{path:path}")
              .replace("KIND", "Intent" if intent else "Timed").replace("ADD", add)
              .replace("AWAIT ", "await " if node else ""))
    return ("(async " if node else "(") + "function(){" + _guard(engine, obj) + source + "})()"


# ScriptSettings.setCustom(false) still persists a key. Use the same locked,
# per-key API as ScriptBooleanPrefs to remove only our own absent-before key.
_SETTING = """
var root=String(ctx.getFilesDir().getCanonicalPath())+"/pref-sync";
var name="script-booleans.pref",key="api98."+token;
var paths=[root,root+"/"+name,root+"/"+name+".lock"];
for(var i=0;i<paths.length;i++){
    check(String(new F(paths[i]).getCanonicalPath())===paths[i],"unexpected prefs path");
}
var prefs=new Prefs(new Store(new F(root),5000,5),name);
check(prefs.string(key)==null&&api.isEnabled(key)===false,"key collision");
try{
    api.setEnabled(key,true);
    check(api.isEnabled(key)===true&&String(prefs.string(key))==="true","flag not set");
    api.setEnabled(key,false);
    return api.isEnabled(key)===false&&String(prefs.string(key))==="false";
}finally{
    prefs.remove(key);
    check(prefs.string(key)==null&&api.isEnabled(key)===false,"flag cleanup");
}
"""


def _setting(engine, obj):
    package = "com.stardust.autojs.core.pref."
    return ("(function(){" + _guard(engine, obj) +
            "var Store=" + _java(engine, package + "FileCrossProcessPrefsStore") +
            ",Prefs=" + _java(engine, package + "CrossProcessPrefs") + ";" + _SETTING + "})()")


# Only the per-script sensors emitter is used. No hardware registration and
# no dispatch on the runtime-wide events object. Exit is the queued event.
_SENSOR = """
(function(){
    var calls=0,s=sensors;
    function listener(){calls++;}
    if(Number(s.listenerCount("exit"))!==0)throw Error("existing listener");
    try{
        s.on("exit",listener);
        return s.emit("exit")===true&&calls===0&&s.cancelPendingEmitAsync()===true&&
            s.cancelPendingEmitAsync()===false&&s.emitSync("exit")===true&&calls===1;
    }finally{
        try{s.cancelPendingEmitAsync();}finally{s.removeListener("exit",listener);}
        if(Number(s.listenerCount("exit"))!==0)throw Error("listener cleanup");
    }
})()
""".strip()


def cases(inventory):
    for engine, access, module, name in inventory:
        obj = module if access == "global" else "require(" + json.dumps(module) + ")"
        key = name.split(".")[-1]
        if module in ("work_manager", "timers", "$tasks") and (key in _ADD or key in _FIXTURE):
            expression = _task(engine, obj, _FIXTURE.get(key, key))
        elif name in ("settings.setEnabled", "$settings.setEnabled"):
            expression = _setting(engine, obj)
        elif engine == "rhino" and name == "sensors.cancelPendingEmitAsync":
            expression = _SENSOR
        else:
            continue
        yield engine, access, name, expression, "checked"
