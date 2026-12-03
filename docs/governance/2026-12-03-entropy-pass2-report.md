# TSLmod 二期熵减验收 · 2026-12-03

`refactor/entropy-pass2-20261203`，基线 `fa0f745` → 代码提交 `054860c`。按 `git diff --numstat` 统计：实现与构建/核验脚本 +71/−73，测试 +52/−51；不含本报告合计 **+123/−124，净减 1 行**；含报告则为 +140/−124，净增 16 行。

## 改了什么
- 配置：缩短 JSON 类型和正整数判断；保留 `save` 的覆盖语义、首次 `CREATE_NEW`、创建冲突后重读一次。客户端只单列启动时加载配置的一步，不变更 Fabric 入口、配置 getter 或日志顺序。
- 构建：JDK、Java 目标和 JUnit 依赖集中到版本构建脚本，去掉被版本矩阵覆盖的 Java 25 默认值和未使用的 Kotlin 测试依赖。YuiRoad 候选改为有序列表，本地或缓存命中即返回；不改下载超时、临时文件校验和原子移动。
- 核验：嵌入包名与清单检查复用同一 YuiRoad 版本串；未声明包按文件集差集检查。`settings.gradle.kts` 已从同一 TSV 注册目标，未再封装；客户端没有网络层可合并。

## 验收结果
- JDK `25.0.4.1`：`./gradlew build --rerun-tasks --no-build-cache --no-daemon` 实际执行 47 项任务；随后 `./gradlew build --no-daemon` 通过。`1.21.11` 入口 class 为 Java 21，`26.1.2`、`26.2`、`26.3` 为 Java 25。四版 JUnit 各 7 项，**28/28 通过，无跳过**。
- 配置用例覆盖并发首读、悬空链接触发创建冲突、覆盖旧文件、坏 UTF-8/无效版本不回写，以及客户端读到非默认配置后遇 I/O 错误时重置状态。
- Python `3.15.2`：`python3 -m unittest discover -s tools -v` **9/9 通过**。新增边界含截断 class 头、版本上下限、同名文件/目录、盘符路径和仅含目录的 protocol。
- `python3 tools/verify_jars.py "$(./gradlew -q printVersion)" 2.0.1 /Users/yui/Workspace/YuiRoad`：**4/4 通过**。各版嵌入的 YuiRoad 与上游原件逐字节一致，外层入口/依赖、两层嵌套声明及 protocol 完整性通过。
- 隔离临时 Git 仓库验证 `printVersion`：无 tag、正式 tag、预发布 tag 返回预期版本；错版和多 tag 均被拒绝。未改工作仓库的 tag。

未核验游戏内启动、远端 CI 和冷缓存 Release 下载。未手改 Stonecutter 生成源码、未部署、未向 `~/Share/` 拷包、未推送。
