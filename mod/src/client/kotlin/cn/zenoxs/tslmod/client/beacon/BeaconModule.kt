package cn.zenoxs.tslmod.client.beacon

import cn.zenoxs.tslmod.client.TslClientModule

/** 信标核心工作台模块入口：协议、地形缓存与 3D 边界预览。 */
object BeaconModule : TslClientModule {
    override val id: String = "beacon"

    override fun install(version: String) {
        BeaconUiClient.install(version)
        BeaconTerrain.install()
        BeaconBoundaryRenderer.install()
    }
}
