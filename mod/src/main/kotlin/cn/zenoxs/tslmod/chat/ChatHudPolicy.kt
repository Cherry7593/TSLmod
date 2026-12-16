package cn.zenoxs.tslmod.chat

/** 左下角聊天 HUD 跟随页签、系统消息归属、私聊滚轮与红点开关的判定，纯逻辑。 */
object ChatHudPolicy {
    const val TOWN = "town"
    const val PM = "pm"

    /** Old servers label global 全服; it is still the only 综合 switch. */
    fun tabLabel(channel: Channel): String = when (channel.id) {
        "global" -> "综合"
        PM -> "私聊"
        else -> channel.label.ifBlank { channel.id }
    }

    /** 综合也是协议分栏；空目录时没有可跟随的页签。 */
    fun follows(tabsEnabled: Boolean, hudFollowsTab: Boolean, ready: Boolean, selected: String): Boolean =
        tabsEnabled && hudFollowsTab && ready && selected.isNotEmpty() && selected != "all"

    /** 玩家此刻能直接看到左下角的分栏：HUD 未隐藏（F1）、没有任何界面或加载遮罩盖着。 */
    fun hudReading(follows: Boolean, screenOpen: Boolean, overlayOpen: Boolean, hudHidden: Boolean): Boolean =
        follows && !screenOpen && !overlayOpen && !hudHidden

    /** 送进 ChatState.accept 的 browsing：打开聊天框看页签，或合上后正看着左下角的分栏。 */
    fun browsing(tabsEnabled: Boolean, chatOpen: Boolean, hudReading: Boolean): Boolean =
        (tabsEnabled && chatOpen) || hudReading

    /**
     * 具体分栏是否混入原版系统透传行（登录/离线/死亡/指令回执等）：
     * 仅公共频道（综合、旧服本服等）保留；小镇与私聊（含指定私聊对象）保持纯净聊天。
     */
    fun includesSystemLines(viewId: String): Boolean =
        viewId.isNotEmpty() && viewId != "all" && viewId != TOWN && viewId != PM && !viewId.startsWith("$PM:")

    /**
     * 悬停私聊页签滚轮时计算下一个私聊视图：在「全部私聊（pm）」与各最近联系人间循环。
     * 无联系人时返回 null，由调用方回退为普通频道页签切换。
     */
    fun cyclePmView(selected: String, contacts: List<String>, step: Int): String? {
        if (contacts.isEmpty() || step == 0) return null
        val views = ArrayList<String>(contacts.size + 1)
        views.add(PM)
        contacts.forEach { views.add("$PM:$it") }
        val current = views.indexOfFirst { it.equals(selected, ignoreCase = true) }
        val next = ChatTabLayout.cycle(current, step, views.size)
        return views.getOrNull(next)
    }

    /** 普通频道受“频道未读红点”控制，私聊受“私聊未读红点”控制；静音频道不显示。 */
    fun showBadge(channelId: String, muted: Boolean, showUnreadBadge: Boolean, showPmUnreadBadge: Boolean): Boolean =
        !muted && if (channelId == PM) showPmUnreadBadge else showUnreadBadge
}
