package cn.zenoxs.tslmod.client.mixin.chat;

import cn.zenoxs.tslmod.client.chat.ChatTabView;
import cn.zenoxs.tslmod.client.chat.ChatTabs;
import net.minecraft.client.gui.components.ChatComponent;
import net.minecraft.network.chat.MessageSignature;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
//? if >=26.1 {
import net.minecraft.client.multiplayer.chat.GuiMessage;
//?} else {
/*import net.minecraft.client.GuiMessage;
*///?}

/**
 * - 原版聊天在改宽度 / 缩放 / 行距等选项后会 rescaleChat（四版都只由 Options 调用），分栏跟着按新宽度重排。
 * - 观察原版消息入队：四版的 addMessageToQueue 都只由 addMessage 调用一次（重排走 addMessageToDisplayQueue），
 *   这里只读不改；分栏实例通过 invoker 入队时由 ChatTabs 按实例身份排除，不会递归。
 * - 观察原版按签名删除消息，同步撤掉对应的透传副本。
 */
@Mixin(ChatComponent.class)
public abstract class ChatComponentTabMixin {
    @Inject(method = "rescaleChat()V", at = @At("TAIL"))
    private void tslmod$rescaleTab(CallbackInfo ci) {
        ChatTabView.onRescale((ChatComponent) (Object) this);
    }

    @Inject(method = "addMessageToQueue", at = @At("HEAD"))
    private void tslmod$observeVanilla(GuiMessage message, CallbackInfo ci) {
        ChatTabs.onVanillaMessage((ChatComponent) (Object) this, message);
    }

    // 四版均为 public deleteMessage(MessageSignature)；原版照常删除，这里只同步撤掉透传副本。
    @Inject(method = "deleteMessage(Lnet/minecraft/network/chat/MessageSignature;)V", at = @At("HEAD"))
    private void tslmod$observeDelete(MessageSignature signature, CallbackInfo ci) {
        ChatTabs.onVanillaDelete((ChatComponent) (Object) this, signature);
    }
}
