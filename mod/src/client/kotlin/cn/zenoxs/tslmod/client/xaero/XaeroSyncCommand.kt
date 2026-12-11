package cn.zenoxs.tslmod.client.xaero

import cn.zenoxs.tslmod.client.TslModClient
import com.mojang.brigadier.builder.LiteralArgumentBuilder
import com.mojang.brigadier.context.CommandContext
import net.fabricmc.fabric.api.client.command.v2.ClientCommandRegistrationCallback
import net.fabricmc.fabric.api.client.command.v2.FabricClientCommandSource
import net.minecraft.network.chat.Component

private typealias Ctx = CommandContext<FabricClientCommandSource>

/**
 * `/tslxaero status|toggle|sync`。只有玩家主动执行命令时才输出提示；后台同步全程静默。
 * 直接用 brigadier 的 `literal`，避开 Fabric 新旧版本 `ClientCommandManager`/`ClientCommands` 的改名。
 */
internal object XaeroSyncCommand {
    fun install() {
        ClientCommandRegistrationCallback.EVENT.register { dispatcher, _ ->
            dispatcher.register(
                literal("tslxaero")
                    .executes(::status)
                    .then(literal("status").executes(::status))
                    .then(literal("toggle").executes(::toggle))
                    .then(literal("sync").executes(::sync)),
            )
        }
    }

    private fun literal(name: String) = LiteralArgumentBuilder.literal<FabricClientCommandSource>(name)

    private fun status(ctx: Ctx): Int {
        val message = when {
            !XaeroBridge.installed -> Component.translatable("tslmod.xaero.status.no_xaero")
            !TslModClient.config.xaero.enabled -> Component.translatable("tslmod.xaero.status.disabled")
            XaeroSyncClient.serverConfig == null -> Component.translatable("tslmod.xaero.status.unsupported")
            else -> Component.translatable(
                "tslmod.xaero.status.active",
                XaeroSyncClient.completedHere().toString(),
                XaeroSyncClient.queued.toString(),
            )
        }
        ctx.source.sendFeedback(message)
        return 1
    }

    private fun toggle(ctx: Ctx): Int {
        val config = TslModClient.config
        val enabled = !config.xaero.enabled
        TslModClient.updateConfig(config.copy(xaero = config.xaero.copy(enabled = enabled)))
        XaeroSyncClient.onToggled(TslModClient.config.xaero.enabled)
        val key = if (TslModClient.config.xaero.enabled) "tslmod.xaero.toggle.enabled" else "tslmod.xaero.toggle.disabled"
        ctx.source.sendFeedback(Component.translatable(key))
        return 1
    }

    private fun sync(ctx: Ctx): Int {
        if (!XaeroSyncClient.active || !XaeroBridge.usable) {
            ctx.source.sendFeedback(Component.translatable("tslmod.xaero.sync.unavailable"))
            return 0
        }
        XaeroSyncClient.requestSync()
        ctx.source.sendFeedback(Component.translatable("tslmod.xaero.sync.started"))
        return 1
    }
}
