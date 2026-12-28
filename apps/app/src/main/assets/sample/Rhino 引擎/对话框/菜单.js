"rhino";
while (true) {
    var i = dialogs.select("哲学的基本问题是", "社会和自然的关系问题", "思维与存在的关系问题", "政治和经济的关系问题", "实践和理论的关系问题");
    if (i == null || i < 0) {
        break;
    }
    if (i == 1) {
        toast("回答正确");
        break;
    } else {
        toast("再试一次");
    }
}
