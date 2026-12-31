# Leaves GitHub 更新 Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use subagent-driven-development (recommended) or executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** 修复首次生成配置并从 niubikelashi/Leaves 安全更新同版核心。

**Architecture:** Java 命令与独立 Python 3 脚本共用暂存协议，Linux 启动入口独占运行锁，停服后离线应用。现有官方定时器退出更新路径。

**Tech Stack:** Java 25、Gradle、GitHub REST、Ubuntu Bash/Python 3、Windows 本地实服。

**Spec:** docs/superpowers/specs/2026-12-31-github-update-design.md

## Global Constraints

- 仅 compat/26.4.1，逐文件提交，先验证后推送。默认启动异步检查、允许预发布、不自动下载、不强制停服。保持认证、插件、世界与 Forge 不变。
- 已获 EULA 同意。仅在 E:\mc\sdai 本地实启，绑定 127.0.0.1 空闲端口，测试结束 stop。Ubuntu /mc 保留 Java 25、4G/6G 及 leaves-leavesclip-26.4.1-R0.1-SNAPSHOT.jar。

## Review Focus

- 重启和重载不重置配置或重复注册命令。
- 旧标签、分叉、跨版、同版不误升级。
- 暂存后原包或候选包变化时拒绝替换。
- 并发下载和双启动不覆盖运行中的核心。
- 回滚后不自动装回被拒绝提交。

---

### Task 1: 启动配置

**Files:** leaves-server/minecraft-patches/features/0046-Initialize-Leaves-config.patch、leaves-server/src/main/java/org/leavesmc/leaves/LeavesConfig.java；测试 tools/smoke_leaves.py。

- [ ] 写 `test_restart`：`assert config.is_file()`；修改 `settings.update.check-on-startup=false` 后重启断言保持，命令仅注册一次。先以 8253dbd 运行 `python tools/smoke_leaves.py E:\mc\sdai` 记录缺失。
- [ ] 在 DedicatedServer 命令可注册且配置消费者启动前调用 `LeavesConfig.init(File)` 一次，读取 leaves-settings；增加 settings.update 的 enabled、repository、allow-prerelease、check-on-startup、auto-download；禁用旧定时器。
- [ ] 用工作区 go264.ps1 单独执行 applyMinecraftPatches，另一次 :leaves-server:createLeavesclipJar，重跑 smoke；通过后按文件提交。

### Task 2: 命令与候选包

**Files:** 上述 Java 包下 util/LeavesUpdateHelper.java、util/GitHubRelease.java、command/leaves/subcommands/UpdateCommand.java；leaves-server/src/test/java/org/leavesmc/leaves/util/GitHubReleaseTest.java。

- [ ] `testSelection` 断言仅接受 26.4.1 非草稿、允许的预发布、GitHub compare 为 ahead 的后继；`testFailure` 断言超时、摘要重复、分叉、同版、回滚屏蔽均不自动暂存。用 `:leaves-server:test --tests '*GitHubReleaseTest'` 确认旧版失败。
- [ ] 实现 `LeavesUpdateHelper.init()`、`request(boolean checkOnly, Consumer<String> report)`；管理员/控制台命令，异步 HTTPS 分页选包、限制大小/超时、中文进度。读取真实运行提交，拒绝未知版本；不远程执行脚本。
- [ ] 共享 `.leaves-update/`：Java FileChannel.tryLock 与 Python lockf 协调 stage.lock，原子发布 candidate.jar 后最后写 pending.json（repository, minecraft, current, target, currentSha256, sha256，均字符串，完整提交号）；blocked.txt 存回滚目标。重跑测试，验证权限和断网仍可启动，逐文件提交。

### Task 3: Ubuntu 应用与回滚

**Files:** tools/update.sh、tools/update.py、tools/run.sh、tools/test_update.py、tools/UPDATE.md。

- [ ] `python -m unittest discover -s tools -p test_update.py`：先确认缺实现失败。`test_mutation`、`test_lock` 断言失败原包不变；`test_rollback` 断言恢复原摘要、清除标记并阻止自动重装；覆盖 Java 生成的暂存、独立下载和断网安装。
- [ ] `update.sh [check|stage|apply|rollback]` 调用同目录 Python 3，默认 stage，支持 --current 和 --repository；与 Task 2 一致。run.sh 持有独立 flock 运行锁至 Java 退出，应用与回滚也必须持锁；复核双摘要、版本和来源，备份后同盘 os.replace，失败保留可用旧包。记录安装、重试和恢复步骤。
- [ ] Linux 环境验证 Bash 语法、真实锁竞争和往返替换，重跑单测，逐文件提交。无法运行 Linux 时明确报告，不能将模拟当实测。

### Task 4: 集成与发布

**Files:** tools/smoke_leaves.py；工作区 check492.ps1、replace264.py（旧发布工具只能参考，原父提交及附件数量假设已失效）。

- [ ] 对照旧版记录失败，重放补丁，分别构建 API、Server、Bundler、Leavesclip，复测实体字节码、全量测试与基线差异。实服到 Done，执行 leaves update check、暂存、stop、重启，检查配置和日志；无后继时用隔离夹具验证下载。
- [ ] 审查差异，关键验收通过才推送，核查 Actions。先上传核验四包、脚本、说明和 SHA256SUMS.txt，再切换同一预发布标签，移除已替换附件，核对公开下载及提交号。报告真实测试范围与首次部署步骤。
