"ui";
"rhino";
ui.layout(
    <frame>
        <vertical>
            <appbar>
                <toolbar id="toolbar" title="Todo" />
            </appbar>
            <button id="selectAll" text="全选"/>
            <list id="todoList">
                <card w="*" h="70" margin="10 5" cardCornerRadius="2dp"
                    cardElevation="1dp" foreground="?selectableItemBackground">
                    <horizontal gravity="center_vertical">
                        <View bg="{{this.color}}" h="*" w="10" />
                        <vertical padding="10 8" h="auto" w="0" layout_weight="1">
                            <text id="title" text="{{this.title}}" textColor="#222222" textSize="16sp" maxLines="1" />
                            <text text="{{this.summary}}" textColor="#999999" textSize="14sp" maxLines="1" />
                        </vertical>
                        <checkbox id="done" marginLeft="4" marginRight="6" checked="{{this.done}}" />
                    </horizontal>

                </card>
            </list>
        </vertical>
        <fab id="add" w="auto" h="auto" src="@drawable/ic_add_black_48dp"
            margin="16" layout_gravity="bottom|right" tint="#ffffff" />
    </frame>
);

var materialColors = ["#e91e63", "#ab47bc", "#5c6bc0", "#7e57c2", "#2196f3", "#00bcd4",
    "#26a69a", "#4caf50", "#8bc34a", "#ffeb3b", "#ffa726", "#78909c", "#8d6e63"
];

var storage = storages.create("todoList");
//从storage获取todo列表
var todoList = storage.get("items", [{
        title: "写操作系统作业",
        summary: "明天第1～2节",
        color: "#f44336",
        done: false
    },
    {
        title: "给ui模式增加若干Bug",
        summary: "无限期",
        color: "#ff5722",
        done: false
    },
    {
        title: "发布 AI.js Pro 正式版",
        summary: "2019年1月",
        color: "#4caf50",
        done: false
    },
    {
        title: "完成毕业设计和论文",
        summary: "2019年4月",
        color: "#2196f3",
        done: false
    }
]);

// 历史示例可能已经保存了双井号色值。只修正内存里的显示值，直到用户实际编辑再写回。
todoList.forEach(item => {
    if (item.color === "##2196f3") item.color = "#2196f3";
});
let dirty = false;
ui.todoList.setDataSource(todoList);

ui.selectAll.on("click", function() {
    todoList.forEach(item => {
        if (!item.done) {
            item.done = true;
            dirty = true;
        }
    });
    // 通知数据全部更新
    ui.todoList.adapter.notifyDataSetChanged();
});

ui.todoList.on("item_bind", function(itemView, itemHolder) {
    //绑定勾选框事件
    itemView.done.on("check", function(checked) {
        let item = itemHolder.item;
        if (!item) return;
        // 列表复用时回填勾选状态也会触发 check，不能当成一次用户编辑。
        if (!!item.done !== !!checked) {
            item.done = !!checked;
            dirty = true;
        }
        let paint = itemView.title.paint;
        //设置或取消中划线效果
        if (checked) {
            paint.flags |= Paint.STRIKE_THRU_TEXT_FLAG;
        } else {
            paint.flags &= ~Paint.STRIKE_THRU_TEXT_FLAG;
        }
        itemView.title.invalidate();
    });
});

ui.todoList.on("item_click", function(item, i, itemView, listView) {
    itemView.done.checked = !itemView.done.checked;
});

ui.todoList.on("item_long_click", function(e, item, i, itemView, listView) {
    confirm("确定要删除" + item.title + "吗？")
        .then(ok => {
            if (ok) {
                const current = todoList.indexOf(item);
                if (current < 0) return;
                todoList.splice(current, 1);
                dirty = true;
            }
        });
    e.consumed = true;
});

//当离开本界面时保存todoList
ui.emitter.on("pause", () => {
    if (!dirty) return;
    storage.put("items", todoList);
    dirty = false;
});

ui.add.on("click", () => {
    dialogs.rawInput("请输入标题")
        .then(title => {
            if (title == null || !String(title).trim()) {
                return;
            }
            dialogs.rawInput("请输入期限", "明天")
                .then(summary => {
                    if (summary == null) return;
                    todoList.push({
                        title: String(title).trim(),
                        summary: summary,
                        done: false,
                        color: materialColors[random(0, materialColors.length - 1)]
                    });
                    dirty = true;
                });
        })
});