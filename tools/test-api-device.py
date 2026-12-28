"""Run from the repo root with python -B tools/test-api-device.py --serial ... --output NEW_DIR.

Requires an already installed test build, USB debugging and its local MCP service.
Only run with reviewed source fixtures. No permission or UI confirmation is automated.
Each script must have a CLEANED receipt. Keep execution IDs and assertion results
in the dedicated output directory. Do not overwrite the packaged device evidence.
"""
import argparse
import collections
import contextlib
import json
from pathlib import Path
import re
import subprocess
import threading
import time
import urllib.request as http
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from api_core_examples import cases as core_cases

@contextlib.contextmanager
def forward():

    def adb(*args):
        return subprocess.check_output(['adb', '-s', serial, 'forward', *args], encoding='utf8').strip()
    port = adb('tcp:0', 'tcp:' + str(device_port))
    assert port.isdigit()
    try:
        yield ('http://127.0.0.1:' + port + '/mcp')
    finally:
        adb('--remove', 'tcp:' + port)
source = Path('apps/app/src/main/assets/docs/api-reference-data.js')
R = json.loads(source.read_text(encoding='utf8').split('=', 1)[1].strip()[:-1])['records']
inventory = [(e, r['access'], r['module'], n) for r in R if 'members' in r for e in r['engines'] for n in r['members']]

def js(s):
    return json.dumps(s, ensure_ascii=False, separators=(',', ':'))

def exp(a, m, n):
    if a == 'require':
        return 'require(' + js((n if n.startswith('node:') else 'node:' + n) if m == 'builtin' else m) + ')' + ('' if m == 'builtin' else n[len(m):])
    return n

def script(e, code):
    params = dict(engine=e, source=code, wait=True, timeoutSeconds=12, includeLogs=True)
    body = js(dict(jsonrpc='2.0', id=7, method='tools/call', params=dict(name='run_test', arguments=params)))
    req = http.Request(url, body.encode(), {'Content-Type': 'application/json', 'Accept': 'application/json, text/event-stream'})
    d = json.load(http.urlopen(req, timeout=22))
    r = d.get('result', {}).get('structuredContent', {})
    r = r.get('data', r)
    if r.get('testCleanup', {}).get('state') == 'ACTIVE' and r.get('executionId'):

        def request(name):
            req = http.Request(url, js(dict(jsonrpc='2.0', id=8, method='tools/call', params=dict(name=name, arguments=dict(executionId=r['executionId'])))).encode(), {'Content-Type': 'application/json', 'Accept': 'application/json, text/event-stream'})
            res = json.load(http.urlopen(req, timeout=8))['result']['structuredContent']
            return res.get('data', res)
        request('stop_script')
        time.sleep(0.4)
        print('timeout', r['runId'], request('get_execution').get('testCleanup', {}).get('state'))
    if r.get('status') != 'SUCCEEDED' or r.get('timedOut') or r.get('testCleanup', {}).get('state') != 'CLEANED':
        raise RuntimeError(str((r.get('status'), r.get('error'), r.get('testCleanup', {}).get('state')))[:195])
    lines = [str(l['content']) for l in r.get('logs', []) if str(l['content']).startswith('K96=')]
    if len(lines) != 1:
        err = [str(l['content'])[:145] for l in r.get('logs', []) if l.get('level') == 'ERROR']
        raise RuntimeError(str((e, r.get('status'), r.get('runId'), err[:1])))
    return (r['runId'], json.loads(lines[0][4:]))

def save(name, obj):
    (out / (name + '.json')).write_text(js(obj), encoding='utf8')

def smoke(rows):
    names = []
    for e, a, m, n in rows:
        sensitive = re.search('(?i)(^auto[.](root.*|service|windows|windowRoots)$|^accessibility[.](service|root.*|windows)$|^app[.](currentActivity|topActivity|installed.*List)$|androidid$|^device[.](serial|fingerprint|imei|macaddress|ssid)$|clipboardmanager|^ui[.]activity$|^password$)', n)
        if n.startswith('device.get'):
            sensitive = False
        if sensitive:
            names.append('["skip"]')
            continue
        expr = exp(a, m, n)
        if expr == 'undefined' or expr == 'NaN' or expr == 'Infinity':
            expr = 'globalThis.' + expr
        names.append('probe(function(){return ' + expr + ';})')
    return '(function(){\n function probe(get){try{var value=get();return [value===null?"null":typeof value]}catch(x){return ["error",String(x).slice(0,72)]}}\n console.log(\'K96=\'+JSON.stringify([' + ','.join(names) + ']));})();'

def run_smoke(rows, lab, size=100):
    results = []
    for e in ('rhino', 'quickjs', 'nodejs'):
        batch = [r for r in rows if r[0] == e]
        for i in range(0, len(batch), size):
            current = batch[i:i + size]
            rid, res = script(e, smoke(current))
            assert len(res) == len(current)
            results.extend([list(k) + v + [rid] for k, v in zip(current, res)])
            save(lab, results)
        print(e, collections.Counter((r[4] for r in results if r[0] == e)), flush=True)
    return results

def cases(key):
    src = json.loads(Path('tools/api_' + key + '_cases.json').read_text(encoding='utf8'))
    if isinstance(src, dict):
        src = [dict(name=n, test=t, engine='*', access='global') for n, t in src.items()]
    return [(e, r['access'], r['name'], r['test']) for r in src for e in (('rhino', 'quickjs', 'nodejs') if r['engine'] == '*' else [r['engine']])]

def test_cases(src, lab, nruns=23):
    results = []
    for e in ('rhino', 'quickjs', 'nodejs'):
        for deferred in (False, True):
            group = [s for s in src if s[0] == e and (
                s[2].endswith('Async') or s[2] in ('lang.delay', 'lang.promise')
                or s[3].lstrip().startswith(('/*async*/', '(async', 'async '))
            ) == deferred]
            for start in range(0, len(group), nruns):
                rows = group[start:start + nruns]
                code = "(function(){function done(v){return v===true?1:'unexpected '+String(v).slice(0,40)}function fail(x){return 'error '+String(x).slice(0,90)}function check(fn){try{return " + ('Promise.resolve(fn()).then(done,fail)' if deferred else 'done(fn())') + '}catch(x){return fail(x)}}function report(arr){console.log("K96="+JSON.stringify(arr))}var r=[' + ','.join(('check(function(){return (' + t[3] + ');})' for t in rows)) + '];' + ('Promise.all(r).then(report)' if deferred else 'report(r)') + '})();'
                rid, values = script(e, code)
                assert len(rows) == len(values)
                results.extend([list(k[:3]) + [v, rid] for k, v in zip(rows, values)])
                save(lab, results)
        print(e, len([t for t in results if t[0] == e]), 'failures', sum((1 for t in results if t[0] == e and t[3] != 1)), flush=True)
    return results

@contextlib.contextmanager
def loopback():

    class Echo(BaseHTTPRequestHandler):

        def log_message(self, *args):
            pass

        def echo(self):
            if self.headers.get('Transfer-Encoding') == 'chunked':
                chunks = []
                while True:
                    length = int(self.rfile.readline().strip(), 16)
                    if not length:
                        self.rfile.readline()
                        break
                    chunks.append(self.rfile.read(length))
                    self.rfile.readline()
                body = b''.join(chunks)
            else:
                body = self.rfile.read(int(self.headers.get('Content-Length', '0')))
            expect = self.path.strip('/')
            valid = self.command == expect and (expect not in ('POST', 'PUT', 'PATCH') or b'probe' in body)
            self.send_response(200 if valid else 422)
            self.send_header('Content-Type', 'application/json')
            self.end_headers()
            if self.command != 'HEAD':
                self.wfile.write(b'{"echo":"ok"}')
        do_GET = do_HEAD = do_OPTIONS = do_DELETE = do_POST = do_PUT = do_PATCH = echo
    with ThreadingHTTPServer(('127.0.0.1', 0), Echo) as server:

        def reverse(*args):
            return subprocess.check_output(['adb', '-s', serial, 'reverse', *args], encoding='utf8').strip()
        t = threading.Thread(target=server.serve_forever, daemon=True)
        t.start()
        try:
            port = reverse('tcp:0', 'tcp:' + str(server.server_port))
            assert port.isdigit(), port
            try:
                yield ('http://127.0.0.1:' + port + '/')
            finally:
                reverse('--remove', 'tcp:' + port)
        finally:
            server.shutdown()
            t.join()

def main():
    global serial, out, device_port, url
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--serial', required=True)
    parser.add_argument('--output', required=True, type=Path)
    parser.add_argument('--port', default=8765, type=int)
    opts = parser.parse_args()
    serial = opts.serial
    device_port = opts.port
    out = opts.output
    out.mkdir(exist_ok=False)
    results = []
    with forward() as url:
        for module in ('core', 'selector', 'host', 'host_extra', 'media', 'media_extra', 'extension', 'cv', 'cv_extra', 'zip_extra'):
            batch = list(core_cases(inventory)) if module == 'core' else cases(module)
            print(module, flush=True)
            size = {'cv_extra': 4, 'zip_extra': 6, 'media_extra': 6}.get(module, 16)
            results += test_cases(batch, module, size)
        with loopback() as addr:
            batch = [(e, a, n, t.replace('__ECHO__', addr)) for e, a, n, t in cases('local_extra')]
            results += test_cases(batch, 'local_extra', 6)
        surface = run_smoke(inventory, 'surface', 78)
    failures = [r for r in results if r[3] != 1]
    expected = {tuple(r[:4]): r[4] for r in json.loads(Path('docs/guides/api-device-checks.json').read_text(encoding='utf8'))['rows']}
    differences = [r for r in surface if expected.get(tuple(r[:4])) != r[4]]
    report = {'assertions': len(results), 'passed': len(results) - len(failures), 'failures': failures, 'batchCount': len({r[-1] for r in results + surface}), 'entries': len(surface), 'changed': differences, 'expectedCount': len(expected)}
    save('summary', report)
    print(js(report)[:650])
    if failures or differences or len(surface) != len(expected):
        raise SystemExit(1)
if __name__ == '__main__':
    main()
