# COMPAT_STATE — Leaves 1.21.9 compat 分支状态记录

本文件记录 compat/1.21.9 的适配裁决与证据链。上游 Leaves 官方没有 1.21.9 分支（master `a8bb2728c` 停在 `mcVersion=1.21.11`），所以本分支的补丁层是自研适配结果，逐条改动都有落点证据。

## 基线与工具链

| 项目 | 值 |
| --- | --- |
| 分支 | `compat/1.21.9`（不合并 master） |
| 上游 Paper 基线 | `paperRef = 6950f05d115d196f98aa9a81c90ac06630593403` |
| 坐标 | `group=org.leavesmc.leaves`、`version=1.21.9-R0.1-SNAPSHOT`、`mcVersion=1.21.9`、`preVersion=true` |
| patcher 插件 | `org.leavesmc.leavesweight.patcher` `2.0.0-20250422.125601-5`（与上游 pin 的 paperweight 版本线一致，见记错本 E055；本地镜像在 `plugin-pin/`，校验脚本 `tools/verify_plugin_pin.py`） |
| Gradle wrapper | 8.14.2 |
| JDK | `E:\mc\mckf\jdk21`（`JavaLanguageVersion.of(21)`、`options.release = 21`） |
| Spigot 层 | BuildData commit `42d18d4c4653ffc549778dbe223f6994a031d69e`、`packageVersion` / `LEGACY_CB_VERSION` = `v1_21_R6`，靠 `leaves-server/build.gradle.kts.patch` + `leaves-server/paper-patches/features/0017-Spigot-package-version-for-1.21.9.patch` 落地（生成物不能直接改，见记错本） |
| 补丁层计数 | `leaves-server/minecraft-patches/features` 142、`leaves-server/paper-patches/features` 17、`leaves-api/paper-patches/features` 9 |

## 流水线口径（唯一允许的跑法）

按模块单独调用 gradle，每个任务一次进程，禁止 `rebuild*` 与 `applyAllPatchesSequentially`（记错本 E044/E046）：

1. `resetPatchTaskStatus applyMinecraftPatches`
2. `resetPatchTaskStatus applyPaperServerPatches`
3. `resetPatchTaskStatus applyPaperApiPatches`
4. `tools/verify_trees.py 1.21.9 <log>`（三个嵌套仓库 tree 对比 `tools/expected_trees.json`）
5. `:leaves-api:jar :leaves-server:jar :leaves-server:createMojmapBundlerJar :leaves-server:createMojmapLeavesclipJar`（1.21.x 用 mojmap 任务名，由生成 build 补丁探测，不靠版本号猜）

第 4 步必须在第 5 步**之前**跑：jar/bundler/leavesclip 任务结束后 paperweight 会丢弃 `leaves-server/src/spigot` 与 `leaves-api/src/main` 的生成工作树（实测第 33 轮产物跑完后 spigot 目录已不存在、api/src/main 只剩外层仓库跟踪的 52 个 Leaves 专属文件，只有 `leaves-server/src/minecraft/java` 保留带工作树的嵌套 repo）。因此 paper-server 与 paper-api 两层的语义核查不能靠「重放树源码 grep」，要用补丁文本 + jar 条目 + `javap` 作证据；只有 mc 层可以直接在工作树里查符号。

嵌套仓库期望 tree（第 32 轮回补后）：

- `leaves-server/src/minecraft/java` = `67e48845fe53816f958a0eda90c7c5e7f4ad9711`（第 31 轮为 `0934e3518b3f63a7e03a9d1a5d7b21c309828fac`，回补语义后变化是有意变更）
- `paper-server` = `099790fdbbf789de6698d652df0ecc1dc1164690`
- `paper-api` = `e28d52aaf9c09a732b9caa4ee947c3c3cd138ca1` → 权威值以 `tools/expected_trees.json` 为准

## 第 32 轮：回补第 31 轮的两处语义债

第 31 轮笔记 `E:\mc\leaves-work\round31-port-1219.txt` §C 记了两条「未接回（语义债，非静默丢失）」。本轮把它们接回 1.21.9 API，生成器 `E:\mc\leaves-work\tools\backfill_1219.py`（用重放层里的 `git show <补丁commit>^:<path>` 取「补丁应用前」的真实文件内容作为 old 侧，再用 `git diff --no-index` 生成 hunk，hunk 头声明计数逐条校验，不落临时 `.strip()`）。

### 1. `0038-Catch-update-suppression-crash.patch` — 新增 PacketProcessor 落点

1.21.8 的落点在 `net/minecraft/network/protocol/PacketUtils.java`（在 `packet.handle(processor)` 后捕获 `UpdateSuppressionException` 并打 `LeavesLogger`）。1.21.9 的 `PacketUtils.java` 只剩 49 行、不含 packet 处理循环；真正的等价落点是 `PacketProcessor` 的 `record ListenerAndPacket<T extends PacketListener>(T listener, Packet<T> packet)` 里的 `handle()`。

新增段（插在 `net/minecraft/server/MinecraftServer.java` 段之前，保持 git diff 的字母序）：

```
diff --git a/net/minecraft/network/PacketProcessor.java b/net/minecraft/network/PacketProcessor.java
@@ -70,6 +70,10 @@ public class PacketProcessor implements AutoCloseable {
```

在 `this.packet.handle(this.listener);` 之后、`catch (Exception var3)` 之前插入：

```java
                // Leaves start - update suppression crash fix
                } catch (org.leavesmc.leaves.util.UpdateSuppressionException exception) {
                    org.leavesmc.leaves.LeavesLogger.LOGGER.info(exception.getMessage());
                // Leaves end - update suppression crash fix
```

语义与 1.21.8 一致：主线程 packet handler 抛出的抑制异常被记录而非崩服；其后 `ReportedException`/`OutOfMemoryError` 与 `listener.onPacketError(...)` 分支保持不变。基线补丁里第二行注释原样写作 `// Leaves start`，这里修正为 `end`（只影响注释文本）。

### 2. `0059-Faster-chunk-serialization.patch` — PalettedContainer pack/count 快速路径接回

第 29 轮 `SKIP_HUNKS` 丢掉了 hunk#2（pack 快速路径）与 hunk#3（count 快速路径），只留下 hunk#1（`CACHED_ARRAY_4096/64` + `asOptional` + `getOrCreate`），所以 Lithium hash palette 序列化优化在 1.21.9 处于休眠。本轮按 1.21.9 API 重锚两个 hunk，对照上游 Leaves 1.21.11 的同一补丁（`Leaves-1.21.11/leaves-server/minecraft-patches/features/0059-…patch`）保持语义一致：

- `pack(Strategy<T> strategy)`（1.21.9 已无 `IdMap` 参数）；
- 位宽计算用 `strategy.getConfigurationForPaletteSize(size).bitsInStorage()`（1.21.9 的 `Strategy` 没有 `calculateBitsForSerialization`），条目数用 `strategy.entryCount()`；
- `storage.compact(palette, compactedPalette, array)` 保持本层 `BitStorage` hunk 已落地的三参数形态（上游 1.21.11 是四参数带 resize handler，本层 `SimpleBitStorage.compact` 内部已用 `PaletteResize.noResizeExpected()`）；
- 返回 `new PalettedContainerRO.PackedData<>(elements, data)`，与上游一致（`bitsPerEntry` 保持 `-1`，由 `unpack` 自行计算）；
- count 快速路径按上游结构：关闭开关时走 Vanilla 原逻辑并 `return`，`len > 4096` 走 VanillaCopy 段（该段末尾无 return 属上游原样行为，不擅自修正），其余用 `this.data.palette()` / `this.data.storage()` 访问器。

注释标记沿用本层已有的 `Gale - Lithium` 命名（上游 1.21.11 改成了 `Leaf - Lithium`，这里不改注释语义标记）。

### 本轮证据

- `resetPatchTaskStatus applyMinecraftPatches` → `1.21.9-round32b-apply-mc.log`：`BUILD SUCCESSFUL`（补丁层干净重放，142 个补丁全部 `git am` 成功，无 defer）。
- `verify_trees.py` → `1.21.9-verify-trees-round32b.txt`：mc tree `67e48845…`（期望已更新），ps/api tree 与期望一致。
- 落地确认：`PacketProcessor.java:74-75` 含 `UpdateSuppressionException` 捕获 + `LeavesLogger`；`PalettedContainer.java:360` 起为 pack 快速路径，`:482` 起为 count 快速路径。
- `:leaves-api:jar :leaves-server:jar` → `1.21.9-round32b-jar.log`：`BUILD SUCCESSFUL`；bundler / leavesclip 见 `1.21.9-round32b-bundler.log`、`1.21.9-round32b-leavesclip.log`。

## 已落地核查过的一条（不是债）

`0038` 的 `ShulkerBoxBlock` hunk 在 1.21.9 已落地：`net/minecraft/world/level/block/ShulkerBoxBlock.java:205-206` 含 `throw new org.leavesmc.leaves.util.UpdateSuppressionException(pos, this)`，且 hunk 已按 1.21.9 签名 `getAnalogOutputSignal(BlockState, Level, BlockPos, Direction)` 重锚。第 31 轮笔记把它记成 deferred 是记录错误，本轮更正。

## 尚未逐项核查的候选语义债（待后续轮次评估，未静默丢弃）

下列条目来自跨版本搬运清单，在 1.21.9 上还没有逐条落点核查记录；下一轮按同样口径（先确认目标版本是否已有等价实现，记错本 E063）评估：

- api `0001-Delete-Timings`（待用 jar 条目 + javap 证据核查，重放树在 build 后已被丢弃）
- paper-server compat 0013 / 0014（同上，用补丁文本 + jar 证据）
- 库类：bot / lithium / replay / photographer / HopperCounter / WoolUtils / ReturnPortalManager / AsyncKeepaliveManager / command-bot
- REI `MapCloningRecipe` / `TippedArrowRecipe`、`LinearRegionFile` stub、Technical Survival Mode authlib
- `FertilizableCoral`、`LootTableMineableCollector`、`vanillaHopper`、CraftPlayer Pose API
- 1.21.8-only 的 paper-server 语义（Build changes、Delete Timings、Replay Mod API、SculkCatalyst exp skip）被 26.2 变体替换的情况，需在独立 deferred 目录记录，不能算作 1.21.9 已适配

已核查落地（不是债）：mc `0008-Dont-respond-ping-before-start-fully` → `net/minecraft/server/network/ServerStatusPacketListenerImpl.java:40-45` 含 `// Leaves start - dont respond it before start full` 块。

## 可复现与发布口径

- 逐条目 CRC 聚合（`tools/crc_entries.py`，排除 `META-INF/MANIFEST.MF`）；api / server 要求聚合完全相同，唯一不可复现来源是 MANIFEST 的 `Build-Time` / `Implementation-Vendor`。
- bundler / leavesclip 允许派生条目差异（`META-INF/versions.list`、内嵌 jar、bsdiff `.patch`、`META-INF/patches.list`）；与已发布产物复核需 `-Pgroup=Leaves`（记错本 E053）。
- 产物必须在最终 commit 之后重建：manifest 内嵌 `Git-Branch` / `Git-Commit` 要与 tag 指向的 commit 一致（`tools/dump_manifest.py` 读取）。
- Release 只新增 asset，不删除/覆盖既有 asset 与 Release；tag `leaves-1.21.9-compat`，`target_commitish=compat/1.21.9`。
