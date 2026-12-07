# TSLmod

TSL 服务器官方 Fabric 客户端主模组，采用分模块架构，按服务端协议按需启用各功能，不干扰原版单人或其他服务器。`0.1.1` 内置对应 Minecraft 版本的 **YuiRoad 2.0.2**（无需另装 YuiRoad 或它的 `protocol` 包），并在收到 `tsl:chat_channel` v1 的完整频道状态后启用网游式聊天页签。

## 安装

| Minecraft | 运行所需 Java | 构建采用的 Fabric API |
| --- | --- | --- |
| 1.21.11 | 21+ | `0.141.6+1.21.11` |
| 26.1.2 | 25+ | `0.155.3+26.1.2` |
| 26.2 | 25+ | `0.161.0+26.2` |
| 26.3 | 25+ | `0.165.0+26.3` |

使用 Fabric Loader **0.19.5 或更新**，在客户端 `mods/` 安装匹配游戏版本的 Fabric API、Fabric Language Kotlin **1.14.2+kotlin.2.4.21 或更新**，再放入一个 `TSLmod-0.1.1-<游戏版本>.jar`。不要同时放入四个版本。

## 聊天提醒与快捷设置

聊天框右侧的 `⚙` 可以开关页签、未读红点、关栏提醒、时间戳和快捷复制，设置保存在 `config/tslmod.json`。关闭页签后，仍可用同一个齿轮恢复。金色 `@` 表示该频道有人提及你；查看该频道会清除它的提醒，查看「综合」会清除所有提及提醒。

按住 Ctrl（macOS 也可用 Cmd）左击消息文字，可复制整条正文；普通点击仍执行原版链接或物品操作。`[HH:mm]` 默认关闭，只在频道分栏中显示，不会加进剪贴板。

## 构建与本机联调

用 **JDK 25** 构建全部四版，包括 Java 21 目标的 `1.21.11`：

```bash
# macOS / Homebrew；其他系统请指向本机 JDK 25
export JAVA_HOME=/opt/homebrew/opt/openjdk@25/libexec/openjdk.jdk/Contents/Home
export PATH="$JAVA_HOME/bin:$PATH"
./gradlew build --no-daemon
```

成品在 `mod/versions/<mc>/build/libs/`。默认从同级 `YuiRoad` 或工作区上两层的 `YuiRoad` 读取已构建成品；找不到才尝试 GitHub Release。若 Release 尚未发布或私库资产不能直接下载，请先准备本地成品，任选其一：

```bash
./gradlew build -PyuiroadJarDir=/path/to/four-jars
./gradlew build -PyuiroadRepo=/path/to/YuiRoad
```

仓库目录必须已有 `mod/versions/<mc>/build/libs/yuiroad-fabric-2.0.2+mc<mc>.jar`；TSLmod **不会改动或构建**该仓库。只构建一个版本可用 `./gradlew :mod:26.3:build`。打包后的逐字节核验见 [AGENTS.md](AGENTS.md)。
