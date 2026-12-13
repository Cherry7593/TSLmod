package cn.zenoxs.tslmod.client.beacon

import cn.zenoxs.tslmod.beacon.BeaconBoundaryGeometry
import cn.zenoxs.tslmod.beacon.BeaconCore
import cn.zenoxs.tslmod.beacon.BeaconPacket
import cn.zenoxs.tslmod.beacon.BeaconSelectionDraft
import cn.zenoxs.tslmod.beacon.BeaconTerrainMap
import cn.zenoxs.tslmod.beacon.BeaconText
import cn.zenoxs.tslmod.beacon.BeaconUiCodec
import cn.zenoxs.tslmod.beacon.BeaconViewport
import cn.zenoxs.tslmod.beacon.BoundaryOutline
import cn.zenoxs.tslmod.beacon.CellState
import cn.zenoxs.tslmod.beacon.ChunkCoord
import cn.zenoxs.tslmod.beacon.ChunkOffset
import cn.zenoxs.tslmod.beacon.CoreType
import cn.zenoxs.tslmod.beacon.EditResult
import cn.zenoxs.tslmod.beacon.NoticeKind
import com.mojang.blaze3d.platform.InputConstants
import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import net.minecraft.client.Minecraft
import net.minecraft.client.gui.screens.Screen
import net.minecraft.client.input.KeyEvent
import net.minecraft.client.input.MouseButtonEvent
import net.minecraft.client.renderer.texture.DynamicTexture
import net.minecraft.network.chat.Component
import net.minecraft.resources.Identifier
import net.minecraft.resources.ResourceKey
import net.minecraft.util.Mth
import net.minecraft.world.level.Level
//? if >=26.1 {
import net.minecraft.client.gui.GuiGraphicsExtractor as Gfx
//?} else {
/*import net.minecraft.client.gui.GuiGraphics as Gfx
*///?}

/**
 * 信标核心工作台：左侧 5 枚核心插槽，右侧 25×25 全景区块选区画布（本地草稿，一键保存）。
 *
 * 所有状态以服务端快照为准；核心装卸实时发包，选区先在本地编辑，[BeaconSelectionDraft] 负责撤销/重做与快照合并。
 */
internal class BeaconWorkbenchScreen private constructor(private var snap: BeaconPacket.Snapshot) : Screen(Component.literal(TITLE)) {

    // ---- 状态 ----------------------------------------------------------------------------------------

    private enum class Tool { BRUSH, RECT }

    val sessionId get() = snap.sessionId
    private val draft = BeaconSelectionDraft(snap.maxDistanceChunks, snap.maxSelectedChunks, snap.selectedOffsets)
    private val view = BeaconViewport()
    private val dimension: ResourceKey<Level>? = Minecraft.getInstance().level?.dimension()
    private var tool = Tool.BRUSH
    private var confirmUninstall = false
    private var confirmClose = false
    private var savePending = false
    private var saveAt = 0L
    /** 已请求切换原版菜单：若随后被原版界面顶替，不再回发 close（会话已交给原版菜单）。 */
    private var fallbackRequested = false
    private var pendingCore: CoreType? = null
    private var pendingAt = 0L
    private var hint: String? = null
    private var hintColor = TEXT_SECONDARY
    private var hintUntil = 0L
    private var limitFlashUntil = 0L
    private var needsFit = true
    /** 已经不需要（或不能）再给服务端发 `close`：已发送、服务端关闭、回退原版或被新会话替换。 */
    private var closeHandled = false

    private var panning = false
    private var rectStart: ChunkOffset? = null
    private var rectEnd: ChunkOffset? = null
    private var rectErase = false

    private var outlineOf: Set<ChunkOffset>? = null
    private var outline = BoundaryOutline(emptyList(), emptyList())

    private val bound get() = snap.bound
    private val anyInstalled get() = snap.cores.any { it.installed }
    private val canSave get() = bound && anyInstalled
    private val editable get() = canSave

    // ---- 布局 ----------------------------------------------------------------------------------------

    private class Box(val x: Int, val y: Int, val w: Int, val h: Int) {
        val right get() = x + w
        val bottom get() = y + h
        fun contains(mx: Double, my: Double) = mx >= x && my >= y && mx < right && my < bottom
        fun contains(mx: Int, my: Int) = contains(mx.toDouble(), my.toDouble())
    }

    private enum class Style { NORMAL, ACTIVE, PRIMARY, DANGER, SUCCESS, DISABLED }

    private sealed interface Action {
        data object Close : Action
        data class Install(val core: CoreType) : Action
        data class Remove(val core: CoreType) : Action
        data object UninstallAsk : Action
        data object UninstallYes : Action
        data object UninstallNo : Action
        data object Preview : Action
        data object Vanilla : Action
        data class PickTool(val tool: Tool) : Action
        data class Radius(val radius: Int) : Action
        data object Clear : Action
        data object Undo : Action
        data object Redo : Action
        data object Locate : Action
        data object Reset : Action
        data object Save : Action
        data object SaveAndClose : Action
        data object Discard : Action
        data object KeepEditing : Action
    }

    private class Button(val action: Action, val box: Box, val label: String, val style: Style, val tooltip: String? = null) {
        val enabled get() = style != Style.DISABLED
    }

    private class Card(val core: BeaconCore, val box: Box, val descLines: List<String>, val truncated: Boolean, val twoLine: Boolean)

    private class Ui(
        val box: Box,
        val canvas: Box,
        val buttons: List<Button>,
        val modal: List<Button>,
        val modalBox: Box?,
        val cards: List<Card>,
        val coresTitleY: Int?,
        val confirmTextAt: Pair<Int, Int>?,
        val subtitle: String,
        val subtitleFull: Boolean,
        val quota: String,
        val quotaX: Int,
        val badge: String,
        val badgeColor: Int,
        val badgeX: Int,
        val legend: List<Pair<Int, Int>>,
        val statusLines: List<String>,
        val statusColor: Int,
        val statusY: Int,
    )

    private fun label(action: Action, label: String, style: Style, x: Int, y: Int, w: Int, tooltip: String? = null) =
        Button(action, Box(x, y, w, BUTTON_H), label, style, tooltip)

    private fun buttonWidth(text: String) = font.width(text) + 10

    private data class LayoutKey(
        val width: Int, val height: Int, val snapshot: BeaconPacket.Snapshot,
        val size: Int, val dirty: Boolean, val canUndo: Boolean, val canRedo: Boolean,
        val tool: Tool, val confirmUninstall: Boolean, val confirmClose: Boolean,
        val savePending: Boolean, val pendingCore: CoreType?, val previewOn: Boolean,
        val status: Pair<String, Int>,
    )

    private var cachedLayout: Pair<LayoutKey, Ui>? = null

    private fun layout(): Ui {
        val key = LayoutKey(width, height, snap, draft.size, draft.dirty, draft.canUndo, draft.canRedo,
            tool, confirmUninstall, confirmClose, savePending, pendingCore, BeaconBoundaryRenderer.isShowing(snap), statusText())
        cachedLayout?.let { if (it.first == key) return it.second }
        return buildLayout(key).also { cachedLayout = key to it }
    }

    private fun buildLayout(key: LayoutKey): Ui {
        val boxW = min(MAX_W, width - 24).coerceAtLeast(min(width - 4, 296))
        val boxH = min(MAX_H, height - 24).coerceAtLeast(min(height - 4, 200))
        val x0 = (width - boxW) / 2
        val y0 = (height - boxH) / 2
        val box = Box(x0, y0, boxW, boxH)
        val buttons = ArrayList<Button>()

        // 标题栏
        val closeBox = Box(box.right - 16, y0 + 4, 12, 12)
        buttons += Button(Action.Close, closeBox, "×", Style.NORMAL)
        val (badge, badgeColor) = when {
            !snap.bound -> "● 待绑定（装入任意核心即可启用）" to ACCENT_SKY
            snap.active -> "● 生效中（${snap.tier} 层底座）" to ACCENT_MINT
            else -> "● 未激活（请先激活原版信标效果）" to ACCENT_ORANGE
        }
        val badgeX = closeBox.x - 8 - font.width(badge)
        val max = snap.maxSelectedChunks
        val quota = if (draft.dirty) "已选区块 ${draft.size} / $max（未保存）" else "已选区块 ${draft.baseline.size} / $max"
        val quotaX = box.right - 8 - font.width(quota)
        val coords = "坐标 ${snap.beaconX}, ${snap.beaconY}, ${snap.beaconZ}"
        val fullSubtitle = if (snap.bound) "$coords · 主人 ${snap.ownerName ?: "-"}" else "$coords · 尚未装入核心"
        val subtitleRoom = quotaX - 10 - (x0 + 10)
        val subtitle = ellipsize(fullSubtitle, subtitleRoom)

        val top = y0 + HEADER_H + 4
        val bottom = box.bottom - 6
        val leftW = max(LEFT_MIN, boxW * 34 / 100).coerceAtMost(boxW - 150)
        val lx = x0 + 6
        val lw = leftW - 6
        val rx = x0 + leftW + 6
        val rw = box.right - 6 - rx

        // 左侧底部按钮
        val rowB = bottom - BUTTON_H
        val rowA = rowB - 3 - BUTTON_H
        var confirmTextAt: Pair<Int, Int>? = null
        if (confirmUninstall) {
            val noW = buttonWidth("取消"); val yesW = buttonWidth("确认")
            buttons += label(Action.UninstallNo, "取消", Style.NORMAL, lx + lw - noW, rowA, noW)
            buttons += label(Action.UninstallYes, "确认", Style.DANGER, lx + lw - noW - 3 - yesW, rowA, yesW)
            confirmTextAt = lx + 2 to rowA + 3
        } else {
            val half = (lw - 3) / 2
            val uninstallStyle = if (anyInstalled && pendingCore == null) Style.DANGER else Style.DISABLED
            buttons += label(Action.UninstallAsk, "全部卸下", uninstallStyle, lx, rowA, half)
            buttons += label(Action.Vanilla, "切换原版菜单", Style.NORMAL, lx + lw - half, rowA, half)
        }
        val previewOn = key.previewOn
        buttons += label(Action.Preview, if (previewOn) BeaconBoundaryRenderer.LABEL_ON else BeaconBoundaryRenderer.LABEL_OFF,
            if (!snap.bound) Style.DISABLED else if (previewOn) Style.ACTIVE else Style.NORMAL, lx, rowB, lw, PREVIEW_TIP)

        // 核心卡片
        val cardsBottom = rowA - 5
        val count = max(snap.cores.size, 1)
        val gap = 3
        val withTitle = (cardsBottom - top - 12 - gap * (count - 1)) / count >= 24
        val coresTop = if (withTitle) top + 12 else top
        val cardH = ((cardsBottom - coresTop - gap * (count - 1)) / count).coerceIn(20, 58)
        val cards = snap.cores.mapIndexed { i, core ->
            val cardBox = Box(lx, coresTop + i * (cardH + gap), lw, cardH)
            val twoLine = cardH >= 24
            val descRows = if (twoLine) (cardH - 26) / 10 else 0
            val wrapped = if (descRows > 0) BeaconText.wrap(core.description, lw - 12, font::width) else emptyList()
            val shown = wrapped.take(descRows).toMutableList()
            val truncated = wrapped.size > descRows
            if (truncated && shown.isNotEmpty()) shown[shown.lastIndex] = ellipsize(shown.last() + "…", lw - 12)
            val bw = CORE_BUTTON_W
            val by = cardBox.y + (min(cardH, 30) - BUTTON_H) / 2
            val (text, style) = when {
                core.installed -> "卸下" to Style.DANGER
                core.inventoryCount > 0 -> "装入" to Style.SUCCESS
                else -> "缺少核心" to Style.DISABLED
            }
            val action = if (core.installed) Action.Remove(core.type) else Action.Install(core.type)
            buttons += label(action, text, if (pendingCore != null) Style.DISABLED else style, cardBox.right - bw - 4, by, bw)
            Card(core, cardBox, shown, truncated || descRows == 0, twoLine)
        }

        // 右侧工具栏
        val tools = listOf(
            Triple(Action.PickTool(Tool.BRUSH), "涂抹", if (tool == Tool.BRUSH) Style.ACTIVE else Style.NORMAL),
            Triple(Action.PickTool(Tool.RECT), "框选", if (tool == Tool.RECT) Style.ACTIVE else Style.NORMAL),
            Triple(Action.Radius(1), "3×3", if (editable) Style.NORMAL else Style.DISABLED),
            Triple(Action.Radius(2), "5×5", if (editable) Style.NORMAL else Style.DISABLED),
            Triple(Action.Radius(4), "9×9", if (editable) Style.NORMAL else Style.DISABLED),
            Triple(Action.Clear, "清空", if (editable && draft.size > 0) Style.NORMAL else Style.DISABLED),
            Triple(Action.Undo, "撤销", if (draft.canUndo) Style.NORMAL else Style.DISABLED),
            Triple(Action.Redo, "重做", if (draft.canRedo) Style.NORMAL else Style.DISABLED),
            Triple(Action.Locate, "定位信标", Style.NORMAL),
            Triple(Action.Reset, "重置", if (draft.dirty) Style.NORMAL else Style.DISABLED),
        )
        val widths = tools.map { max(buttonWidth(it.second), 24) }
        val placed = BeaconText.flow(widths, rw, 2, 7, setOf(2, 6))
        tools.forEachIndexed { i, (action, text, style) ->
            val (row, x) = placed[i]
            buttons += label(action, text, style, rx + x, top + row * (BUTTON_H + 3), widths[i])
        }
        val toolRows = (placed.maxOfOrNull { it.first } ?: 0) + 1
        val canvasTop = top + toolRows * (BUTTON_H + 3) + 1

        // 底栏：图例 + 保存
        val saveW = listOf("保存选区", "已保存", "先装核心再选区").maxOf(::buttonWidth)
        val legendWidths = LEGEND.map { font.width(it.first + " " + it.third) }
        val legendPlaced = BeaconText.flow(legendWidths, rw - saveW - 8, 8)
        val legendRows = (legendPlaced.maxOfOrNull { it.first } ?: 0) + 1
        val barH = max(legendRows * 10, BUTTON_H)
        val barY = bottom - barH
        val (saveText, saveStyle) = when {
            !canSave -> "先装核心再选区" to Style.DISABLED
            !draft.dirty -> "已保存" to Style.DISABLED
            savePending -> "保存选区" to Style.DISABLED
            else -> "保存选区" to Style.PRIMARY
        }
        buttons += label(Action.Save, saveText, saveStyle, box.right - 6 - saveW, barY + (barH - BUTTON_H) / 2, saveW)
        val legend = legendPlaced.map { (row, x) -> (rx + x) to (barY + (barH - legendRows * 10) / 2 + row * 10 + 1) }

        // 状态条
        val (status, statusColor) = key.status
        val wrapped = BeaconText.wrap(status, rw, font::width)
        val statusLines = if (wrapped.size <= 2) wrapped else listOf(wrapped[0], ellipsize(wrapped[1] + "…", rw))
        val statusY = barY - 3 - statusLines.size * 10
        val canvas = Box(rx, canvasTop, rw, max(40, statusY - 3 - canvasTop))

        // 未保存关闭拦截
        var modal = emptyList<Button>()
        var modalBox: Box? = null
        if (confirmClose) {
            val labels = listOf(Action.SaveAndClose to "保存并关闭", Action.Discard to "放弃改动", Action.KeepEditing to "继续编辑")
            val bw = labels.map { buttonWidth(it.second) }
            val rowW = bw.sum() + 6 * (labels.size - 1)
            val mw = max(font.width(CONFIRM_CLOSE), rowW) + 24
            val mh = 46
            val mb = Box(x0 + (boxW - mw) / 2, y0 + (boxH - mh) / 2, mw, mh)
            var bx = mb.x + (mw - rowW) / 2
            modal = labels.mapIndexed { i, (action, text) ->
                val style = when (action) { Action.SaveAndClose -> Style.PRIMARY; Action.Discard -> Style.DANGER; else -> Style.NORMAL }
                label(action, text, style, bx, mb.y + 24, bw[i]).also { bx += bw[i] + 6 }
            }
            modalBox = mb
        }

        return Ui(box, canvas, buttons, modal, modalBox, cards, if (withTitle) top + 1 else null, confirmTextAt,
            subtitle, subtitle == fullSubtitle, quota, quotaX, badge, badgeColor, badgeX, legend, statusLines, statusColor, statusY)
    }

    private fun statusText(): Pair<String, Int> {
        val now = System.currentTimeMillis()
        hint?.takeIf { now < hintUntil }?.let { return it to hintColor }
        val notice = snap.notice
        if (notice != null && snap.noticeKind != NoticeKind.NONE) return notice to noticeColor(snap.noticeKind)
        if (notice != null) return notice to TEXT_SECONDARY
        return MICRO_HINT to TEXT_WEAK
    }

    private fun noticeColor(kind: NoticeKind) = when (kind) {
        NoticeKind.SUCCESS -> ACCENT_MINT
        NoticeKind.WARNING -> ACCENT_ORANGE
        NoticeKind.ERROR -> ACCENT_CORAL
        NoticeKind.INFO -> ACCENT_SKY
        NoticeKind.NONE -> TEXT_SECONDARY
    }

    private fun showHint(text: String, color: Int) {
        hint = text; hintColor = color; hintUntil = System.currentTimeMillis() + 3500
    }

    // ---- 绘制 ----------------------------------------------------------------------------------------

    //? if >=26.1 {
    override fun extractRenderState(graphics: Gfx, mouseX: Int, mouseY: Int, partialTick: Float) {
        super.extractRenderState(graphics, mouseX, mouseY, partialTick)
        draw(BeaconGfx(graphics, font), mouseX, mouseY)
    }
    //?} else {
    /*override fun render(graphics: Gfx, mouseX: Int, mouseY: Int, partialTick: Float) {
        super.render(graphics, mouseX, mouseY, partialTick)
        draw(BeaconGfx(graphics, font), mouseX, mouseY)
    }
    *///?}

    override fun isPauseScreen() = false

    private fun draw(g: BeaconGfx, mx: Int, my: Int) {
        val ui = layout()
        val c = ui.canvas
        if (needsFit) { fitView(c); needsFit = false } else view.clamp(c.w, c.h)
        val modalOpen = ui.modalBox != null
        val hx = if (modalOpen) -1 else mx
        val hy = if (modalOpen) -1 else my
        val b = ui.box

        // 底板
        g.fill(b.x, b.y, b.right, b.bottom, PANEL_BG)
        g.border(b.x, b.y, b.right, b.bottom, PANEL_EDGE)

        // 标题栏
        g.fill(b.x + 6, b.y + 6, b.x + 8, b.y + 15, ACCENT_GOLD)
        g.text(TITLE, b.x + 11, b.y + 6, TEXT_PRIMARY)
        g.text(ui.subtitle, b.x + 11, b.y + 18, TEXT_SECONDARY)
        g.fill(ui.badgeX - 4, b.y + 4, ui.badgeX + g.width(ui.badge) + 4, b.y + 16, withAlpha(ui.badgeColor, 0x22))
        g.text(ui.badge, ui.badgeX, b.y + 6, ui.badgeColor)
        val now = System.currentTimeMillis()
        val flashing = now < limitFlashUntil
        g.text(ui.quota, ui.quotaX, b.y + 17, if (flashing) ACCENT_CORAL else if (draft.dirty) ACCENT_GOLD else TEXT_SECONDARY)
        val barW = g.width(ui.quota)
        g.fill(ui.quotaX, b.y + 27, ui.quotaX + barW, b.y + 29, 0x30FFFFFF)
        val ratio = if (snap.maxSelectedChunks > 0) min(1f, draft.size / snap.maxSelectedChunks.toFloat()) else 0f
        g.fill(ui.quotaX, b.y + 27, ui.quotaX + (barW * ratio).toInt(), b.y + 29,
            if (flashing || (ratio >= 1f && snap.maxSelectedChunks > 0)) ACCENT_CORAL else if (draft.dirty) ACCENT_GOLD else ACCENT_MINT)
        g.fill(b.x + 1, b.y + HEADER_H, b.right - 1, b.y + HEADER_H + 1, 0x18FFFFFF)

        // 左侧：核心插槽
        ui.coresTitleY?.let { g.text("核心插槽", b.x + 8, it, TEXT_WEAK) }
        for (card in ui.cards) drawCard(g, card, hx, hy)
        ui.confirmTextAt?.let { (x, y) -> g.text("确认全部卸下？", x, y, ACCENT_CORAL) }

        // 右侧：画布
        g.fill(c.x - 1, c.y - 1, c.right + 1, c.bottom + 1, 0x30FFFFFF)
        drawCanvas(g, c, hx, hy)

        // 状态条与图例
        ui.statusLines.forEachIndexed { i, line -> g.text(line, c.x, ui.statusY + i * 10 + 1, ui.statusColor) }
        LEGEND.forEachIndexed { i, (glyph, color, text) ->
            val (x, y) = ui.legend[i]
            g.text(glyph, x, y, color)
            g.text(text, x + g.width("$glyph "), y, TEXT_SECONDARY)
        }

        for (button in ui.buttons) drawButton(g, button, hx, hy)

        // 浮层：悬停信息卡 / 提示
        if (!modalOpen) {
            val hovered = ui.buttons.firstOrNull { it.box.contains(mx, my) }
            when {
                hovered?.tooltip != null -> tooltip(g, BeaconText.wrap(hovered.tooltip, 200, font::width).map { it to TEXT_PRIMARY }, mx, my)
                hovered == null && c.contains(mx, my) && !panning -> hoverCell(g, c, mx, my)
                hovered == null && !ui.subtitleFull && my >= b.y + 16 && my < b.y + 28 && mx >= b.x + 10 && mx < ui.quotaX -> {
                    val full = if (snap.bound) "坐标 ${snap.beaconX}, ${snap.beaconY}, ${snap.beaconZ} · 主人 ${snap.ownerName ?: "-"}"
                    else "坐标 ${snap.beaconX}, ${snap.beaconY}, ${snap.beaconZ} · 尚未装入核心"
                    tooltip(g, listOf(full to TEXT_PRIMARY), mx, my)
                }
                hovered == null -> ui.cards.firstOrNull { it.box.contains(mx, my) && it.truncated }?.let { card ->
                    val lines = buildList {
                        add(card.core.name to TEXT_PRIMARY)
                        addAll(BeaconText.wrap(card.core.description, 200, font::width).map { it to TEXT_SECONDARY })
                        if (!card.twoLine) add(coreStatus(card.core))
                    }
                    tooltip(g, lines, mx, my)
                }
            }
        }

        ui.modalBox?.let { mb ->
            g.fill(b.x, b.y, b.right, b.bottom, 0xB0000000.toInt())
            g.fill(mb.x, mb.y, mb.right, mb.bottom, CARD_BG_SOLID)
            g.border(mb.x, mb.y, mb.right, mb.bottom, withAlpha(ACCENT_GOLD, 0x90))
            g.text(CONFIRM_CLOSE, mb.x + (mb.w - g.width(CONFIRM_CLOSE)) / 2, mb.y + 8, TEXT_PRIMARY)
            for (button in ui.modal) drawButton(g, button, mx, my)
        }
    }

    private fun coreStatus(core: BeaconCore): Pair<String, Int> = when {
        core.installed -> "生效中" to ACCENT_MINT
        core.inventoryCount > 0 -> "背包现有 ×${core.inventoryCount}" to TEXT_SECONDARY
        else -> "背包暂无此核心" to TEXT_WEAK
    }

    private fun drawCard(g: BeaconGfx, card: Card, mx: Int, my: Int) {
        val b = card.box
        val core = card.core
        val accent = coreColor(core.type)
        g.fill(b.x, b.y, b.right, b.bottom, CARD_BG)
        if (b.contains(mx, my)) g.fill(b.x, b.y, b.right, b.bottom, HOVER)
        g.border(b.x, b.y, b.right, b.bottom, if (core.installed) withAlpha(accent, 0x70) else 0x18FFFFFF)
        g.fill(b.x, b.y, b.x + 2, b.bottom, if (core.installed) accent else withAlpha(accent, 0x50))
        val textRoom = b.w - CORE_BUTTON_W - 14
        val (status, statusColor) = coreStatus(core)
        if (card.twoLine) {
            g.text(ellipsize(core.name, textRoom), b.x + 6, b.y + 4, TEXT_PRIMARY)
            g.text(ellipsize(status, textRoom), b.x + 6, b.y + 14, statusColor)
            card.descLines.forEachIndexed { i, line -> g.text(line, b.x + 6, b.y + 26 + i * 10, TEXT_WEAK) }
        } else {
            val y = b.y + (b.h - 8) / 2
            g.text(ellipsize(core.name, textRoom), b.x + 6, y, if (core.installed) ACCENT_MINT else TEXT_PRIMARY)
        }
    }

    private fun drawButton(g: BeaconGfx, b: Button, mx: Int, my: Int) {
        val box = b.box
        val hovered = b.enabled && box.contains(mx, my)
        val (bg, edge, text) = when (b.style) {
            Style.NORMAL -> Triple(if (hovered) 0xCC2F3841.toInt() else 0xCC232A31.toInt(), 0x30FFFFFF, TEXT_PRIMARY)
            Style.ACTIVE -> Triple(if (hovered) 0x556FDB8A else 0x3A6FDB8A, 0xC06FDB8A.toInt(), TEXT_PRIMARY)
            Style.PRIMARY -> Triple(if (hovered) 0xFFFFE27A.toInt() else ACCENT_GOLD, 0, 0xFF1B1F23.toInt())
            Style.DANGER -> Triple(if (hovered) 0xCC3A2424.toInt() else 0xCC2A1D1D.toInt(), 0x80FF6B5E.toInt(), ACCENT_CORAL)
            Style.SUCCESS -> Triple(if (hovered) 0xCC24382B.toInt() else 0xCC1E2B23.toInt(), 0x806FDB8A.toInt(), ACCENT_MINT)
            Style.DISABLED -> Triple(0x80191E23.toInt(), 0x18FFFFFF, TEXT_WEAK)
        }
        if (b.action == Action.Close) {
            if (hovered) g.fill(box.x, box.y, box.right, box.bottom, 0x60FF6B5E)
            g.text("×", box.x + (box.w - g.width("×") + 1) / 2, box.y + 2, if (hovered) TEXT_PRIMARY else TEXT_SECONDARY)
            return
        }
        g.fill(box.x, box.y, box.right, box.bottom, bg)
        if (edge != 0) g.border(box.x, box.y, box.right, box.bottom, edge)
        val shown = ellipsize(b.label, box.w - 4)
        g.text(shown, box.x + (box.w - g.width(shown) + 1) / 2, box.y + 3, text)
    }

    private class TerrainTexture {
        val map = BeaconTerrainMap()
        val texture = DynamicTexture("TSLmod beacon terrain", BeaconTerrainMap.SIDE, BeaconTerrainMap.SIDE, false)
    }

    private var terrainTexture: TerrainTexture? = null

    private fun drawTerrain(g: BeaconGfx, xs: IntArray, zs: IntArray) {
        val side = BeaconTerrainMap.SIDE
        // 四版均由 DynamicTexture 分配 NativeImage，默认 NEAREST；setPixel 直接接收 ARGB。
        val terrain = terrainTexture ?: TerrainTexture().also {
            Minecraft.getInstance().textureManager.register(TERRAIN_ID, it.texture)
            terrainTexture = it
        }
        terrain.map.bake(BeaconTerrain.cache, snap.beaconChunkX, snap.beaconChunkZ)?.let { pixels ->
            val image = checkNotNull(terrain.texture.pixels)
            for (y in 0 until side) for (x in 0 until side) image.setPixel(x, y, pixels[y * side + x])
            terrain.texture.upload()
        }
        g.blit(TERRAIN_ID, xs.first(), zs.first(), xs.last(), zs.last())
    }

    private fun drawCanvas(g: BeaconGfx, c: Box, mx: Int, my: Int) {
        g.fill(c.x, c.y, c.right, c.bottom, CANVAS_BG)
        g.scissor(c.x, c.y, c.right, c.bottom)
        try {
            val cell = view.cellSize(c.w, c.h)
            val r = BeaconUiCodec.GRID_RADIUS
            val xs = BeaconTerrainMap.edges(view.cellLeft(-r, c.x, c.w, c.h), view.cellLeft(r + 1, c.x, c.w, c.h))
            val zs = BeaconTerrainMap.edges(view.cellTop(-r, c.y, c.w, c.h), view.cellTop(r + 1, c.y, c.w, c.h))
            drawTerrain(g, xs, zs)
            for (zi in 0..r * 2) {
                val top = zs[zi]; val bottom = zs[zi + 1]
                if (bottom <= c.y || top >= c.bottom) continue
                for (xi in 0..r * 2) {
                    val left = xs[xi]; val right = xs[xi + 1]
                    if (right <= c.x || left >= c.right) continue
                    val o = ChunkOffset(xi - r, zi - r)
                    if (!draft.inRange(o)) { g.fill(left, top, right, bottom, 0xA0000000.toInt()); continue }
                    when (draft.stateOf(o)) {
                        CellState.SELECTED -> g.fill(left, top, right, bottom, 0x406FDB8A)
                        CellState.ADDED -> {
                            g.fill(left, top, right, bottom, 0x55FFD84D)
                            if (cell >= 6f) g.border(left, top, right, bottom, 0xB0FFD84D.toInt())
                        }
                        CellState.REMOVED -> {
                            g.fill(left, top, right, bottom, 0x38FF6B5E)
                            if (cell >= 6f) g.dashed(left, top, right, bottom, 0xD0FF6B5E.toInt()) else g.border(left, top, right, bottom, 0xA0FF6B5E.toInt())
                        }
                        CellState.NONE -> {}
                    }
                }
            }
            // 区块分界细线
            if (cell >= 6f) {
                for (x in xs) g.fill(x, max(c.y, zs.first()), x + 1, min(c.bottom, zs.last()), 0x1A000000)
                for (z in zs) g.fill(max(c.x, xs.first()), z, min(c.right, xs.last()), z + 1, 0x1A000000)
            }
            // 草稿外轮廓（亮绿外边，无内部格线）
            val current = draft.draft
            if (outlineOf != current) {
                outlineOf = current.toSet()
                outline = BeaconBoundaryGeometry.outline(current.mapTo(HashSet()) { ChunkCoord(it.dx, it.dz) })
            }
            val t = if (cell >= 10f) 2 else 1
            for (s in outline.segments) {
                if (s.alongX) {
                    val y = zs[s.z1 + r]
                    g.fill(xs[s.x1 + r], y - t / 2, xs[s.x2 + r] + (t + 1) / 2, y + (t + 1) / 2, ACCENT_MINT)
                } else {
                    val x = xs[s.x1 + r]
                    g.fill(x - t / 2, zs[s.z1 + r], x + (t + 1) / 2, zs[s.z2 + r] + (t + 1) / 2, ACCENT_MINT)
                }
            }
            // 框选预览
            val rs = rectStart; val re = rectEnd
            if (rs != null && re != null) {
                val x1 = xs[min(rs.dx, re.dx) + r]; val x2 = xs[max(rs.dx, re.dx) + r + 1]
                val y1 = zs[min(rs.dz, re.dz) + r]; val y2 = zs[max(rs.dz, re.dz) + r + 1]
                val color = if (rectErase) ACCENT_CORAL else ACCENT_GOLD
                g.fill(x1, y1, x2, y2, withAlpha(color, 0x30))
                g.dashed(x1, y1, x2, y2, color, 3)
            }
            // 悬停格
            if (c.contains(mx, my) && !panning) view.cellAt(mx.toDouble(), my.toDouble(), c.x, c.y, c.w, c.h)?.let { o ->
                val x1 = xs[o.dx + r]; val x2 = xs[o.dx + r + 1]; val y1 = zs[o.dz + r]; val y2 = zs[o.dz + r + 1]
                g.fill(x1, y1, x2, y2, HOVER)
                g.border(x1, y1, x2, y2, 0x90FFFFFF.toInt())
            }
            // 信标中心
            val bx = view.cellLeft(0, c.x, c.w, c.h) + ((snap.beaconX and 15) + 0.5f) / 16f * cell
            val by = view.cellTop(0, c.y, c.w, c.h) + ((snap.beaconZ and 15) + 0.5f) / 16f * cell
            g.fill(bx.toInt() - 3, by.toInt() - 3, bx.toInt() + 4, by.toInt() + 4, 0x50FFD84D)
            g.text(DIAMOND, (bx - g.width(DIAMOND) / 2f).toInt() + 1, (by - 4f).toInt(), ACCENT_GOLD, shadow = true)
            // 玩家位置与朝向
            val mc = Minecraft.getInstance()
            val player = mc.player
            if (player != null && mc.level?.dimension() == dimension) {
                val px = view.cellLeft(0, c.x, c.w, c.h) + (player.x / 16.0 - snap.beaconChunkX).toFloat() * cell
                val pz = view.cellTop(0, c.y, c.w, c.h) + (player.z / 16.0 - snap.beaconChunkZ).toFloat() * cell
                val angle = Math.toRadians(Mth.wrapDegrees(player.yRot - 180f).toDouble()).toFloat()
                g.rotated(px, pz, angle) { g.text(ARROW, -g.width(ARROW) / 2 + 1, -4, ACCENT_SKY, shadow = true) }
            }
        } finally {
            g.endScissor()
        }
    }

    private fun hoverCell(g: BeaconGfx, c: Box, mx: Int, my: Int) {
        val o = view.cellAt(mx.toDouble(), my.toDouble(), c.x, c.y, c.w, c.h) ?: return
        val cx = snap.beaconChunkX + o.dx; val cz = snap.beaconChunkZ + o.dz
        val (status, color) = when (draft.stateOf(o)) {
            CellState.SELECTED -> "已选中" to ACCENT_MINT
            CellState.NONE -> "未选中" to TEXT_SECONDARY
            CellState.ADDED -> "待新增（未保存）" to ACCENT_GOLD
            CellState.REMOVED -> "待取消（未保存）" to ACCENT_CORAL
        }
        tooltip(g, listOf(
            "区块 ($cx, $cz)" to TEXT_PRIMARY,
            "方块 X ${cx * 16}~${cx * 16 + 15} · Z ${cz * 16}~${cz * 16 + 15}" to TEXT_SECONDARY,
            status to color,
        ), mx, my)
    }

    private fun tooltip(g: BeaconGfx, lines: List<Pair<String, Int>>, mx: Int, my: Int) {
        if (lines.isEmpty()) return
        val w = min(lines.maxOf { g.width(it.first) } + 10, width - 8)
        val h = lines.size * 10 + 6
        var x = mx + 10
        if (x + w > width - 4) x = mx - 10 - w
        x = x.coerceIn(4, max(4, width - 4 - w))
        val y = (my + 10).let { if (it + h > height - 4) my - 6 - h else it }.coerceIn(4, max(4, height - 4 - h))
        g.fill(x, y, x + w, y + h, TOOLTIP_BG)
        g.border(x, y, x + w, y + h, PANEL_EDGE)
        lines.forEachIndexed { i, (text, color) -> g.text(ellipsize(text, w - 10), x + 5, y + 4 + i * 10, color) }
    }

    private fun ellipsize(s: String, maxWidth: Int): String {
        if (font.width(s) <= maxWidth) return s
        val dots = "…"
        val room = maxWidth - font.width(dots)
        if (room <= 0) return ""
        return font.plainSubstrByWidth(s.removeSuffix(dots), room) + dots
    }

    private fun fitView(c: Box) {
        val extent = draft.draft.maxOfOrNull { max(abs(it.dx), abs(it.dz)) } ?: 0
        view.fit(max(snap.defaultRadiusChunks, extent) + 1, c.w, c.h)
    }

    // ---- 输入 ----------------------------------------------------------------------------------------

    override fun mouseClicked(event: MouseButtonEvent, doubleClick: Boolean): Boolean {
        val ui = layout()
        val x = event.x(); val y = event.y()
        if (ui.modalBox != null) {
            if (event.button() == InputConstants.MOUSE_BUTTON_LEFT) ui.modal.firstOrNull { it.enabled && it.box.contains(x, y) }?.let { perform(it.action) }
            return true
        }
        val button = ui.buttons.firstOrNull { it.box.contains(x, y) }
        if (button != null) {
            if (event.button() == InputConstants.MOUSE_BUTTON_LEFT && button.enabled) perform(button.action)
            return true
        }
        val c = ui.canvas
        if (!c.contains(x, y)) return super.mouseClicked(event, doubleClick)
        when (event.button()) {
            InputConstants.MOUSE_BUTTON_LEFT -> {
                if (!editable) { showHint("先装核心再选区", ACCENT_ORANGE); return true }
                val cell = view.cellAt(x, y, c.x, c.y, c.w, c.h) ?: return true
                if (tool == Tool.RECT || event.hasShiftDown()) {
                    rectStart = cell; rectEnd = cell; rectErase = draft.contains(cell)
                } else {
                    report(draft.beginStroke(cell, erase = draft.contains(cell)))
                }
            }
            InputConstants.MOUSE_BUTTON_RIGHT, InputConstants.MOUSE_BUTTON_MIDDLE -> panning = true
        }
        return true
    }

    override fun mouseDragged(event: MouseButtonEvent, dx: Double, dy: Double): Boolean {
        val c = layout().canvas
        if (panning) { view.panByPixels(dx, dy, c.w, c.h); return true }
        if (rectStart != null) { rectEnd = clampedCell(c, event.x(), event.y()); return true }
        if (draft.stroking) {
            if (c.contains(event.x(), event.y())) report(draft.strokeTo(clampedCell(c, event.x(), event.y())))
            return true
        }
        return super.mouseDragged(event, dx, dy)
    }

    override fun mouseReleased(event: MouseButtonEvent): Boolean {
        var handled = false
        if (panning && event.button() != InputConstants.MOUSE_BUTTON_LEFT) { panning = false; handled = true }
        if (event.button() == InputConstants.MOUSE_BUTTON_LEFT) {
            val start = rectStart; val end = rectEnd
            if (start != null && end != null) {
                report(draft.applyRect(start, end, rectErase))
                handled = true
            }
            rectStart = null; rectEnd = null
            if (draft.stroking) { draft.endStroke(); handled = true }
        }
        return handled || super.mouseReleased(event)
    }

    override fun mouseScrolled(mouseX: Double, mouseY: Double, scrollX: Double, scrollY: Double): Boolean {
        val c = layout().canvas
        if (confirmClose || !c.contains(mouseX, mouseY) || scrollY == 0.0) return super.mouseScrolled(mouseX, mouseY, scrollX, scrollY)
        view.zoomAt(Math.pow(1.15, scrollY).toFloat(), mouseX, mouseY, c.x, c.y, c.w, c.h)
        return true
    }

    override fun keyPressed(event: KeyEvent): Boolean {
        if (event.isEscape) {
            if (confirmClose) confirmClose = false
            else if (confirmUninstall) confirmUninstall = false
            else requestClose()
            return true
        }
        if (confirmClose) return true
        val ctrl = event.hasControlDown() || event.hasControlDownWithQuirk()
        if (ctrl && event.key() == InputConstants.KEY_Z) { if (event.hasShiftDown()) perform(Action.Redo) else perform(Action.Undo); return true }
        if (ctrl && event.key() == InputConstants.KEY_Y) { perform(Action.Redo); return true }
        return super.keyPressed(event)
    }

    override fun onClose() = requestClose()

    override fun tick() {
        val now = System.currentTimeMillis()
        if (pendingCore != null && now - pendingAt > PENDING_MS) pendingCore = null
        if (savePending && now - saveAt > PENDING_MS) savePending = false
    }

    private fun clampedCell(c: Box, x: Double, y: Double): ChunkOffset {
        val r = BeaconUiCodec.GRID_RADIUS
        val mx = x.coerceIn(c.x.toDouble(), c.right - 1.0); val my = y.coerceIn(c.y.toDouble(), c.bottom - 1.0)
        return ChunkOffset(
            floor(view.offsetX(mx, c.x, c.w, c.h) + 0.5).toInt().coerceIn(-r, r),
            floor(view.offsetZ(my, c.y, c.w, c.h) + 0.5).toInt().coerceIn(-r, r),
        )
    }

    private fun report(result: EditResult) {
        if (result.limited) {
            showHint("已达到上限 ${snap.maxSelectedChunks} 个区块", ACCENT_ORANGE)
            limitFlashUntil = System.currentTimeMillis() + 1500
        }
    }

    private fun perform(action: Action) {
        val sid = sessionId
        when (action) {
            Action.Close -> requestClose()
            is Action.Install -> core(action.core, BeaconUiCodec.installCore(sid, action.core))
            is Action.Remove -> core(action.core, BeaconUiCodec.removeCore(sid, action.core))
            Action.UninstallAsk -> confirmUninstall = true
            Action.UninstallNo -> confirmUninstall = false
            Action.UninstallYes -> {
                confirmUninstall = false
                if (BeaconUiClient.send(BeaconUiCodec.uninstallAll(sid))) { pendingCore = snap.cores.firstOrNull { it.installed }?.type; pendingAt = System.currentTimeMillis() }
            }
            Action.Preview -> BeaconBoundaryRenderer.toggle(snap)
            Action.Vanilla -> if (BeaconUiClient.send(BeaconUiCodec.fallbackVanilla(sid))) fallbackRequested = true
            is Action.PickTool -> tool = action.tool
            is Action.Radius -> report(draft.fillRadius(action.radius))
            Action.Clear -> draft.clear()
            Action.Undo -> draft.undo()
            Action.Redo -> draft.redo()
            Action.Locate -> layout().canvas.let { fitView(it) }
            Action.Reset -> draft.reset()
            Action.Save -> save()
            // 保存没能发出（例如瞬时限流）就留在拦截条上，绝不悄悄丢掉改动；已在等回包则直接关闭。
            Action.SaveAndClose -> if (savePending || save()) closeNow()
            Action.Discard -> closeNow()
            Action.KeepEditing -> confirmClose = false
        }
    }

    private fun core(type: CoreType, bytes: ByteArray?) {
        if (BeaconUiClient.send(bytes)) { pendingCore = type; pendingAt = System.currentTimeMillis() }
    }

    private fun save(): Boolean {
        if (!canSave || !draft.dirty || savePending) return false
        if (!BeaconUiClient.send(BeaconUiCodec.saveChunks(sessionId, draft.draft))) return false
        savePending = true
        saveAt = System.currentTimeMillis()
        return true
    }

    private fun requestClose() {
        if (draft.dirty && canSave && !confirmClose) { confirmClose = true; return }
        closeNow()
    }

    private fun closeNow() {
        sendClose()
        BeaconMc.setScreen(Minecraft.getInstance(), null)
    }

    private fun sendClose() {
        if (closeHandled) return
        closeHandled = true
        BeaconUiClient.send(BeaconUiCodec.close(sessionId), force = true)
    }

    /** 被其他界面顶替（死亡、服务端打开别的菜单等）时也要通知服务端结束会话。 */
    override fun removed() {
        if (terrainTexture != null) {
            Minecraft.getInstance().textureManager.release(TERRAIN_ID)
            terrainTexture = null
        }
        if (draft.stroking) draft.endStroke()
        if (!fallbackRequested) sendClose()
        super.removed()
    }

    private fun applySnapshot(next: BeaconPacket.Snapshot) {
        snap = next
        draft.applyServer(next.selectedOffsets, next.maxDistanceChunks, next.maxSelectedChunks, next.bound, next.open)
        savePending = false
        pendingCore = null
        fallbackRequested = false // 同一会话仍在推快照：服务端没有切到原版菜单。
        if (next.open) {
            confirmClose = false; confirmUninstall = false; needsFit = true
            rectStart = null; rectEnd = null
            BeaconTerrain.sampleAround(next.beaconChunkX, next.beaconChunkZ, BeaconUiCodec.GRID_RADIUS)
        }
        if (!anyInstalled) confirmUninstall = false
        if (!next.bound) confirmClose = false
    }

    companion object {
        const val TITLE = "信标核心工作台"
        private const val CONFIRM_CLOSE = "选区改动尚未保存，确定放弃吗？"
        private const val MICRO_HINT = "左键涂抹 · Shift+拖动框选 · 右键拖动画布 · 滚轮缩放"
        private const val PREVIEW_TIP = "开启后在世界里用柔和光框标出已选区块外轮廓，方便走动核对范围"
        private const val DIAMOND = "◆"
        private const val ARROW = "▲"

        private const val MAX_W = 620
        private const val MAX_H = 370
        private const val HEADER_H = 31
        private const val LEFT_MIN = 175
        private const val BUTTON_H = 14
        private const val CORE_BUTTON_W = 48
        private const val PENDING_MS = 4000L

        private const val PANEL_BG = 0xE6101418.toInt()
        private const val PANEL_EDGE = 0x30FFFFFF
        private const val CARD_BG = 0xCC171D23.toInt()
        private const val CARD_BG_SOLID = 0xF2171D23.toInt()
        private const val HOVER = 0x24FFFFFF
        private const val CANVAS_BG = 0xFF0B0F12.toInt()
        private val TERRAIN_ID = Identifier.fromNamespaceAndPath("tslmod", "beacon/terrain")
        private const val TOOLTIP_BG = 0xF0101418.toInt()
        private const val TEXT_PRIMARY = 0xFFE7EDE9.toInt()
        private const val TEXT_SECONDARY = 0xFF9AA5AA.toInt()
        private const val TEXT_WEAK = 0xFF6B757B.toInt()
        private const val ACCENT_GOLD = 0xFFFFD84D.toInt()
        private const val ACCENT_MINT = 0xFF6FDB8A.toInt()
        private const val ACCENT_SKY = 0xFF7FC8F8.toInt()
        private const val ACCENT_ORANGE = 0xFFFFB347.toInt()
        private const val ACCENT_CORAL = 0xFFFF6B5E.toInt()

        private val LEGEND = listOf(
            Triple(DIAMOND, ACCENT_GOLD, "信标"),
            Triple(ARROW, ACCENT_SKY, "你的位置"),
            Triple("■", ACCENT_MINT, "已选"),
            Triple("□", TEXT_WEAK, "未记录地形（走近自动记录）"),
        )

        private fun withAlpha(argb: Int, alpha: Int) = (alpha shl 24) or (argb and 0xFFFFFF)

        private fun coreColor(type: CoreType) = when (type) {
            CoreType.PEACE -> ACCENT_MINT
            CoreType.FIRE -> 0xFFFF8A4C.toInt()
            CoreType.LIGHTNING -> ACCENT_GOLD
            CoreType.SNOW -> 0xFFDDF3FF.toInt()
            CoreType.RAIN -> ACCENT_SKY
        }

        private fun current(): BeaconWorkbenchScreen? = BeaconMc.screen(Minecraft.getInstance()) as? BeaconWorkbenchScreen

        /** `open == true` 打开/切换到该会话；`open == false` 只原地刷新同一会话的界面。 */
        fun onSnapshot(snapshot: BeaconPacket.Snapshot) {
            val screen = current()
            if (screen != null && screen.sessionId == snapshot.sessionId) { screen.applySnapshot(snapshot); return }
            if (!snapshot.open) return
            screen?.closeHandled = true // 服务端已切换到新会话，旧会话不再回发 close。
            BeaconTerrain.sampleAround(snapshot.beaconChunkX, snapshot.beaconChunkZ, BeaconUiCodec.GRID_RADIUS)
            BeaconMc.setScreen(Minecraft.getInstance(), BeaconWorkbenchScreen(snapshot))
        }

        /** 服务端关闭会话：关闭匹配的界面（不再回发 close），返回是否关闭了界面。 */
        fun closeFromServer(sessionId: String): Boolean {
            val screen = current()?.takeIf { it.sessionId == sessionId } ?: return false
            screen.closeHandled = true
            BeaconMc.setScreen(Minecraft.getInstance(), null)
            return true
        }

        /** 断线 / 频道撤销：直接关闭，不发包。 */
        fun closeAll() {
            val screen = current() ?: return
            screen.closeHandled = true
            BeaconMc.setScreen(Minecraft.getInstance(), null)
        }
    }
}
