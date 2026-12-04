package cn.zenoxs.tslmod.client

import cn.zenoxs.tslmod.TslModConfig
import java.io.IOException
import java.nio.file.Path
import net.fabricmc.api.ClientModInitializer
import net.fabricmc.loader.api.FabricLoader
import org.slf4j.LoggerFactory

object TslModClient : ClientModInitializer {
    private val logger = LoggerFactory.getLogger("tslmod")
    var config = TslModConfig()
        private set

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
        // Protocol discovery must work even if the user enables tabs mid-session.
        ChatTabs.install(version)
        ChatTabUi.install()
        ChatAlertHud.install()
        logger.info("TSLmod {} 已启动", version)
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
