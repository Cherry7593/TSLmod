# TSLmod 维护约定

这是 TSL 官方 **Fabric 客户端主模组**，统一承载 TSL 客户端功能扩展并 Jar-in-Jar 内置 YuiRoad 与 YuiMorph，不承载服务端逻辑。不要复制上游源码、拆包合并类或手写 `fabric.mod.json` 的 `jars` 数组。

## 模块架构与新功能接入规范

为了防止多模块并行开发互相缠绕，所有自研功能必须按同一套边界组织：

1. **纯逻辑与客户端分离**：
   - 协议编解码、状态机、纯布局/几何计算放 `mod/src/main/kotlin/cn/zenoxs/tslmod/<模块>/`（不引用 Minecraft 客户端类，必须可由 JUnit 5 直接测通）。
   - Minecraft 渲染、网络注册、界面与事件监听放 `mod/src/client/kotlin/cn/zenoxs/tslmod/client/<模块>/`。
   - 单元测试放 `mod/src/test/kotlin/cn/zenoxs/tslmod/<模块>/`。
   - `cn.zenoxs.tslmod.client` 根目录只放共享核心（`TslModClient`、`TslClientModule`），禁止把具体模块类平铺在根目录。
2. **统一模块注册入口**：每个功能在 `client/<模块>/` 提供一个实现 `TslClientModule` 的 `<模块>Module` 单例，只在 `TslModClient.modules` 里登记一行，不要把零散 `install()` 堆进 `onInitializeClient()`。
3. **模块化配置**：新模块需要持久化客户端配置时，在 `TslModConfig` 下新增独立的 `<模块>Config` 子对象（读取必须向下兼容旧 `tslmod.json`，且读取永不自动改写文件），不要再往顶层平铺散键。
4. **独立 Mixin 清单**：需要 Mixin 的模块使用独立的 `mod/src/client/resources/tslmod.<模块>.mixins.json` 与 `cn.zenoxs.tslmod.client.mixin.<模块>` 包，互不干扰。
5. **版本与分支出口**：
   - `main` 始终对应官网当前稳定发布线；正在测服验收的新模块放独立特性分支（如 `feat/<模块>`），切分支和打测试包前必须先追平最新 `main`（确保内置 `yuiroadVersion` 不落后于线上版）。
   - 未经测服验收的功能不得合入 `main` 也不上架官网；合并后统一升版本号发官网。

## 构建与验证

- 在 `mod/src/` 编辑共用源码：`main` 放清单、配置与纯逻辑，`client` 放 Fabric 客户端入口与渲染，`test` 放 JUnit 5 测试。不要编辑 `mod/versions/` 下的生成文件。
- `gradle/minecraft-targets.tsv` 是版本清单，每行以制表符分隔 MC 版本、Java 目标和 Fabric API 版本，供 Stonecutter 注册、编译、CI 和成品核验共用。Stonecutter 活动版与 `vcsVersion` 均为 `26.3`。
- 根目录 `gradle.properties` 管理版本。`./gradlew -q printVersion` 打印有效版本：HEAD 有 `v*` tag 时只允许一个、且必须匹配项目版本或其预发布版本；不匹配直接失败。

```bash
export JAVA_HOME=/opt/homebrew/opt/openjdk@25/libexec/openjdk.jdk/Contents/Home
export PATH="$JAVA_HOME/bin:$PATH"
./gradlew build --no-daemon
# Python 3.11+；不依赖真实 jar 或 JDK 的回归测试
python3 -m unittest discover -s tools -v
# 默认按 gradle/bundled-mods.tsv 从上级目录查找各上游仓库；也可用 --repo id=path 单独覆盖
python3 tools/verify_jars.py "$(./gradlew -q printVersion)" ..
```

根 `build` 会跑四版单测并产出 `mod/versions/<mc>/build/libs/TSLmod-<版本>-<mc>.jar`。CI 需要仓库 Actions secret `YUIROAD_READ_TOKEN`（仅授予私有 `Cherry7593/YuiRoad` 的 Contents 只读权限，默认 `GITHUB_TOKEN` 不能跨私库检出）。完整 CI 仅适用于能获得该 secret 的受信任分支或同仓 PR；不要向 fork PR 提供令牌。CI 在隔离的同级目录检出对应 `v<yuiroadVersion>` tag 并构建四个上游包，然后执行相同的构建与核验。

## 上游 Mod Jar-in-Jar 清单（`gradle/bundled-mods.tsv`）

所有内嵌上游客户端 Mod 统一登记在 `gradle/bundled-mods.tsv`（制表符分隔：`id`、`repo`、`version`、`group`、`artifact`、`mc_prefix`、`mc_dep_mode`、`token_secret`），供 Gradle 构建、`tools/verify_jars.py` 与 CI 共用。新增公开仓上游 Mod 或升级版本时，通常只需修改这一张清单。

对清单中每个 Mod 与每个 MC 版本，令 `name=<artifact>-<version>+<mc_prefix><mc>.jar`、`rel=mod/versions/<mc>/build/libs/<name>`、`repoName=<repo 斜杠后部分>`。按顺序取第一个存在的文件；相对路径均以 TSLmod 仓库根目录为准：

1. `-P<id>JarDir=<dir>`：先 `<dir>/<name>`，再 `<dir>/<rel>`。
2. `-P<id>Repo=<dir>`：`<dir>/<rel>`。
3. `../<repoName>/<rel>`，再 `../../<repoName>/<rel>`（兼容独立 worktree）。
4. `build/<id>-cache/<name>`；若无缓存，从 `<repo>` 的 GitHub Release `v<version>` 下载该文件。`--offline` 不下载。

Loom 1.19.1 无法 `include(files(...))` 一个没有模块坐标的文件。这里给**选中的原文件**分别声明带 `moe.yui.road:yuiroad-fabric` 与 `moe.yui.morph:yuimorph-fabric` 坐标的 Gradle 变体，再走 Loom 原生 `include`；关闭重压缩，不改上游元数据。Fabric Loader 根据模组 ID 和依赖约束统一解析独立安装与嵌套的上游模组，并递归发现它们各自声明的 `protocol`。核验脚本逐字节比对两份上游原件与嵌入字节，并检查两层声明。

## `~/Share` 测试包交付

需要交付本机测试包时，先构建并核验目标 MC 的成品，再将 `build/libs` 内对应的正式 jar **保留完整文件名（`TSLmod-<版本>-<mc>.jar`）**复制到 `~/Share/`。四版同时交付时分别列出，不混用、不发开发包或源码包，并及时清理已被新版本取代的旧测试包。交付时注明来自哪个提交、支持的 MC、内嵌 YuiRoad 版本、依赖及是否已进游戏实测；构建通过不等于实机验收。
