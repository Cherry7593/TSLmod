package cn.zenoxs.tslmod.client.xaero

import cn.zenoxs.tslmod.client.TslClientModule

/** Xaero 世界地图同步模块入口：`tsl:xaero_sync` 协议、后台拉图与 `/tslxaero` 命令。未装 Xaero 时静默跳过。 */
object XaeroSyncModule : TslClientModule {
    override val id: String = "xaero"

    override fun install(version: String) {
        XaeroSyncClient.install(version)
        XaeroSyncCommand.install()
    }
}
