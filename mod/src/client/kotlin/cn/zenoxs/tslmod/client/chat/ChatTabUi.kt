package cn.zenoxs.tslmod.client.chat

import cn.zenoxs.tslmod.client.TslModClient
import cn.zenoxs.tslmod.chat.ChatHudPolicy
import cn.zenoxs.tslmod.chat.ChatTabLayout
import cn.zenoxs.tslmod.chat.PmPopup
import cn.zenoxs.tslmod.chat.ChatTabLayout.ARROW_WIDTH
import cn.zenoxs.tslmod.chat.ChatTabLayout.BADGE_GAP
import cn.zenoxs.tslmod.chat.ChatTabLayout.CHIP_GAP
import cn.zenoxs.tslmod.chat.ChatTabLayout.EDGE
import cn.zenoxs.tslmod.chat.ChatTabLayout.Hit
import cn.zenoxs.tslmod.chat.ChatTabLayout.PAD
import cn.zenoxs.tslmod.chat.ChatTabLayout.ROW_HEIGHT
import cn.zenoxs.tslmod.chat.ChatTabLayout.withAlpha
import cn.zenoxs.tslmod.client.mixin.chat.ChatScreenAccessor
import cn.zenoxs.tslmod.client.mixin.chat.CommandSuggestionsAccessor
import net.fabricmc.fabric.api.client.screen.v1.ScreenEvents
import net.fabricmc.fabric.api.client.screen.v1.ScreenKeyboardEvents
import net.fabricmc.fabric.api.client.screen.v1.ScreenMouseEvents
import com.mojang.blaze3d.platform.InputConstants.MOUSE_BUTTON_LEFT
import com.mojang.blaze3d.platform.InputConstants.MOUSE_BUTTON_RIGHT
import net.minecraft.client.gui.Font
import net.minecraft.client.gui.screens.ChatScreen
import net.minecraft.client.input.MouseButtonEvent

/**
 * 原版聊天界面（[ChatScreen]）里的频道页签行 + 发送目标提示。
 *
 * - 只在 `ChatTabs.state.ready` 且打开的正好是原版 [ChatScreen] 时出现；床上聊天（InBedChatScreen）的“起床”按钮
 *   压在同一位置，不启用。
 * - 只画在输入框与消息之间的空档（见 [ChatTabLayout]），不压原版消息；不做消息过滤。
 * - 输入以 `/` 开头、原版补全列表打开或有命令用法提示时整行隐藏，也不拦截任何点击/按键，补全照常工作。
 * - 最前面是虚拟的“综合”页签（`all`）；`pm:<名字>` 视图高亮在私聊页签上。
 * - 发往提示始终使用服务器已确认的目标；滚轮或 Alt + 方向键可切换页签。
 *
 * 全部通过 Fabric screen 事件挂接；读取原版私有字段用 [ChatScreenAccessor] / [CommandSuggestionsAccessor]。
 */
object ChatTabUi {

    /** ChatState 里的虚拟“综合”视图；不在 channels 里，不能静音。 */
    private const val ALL = "all"
    /** 私聊频道 id；`pm:<名字>` 是只看某个对象的私聊视图，高亮在私聊页签上。 */
    private const val PM = "pm"
    private const val TEXT_Y = 3
    private const val CHIP_NAME_MAX = 96
    private const val LINE = 10

    private val BG = 0x70000000
    private val BG_HOVER = 0xA0000000.toInt()
    private val BG_SELECTED = 0xD0000000.toInt()
    private val TEXT = 0xFFFFFFFF.toInt()
    private val TEXT_HOVER = 0xFFE6E6E6.toInt()
    private val TEXT_IDLE = 0xFFB4B4B4.toInt()
    private val TEXT_MUTED = 0xFF6E6E6E.toInt()
    private val TEXT_DIM = 0xFF8C8C8C.toInt()
    private val TEXT_SOFT = 0xFFC8C8C8.toInt()
    private val MUTED_LINE = 0xFF505050.toInt()
    private val BADGE_BG = 0xFFD9443A.toInt()
    private val MENTION = 0xFFFFCC55.toInt()
    private val WARN = 0xFFFF6B5E.toInt()
    private val PM_COLOR = 0xFFFF7BE6.toInt()
    private val TOOLTIP_BG = 0xF0121216.toInt()
    private val TOOLTIP_EDGE = 0x50FFFFFF

    private const val DROP = " ▾"
    private var menu: ChatPmMenu? = null
    private var settings: ChatSettingsMenu? = null
    fun closePopup() { menu?.close(); settings?.close() }
    fun closePmPopup() { menu?.close() }

    fun install() {
        ScreenEvents.AFTER_INIT.register { client, screen, _, _ ->
            // 精确匹配：子类（床上聊天、其他模组的聊天界面）布局不同。
            if (screen.javaClass != ChatScreen::class.java) return@register
            val chat = screen as ChatScreen
            if (TslModClient.config.chat.tabsEnabled) ChatTabs.state.markSelectedRead()
            ChatTabView.refresh()
            val font = client.font
            closePopup()
            val owner = ChatPmMenu(chat, font)
            val options = ChatSettingsMenu(chat)
            menu = owner
            settings = options
            ScreenEvents.remove(screen).register { if (menu === owner) { closePopup(); menu = null; settings = null } }
            ChatTabCanvas.afterRender(screen, font) { canvas, mouseX, mouseY -> render(chat, canvas, mouseX, mouseY) }
            ScreenMouseEvents.allowMouseClick(screen).register { _, event ->
                !click(chat, font, event)
            }
            ScreenMouseEvents.allowMouseScroll(screen).register { _, x, y, _, dy ->
                if (!available(chat)) { closePopup(); return@register true }
                if (options.open) return@register false
                val f = compute(chat, font)
                val panel = f?.let(::popupFrame)
                if (panel != null && owner.scroll(panel, x, y, dy)) false
                else if (dy == 0.0 || f == null) true
                else when (val hit = ChatTabLayout.hit(f.row, f.top, x, y)) {
                    null -> true
                    is Hit.Tab -> { scrollTab(f, hit.index, if (dy > 0) -1 else 1); false }
                    Hit.Prev, Hit.Next -> { cycle(f, if (dy > 0) -1 else 1); false }
                }
            }
            ScreenKeyboardEvents.allowKeyPress(screen).register { _, event ->
                if (!available(chat)) { closePopup(); return@register true }
                if (options.open) { options.key(event); return@register false }
                val f = compute(chat, font) ?: return@register true
                if (event.hasAltDown() && (event.isLeft || event.isRight)) {
                    cycle(f, if (event.isLeft) -1 else 1); return@register false
                }
                val panel = popupFrame(f)
                panel == null || !owner.key(panel, event)
            }
        }
    }

    // ---- 每帧快照 -------------------------------------------------------------------------------------

    private class Tab(
        val id: String,
        val label: String,
        val color: Int,
        val muted: Boolean,
        val canSpeak: Boolean,
        val unread: Int,
        val badge: String?,
        val mentions: Int = 0,
        val mention: String? = ChatTabLayout.badgeText(mentions)?.let { "@$it" },
        /** “综合”页签不是真实频道：不能静音，也没有发言权限一说。 */
        val isChannel: Boolean = true,
    )

    private class Target(val prefix: String, val name: String, val color: Int, val blocked: Boolean, val pm: Boolean)

    private class Chip(val x: Int, val width: Int, val prefix: String?, val name: String)

    private class Frame(
        val screenWidth: Int,
        val top: Int,
        val tabs: List<Tab>,
        val selected: Int,
        val row: ChatTabLayout.Row,
        val target: Target,
        val chip: Chip?,
        val activeId: String,
        val recentPeer: String?,
        /** ChatState.selected 原值（可能是 `pm:<名字>`）。 */
        val viewing: String,
    )

    /** 当前帧是否该显示，以及所有位置；不显示时返回 null（此时也不拦截任何输入）。 */
    private fun available(screen: ChatScreen): Boolean {
        if (!ChatTabs.state.ready) return false
        val access = screen as ChatScreenAccessor
        val input = access.`tslmod$input`() ?: return false
        if (input.value.startsWith("/")) return false
        access.`tslmod$commandSuggestions`()?.let { suggestions ->
            if (suggestions.isVisible) return false
            if ((suggestions as CommandSuggestionsAccessor).`tslmod$commandUsage`().isNotEmpty()) return false
        }
        return true
    }

    /** 关闭页签时不生成任何频道命中区，恢复按钮走独立路径。 */
    private fun compute(screen: ChatScreen, font: Font): Frame? {
        if (!TslModClient.config.chat.tabsEnabled) return null
        val state = ChatTabs.state
        val channels = state.channels
        val cfg = TslModClient.config.chat
        val viewing = state.selected
        val peerView = viewing.takeIf { it.startsWith("$PM:") }?.substringAfter(':')?.takeIf { it.isNotBlank() }
        val all = Tab(ALL, "综合", TEXT, muted = false, canSpeak = true, unread = 0, badge = null, isChannel = false)
        val tabs = listOf(all) + channels.map { ch ->
            val unread = state.unread(ch.id)
            val label = if (ch.id == PM) "私聊" else ch.label.ifBlank { ch.id }
            Tab(
                id = ch.id,
                label = (if (ch.muted) "∕ " else "") + if (ch.id == PM && peerView != null) "$label·$peerView" else label,
                color = ChatTabLayout.readable(ChatTabLayout.parseColor(ch.color) ?: TEXT),
                muted = ch.muted,
                canSpeak = ch.canSpeak,
                unread = unread,
                mentions = state.mentionCount(ch.id),
                // 普通频道看“频道未读红点”，私聊看“私聊未读红点”；折叠箭头与提示都跟着可见徽标走。
                badge = if (ChatHudPolicy.showBadge(ch.id, ch.muted, cfg.showUnreadBadge, cfg.showPmUnreadBadge))
                    ChatTabLayout.badgeText(unread) else null,
            )
        }
        val selectedId = if (peerView != null) PM else viewing
        val selected = tabs.indexOfFirst { it.id == selectedId }
        val activeId = state.activeChannel
        val pm = state.pmTarget?.takeIf { it.isNotBlank() }
        val inspected = peerView ?: pm
        val block = state.pmBlock()
        val target = if (inspected != null && block != null) {
            Target(block.label, inspected, TEXT_DIM, blocked = true, pm = true)
        } else if (pm != null) {
            Target("私聊", pm, PM_COLOR, blocked = false, pm = true)
        } else {
            val active = tabs.firstOrNull { it.isChannel && it.id == activeId }
            val blocked = active?.canSpeak != true
            Target(if (blocked) "不可发言" else "发往", active?.label ?: activeId.ifBlank { "未知频道" }, active?.color ?: TEXT, blocked, pm = false)
        }

        val width = screen.width
        val top = ChatTabLayout.rowTop(screen.height)
        val contentRight = ChatTabLayout.gearX(width) - ChatTabLayout.GAP
        val inner = contentRight - EDGE
        val sizes = tabs.map { t ->
            ChatTabLayout.TabSize(font.width(t.label) + if (t.id == PM) font.width(DROP) else 0,
                t.badge?.let { font.width(it) + 4 } ?: 0, t.mention?.let(font::width) ?: 0)
        }
        val name = ellipsize(font, target.name, CHIP_NAME_MAX)
        val nameWidth = font.width(name)
        val fullChip = 5 + font.width(target.prefix) + 4 + nameWidth + 4
        val compactName = if (target.pm && target.blocked) target.prefix else name
        val compactChip = 5 + font.width(compactName) + 4
        // 页签区至少要能放下一个缩短的页签和两侧箭头，否则先压缩、再省略“发往”提示（目标色线仍在）。
        val minTabs = PAD * 2 + ChatTabLayout.MIN_LABEL + sizes.maxOf { it.marksWidth } + (ARROW_WIDTH + ChatTabLayout.GAP) * 2
        val chip = when {
            inner - fullChip - CHIP_GAP >= minTabs + 30 -> Chip(contentRight - fullChip, fullChip, target.prefix, name)
            inner - compactChip - CHIP_GAP >= minTabs -> Chip(contentRight - compactChip, compactChip, null, compactName)
            else -> null
        }
        val tabsMax = (chip?.let { it.x - CHIP_GAP } ?: contentRight) - EDGE
        val row = ChatTabLayout.arrange(sizes, selected, EDGE, tabsMax)
        return Frame(width, top, tabs, selected, row, target, chip, activeId, state.recentPeer?.takeIf { it.isNotBlank() }, viewing)
    }

    // ---- 输入 ----------------------------------------------------------------------------------------

    /** 返回 true 表示点击已被页签消费，原版不再处理。 */
    private fun popupFrame(f: Frame): PmPopup.Frame? {
        val owner = menu?.takeIf { it.open } ?: return null
        val anchor = f.row.tabs.find { f.tabs[it.index].id == PM }
        return anchor?.let { owner.frame(it.x, f.top) } ?: run { owner.close(); null }
    }

    private fun selectTab(id: String, arrow: Boolean = false) {
        if (id == PM) menu?.tabClick(arrow) else { closePopup(); ChatTabs.select(id) }
    }

    private fun click(screen: ChatScreen, font: Font, event: MouseButtonEvent): Boolean {
        val x = event.x(); val y = event.y(); val button = event.button()
        if (!available(screen)) { closePopup(); return false }
        val options = settings ?: return false
        if (options.open) { options.click(event); return true }
        if (options.gearHit(x, y)) {
            if (button == MOUSE_BUTTON_LEFT) { closePopup(); options.show() }
            return true
        }
        val f = compute(screen, font) ?: return false
        val panel = popupFrame(f)
        if (panel != null && menu?.click(panel, event) == true) return true
        val hit = ChatTabLayout.hit(f.row, f.top, x, y) ?: run {
            if (panel != null) { closePopup(); return true }
            if (y >= f.top || screen.getChildAt(x, y).isPresent) return false
            return TslModClient.config.chat.ctrlClickCopy && ChatCopy.click(screen, event)
        }
        when (hit) {
            is Hit.Tab -> {
                val tab = f.tabs[hit.index]
                when (button) {
                    MOUSE_BUTTON_LEFT -> {
                        val p = f.row.tabs.first { it.index == hit.index }
                        val arrowEnd = p.x + PAD + p.labelWidth
                        selectTab(tab.id, tab.id == PM && x >= arrowEnd - font.width(DROP) && x < arrowEnd + PAD)
                    }
                    MOUSE_BUTTON_RIGHT -> { closePopup(); if (tab.isChannel && tab.id != PM) ChatTabs.mute(tab.id) else return false }
                    else -> return false
                }
            }
            Hit.Prev, Hit.Next -> {
                if (button != MOUSE_BUTTON_LEFT) return false
                val index = if (hit == Hit.Prev) f.row.firstShown - 1 else f.row.lastShown + 1
                selectTab(f.tabs[index].id)
            }
        }
        return true
    }

    private fun scrollTab(f: Frame, hitIndex: Int, delta: Int) {
        if (f.tabs.getOrNull(hitIndex)?.id == PM) {
            ChatHudPolicy.cyclePmView(f.viewing, ChatTabs.state.contacts, delta)?.let { target ->
                closePopup()
                ChatTabs.select(target)
                return
            }
        }
        cycle(f, delta)
    }

    private fun cycle(f: Frame, delta: Int) {
        val next = ChatTabLayout.cycle(f.selected, delta, f.tabs.size)
        if (next != f.selected) selectTab(f.tabs[next].id)
    }

    // ---- 绘制 ----------------------------------------------------------------------------------------

    private sealed interface Hover {
        data class OnHit(val hit: Hit) : Hover
        data object OnChip : Hover
    }

    private fun render(screen: ChatScreen, c: ChatTabCanvas, mouseX: Int, mouseY: Int) {
        if (!available(screen)) { closePopup(); return }
        val options = settings ?: return
        val f = compute(screen, c.font)
        if (f == null) {
            menu?.takeIf { it.open }?.close()
            options.drawGear(c, mouseX, mouseY)
            if (options.open) options.drawPanel(c, mouseX, mouseY)
            return
        }
        val mx = mouseX.toDouble()
        val my = mouseY.toDouble()
        val hover: Hover? = ChatTabLayout.hit(f.row, f.top, mx, my)?.let { Hover.OnHit(it) }
            ?: f.chip?.takeIf { mouseX >= it.x && mouseX < it.x + it.width && mouseY >= f.top && mouseY < f.top + ROW_HEIGHT }
                ?.let { Hover.OnChip }

        // 贴住输入框上沿的目标色线：一眼看出这条消息会去哪。
        val accentY = ChatTabLayout.accentY(screen.height)
        c.fill(EDGE, accentY, f.screenWidth - EDGE, accentY + 1, withAlpha(f.target.color, 0xB0))

        for (p in f.row.tabs) drawTab(c, f, p, (hover as? Hover.OnHit)?.hit == Hit.Tab(p.index))
        f.row.prevArrowX?.let { drawArrow(c, f, it, "<", 0 until f.row.firstShown, (hover as? Hover.OnHit)?.hit == Hit.Prev) }
        f.row.nextArrowX?.let { drawArrow(c, f, it, ">", f.row.lastShown + 1 until f.tabs.size, (hover as? Hover.OnHit)?.hit == Hit.Next) }
        f.chip?.let { drawChip(c, f, it, hover == Hover.OnChip) }

        options.drawGear(c, mouseX, mouseY)
        if (options.open) { options.drawPanel(c, mouseX, mouseY); return }
        popupFrame(f)?.let { menu?.draw(c, it, mouseX, mouseY); return }
        if (TslModClient.config.chat.ctrlClickCopy) ChatCopy.draw(c, screen)
        if (options.gearHit(mx, my)) return
        when (hover) {
            is Hover.OnHit -> tooltip(c, f, mouseX, when (val hit = hover.hit) {
                is Hit.Tab -> tabTooltip(f, f.tabs[hit.index], hit.index == f.selected)
                Hit.Prev -> arrowTooltip(f, 0 until f.row.firstShown)
                Hit.Next -> arrowTooltip(f, f.row.lastShown + 1 until f.tabs.size)
            })
            Hover.OnChip -> tooltip(c, f, mouseX, chipTooltip(f))
            null -> if (f.viewing == PM && !f.target.pm && f.recentPeer == null) {
                val hint = "输入 /msg <玩家> 发起私聊"
                val y = f.top - LINE - 1
                c.fill(EDGE, y - 1, EDGE + 6 + c.font.width(hint), f.top, BG_SELECTED)
                c.text(hint, EDGE + 3, y, TEXT_SOFT)
            }
        }
    }

    private fun drawTab(c: ChatTabCanvas, f: Frame, p: ChatTabLayout.Placed, hovered: Boolean) {
        val t = f.tabs[p.index]
        val selected = p.index == f.selected
        val x1 = p.x
        val x2 = p.x + p.width
        val y1 = f.top
        c.fill(x1, y1, x2, y1 + ROW_HEIGHT, if (selected) BG_SELECTED else if (hovered) BG_HOVER else BG)
        val line = if (t.muted) MUTED_LINE else t.color
        if (selected) c.fill(x1, y1, x2, y1 + 2, line)
        else c.fill(x1, y1, x2, y1 + 1, withAlpha(line, if (hovered) 0xFF else 0x90))
        val textColor = when {
            t.muted -> if (hovered) TEXT_DIM else TEXT_MUTED
            selected -> TEXT
            hovered -> TEXT_HOVER
            else -> TEXT_IDLE
        }
        val suffix = if (t.id == PM) DROP else ""
        val title = ellipsize(c.font, t.label, p.labelWidth - c.font.width(suffix))
        c.text(title, x1 + PAD, y1 + TEXT_Y, textColor)
        if (suffix.isNotEmpty() && p.labelWidth >= c.font.width(suffix))
            c.text(suffix, x1 + PAD + p.labelWidth - c.font.width(suffix), y1 + TEXT_Y, textColor)
        var bx = x1 + PAD + p.labelWidth + BADGE_GAP
        t.badge?.let { badge ->
            c.fill(bx, y1 + 2, bx + c.font.width(badge) + 4, y1 + ROW_HEIGHT - 1, BADGE_BG)
            c.text(badge, bx + 2, y1 + TEXT_Y, TEXT)
            bx += c.font.width(badge) + 4 + BADGE_GAP
        }
        t.mention?.let { c.text(it, bx, y1 + TEXT_Y, MENTION) }
    }

    private fun drawArrow(c: ChatTabCanvas, f: Frame, x: Int, glyph: String, hidden: IntRange, hovered: Boolean) {
        val y = f.top
        c.fill(x, y, x + ARROW_WIDTH, y + ROW_HEIGHT, if (hovered) BG_HOVER else BG)
        // 被藏起来的页签里有未读时，箭头变成徽标色。
        val unread = hidden.any { f.tabs[it].badge != null }
        if (unread) c.fill(x, y, x + ARROW_WIDTH, y + 1, BADGE_BG)
        val mentions = hidden.any { f.tabs[it].mentions > 0 }
        val color = if (mentions) MENTION else if (unread) BADGE_BG else if (hovered) TEXT else TEXT_IDLE
        c.text(glyph, x + (ARROW_WIDTH - c.font.width(glyph) + 1) / 2, y + TEXT_Y, color)
    }

    private fun drawChip(c: ChatTabCanvas, f: Frame, chip: Chip, hovered: Boolean) {
        val y = f.top
        val target = f.target
        c.fill(chip.x, y, chip.x + chip.width, y + ROW_HEIGHT, if (hovered) BG_HOVER else BG)
        c.fill(chip.x, y, chip.x + 2, y + ROW_HEIGHT, if (target.blocked) WARN else target.color)
        var x = chip.x + 5
        chip.prefix?.let {
            c.text(it, x, y + TEXT_Y, if (target.blocked) WARN else TEXT_DIM)
            x += c.font.width(it) + 4
        }
        c.text(chip.name, x, y + TEXT_Y, if (target.blocked) TEXT_MUTED else target.color)
    }

    // ---- 提示 ----------------------------------------------------------------------------------------

    private class Line(val text: String, val color: Int)

    private fun tabTooltip(f: Frame, t: Tab, selected: Boolean): List<Line> = buildList {
        add(Line(t.label, if (t.muted) TEXT_SOFT else t.color))
        if (!t.isChannel) add(Line("所有频道的消息都在这里", TEXT_SOFT))
        if (selected) add(Line("正在查看", TEXT_SOFT))
        if (t.id == PM) add(Line("点 ▾ 查看联系人或发起新私聊", TEXT_SOFT))
        if (t.mentions > 0) add(Line("有 ${t.mentions} 条消息 @你", MENTION))
        if (t.unread > 0) add(Line("未读 ${t.unread} 条", TEXT_SOFT))
        if (t.muted) add(Line("已静音：不再接收这个频道的新消息", TEXT_SOFT))
        if (t.isChannel && !t.canSpeak) add(Line("只读频道：不能在此发言", WARN))
        else if (t.isChannel && t.id == f.activeId && !f.target.pm) add(Line("你的发言会进入这个频道", TEXT_SOFT))
        add(Line(if (t.isChannel && t.id != PM) "左键切换 · 右键" + (if (t.muted) "恢复" else "静音") else "左键切换", TEXT_DIM))
        if (selected && t.isChannel && !t.muted && t.id != PM) add(Line("再次点击刷新最近历史", TEXT_DIM))
        add(Line(
            if (t.id == PM && ChatTabs.state.contacts.isNotEmpty()) "滚轮切换私聊对象 · Alt + ← / → 切换页签"
            else "滚轮或 Alt + ← / → 切换页签",
            TEXT_DIM,
        ))
    }

    private fun arrowTooltip(f: Frame, hidden: IntRange): List<Line> = buildList {
        add(Line("还有 ${hidden.count()} 个页签", TEXT))
        val unread = hidden.filter { f.tabs[it].badge != null }
        val mentions = hidden.filter { f.tabs[it].mentions > 0 }
        if (mentions.isNotEmpty()) add(Line("@你：" + mentions.joinToString("、") { f.tabs[it].label }, MENTION))
        if (unread.isNotEmpty()) add(Line("有未读：" + unread.joinToString("、") { f.tabs[it].label }, BADGE_BG))
        add(Line("点击翻看更多页签 · 也可用滚轮", TEXT_DIM))
    }

    private fun chipTooltip(f: Frame): List<Line> = buildList {
        val target = f.target
        when {
            target.pm && target.blocked -> add(Line("${target.name}：${target.prefix} · 暂不发送私聊", WARN))
            target.pm -> {
                add(Line("私聊中：消息只发给 ${target.name}", PM_COLOR))
            }
            target.blocked -> add(Line("你当前不能在「${target.name}」发言", WARN))
            else -> add(Line("消息将发往「${target.name}」", target.color))
        }
        val viewing = f.tabs.getOrNull(f.selected)
        if (viewing != null && viewing.isChannel && !target.pm && viewing.id != f.activeId) {
            add(Line("正在查看「${viewing.label}」，发言仍进入「${target.name}」", TEXT_SOFT))
        }
        if (!target.pm) f.recentPeer?.let { add(Line("最近私聊：$it", TEXT_SOFT)) }
        add(Line("发言目标以服务端确认为准", TEXT_DIM))
        add(Line("以 / 开头的命令不受页签影响", TEXT_DIM))
    }

    /** 自绘提示框：Fabric 的 after 事件在原版延迟 tooltip 之后触发，原版 setTooltipForNextFrame 来不及显示。 */
    private fun tooltip(c: ChatTabCanvas, f: Frame, mouseX: Int, lines: List<Line>) {
        if (lines.isEmpty()) return
        val w = (lines.maxOf { c.font.width(it.text) } + 8).coerceAtMost(f.screenWidth - EDGE * 2)
        val h = lines.size * LINE + 5
        val x = (mouseX - 6).coerceAtMost(f.screenWidth - EDGE - w).coerceAtLeast(EDGE)
        val y = (f.top - 3 - h).coerceAtLeast(EDGE)
        c.fill(x, y, x + w, y + h, TOOLTIP_BG)
        c.fill(x, y, x + w, y + 1, TOOLTIP_EDGE)
        c.fill(x, y + h - 1, x + w, y + h, TOOLTIP_EDGE)
        c.fill(x, y + 1, x + 1, y + h - 1, TOOLTIP_EDGE)
        c.fill(x + w - 1, y + 1, x + w, y + h - 1, TOOLTIP_EDGE)
        lines.forEachIndexed { i, line -> c.text(ellipsize(c.font, line.text, w - 8), x + 4, y + 3 + i * LINE, line.color) }
    }

    /** 按像素宽度截断，放不下时以“…”结尾。 */
    private fun ellipsize(font: Font, s: String, maxWidth: Int): String {
        if (font.width(s) <= maxWidth) return s
        val dots = "…"
        val room = maxWidth - font.width(dots)
        if (room <= 0) return ""
        return font.plainSubstrByWidth(s, room) + dots
    }
}
