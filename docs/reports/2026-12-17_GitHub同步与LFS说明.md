# 2026-12-17 GitHub 同步与 LFS 说明

- 结果：`main` 已推送到 GitHub（`git@github.com:Jdkshen/ai.js-pro.git`），远端原来在 `18202daf`（dev-1730 快照）。
- 远端现在的同步快照：`500e999eaf9acc2ac3882ec1204033a10393bf33` — `Sync AI.js Pro source for dev-1806 (T01 / T04–T08 / FW-01–03)`；其树 `c7f755b247b72cc1a9bc5d6742aa2937ad7fc662` 与本地 `f4cc77fd`（dev-1806 报告提交）**逐字节一致**，parent 是 `18202daf`（快进推送）。
- 本次推送到远端的范围：dev-1804 T01、dev-1805 DP 第二轮 T04/T06/T07/T08、dev-1806 FW-01/FW-02/FW-03 及其报告/交接；全部源码/测试/文档。

## 为什么是快照提交而不是 26 个细分提交

- 本地 `18202daf..f4cc77fd` 有 26 个提交。直接 `git push origin main` 被 GitHub pre-receive 以 **GH008: 2 个未知 LFS 对象** 拒绝：
  - `717ed3878aa2a533414470cbe703d506827ec2b5ae0311b301b3c50c0343ffa1` — 旧 `apps/app/src/main/assets/template.apk`（19,826,928 B）
  - `5428fff55d21b3edd7d45b1e55feba5d5ca48bebd883fbd355b0ef200830c34b` — 旧 `plugins/apkbuilder-plugin/src/main/assets/template.apk`（85,796,548 B）
- 这两个旧 template 只出现在 dev-1777 前后的未推中间提交（如 `e2e1e113`），随后 `27577651`（dev-1778–1802）已换成当前 template（`7ac760baba…` / `e9f68b276e…`）。本地 LFS 对象库曾被重建，缺失这两个旧对象；本地全盘精确 size 扫描（81 万文件）、旧 APK/ZIP 内嵌 `template.apk` 扫描均未找到，GitHub LFS 按对象/按提交 fetch 返回 404，无法补传。
- 处理：保留 26 个本地提交（本地分支 `backup/pre-github-squash`，标签 `backup-dev-1806-pre-github`，均指向 `f4cc77fd`；未推送），在 `18202daf` 之上创建单提交快照 `500e999e`（tree = `f4cc77fd` 的树），`git push origin main` 成功；推送时 LFS 上传 8/8（167 MB）。该快照只引用 HEAD 的 LFS 对象，**已逐一校验本地对象库存在**（当前跟踪的 46 个 LFS 文件 0 缺失）。
- 影响：当前远端 `main` 的源码/测试/文档与 `f4cc77fd` 完全一致，可正常 clone/checkout；但远端不再包含 26 个细分提交，且 dev-1778 之前旧历史的两个 template 指针缺 LFS 对象（这些旧提交未推送，远端历史从 `18202daf` 快照直接到 `500e999e`，无悬空指针）。
- 若以后要从另一台机器/备份找回这两个旧 template 并想推 26 个细分历史：可把对象放进 LFS 对象库后 push 本地 `backup/pre-github-squash` 分支（或对照 GitHub）；目前不可恢复。
- 说明：仓库内既往报告中的提交号（如 `92fa39ab`、`da0148e2`、`a639e3b9`、`f4cc77fd`）是快照前的本地提交，仍可在本地 `backup/pre-github-squash` 查到；远端对应内容即快照 `500e999e` 的树。
