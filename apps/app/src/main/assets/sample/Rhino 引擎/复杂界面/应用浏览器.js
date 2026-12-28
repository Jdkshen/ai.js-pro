"ui";
"rhino";
let pm = context.getPackageManager();
let iconCache = {};

let IconView = (function () {
    // 继承ui.Widget
    $util.extend(IconView, $ui.Widget);

    function IconView() {
        // 调用父类构造函数
        $ui.Widget.call(this);
        // 自定义属性packageName
        this.defineAttr("packageName", (view, name, defaultGetter) => {
            return this._packageName;
        }, (view, name, value, defaultSetter) => {
            this._packageName = value;
            view.setImageDrawable(iconCache[value]);
        });
    }
    IconView.prototype.render = function () {
        return (
            <img w="*" h="*" scaleType="fitXY"/>
        );
    }
    ui.registerWidget("icon", IconView);
    return IconView;
})();

ui.layout(
    <vertical bg="#ffffff">
        <list id="apps" layout_weight="1">
            <linear bg="?selectableItemBackground" w="*" gravity="center_vertical">
                <icon packageName="{{this.packageName}}" w="80" h="80" />
                <vertical h="auto">
                    <text id="name" textSize="16sp" textColor="#000000" text="{{this.appName}}" maxLines="1" ellipsize="end" />
                    <text id="path" textSize="13sp" textColor="#929292" text="{{this.packageName}}" marginTop="4" maxLines="1" ellipsize="end" />
                </vertical>
            </linear>
        </list>
        <progressbar id="progressbar" indeterminate="true" style="@style/Base.Widget.AppCompat.ProgressBar.Horizontal" />
    </vertical>
);

$ui.apps.on("item_click", function (item, pos) {
    toast($util.inspect(item));
});

// 启动线程来扫描app
$threads.start(function () {
    // 不在工作线程逐条修改 RecyclerView 正在读取的数组。图标就绪后一次提交快照。
    const apps = [];
    const icons = {};
    listApps(apps, icons);
    $ui.run(() => {
        if (activity.isFinishing() || activity.isDestroyed()) return;
        iconCache = icons;
        ui.apps.setDataSource(apps, false);
        ui.progressbar.attr("visibility", "gone");
    });
});

function listApps(apps, icons) {
    const list = $app.getInstalledPackages(0);
    list.forEach(pkgInfo => {
        if (!pkgInfo || !pkgInfo.applicationInfo) return;
        const info = pkgInfo.applicationInfo;
        let name;
        try {
            name = String(info.label || pkgInfo.packageName);
            icons[pkgInfo.packageName] = info.loadIcon(pm);
        } catch (error) {
            // 扫描时应用可能已移除，继续显示其余应用。
            return;
        }
        apps.push({
            appName: name,
            packageName: pkgInfo.packageName,
            versionName: pkgInfo.versionName,
            versionCode: pkgInfo.versionCode,
        });
    });
}