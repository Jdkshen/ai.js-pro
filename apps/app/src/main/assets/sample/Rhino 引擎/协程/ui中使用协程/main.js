"ui";
"rhino";
ui.layout(
    <frame bg="#4fc3f7">
        <text textColor="white" textSize="18sp" layout_gravity="center">
            UI中使用协程
        </text>
    </frame>
);

continuation.delay(5000);
if (!requestScreenCapture()) {
    dialogs.alert("已取消截图授权，仍可使用返回键退出").await();
} else {
    // 本例只演示协程等待系统确认，无需让录屏一直运行。
    images.stopScreenCapture();
}

// 退出应用对话框
ui.emitter.on("back_pressed", function(e) {
    e.consumed = true;
    let exit = dialogs.confirm("确定要退出程序").await();
    if (exit) {
        ui.finish();
    }
});