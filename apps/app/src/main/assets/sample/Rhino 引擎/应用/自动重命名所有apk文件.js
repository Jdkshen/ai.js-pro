"rhino";
// 默认只预览本示例旁演示目录中的 APK；确认列表后才启用重命名。
var RENAME = false;
var dir = files.path("./apk-rename-demo");
files.ensureDir(dir + "/");
console.info("扫描目录：" + dir);
listDir(dir);

function listDir(dir) {
    let children = files.listDir(dir);
    for (let i = 0; i < children.length; i++) {
        let file = String(children[i]);
        if (file.charAt(0) === "." || file === "Android") continue;
        let fullPath = files.join(dir, file);
        if (files.isDir(fullPath)) {
            listDir(fullPath);
            continue;
        }
        if (/\.apk$/i.test(file)) {
            let apkInfo = app.getApkInfo(fullPath);
            if (apkInfo && apkInfo.applicationInfo) {
                rename(dir, fullPath, apkInfo);
            }
        }
    }
}

function rename(dir, file, apkInfo) {
    let newName = apkInfo.applicationInfo.label + "_v" + apkInfo.versionName + "_" +
        apkInfo.packageName + ".apk";
    newName = newName.replace(/[\\/\x00-\x1f:*?"<>|]/g, "_");
    let destination = files.join(dir, newName);
    if (String(file) === String(destination)) return;
    if (files.exists(destination)) {
        console.warn("已存在同名文件，跳过：" + file);
        return;
    }
    if (RENAME) {
        if (!files.rename(file, newName)) throw new Error("重命名失败：" + file);
    }
    console.info((RENAME ? "重命名: " : "预览: ") + "%s => %s", file, newName);
}