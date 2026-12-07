# TSLmod 维护约定

这是 TSL 官方 **Fabric 客户端主模组**。`0.1.0` 只负责启动、轻量配置和内置 YuiRoad，不承载服务端逻辑。不要复制 YuiRoad 源码、拆包合并类或手写 `fabric.mod.json` 的 `jars` 数组。

## 构建与验证

- 在 `mod/src/` 编辑共用源码：`main` 放清单和配置，`client` 放 Fabric 入口，`test` 放 JUnit 5 测试。不要编辑 `mod/versions/` 下的生成文件。
- `gradle/minecraft-targets.tsv` 是版本清单，每行以制表符分隔 MC 版本、Java 目标和 Fabric API 版本，供 Stonecutter 注册、编译、CI 和成品核验共用。Stonecutter 活动版与 `vcsVersion` 均为 `26.3`。
- 根目录 `gradle.properties` 管理版本。`./gradlew -q printVersion` 打印有效版本：HEAD 有 `v*` tag 时只允许一个、且必须匹配项目版本或其预发布版本；不匹配直接失败。

```bash
export JAVA_HOME=/opt/homebrew/opt/openjdk@25/libexec/openjdk.jdk/Contents/Home
export PATH="$JAVA_HOME/bin:$PATH"
./gradlew build --no-daemon
# Python 3.11+；不依赖真实 jar 或 JDK 的回归测试
python3 -m unittest discover -s tools -v
# 最后一个参数为存放四个原件的 YuiRoad 仓库
python3 tools/verify_jars.py "$(./gradlew -q printVersion)" 2.0.2 /path/to/YuiRoad
```

根 `build` 会跑四版单测并产出 `mod/versions/<mc>/build/libs/TSLmod-<版本>-<mc>.jar`。CI 需要仓库 Actions secret `YUIROAD_READ_TOKEN`（仅授予私有 `Cherry7593/YuiRoad` 的 Contents 只读权限，默认 `GITHUB_TOKEN` 不能跨私库检出）。完整 CI 仅适用于能获得该 secret 的受信任分支或同仓 PR；不要向 fork PR 提供令牌。CI 在隔离的同级目录检出对应 `v<yuiroadVersion>` tag 并构建四个上游包，然后执行相同的构建与核验。

## YuiRoad Jar-in-Jar

对每个 MC 版本，令 `name=yuiroad-fabric-<yuiroadVersion>+mc<mc>.jar`、`rel=mod/versions/<mc>/build/libs/<name>`。按顺序取第一个存在的文件；相对路径均以 TSLmod 仓库根目录为准：

1. `-PyuiroadJarDir=<dir>`：先 `<dir>/<name>`，再 `<dir>/<rel>`。
2. `-PyuiroadRepo=<dir>`：`<dir>/<rel>`。
3. `../YuiRoad/<rel>`，再 `../../YuiRoad/<rel>`（兼容独立 worktree）。
4. `build/yuiroad-cache/<name>`；若无缓存，从 `Cherry7593/YuiRoad` 的 GitHub Release `v<yuiroadVersion>` 下载该文件。`--offline` 不下载。

Loom 1.19.1 无法 `include(files(...))` 一个没有模块坐标的文件。这里给**选中的原文件**声明一个带 `moe.yui.road:yuiroad-fabric` 坐标的 Gradle 变体，再走 Loom 原生 `include`；关闭重压缩，不改上游元数据。Fabric Loader 根据模组 ID 和依赖约束统一解析独立安装与嵌套的 YuiRoad，并递归发现它声明的 `protocol`。核验脚本比对上游原件与嵌入字节，并检查两层声明。

## `~/Share` 测试包交付

需要交付本机测试包时，先构建并核验目标 MC 的成品，再将 `build/libs` 内对应的正式 jar **保留完整文件名（`TSLmod-<版本>-<mc>.jar`）**复制到 `~/Share/`。四版同时交付时分别列出，不混用、不发开发包或源码包。交付时注明来自哪个提交、支持的 MC、依赖及是否已进游戏实测；构建通过不等于实机验收。
