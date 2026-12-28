"quickjs";
// Dialogs 交互示例
// 用途：对话框返回值的常见处理写法
// 前置：需要手动点按对话框
// 覆盖：dialogs

console.log('=== QuickJS dialogs 交互示例 ===');

dialogs.alert('AI.js Pro', '这是 QuickJS 同步对话框示例。');

function runDialogs() {
    if (!dialogs.confirm('确认', '继续测试输入框和选择框吗？')) return;
    var name = dialogs.prompt('输入名称', 'QuickJS');
    if (name == null || !String(name).trim()) return;
    var single = dialogs.singleChoice('选择一个引擎', ['Rhino', 'QuickJS', 'Node.js'], 1);
    if (single == null || single < 0) return;
    var multiple = dialogs.multiChoice('选择模块', ['app', 'device', 'shell', 'engines'], [0, 2]);
    if (!multiple || !multiple.length) return;

    console.log('输入:', name);
    console.log('单选索引:', single);
    console.log('多选索引:', JSON.stringify(multiple));
    dialogs.alert('测试结果',
            '名称: ' + name + '\n单选: ' + single + '\n多选: ' + JSON.stringify(multiple));
    return true;
}

if (!runDialogs()) console.log('已取消或未选择，停止测试');
