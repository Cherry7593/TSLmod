package cn.zenoxs.tslmod.client.mixin.chat;

import cn.zenoxs.tslmod.client.chat.ChatTabView;
import cn.zenoxs.tslmod.client.chat.ChatTabs;
import cn.zenoxs.tslmod.client.TslModClient;
import net.minecraft.client.input.KeyEvent;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import net.minecraft.client.gui.components.ChatComponent;
import net.minecraft.client.gui.screens.ChatScreen;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;
//? if >=26.2 {
import net.minecraft.client.gui.Hud;
//?} else {
/*import net.minecraft.client.gui.Gui;
*///?}

/**
 * Only redirect the focused view and its hit testing/paging. Drafts, input history and incoming chat stay vanilla;
 * the closed-chat HUD is routed separately by GuiChatHudRouteMixin.
 */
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

    // Only after vanilla suggestions/keybindings declined Enter. Cancel the submit AND its draft cleanup.
    @Inject(method = "keyPressed(Lnet/minecraft/client/input/KeyEvent;)Z", cancellable = true,
            at = @At(value = "INVOKE", target = "Lnet/minecraft/client/gui/screens/ChatScreen;handleChatInput(Ljava/lang/String;Z)V"))
    private void tslmod$keepPrivateDraft(KeyEvent key, CallbackInfoReturnable<Boolean> cir) {
        if (TslModClient.INSTANCE.getConfig().getChat().getTabsEnabled() && ChatTabs.INSTANCE.getState().pmBlock() != null && ChatTabs.INSTANCE.chatOpen()
                && !((ChatScreenAccessor) this).tslmod$input().getValue().stripLeading().startsWith("/")) {
            cir.setReturnValue(true);
        }
    }

    @Inject(method = "removed()V", at = @At("HEAD"))
    private void tslmod$closeTab(CallbackInfo ci) {
        ChatTabView.onChatClosed();
    }
}
