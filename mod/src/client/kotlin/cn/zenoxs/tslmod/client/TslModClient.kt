package cn.zenoxs.tslmod.client

import cn.zenoxs.tslmod.TslModConfig
import cn.zenoxs.tslmod.client.beacon.BeaconModule
import cn.zenoxs.tslmod.client.chat.ChatModule
import cn.zenoxs.tslmod.client.community.CommunityModule
import cn.zenoxs.tslmod.client.compat.BundledModsCompatModule
import cn.zenoxs.tslmod.client.xaero.XaeroSyncModule
import java.io.IOException
import java.nio.file.Path
import net.fabricmc.api.ClientModInitializer
import net.fabricmc.loader.api.FabricLoader
import net.minecraft.client.KeyMapping
import net.minecraft.resources.Identifier
import org.slf4j.LoggerFactory

object TslModClient : ClientModInitializer {
    private val logger = LoggerFactory.getLogger("tslmod")
    private val modules: List<TslClientModule> = listOf(
        ChatModule,
        BeaconModule,
        XaeroSyncModule,
        CommunityModule,
        BundledModsCompatModule,
    )

    var config = TslModConfig()
        private set

    /** 各模块快捷键共用的「TSL」分类；只能注册一次，首次使用时注册。 */
    val keyCategory: KeyMapping.Category by lazy { KeyMapping.Category.register(Identifier.parse("tslmod:tsl")) }

    private val file get() = FabricLoader.getInstance().configDir.resolve("tslmod.json")

    fun updateConfig(next: TslModConfig): Boolean = try {
        next.save(file)
        config = next
        true
    } catch (e: IOException) {
        logger.warn("无法保存配置 {}，保留现有设置", file, e)
        false
    }

    override fun onInitializeClient() {
        val loader = FabricLoader.getInstance()
        val version = loader.getModContainer("tslmod").get().metadata.version.friendlyString
        loadConfig(file)
        modules.forEach { it.install(version) }
        logger.info("TSLmod {} 已启动（模块：{}）", version, modules.joinToString(", ") { it.id })
    }

    internal fun loadConfig(file: Path) {
        config = try {
            TslModConfig.load(file)
        } catch (e: IOException) {
            logger.warn("无法读取或创建配置 {}，使用默认值", file, e)
            TslModConfig()
        }
    }
}
