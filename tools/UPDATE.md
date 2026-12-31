# Ubuntu /mc：Leaves 26.4.1 更新与恢复

需要 Bash、Python 3.9+ 标准库、Java 25、本地文件系统和同一服务账户。仅适用于 `niubikelashi/Leaves` 同游戏版本，含预发布。请勿以 root 运行游戏。限制 `/mc` 和 `.leaves-update` 的写入权限，使用可信插件；摘要只防下载损坏，不防仓库或本机被篡改。切勿在多个主机共享目录使用。

## 首次从 8253dbd 安装

1. 在控制台执行 `stop`，确认旧进程退出并暂停面板自动拉起。备份世界、旧脚本、配置与核心。旧的启动方式不持锁，不要与新脚本混用。
2. 取本次发布的 `run.sh`、`update.sh`、`update.py` 和 `SHA256SUMS.txt`，先在单独目录验明来源与摘要。检查清单中三项均输出 OK；如还有其它附件，可使用 `sha256sum -c --ignore-missing SHA256SUMS.txt`。确认脚本为 LF，复制三个脚本到 `/mc`。`run.sh` 默认使用 `/mc/jdk/jdk-25.0.5.0.3/bin/java -Xms4G -Xmx6G`，若路径不同先调整 `update.py` 的 Java 路径。
3. 在 `/mc` 核对原有核心确为 8253dbd（SHA-256 `51c5586fef3f31d4f1e9bb26e939fa0c7173fc7c7ca0f099ded19147cc61ad3a`），仅在必要时手工改名为下方固定名。不要把补丁包、Bundler、Server 或 API 当成启动核心。

```bash
cd /mc
sha256sum leaves-leavesclip-26.4.1-R0.1-SNAPSHOT.jar
chmod +x update.sh run.sh
./update.sh check
./update.sh stage
./run.sh
```

脚本已内置该旧包的摘要与完整提交对应关系。其他未登记的核心必须自行按可信发布清单核对后，使用 `./update.sh stage --current 完整40位小写提交号` 引导；不从文件名猜测。面板后续仅使用 `/mc/run.sh`。更换可信仓库时请在 `leaves.yml` 的 `settings.update.repository` 和脚本命令中同时指定同一来源（例如 `./run.sh --repository owner/name`），此参数也适用于更新和回滚。

## 之后

- 游戏管理员 `/leaves update check` 检查，`/leaves update` 下载；控制台不加斜杠。默认启动异步检查，不强制下载或停服。独立终端 `./update.sh` 等同于 `stage`，主动访问 GitHub，不读取游戏内开关。网络异常、速率限制、提交分叉或校验失败时请保留现有包。
- 正常停服后 `./run.sh` 离线复核并原子替换，再启动。也可停服后手工 `./update.sh apply`。启动遇到无效暂存会报告并尽可能隔离为 `rejected.json`，请重新暂存。锁冲突请等另一操作完成再试，不删除锁文件。至少保留两份核心大小的空余空间。
- 新版启动异常：停服后 `./update.sh rollback`，再 `./run.sh`。仅恢复上一份核心，不恢复世界。回滚会清除待更新标记，阻止自动重装相同提交；手动 `stage` 或手动更新命令可明确重试。请保留 `.leaves-update`，不要用其它方式同时替换核心。脚本自身不随核心自动更新。

Linux 验证（源码仓库根目录）：`bash -n tools/run.sh && bash -n tools/update.sh && python3 -m unittest discover -s tools -p test_update.py -v`。测试只使用临时目录和模拟网络数据，不访问线上服务器。
