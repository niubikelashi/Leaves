# 26.4.1 生电配置迁移

`leaves.yml` 的 `settings.modify.mc-technical-survival-mode` 是旧版预设键，历史默认值 `true` 不能证明管理员授权覆盖服务器配置。此构建保留旧键；为 `true` 时启动会提示迁移，**不会**再代写下列 Paper 内存设置。改为 `false` 并重启可以消除提示。不影响独立玩法开关。

迁移前备份配置和存档。先核对服主希望的行为，再编辑对应配置并完整重启，不要批量打开旧版预设。Paper 的更新保护、包限制、容器和物品校验仍然有效。

| 原预设涉及的行为 | 26.4.1 设置位置 |
| --- | --- |
| 活塞复制、无头活塞、永久方块、末地传送、绊线钩校验 | `config/paper-global.yml` → `unsupported-settings`（逐项检查，建议保留保护） |
| 数据包限制、书籍选择器、空计分板队伍 | `config/paper-global.yml` → `packet-limiter`、`item-validation.resolve-selectors-in-books`、`scoreboards.save-empty-scoreboard-teams` |
| 玩家挤压伤害、卡住的生物重试、蜂巢释放冷却 | `config/paper-world-defaults.yml` → `collisions.allow-player-cramming-damage`、`entities.behavior.stuck-entity-poi-retry-delay`、`entities.behavior.cooldown-failed-beehive-releases` |
| 刷怪计数、箭消失的保护时间 | 同上 → `entities.spawning.count-all-mobs-for-spawning`、`entities.spawning.max-arrow-despawn-invulnerability` |
| TNT 每刻上限、漏斗满载冷却、无敌水晶修复 | 同上 → `fixes.max-tnt-per-tick`、`hopper.cooldown-when-full`、`unsupported-settings.fix-invulnerable-end-crystal-exploit` |

世界也可有自己的 `paper-world.yml` 覆盖项。刷线只需要独立的 `string-tripwire-hook-duplicate`，并要求 Paper 的 `block-updates.disable-tripwire-updates` 为 `false`；不需要为此跳过绊线钩放置校验。绊线钩本身的复制与线的复制不是同一个操作。

`settings.modify.shulker-box.stackable-shulker-boxes` 仍默认关闭。启用时只在服务端改变潜影盒可堆数，不修改网络物品组件，不接受额外标签作为堆叠上限。显式非 1 上限、具耐久或有未展开战利品表的盒子保留原规则。只有组件相同的盒子可以合并；非空盒子还需要允许相同内容堆叠。游戏容器和插件可能另有限制，建议不超过 64；关闭或调低上限前先拆堆。客户端显示和预测不等于服务端允许的数量。
