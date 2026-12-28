"auto";
"rhino";
setScreenMetrics(1080, 1920);

//如果你使用的是MIUI，此脚本运行后会出现桌面编辑
// 虚拟屏可能没有自己的桌面，直接在屏内当前应用演示。
if (!$plugins.getDisplayInfo()) {
    home();
    sleep(1500);
}
gestures([500, [800, 300],
        [500, 1000]
    ],
    [500, [300, 1500],
        [500, 1000]
    ]);