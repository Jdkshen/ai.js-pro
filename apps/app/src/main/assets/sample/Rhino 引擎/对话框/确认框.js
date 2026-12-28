"rhino";
// 确认框返回布尔值。取消或按返回键时也会继续执行。
var confirmed = confirm("要显示示例提示吗？");
toast(confirmed ? "已确认" : "已取消");
