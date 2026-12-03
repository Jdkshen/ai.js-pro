"use strict";
const assert = require("assert");
const { normalize, command } = require("../src/main/assets/scripts/time-control.js");
let checks = 0;
function valid(opts) { const r = normalize(opts); assert(r.ok, r.error); ++checks; return r; }
function invalid(opts) { assert.strictEqual(normalize(opts).ok, false, JSON.stringify(opts)); ++checks; }
assert.strictEqual(valid({}).clock, null);
const basic = valid({clock:{wtime:1000,btime:2000}});
assert.strictEqual(basic.timeoutMs,8000);assert.strictEqual(basic.overheadMs,100);
assert.strictEqual(command(basic),"go wtime 1000 btime 2000 winc 0 binc 0");
const max = valid({clock:{wtime:86400000,btime:1,winc:3600000,binc:0,movestogo:1000},moveOverheadMs:0});
assert.strictEqual(max.timeoutMs,600000);
valid({clock:{wtime:1,btime:1},moveOverheadMs:5000,timeout:1});
for (const value of [0,-1,86400001,1.5,NaN,Infinity,"1000",null]) invalid({clock:{wtime:value,btime:1000}});
for (const field of ["winc","binc","movestogo"]) invalid({clock:{wtime:1000,btime:1000,[field]:-1}});
for (const clock of [null,[],"1000",{}, {wtime:1000}]) invalid({clock});
for (const extra of [{movetime:10},{movetimeMs:10},{depth:1},{nodes:100},
    {moveOverheadMs:5001},{moveOverheadMs:"100"},{timeoutMs:-1},{timeoutMs:600001},
    {timeout:100,timeoutMs:101}]) invalid(Object.assign({clock:{wtime:1000,btime:1000}},extra));
invalid({moveOverheadMs:100});
console.log("PASS "+checks+" clock input checks");
