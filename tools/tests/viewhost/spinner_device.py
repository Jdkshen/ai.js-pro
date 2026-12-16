"""Test an already hosted, unmodified 下拉菜单.js on a dedicated device.

Pass the MCP URL and the sessionId and targetId from viewhost_control.launch.
Only the named window is interacted with. The test never starts/stops scripts.
"""
import argparse
import json
import os
import time
import urllib.request


def check_spinner(control):
    def expect(dialog, *labels):
        end = time.monotonic() + 5
        while True:
            result = control('query')
            visible = {node.get('text') for node in result['nodes'] if node.get('vis')}
            if (result.get('dialog') is dialog and set(labels) <= visible
                    and ('下拉菜单' in visible) != dialog):
                return
            if time.monotonic() >= end:
                raise AssertionError(f'Expected dialog={dialog}, labels={labels}')
            time.sleep(.15)

    def tap(text=None):
        step = {'text': text} if text is not None else {'x': 3, 'y': 3}
        if control('tap', **step).get('queued') is not True:
            raise AssertionError('Tap was not queued')

    expect(False, '选项1', '选项4', '选择选项3')
    tap('选项4')
    expect(True, '选项4', '选项5', '选项6')
    tap('选项5')
    expect(False, '选项1', '选项5')
    tap('选项5')
    expect(True, '选项4', '选项5', '选项6')
    tap()  # Cancel outside the list. The selected entry must not change.
    expect(False, '选项1', '选项5')
    tap('选择选项3')
    expect(False, '选项3', '选项5')


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--url', required=True)
    parser.add_argument('--session', required=True)
    parser.add_argument('--target', required=True)
    args = parser.parse_args()
    headers = {'Content-Type': 'application/json', 'Accept': 'application/json, text/event-stream'}
    if os.environ.get('AIJS_MCP_TOKEN'):
        headers['Authorization'] = 'Bearer ' + os.environ['AIJS_MCP_TOKEN']

    def invoke(action, **fields):
        arguments = dict(action=action, targetId=args.target, sessionId=args.session, **fields)
        payload = dict(jsonrpc='2.0', id=time.time_ns() // 1000000, method='tools/call',
                       params=dict(name='viewhost_control', arguments=arguments))
        req = urllib.request.Request(args.url, json.dumps(payload).encode(), headers)
        with urllib.request.urlopen(req, timeout=15) as response:
            body = response.read().decode()
        if not body.lstrip().startswith('{'):
            body = next(line[5:] for line in body.splitlines() if line.startswith('data:'))
        reply = json.loads(body)['result']
        result = reply.get('structuredContent') or json.loads(reply['content'][0]['text'])
        if reply.get('isError') or not result.get('ok', True):
            raise RuntimeError(str(result.get('error', 'ViewHost request failed'))[:240])
        data = result.get('data', result)
        target = data.get('targetId') or data.get('result', {}).get('targetId')
        if data.get('sessionId') != args.session or target != args.target:
            raise RuntimeError('ViewHost target changed')
        return data

    check_spinner(invoke)
    print('PASS hosted spinner selection, cancel and dropdown coexistence')


if __name__ == '__main__':
    main()

