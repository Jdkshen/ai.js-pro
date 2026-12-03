"quickjs";
// Threads / Events 模块测试
// 用途：worker 启动与收尾、本地事件和跨引擎事件总线
// 前置：无
// 覆盖：threads / events

var pass = 0, fail = 0;
function assert(name, cond) {
    if (cond) { pass++; console.log('✅ ' + name); }
    else { fail++; console.error('❌ ' + name); }
}

// === events 测试 ===
assert('events.on 函数存在', typeof events.on === 'function');
assert('events.once 函数存在', typeof events.once === 'function');
assert('events.emit 函数存在', typeof events.emit === 'function');
assert('events.removeListener 函数存在', typeof events.removeListener === 'function');
assert('events.removeAllListeners 函数存在', typeof events.removeAllListeners === 'function');
assert('events.listenerCount 函数存在', typeof events.listenerCount === 'function');

// 基础事件
var received = [];
events.on('test', function (data) { received.push(data); });
events.emit('test', 'hello');
events.emit('test', 'world');
assert('on/emit 收到两次', received.length === 2 && received[0] === 'hello' && received[1] === 'world');

// once
var onceVal = null;
events.once('once-test', function (v) { onceVal = v; });
events.emit('once-test', 42);
assert('once 第一次触发', onceVal === 42);
events.emit('once-test', 99);
assert('once 第二次不触发', onceVal === 42);

// removeListener
var count = 0;
var listener = function () { count++; };
events.on('rm-test', listener);
events.emit('rm-test');
events.removeListener('rm-test', listener);
events.emit('rm-test');
assert('removeListener 有效', count === 1);

// listenerCount
assert('listenerCount 正确', events.listenerCount('test') === 1);

// removeAllListeners
events.removeAllListeners('test');
assert('removeAllListeners 清空', events.listenerCount('test') === 0);

events.removeAllListeners();
assert('removeAllListeners 全部清空', events.listenerCount('rm-test') === 0);

// === threads 测试 ===
assert('threads.start 函数存在', typeof threads.start === 'function');
assert('threads.exec 函数存在', typeof threads.exec === 'function');
assert('threads.currentThread 函数存在', typeof threads.currentThread === 'function');
assert('threads.shutDownAll 函数存在', typeof threads.shutDownAll === 'function');

// currentThread
var ct = threads.currentThread();
assert('currentThread 返回对象', typeof ct === 'object');
assert('currentThread.isAlive', ct.isAlive() === true);
assert('currentThread.getEngine', typeof ct.getEngine === 'function');

// threads.exec 带参数
console.log('启动 worker 线程...');
var t1 = threads.exec('test-worker', 'console.log("worker args:", JSON.stringify(__args));', { name: 'test', count: 42 });
assert('exec 返回 thread 对象', typeof t1 === 'object');
assert('exec thread.isAlive 返回布尔值', typeof t1.isAlive() === 'boolean');
assert('exec thread.join 返回 true', t1.join(2000) === true);
assert('exec thread 完成后 isAlive 为 false', t1.isAlive() === false);

// threads.start 函数模式
var t2 = threads.start(function () { console.log('function thread'); });
assert('start(function) 返回 thread 对象', typeof t2 === 'object');
assert('start thread.join 返回 true', t2.join(2000) === true);
assert('start thread 完成', t2.isAlive() === false);

// === 共享事件总线测试(跨 worker) ===
function waitUntil(predicate) {
    var deadline = Date.now() + 1200;
    while (!predicate() && Date.now() < deadline) sleep(40);
}

var topic = 'aijs.quickjs.sample.worker.' + Date.now();
var selfTopic = topic + '.self';
var busReceived = [];
events.bus.on(topic, function (payload) { busReceived.push(payload); });
try {
    // 先订阅，再启动 worker，避免 worker 先发送导致收不到消息。
    var busWorker = threads.exec('bus-worker',
        'events.bus.emit(__args.topic, {from: "worker", n: 1});\n' +
        'events.bus.emit(__args.topic, {from: "worker", n: 2});', { topic: topic });
    assert('共享总线 worker 在限时内结束', busWorker.join(2000) === true);
    waitUntil(function () { return busReceived.length >= 2; });
    assert('共享总线收到 worker 事件(2条)', busReceived.length === 2);
    assert('共享总线 payload 正确',
        busReceived.length === 2 && busReceived[0].from === 'worker' &&
        busReceived[0].n === 1 && busReceived[1].n === 2);

    var selfBus = [];
    events.bus.on(selfTopic, function (v) { selfBus.push(v); });
    events.bus.emit(selfTopic, 7);
    waitUntil(function () { return selfBus.length > 0; });
    assert('共享总线本地 emit 也收到', selfBus.length === 1 && selfBus[0] === 7);
} finally {
    events.bus.removeAllListeners(topic);
    events.bus.removeAllListeners(selfTopic);
}
assert('bus.removeAllListeners 清空',
    events.bus.listenerCount(topic) === 0 && events.bus.listenerCount(selfTopic) === 0);

// === thread.promise 测试 ===
var t4 = threads.exec('promise-worker', '({value: 42, name: __args && __args.name})', { name: 'p1' });
assert('promise worker 在限时内结束', t4.join(2000) === true);
var pResult = null, pError = null;
t4.promise(1000).then(function (v) { pResult = v; }, function (e) { pError = e; });
waitUntil(function () { return pResult !== null || pError !== null; });
assert('thread.promise 成功解析返回值', pResult !== null && pResult.value === 42);
assert('thread.promise 传入 __args', pResult !== null && pResult.name === 'p1');
if (pError) console.error('worker 结果异常：' + pError);

// shutDownAll
threads.shutDownAll();
assert('shutDownAll 无异常', true);

console.log('\n=== THREADS+EVENTS 测试完成: ' + pass + ' 通过, ' + fail + ' 失败 ===');
if (fail > 0) throw new Error('Threads / Events 有 ' + fail + ' 项测试失败');
console.log('QUICKJS_THREADS_EVENTS_OK');
// 当前运行时的共享总线使用常驻轮询。有限演示到这里主动结束。
exit();
