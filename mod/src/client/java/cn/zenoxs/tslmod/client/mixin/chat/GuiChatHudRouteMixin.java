package cn.zenoxs.tslmod.client.mixin.chat;

import cn.zenoxs.tslmod.client.chat.ChatTabView;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.components.ChatComponent;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
//? if >=26.2 {
import net.minecraft.client.gui.Hud;
//?} else {
/*import net.minecraft.client.gui.Gui;
*///?}
//? if >=26.1 {
import net.minecraft.client.gui.GuiGraphicsExtractor;
//?} else {
/*import net.minecraft.client.gui.GuiGraphics;
*///?}

/**
 * 合上聊天框时左下角 HUD 只改“画哪个 ChatComponent”：包住 renderChat / extractChat 里唯一那次绘制调用，
 * 把接收者换成 {@link ChatTabView#routeHud}。四版字节码一致：先对原版 chat 判 isChatFocused，再调一次绘制；
 * 1.21.11 为 Gui.renderChat → ChatComponent.render(GuiGraphics, Font, IIIZZ)，26.1.x 为 Gui.extractChat、
 * 26.2+ 为 Hud.extractChat → ChatComponent.extractRenderState(GuiGraphicsExtractor, Font, III, DisplayMode, Z)。
 * 不碰 ChatListener、addMessage、[CHAT] 日志或旁白。
 */
//? if >=26.2 {
@Mixin(Hud.class)
//?} else {
/*@Mixin(Gui.class)
*///?}
public abstract class GuiChatHudRouteMixin {
    //? if >=26.1 {
    @WrapOperation(method = "extractChat(Lnet/minecraft/client/gui/GuiGraphicsExtractor;Lnet/minecraft/client/DeltaTracker;)V",
            at = @At(value = "INVOKE", target = "Lnet/minecraft/client/gui/components/ChatComponent;extractRenderState(Lnet/minecraft/client/gui/GuiGraphicsExtractor;Lnet/minecraft/client/gui/Font;IIILnet/minecraft/client/gui/components/ChatComponent$DisplayMode;Z)V"))
    private void tslmod$routeHud(ChatComponent chat, GuiGraphicsExtractor graphics, Font font, int ticks, int mouseX, int mouseY,
                                 ChatComponent.DisplayMode mode, boolean changed, Operation<Void> original) {
        original.call(ChatTabView.routeHud(chat), graphics, font, ticks, mouseX, mouseY, mode, changed);
    }
    //?} else {
    /*@WrapOperation(method = "renderChat(Lnet/minecraft/client/gui/GuiGraphics;Lnet/minecraft/client/DeltaTracker;)V",
            at = @At(value = "INVOKE", target = "Lnet/minecraft/client/gui/components/ChatComponent;render(Lnet/minecraft/client/gui/GuiGraphics;Lnet/minecraft/client/gui/Font;IIIZZ)V"))
    private void tslmod$routeHud(ChatComponent chat, GuiGraphics graphics, Font font, int ticks, int mouseX, int mouseY,
                                 boolean focused, boolean changed, Operation<Void> original) {
        original.call(ChatTabView.routeHud(chat), graphics, font, ticks, mouseX, mouseY, focused, changed);
    }
    *///?}
}
