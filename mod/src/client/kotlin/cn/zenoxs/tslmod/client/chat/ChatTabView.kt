package cn.zenoxs.tslmod.client.chat

import cn.zenoxs.tslmod.client.TslModClient
import cn.zenoxs.tslmod.chat.ChatCopyLayout
import cn.zenoxs.tslmod.chat.ChatFadeTicks
import cn.zenoxs.tslmod.chat.ChatHudPolicy
import cn.zenoxs.tslmod.chat.ChatLine
import cn.zenoxs.tslmod.chat.ChatPassthrough
import cn.zenoxs.tslmod.client.mixin.chat.ChatComponentTabAccessor
import net.minecraft.ChatFormatting
import com.google.gson.JsonParser
import com.mojang.serialization.JsonOps
import net.minecraft.client.Minecraft
import net.minecraft.client.gui.components.ChatComponent
import net.minecraft.network.chat.Component
import net.minecraft.network.chat.ComponentSerialization
import net.minecraft.network.chat.contents.ObjectContents
import net.minecraft.network.chat.contents.TranslatableContents
import net.minecraft.resources.RegistryOps
//? if >=26.1 {
import net.minecraft.client.multiplayer.chat.GuiMessage
import net.minecraft.client.multiplayer.chat.GuiMessageSource
import net.minecraft.client.multiplayer.chat.GuiMessageTag
//?} else {
/*import net.minecraft.client.GuiMessage
import net.minecraft.client.GuiMessageTag
*///?}

/**
 * 频道分栏的显示层：选中频道的协议行与系统透传行放进一个独立的原版 [ChatComponent]（下称分栏实例），
 * 聊天框打开时由 ChatScreenTabRouteMixin 把绘制、点击、悬停、滚动改接到它；合上聊天框且开启
 * “左下栏跟随当前频道”时，GuiChatHudRouteMixin 把左下角 HUD 也改画它（[routeHud]）。
 *
 * - 频道行配对到原版消息时借用其内容显示（保留其他 Mod 加的头像、时间戳、高亮），否则显示协议原文。
 * - 没有可选频道或状态未就绪时使用原版 ChatComponent，本类不改原版内容。
 * - 分栏实例不经过 ChatListener / addMessage：不写 [CHAT] 日志、不触发旁白、不回灌原版聊天。
 * - 每条消息的 addedTime 取首次实时到达时的 tick（[ChatFadeTicks]）；纯历史行给已淡出的旧 tick，
 *   重建分栏不会把一屏旧消息弹到左下角。
 * - 只在客户端主线程调用。
 */
object ChatTabView {
    /** 与原版 ChatComponent.MAX_CHAT_HISTORY 一致。 */
    private const val MAX_MESSAGES = 100
    private const val CACHE_SIZE = 1024

    /**
     * [system] 非空时是原版透传来的系统行（保留原样式）；[mirror] 非空时是频道行借用的原版消息。
     * 相等比较 id、原文与借用的实例：已显示的行后来才配对或解绑时，[appendFrom] 会要求重建。
     */
    private class Entry(
        val id: String, val json: String, val timestamp: Long,
        val system: GuiMessage? = null, val mirror: GuiMessage? = null,
    ) {
        override fun equals(other: Any?) =
            other is Entry && other.id == id && other.json == json && other.mirror === mirror
        override fun hashCode() = id.hashCode() * 31 + json.hashCode()
    }

    private var tab: ChatComponent? = null
    private var shownTab: String? = null
    private val shown = ArrayDeque<Entry>()
    private val fade = ChatFadeTicks()
    /** 已显示的行刚变成实时（历史先到、实时回显后到）：它在分栏里还是旧 tick，下次刷新需整体重建。 */
    private var refade = false
    private val decoded = object : LinkedHashMap<String, Pair<String, Component>>(64, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Pair<String, Component>>) =
            size > CACHE_SIZE
    }

    /** 丢弃分栏实例与解码缓存；下次 [refresh] / 打开聊天框时按当前状态重建。 */
    @JvmStatic
    fun reset() {
        tab = null
        shownTab = null
        shown.clear()
        decoded.clear()
        fade.clear()
        refade = false
    }

    /** 一条消息（频道协议行或确认后的系统行）实时到达：记下首次到达的 tick，供淡出复用。 */
    @JvmStatic
    fun arrived(id: String) {
        if (fade.arrived(id, guiTicks()) && shown.any { it.id == id }) refade = true
    }

    /** 收到频道包或选中页签变化后由父模块调用。只追加新行时保留滚动位置，否则整体重建。 */
    @JvmStatic
    fun refresh() = refresh(forceRebuild = false)

    fun presentationChanged() = refresh(forceRebuild = true)

    private fun refresh(forceRebuild: Boolean) {
        val state = ChatTabs.state
        val id = state.selected
        if (!TslModClient.config.chat.tabsEnabled || !state.ready || id.isEmpty()) {
            clear()
            return
        }
        val lines = state.lines(id).map { Entry(it.messageId, it.componentJson, it.timestamp, mirror = ChatTabs.mirror(it.messageId)) }
        val system = if (ChatHudPolicy.includesSystemLines(id)) ChatTabs.systemLines else emptyList()
        // 稳定排序：同一时间戳时频道行在前（系统行时间戳已夹在已见频道行之后）。
        val merged = if (system.isEmpty()) lines else
            (lines + system.map { Entry(it.id, "", it.timestamp, it.payload) }).sortedBy { it.timestamp }
        val entries = if (merged.size > MAX_MESSAGES) merged.subList(merged.size - MAX_MESSAGES, merged.size) else merged
        val chat = tab ?: ChatComponent(Minecraft.getInstance()).also { tab = it }
        syncFilter(chat)
        val from = if (!forceRebuild && !refade && id == shownTab) appendFrom(shown, entries) else -1
        if (from < 0) {
            rebuild(chat, id, entries)
        } else {
            for (i in from until entries.size) add(chat, entries[i])
        }
    }

    /** ChatScreen 取聊天组件时调用：聊天框打开且选中具体频道才返回分栏实例。 */
    @JvmStatic
    fun route(vanilla: ChatComponent): ChatComponent {
        val state = ChatTabs.state
        val id = state.selected
        if (!TslModClient.config.chat.tabsEnabled || !state.ready || id.isEmpty() || !ChatTabs.chatOpen()) return vanilla
        if (id != shownTab) refresh()
        val chat = tab
        if (chat == null || id != shownTab) return vanilla
        syncFilter(chat)
        return chat
    }

    /**
     * 合上聊天框时左下角 HUD 取聊天组件（GuiChatHudRouteMixin / ChatAlertHud）：开启“左下栏跟随当前频道”
     * 且选中具体频道时返回分栏实例，否则原样返回原版。
     */
    @JvmStatic
    fun routeHud(vanilla: ChatComponent): ChatComponent {
        if (!ChatTabs.hudFollows()) return vanilla
        val id = ChatTabs.state.selected
        if (id != shownTab) refresh()
        val chat = tab
        if (chat == null || id != shownTab) return vanilla
        syncFilter(chat)
        return chat
    }

    /** 只认原版实例；分栏实例自己的入队不算（避免把分栏内容再透传回来）。只在已连上服务器后调用。 */
    @JvmStatic
    fun isVanilla(chat: ChatComponent): Boolean = chat !== tab && chat === vanillaChat()

    @JvmStatic
    fun onChatClosed() {
        tab?.resetChatScroll()
    }

    @JvmStatic
    fun onRescale(source: ChatComponent) {
        val chat = tab ?: return
        if (source !== chat) chat.rescaleChat()
    }

    /**
     * 新窗口能否接在已显示内容之后：返回第一条新条目的下标，需要整体重建时返回 -1。
     * 要求新窗口开头与已显示内容的末尾逐条相同（旧行从前端滑出是允许的）。
     */
    internal fun <T> appendFrom(shown: List<T>, entries: List<T>): Int {
        if (shown.isEmpty()) return if (entries.isEmpty()) 0 else -1
        val last = entries.lastIndexOf(shown.last())
        val offset = shown.size - 1 - last
        if (last < 0 || last >= shown.size) return -1
        if (offset > 0 && entries.size < MAX_MESSAGES) return -1 // A history refresh removed rows, not a full sliding window.
        for (i in 0..last) if (entries[i] != shown[offset + i]) return -1
        return last + 1
    }

    private fun clear() {
        val chat = tab ?: return
        if (shownTab == null) return
        (chat as ChatComponentTabAccessor).`tslmod$allMessages`().clear()
        shown.clear()
        shownTab = null
        chat.rescaleChat()
    }

    private fun rebuild(chat: ChatComponent, id: String, entries: List<Entry>) {
        val access = chat as ChatComponentTabAccessor
        val scroll = if (id == shownTab) access.`tslmod$scrollPos`() else 0
        access.`tslmod$allMessages`().clear()
        shown.clear()
        for (entry in entries) {
            access.`tslmod$addMessageToQueue`(message(entry))
            shown.addLast(entry)
        }
        shownTab = id
        refade = false
        // 原版 rescaleChat = 滚回底部 + 按当前宽度与可见过滤器重排显示行
        chat.rescaleChat()
        if (scroll > 0) chat.scrollChat(scroll)
    }

    /** 同原版 addMessage，但不写日志：可见才进显示队列，聊天框打开且已上翻时原版会自动保持视口。 */
    private fun add(chat: ChatComponent, entry: Entry) {
        val access = chat as ChatComponentTabAccessor
        val message = message(entry)
        if (visible(access, message)) access.`tslmod$addMessageToDisplayQueue`(message)
        access.`tslmod$addMessageToQueue`(message)
        shown.addLast(entry)
        while (shown.size > MAX_MESSAGES) shown.removeFirst()
    }

    /** 协议原文的外观与原版服务端系统消息一致（ChatListener 收到系统消息时用的来源与标签）。 */
    private fun message(entry: Entry): GuiMessage {
        val ticks = fade.addedTime(entry.id, guiTicks())
        val vanilla = entry.system ?: entry.mirror
        val body = vanilla?.content() ?: component(entry.id, entry.json) ?: Component.literal("[频道消息无法显示]")
        val stamped = ChatCopyLayout.needsTimestamp(TslModClient.config.chat.showTimestamps, vanilla?.let { plainText(body) })
        val content = if (stamped) Component.empty()
            .append(Component.literal(ChatCopyLayout.timestamp(entry.timestamp)).withStyle(ChatFormatting.GRAY))
            .append(body) else body
        // 系统行与借用的原版消息保留原版来源与标签（含点击/悬停事件的原 Component）；签名不带入分栏，删除签名消息只影响原版。
        //? if >=26.1 {
        if (vanilla != null) return GuiMessage(ticks, content, null, vanilla.source(), vanilla.tag())
        return GuiMessage(ticks, content, null, GuiMessageSource.SYSTEM_SERVER, GuiMessageTag.systemSinglePlayer())
        //?} else {
        /*if (vanilla != null) return GuiMessage(ticks, content, null, vanilla.tag())
        // 第三方 Mod（如隐藏系统消息竖线）可能把 GuiMessageTag.system() Mixin 为返回 null，
        // 显式标为可空以阻止 Kotlin 在 if 合并类型处生成 Intrinsics.checkNotNull。
        val tag: GuiMessageTag? =
            if (Minecraft.getInstance().isSingleplayer) GuiMessageTag.systemSinglePlayer() else GuiMessageTag.system()
        return GuiMessage(ticks, content, null, tag)
        *///?}
    }

    fun plainText(line: ChatLine): String? = component(line.messageId, line.componentJson)?.plainOrNull()

    fun plainText(component: Component): String? = component.plainOrNull()

    private fun Component.plainOrNull(): String? = try {
        val raw = if (hasObjectContents(this)) stripObjectContents(this).string else string
        raw.replace(ChatPassthrough.ZERO_WIDTH, "")
    } catch (_: RuntimeException) {
        null
    }

    private fun hasObjectContents(component: Component): Boolean {
        val contents = component.contents
        if (contents is ObjectContents) return true
        if (contents is TranslatableContents && contents.args.any { it is Component && hasObjectContents(it) }) return true
        return component.siblings.any(::hasObjectContents)
    }

    /** 剥离内嵌图像对象（如 Chat Heads 插入的 PlayerSprite），保留纯文本与翻译参数，避免干扰去重与复制。 */
    private fun stripObjectContents(component: Component): Component {
        val contents = component.contents
        val base = when (contents) {
            is ObjectContents -> Component.empty()
            is TranslatableContents -> {
                val args = contents.args
                if (args.any { it is Component && hasObjectContents(it) }) {
                    val clean = Array<Any>(args.size) { i ->
                        val arg = args[i]
                        if (arg is Component) stripObjectContents(arg) else arg
                    }
                    Component.translatableWithFallback(contents.key, contents.fallback, *clean)
                } else {
                    component.plainCopy()
                }
            }
            else -> component.plainCopy()
        }.withStyle(component.style)
        for (sibling in component.siblings) {
            base.append(stripObjectContents(sibling))
        }
        return base
    }

    internal fun copyBody(chat: ChatComponent, message: GuiMessage): String? {
        if (chat !== tab) return message.content().plainOrNull()
        // 原版队列最新在前，shown 最新在后；频道行取协议原文（不取借用的原版消息），不靠字符串匹配去除时间戳。
        val index = (chat as ChatComponentTabAccessor).`tslmod$allMessages`().indexOfFirst { it === message }
        val entry = shown.getOrNull(shown.lastIndex - index) ?: return null
        entry.system?.let { return it.content().plainOrNull() }
        return component(entry.id, entry.json)?.plainOrNull()
    }

    private fun component(id: String, json: String): Component? {
        decoded[id]?.let { (cached, component) -> if (json == cached) return component }
        return decode(json)?.also { decoded[id] = json to it }
    }

    /** 用当前连接的注册表解码，与原版收包时的 registry-aware ComponentSerialization.CODEC 相同。 */
    private fun decode(json: String): Component? = try {
        val element = JsonParser.parseString(json)
        val registries = Minecraft.getInstance().connection?.registryAccess()
        val result = if (registries != null) {
            ComponentSerialization.CODEC.parse(RegistryOps.create(JsonOps.INSTANCE, registries), element)
        } else {
            ComponentSerialization.CODEC.parse(JsonOps.INSTANCE, element)
        }
        result.result().orElse(null)
    } catch (_: RuntimeException) {
        null
    }

    /** 26.x 聊天受限时原版按来源过滤可见消息，分栏沿用原版当前的过滤器。 */
    private fun syncFilter(chat: ChatComponent) {
        //? if >=26.1 {
        val filter = (vanillaChat() as ChatComponentTabAccessor).`tslmod$visibleMessageFilter`()
        if ((chat as ChatComponentTabAccessor).`tslmod$visibleMessageFilter`() !== filter) {
            chat.setVisibleMessageFilter(filter)
        }
        //?}
    }

    private fun visible(access: ChatComponentTabAccessor, message: GuiMessage): Boolean =
        //? if >=26.1 {
        access.`tslmod$visibleMessageFilter`().test(message)
        //?} else {
        /*true
        *///?}

    internal fun vanillaChat(): ChatComponent =
        //? if >=26.2 {
        Minecraft.getInstance().gui.hud.chat
        //?} else {
        /*Minecraft.getInstance().gui.chat
        *///?}

    internal fun guiTicks(): Int =
        //? if >=26.2 {
        Minecraft.getInstance().gui.hud.guiTicks
        //?} else {
        /*Minecraft.getInstance().gui.guiTicks
        *///?}
}
