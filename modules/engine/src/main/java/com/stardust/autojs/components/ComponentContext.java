package com.stardust.autojs.components;

import android.content.Context;
import android.content.ContextWrapper;
import android.content.pm.ApplicationInfo;
import android.content.res.AssetManager;

import java.io.File;

/**
 * 传给组件入口 {@code loadDefault(host, plugin, runtime, scope)} 的「组件 Context」。
 *
 * <p>文件形态组件<b>没有安装态</b>（不在 PackageManager 里）⇒ 拿不到真正的组件 Context。
 * 今天三个组件的注册类实际只用到这里几个成员（逐个核过：{@code ocr/Registry.java:197-203}、
 * {@code XiangqiPlugin.java:205-206,323-361}、{@code ApkBuilderPlugin.java:111-140}），
 * 所以本类只模拟这几个，<b>其余一律委托宿主</b>（{@link ContextWrapper}），不假装自己是一个完整的 App：
 *
 * <table>
 *   <tr><th>组件调用的成员</th><th>本类返回</th></tr>
 *   <tr><td>{@code getApplicationInfo().nativeLibraryDir}</td><td>{@code <versionDir>/lib/<abi>}</td></tr>
 *   <tr><td>{@code getFilesDir()}</td><td>{@code <componentRoot>/.data/<id>/<version>}（宿主 uid 可写、按版本隔离）</td></tr>
 *   <tr><td>{@code getCacheDir()}</td><td>{@code <componentRoot>/.data/<id>/<version>/cache}</td></tr>
 *   <tr><td>{@code getPackageName()}</td><td>{@link ComponentDescriptor#id()}（**不是**真实包名）</td></tr>
 *   <tr><td>{@code getPackageCodePath()}</td><td>{@code entry.dex} 的绝对路径</td></tr>
 *   <tr><td>{@code getAssets()}</td><td><b>抛点名错误</b>：文件形态没有 AssetManager，改用
 *       {@link #getComponentAssetsDir()}</td></tr>
 *   <tr><td>{@code getPackageManager()}</td><td>委托宿主的真 PM ⇒ {@code getPackageInfo(组件id)} 必然
 *       {@code NameNotFoundException}（这是<b>有意</b>的：组件没有版本号，版本号读 {@code component.json}）</td></tr>
 * </table>
 *
 * <p><b>组件侧的取数通道（本类新增的 public 方法，反射即可用，不需要链接宿主类）</b>：
 * {@link #getComponentDir()} / {@link #getComponentAssetsDir()} / {@link #getComponentModelsDir()} /
 * {@link #getComponentVersion()} / {@link #getComponentManifestJson()}。
 * 组件里建议写成「先问这几个方法，拿不到再回退 getAssets()」，这样 APK 形态与文件形态共用一份组件代码。
 *
 * <p>边界：文件形态组件没有自己的 Application/沙箱 ⇒ {@code getApplicationContext()} 等仍指向宿主
 * （ML Kit 这类需要 Application Context 的初始化才能工作），这是<b>故意</b>的借用，不伪造。
 */
public class ComponentContext extends ContextWrapper {

    private final ComponentDescriptor descriptor;
    private final ClassLoader componentClassLoader;
    private ApplicationInfo applicationInfo;

    public ComponentContext(Context host, ComponentDescriptor descriptor) {
        this(host, descriptor, null);
    }

    public ComponentContext(Context host, ComponentDescriptor descriptor, ClassLoader loader) {
        super(host);
        if (descriptor == null) {
            throw new ComponentException("COMPONENT_CONTEXT_INVALID", "组件 Context 需要 ComponentDescriptor");
        }
        this.descriptor = descriptor;
        this.componentClassLoader = loader;
    }

    @Override
    public ClassLoader getClassLoader() {
        return componentClassLoader != null ? componentClassLoader
                : ComponentRuntime.classLoader(getBaseContext(), descriptor);
    }

    public ComponentDescriptor descriptor() {
        return descriptor;
    }

    // ------------------------------------------------------------------ 模拟面

    @Override
    public File getFilesDir() {
        return ensureDir(descriptor.dataDir());
    }

    @Override
    public File getCacheDir() {
        return ensureDir(new File(descriptor.dataDir(), "cache"));
    }

    @Override
    public String getPackageName() {
        return descriptor.id();
    }

    @Override
    public String getPackageCodePath() {
        return descriptor.dexFile().getAbsolutePath();
    }

    @Override
    public ApplicationInfo getApplicationInfo() {
        if (applicationInfo == null) {
            ApplicationInfo info = new ApplicationInfo();
            info.packageName = descriptor.id();
            info.dataDir = ensureDir(descriptor.dataDir()).getAbsolutePath();
            info.sourceDir = descriptor.versionDir().getAbsolutePath();
            info.publicSourceDir = info.sourceDir;
            File libs = descriptor.libsDirOrNull();
            info.nativeLibraryDir = libs == null ? "" : libs.getAbsolutePath();
            applicationInfo = info;
        }
        return applicationInfo;
    }

    /**
     * 文件形态<b>没有</b> AssetManager（方案 §3.4：v1 只用「资产就是普通文件」这条路，
     * 不碰隐藏 API {@code AssetManager.addAssetPath}）⇒ 点名报错并指路。
     */
    @Override
    public AssetManager getAssets() {
        throw new UnsupportedOperationException("文件形态组件没有 AssetManager："
                + "请改用 ComponentContext.getComponentAssetsDir()（本机绝对路径="
                + getComponentAssetsDir().getAbsolutePath() + "）。"
                + "APK 形态请继续用 getAssets()，两者共用一份组件代码时先问这个方法能不能用");
    }

    // ------------------------------------------------------------------ 组件取数通道

    /** 组件版本目录 {@code <root>/<id>/<version>}。 */
    public File getComponentDir() {
        return descriptor.versionDir();
    }

    /** 组件资产目录 {@code <versionDir>/assets}（不存在也返回路径，由组件自己判 isDirectory）。 */
    public File getComponentAssetsDir() {
        return descriptor.assetsDir();
    }

    /** 清单给了 {@code modelsDir} 时才返回，否则 null（组件应当回退自己的约定路径）。 */
    public File getComponentModelsDir() {
        return descriptor.modelsDirOrNull();
    }

    /** 组件版本字符串（= {@code component.json} 的 version，等价今天插件 Context 的 versionName）。 */
    public String getComponentVersion() {
        return descriptor.version();
    }

    /** {@code component.json} 的规范化 JSON（诊断用；组件想看 versionCode 就读这里）。 */
    public String getComponentManifestJson() {
        return descriptor.metadata().toJsonString();
    }

    /** 组件目录里的相对路径 → File（拒绝 {@code ..}/绝对路径，防止组件越出自己那一版目录）。 */
    public File getComponentFile(String relativePath) {
        if (!ComponentMetadata.isSafeRelativePath(relativePath)) {
            throw new ComponentException("COMPONENT_BAD_RELATIVE_PATH", descriptor.id(),
                    descriptor.versionDir().getAbsolutePath(),
                    "组件路径必须是目录内相对路径（不许 .. / 绝对路径 / 反斜杠）：" + relativePath);
        }
        return new File(descriptor.versionDir(), relativePath);
    }

    private static File ensureDir(File dir) {
        if (!dir.isDirectory() && !dir.mkdirs()) {
            ComponentLog.w("ComponentContext", "cannot create dir " + dir.getAbsolutePath());
        }
        return dir;
    }
}
