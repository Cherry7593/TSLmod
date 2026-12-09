package cn.zenoxs.tslmod.chat

/** 左下角聊天 HUD 跟随页签、自动已读与红点开关的判定，纯逻辑。 */
object ChatHudPolicy {
    const val ALL = "all"
    const val PM = "pm"

    /** 合上聊天框时左下角是否改画当前分栏；`all`（综合）始终是原版。 */
    fun follows(tabsEnabled: Boolean, hudFollowsTab: Boolean, ready: Boolean, selected: String): Boolean =
        tabsEnabled && hudFollowsTab && ready && selected != ALL

    /** 玩家此刻能直接看到左下角的分栏：HUD 未隐藏（F1）、没有任何界面或加载遮罩盖着。 */
    fun hudReading(follows: Boolean, screenOpen: Boolean, overlayOpen: Boolean, hudHidden: Boolean): Boolean =
        follows && !screenOpen && !overlayOpen && !hudHidden

    /** 送进 ChatState.accept 的 browsing：打开聊天框看页签，或合上后正看着左下角的分栏。 */
    fun browsing(tabsEnabled: Boolean, chatOpen: Boolean, hudReading: Boolean): Boolean =
        (tabsEnabled && chatOpen) || hudReading

    /** 普通频道受“频道未读红点”控制，私聊受“私聊未读红点”控制；静音频道不显示。 */
    fun showBadge(channelId: String, muted: Boolean, showUnreadBadge: Boolean, showPmUnreadBadge: Boolean): Boolean =
        !muted && if (channelId == PM) showPmUnreadBadge else showUnreadBadge
}
