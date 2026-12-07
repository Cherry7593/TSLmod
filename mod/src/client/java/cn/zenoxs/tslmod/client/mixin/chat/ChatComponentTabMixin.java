package cn.zenoxs.tslmod.client.mixin.chat;

import cn.zenoxs.tslmod.client.chat.ChatTabView;
import net.minecraft.client.gui.components.ChatComponent;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * 原版聊天在改宽度 / 缩放 / 行距等选项后会 rescaleChat（四版都只由 Options 调用），分栏跟着按新宽度重排。
 */
@Mixin(ChatComponent.class)
public abstract class ChatComponentTabMixin {
    @Inject(method = "rescaleChat()V", at = @At("TAIL"))
    private void tslmod$rescaleTab(CallbackInfo ci) {
        ChatTabView.onRescale((ChatComponent) (Object) this);
    }
}
