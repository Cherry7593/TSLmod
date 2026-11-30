package cn.zenoxs.tslmod.client.mixin;

import cn.zenoxs.tslmod.client.ChatTabView;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import net.minecraft.client.gui.components.ChatComponent;
import net.minecraft.client.gui.screens.ChatScreen;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
//? if >=26.2 {
import net.minecraft.client.gui.Hud;
//?} else {
/*import net.minecraft.client.gui.Gui;
*///?}

/** Only redirect the focused view and its hit testing/paging. Drafts, input history, HUD and incoming chat stay vanilla. */
@Mixin(ChatScreen.class)
public abstract class ChatScreenTabRouteMixin {
    @WrapOperation(method = {
            //? if >=26.1 {
            "extractRenderState(Lnet/minecraft/client/gui/GuiGraphicsExtractor;IIF)V",
            //?} else {
            /*"render(Lnet/minecraft/client/gui/GuiGraphics;IIF)V",
            *///?}
            "mouseClicked(Lnet/minecraft/client/input/MouseButtonEvent;Z)Z",
            "mouseScrolled(DDDD)Z", "keyPressed(Lnet/minecraft/client/input/KeyEvent;)Z"
    }, at = @At(value = "INVOKE",
            //? if >=26.2 {
            target = "Lnet/minecraft/client/gui/Hud;getChat()Lnet/minecraft/client/gui/components/ChatComponent;"))
    private ChatComponent tslmod$routeChat(Hud owner, Operation<ChatComponent> original) {
            //?} else {
            /*target = "Lnet/minecraft/client/gui/Gui;getChat()Lnet/minecraft/client/gui/components/ChatComponent;"))
    private ChatComponent tslmod$routeChat(Gui owner, Operation<ChatComponent> original) {
            *///?}
        return ChatTabView.route(original.call(owner));
    }

    @Inject(method = "removed()V", at = @At("HEAD"))
    private void tslmod$closeTab(CallbackInfo ci) {
        ChatTabView.onChatClosed();
    }
}
