// From the repository root:
// java -cp modules/rhino-language/libs/rhino-1.7.15.1.jar org.mozilla.javascript.tools.shell.Main -version 200 tools/tests/rhino-dialogs-compat.test.js
// Exercise the real Rhino module with a builder double. No Android window is created.
var module = {};
load("modules/engine/src/main/assets/modules/__dialogs__.js");
var threads = {currentThread: function () { return java.lang.Thread.currentThread(); }};
var ui = {run: function (fn) { return fn(); }};
var checks = 0;
function check(ok, name) {
    if (!ok) throw new Error(name);
    checks++;
}
function Builder() {}
Builder.prototype = {
    items: function (labels) { this.labels = labels; },
    positiveText: function (label) { this.ok = label; },
    autoDismiss: function (value) { this.dismiss = value; },
    itemsCallback: function (fn) { this.select = fn; },
    itemsCallbackSingleChoice: function (index, fn) { this.initial = index; this.single = fn; },
    itemsCallbackMultiChoice: function (indices, fn) { this.initial = indices; this.multi = fn; },
    alwaysCallSingleChoiceCallback: function () { this.immediateSingle = true; },
    alwaysCallMultiChoiceCallback: function () { this.immediateMulti = true; },
    input: function (hint, prefill, fn) { this.inputListener = fn; fn(null, prefill); return this; },
    alwaysCallInputCallback: function () {},
    getDialog: function () { return this.dialog; },
    buildDialog: function () {
        this.dialog = this;
        this.events = [];
        return this;
    },
    emit: function () { this.events.push(Array.prototype.slice.call(arguments)); }
};
var dialogs = module.exports({dialogs: {newBuilder: function () { return new Builder(); }}}, {});
var labels = ["甲", "乙", "丙"];
var select = dialogs.build({items: labels});
select.select(null, null, 0, labels[0]);
check(select.events[0][0] === "item_select" && select.events[0][3] === select, "ordinary select");

var radio = dialogs.build({items: labels, singleChoice: true, autoDismiss: true});
check(radio.initial === -1 && !radio.immediateSingle && !radio.select, "native single tap");
check(radio.single(null, null, 1, labels[1]) === true, "accept radio choice");
var event = radio.events[0];
check(event[0] === "single_choice" && event[1] === 1 && event[2] === "乙" && event[3] === radio,
      "radio event argument order");
check(dialogs.build({items: labels, singleChoice: true, autoDismiss: false}).immediateSingle,
      "radio without dismissal or OK still delivers changes");
var deferred = dialogs.build({items: labels, singleChoice: true, autoDismiss: false, positive: "确认"});
check(!deferred.immediateSingle, "defer until positive");
deferred.single(null, null, -1, null);
check(deferred.events[0][1] === -1 && deferred.events[0][2] === "", "no choice confirmed");

var multi = dialogs.build({items: labels, multiChoice: true, positive: "确认", autoDismiss: true});
check(!multi.immediateMulti && !multi.select && multi.events.length === 0, "multi submits only on OK");
var indices = java.lang.reflect.Array.newInstance(java.lang.Integer, 2);
indices[0] = 0;
indices[1] = 2;
var texts = java.lang.reflect.Array.newInstance(java.lang.CharSequence, 2);
texts[0] = "甲";
texts[1] = "丙";
check(multi.multi(null, indices, texts) === true, "accept multiple choices");
event = multi.events[0];
check(event[0] === "multi_choice" && event[1].map(function (i) { return labels[i]; }).join() === "甲,丙" &&
      event[2].join() === "甲,丙" && event[3] === multi, "Java arrays become JS arrays in order");
check(dialogs.build({items: labels, multiChoice: true}).immediateMulti, "multi without OK");

["single", "singleChoice", "multi", "multiChoice", "select"].forEach(function (mode) {
    var original = dialogs.build({items: labels, itemsSelectMode: mode, itemsSelectedIndex: 0,
        singleChoice: true, multiChoice: true, autoDismiss: false});
    var callback = mode === "select" ? original.select : mode.indexOf("multi") === 0 ? original.multi : original.single;
    check(callback && !original.immediateSingle && !original.immediateMulti, "explicit mode wins: " + mode);
});
var rejected = false;
try { dialogs.build({items: labels, singleChoice: true, multiChoice: true}); }
catch (err) { rejected = /singleChoice and multiChoice/.test(String(err)); }
check(rejected, "conflicting aliases");
var input = dialogs.build({inputHint: "姓名", inputPrefill: "初值"});
input.inputListener(null, "新值");
check(input.events.length === 1 && input.events[0][0] === "input_change" &&
      input.events[0][1] === input && input.events[0][2] === "新值", "only live input changes are emitted");
print("Rhino dialog compatibility: " + checks + " checks passed");
