"""Read every member through the phone MCP, including the shared three-engine contracts.
Run from the project root with --serial SERIAL --output NEW_FILE. Does not run scripts.
"""
import argparse
import concurrent.futures
import hashlib
import json
import subprocess
import threading
import time
import urllib.request
from pathlib import Path


def main():
    p = argparse.ArgumentParser(description=__doc__)
    p.add_argument('--serial', required=True)
    p.add_argument('--output', required=True, type=Path)
    p.add_argument('--limit', type=int)
    p.add_argument('--workers', type=int, choices=(1, 2, 3), default=2)
    opts = p.parse_args()
    blob = Path("apps/app/src/main/assets/docs/api-reference-data.js").read_bytes()
    data = json.loads(blob.decode().split("=", 1)[1].strip().removesuffix(";"))
    digest = 'sha256:' + hashlib.sha256(blob).hexdigest()
    checks = [(engine, row["id"], name, fields) for row in data["records"]
              for engine in row["engines"] for name, fields in row.get("contracts", {}).items()]
    if opts.limit:
        checks = checks[:opts.limit]
    if opts.output.exists():
        p.error("Choose a new output filename")
    adb = ['adb', '-s', opts.serial, 'forward']
    port = subprocess.check_output([*adb, 'tcp:0', 'tcp:8765'], encoding='utf8').strip()
    assert port.isdigit()
    started = time.monotonic()
    try:
        def call(name, args):
            req = dict(jsonrpc='2.0', id=threading.get_ident(), method='tools/call',
                       params=dict(name=name, arguments=args))
            request = urllib.request.Request('http://127.0.0.1:' + port + '/mcp',
                json.dumps(req).encode(), {'Content-Type':'application/json', 'Accept':'application/json, text/event-stream'})
            with urllib.request.urlopen(request, timeout=12) as response:
                result = json.load(response)['result']['structuredContent']
            return result.get("data", result)

        index = call("search_api_docs", {"limit": 1})
        if index['indexSha256'] != digest:
            raise RuntimeError('索引不一致 ' + str([index["indexSha256"], digest]))
        def check(item):
            engine, rid, name, (params, returns, code, status) = item
            error = ''
            for attempt in range(3):
                try:
                    doc = call('read_api_doc', dict(id=rid, section=name, indexSha256=digest,
                                                   maxChars=32000, includeExamples=False))
                    text = doc.get('content', '')
                    tests = {'id':doc.get('id') == rid, 'member': doc.get('selectedSection') == name,
                             'status':doc.get('testStatus') == status, 'complete':doc.get('hasMore') is False,
                             'params':bool(params) and params in text, 'returns':bool(returns) and returns in text,
                             'code':bool(code) and code in text, 'index':doc.get('indexSha256') == digest}
                    expected_evidence = {'checked': 'K40_sample', 'negative': 'K40_negative',
                                         'isolated': 'isolated_test', 'namespace': 'K40_namespace'}
                    if status in expected_evidence:
                        tests['evidence'] = doc.get('supportEvidence') == expected_evidence[status]
                    error = ','.join(k for k,v in tests.items() if not v)
                    break
                except (OSError, ValueError, KeyError, TimeoutError) as exc:
                    error = str(exc)[:100]
                    time.sleep(.2 * (attempt+1))
            return [engine, rid, name, error]
        rows = []
        with concurrent.futures.ThreadPoolExecutor(opts.workers) as pool:
            for row in pool.map(check, checks):
                rows.append(row)
                if len(rows) % 500 == 0:
                    print(len(rows), round(time.monotonic()-started,2), flush=True)
        failed = [r for r in rows if r[3]]
        with opts.output.open('x', encoding='utf8') as f:
            json.dump(dict(digest=digest, count=len(rows), failed=failed, rows=rows),f, ensure_ascii=False)
        print(len(rows), 'errors',len(failed), failed[:4])
        if failed:
            raise SystemExit(1)
    finally:
        subprocess.run([*adb, '--remove', 'tcp:'+port], check=True)


if __name__=='__main__':
    main()
