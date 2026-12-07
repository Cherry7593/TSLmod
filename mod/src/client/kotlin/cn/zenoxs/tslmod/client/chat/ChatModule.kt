package cn.zenoxs.tslmod.client.chat

import cn.zenoxs.tslmod.client.TslClientModule

/** 网游式聊天频道页签、折叠私聊列表、@提醒与快捷设置模块。 */
object ChatModule : TslClientModule {
    override val id: String = "chat"

    override fun install(version: String) {
        // Protocol discovery must work even if the user enables tabs mid-session.
        ChatTabs.install(version)
        ChatTabUi.install()
        ChatAlertHud.install()
    }
}
