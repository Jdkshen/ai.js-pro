package com.stardust.autojs.engine.module;

import org.mozilla.javascript.Context;
import org.mozilla.javascript.Scriptable;
import org.mozilla.javascript.commonjs.module.ModuleScope;
import org.mozilla.javascript.commonjs.module.ModuleScriptProvider;
import org.mozilla.javascript.commonjs.module.Require;

import java.io.File;
import java.net.URI;

/**
 * 1) 把模块 ID 里的空格编码成 %20（Rhino 解析前）；
 * 2) 给原生 require 一个 baseDir：Rhino 的 Require.call 只有在 thisObj instanceof ModuleScope 时
 *    才会用 getBase()/getUri() 解析 ./ 与 ../，否则直接抛
 *    "Can't resolve relative module ID ... outside of a module"。
 *    我们的顶层作用域是 TopLevelScope extends ImporterTopLevel（不是 ModuleScope），所以 jvm-npm 的 require
 *    一旦解析不到、回落到 NativeRequire 时，相对 ID 必然抛错（`.4` 实测）。
 *    这里在调用父类前，把相对 ID 按 baseDir 规范成绝对路径。
 */
public final class PathAwareRequire extends Require {

    private static final long serialVersionUID = 1L;

    /** 当前脚本所在目录（绝对路径）；null 表示未知，行为与旧版一致。 */
    private volatile String baseDir;

    public PathAwareRequire(Context cx, Scriptable scope, ModuleScriptProvider provider) {
        super(cx, scope, provider, null, null, true);
    }

    /** 每次执行脚本前由引擎写入「脚本自身目录」（含子引擎）。 */
    public void setBaseDir(String baseDir) {
        this.baseDir = baseDir;
    }

    public String getBaseDir() {
        return baseDir;
    }

    @Override
    public Object call(Context cx, Scriptable scope, Scriptable thisObj, Object[] args) {
        if (args == null || args.length == 0) {
            return super.call(cx, scope, thisObj, args);
        }
        String moduleId = Context.toString(args[0]);
        String rewritten = moduleId;
        if (moduleId.startsWith("./") || moduleId.startsWith("../")) {
            String base = baseDir;
            if (thisObj instanceof ModuleScope) {
                ModuleScope caller = (ModuleScope) thisObj;
                URI uri = caller.getUri();
                if (base != null && uri != null && !uri.isOpaque() && "file".equals(uri.getScheme())
                        && uri.getAuthority() == null && uri.getQuery() == null && uri.getFragment() == null) {
                    // CommonJS modules receive Rhino's own require, bypassing jvm-npm.js.
                    // Use the caller's directory, and retain the provider's sandbox.
                    String actual = ProjectModulePath.resolve(base, new File(uri).getParent(), moduleId, true);
                    URI sandbox = caller.getBase();
                    if (actual != null && (sandbox == null ||
                            !sandbox.relativize(new File(actual).toURI()).isAbsolute())) {
                        rewritten = actual;
                    }
                }
            } else {
                String actual = ProjectModulePath.resolve(base, base, moduleId, true);
                rewritten = actual == null ? rewriteRelativeId(base, moduleId) : actual;
            }
        }
        String encoded = encodeModuleId(rewritten);
        if (rewritten.equals(moduleId) && encoded.equals(moduleId)) {
            // 参数确实没变 → 直接交给父类（保持旧行为）。
            return super.call(cx, scope, thisObj, args);
        }
        Object[] adapted = args.clone();
        adapted[0] = encoded;
        return super.call(cx, scope, thisObj, adapted);
    }

    static String encodeModuleId(String moduleId) {
        return moduleId == null ? null : moduleId.replace(" ", "%20");
    }

    /**
     * 相对 ID（./ 与 ../ 开头）→ 绝对路径。
     * 非相对 ID、baseDir 为空、或规范化失败时原样返回（绝不抛异常）。
     */
    static String rewriteRelativeId(String baseDir, String moduleId) {
        if (baseDir == null || baseDir.isEmpty() || moduleId == null || moduleId.isEmpty()) return moduleId;
        boolean relative = moduleId.startsWith("./") || moduleId.startsWith("../");
        if (!relative) return moduleId;
        try {
            return new File(baseDir, moduleId).getCanonicalPath();
        } catch (Throwable ignored) {
            try {
                return new File(baseDir, moduleId).getAbsolutePath();
            } catch (Throwable ignoredToo) {
                return moduleId;
            }
        }
    }
}
