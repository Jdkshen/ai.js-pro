package com.jdkshen.aijspro.autojs.build;

import org.junit.Assume;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.BufferedReader;
import java.io.File;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

/**
 * 用真实的 Node 执行等级 2 的入口载荷，验证「源码不可读但行为完全一致」。
 *
 * <p>这是本任务里最接近真机的一步：{@code apps/inrt} 里的 Node 24 会拿到的就是这里生成的
 * 文本，而 JVM 单测能证明的只有「文本可逆」；只有真的跑一遍才能证明
 * {@code require('./x')} 相对路径、{@code var} 提升、{@code "ui";} 序言都还在。
 *
 * <p>找不到 {@code node} 可执行文件时用 {@link Assume} 跳过，不把「本机没装 Node」
 * 变成测试失败。真正跑起来但输出不对，就是硬失败。
 */
public class NodeScriptPayloadNodeExecutionTest {

    @Rule public TemporaryFolder tmp = new TemporaryFolder();

    @Test public void runsWrappedPayloadWithRelativeRequireAndKeepsVarHoisting() throws Exception {
        Assume.assumeTrue("本机没有 node，跳过真实执行验证", nodeAvailable());

        String source = ""
                + "// @engine node24\n"
                + "\"ui\";\n"
                // 相对 require 必须由解包后的脚本自己解析；require 来自 CJS 模块作用域，
                // 载荷与原始入口需要使用同一个 require。
                + "var dep = require('./dep');\n"
                + "var answer = hoisted() + dep.value;\n"
                + "function hoisted() { return 40; }\n"
                + "console.log('answer=' + answer);\n"
                + "console.log('mode=' + (typeof __filename === 'string' ? 'file' : 'none'));\n";
        String wrapped = NodeScriptPayload.wrap(source, "main.js");

        File dir = tmp.newFolder("project");
        Files.write(new File(dir, "dep.js").toPath(),
                "exports.value = 2;\n".getBytes(StandardCharsets.UTF_8), java.nio.file.StandardOpenOption.CREATE);
        File main = new File(dir, "runner.js");
        // 运行时实际读到的就是这份文本：写文件再让 node 执行。
        Files.write(main.toPath(), wrapped.getBytes(StandardCharsets.UTF_8),
                java.nio.file.StandardOpenOption.CREATE);

        String output = runNode(dir, main.getAbsolutePath());
        assertTrue("载荷必须能真实执行，输出=\n" + output, output.contains("answer=42"));
        assertTrue("必须仍然是文件模块（__filename 可用），输出=\n" + output,
                output.contains("mode=file"));
    }

    @Test public void executesLargeEntryOnceAndPreservesUtf8AcrossOldChunkBoundaries() throws Exception {
        Assume.assumeTrue("本机没有 node，跳过真实执行验证", nodeAvailable());
        // 旧版每 4096 个 Base64 字符解码一次，对应 3072 字节。让中文和 emoji 分别横跨两处分界。
        StringBuilder source = new StringBuilder("// @engine node24\nconst value = '");
        while (source.length() < 3071) source.append('x');
        source.append("中");
        // “中”占三个字节，第二个分界之前再留两个字节。
        while (source.length() + 2 < 6142) source.append('x');
        source.append("🎁';\n");
        source.append("let n = 0;\n");
        for (int i = 0; i < 7000; i++) source.append("n++;\n");
        source.append("console.log(value.replace(/x/g, '') + ':' + n);\n");
        File dir = tmp.newFolder("large");
        File main = new File(dir, "runner.cjs");
        Files.write(main.toPath(), NodeScriptPayload.wrap(source.toString(), "中文大脚本_测试版.js")
                .getBytes(StandardCharsets.UTF_8));
        assertEquals("中🎁:7000\n", runNode(dir, main.getAbsolutePath()));
    }

    @Test public void largeScriptWithSideEffectsRunsExactlyOnce() throws Exception {
        Assume.assumeTrue("本机没有 node，跳过真实执行验证", nodeAvailable());
        StringBuilder source = new StringBuilder("/*");
        while (source.length() < 7000) source.append('x');
        source.append("*/globalThis.count = (globalThis.count || 0) + 1;\n")
              .append("console.log('runs=' + globalThis.count);\n");
        File dir = tmp.newFolder("once");
        File main = new File(dir, "runner.cjs");
        Files.write(main.toPath(), NodeScriptPayload.wrap(source.toString(), "main.js")
                .getBytes(StandardCharsets.UTF_8));
        assertEquals("runs=1\n", runNode(dir, main.getAbsolutePath()));
    }

    @Test public void keepsStrictCommonJsArgumentsThisReturnAndExports() throws Exception {
        Assume.assumeTrue("本机没有 node，跳过真实执行验证", nodeAvailable());
        String source = "\"nodejs\";\n\"use strict\";\n\"sampleMarker\"\n"
                + "console.log(this === module.exports, arguments.length, arguments[0] === module,\n"
                + "    arguments[1] === exports, arguments[2] === require, arguments[3] === __filename,\n"
                + "    arguments[4] === __dirname, typeof globalThis.sampleMarker, typeof globalThis.nodejs);\n"
                + "module.exports = { ok: true };\nreturn;\nthrow new Error('not returned');";
        File dir = tmp.newFolder("strict");
        File main = new File(dir, "runner.cjs");
        Files.write(new File(dir, "main.cjs").toPath(), NodeScriptPayload.wrap(source, "main.cjs")
                .getBytes(StandardCharsets.UTF_8));
        Files.write(main.toPath(), "console.log(require('./main.cjs').ok);".getBytes(StandardCharsets.UTF_8));
        assertEquals("true 5 true true true true true undefined undefined\ntrue\n", runNode(dir, main.getAbsolutePath()));
    }

    @Test public void resolvesDynamicImportsFromTheOriginalModuleDirectory() throws Exception {
        Assume.assumeTrue("本机没有 node，跳过真实执行验证", nodeAvailable());
        File dir = tmp.newFolder("dynamic");
        File nested = new File(dir, "nested");
        assertTrue(nested.mkdir());
        Files.write(new File(nested, "dep.mjs").toPath(), "export default 42;".getBytes(StandardCharsets.UTF_8));
        File main = new File(nested, "runner.cjs");
        Files.write(main.toPath(), NodeScriptPayload.wrap(
                "import('./dep.mjs').then(x=>console.log(x.default));", "runner.cjs")
                .getBytes(StandardCharsets.UTF_8));
        assertEquals("42\n", runNode(dir, main.getAbsolutePath()));
    }

    @Test public void wrappedPayloadStillFailsOnSyntaxErrorLikeTheOriginalSource() throws Exception {
        Assume.assumeTrue("本机没有 node，跳过真实执行验证", nodeAvailable());
        String source = "function ( { broken;\n";
        String wrapped = NodeScriptPayload.wrap(source, "main.js");
        File dir = tmp.newFolder("broken");
        File main = new File(dir, "runner.js");
        Files.write(main.toPath(), wrapped.getBytes(StandardCharsets.UTF_8),
                java.nio.file.StandardOpenOption.CREATE);
        String output = runNodeExpectingFailure(dir, main.getAbsolutePath());
        assertTrue("语法错误应当照旧暴露给用户，输出=\n" + output,
                output.contains("SyntaxError") || output.contains("Unexpected"));
    }

    // ------------------------------------------------------------------ 内部

    private boolean nodeAvailable() {
        try {
            Process process = new ProcessBuilder(nodeCommand(), "--version")
                    .redirectErrorStream(true).start();
            boolean done = process.waitFor(20, TimeUnit.SECONDS);
            process.destroy();
            return done && process.exitValue() == 0;
        } catch (Throwable unavailable) {
            return false;
        }
    }

    private static String nodeCommand() {
        return isWindows() ? "node.exe" : "node";
    }

    private static boolean isWindows() {
        return System.getProperty("os.name", "").toLowerCase(java.util.Locale.ROOT).contains("win");
    }

    private String runNode(File workingDir, String scriptPath) throws Exception {
        return run(workingDir, Arrays.asList(nodeCommand(), scriptPath), true);
    }

    private String runNodeExpectingFailure(File workingDir, String scriptPath) throws Exception {
        return run(workingDir, Arrays.asList(nodeCommand(), scriptPath), false);
    }

    private String run(File workingDir, List<String> command, boolean expectSuccess) throws Exception {
        ProcessBuilder builder = new ProcessBuilder(new ArrayList<>(command));
        builder.directory(workingDir);
        builder.redirectErrorStream(true);
        Map<String, String> environment = builder.environment();
        // 不让真实执行验证受本机 NODE_OPTIONS/代理影响。
        environment.remove("NODE_OPTIONS");
        environment.put("NODE_NO_WARNINGS", "1");
        Process process = builder.start();
        StringBuilder output = new StringBuilder();
        try (BufferedReader reader = new BufferedReader(
                new InputStreamReader(process.getInputStream(), StandardCharsets.UTF_8))) {
            String line;
            while ((line = reader.readLine()) != null) {
                output.append(line).append('\n');
            }
        }
        if (!process.waitFor(60, TimeUnit.SECONDS)) {
            process.destroyForcibly();
            throw new AssertionError("node 执行超时");
        }
        assertEquals("Node 退出码 " + process.exitValue() + "\n" + output, expectSuccess, process.exitValue() == 0);
        return output.toString();
    }
}
