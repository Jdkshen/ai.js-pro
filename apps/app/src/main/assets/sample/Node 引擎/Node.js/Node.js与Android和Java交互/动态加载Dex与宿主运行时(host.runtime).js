"nodejs";
// 动态加载Dex与宿主运行时(host.runtime)
// 演示 Pro 兼容 host.runtime / host.java.Class.forName / Packages / host.context；无 dex 时只打印用法。
const files = require('files');
const OUT = require('path').join(__dirname, '11_host_runtime.json');
function writeResult(value) {
    try { files.write(OUT, JSON.stringify(value)); } catch (error) { console.error('写结果失败：', error); }
    console.log(JSON.stringify(value));
}

try {
    const out = { ok: true, api: 'host.runtime' };

    try {
        const loader = host.runtime.getAndroidClassLoader();
        out.classLoader = loader && loader.getClass ? loader.getClass().getName() : String(loader);
    } catch (error) { out.classLoaderError = String(error && error.message || error); }

    try {
        const buildClass = host.java.lang.Class.forName('android.os.Build');
        out.forName = { ok: true, name: buildClass && buildClass.getName ? buildClass.getName() : String(buildClass) };
    } catch (error) { out.forName = { ok: false, error: String(error && error.message || error) }; }

    try {
        // Pro 的 Packages 链可访问顶层类；嵌套类（Build$VERSION）要点号取不到，必须用 $ 写法。
        var pkgChain = (typeof Packages !== 'undefined') ? Packages : host.Packages;
        var buildClass = pkgChain.android.os.Build;
        out.packagesBuildClass = buildClass && buildClass.getName ? buildClass.getName() : String(buildClass);
        var versionClass = host.java.lang.Class.forName('android.os.Build$VERSION');
        out.packagesBuildVersionClass = versionClass && versionClass.getName ? versionClass.getName() : String(versionClass);
        out.packagesNote = 'Packages 链可访问顶层类；嵌套类 Build$VERSION 需用 $ 写法，不能点号取 VERSION';
    } catch (error) { out.packagesError = String(error && error.message || error); }

    try { out.contextPackage = host.context.getPackageName(); }
    catch (error) { out.contextPackageError = String(error && error.message || error); }

    // 只加载显式指定的自定义 DEX，例如 require('path').join(__dirname, 'demo.dex')。
    const dexPath = null;
    if (dexPath) {
        try { out.loadDex = { path: dexPath, ok: host.runtime.loadDex(dexPath) }; }
        catch (error) { out.loadDex = { path: dexPath, ok: false, error: String(error && error.message || error) }; }
    } else {
        out.loadDex = { skipped: true, usage: '把 dexPath 改成要加载的自定义 DEX 的路径后重跑示例' };
    }

    writeResult(out);
} catch (error) {
    writeResult({ ok: false, api: 'host.runtime', error: String(error && error.stack || error) });
}
