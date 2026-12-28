"rhino";
var i = dialogs.multiChoice("下列作品出自李贽的是", ["《焚书》", "《西湖寻梦》", "《高太史全集》", "《续焚烧书》", "《藏书》"]);
if (!i || !i.length) {
    toast("未选择");
} else {
    toast(i.length === 2 && i.indexOf(0) >= 0 && i.indexOf(4) >= 0 ? "回答正确" : "再试一次");
}
