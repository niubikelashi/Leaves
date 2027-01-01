# Leaves 26.4.1 Feature Recovery Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use subagent-driven-development (recommended) or executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** 全量审计适配缺失，恢复旧玩法、接口与配套机制，验证后统一发布。

**Architecture:** 从最终生成树反查历史补丁和运行期入口。所有持久修复进入外层源码或补丁，实际服务器用同一套回环夹具做前后对照。

**Tech Stack:** Paper 26.4.1、Java 25、Gradle 9.8.0、Python 3、Git。

**Spec:** docs/superpowers/specs/2027-01-01-feature-recovery-design.md

## Global Constraints

- 基线 bec60fb；只在 Leaves264 隔离克隆工作，每文件单独提交，不整体引入 2bf25e9；不动 26.3 和云服。
- 测试仅 E:\mc\sdai 新子目录，127.0.0.1，受控停服。保留原配置、权限、存档、插件取消及认证语义。所有批次达标前不推送不发包。
- 下文 MC=leaves-server/minecraft-patches/features，Paper=leaves-server/paper-patches/features，Java=leaves-server/src/main/java/org/leavesmc/leaves。Gradle 从父目录用 powershell -NoProfile -File .\go264.ps1 '<任务>' <日志名>，重放与编译分开；每批次复查最终生成结果。

## Review Focus

1. 后置补丁反向撤销功能，表中不得按文件存在判通过。
2. 线被水流覆盖或插件取消后仍掉落，不得仅检查首次回写。
3. 命名空间别名和异步创建不得绕过权限或限制。
4. 真人同名、重启或世界卸载不得串档或残留假人。
5. 新包不影响旧配置、更新命令和掉落方块；附件须对应验证过的构建。

---

### Task 1: 审计表
- [ ] 在 tools/test_feature_audit.py 写覆盖检查：`assert len(deferred)==113`，基线有效补丁分层为 9/15/46；要求每个配置完整路径和命令/API 有归属，明确断言假人 0003→0013 为撤销而非通过。
- [ ] `python -B tools/test_feature_audit.py` 确认缺表失败。在 tools/feature_audit.py 实现 `inventory(root: Path) -> dict`；生成 docs/feature-audit-26.4.1.md，按层+路径关联旧行为、最终调用点、状态与验证入口。反射配置和同名项人工复核。
- [ ] 重跑覆盖检查，通过后逐文件提交。每个确认缺口产生一个独立回归项，按下面批次处理。

### Task 2: 绊线与末地平台
- [ ] 新建 tools/smoke_features.py 的 `run_case(jar: Path, case: str) -> None`，复用 tools/smoke_leaves.py 的缓存和启动条件，按 Done、命令反馈和游戏刻同步。`python -B tools/smoke_features.py wire` 对基线验证开启后双钩双线剪断、水冲多轮 `assert drops>2 and reattached` 失败；关闭、Paper 禁用更新、事件取消对照。另测钩自身复制和平台三模式的掉落集合。
- [ ] 先按延期 0014 生成 MC/0047-Restore-tripwire.patch；仅真实水流对照失败且证实覆盖才处理 FlowingFluid。按 0116 添加 MC/0048-Restore-end-platform.patch，保留 VANILLA_21 默认。
- [ ] `applyMinecraftPatches`、`:leaves-server:createLeavesclipJar` 分开执行，重跑 wire，记录掉落数、钩状态和平台三模式结果，逐文件提交。

### Task 3: 假人
- [ ] `python -B tools/smoke_features.py bot` 先证明命令缺失；断言实际 BotManager 返回 CraftBot、动作改变方块、挂机持续运作、移除后消失。覆盖关闭、重载、断网、并发重名与人数、常驻开关重启、卸载、真人数据隔离、权限及插件取消。
- [ ] 按 53b6dba 与本地 2bf25e9 对照恢复 Java/bot/BotList.java、ServerBot.java、BotCommand.java 及其动作、Java/entity/bot/CraftBot.java、CraftBotManager.java 等依赖；Java/LeavesConfig.java 只注册一次，保留 update，bukkit.command.bot 默认 OP，控制台可用，显式授权可用，禁用不自动加载。
- [ ] Paper/0016-Restore-bot-mapping.patch 恢复 getBotManager 与实体映射；MC/0049-Restore-bot-lifecycle.patch 接玩家列表、真人过滤、区块和 tick、存取及关服清理。分别重放、打包，等待异步创建完成再验证 bot，逐文件提交。

### Task 4: 其余功能按审计表逐项循环
- [ ] 对 docs/feature-audit-26.4.1.md 每个缺失/部分项先记录确切路径、历史入口、目标签名和验收断言；依次处理玩法与红石、协议与录像、存储和性能。每项在 tools/smoke_features.py 加独立 case 或在 leaves-server/src/test/java/org/leavesmc/leaves 下加对应类的真实入口测试，先见旧包失败。
- [ ] 对照表内路径修复最小源码或追加对应层补丁。铜灯/合成器按刻测，交易与漏斗核对物品和次数，协议核对实际收发，录像验证产物可读，存储做副本往返，优化比较相同负载的行为。逐项重放、绿测、记证据和提交。不兼容或风险项前置报告，不降低保护。

### Task 5: 发布门槛
- [ ] 全表复核无未裁决项，独立复审 `git diff bec60fb..HEAD`。分层重放并运行 `:leaves-api:test :leaves-server:test --continue`，逐项对照设计中的三个既有失败，不容许新增回归。
- [ ] 构建 `:leaves-api:jar :leaves-server:jar :leaves-server:createBundlerJar :leaves-server:createLeavesclipJar`；以最终同一 SHA-256 运行 `python -B tools/smoke_features.py all` 和 `python -B tools/smoke_leaves.py E:\mc\sdai --accept-eula`，核对掉落方块、配置重启与更新；运行 tools/test_update.py。验证未通过暂停发布。
- [ ] 核实远端仍为预计基线后推送 compat/26.4.1，查 Actions，按最新提交生成校验清单，先核验新附件再切换预发布 503960356，校验公开下载和旧版更新识别，不部署云端。
