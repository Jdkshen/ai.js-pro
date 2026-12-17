# 阶段 B 修复草稿 · b-fix-mcp（ARCH-05 / P0-02 T1 + T3 + T2）

- 基线：`main` @ `387ad1db`（开工时 MCP 源/测试均干净；工作区其余改动来自其他 agent）
- 日期：2026-12-17 ｜ 执行人：b-fix-mcp（subagent）
- 范围：P0-02 F1（T1 断连释放 wait 槽）→ F2（T3 ACCEPT_BACKLOG 拆分）→ F3（T2 mayBlock 分类）；按 lead 指定顺序 T1 → T3 → T2。
- 状态：**T1 / T3 / T2 均已完成 先红→后绿；最终三套合计 36 tests / 0 failures / 0 errors / 0 skipped**。未 git add / commit / checkout / reset / push；未构建 APK；未连 adb / MCP / LAN / 网络；未改版本号 / CHANGELOG / `.artifacts`。
- 证据目录：`output/stageb-fixes/fix-mcp-logs/`（红/绿日志、最终 XML、复现 harness 输出、补丁快照）。
- 只改了 5 个文件：`McpHttpServer.kt`、`McpRequestWaits.kt`、`McpHttpWaitsTest.kt`、`McpHttpServerTest.kt`、新 `McpRequestWaitsTest.kt`；未碰 PocBridge / Flutter / 文档 / 其它模块。

---

## 1. T1 · P0-02 F1 · 客户端断连后释放同步等待槽

### 改前证据 / 根因

- 原实现（基线 `McpHttpServer.kt:307-320`）：`mayBlock(request)` 命中后把请求交给 2 线程 `waitWorkers`（SynchronousQueue，满即 `RejectedExecutionException` → 503 `wait_busy`）。进入 handler 后没人再读 socket（`soTimeout` 只在读请求头/体时生效），handler 只等 `McpExecutionSignal`/latch；客户端关连接后槽位一直被占到 wait timeout（最长 600s）。
- 新测试 `McpHttpWaitsTest.disconnectedWaitersReleaseTheirWaitSlots`（:104）：2 个裸 socket 发 `wait_execution` 进入 handler（`waiterEntries=2`）→ 客户端 `close()` 两个 socket → 5 秒内用普通 `send` 轮询第 3 个 `wait_execution` 应得到 200 并进入 handler；并断言 2 个断连 waiter 被中断。
 - 基线运行（仅加测试，未改产品代码）：

```text
McpHttpWaitsTest > disconnectedWaitersReleaseTheirWaitSlots FAILED
    java.lang.AssertionError at McpHttpWaitsTest.kt:162
3 tests completed, 1 failed   # tests=3 failures=1 errors=0 skipped=0 time=5.211
java.lang.AssertionError: 断连 2 个 wait 后 5 秒内第 3 个 wait 仍未进入 handler（lastStatus=503, errorCode=wait_busy, waiterEntries=2）
EXIT=1   # BUILD FAILED in 1m 15s；日志 output/stageb-fixes/fix-mcp-logs/T1-red.log
```

### 改动文件 + 关键逻辑

`apps/app/src/main/java/com/jdkshen/aijspro/mcp/McpHttpServer.kt`（T1 部分 +61/-2，改后行号）：

- 新增私有 `WaiterDisconnectLease`（:220-254）：每个已受理的 waiter 一个 daemon 探测线程（最多 `WAIT_WORKER_COUNT=2` 个）。它用 `soTimeout=250ms` 在**已解析完请求、处于空闲**的同一个 `BufferedInputStream` 上做 1 字节 `read()`：`SocketTimeoutException` = 连接还在，继续；读回 `-1`（EOF）或 IOException = 对端断开 → `active.compareAndSet(true,false)` 只赢一次 → `waiter.interrupt()`。
- `serve()` wait 分支（:359-375）：`waiting.execute { val lease = WaiterDisconnectLease(socket, input, Thread.currentThread()); lease.start(); try { dispatchRpc(...) } catch (IOException) { ... } finally { lease.complete(); finishConnection(socket) } }`。`complete()` 先置 `active=false`，正常返回/写响应阶段的 EOF 不再被误判为断连；探测线程 daemon、不占 worker、不参与 `waitWorkers` 计数。
- 常量 `WAIT_DISCONNECT_PROBE_MS = 250`（:704）、`import java.util.concurrent.atomic.AtomicBoolean`（:30）。
- **未改 `McpTools.kt:1297-1316`**：`waitFor` 已有 `catch (InterruptedException)` 分支（:1304-1308，置 `waitInterrupted=true` 提前返回），probe 的 interrupt 正好走这里 → 返回 → `finally` 释放槽；`ThreadPoolExecutor.getTask()` 会清 interrupt 标志，wait worker 可复用。
- `stop()` 路径未改：`shutdownNow()` 仍中断正常 waiter；关闭连接也会让 probe 退出。
- 设计边界：探测读同一个 BufferedInputStream；**半关闭**（客户端发完 `shutdownOutput` 再等响应）会被 EOF 判成断连 → 只对 wait 类请求有这个变化；见 §5 风险。

### 改后绿

```text
$ .\gradlew.bat :app:testMiuixCompatDebugUnitTest --tests "com.jdkshen.aijspro.mcp.McpHttpWaitsTest" -PflutterPoc=true -PflutterPocAbi=arm64-v8a --console=plain --offline
BUILD SUCCESSFUL in 26s
EXIT=0   # tests=3 failures=0 errors=0 skipped=0 time=0.135
   saturatedWaitersDoNotBlockPingStatusStopOrNonWaitingStarts  t=0.119
   disconnectedWaitersReleaseTheirWaitSlots                  t=0.007
   stoppingServerClosesAndInterruptsItsActiveWaiters         t=0.008
# 日志 output/stageb-fixes/fix-mcp-logs/T1-green.log
```

- 中途一次编译失败：`McpHttpServer.kt:233:36 Assignment type mismatch: actual type is kotlin.Long, but kotlin.Int was expected`（`soTimeout` 是 Int）；把常量从 `250L` 改为 `250` 后即绿，未改 API。
- 既有 `McpHttpServerTest` 回归：静默窗口后 T3-red 运行（新增 1 项失败）里 **既有 28 项全部通过**（tests=29 failures=1，唯一失败是新 T3 测试）；最终三套 36 项全绿（§4）。

### 回退

- T1 独立补丁快照：`output/stageb-fixes/fix-mcp-logs/T1.patch`（只含 `McpHttpServer.kt` + `McpHttpWaitsTest.kt` 的 T1 改动）。未被别项污染，可单 commit revert。

---

## 2. T3 · P0-02 F2 · 独立 ACCEPT_BACKLOG（50 并发不 ConnectException）

### 改前证据 / 根因

- 基线 `McpHttpServer.kt:84` 用 `QUEUED_CONNECTIONS`（=16，:642）同时作为 `ServerSocket.bind(..., backlog)`。4 worker + 16 排队即 20 个槽；超过后由 `RejectedExecutionException → 503 service_busy` 兜底 —— 但内核 accept 队列（16）先满，多出来的连接在 TCP 层 `ConnectException: Connection refused`，根本走不到 503 分支。
- 既有 `floodedQueue...` 测试自带走重试建连（`McpHttpServerTest.kt:416-421`），没暴露。
- 新测试 `McpHttpServerTest.burstOf50ConcurrentRequestsHasNoConnectRefusal`（:566）：独立慢 server（handler `Thread.sleep(200)`）；50 线程 `ready`/`go` 两个 latch 同发；`rawPost`（:801）单次 `Socket.connect(..., 5000)`、**不重试**，readTimeout 30s；断言 failures=0、50 个响应全 ∈{200,503}、≥1 个 200、每个 503 body 有 `errorCode=service_busy` / `error.code` / `retryAfterMs>0`，打印 p50/p95/p99，并 post-burst probe 200。

### 改前红

```text
McpHttpServerTest > burstOf50ConcurrentRequestsHasNoConnectRefusal FAILED
    java.lang.AssertionError at McpHttpServerTest.kt:606
java.lang.AssertionError: 不应有建连失败/丢回执：[ConnectException: Connection refused: getsockopt, …×5] expected:<0> but was:<13>
tests=29 failures=1 errors=0 skipped=0 time=1.926   # 新增测试 time=1.086；其余 28 项通过
EXIT=1   # 日志 output/stageb-fixes/fix-mcp-logs/T3-red.log
```

### 改动

- `McpHttpServer.kt`：新增 `ACCEPT_BACKLOG = 128`（:702）；`start()` 的 bind 改用它（:85-87 注释 + 行）；`QUEUED_CONNECTIONS=16` 只保留给 worker 队列；`WORKER_COUNT`、503 body、`Retry-After`、accept 循环逻辑均未变。

### 改后绿

```text
$ .\gradlew.bat :app:testMiuixCompatDebugUnitTest --tests "com.jdkshen.aijspro.mcp.McpHttpServerTest" -PflutterPoc=true -PflutterPocAbi=arm64-v8a --console=plain --offline
BUILD SUCCESSFUL in 13s
EXIT=0   # tests=29 failures=0 errors=0 skipped=0 time=2.067
T3 burst50: 200=20 503=30 p50=6ms p95=1037ms p99=1038ms max=1038ms
# 日志 output/stageb-fixes/fix-mcp-logs/T3-green.log；XML T3-green.xml
```

- 最终三套合并重跑（§4）：`T3 burst50: 200=20 503=30 p50=6ms p95=1025ms p99=1025ms max=1025ms`（全绿）。
- **审计 harness 复跑**（用本次编译的 `miuixCompatDebug` 类；`burst50-after.log` / `burst100-after.log`，均 EXIT=0）：

```text
50 并发：200 OK=20 ; 503=30 ; other/lost=0 ; error kinds: {} ; listenerFailureCount=0 ; post-burst probe => 200 OK
         total wall=1197ms ; p50=126 p95=1182 p99=1184 max=1185   # 该 harness 从 gate.await 前计时，与 Gradle 测试口径不同
100 并发：200 OK=20 ; 503=80 ; other/lost=0 ; error kinds: {} ; listenerFailureCount=0 ; post-burst probe => 200 OK
         total wall=1207ms ; p50=175 p95=998 p99=1199 max=1202
```

- 既有 28 项（含 `floodedQueueAnswersStructured503AndAcceptLoopSurvivesAbortedPeers`、4 个 accept-loop seam 测试）继续通过；`floodedQueue` 的 40 socket 用法在 backlog=128 下仍占满 20 槽并拿到结构化 503。

### 回退 / 拆分

- T3 产品改动只有 2 处：bind 行（diff hunk `@@ -84 ...`）与 `ACCEPT_BACKLOG` 常量两行（hunk `@@ -642 ...` 的一部分），加 `McpHttpServerTest.kt` 的整个 diff。与 T1 同文件但 hunk 分开，可按 hunk 拆 commit（见 §6）。

---

## 3. T2 · P0-02 F3 · mayBlock 补 7 个同步长调用（不一把全路由）

### 改前证据 / 根因

- 基线 `McpRequestWaits.kt:8-24`：always 只有 6 个，参数判定只认 `run_script.wait` 与 `terminal_exec/terminal_read/apk_job_status` 的 `waitMillis>0`。审计 `wait-classification-repro.log` 里 7 个 payload 都是 NORMAL-WORKER：
  `apk_decompile_class background=false 1800`、`apk_decode_project background=false 1800`、`native_decompile background=false 600`、`native_session_query 600`、`native_resident_command timeoutMillis=600000`、`frida_eval (background=false)`、`viewhost_control 30`。
- 新建 `apps/app/src/test/java/com/jdkshen/aijspro/mcp/McpRequestWaitsTest.kt`（132 行，表驱动，4 个测试方法）：
  - `blockingToolkitAndSessionCallsRouteToWaitPool`（:34）：草稿 7 个 payload 全部 `mayBlock==true`（viewhost 另补 schema 合法 action=query 的版本）+ 同族 `native_resident_batch` / `apk_decompile_method`；
  - `existingWaitSlotClassificationsStayUnchanged`（:62）：既有 8 项（含 `run_script wait` 缺省/`wait=false`、`waitMillis=0`、无 `waitMillis` 等 6 条反例；另含 always 的 list/probe/diff）逐项固化；
  - `backgroundJobsAndTimeoutBearingCallsStayOffTheWaitPool`（:97）：带 `timeoutSeconds` 但 background 缺省=true 的后台 job 必须仍是普通 worker（`apk_decode_project` / `apk_decompile_class` / `frida_eval` 缺省、`native_decompile background:true`、`native_functions timeoutSeconds:120` 等），钉死「不按 timeout 一刀切」；
  - `malformedOrNonToolCallRequestsAreNeverWaitBlocking`（:116）：ping / tools/list / 缺参数 / 非对象 arguments / 非字符串 name / 非 tools/call 不抛异常且 false；`background:"false"`（字符串）/`0` 也不算 false。

### 改前红

```text
McpRequestWaitsTest > blockingToolkitAndSessionCallsRouteToWaitPool FAILED
    java.lang.AssertionError at McpRequestWaitsTest.kt:26
java.lang.AssertionError: apk_decompile_class background=false timeoutSeconds=1800 应走 WAIT-SLOT（2 槽 wait 池）
tests=4 failures=1 errors=0 skipped=0 time=0.076   # 其余 3 个测试方法在基线上通过（证明旧判定/反例假设成立）
EXIT=1   # 日志 output/stageb-fixes/fix-mcp-logs/T2-red.log
```

### 改动（`McpRequestWaits.kt` +20/-2，49 行）

- 新增 `syncBlocking = setOf("native_session_query", "native_resident_command", "native_resident_batch", "viewhost_control")`（:19-20）：这些工具没有 background 开关、调用即同步阻塞（timeout 最长 600000ms / viewhost 30s）→ 与 `always` 同级直接 true。
- 新增 `backgroundFalse(args)`（:49）：仅当 `background` 是 **JSON boolean false** 时返回 true（-> `mayBlock=true`）。覆盖 `apk_decompile_class` / `apk_decode_project` / `native_decompile` / `frida_eval` 等所有 schema 带 background 的工具的同步路径（默认 true→后台 job 快速返回 jobId，不路由；`background:true` 仍是 false；字符串/数字不算）。
- `always` 与 `run_script.wait`、`terminal_exec/terminal_read/apk_job_status` 的 `waitMillis>0` 判定逐字未动；`McpToolCatalog.canonicalName` 调用未变。
- **没有采用「数值型 timeoutSeconds/timeoutMillis > 0 全路由」**：`apk_decode_project {timeoutSeconds:1800}`（background 缺省 true）等后台 job 启动会立刻返回 jobId；若按 timeout 参数一刀切，普通请求会被塞进 2 槽 wait 池 → `wait_busy` 泛滥。新增的 negative 测试把它钉住。
- 未改 `McpToolkit.kt` / `AndroidReverseRuntime.kt` / `McpLimits.kt`：它们只是 timeout/background 参数的来源（schema 与调用点），分类集中在 `McpRequestWaits`，无需改。

### 改后绿

```text
$ .\gradlew.bat :app:testMiuixCompatDebugUnitTest --tests "com.jdkshen.aijspro.mcp.McpRequestWaitsTest" -PflutterPoc=true -PflutterPocAbi=arm64-v8a --console=plain --offline
BUILD SUCCESSFUL in 8s
EXIT=0   # tests=4 failures=0 errors=0 skipped=0 time=0.073
# 日志 output/stageb-fixes/fix-mcp-logs/T2-green.log；XML T2-green.xml
```

- **审计 `WaitClassificationRepro` 复跑**（同样用本次编译的 `miuixCompatDebug` 类，`wait-classification-after.log`，EXIT=0）：原 8 行输出不变（`run_script wait omitted` 仍 NORMAL-WORKER），`---- blocking-looking calls that stay on normal workers ----` 下 7 条现在全部 `WAIT-SLOT`。

### 风险 / 取舍

- `wait_busy` 现在会出现在这些 7 类同步调用上：2 槽与 `wait_execution` 等共享。这是任务要的方向（不再占 4 普通 worker → 不会 `service_busy` 拖死 ping/get_status）；客户端遇 503 `wait_busy` 应按 `Retry-After` 退避。
- `viewhost_control` 目前**所有 action** 都走 wait 槽（按草稿显式名单）。`state/targets` 等快调用也会占用 2 槽中的一个；若实测发现与 `wait_execution` 抢槽，可后续收窄为显式 `timeoutSeconds>0` 或仅阻塞 action。本轮按草稿与 lead 的 7 payload 要求，未擅自收窄。
- `syncBlocking` 顺带补齐 `native_resident_batch`（同族、timeoutMillis 同 600000）；`background:false` 规则顺带覆盖 `apk_decompile_method` 等同形工具。没有新增其它 tool 家族（UI timeoutMillis 等仍保持原判定，未扩大范围）。
- `McpTools` 的 `waitFor` 没改；新增的 T2 路由只是让这些长调用改走 wait 池。对 T2 新增的同步工具（native_session_query 等）断连时，T1 的 interrupt 也会打断其等待/调用——客户端已断，可接受；已写进 §5 风险。

---

## 4. 最终验收记录（全部真实退出码）

```powershell
$env:JAVA_HOME='C:\Program Files\Microsoft\jdk-17.0.19.10-hotspot'
# 环境固定：.\gradlew.bat ... -PflutterPoc=true -PflutterPocAbi=arm64-v8a --console=plain --offline

# 1) T1 red（只加 McpHttpWaitsTest 新测试）：EXIT=1；tests=3 failures=1
# 2) T1 green：EXIT=0；BUILD SUCCESSFUL in 26s；tests=3 failures=0
# 3) T3 red（含 T1 后 28 项回归）：EXIT=1；tests=29 failures=1；ConnectException ×13
# 4) T3 green：EXIT=0；BUILD SUCCESSFUL in 13s；tests=29 failures=0
# 5) T2 red（新 McpRequestWaitsTest）：EXIT=1；tests=4 failures=1
# 6) T2 green：EXIT=0；BUILD SUCCESSFUL in 8s；tests=4 failures=0
# 7) 最终三套合并：EXIT=0；BUILD SUCCESSFUL in 7s
.\gradlew.bat :app:testMiuixCompatDebugUnitTest --tests "com.jdkshen.aijspro.mcp.McpHttpWaitsTest" --tests "com.jdkshen.aijspro.mcp.McpHttpServerTest" --tests "com.jdkshen.aijspro.mcp.McpRequestWaitsTest" -PflutterPoc=true -PflutterPocAbi=arm64-v8a --console=plain --offline
#    McpHttpWaitsTest   tests=3  failures=0 errors=0 skipped=0 time=0.039
#    McpHttpServerTest  tests=29 failures=0 errors=0 skipped=0 time=2.054
#    McpRequestWaitsTest tests=4 failures=0 errors=0 skipped=0 time=0.002
#    T3 burst50: 200=20 503=30 p50=6ms p95=1025ms p99=1025ms max=1025ms
# 8) git diff --check（4 个 tracked 文件）: EXIT=0
# 9) java WaitClassificationRepro / Burst50Repro 50 / 100（见 §2/§3）: EXIT=0
# 证据：final-all.log、final-Mcp*Test.xml、wait-classification-after.log、burst50-after.log、burst100-after.log
```

### 环境噪声（不是本任务失败）

- 第一次 T1 后跑 `McpHttpServerTest` 回归时，同时有别的 agent 在跑 Gradle，同一 `apps/app/build/test-results/testMiuixCompatDebugUnitTest/binary` 被抢：`java.io.IOException: Unable to delete directory ... /binary ... output.bin`；无本类断言失败。按 lead 静默窗口要求暂停 Gradle，窗口结束后重跑全部通过（记录在 §1/§4）。
- 其余构建均一次通过；`git status` 里其它文件的改动都不是本任务（其它 agent 的）。

---

## 5. 未测 / 风险

1. **未上真机 / 未构建 APK**：T3 的 backlog 行为只在 Windows/JDK17 loopback 验证；Android/Linux 下 listen backlog 语义与 SYN 行为需真机复测（`Burst50Repro` 思路，50/100）。
2. **T1 半关闭语义**：客户端若在发完请求后 `shutdownOutput()`（仍读响应）→ 服务端探测会读回 EOF → 按断连处理后 interrupt waiter。只影响 `mayBlock` 命中后的 wait 类请求；常见 HTTP 客户端不半关闭，仓库现有 `exchange()` helper 会 shutdownOutput 但只发普通请求。若必须支持 wait 类请求的半关闭，需要协议层显式 cancel 字段（草稿也这么说）。
3. **T1 探测 = interrupt**：`McpTools.waitFor`/latch 类等待走 InterruptedException 正常收尾（`waitInterrupted=true`）。但若某 wait handler 吞掉 interrupt/不响应，槽位仍会被占；本轮 7 类新增 wait 工具在断连时会被 interrupt（客户端已断，响应写不回去，可接受但未真机验证）。探测线程最多 2 个 daemon，每 250ms 一次 1 字节读。
4. **T3 backlog=128 是经验值**：允许更多半开连接排队（极端滥用/内存权衡），但只在 accept 队列；worker 排队仍 16，超了仍 503。未压测 >100 并发/长时间。`floodedQueue...` 的既有 heap/时序在三次运行中稳定通过。
5. **T2 wait_busy 面扩大**：见 §3 风险（viewhost 全 action 走 wait 槽；2 槽共享）。文档 `AIjs-MCP-Guide.md:449` 只说「同步等待共用两个独立槽位」、未列工具，文字仍成立；若 Lead 希望把 7 类列进指南，属文档范围、本 subagent 未改（明确只改 MCP Kotlin 源/测试）。
6. **未做 100 并发 Gradle 单测**：新增的是 lead 指定的 `burstOf50...`；100 并发用审计 `Burst50Repro 100` 复跑验证（20 200 / 80 503 / 0 lost）。
7. 未改 `PocBridge`/Flutter（T4/T5 留给下一批）；未动 `McpService` 的 onDestroy 顺序（R4）等其它 P0-02 未验证风险。

---

## 6. 改动文件 / 提交拆分 / 回退

| 文件 | numstat | 归属 |
|---|---|---|
| `apps/app/src/main/java/com/jdkshen/aijspro/mcp/McpHttpServer.kt` | +64 / -2 | T1 + T3 |
| `apps/app/src/main/java/com/jdkshen/aijspro/mcp/McpRequestWaits.kt` | +20 / -2 | T2 |
| `apps/app/src/test/java/com/jdkshen/aijspro/mcp/McpHttpWaitsTest.kt` | +90 / -0 | T1 |
| `apps/app/src/test/java/com/jdkshen/aijspro/mcp/McpHttpServerTest.kt` | +93 / -0 | T3 |
| `apps/app/src/test/java/com/jdkshen/aijspro/mcp/McpRequestWaitsTest.kt`（新，未跟踪，132 行） | new | T2 |

- HEAD 仍 `387ad1db`；本 subagent **没有** `git add/commit/checkout/reset/push`。
- 建议按一任务一 commit 拆分：
  1. **T1**：`McpHttpWaitsTest.kt` 整文件 diff + `McpHttpServer.kt` 的 T1 hunks（`import AtomicBoolean`、`WaiterDisconnectLease` 类、`serve()` wait 分支、`WAIT_DISCONNECT_PROBE_MS` 常量）。可用 `output/stageb-fixes/fix-mcp-logs/T1.patch`（T1 时点的干净快照）。
  2. **T3**：`McpHttpServerTest.kt` 整文件 diff + `McpHttpServer.kt` 的 T3 两处：bind 行（diff hunk `@@ -84 ...`）与 `ACCEPT_BACKLOG = 128` 常量（hunk `@@ -642 ...` 的一部分）。注意 T1/T3 的常量 hunk 相邻（`ACCEPT_BACKLOG` 在 `WAIT_DISCONNECT_PROBE_MS` 前），需要用 `git add -p` 编辑或按 diff 行拆。
  3. **T2**：`McpRequestWaits.kt` 整文件 diff + 新文件 `McpRequestWaitsTest.kt`。
- 补丁快照（`output/stageb-fixes/fix-mcp-logs/`）：`T1.patch`（T1：server T1 hunks + McpHttpWaitsTest）、`T3-only.patch`（T3：server T3 hunks + McpHttpServerTest）、`T2-only.patch`（T2：McpRequestWaits + 新 McpRequestWaitsTest）；另有 `T1+T3.patch` 与最终 `final.patch`（tracked 4 文件）方便对照。
- 拆分自检：在仓库外临时目录把 `T1.patch` → `T3-only.patch` → `T2-only.patch` 依次 `git apply` 到 `git show HEAD:` 的基线副本，结果与当前工作文件逐字一致（仅 `git show` 的基线副本是 CRLF，归一化后相同）。
- 回退：每项只涉及上述源码/测试；无数据/配置/schema 迁移。`git revert <commit>` 即可；T1 若回退只影响 McpHttpServer 探测；T3 回退只是 backlog 回 16；T2 回退恢复旧 allowlist。

### 给 Lead 的集成注意

- 请优先确认 T2 的「显式名单 + background:false + 不加 timeout 一刀切」口径符合预期（这是「不一把全路由」的落地方式）；如果希望把某个 timeoutMillis UI 调用也纳进来，另开一项。
- T1/T3 都改 `McpHttpServer.kt`；commit 拆分时注意别把 T1 的 probe 带进 T3 commit（反之亦然）。
- 最终合并后建议 Lead 再跑一次全量 `:app:testMiuixCompatDebugUnitTest`（本 subagent 只跑 3 个 MCP 测试类：36 项）；共享 build 目录的并发 Gradle 冲突已复现过一次，建议串行。
