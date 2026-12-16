"nodejs";
"use strict";

// Run with Node 24 on desktop or as a Node.js script in AI.js Pro.
// Both endpoints bind to OS-assigned ports on loopback only.
const assert = require('node:assert/strict');
const http = require('node:http');
const {once, getEventListeners} = require('node:events');
if (!globalThis.__ajsPreludeInstalled) {
  globalThis.__autojsHost = () => JSON.stringify({ok: true, value: null});
  require('../../main/assets/node24/prelude.js');
}
const axios = require('axios');

async function run() {
  let hits = 0, onSlow;
  const target = http.createServer((req, res) => {
    res.setHeader('Content-Type', 'application/json');
    res.end(JSON.stringify({auth: req.headers.authorization || null, cookie: req.headers.cookie || null}));
  });
  const origin = http.createServer((req, res) => {
    hits++;
    if (req.url === '/loop') {
      res.writeHead(302, {location: '/loop'});
      res.end();
    } else if (req.url === '/away' || req.url === '/redirect') {
      res.writeHead(302, {location: req.url === '/away'
          ? 'http://127.0.0.1:' + target.address().port + '/' : '/slow'});
      res.end();
    } else if (req.url === '/slow') {
      if (onSlow) onSlow(req);
    } else if (req.url === '/stream') {
      res.write('partial');
    } else if (req.url === '/bytes') {
      res.end(Buffer.from([0, 111, 255]));
    } else {
      const chunks = [];
      req.on('data', part => chunks.push(part));
      req.on('end', () => {
        res.setHeader('Content-Type', 'application/json');
        if (req.url === '/missing') res.statusCode = 404;
        if (req.url === '/offline') res.statusCode = 503;
        res.end(JSON.stringify({method:req.method, url:req.url, tag:req.headers['x-tag'],
          body: Buffer.concat(chunks).toString()}));
      });
    }
  });
  try {
    for (const server of [target, origin]) {
      server.listen(0, '127.0.0.1');
      await once(server, 'listening');
    }
    const baseURL = 'http://127.0.0.1:' + origin.address().port;
    const defaults = {baseURL, timeout:5000};
    const client = axios.create(defaults);
    assert.equal(axios.default, axios);
    assert.equal($autojs.axios, axios);
    assert.notEqual(client.interceptors, axios.interceptors);
    const direct = new axios.Axios(defaults);
    const first = await direct.get('/echo');
    assert.equal(first.data.method, 'GET');
    assert.equal(first.request.method, 'GET');
    assert.equal(JSON.parse(JSON.stringify(first)).status, 200);
    assert.equal(client.getUri({url:'/items', params:{q:'a b'}}), baseURL + '/items?q=a+b');
    const query = {url:'/items#top', params:{q:['a b', 'c', null], ignore:null}};
    assert.equal(client.getUri({...query, paramsSerializer:{indexes:null}}), baseURL + '/items?q=a+b&q=c');
    assert.equal(client.getUri({...query, paramsSerializer:{indexes:true, encode:encodeURIComponent}}),
      baseURL + '/items?q%5B0%5D=a%20b&q%5B1%5D=c');
    assert.equal(client.getUri({...query, paramsSerializer:{serialize:p => 'q=' + p.q[1]}}), baseURL + '/items?q=c');

    const events = [];
    const request = client.interceptors.request;
    const response = client.interceptors.response;
    request.use(c => {
      events.push('first');
      c.headers['X-Tag'] += '!';
      c.params = {n:5};
      return c;
    });
    const id = request.use(async c => {
      events.push('second');
      c.headers['X-Tag'] = 'ok';
      c.url = '/echo';
      return c;
    });
    response.use(r => { events.push('response 1'); return r.data; });
    response.use(async r => { events.push('response 2'); return r; });
    const sent = client.post('/missing', {msg:'你好'});
    request.eject(id);
    const echoed = await sent;
    assert.deepEqual(events, ['second','first','response 1','response 2']);
    assert.deepEqual(echoed, {method:'POST', url:'/echo?n=5', tag:'ok!', body:'{"msg":"你好"}'});
    assert.equal(client.defaults.headers['X-Tag'], undefined);
    events.length = 0;
    await client.get('/echo');
    assert.deepEqual(events, ['first','response 1','response 2']);
    request.clear(); response.clear();
    await assert.rejects(client('/missing'), e => axios.isAxiosError(e) && e instanceof axios.AxiosError &&
      e.code === 'ERR_BAD_REQUEST' && e.status === 404 && e.response.status === 404 &&
      e.response.data.url === '/missing' && e.request === e.response.request);
    response.use(null, e => e.response.status);
    assert.equal(await client.get('/missing'), 404);
    response.clear();
    assert.equal((await client.get('/missing', {validateStatus:null})).status, 404);
    const legacy = client.createLegacy();
    assert.equal(legacy.defaults.validateStatus, null);
    assert.equal((await legacy.get('/offline')).status, 503);
    assert.equal((await legacy.create().get('/missing', {validateStatus:undefined})).status, 404);
    assert.equal((await axios.create({...defaults, validateStatus:null}).get('/missing')).status, 404);
    assert.equal((await client.get('/missing', {validateStatus:status => status === 404})).status, 404);
    await assert.rejects(legacy.get('/offline', {validateStatus:status => status < 500}), e => e.status === 503);
    await assert.rejects(client.get('/offline', {validateStatus:undefined}),
      e => e.code === 'ERR_BAD_RESPONSE' && e.status === 503);
    assert.equal(typeof axios.defaults.validateStatus, 'function');
    assert.equal((await legacy.get('/loop', {maxRedirects:0})).status, 302);
    await assert.rejects(legacy.get('/loop', {maxRedirects:1}), e => e.code === 'ERR_FR_TOO_MANY_REDIRECTS');

    const transformed = client.create({
      transformRequest:[function (data, headers) {
        headers['X-Tag'] = this.method;
        return {wrapped:data};
      }, ...client.defaults.transformRequest],
      transformResponse:[...client.defaults.transformResponse, (data, headers, status) => ({data, status})],
    });
    await assert.rejects(transformed.post('/missing', '文本'), e => e.response.data.status === 404 &&
      e.response.data.data.tag === 'post' && e.response.data.data.body === '{"wrapped":"文本"}');
    const raw = await client.get('/echo', {transformResponse:s => typeof s});
    assert.equal(raw.data, 'string');
    assert.equal(client.defaults.headers['X-Tag'], undefined);
    assert.equal(axios.defaults.transformRequest.length, 1);
    assert.equal((await client.post('/echo', new URLSearchParams({a:'b c'}))).data.body, 'a=b+c');
    assert.deepEqual((await client.get('/away', {headers:{authorization:'private', cookie:'test'}})).data,
      {auth:null, cookie:null});
    assert.deepEqual((await client.get('/bytes', {responseType:'arraybuffer'})).data, Buffer.from([0,111,255]));
    const stream = (await client.get('/bytes', {responseType:'stream'})).data;
    const chunks = [];
    for await (const part of stream) chunks.push(part);
    assert.deepEqual(Buffer.concat(chunks), Buffer.from([0,111,255]));

    const before = hits;
    await assert.rejects(client.get('/echo', {validateStatus:false}), /validateStatus/);
    await assert.rejects(client.get('/echo', {transformResponse:[null]}), /transformResponse/);
    await assert.rejects(legacy.get('file:///tmp/invalid'), /HTTP/);
    assert.equal(axios.Cancel, axios.CanceledError);
    assert.ok(new axios.Cancel('stop') instanceof axios.AxiosError);
    assert.equal(axios.isCancel(new axios.Cancel('stop')), true);
    assert.equal(axios.isCancel(new Error('other')), false);
    const immediate = new axios.CancelToken(cancel => { cancel('early'); cancel('ignored'); });
    assert.equal((await immediate.promise).message, 'early');
    assert.throws(() => immediate.throwIfRequested(), e => e === immediate.reason);
    await assert.rejects(client.get('/echo', {cancelToken:immediate}), e => e === immediate.reason);
    await assert.rejects(client.get('/echo', {signal:{}}), /AbortSignal/);
    assert.equal(hits, before);

    // The server observes the socket closing, not just a rejected local Promise.
    for (const kind of ['token','signal']) {
      const source = axios.CancelToken.source();
      const ctrl = new AbortController();
      let markClosed;
      const closed = new Promise(done => { markClosed = done; });
      onSlow = req => {
        req.socket.once('close', markClosed);
        if (kind === 'token') source.cancel('midflight');
        else ctrl.abort();
      };
      await assert.rejects(client.get('/redirect', {cancelToken:source.token, signal:ctrl.signal}),
        e => axios.isCancel(e) && (kind === 'token' ? e === source.token.reason : !source.token.reason));
      const timeout = setTimeout(() => markClosed('timeout'), 2500);
      try { assert.notEqual(await closed, 'timeout'); } finally { clearTimeout(timeout); }
      assert.equal(getEventListeners(ctrl.signal, 'abort').length, 0);
      onSlow = null;
    }
    const source = axios.CancelToken.source();
    const open = await client.get('/stream', {responseType:'stream', cancelToken:source.token});
    const error = once(open.data, 'error');
    source.cancel('stop stream');
    assert.equal((await error)[0], source.token.reason);
    await assert.rejects(legacy.get('/slow', {timeout:200, timeoutErrorMessage:'deadline'}),
      e => !axios.isCancel(e) && axios.isAxiosError(e) && e.code === 'ECONNABORTED' && e.message === 'deadline');
    assert.equal((await client.get('/echo')).status, 200);
    return hits;
  } finally {
    for (const server of [origin,target]) {
      if (server.listening) server.close();
      server.closeAllConnections();
    }
  }
}
run().then(hits => {
  console.log('PASS Node24 Axios loopback hits=' + hits);
  console.log('PROBE=' + JSON.stringify({axiosHits:hits}));
})
  .catch(e => { console.error('FAIL Node24 Axios ' + e.stack); process.exitCode = 1; });
