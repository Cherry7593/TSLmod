package cn.zenoxs.tslmod.client.community

import cn.zenoxs.tslmod.CommunityConfig
import cn.zenoxs.tslmod.client.TslClientModule
import cn.zenoxs.tslmod.client.TslModClient
import cn.zenoxs.tslmod.community.CommunityApi
import cn.zenoxs.tslmod.community.CommunitySession
import cn.zenoxs.tslmod.community.CommunityText
import cn.zenoxs.tslmod.community.TokenStore
import com.mojang.blaze3d.platform.InputConstants
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents
import net.fabricmc.fabric.api.client.screen.v1.ScreenEvents
import net.fabricmc.fabric.api.client.screen.v1.Screens
import net.fabricmc.loader.api.FabricLoader
import net.minecraft.client.KeyMapping
import net.minecraft.client.gui.components.Button
import net.minecraft.client.gui.screens.PauseScreen
import net.minecraft.client.gui.screens.Screen
import net.minecraft.network.chat.Component
//? if >=26.1 {
import net.fabricmc.fabric.api.client.keymapping.v1.KeyMappingHelper
//?} else {
/*import net.fabricmc.fabric.api.client.keybinding.v1.KeyBindingHelper
*///?}

/** 游戏内 TSL 社区：暂停菜单按钮与快捷键（默认不绑定）打开，浏览、点赞、评论与发动态。 */
object CommunityModule : TslClientModule {
    override val id: String = "community"

    private lateinit var key: KeyMapping

    override fun install(version: String) {
        CommunityClient.init(version)
        val mapping = KeyMapping(CommunityText.KEY_OPEN, InputConstants.UNKNOWN.value, TslModClient.keyCategory)
        //? if >=26.1 {
        key = KeyMappingHelper.registerKeyMapping(mapping)
        //?} else {
        /*key = KeyBindingHelper.registerKeyBinding(mapping)
        *///?}
        ClientTickEvents.END_CLIENT_TICK.register { _ ->
            while (key.consumeClick()) if (CommunityMc.screen() == null) CommunityClient.open(null)
        }
        ScreenEvents.AFTER_INIT.register { client, screen, width, height ->
            if (screen is PauseScreen && screen.showsPauseMenu()) addPauseButton(screen, width, height)
        }
    }

    /** 放在不挡原版（及其他模组）按钮的角落：依次尝试左下、右下、左上、右上。 */
    private fun addPauseButton(screen: Screen, width: Int, height: Int) {
        val font = CommunityMc.mc.font
        val label = Component.translatable(CommunityText.PAUSE_BUTTON)
        val w = maxOf(64, font.width(label) + 16)
        val h = 20
        //? if >=26.1 {
        val widgets = Screens.getWidgets(screen)
        //?} else {
        /*val widgets = Screens.getButtons(screen)
        *///?}
        val corners = listOf(4 to height - h - 4, width - w - 4 to height - h - 4, 4 to 4, width - w - 4 to 4)
        val (x, y) = corners.firstOrNull { (x, y) ->
            widgets.none { it.x < x + w && x < it.x + it.width && it.y < y + h && y < it.y + it.height }
        } ?: corners.first()
        widgets += Button.builder(label) { CommunityClient.open(screen) }.bounds(x, y, w, h).build()
    }
}

/** 社区模块的共享状态：登录会话、接口客户端与设备名。 */
internal object CommunityClient {
    lateinit var session: CommunitySession
        private set
    lateinit var api: CommunityApi
        private set
    lateinit var clientName: String
        private set
    val baseUrl get() = api.baseUrl

    fun init(version: String) {
        // 模组元数据版本带构建后缀（`0.2.5+mc26.3`），UA 与设备名里只留模组版本本身
        val modVersion = version.substringBefore('+')
        val loader = FabricLoader.getInstance()
        val mcVersion = loader.getModContainer("minecraft").map { it.metadata.version.friendlyString }.orElse("unknown")
        val baseUrl = TslModClient.config.community.baseUrl
        val tokenFile = TokenStore.fileNameFor(baseUrl, CommunityConfig.DEFAULT_BASE_URL)
        session = CommunitySession(TokenStore(loader.configDir.resolve("tslmod").resolve(tokenFile)))
        api = CommunityApi(baseUrl, CommunityApi.userAgent(modVersion, mcVersion), { session.token }, session::onUnauthorized)
        clientName = CommunityApi.clientName(modVersion, mcVersion)
    }

    fun open(parent: Screen?) = CommunityMc.setScreen(CommunityFeedScreen(parent))
}
