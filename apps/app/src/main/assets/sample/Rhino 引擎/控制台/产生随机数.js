"rhino";
// 运行后可在脚本日志查看结果。
var values = [];
for (var i = 0; i < 5; i++) values.push(random(1, 100));
log("1 到 100 的 5 个随机数 " + values.join("、"));

// 每次抽走一个元素，因此结果不会重复。
var candidates = [];
for (var j = 1; j <= 20; j++) candidates.push(j);
var unique = [];
for (var k = 0; k < 10; k++) {
    var index = random(0, candidates.length - 1);
    unique.push(candidates.splice(index, 1)[0]);
}
log("1 到 20 的 10 个不重复随机数 " + unique.join("、"));
