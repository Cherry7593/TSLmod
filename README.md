<p><img src="docs/icon.svg" alt="TSLmod" width="64" height="64" /></p>

# TSLmod

TSL 服务器官方 Fabric 客户端主模组，采用分模块架构，按服务端协议按需启用各功能，不干扰原版单人或其他服务器。`0.3.2` 内置对应 Minecraft 版本的 **YuiRoad 2.0.2**、**YuiMorph 0.5.0**、**YuiSqueeze 0.3.0**、**TobysCamera 0.2.15**、**Chord 0.8.1** 与 **Mcedia / McediaTV 1.4.9**（轻量按需解码库模式，首次看电视自动从 TSL 镜像下载对应系统 FFmpeg 运行库），并在服务端宣告对应协议后启用聊天页签、信标核心工作台、Xaero 世界地图同步与游戏内社区。

## 安装

| Minecraft | 运行所需 Java | 构建采用的 Fabric API |
| --- | --- | --- |
| 1.21.11 | 21+ | `0.141.6+1.21.11` |
| 26.1.2 | 25+ | `0.155.3+26.1.2` |
| 26.2 | 25+ | `0.161.0+26.2` |
| 26.3 | 25+ | `0.165.0+26.3` |

使用 Fabric Loader **0.19.5 或更新**，在客户端 `mods/` 安装匹配游戏版本的 Fabric API、Fabric Language Kotlin **1.14.2+kotlin.2.4.21 或更新**，再放入一个 `TSLmod-<模组版本>-<游戏版本>.jar`。不要同时放入四个版本。

## 聊天提醒与快捷设置

新版服务器的页签是「综合」「小镇」「私聊」。「综合」是公屏 `global`，同时按时间显示全部私聊（行首带 `[私聊]`，点一下即可回复；直接打字仍发到公屏），不汇总小镇。点它可从小镇或私聊切回公屏，再点一次刷新最近历史。切换未确认、请求受限或目标不可发言时，回车会保留草稿，不会发到旧频道；提示「请重试」时请重新点选目标。`/` 命令照常使用。没有待确认的切换且输入框没有普通消息草稿时，页签跟随服务端确认的发言目标。

聊天框右侧的 `⚙` 可以开关页签、左下栏跟随当前频道、频道未读红点、私聊未读红点、关栏提醒、时间戳和快捷复制，设置保存在 `config/tslmod.json`。关闭页签后，仍可用同一个齿轮恢复。金色 `@` 表示该频道有人提及你；查看「综合」不会清除小镇的提醒。

开启「左下栏跟随当前频道」（默认开）后，合上聊天框时左下角也只显示当前选中的频道；关掉跟随则显示原版聊天。综合按消息 ID 合并历史和实时消息，穿插系统公告、死亡提示和 `/home`、`/bal` 等指令回执；系统行不计未读，小镇与私聊不显示系统行。看着综合时私聊直接算已读。悬停私聊页签时可直接用滚轮在全部私聊与各最近联系人间切换。左下角看得到时（没有打开背包等界面、未按 F1），当前频道的新消息直接算已读，其他频道照常记红点与 @ 提醒。

**协议兼容**：`tsl:chat_channel` 使用 v1，在 `hello.modVersion` 末尾附加 `+single-public`（如 `0.2.7+single-public`，总长不超过 64）。新版服务器用 `state.switchId` 声明支持编号切换；只有最新编号和实际发言目标都匹配才放行，丢包后可再点一次。新版服务器对没有该后缀的旧客户端保留原版聊天。连接仍下发 `global` 和 `local` 的旧服务器时，「综合」仍切换到 `global`，另保留本服页签，共享消息联动已读，提及总数只计一次。

按住 Ctrl（macOS 也可用 Cmd）左击消息文字，可复制整条正文；普通点击仍执行原版链接或物品操作。`[HH:mm]` 默认关闭，只在频道分栏中显示，不会加进剪贴板。

## 信标核心工作台

服务端用 REGISTER 宣告 `tsl:beacon_ui` v1 后，蹲下右键信标会打开原生工作台：左侧装卸 5 枚核心，右侧在 25×25 区块画布上涂抹/框选生效范围（先本地草稿，再「保存选区」）。未宣告该频道的服务器不会收到任何探测包；界面里的「切换原版菜单」可回到原版信标界面。

画布底图来自客户端已加载区块的地图色，并按「服务器 + 维度」缓存在 `config/tslmod/beacon-terrain-cache/`（每份最多 4096 个区块，约 1 MB，可随时删除重建）。「世界边界预览」会在世界里画出已保存选区的外轮廓；关掉界面后可在「按键绑定 → TSL」给「切换信标范围 3D 预览」设一个快捷键（默认未绑定）。

## 游戏内社区

暂停菜单角落的「TSL 社区」按钮（也可以在「按键绑定 → TSL」给「打开 TSL 社区」设快捷键，默认未绑定）打开 zenoxs.cn 社区：浏览动态与长帖、看评论和大图、点赞、发评论，以及发动态（文字 + 最多 9 张 JPG / PNG / WebP，可以用系统选图框、直接拖进窗口或从最近截图里挑）。首次使用点「登录」，在浏览器里核对验证码后授权即可。

聊天里的社区新帖提示（以及书本等文本里指向 `https://zenoxs.cn/community/<帖子编号>` 的链接）点「查看」会直接在游戏里打开该帖，未登录时先登录；返回后回到原来的界面。不想这样时把 `config/tslmod.json` 里的 `community.openLinksInGame` 改成 `false`，就会像原版一样弹出打开网页的确认框。原版「聊天设置 → 网页链接」关闭时两者都不打开。

登录令牌单独保存在 `config/tslmod/community-token`（POSIX 系统上仅本人可读写），不写进 `tslmod.json`、不进日志；在社区里「退出登录」会同时在官网吊销它。联调时可以把 `config/tslmod.json` 里的 `community.baseUrl` 改成本地地址（默认 `https://zenoxs.cn`）。

## 构建与本机联调

用 **JDK 25** 构建全部四版，包括 Java 21 目标的 `1.21.11`：

```bash
# macOS / Homebrew；其他系统请指向本机 JDK 25
export JAVA_HOME=/opt/homebrew/opt/openjdk@25/libexec/openjdk.jdk/Contents/Home
export PATH="$JAVA_HOME/bin:$PATH"
./gradlew build --no-daemon
```

成品在 `mod/versions/<mc>/build/libs/`。内嵌上游 Mod 清单统一维护在 `gradle/bundled-mods.tsv`，默认从同级或工作区上两层的对应上游仓库读取已构建成品；找不到才尝试 GitHub Release。若 Release 尚未发布或私库资产不能直接下载，请先准备本地成品，按 `<id>JarDir` / `<id>Repo` 指定：

```bash
./gradlew build -PyuiroadJarDir=/path/to/road-jars -PyuimorphJarDir=/path/to/morph-jars
./gradlew build -PyuiroadRepo=/path/to/YuiRoad -PyuimorphRepo=/path/to/YuiMorph
```

上游仓库目录必须已有对应 MC 版本的 `mod/versions/<mc>/build/libs/<artifact>-<version>+[mc]<mc>.jar`；TSLmod **不会改动或构建**上游仓库。只构建一个版本可用 `./gradlew :mod:26.3:build`。打包后的逐字节核验见 [AGENTS.md](AGENTS.md)。
