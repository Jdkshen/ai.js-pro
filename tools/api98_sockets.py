"""Device-only API probes. Use run(device.script, device.serial) inside device.forward().

The four clients send a per-run payload and verify the peer's response and
closing handshake. Pikafish uses the local checkout's exact NNUE via loopback.
"""
import base64
import contextlib
import hashlib
import json
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path
import secrets
import shutil
import subprocess
import threading
import time


_MODEL = Path(__file__).resolve().parents[1] / "third-party/Pikafish/src/pikafish.nnue"
_SHA = "7d13d73569a9b571ba0eb20cf1596247bc2a42738967e61afef6482b231e900e"
_SIZE = 50_706_378
_WS = (("nodejs", "WebSocket"), ("rhino", "newWebSocket"),
       ("rhino", "web.newWebSocket"), ("quickjs", "web.newWebSocket"))
_PIKA = tuple("pikafish." + k for k in ("start", "analyze", "analyzePosition", "stop", "quit"))


def _handler(token, model):
    class Handler(BaseHTTPRequestHandler):
        protocol_version = "HTTP/1.1"
        timeout = 6

        def log_message(self, *args):
            pass

        def do_GET(self):
            self.close_connection = True
            if model and self.path == "/" + token + "/model":
                self.send_response(200)
                self.send_header("Content-Type", "application/octet-stream")
                self.send_header("Content-Length", str(_SIZE))
                self.send_header("Cache-Control", "no-store")
                self.send_header("Connection", "close")
                self.end_headers()
                with _MODEL.open("rb") as f:
                    shutil.copyfileobj(f, self.wfile, 256 * 1024)
                return
            key = self.headers.get("Sec-WebSocket-Key", "")
            if (self.path != "/" + token + "/ws" or not key or
                    self.headers.get("Upgrade", "").lower() != "websocket"):
                self.send_error(404)
                return
            # Keep the handshake behind synchronous Rhino listener registration.
            time.sleep(0.12)
            accept = hashlib.sha1((key + "258EAFA5-E914-47DA-95CA-C5AB0DC85B11").encode()).digest()
            self.send_response(101)
            self.send_header("Upgrade", "websocket")
            self.send_header("Connection", "Upgrade")
            self.send_header("Sec-WebSocket-Accept", base64.b64encode(accept).decode())
            self.end_headers()
            self.close_connection = True
            # This test peer only accepts two small, complete, masked frames.
            for opcode in (1, 8):
                header = self.rfile.read(2)
                if len(header) != 2 or header[0] != 128 + opcode or not 128 <= header[1] <= 248:
                    return
                mask = self.rfile.read(4)
                raw = self.rfile.read(header[1] - 128)
                if len(mask) != 4 or len(raw) != header[1] - 128:
                    return
                payload = bytes(v ^ mask[i % 4] for i, v in enumerate(raw))
                if opcode == 1:
                    if payload != ("回环-" + token).encode():
                        return
                    payload = b"ack:" + payload
                elif payload != b"\x03\xe8K98":
                    return
                self.wfile.write(bytes([128 + opcode, len(payload)]) + payload)

    return Handler


@contextlib.contextmanager
def _serve(token, model):
    if model:
        with _MODEL.open("rb") as f:
            if _MODEL.stat().st_size != _SIZE or hashlib.file_digest(f, "sha256").hexdigest() != _SHA:
                raise ValueError("Local Pikafish fixture differs from the tested weights")
    with ThreadingHTTPServer(("127.0.0.1", 0), _handler(token, model)) as server:
        server.daemon_threads = False
        thread = threading.Thread(target=server.serve_forever)
        thread.start()
        try:
            yield server.server_port
        finally:
            server.shutdown()
            thread.join()


@contextlib.contextmanager
def _reverse(serial, host_port):
    def reverse(*args):
        return subprocess.check_output(["adb", "-s", serial, "reverse", *args],
                                       encoding="utf8", timeout=10).strip()
    port = reverse("tcp:0", "tcp:" + str(host_port))
    if not port.isdigit():
        raise RuntimeError("adb reverse did not allocate a port")
    try:
        yield port
    finally:
        reverse("--remove", "tcp:" + port)


def _websocket(engine, name, addr, token, stop_observing=False):
    node = engine == "nodejs"
    create = ("new " if node else "") + name + "(" + json.dumps("ws://" + addr + "/ws") + ")"
    listeners = """
socket.onopen=opened;
socket.onmessage=function(e){message(e.data)};
socket.onerror=function(){finish('socket error')};
socket.onclose=function(e){closed(e.code,e.reason)};
""" if node else """
socket.on('open',function(response,peer){
    if(!same(peer))return finish('bad open peer');
    opened();
});
socket.on('text',function(value,peer){
    if(!same(peer))return finish('bad text peer');
    message(value);
});
socket.on('failure',function(err){finish('failure '+String(err).slice(0,100))});
socket.on('closed',function(code,reason,peer){
    if(!same(peer))return finish('bad closed peer');
    closed(code,reason);
});
"""
    if not node:
        match = "peer===socket" if engine == "quickjs" else "peer&&peer.equals(socket)"
        listeners = "var same=function(peer){return " + match + "};" + listeners
    stop = "events.stopObserving();" if engine == "quickjs" and stop_observing else ""
    return """
(function(){
    var msg='回环-TOKEN',socket,timer,stage=0,done=false;
    function finish(value){
        if(done)return;
        done=true;clearTimeout(timer);
        try{if(socket&&value!==1)CANCEL}finally{
            STOP
            console.log('K96='+JSON.stringify([value]));
        }
    }
    function opened(){
        if(stage!==0)return finish('duplicate open');
        stage=1;
        if(socket.send(msg)===false)finish('send refused');
    }
    function message(data){
        if(stage!==1||String(data)!=='ack:'+msg)return finish('bad echo');
        stage=2;
        if(socket.close(1000,'K98')===false)finish('close refused');
    }
    function closed(code,reason){
        finish(stage===2&&Number(code)===1000&&String(reason)==='K98'?1:'bad close '+code);
    }
    timer=setTimeout(function(){finish('timeout stage '+stage)},4800);
    try{
        socket=CREATE;
        LISTEN
    }catch(e){finish('error '+String(e).slice(0,100))}
})();
""".replace("TOKEN", token).replace("CREATE", create).replace("LISTEN", listeners).replace(
        "CANCEL", "socket.close();" if node else "socket.cancel();").replace("STOP", stop)


def _pikafish(addr):
    return r"""
(function(){
    var results=['not started','not run','not run','not run','not run'],step=0;
    var F=Java.type('java.io.File'),root=String(files.cwd()).replace(/\/+$/,'');
    var f,owned=false,started=false,worker;
    var fen='rnbakabnr/9/1c5c1/p1p1p1p1p/9/9/P1P1P1P1P/1C5C1/9/RNBAKABNR w - - 0 1';
    function check(ok,reason){if(!ok)throw Error(reason)}
    function record(ok,err){results[step++]=ok?1:String(err||'unexpected').slice(0,120)}
    try{
        check(/^\/.+\/mcp-test-\d+$/.test(root)&&String(new F(root).getCanonicalPath())===root,
            'run_test required');
        check(pikafish.available()&&!pikafish.isRunning(),'unavailable or already in use');
        var path=root+'/api98-'+Date.now()+'-'+Math.floor(Math.random()*1e9)+'.nnue';
        f=new F(path);owned=f.createNewFile();check(owned,'fixture collision');
        var hash=Java.type('java.security.MessageDigest').getInstance('SHA-256');
        var source=new (Java.type('java.net.URL'))('http://ADDRESS/model').openConnection();
        source.setConnectTimeout(2500);source.setReadTimeout(3500);
        try{
            var stream=new (Java.type('java.security.DigestInputStream'))(source.getInputStream(),hash);
            try{
                var output=new (Java.type('java.io.FileOutputStream'))(f);
                try{Java.type('android.os.FileUtils').copy(stream,output)}finally{output.close()}
            }finally{stream.close()}
        }finally{source.disconnect()}
        var digest=hash.digest().map(function(x){return ('0'+(x&255).toString(16)).slice(-2)}).join('');
        check(f.length()===SIZE&&digest==='DIGEST','NNUE transfer mismatch');
        check(!pikafish.isRunning(),'Pikafish in use');
        var a=pikafish.start({evalFile:path,threads:1,hashMb:16});
        started=a.ok===true&&pikafish.isRunning();
        check(started,a.error||'start failed');
        record(a.running===true&&a.evalFile===path&&a.threads===1&&a.hashMb===16,'bad configuration');
        var r=pikafish.analyze(fen,120,2000,1,2);
        record(r.ok&&/^[a-i][023][a-i][0-9]$/.test(r.move)&&r.candidates.length>0,r.error||r.move);
        r=pikafish.analyzePosition('position fen '+fen+' moves b0c2',120,2000,1,2);
        record(r.ok&&/^[a-i][679][a-i][0-9]$/.test(r.move)&&r.candidates.length>0,r.error||r.move);
        worker=threads.start(function(){
            sleep(260);
            return pikafish.stop()===undefined;
        });
        var t=Date.now();
        r=pikafish.analyze(fen,2600,4100,1,0);
        var elapsed=Date.now()-t;
        record(worker.waitForResult(1500)===true&&r.ok&&/^[a-i][0-9][a-i][0-9]$/.test(r.move)&&
            elapsed>=100&&elapsed<1900&&pikafish.isRunning(),r.error||'elapsed '+elapsed);
    }catch(e){results[step]='error '+String(e).slice(0,130)}
    finally{
        try{
            if(worker&&!worker.join(1000)){worker.interrupt();worker.join(1000)}
        }finally{
            try{
                if(started)results[4]=pikafish.quit()===undefined&&!pikafish.isRunning()?1:'quit failed';
            }finally{
                if(owned)check(String(f.getCanonicalPath())===path&&f.isFile()&&f['delete'](),
                    'NNUE cleanup failed '+path);
            }
        }
    }
    console.log('K96='+JSON.stringify(results));
})();
""".replace("ADDRESS", addr).replace("SIZE", str(_SIZE)).replace("DIGEST", _SHA)


def run(script, serial, *, only="all", stop_observing=False):
    """Use only='ws', 'pikafish', 'quickjs', 'rhino' or 'nodejs' for a subset."""
    if only not in ("all", "ws", "pikafish", "quickjs", "rhino", "nodejs"):
        raise ValueError(only)
    token = secrets.token_hex(16)
    model = only in ("all", "pikafish")
    rows = []
    with _serve(token, model) as host, _reverse(serial, host) as device:
        addr = "127.0.0.1:" + device + "/" + token
        probes = [("quickjs", _PIKA, _pikafish(addr))] if model else []
        probes.extend((e, (n,), _websocket(e, n, addr, token, stop_observing))
                      for e, n in _WS if only in ("all", "ws", e))
        for engine, names, code in probes:
            try:
                run_id, values = script(engine, code)
                if len(values) != len(names):
                    raise ValueError("wrong result count")
            except RuntimeError as exc:
                run_id, values = None, [str(exc)[:160]] * len(names)
            rows.extend([engine, "global", n, v, run_id] for n, v in zip(names, values))
    return rows
