"rhino";
function readNumber(title) {
    var input = dialogs.rawInput(title);
    if (input == null) exit();
    if (!String(input).trim() || !isFinite(Number(input))) {
        alert("请输入有效数字");
        exit();
    }
    return Number(input);
}

var num1 = readNumber("请输入第一个数字");
var op = dialogs.singleChoice("请选择运算", ["加", "减", "乘", "除", "幂"]);
if (op == null || op < 0) exit();
var num2 = readNumber("请输入第二个数字");
var result;
switch (op) {
    case 0:
        result = num1 + num2;
        break;
    case 1:
        result = num1 - num2;
        break;
    case 2:
        result = num1 * num2;
        break;
    case 3:
        if (num2 === 0) {
            alert("除数不能为零");
            exit();
        }
        result = num1 / num2;
        break;
    case 4:
        result = Math.pow(num1, num2);
        break;
}
alert("运算结果", String(result));
