"rhino";
// 使用独立示例数据库，运行结束后清理文件。
var path = files.path("./transaction-demo-" + Date.now() + ".db");
var db = sqlite.open(path);
try {
    db.execSQL("CREATE TABLE STUDENT (name TEXT NOT NULL, score INTEGER NOT NULL)");
    db.insert("STUDENT", {name: "张三", score: 90});
    db.insert("STUDENT", {name: "李四", score: 60});

    var committed = false;
    var failure = null;
    db.transaction(function () {
        db.delete("STUDENT", "name = ?", ["张三"]);
        db.update("STUDENT", {score: 100}, "name = ?", ["李四"]);
    }).on("begin", function () {
        log("事务开始");
    }).on("commit", function () {
        committed = true;
        log("事务已提交");
    }).on("rollback", function () {
        log("事务已回滚");
    }).on("error", function (error) {
        failure = error;
    });
    if (!committed) throw new Error("事务未提交 " + (failure || ""));
    log("提交后数据", db.rawQuery("SELECT name, score FROM STUDENT", null).all());
} finally {
    db.close();
    files.remove(path);
}
