"ui";
ui.layout(
  <vertical w="*" h="*" padding="12" bg="#ffffff">
    <text id="title" w="*" h="auto" text="ViewHost DP 测试页" textColor="#222222" textSize="20sp" />
    <text id="status" w="*" h="auto" text="状态: 未点击" textColor="#444444" textSize="14sp" />
    <horizontal w="*" h="auto">
      <button id="btn" w="0dp" h="auto" layout_weight="1" text="点我开始" />
      <button id="btn3" w="0dp" h="auto" layout_weight="1" text="切换标题" />
    </horizontal>
    <input id="input" w="*" h="auto" hint="输入内容" />
    <horizontal w="*" h="auto">
      <button id="btn2" w="0dp" h="auto" layout_weight="1" text="打开弹窗" />
      <button id="btn4" w="0dp" h="auto" layout_weight="1" text="滚到底部" />
    </horizontal>
    <scroll id="scroll" w="*" h="0dp" layout_weight="1" bg="#f2f2f2">
      <vertical w="*" h="auto" padding="8">
        <text id="row0" w="*" h="auto" text="列表项 0" textColor="#333333" textSize="16sp" padding="10" />
        <text id="row1" w="*" h="auto" text="列表项 1" textColor="#333333" textSize="16sp" padding="10" />
        <text id="row2" w="*" h="auto" text="列表项 2" textColor="#333333" textSize="16sp" padding="10" />
        <text id="row3" w="*" h="auto" text="列表项 3" textColor="#333333" textSize="16sp" padding="10" />
        <text id="row4" w="*" h="auto" text="列表项 4" textColor="#333333" textSize="16sp" padding="10" />
        <text id="row5" w="*" h="auto" text="列表项 5" textColor="#333333" textSize="16sp" padding="10" />
        <text id="row6" w="*" h="auto" text="列表项 6" textColor="#333333" textSize="16sp" padding="10" />
        <text id="row7" w="*" h="auto" text="列表项 7" textColor="#333333" textSize="16sp" padding="10" />
        <text id="row8" w="*" h="auto" text="列表项 8" textColor="#333333" textSize="16sp" padding="10" />
        <text id="row9" w="*" h="auto" text="列表项 9" textColor="#333333" textSize="16sp" padding="10" />
        <text id="row10" w="*" h="auto" text="列表项 10" textColor="#333333" textSize="16sp" padding="10" />
        <text id="row11" w="*" h="auto" text="列表项 11" textColor="#333333" textSize="16sp" padding="10" />
        <text id="row12" w="*" h="auto" text="列表项 12" textColor="#333333" textSize="16sp" padding="10" />
        <text id="row13" w="*" h="auto" text="列表项 13" textColor="#333333" textSize="16sp" padding="10" />
      </vertical>
    </scroll>
  </vertical>
);
ui.btn.on("click", function () { ui.status.setText("状态: 已点击"); });
ui.btn3.on("click", function () { ui.title.setText("ViewHost DP 已切换"); });
ui.btn4.on("click", function () { ui.scroll.scrollTo(0, 9999); });
ui.btn2.on("click", function () {
  dialogs.build({ title: "测试弹窗", content: "弹窗内容", positive: "确定", negative: "取消" })
    .on("positive", function () { ui.status.setText("状态: 弹窗确定"); })
    .on("negative", function () { ui.status.setText("状态: 弹窗取消"); })
    .show();
});
