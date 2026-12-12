"ui";
"rhino";
$ui.layout(
    <vertical>
        <horizontal>
            <button id="add" text="插入1条数据" />
            <button id="remove" text="删除前100条数据" />
        </horizontal>
        <horizontal>
            <button id="update" text="更新数据" />
            <button id="scrollToStart" text="滑动到开头" />
            <button id="scrollToEnd" text="滑动到末尾" />
        </horizontal>
        <list id="list" w="*" h="0dp" layout_weight="1">
            <card margin="8" cardBackgroundColor="#F0F3E8" cardCornerRadius="8"
                w="*" contentPadding="12">
                <horizontal gravity="center_vertical">
                    <text w="0dp" layout_weight="1" textSize="16sp"
                        textColor="#000000" text="{{label}}" />
                    <button id="deleteItem" text="删除" style="Widget.AppCompat.Button.Borderless" />
                </horizontal>
            </card>
        </list>
    </vertical>
);

const list = $ui.list;
const adapter = list.getAdapter();
list.setHasFixedSize(true);
let items = null;

function makeLabel(name, id) {
    return "名称: " + name + "\nID: " + id;
}

function makeItem(name, id) {
    return { name: name, id: id, label: makeLabel(name, id) };
}

list.on("item_click", function (item) {
    toast("被点击的项目名字为: " + item.name + "，ID为: " + item.id);
});

list.on("item_bind", function (itemView, itemHolder) {
    itemView.deleteItem.on("click", function () {
        const position = itemHolder.position;
        if (position < 0 || position >= items.length) return;
        const item = items.splice(position, 1)[0];
        adapter.notifyItemRemoved(position);
        toast("被删除的人名字为: " + item.name + "，ID为: " + item.id);
    });
});

$ui.add.on("click", function () {
    if (!items) return;
    const position = Math.min(5, items.length);
    items.splice(position, 0, makeItem("新数据", -1));
    adapter.notifyItemInserted(position);
});

$ui.remove.on("click", function () {
    if (!items || items.length === 0) return;
    const count = Math.min(100, items.length);
    items.splice(0, count);
    adapter.notifyItemRangeRemoved(0, count);
});

$ui.update.on("click", function () {
    if (!items || items.length === 0) return;
    const first = items[0];
    first.id++;
    first.name = "新名称: " + first.id;
    first.label = makeLabel(first.name, first.id);
    adapter.notifyItemChanged(0);
});

$ui.scrollToStart.on("click", function () {
    if (items && items.length > 0) list.scrollToPosition(0);
});

$ui.scrollToEnd.on("click", function () {
    // 万条列表直接定位末尾，避免逐行平滑滚动时持续绑定中间的行。
    if (items && items.length > 0) list.scrollToPosition(items.length - 1);
});

$threads.start(function () {
    // 在后台一次生成数据和两行文案，每次复用列表行只绑定一个文本属性。
    const data = new Array(10000);
    for (let i = 0; i < data.length; i++) {
        data[i] = makeItem("第" + i + "个", i);
    }
    $ui.post(function () {
        items = data;
        // 关闭数组监听，增删改操作使用对应的局部通知。
        list.setDataSource(items, false);
    });
});
