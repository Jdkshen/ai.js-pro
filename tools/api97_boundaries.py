"""Per-execution APIs. No system consent, commands or settings changes."""
def cases(inventory):
    for e,a,m,n in inventory:
        api = n if a=="global" else 'require("'+m+'").'+n[len(m)+1:]
        level='checked'
        node=e=='nodejs'
        expr=None
        def rejected(call,pattern):
            return ('(async function(){try{await ' if node else '(function(){try{')+call+';return false}catch(x){if(/'+pattern+'/i.test(String(x)))return true;throw x}})()'
        if n=='shizuku.requestPermission':
            expr=rejected(api+'(0)','timeout.*1000')
            level='negative'
        elif n=='shizuku.shell':
            expr=rejected(api+'(null)','command.*字符串')
            level='negative'
        elif n in ('settings.setEnabled','$settings.setEnabled'):
            expr=rejected(api+'("",false)','不能为空|非空字符串|empty|未知|不支持|无效|unsupported|key|名称|设置项')
            level='negative'
        elif n=='console.setGlobalLogConfig' and e=='quickjs':
            expr=rejected(api+'({rootLevel:"__bad97"})','未知日志级别')
            level='negative'
        elif n in ('$debug.gc','debug.gc'):
            expr='(function(){'+api+'();return true})()'
        elif n=='continuation.delay' and e=='quickjs':
            expr='(function(){var start=Date.now();continuation.delay(16);return Date.now()-start>=14})()'
        elif n in ('continuation.create','continuation.await') and e=='quickjs':
            expr = ('(function(){var p=continuation.create();setTimeout(function(){p.resume(9)},10);return p.await(1500)===9})()'
                    if n=='continuation.create' else 'continuation.await(Promise.resolve(42),1500)===42')
        elif n=='threads.exit' and e=='rhino':
            expr='(function(){var p=threads.pool({corePoolSize:0,maxPoolSize:1});try{threads.exit();if(!p.isShutdown())return false;try{threads.pool({corePoolSize:0,maxPoolSize:1});return false}catch(e){return /script exiting/i.test(String(e))}}finally{p.shutdownNow()}})()'
        elif n=='events.recycle' and e=='rhino':
            expr='(function(){var B=com.stardust.autojs.core.boardcast.Broadcast;events.recycle();return B.unregisterListener(runtime.events.broadcast)===false})()'
        elif n=='newWebSocket' and e=='rhino':
            expr=rejected('newWebSocket("not-a-url")','invalid|expected|url|http')
            level='negative'
        elif n=='$shell' and e=='quickjs':
            expr='(function(){var r=$shell("echo api97",{root:false});return r.code===0&&String(r.result).trim()==="api97"})()'
        elif e=='rhino' and n in ('Call','With'):
            expr=rejected('new '+n+'()',n+'.*deprecated')
            level='negative'
        elif e=='rhino' and n in ('Continuation','CallSite'):
            expr='(new '+n+'()) instanceof '+n
        elif e=='rhino' and n=='newInjectableWebView':
            expr='ui.run(function(){var v=newInjectableWebView(context);try{return v.getParent()==null&&v.getSettings().getJavaScriptEnabled()===true&&String(v.getClass().getSimpleName())==="InjectableWebView"}finally{v.destroy()}})'
        elif e=='rhino' and n=='console.setGlobalLogConfig':
            expr='(function(){console.setGlobalLogConfig({rootLevel:"INFO"});var r=console.getGlobalLogConfig();return r.rootLevel==="INFO" && r.file==null})()'
        elif e=='rhino' and n=='continuation.delay':
            expr='(function(){var start=Date.now();continuation.delay(25);return Date.now()-start>=20})()'
        if expr:
            yield e,a,n,expr,level
